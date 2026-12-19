package com.realtimesalary.ui.home

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * 首页切换锁定在「当天已清除」时的判定，对应 2026-12-19 主人裁决。
 *
 * 此前判定只看当前时刻是否在工作段内。上班时段里清除了今天，排期页明明显示 0.00、什么都没记，
 * 却要等本段下班才能切到实时页，与设计文档「作废后可用实时页手动计费」的说法矛盾。
 */
class ScheduleLockClearedDayTest {

    /** 工作日 09:00-12:00 一段。 */
    private val schedule = WorkSchedule(
        windows = listOf(ScheduleWindow(540, 720, 1.0)),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private val inside = ScheduleCalculator.position(LocalDateTime.of(2026, 12, 18, 10, 0), schedule)
    private val outside = ScheduleCalculator.position(LocalDateTime.of(2026, 12, 18, 14, 0), schedule)

    @Test
    fun `未清除时工作段内拒绝切到实时页`() {
        val decision = ScheduleLock.decide(HomeMode.REALTIME, inside, realtimeSessionActive = false, schedule = schedule)

        assertTrue(decision is ScheduleLock.Decision.BlockedByWorkWindow)
    }

    @Test
    fun `当天已清除时工作段内也允许切到实时页`() {
        val decision = ScheduleLock.decide(
            HomeMode.REALTIME,
            inside,
            realtimeSessionActive = false,
            schedule = schedule,
            todayVoided = true,
        )

        assertEquals(ScheduleLock.Decision.Allow, decision)
    }

    @Test
    fun `已清除不影响切往排期页的判定`() {
        assertEquals(
            ScheduleLock.Decision.BlockedByRealtimeSession,
            ScheduleLock.decide(
                HomeMode.SCHEDULE,
                inside,
                realtimeSessionActive = true,
                schedule = schedule,
                todayVoided = true,
            ),
        )
        assertEquals(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(
                HomeMode.SCHEDULE,
                inside,
                realtimeSessionActive = false,
                schedule = schedule,
                todayVoided = true,
            ),
        )
    }

    @Test
    fun `工作段外无论是否清除都允许`() {
        assertEquals(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(HomeMode.REALTIME, outside, realtimeSessionActive = false, schedule = schedule),
        )
        assertEquals(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(
                HomeMode.REALTIME,
                outside,
                realtimeSessionActive = false,
                schedule = schedule,
                todayVoided = true,
            ),
        )
    }
}
