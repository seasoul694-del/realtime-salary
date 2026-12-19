package com.realtimesalary.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 6.2 启动恢复决策的纯 JVM 测试。
 *
 * 覆盖“三分支 + 两异常分支”的全部分支：心跳有效时三项，
 * 心跳在未来、超过 24 小时、缺失时只留两项，以及 24 小时与“此刻”两个边界。
 */
class RecoveryPlannerTest {

    private val startWall = 1_800_000_000_000L

    private val heartbeat = startWall + 5_400_000L

    private val observedAt = heartbeat + 600_000L

    private fun recovery(
        lastHeartbeatWallMs: Long = heartbeat,
        observedAtWallMs: Long = observedAt,
        suggestedEndWallMs: Long? = heartbeat,
        recordedElapsedMs: Long = 5_400_000L,
        paused: Boolean = false,
    ): RecoveryInfo = RecoveryInfo(
        sessionId = "session-1",
        dayKey = "2026-12-08",
        sessionStartWallMs = startWall,
        recordedElapsedMs = recordedElapsedMs,
        lastHeartbeatWallMs = lastHeartbeatWallMs,
        suggestedEndWallMs = suggestedEndWallMs,
        observedAtWallMs = observedAtWallMs,
        paused = paused,
    )

    @Test
    fun `心跳有效时提供三项并给出建议结束时间`() {
        val decision = RecoveryPlanner.decide(recovery())

        assertEquals(HeartbeatStatus.VALID, decision.status)
        assertTrue(decision.allowsSuggested)
        assertEquals(heartbeat, decision.suggestedEndWallMs)
        assertEquals(
            listOf(
                RecoveryOption.SETTLE_AT_SUGGESTED,
                RecoveryOption.SETTLE_AT_NOW,
                RecoveryOption.DISCARD,
            ),
            decision.options,
        )
        assertEquals(heartbeat, decision.lastHeartbeatWallMs)
        assertEquals(observedAt, decision.nowWallMs)
    }

    @Test
    fun `心跳在未来时只提供改为现在与丢弃`() {
        val future = observedAt + 3_600_000L
        val decision = RecoveryPlanner.decide(
            recovery(lastHeartbeatWallMs = future, suggestedEndWallMs = null),
        )

        assertEquals(HeartbeatStatus.IN_FUTURE, decision.status)
        assertFalse(decision.allowsSuggested)
        assertNull(decision.suggestedEndWallMs)
        assertEquals(
            listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    @Test
    fun `心跳超过二十四小时时只提供改为现在与丢弃`() {
        val decision = RecoveryPlanner.decide(
            recovery(lastHeartbeatWallMs = observedAt - RecoveryPlanner.WINDOW_MS - 1L, suggestedEndWallMs = null),
        )

        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertFalse(decision.allowsSuggested)
        assertNull(decision.suggestedEndWallMs)
        assertEquals(
            listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    @Test
    fun `心跳恰好二十四小时仍算有效`() {
        val decision = RecoveryPlanner.decide(
            recovery(
                lastHeartbeatWallMs = observedAt - RecoveryPlanner.WINDOW_MS,
                suggestedEndWallMs = observedAt - RecoveryPlanner.WINDOW_MS,
            ),
        )

        assertEquals(HeartbeatStatus.VALID, decision.status)
        assertTrue(decision.allowsSuggested)
    }

    @Test
    fun `心跳恰好等于当前时间仍算有效`() {
        val decision = RecoveryPlanner.decide(recovery(lastHeartbeatWallMs = observedAt))

        assertEquals(HeartbeatStatus.VALID, decision.status)
        assertEquals(observedAt, decision.suggestedEndWallMs)
    }

    @Test
    fun `没有心跳记录时按异常处理`() {
        val decision = RecoveryPlanner.decide(
            recovery(lastHeartbeatWallMs = 0L, suggestedEndWallMs = null),
        )

        assertEquals(HeartbeatStatus.MISSING, decision.status)
        assertEquals(
            listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD),
            decision.options,
        )
        assertEquals(HeartbeatStatus.MISSING, RecoveryPlanner.heartbeatStatus(-1L, observedAt))
    }

    @Test
    fun `决策默认以引擎检测到恢复的时刻为当前时间`() {
        // 传入的 observedAt 距心跳 10 分钟，属于有效；若改用“现在”而不管 observedAt，
        // 结果会随测试运行时间漂移，这里固定断言默认取 observedAt。
        val decision = RecoveryPlanner.decide(recovery())

        assertEquals(observedAt, decision.nowWallMs)
        assertEquals(HeartbeatStatus.VALID, decision.status)
    }

    @Test
    fun `每个选项的结束时间符合 6_2 的口径`() {
        val decision = RecoveryPlanner.decide(recovery())

        assertEquals(heartbeat, RecoveryPlanner.endWallMsFor(decision, RecoveryOption.SETTLE_AT_SUGGESTED))
        assertEquals(observedAt, RecoveryPlanner.endWallMsFor(decision, RecoveryOption.SETTLE_AT_NOW))
        assertNull(RecoveryPlanner.endWallMsFor(decision, RecoveryOption.DISCARD))
    }

    @Test
    fun `异常分支下改为现在的结束时间就是当前时间`() {
        val future = observedAt + 3_600_000L
        val decision = RecoveryPlanner.decide(
            recovery(lastHeartbeatWallMs = future, suggestedEndWallMs = null),
        )

        assertEquals(observedAt, RecoveryPlanner.endWallMsFor(decision, RecoveryOption.SETTLE_AT_NOW))
        assertEquals(2, decision.options.size)
    }

    @Test
    fun `暂停态被关闭时固定提供继续计时 结束本次 丢弃三项`() {
        // 2026-12-20：暂停态恢复不再按心跳状态分岔，也不提供会把暂停期间计成工时的「改为现在」。
        val decision = RecoveryPlanner.decide(recovery(paused = true))

        assertTrue(decision.paused)
        assertFalse(decision.allowsSuggested)
        assertEquals(
            listOf(
                RecoveryOption.RESUME,
                RecoveryOption.END_PAUSED,
                RecoveryOption.DISCARD,
            ),
            decision.options,
        )
        assertEquals(heartbeat, RecoveryPlanner.endWallMsFor(decision, RecoveryOption.END_PAUSED))
        assertNull(RecoveryPlanner.endWallMsFor(decision, RecoveryOption.RESUME))
    }

    @Test
    fun `暂停态下心跳异常也提供同样三项`() {
        val future = observedAt + 3_600_000L
        val decision = RecoveryPlanner.decide(
            recovery(lastHeartbeatWallMs = future, suggestedEndWallMs = null, paused = true),
        )

        assertEquals(HeartbeatStatus.IN_FUTURE, decision.status)
        assertEquals(
            listOf(RecoveryOption.RESUME, RecoveryOption.END_PAUSED, RecoveryOption.DISCARD),
            decision.options,
        )
    }

    @Test
    fun `非暂停态的决策 paused 标记为 false`() {
        assertFalse(RecoveryPlanner.decide(recovery()).paused)
    }

    @Test
    fun `窗口常量与引擎保持一致`() {
        assertEquals(SessionEngine.RECOVERY_WINDOW_MS, RecoveryPlanner.WINDOW_MS)
        assertEquals(24L * 60L * 60L * 1000L, RecoveryPlanner.WINDOW_MS)
    }
}
