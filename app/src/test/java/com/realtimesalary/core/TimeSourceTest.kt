package com.realtimesalary.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时钟双源与 3.8 异常规则的纯 JVM 测试。
 *
 * 覆盖：正常单调计时、系统时间回拨（UT-13）、漂移阈值边界、设备重启改用墙钟差值、
 * 重启同时墙钟回拨时不出负时长。
 */
class TimeSourceTest {

    private val wallBase = 1_800_000_000_000L
    private val elapsedBase = 5_000_000L

    private fun reading(wallMs: Long, elapsedMs: Long) = ClockReading(wallMs, elapsedMs)

    @Test
    fun `正常计时使用单调时钟差值`() {
        val anchor = reading(wallBase, elapsedBase)
        val now = reading(wallBase + 60_000L, elapsedBase + 60_000L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertEquals(60_000L, duration.durationMs)
        assertEquals(ClockGuard.Basis.MONOTONIC, duration.basis)
        assertEquals(0L, duration.driftMs)
        assertFalse(duration.rebootDetected)
        assertNull(duration.warning)
    }

    @Test
    fun `锚点与读数相同时长与漂移均为零`() {
        val anchor = reading(wallBase, elapsedBase)

        val duration = ClockGuard.durationSince(anchor, anchor)

        assertEquals(0L, duration.durationMs)
        assertEquals(0L, duration.driftMs)
        assertNull(duration.warning)
    }

    @Test
    fun `墙钟被回拨一小时后时长仍按单调时钟`() {
        val anchor = reading(wallBase, elapsedBase)
        // 单调时钟走了 1 小时，墙钟反向退 1 小时，差值为 2 小时，超过 5 分钟阈值。
        val now = reading(wallBase - 3_600_000L, elapsedBase + 3_600_000L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertEquals(3_600_000L, duration.durationMs)
        assertEquals(ClockGuard.Basis.MONOTONIC, duration.basis)
        assertEquals(7_200_000L, duration.driftMs)
        assertEquals(ClockGuard.DRIFT_WARNING, duration.warning)
    }

    @Test
    fun `漂移恰好五分钟不提示，超过一毫秒提示`() {
        val anchor = reading(wallBase, elapsedBase)
        // 墙钟比单调时钟多走 5 分钟，恰好在阈值上，不提示。
        val atThreshold = reading(wallBase + 300_000L + 60_000L, elapsedBase + 60_000L)
        assertNull(ClockGuard.durationSince(anchor, atThreshold).warning)

        // 再多 1 毫秒即超过阈值，提示。
        val overThreshold = reading(wallBase + 300_001L + 60_000L, elapsedBase + 60_000L)
        assertEquals(
            ClockGuard.DRIFT_WARNING,
            ClockGuard.durationSince(anchor, overThreshold).warning,
        )
    }

    @Test
    fun `单调时钟读数变小判定为设备重启并改用墙钟差值`() {
        val anchor = reading(wallBase, elapsedBase)
        // 重启后 elapsedRealtime 从 30 秒处重新计数，墙钟已过去 40 分钟。
        val now = reading(wallBase + 2_400_000L, 30_000L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertTrue(ClockGuard.isRebooted(anchor, now))
        assertEquals(2_400_000L, duration.durationMs)
        assertEquals(ClockGuard.Basis.WALL_CLOCK, duration.basis)
        assertTrue(duration.rebootDetected)
        assertEquals(ClockGuard.REBOOT_WARNING, duration.warning)
    }

    @Test
    fun `单调时钟归零同样判定为设备重启`() {
        val anchor = reading(wallBase, elapsedBase)
        val now = reading(wallBase + 600_000L, 0L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertEquals(ClockGuard.Basis.WALL_CLOCK, duration.basis)
        assertEquals(600_000L, duration.durationMs)
    }

    @Test
    fun `重启时墙钟同时回拨，时长按零处理不出现负数`() {
        val anchor = reading(wallBase, elapsedBase)
        val now = reading(wallBase - 600_000L, 10_000L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertEquals(0L, duration.durationMs)
        assertEquals(ClockGuard.Basis.WALL_CLOCK, duration.basis)
    }

    @Test
    fun `墙钟前跳超过五分钟给提示但不影响单调时长`() {
        val anchor = reading(wallBase, elapsedBase)
        val now = reading(wallBase + 60_000L + 600_000L, elapsedBase + 60_000L)

        val duration = ClockGuard.durationSince(anchor, now)

        assertEquals(60_000L, duration.durationMs)
        assertEquals(ClockGuard.DRIFT_WARNING, duration.warning)
    }
}
