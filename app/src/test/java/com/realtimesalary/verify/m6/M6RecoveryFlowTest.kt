package com.realtimesalary.verify.m6

import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.LedgerStore
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.HeartbeatStatus
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RecoveryOption
import com.realtimesalary.domain.RecoveryPlanner
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 独立验收计划书 6.1 第 3 条与 6.2 恢复流程，并复现 12.1 的 UT-11 与 UT-12。
 *
 * 心跳有效分支：建议结束时间等于最后心跳；按建议结算、改为现在、丢弃本次三个动作逐个验证。
 * 心跳异常分支：最后心跳在未来、超过 24 小时、没有心跳三种情况，只提供改为现在与丢弃。
 */
class M6RecoveryFlowTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val startWall = wallAt(9)

    private fun engineWith(
        ledger: com.realtimesalary.data.Ledger,
        clock: FakeClock,
    ): Pair<SessionEngine, RecordingGateway> {
        val gateway = RecordingGateway(ledger)
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "unused" },
        )
        return engine to gateway
    }

    @Test
    fun `启动时存在未结束会话进入暂停并给出恢复信息`() = runBlocking {
        val heartbeat = startWall + 600_000L
        val clock = FakeClock(heartbeat + 29_000L, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 600_000L), heartbeat),
            clock,
        )

        val init = engine.initialize()

        assertEquals(LedgerSource.PRIMARY, init.load.source)
        val recovery = init.recovery
        assertNotNull("存在未结束会话时必须给出恢复信息", recovery)
        assertEquals("sess-active", recovery!!.sessionId)
        assertEquals(startWall, recovery.sessionStartWallMs)
        assertEquals(600_000L, recovery.recordedElapsedMs)
        assertEquals(heartbeat, recovery.lastHeartbeatWallMs)
        assertEquals("建议结束时间必须等于最后心跳时间", heartbeat, recovery.suggestedEndWallMs)
        // 恢复对话框的显示条件：引擎状态里的 recovery 不为空。
        assertEquals(recovery, engine.uiState.value.recovery)
        assertEquals(TimerState.PAUSED, engine.uiState.value.timerState)
        // 0 次写盘：只是读取与判定，不做任何修改。
        assertTrue(gateway.savedLedgers.isEmpty())
        assertEquals(3, RecoveryPlanner.decide(recovery).options.size)
    }

    @Test
    fun `没有未结束会话时正常进入空闲且不弹恢复`() = runBlocking {
        val clock = FakeClock(startWall, 5_000_000L)
        val (engine, gateway) = engineWith(baseLedger(), clock)

        val init = engine.initialize()

        assertNull(init.recovery)
        assertNull(engine.uiState.value.recovery)
        assertEquals(TimerState.IDLE, engine.uiState.value.timerState)
        assertTrue(gateway.savedLedgers.isEmpty())
    }

    @Test
    fun `UT-11 按建议时间结算取最后心跳时间`() = runBlocking {
        val heartbeat = startWall + 600_000L
        val clock = FakeClock(heartbeat + 29_000L, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 600_000L), heartbeat),
            clock,
        )
        engine.initialize()

        val result = engine.resolveRecoveryAtSuggested()

        assertEquals(OperationResult.Success, result)
        val saved = gateway.savedLedgers.single()
        val ended = saved.sessions.single()
        assertEquals("UT-11：结束时间取最后心跳", heartbeat, ended.endWallMs)
        assertEquals("按建议结算不补充最后心跳之后的时长", 600_000L, ended.segments.single().durationMs)
        assertNull("结算后不再有进行中的会话", saved.activeSessionId)
        assertEquals(TimerState.IDLE, engine.uiState.value.timerState)
        assertNull(engine.uiState.value.recovery)
    }

    @Test
    fun `心跳有效时改为现在把最后心跳到当前时间计入会话`() = runBlocking {
        val heartbeat = startWall + 600_000L
        val now = heartbeat + 29_000L
        val clock = FakeClock(now, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 600_000L), heartbeat),
            clock,
        )
        engine.initialize()

        val result = engine.resolveRecoveryAtNow()

        assertEquals(OperationResult.Success, result)
        val ended = gateway.savedLedgers.single().sessions.single()
        assertEquals("改为现在：结束时间取当前时间", now, ended.endWallMs)
        assertEquals(
            "改为现在：最后心跳到当前时间应计入会话",
            600_000L + 29_000L,
            ended.segments.single().durationMs,
        )
    }

    @Test
    fun `丢弃本次删除该会话`() = runBlocking {
        val heartbeat = startWall + 600_000L
        val clock = FakeClock(heartbeat + 29_000L, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 600_000L), heartbeat),
            clock,
        )
        engine.initialize()

        val result = engine.discardRecoveredSession()

        assertEquals(OperationResult.Success, result)
        val saved = gateway.savedLedgers.single()
        assertTrue("丢弃后会话列表为空", saved.sessions.isEmpty())
        assertNull(saved.activeSessionId)
        assertEquals(TimerState.IDLE, engine.uiState.value.timerState)
        assertNull(engine.uiState.value.recovery)
    }

    @Test
    fun `UT-12 心跳在未来时只提供改为现在与丢弃`() = runBlocking {
        val now = startWall + 300_000L
        val futureHeartbeat = startWall + 600_000L
        val clock = FakeClock(now, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(
                activeSession(startWallMs = startWall, durationMs = 300_000L),
                futureHeartbeat,
            ),
            clock,
        )

        val init = engine.initialize()

        val recovery = init.recovery
        assertNotNull(recovery)
        assertNull("心跳在未来时没有建议结束时间", recovery!!.suggestedEndWallMs)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(HeartbeatStatus.IN_FUTURE, decision.status)
        assertEquals(
            listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD),
            decision.options,
        )
        // 按建议结算在异常分支必须被拒绝，且不能写盘。
        val suggested = engine.resolveRecoveryAtSuggested()
        assertTrue(suggested is OperationResult.Failed)
        assertTrue(gateway.savedLedgers.isEmpty())
        // 改为现在：结束时间取当前时间。
        val nowResult = engine.resolveRecoveryAtNow()
        assertEquals(OperationResult.Success, nowResult)
        val ended = gateway.savedLedgers.single().sessions.single()
        assertEquals(now, ended.endWallMs)
        assertEquals(TimerState.IDLE, engine.uiState.value.timerState)
    }

    @Test
    fun `UT-12 心跳超过 24 小时时只提供改为现在与丢弃`() = runBlocking {
        val heartbeat = startWall
        val now = heartbeat + 24L * 60L * 60L * 1000L + 1L
        val clock = FakeClock(now, 5_000_000L)
        val (engine, _) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 60_000L), heartbeat),
            clock,
        )

        val init = engine.initialize()

        val recovery = init.recovery
        assertNotNull(recovery)
        assertNull(recovery!!.suggestedEndWallMs)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertEquals(
            listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    @Test
    fun `心跳恰好 24 小时仍按有效处理`() = runBlocking {
        val heartbeat = startWall
        val now = heartbeat + 24L * 60L * 60L * 1000L
        val clock = FakeClock(now, 5_000_000L)
        val (engine, _) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 60_000L), heartbeat),
            clock,
        )

        val init = engine.initialize()

        val recovery = init.recovery
        assertNotNull(recovery)
        assertEquals("不超过 24 小时属于有效", heartbeat, recovery!!.suggestedEndWallMs)
        assertEquals(HeartbeatStatus.VALID, RecoveryPlanner.decide(recovery).status)
    }

    @Test
    fun `没有心跳记录时按异常处理且改为现在不补时长`() = runBlocking {
        val now = startWall + 300_000L
        val clock = FakeClock(now, 5_000_000L)
        val (engine, gateway) = engineWith(
            ledgerWithActiveSession(activeSession(startWallMs = startWall, durationMs = 60_000L), 0L),
            clock,
        )

        val init = engine.initialize()

        val recovery = init.recovery
        assertNotNull(recovery)
        assertNull(recovery!!.suggestedEndWallMs)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(HeartbeatStatus.MISSING, decision.status)
        assertEquals(2, decision.options.size)
        assertEquals(OperationResult.Success, engine.resolveRecoveryAtNow())
        val ended = gateway.savedLedgers.single().sessions.single()
        assertEquals(now, ended.endWallMs)
        assertEquals("没有心跳时不能凭猜测补时长", 60_000L, ended.segments.single().durationMs)
    }

    @Test
    fun `真实文件里的未结束会话在启动时能读出恢复信息`() = runBlocking {
        val heartbeat = startWall + 600_000L
        val dir = temp.newFolder("restart-real")
        val primary = File(dir, LedgerCodec.PRIMARY_FILE_NAME)
        val persisted = ledgerWithActiveSession(
            activeSession(startWallMs = startWall, durationMs = 600_000L),
            heartbeat,
        )
        primary.writeText(LedgerCodec.encode(persisted), Charsets.UTF_8)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val repository = SalaryRepository.createForStore(
            LedgerStore.createForFiles(
                primaryFile = primary,
                backupFile = File(dir, LedgerCodec.BACKUP_FILE_NAME),
                zoneId = TEST_ZONE,
                scope = scope,
            ),
        )
        val engine = SessionEngine(
            gateway = repository,
            timeSource = FakeClock(heartbeat + 29_000L, 5_000_000L),
            zoneId = TEST_ZONE,
            idGenerator = { "unused" },
        )
        try {
            val init = engine.initialize()

            assertEquals(LedgerSource.PRIMARY, init.load.source)
            assertNotNull(init.recovery)
            assertEquals(heartbeat, init.recovery!!.suggestedEndWallMs)
            assertEquals(600_000L, init.recovery.recordedElapsedMs)
            assertEquals(TimerState.PAUSED, engine.uiState.value.timerState)
            assertEquals(engine.uiState.value.recovery, init.recovery)
        } finally {
            scope.cancel()
        }
    }
}
