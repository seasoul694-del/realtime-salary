package com.realtimesalary.verify.v4

import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.domain.HeartbeatStatus
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RecoveryInfo
import com.realtimesalary.domain.RecoveryOption
import com.realtimesalary.domain.RecoveryPlanner
import com.realtimesalary.domain.TimerState
import com.realtimesalary.ui.recovery.RecoveryFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收专项 8：暂停态被关闭的恢复（计划书第 16 节 2026-12-20 第 2 条）。
 *
 * 覆盖 activeSessionPaused 的写盘与修复、恢复选项、继续计时、结束本次、finishRecovery 拒绝、
 * 运行态原流程不变与恢复文案。期望值由 [V4Calc] 独立复算。
 */
class V4RecoveryVerifyTest {

    private val dec8 = v4Day(2026, 12, 8)
    private val dec9 = v4Day(2026, 12, 9)
    private val hourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0)

    /** 09:00 开始、计时 1 小时、10:00 暂停。 */
    private suspend fun pausedAtTen(): V4Rig {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, rig.engine.pause())
        return rig
    }

    /** 暂停后进程被杀，12:00 重新拉起。 */
    private suspend fun restartedPaused(atHour: Int = 12): V4Rig {
        val first = pausedAtTen()
        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, atHour))
        restarted.engine.initialize()
        return restarted
    }

    // ---------- 暂停标记的写入与修复 ----------

    @Test
    fun `暂停标记在暂停时置 true 在开始 继续 结束 心跳与丢弃时清 false`() = runBlocking {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        rig.engine.initialize()
        assertFalse(rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.start())
        assertFalse("开始后不得带暂停标记", rig.gateway.stored.activeSessionPaused)

        rig.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        assertFalse("心跳写盘清掉暂停标记", rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.pause())
        assertTrue("暂停置 true", rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.resume())
        assertFalse("继续清掉暂停标记", rig.gateway.stored.activeSessionPaused)

        assertEquals(OperationResult.Success, rig.engine.pause())
        assertTrue(rig.gateway.stored.activeSessionPaused)
        assertEquals(OperationResult.Success, rig.engine.stop())
        assertFalse("结束清掉暂停标记", rig.gateway.stored.activeSessionPaused)
        assertNull(rig.gateway.stored.activeSessionId)

        // 丢弃恢复会话同样清掉暂停标记。
        val open = v4Session("paused-open", v4Wall(dec8, 9), V4_HOUR_MS, endWallMs = null)
        val pausedLedger = v4Ledger(sessions = listOf(open)).copy(
            activeSessionId = "paused-open",
            lastHeartbeatWallMs = v4Wall(dec8, 10),
            activeSessionPaused = true,
        )
        val recover = v4Rig(pausedLedger, v4Wall(dec8, 12))
        recover.engine.initialize()
        assertEquals(OperationResult.Success, recover.engine.discardRecoveredSession())
        assertFalse(recover.gateway.stored.activeSessionPaused)
    }

    @Test
    fun `账本编解码与修复处理暂停标记`() {
        val open = v4Session("open", v4Wall(dec8, 9), V4_HOUR_MS, endWallMs = null)
        val paused = v4Ledger(sessions = listOf(open)).copy(
            activeSessionId = "open",
            lastHeartbeatWallMs = v4Wall(dec8, 10),
            activeSessionPaused = true,
        )
        val encoded = LedgerCodec.encode(paused)
        assertTrue(encoded.contains("\"activeSessionPaused\":true"))
        val decoded = LedgerCodec.decode(encoded, V4_ZONE)
        assertTrue("有进行中会话时保留暂停标记", decoded.ledger.activeSessionPaused)
        assertEquals("open", decoded.ledger.activeSessionId)

        val legacy = LedgerCodec.decode(encoded.replace(",\"activeSessionPaused\":true", ""), V4_ZONE)
        assertFalse("旧账本缺这个键时按未暂停处理", legacy.ledger.activeSessionPaused)

        // 没有进行中会话时清掉暂停标记并警告。
        val noActive = paused.copy(activeSessionId = null)
        val repairedNoActive = LedgerCodec.decode(LedgerCodec.encode(noActive), V4_ZONE)
        assertFalse(repairedNoActive.ledger.activeSessionPaused)
        assertTrue(repairedNoActive.warnings.any { it.contains("暂停") })

        // 悬空的 activeSessionId 同样清掉。
        val dangling = paused.copy(activeSessionId = "missing")
        val repairedDangling = LedgerCodec.decode(LedgerCodec.encode(dangling), V4_ZONE)
        assertNull(repairedDangling.ledger.activeSessionId)
        assertFalse(repairedDangling.ledger.activeSessionPaused)

        // 进行中会话实际已结束：两个标记都清掉。
        val ended = v4Session("ended", v4Wall(dec8, 9), V4_HOUR_MS)
        val endedLedger = v4Ledger(sessions = listOf(ended)).copy(
            activeSessionId = "ended",
            activeSessionPaused = true,
        )
        val repairedEnded = LedgerCodec.decode(LedgerCodec.encode(endedLedger), V4_ZONE)
        assertNull(repairedEnded.ledger.activeSessionId)
        assertFalse(repairedEnded.ledger.activeSessionPaused)
    }

    // ---------- RecoveryPlanner 决策 ----------

    private fun info(
        paused: Boolean,
        lastHeartbeatWallMs: Long = v4Wall(dec8, 10),
        observedAtWallMs: Long = v4Wall(dec8, 12),
    ): RecoveryInfo = RecoveryInfo(
        sessionId = "s1",
        dayKey = "2026-12-08",
        sessionStartWallMs = v4Wall(dec8, 9),
        recordedElapsedMs = V4_HOUR_MS,
        lastHeartbeatWallMs = lastHeartbeatWallMs,
        suggestedEndWallMs = if (lastHeartbeatWallMs > 0 && lastHeartbeatWallMs <= observedAtWallMs &&
            observedAtWallMs - lastHeartbeatWallMs <= RecoveryPlanner.WINDOW_MS
        ) {
            lastHeartbeatWallMs
        } else {
            null
        },
        observedAtWallMs = observedAtWallMs,
        paused = paused,
    )

    @Test
    fun `暂停态固定给出继续计时 结束本次 丢弃本次 不提供按建议时间与改为现在`() {
        val decision = RecoveryPlanner.decide(info(paused = true))

        assertTrue(decision.paused)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
        assertFalse(decision.allowsSuggested)
        assertFalse(RecoveryOption.SETTLE_AT_SUGGESTED in decision.options)
        assertFalse(RecoveryOption.SETTLE_AT_NOW in decision.options)
        assertEquals(v4Wall(dec8, 10), RecoveryPlanner.endWallMsFor(decision, RecoveryOption.END_PAUSED))
        assertNull(RecoveryPlanner.endWallMsFor(decision, RecoveryOption.RESUME))
        assertNull(RecoveryPlanner.endWallMsFor(decision, RecoveryOption.DISCARD))
    }

    @Test
    fun `暂停态下心跳未来 过期 缺失都仍给同样三项`() {
        val observed = v4Wall(dec8, 12)
        val cases = listOf(
            HeartbeatStatus.IN_FUTURE to info(true, lastHeartbeatWallMs = observed + 60_000L, observedAtWallMs = observed),
            HeartbeatStatus.EXPIRED to info(
                true,
                lastHeartbeatWallMs = observed - RecoveryPlanner.WINDOW_MS - 1L,
                observedAtWallMs = observed,
            ),
            HeartbeatStatus.MISSING to info(true, lastHeartbeatWallMs = 0L, observedAtWallMs = observed),
        )
        for ((expectedStatus, recovery) in cases) {
            val decision = RecoveryPlanner.decide(recovery)
            assertEquals(expectedStatus, decision.status)
            assertTrue(decision.paused)
            assertEquals(
                listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
                decision.options,
            )
        }
    }

    @Test
    fun `运行态保持原有三项或两项选项`() {
        val observed = v4Wall(dec8, 12)
        val valid = RecoveryPlanner.decide(info(false, observedAtWallMs = observed))
        assertFalse(valid.paused)
        assertEquals(HeartbeatStatus.VALID, valid.status)
        assertEquals(
            listOf(
                RecoveryOption.SETTLE_AT_SUGGESTED,
                RecoveryOption.SETTLE_AT_NOW,
                RecoveryOption.DISCARD,
            ),
            valid.options,
        )
        assertTrue(valid.allowsSuggested)
        assertEquals(v4Wall(dec8, 10), RecoveryPlanner.endWallMsFor(valid, RecoveryOption.SETTLE_AT_SUGGESTED))
        assertEquals(observed, RecoveryPlanner.endWallMsFor(valid, RecoveryOption.SETTLE_AT_NOW))

        val expired = RecoveryPlanner.decide(
            info(false, lastHeartbeatWallMs = observed - RecoveryPlanner.WINDOW_MS - 1L, observedAtWallMs = observed),
        )
        assertFalse(expired.paused)
        assertEquals(HeartbeatStatus.EXPIRED, expired.status)
        assertEquals(listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD), expired.options)
        assertFalse(expired.allowsSuggested)
        assertNull(expired.suggestedEndWallMs)
    }

    // ---------- 引擎暂停态恢复流程 ----------

    @Test
    fun `暂停态被杀后重新初始化给出暂停态恢复信息与三项`() = runBlocking {
        val restarted = restartedPaused()

        val state = restarted.engine.uiState.value
        assertEquals(TimerState.PAUSED, state.timerState)
        val recovery = state.recovery!!
        assertTrue(recovery.paused)
        assertEquals("已记录工时不含暂停期间", V4_HOUR_MS, recovery.recordedElapsedMs)
        assertEquals(v4Wall(dec8, 10), recovery.lastHeartbeatWallMs)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
        assertFalse(decision.allowsSuggested)
    }

    @Test
    fun `继续计时清除恢复标记并从此开启新分段 暂停期间不计入`() = runBlocking {
        val restarted = restartedPaused()

        assertEquals(OperationResult.Success, restarted.engine.resumeRecoveredPausedSession())

        val state = restarted.engine.uiState.value
        assertEquals(TimerState.RUNNING, state.timerState)
        assertNull(state.recovery)
        assertFalse(restarted.gateway.stored.activeSessionPaused)
        val session = restarted.gateway.stored.sessions.single()
        assertEquals(2, session.segments.size)
        assertEquals(v4Wall(dec8, 9), session.segments[0].startWallMs)
        assertEquals(V4_HOUR_MS, session.segments[0].durationMs)
        assertEquals(v4Wall(dec8, 12), session.segments[1].startWallMs)
        assertEquals(0L, session.segments[1].durationMs)
        assertEquals(hourly, session.segments[1].hourlyRate, 1e-12)
        assertEquals(1.0, session.segments[1].multiplier, 0.0)

        restarted.clock.advance(V4_HOUR_MS)
        val running = restarted.engine.tick()
        assertEquals("暂停的 2 小时不计入", 2 * V4_HOUR_MS, running.sample.sessionElapsedMs)
        assertEquals("今日累计只含实际工时", 2 * V4_HOUR_MS, running.sample.todayElapsedMs)
        assertEquals(
            V4Calc.segmentAmount(V4_HOUR_MS, hourly, 1.0) * 2,
            running.sample.sessionAmount,
            1e-9,
        )

        assertEquals(OperationResult.Success, restarted.engine.stop())
        val ended = restarted.gateway.stored
        assertNull(ended.activeSessionId)
        assertFalse(ended.activeSessionPaused)
        val stored = ended.sessions.single()
        assertEquals(v4Wall(dec8, 13), stored.endWallMs)
        assertEquals(2 * V4_HOUR_MS, stored.segments.sumOf { it.durationMs })
    }

    @Test
    fun `结束本次取暂停时刻为结束时间 不补时长 保留已记录工时`() = runBlocking {
        val restarted = restartedPaused()
        val before = restarted.gateway.stored.sessions.single()

        assertEquals(OperationResult.Success, restarted.engine.endRecoveredPausedSession())

        val state = restarted.engine.uiState.value
        assertEquals(TimerState.IDLE, state.timerState)
        assertNull(state.recovery)
        val stored = restarted.gateway.stored
        assertNull(stored.activeSessionId)
        assertFalse(stored.activeSessionPaused)
        val session = stored.sessions.single()
        assertEquals("结束时间取暂停时刻 10:00，不是重开应用的 12:00", v4Wall(dec8, 10), session.endWallMs)
        assertEquals("分段与暂停时一致，不补时长", before.segments, session.segments)
        assertEquals(V4_HOUR_MS, session.segments.sumOf { it.durationMs })
        assertEquals(v4Wall(dec8, 10), stored.lastHeartbeatWallMs)
        assertEquals(V4_HOUR_MS, state.sample.todayElapsedMs)
        assertEquals(V4Calc.segmentAmount(V4_HOUR_MS, hourly, 1.0), state.sample.todayAmount, 1e-9)
    }

    @Test
    fun `暂停态恢复拒绝按建议时间结算与改为现在`() = runBlocking {
        val first = restartedPaused()
        val before = first.gateway.stored

        val suggested = first.engine.resolveRecoveryAtSuggested()
        val now = first.engine.resolveRecoveryAtNow()

        assertTrue(suggested is OperationResult.Failed)
        assertTrue(now is OperationResult.Failed)
        assertTrue((suggested as OperationResult.Failed).message.contains("暂停"))
        assertTrue((now as OperationResult.Failed).message.contains("暂停"))
        assertEquals(before, first.gateway.stored)
        assertNotNull(first.engine.uiState.value.recovery)
        assertNull("会话仍未结束", first.gateway.stored.sessions.single().endWallMs)
    }

    @Test
    fun `暂停态恢复可以丢弃本次并清掉暂停标记`() = runBlocking {
        val restarted = restartedPaused()

        assertEquals(OperationResult.Success, restarted.engine.discardRecoveredSession())

        assertEquals(TimerState.IDLE, restarted.engine.uiState.value.timerState)
        assertTrue(restarted.gateway.stored.sessions.isEmpty())
        assertNull(restarted.gateway.stored.activeSessionId)
        assertFalse(restarted.gateway.stored.activeSessionPaused)
    }

    @Test
    fun `暂停态下清除过去日期不影响暂停标记与恢复`() = runBlocking {
        val pastRecord = v4DayRecord(
            v4Day(2026, 12, 5),
            listOf(v4Segment(v4Wall(2026, 12, 5, 9), V4_HOUR_MS, 50.0, 1.0)),
        )
        val first = v4Rig(
            v4Ledger(schedule = v4Schedule(listOf(v4Win(9, 12)), enabled = true, enabledFrom = dec8)),
            v4Wall(dec8, 9),
        )
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.pause())
        val sessionBefore = first.gateway.stored.sessions.single()
        first.gateway.stored = first.gateway.stored.copy(scheduleDays = listOf(pastRecord))

        val outcome = first.engine.clearDays(setOf(v4Day(2026, 12, 5)))

        assertTrue(outcome is com.realtimesalary.domain.DayClearOutcome.Cleared)
        assertTrue(first.gateway.stored.activeSessionPaused)
        assertEquals("进行中的暂停会话原样保留", sessionBefore, first.gateway.stored.sessions.single())
        assertNull(first.gateway.stored.sessions.single().endWallMs)
        assertEquals(sessionBefore.id, first.gateway.stored.activeSessionId)
        assertTrue("过去日期记录已移除", first.gateway.stored.scheduleDays.isEmpty())

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 12))
        restarted.engine.initialize()
        assertTrue(restarted.engine.uiState.value.recovery!!.paused)
        val decision = RecoveryPlanner.decide(restarted.engine.uiState.value.recovery!!)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    // ---------- 运行态恢复流程不变 ----------

    @Test
    fun `运行态被杀按原流程按建议时间结算`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.writeHeartbeat())

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 12))
        restarted.engine.initialize()
        val recovery = restarted.engine.uiState.value.recovery!!
        assertFalse(recovery.paused)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(
            listOf(
                RecoveryOption.SETTLE_AT_SUGGESTED,
                RecoveryOption.SETTLE_AT_NOW,
                RecoveryOption.DISCARD,
            ),
            decision.options,
        )

        assertEquals(OperationResult.Success, restarted.engine.resolveRecoveryAtSuggested())

        val session = restarted.gateway.stored.sessions.single()
        assertEquals(v4Wall(dec8, 10), session.endWallMs)
        assertEquals(V4_HOUR_MS, session.segments.sumOf { it.durationMs })
        assertFalse(restarted.gateway.stored.activeSessionPaused)
        assertEquals(TimerState.IDLE, restarted.engine.uiState.value.timerState)
    }

    @Test
    fun `运行态心跳异常时改为现在只改结束时间不补时长`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.writeHeartbeat())

        val observedWall = v4Wall(dec8, 10) + 25 * V4_HOUR_MS
        val restarted = v4Rig(first.gateway.stored, observedWall)
        restarted.engine.initialize()
        val recovery = restarted.engine.uiState.value.recovery!!
        assertFalse(recovery.paused)
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertEquals(listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD), decision.options)

        assertEquals(OperationResult.Success, restarted.engine.resolveRecoveryAtNow())

        val session = restarted.gateway.stored.sessions.single()
        assertEquals(observedWall, session.endWallMs)
        assertEquals("只保留已记录的 1 小时，不把最后心跳之后计入", V4_HOUR_MS, session.segments.sumOf { it.durationMs })
        assertFalse(restarted.gateway.stored.activeSessionPaused)
    }

    @Test
    fun `运行态恢复不接受继续计时与结束本次`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.writeHeartbeat())
        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 12))
        restarted.engine.initialize()

        assertTrue(restarted.engine.resumeRecoveredPausedSession() is OperationResult.Failed)
        assertTrue(restarted.engine.endRecoveredPausedSession() is OperationResult.Failed)
        assertEquals(TimerState.PAUSED, restarted.engine.uiState.value.timerState)
        assertNotNull(restarted.engine.uiState.value.recovery)
    }

    // ---------- RecoveryFormat 文案 ----------

    @Test
    fun `暂停态正文与选项文案说明暂停期间不计入`() {
        val recovery = info(paused = true).copy(
            recordedElapsedMs = 5_400_000L, // 01:30:00
        )
        val decision = RecoveryPlanner.decide(recovery)

        val message = RecoveryFormat.recoveryMessage(recovery, decision, V4_ZONE)
        assertTrue(message.contains("暂停状态下被关闭"))
        assertTrue(message.contains("已记录 01:30:00 的工时"))
        assertTrue(message.contains("暂停期间不计入"))
        assertTrue(message.contains("继续计时"))
        assertTrue(message.contains("结束本次"))

        assertEquals("继续计时", RecoveryFormat.optionLabel(RecoveryOption.RESUME))
        assertEquals("结束本次", RecoveryFormat.optionLabel(RecoveryOption.END_PAUSED))
        assertEquals("丢弃本次", RecoveryFormat.optionLabel(RecoveryOption.DISCARD))
        assertEquals(
            "从现在开始新的分段，暂停期间不计入工时",
            RecoveryFormat.optionDescription(decision, RecoveryOption.RESUME, V4_ZONE),
        )
        assertEquals(
            "结束时间取暂停时刻，保留已记录的工时",
            RecoveryFormat.optionDescription(decision, RecoveryOption.END_PAUSED, V4_ZONE),
        )
        assertEquals(
            "删除这次会话，不计入统计",
            RecoveryFormat.optionDescription(decision, RecoveryOption.DISCARD, V4_ZONE),
        )
        assertEquals(RecoveryFormat.RECOVERY_TITLE, "发现未结束的计时")
    }
}
