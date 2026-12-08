package com.realtimesalary.verify.m6

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerSaveAudit
import com.realtimesalary.data.LedgerStore
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 独立验收计划书 6.1 第 1 条：签入即落盘，写入完成才切换计时态。
 *
 * 三个证据角度：
 * 1. 写盘进行中的引擎状态仍是 IDLE，写盘成功后才变 RUNNING；
 * 2. 落盘成功的回调时序早于前台服务启动回调；
 * 3. 生产仓储的落盘审计回调（RecordGuard 输出 logcat 的位置）在真实文件写入成功后触发。
 */
class M6SignInPersistenceTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `开始工作先把会话与首个分段落盘再切换计时态`() = runBlocking {
        val startWall = wallAt(9)
        val clock = FakeClock(startWall, 5_000_000L)
        val gateway = RecordingGateway(baseLedger())
        lateinit var engine: SessionEngine
        val statesDuringSave = mutableListOf<TimerState>()
        gateway.onSaveStarted = { statesDuringSave += engine.uiState.value.timerState }
        engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "sess-new" },
        )
        engine.bindForegroundService(object : SessionEngine.ForegroundServiceHooks {
            override fun onTimingStarted() {
                gateway.events += "hook-start"
            }
        })

        val result = engine.start()

        assertEquals(OperationResult.Success, result)
        // 写入动作进行中，引擎还没有切换到计时态。
        assertEquals(listOf(TimerState.IDLE), statesDuringSave)
        // 写入成功之后才触发前台服务启动回调，日志顺序为：落盘日志在前，服务启动日志在后。
        assertEquals(listOf("save", "hook-start"), gateway.events.toList())

        val saved = gateway.savedLedgers.single()
        assertEquals("sess-new", saved.activeSessionId)
        assertEquals("账本里应只有新会话", 1, saved.sessions.size)
        val session = saved.sessions.single()
        assertEquals(startWall, session.startWallMs)
        assertNull("新会话尚未结束", session.endWallMs)
        assertEquals("签入时应写入首个分段", 1, session.segments.size)
        val firstSegment = session.segments.single()
        assertEquals(startWall, firstSegment.startWallMs)
        assertEquals("首个分段在签入时刻时长为 0", 0L, firstSegment.durationMs)
        assertEquals(TEST_HOURLY_RATE, firstSegment.hourlyRate, 0.0)
        assertEquals("签入时最后心跳时间取开始时刻", startWall, saved.lastHeartbeatWallMs)

        // 落盘成功后才进入 RUNNING，并且界面状态能拿到进行中的会话。
        assertEquals(TimerState.RUNNING, engine.uiState.value.timerState)
        assertEquals("界面状态应包含进行中的首个分段", 1, engine.uiState.value.segments.size)
        assertEquals(0L, engine.uiState.value.segments.single().durationMs)
        assertNull(engine.uiState.value.recovery)
    }

    @Test
    fun `落盘失败时保持空闲且不产生进行中会话`() = runBlocking {
        val startWall = wallAt(9)
        val clock = FakeClock(startWall, 5_000_000L)
        val gateway = RecordingGateway(baseLedger())
        gateway.failNextSave = true
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "sess-new" },
        )

        val result = engine.start()

        assertTrue("落盘失败必须返回失败", result is OperationResult.Failed)
        assertEquals(TimerState.IDLE, engine.uiState.value.timerState)
        assertNull(engine.uiState.value.recovery)
        assertTrue(gateway.savedLedgers.isEmpty())
        assertEquals(listOf("save-failed"), gateway.events.toList())

        // 失败之后可以重新点击开始，说明失败没有留下半成品状态。
        val retry = engine.start()
        assertEquals(OperationResult.Success, retry)
        assertEquals(1, gateway.savedLedgers.size)
        assertEquals("sess-new", gateway.savedLedgers.single().activeSessionId)
    }

    @Test
    fun `生产仓储的落盘审计回调在真实文件写入成功后触发`() = runBlocking {
        val dir = temp.newFolder("audit")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = LedgerStore.createForFiles(
            primaryFile = File(dir, LedgerCodec.PRIMARY_FILE_NAME),
            backupFile = File(dir, LedgerCodec.BACKUP_FILE_NAME),
            zoneId = TEST_ZONE,
            scope = scope,
        )
        val repository = SalaryRepository.createForStore(store)
        val audited = mutableListOf<Ledger>()
        repository.saveAudit = LedgerSaveAudit { ledgers -> audited += ledgers }
        val startWall = wallAt(9)
        val session = activeSession(startWallMs = startWall, durationMs = 0L)
        val heartbeatLedger = ledgerWithActiveSession(session, heartbeatWallMs = startWall)
        try {
            val outcome = repository.saveLedger(heartbeatLedger)

            assertTrue("主账本应写入成功", outcome.saved)
            assertEquals("落盘审计回调应在成功后触发一次", 1, audited.size)
            assertEquals(heartbeatLedger, audited.single())
            val persisted = LedgerCodec.decode(
                File(dir, LedgerCodec.PRIMARY_FILE_NAME).readText(Charsets.UTF_8),
                TEST_ZONE,
            ).ledger
            assertEquals(heartbeatLedger.sessions, persisted.sessions)
            assertEquals(heartbeatLedger.activeSessionId, persisted.activeSessionId)
            assertEquals(heartbeatLedger.lastHeartbeatWallMs, persisted.lastHeartbeatWallMs)
            assertTrue("备份账本也应写入", File(dir, LedgerCodec.BACKUP_FILE_NAME).isFile)
        } finally {
            scope.cancel()
        }
    }
}
