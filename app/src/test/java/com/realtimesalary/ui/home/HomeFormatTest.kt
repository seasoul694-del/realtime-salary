package com.realtimesalary.ui.home

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.TimerState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.2 十项的展示口径检查：数值全部由纯函数算出，测试直接比对文案。
 */
class HomeFormatTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private val today: LocalDate = LocalDate.of(2026, 12, 8)

    @Test
    fun dateLabelShowsMonthDayAndWeek() {
        assertEquals("12月8日 星期二", HomeFormat.dateLabel(today))
        assertEquals("1月1日 星期四", HomeFormat.dateLabel(LocalDate.of(2026, 1, 1)))
    }

    @Test
    fun modeLabelsMatchFourModes() {
        assertEquals("时薪制", HomeFormat.modeLabel(PayMode.HOURLY))
        assertEquals("日薪制", HomeFormat.modeLabel(PayMode.DAILY))
        assertEquals("月薪制", HomeFormat.modeLabel(PayMode.MONTHLY))
        assertEquals("年薪制", HomeFormat.modeLabel(PayMode.YEARLY))
        assertEquals(listOf("时薪", "日薪", "月薪", "年薪"), PayMode.entries.map { HomeFormat.modeShortLabel(it) })
    }

    @Test
    fun multiplierLabelsUseOneDecimal() {
        assertEquals("1.0×", HomeFormat.multiplierLabel(1.0))
        assertEquals("1.5×", HomeFormat.multiplierLabel(1.5))
        assertEquals("3.0×", HomeFormat.multiplierLabel(3.0))
        assertEquals("已切换为 1.5 倍", HomeFormat.multiplierNotice(1.5))
    }

    @Test
    fun moneyUsesHalfUpAndCurrencySymbol() {
        assertEquals("¥506.33", HomeFormat.money(506.32911392405066, 2))
        assertEquals("¥0.00", HomeFormat.money(0.0, 2))
        assertEquals("¥63.291", HomeFormat.money(63.29113924050633, 3))
        assertEquals("¥0.0176", HomeFormat.money(63.29113924050633 / 3600.0, 4))
    }

    @Test
    fun idleWithoutSessionShowsTwoDecimalZero() {
        assertEquals(
            "0.00",
            HomeFormat.mainAmount(
                timerState = TimerState.IDLE,
                primaryIsToday = false,
                sessionAmount = 0.0,
                todayAmount = 0.0,
                decimals = 4,
            ),
        )
    }

    @Test
    fun mainAmountSwitchesBetweenSessionAndToday() {
        val sessionText = HomeFormat.mainAmount(
            timerState = TimerState.RUNNING,
            primaryIsToday = false,
            sessionAmount = 123.456,
            todayAmount = 506.33,
            decimals = 2,
        )
        assertEquals("123.46", sessionText)
        val todayText = HomeFormat.mainAmount(
            timerState = TimerState.RUNNING,
            primaryIsToday = true,
            sessionAmount = 123.456,
            todayAmount = 506.33,
            decimals = 2,
        )
        assertEquals("506.33", todayText)
        assertEquals("本次已赚", HomeFormat.mainAmountLabel(false))
        assertEquals("今日累计", HomeFormat.mainAmountLabel(true))
    }

    @Test
    fun clockUsesHoursMinutesSeconds() {
        assertEquals("00:00:00", HomeFormat.clock(0L))
        assertEquals("01:02:03", HomeFormat.clock(3_723_000L))
        assertEquals("100:00:00", HomeFormat.clock(360_000_000L))
        assertEquals("00:00:00", HomeFormat.clock(-5_000L))
    }

    @Test
    fun hoursMinutesFloorToMinute() {
        assertEquals("0:00", HomeFormat.hoursMinutes(0L))
        assertEquals("1:23", HomeFormat.hoursMinutes(83L * 60_000L))
        assertEquals("8:00", HomeFormat.hoursMinutes(8L * 3_600_000L))
        assertEquals("8:00", HomeFormat.targetHours(8.0))
        assertEquals("0:30", HomeFormat.targetHours(0.5))
        assertEquals("0:00", HomeFormat.targetHours(0.0))
    }

    @Test
    fun percentFloorsAndAllowsOverHundred() {
        assertEquals(17, HomeFormat.percent(83L * 60_000L, 8.0))
        assertEquals("17%", HomeFormat.percentText(83L * 60_000L, 8.0))
        assertEquals(0, HomeFormat.percent(0L, 8.0))
        assertEquals(150, HomeFormat.percent(12L * 3_600_000L, 8.0))
        assertEquals(0, HomeFormat.percent(0L, 0.0))
    }

    @Test
    fun progressFractionCapsAtOne() {
        assertEquals(0.1729f, HomeFormat.progressFraction(83L * 60_000L, 8.0), 0.0002f)
        assertEquals(1f, HomeFormat.progressFraction(12L * 3_600_000L, 8.0), 0f)
        assertEquals(0f, HomeFormat.progressFraction(0L, 8.0), 0f)
        assertEquals(0f, HomeFormat.progressFraction(1_000L, 0.0), 0f)
    }

    @Test
    fun remainingAmountNeverNegative() {
        assertEquals(382.88, HomeFormat.remainingAmount(506.33, 123.45), 0.0001)
        assertEquals(0.0, HomeFormat.remainingAmount(100.0, 150.0), 0.0)
    }

    @Test
    fun todayRecordsTakeThreeLatestByStartTime() {
        val s1 = session("s1", at(9, 0), at(12, 0), segment(at(9, 0), 180))
        val s2 = session("s2", at(13, 30), at(14, 20), segment(at(13, 30), 50, multiplier = 1.5))
        val s5 = session("s5", at(7, 0), at(7, 30), segment(at(7, 0), 30))
        val s4 = session("s4", at(8, 0), null, segment(at(8, 0), 0))
        val records = HomeFormat.todayRecords(listOf(s1, s2, s5, s4), today, zone, decimals = 2)
        assertEquals(listOf("s2", "s1", "s4"), records.map { it.sessionId })
        assertEquals(3, records.size)
    }

    @Test
    fun inProgressRecordShowsNowAndRunningLabel() {
        val active = session("active", at(8, 0), null, segment(at(8, 0), 0))
        val record = HomeFormat.todayRecords(listOf(active), today, zone, decimals = 2).single()
        assertTrue(record.inProgress)
        assertEquals("现在", record.endText)
        assertEquals("进行中", record.amountText)
        assertEquals("08:00", record.startText)
    }

    @Test
    fun finishedRecordFormatsAmountAndRange() {
        val s1 = session("s1", at(9, 0), at(12, 0), segment(at(9, 0), 180, rate = 60.0))
        val record = HomeFormat.todayRecords(listOf(s1), today, zone, decimals = 2).single()
        assertFalse(record.inProgress)
        assertEquals("09:00", record.startText)
        assertEquals("12:00", record.endText)
        assertEquals("¥180.00", record.amountText)
        assertEquals("1.0×", record.multiplierText)
    }

    @Test
    fun crossMidnightSessionCountsOnlyTodayPart() {
        val start = LocalDateTime.of(2026, 12, 7, 23, 0).atZone(zone).toInstant().toEpochMilli()
        val end = LocalDateTime.of(2026, 12, 8, 1, 0).atZone(zone).toInstant().toEpochMilli()
        val cross = WorkSession(
            id = "cross",
            dayKey = "2026-12-07",
            startWallMs = start,
            endWallMs = end,
            segments = listOf(
                Segment(startWallMs = start, durationMs = 120L * 60_000L, hourlyRate = 60.0, multiplier = 1.0),
            ),
        )
        val records = HomeFormat.todayRecords(listOf(cross), today, zone, decimals = 2)
        assertEquals(1, records.size)
        assertEquals("23:00", records[0].startText)
        assertEquals("01:00", records[0].endText)
        assertEquals("¥60.00", records[0].amountText)
    }

    @Test
    fun yesterdayOnlySessionIsExcluded() {
        val yesterday = LocalDateTime.of(2026, 12, 7, 9, 0)
        val start = yesterday.atZone(zone).toInstant().toEpochMilli()
        val end = yesterday.plusHours(1).atZone(zone).toInstant().toEpochMilli()
        val old = WorkSession(
            id = "old",
            dayKey = "2026-12-07",
            startWallMs = start,
            endWallMs = end,
            segments = listOf(
                Segment(startWallMs = start, durationMs = 60L * 60_000L, hourlyRate = 60.0, multiplier = 1.0),
            ),
        )
        assertTrue(HomeFormat.todayRecords(listOf(old), today, zone, decimals = 2).isEmpty())
    }

    @Test
    fun recordsCapAtThreeByDefaultLimit() {
        assertEquals(3, HomeFormat.TODAY_RECORD_LIMIT)
    }

    private fun at(hour: Int, minute: Int): Long =
        LocalDateTime.of(today, java.time.LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    private fun segment(
        start: Long,
        minutes: Long,
        rate: Double = 60.0,
        multiplier: Double = 1.0,
    ): Segment = Segment(
        startWallMs = start,
        durationMs = minutes * 60_000L,
        hourlyRate = rate,
        multiplier = multiplier,
    )

    private fun session(id: String, start: Long, end: Long?, segment: Segment): WorkSession {
        val dayKey = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString()
        return WorkSession(
            id = id,
            dayKey = dayKey,
            startWallMs = start,
            endWallMs = end,
            segments = listOf(segment),
        )
    }
}
