package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 暂停态被关闭后的启动恢复，对应 2026-12-20 主人裁决。
 *
 * 此前账本只记 activeSessionId，不区分运行态与暂停态。暂停时进程被杀，恢复对话框给出
 * 「按建议时间结算 / 改为现在 / 丢弃本次」，选「改为现在」会把暂停期间按最后一段的时薪与倍率
 * 计入工时，而且没有「继续」的出口。现在账本记 activeSessionPaused，暂停中被关闭的会话
 * 恢复时只提供「继续计时」「结束本次」「丢弃本次」三项，暂停期间不计入工时。
 */
class SessionEnginePausedRecoveryTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec8 = F.day(2026, 12, 8)

    private class Rig(val engine: SessionEngine, val gateway: FakeLedgerGateway, val clock: FakeClock)

    private fun rig(ledger: Ledger, wallMs: Long = F.wallMs(dec8, 9), id: String = "live"): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(wallMs, 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { id })
        return Rig(engine, gateway, clock)
    }

    /** 开始、计时 1 小时、在 10:00 暂停：账本里留下暂停标记与 1 小时的分段。 */
    private suspend fun pausedAfterOneHour(): Rig {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.pause())
        return rig
    }

    /** 进程在 12:00 被重新拉起：同一份账本、新的引擎与时钟。 */
    private fun restart(previous: Rig, wallMs: Long = F.wallMs(dec8, 12)): Rig =
        rig(previous.gateway.stored, wallMs = wallMs, id = "live-2")

    private suspend fun pausedRestart(): Rig {
        val restarted = restart(pausedAfterOneHour())
        restarted.engine.initialize()
        return restarted
    }

    // ---------- 暂停标记的写盘 ----------

    @Test
    fun `开始与心跳写入不设暂停标记，暂停写入，继续与结束清掉`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        assertFalse(rig.gateway.stored.activeSessionPaused)

        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        assertFalse(rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.pause())
        assertTrue(rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.resume())
        assertFalse(rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.pause())
        assertTrue(rig.gateway.stored.activeSessionPaused)
        assertEquals(OperationResult.Success, rig.engine.stop())
        assertFalse(rig.gateway.stored.activeSessionPaused)
        assertNull(rig.gateway.stored.activeSessionId)
    }

    // ---------- 暂停态被杀后的恢复决策 ----------

    @Test
    fun `暂停态被杀后重新初始化给出暂停态恢复信息`() = runBlocking {
        val restarted = pausedRestart()

        val recovery = restarted.engine.uiState.value.recovery
        assertEquals(TimerState.PAUSED, restarted.engine.uiState.value.timerState)
        assertTrue(recovery!!.paused)
        assertEquals("已记录的工时不含暂停期间", F.hourMs(1), recovery.recordedElapsedMs)
        assertEquals(F.wallMs(dec8, 10), recovery.lastHeartbeatWallMs)
    }

    @Test
    fun `暂停态被杀后恢复选项为继续计时 结束本次 丢弃本次`() = runBlocking {
        val recovery = pausedRestart().engine.uiState.value.recovery!!
        val decision = RecoveryPlanner.decide(recovery)

        assertTrue(decision.paused)
        assertFalse(decision.allowsSuggested)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
        assertEquals(F.wallMs(dec8, 10), RecoveryPlanner.endWallMsFor(decision, RecoveryOption.END_PAUSED))
        assertNull(RecoveryPlanner.endWallMsFor(decision, RecoveryOption.RESUME))
    }

    @Test
    fun `暂停态下即使心跳异常也只给暂停态的三项`() = runBlocking {
        // 暂停后过了 25 小时才重开：心跳状态为过期，但暂停态选项不变。
        val restarted = restart(pausedAfterOneHour(), wallMs = F.wallMs(dec8, 10) + F.hourMs(25))
        restarted.engine.initialize()
        val recovery = restarted.engine.uiState.value.recovery!!
        val decision = RecoveryPlanner.decide(recovery)

        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    // ---------- 继续计时 ----------

    @Test
    fun `暂停态恢复选择继续计时从现在开启新分段，暂停期间不计入`() = runBlocking {
        val restarted = pausedRestart()

        assertEquals(OperationResult.Success, restarted.engine.resumeRecoveredPausedSession())

        assertNull(restarted.engine.uiState.value.recovery)
        assertEquals(TimerState.RUNNING, restarted.engine.uiState.value.timerState)
        assertFalse(restarted.gateway.stored.activeSessionPaused)
        val segments = restarted.gateway.stored.sessions.single().segments
        assertEquals(2, segments.size)
        assertEquals(F.wallMs(dec8, 12), segments.last().startWallMs)
        assertEquals(0L, segments.last().durationMs)
        // 再计 1 小时：只算暂停前的 1 小时与继续后的 1 小时，10:00 到 12:00 的暂停不计。
        restarted.clock.advance(F.hourMs(1))
        restarted.engine.tick()
        assertEquals(F.hourMs(2), restarted.engine.uiState.value.sample.sessionElapsedMs)
        assertEquals(F.hourMs(2), restarted.engine.uiState.value.sample.todayElapsedMs)
    }

    @Test
    fun `暂停态恢复后结束计时得到完整的两段会话`() = runBlocking {
        val restarted = pausedRestart()
        assertEquals(OperationResult.Success, restarted.engine.resumeRecoveredPausedSession())
        restarted.clock.advance(F.hourMs(1))

        assertEquals(OperationResult.Success, restarted.engine.stop())

        val stored = restarted.gateway.stored
        assertNull(stored.activeSessionId)
        assertFalse(stored.activeSessionPaused)
        val session = stored.sessions.single()
        // 会话从 09:00 开始、13:00 结束（中间暂停 10:00 到 12:00），实际工时只有 2 小时。
        assertEquals(F.wallMs(dec8, 9), session.startWallMs)
        assertEquals(F.wallMs(dec8, 13), session.endWallMs)
        assertEquals(F.hourMs(2), session.segments.sumOf { it.durationMs })
    }

    // ---------- 结束本次 ----------

    @Test
    fun `暂停态恢复选择结束本次只保留已记录的工时，结束时间取暂停时刻`() = runBlocking {
        val restarted = pausedRestart()

        assertEquals(OperationResult.Success, restarted.engine.endRecoveredPausedSession())

        val stored = restarted.gateway.stored
        assertNull(stored.activeSessionId)
        assertFalse(stored.activeSessionPaused)
        assertEquals(TimerState.IDLE, restarted.engine.uiState.value.timerState)
        assertNull(restarted.engine.uiState.value.recovery)
        val session = stored.sessions.single()
        assertEquals("结束时间取暂停时刻，不是重开应用的当前时间", F.wallMs(dec8, 10), session.endWallMs)
        assertEquals("暂停期间不计入工时", F.hourMs(1), session.segments.sumOf { it.durationMs })
        assertEquals(F.wallMs(dec8, 10), stored.lastHeartbeatWallMs)
        assertEquals(F.hourMs(1), restarted.engine.uiState.value.sample.todayElapsedMs)
    }

    // ---------- 丢弃与防护 ----------

    @Test
    fun `暂停态恢复可以丢弃本次并清掉暂停标记`() = runBlocking {
        val restarted = pausedRestart()

        assertEquals(OperationResult.Success, restarted.engine.discardRecoveredSession())

        assertTrue(restarted.gateway.stored.sessions.isEmpty())
        assertNull(restarted.gateway.stored.activeSessionId)
        assertFalse(restarted.gateway.stored.activeSessionPaused)
        assertEquals(TimerState.IDLE, restarted.engine.uiState.value.timerState)
    }

    @Test
    fun `运行态被杀仍走原来的恢复流程，不显示暂停选项`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        val restarted = restart(rig)
        val init = restarted.engine.initialize()

        val recovery = init.recovery!!
        assertFalse(recovery.paused)
        assertEquals(
            listOf(
                RecoveryOption.SETTLE_AT_SUGGESTED,
                RecoveryOption.SETTLE_AT_NOW,
                RecoveryOption.DISCARD,
            ),
            RecoveryPlanner.decide(recovery).options,
        )
        // 原流程的「改为现在」仍然有效：最后心跳 10:00 到 12:00 计入会话。
        assertEquals(OperationResult.Success, restarted.engine.resolveRecoveryAtNow())
        assertEquals(F.hourMs(3), restarted.gateway.stored.sessions.single().segments.sumOf { it.durationMs })
    }

    @Test
    fun `暂停态的会话不走按建议时间结算与改为现在`() = runBlocking {
        val first = pausedRestart()
        assertTrue(
            first.engine.resolveRecoveryAtSuggested() is OperationResult.Failed,
        )
        assertTrue(
            first.engine.resolveRecoveryAtNow() is OperationResult.Failed,
        )
        // 账本未动，仍停在暂停态恢复。
        assertEquals(F.hourMs(1), first.gateway.stored.sessions.single().segments.sumOf { it.durationMs })
        assertNull(first.gateway.stored.sessions.single().endWallMs)
    }

    @Test
    fun `运行态的恢复不接受继续计时与结束本次`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        val restarted = restart(rig)
        restarted.engine.initialize()

        assertTrue(restarted.engine.resumeRecoveredPausedSession() is OperationResult.Failed)
        assertTrue(restarted.engine.endRecoveredPausedSession() is OperationResult.Failed)
        assertEquals(TimerState.PAUSED, restarted.engine.uiState.value.timerState)
    }

    // ---------- 账本编码与修复 ----------

    private fun openSession() = F.session("open", F.wallMs(dec8, 9), F.hourMs(1)).copy(endWallMs = null)

    @Test
    fun `账本编码保留暂停标记，旧账本缺这个键时取默认`() {
        val ledger = F.ledger(sessions = listOf(openSession())).copy(
            activeSessionId = "open",
            activeSessionPaused = true,
        )
        val encoded = LedgerCodec.encode(ledger)
        assertTrue("暂停标记随账本写出", encoded.contains("\"activeSessionPaused\":true"))
        assertTrue(LedgerCodec.decode(encoded, F.zone).ledger.activeSessionPaused)

        val legacy = encoded.replace(",\"activeSessionPaused\":true", "")
        assertFalse("旧账本没有这个键时按未暂停处理", LedgerCodec.decode(legacy, F.zone).ledger.activeSessionPaused)
    }

    @Test
    fun `没有进行中会话时修复清掉暂停标记`() {
        val ledger = F.ledger(sessions = listOf(openSession())).copy(
            activeSessionId = null,
            activeSessionPaused = true,
        )

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), F.zone)

        assertFalse(decoded.ledger.activeSessionPaused)
        assertTrue(decoded.warnings.any { it.contains("暂停") })
    }

    @Test
    fun `进行中会话实际已结束时修复同时清掉两个标记`() {
        val ended = F.session("ended", F.wallMs(dec8, 9), F.hourMs(1))
        val ledger = F.ledger(sessions = listOf(ended)).copy(
            activeSessionId = "ended",
            activeSessionPaused = true,
        )

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), F.zone)

        assertNull(decoded.ledger.activeSessionId)
        assertFalse(decoded.ledger.activeSessionPaused)
    }
}
