package com.realtimesalary.ui.stats

import com.realtimesalary.domain.StatsAggregator
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 4.4 与 8.1、8.2 的展示口径检查：年月标题、行内日期星期、工时到分钟、金额与倍率文案、
 * 分段起止时间、条纹比例、月份加减。
 */
class StatsFormatTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    @Test
    fun monthLabelUsesChineseYearAndMonth() {
        assertEquals("2026年12月", StatsFormat.monthLabel(StatsFormat.MonthPeriod(2026, 12)))
        assertEquals("2027年1月", StatsFormat.monthLabel(StatsFormat.MonthPeriod(2027, 1)))
    }

    @Test
    fun monthSwitchCrossesYearBoundary() {
        assertEquals(StatsFormat.MonthPeriod(2025, 12), StatsFormat.MonthPeriod(2026, 1).previous())
        assertEquals(StatsFormat.MonthPeriod(2027, 1), StatsFormat.MonthPeriod(2026, 12).next())
        assertEquals(StatsFormat.MonthPeriod(2026, 11), StatsFormat.MonthPeriod(2026, 12).previous())
        assertEquals(StatsFormat.MonthPeriod(2026, 2), StatsFormat.MonthPeriod(2026, 1).next())
    }

    @Test(expected = IllegalArgumentException::class)
    fun monthPeriodRejectsInvalidMonth() {
        StatsFormat.MonthPeriod(2026, 0)
    }

    @Test
    fun dateShortShowsMonthDayAndWeekday() {
        assertEquals("12-08 周二", StatsFormat.dateShort(LocalDate.of(2026, 12, 8)))
        assertEquals("12-07 周一", StatsFormat.dateShort(LocalDate.of(2026, 12, 7)))
        assertEquals("01-01 周四", StatsFormat.dateShort(LocalDate.of(2026, 1, 1)))
    }

    @Test
    fun hoursDisplayedToMinute() {
        assertEquals("0:00", StatsFormat.hoursMinutes(0L))
        assertEquals("1:23", StatsFormat.hoursMinutes(83L * 60_000L))
        assertEquals("158:24", StatsFormat.hoursMinutes(158L * 3_600_000L + 24L * 60_000L))
        assertEquals("8:00", StatsFormat.hoursMinutes(8L * 3_600_000L))
        assertEquals("0:00", StatsFormat.hoursMinutes(-1_000L))
    }

    @Test
    fun moneyUsesHalfUpAndCurrencySymbol() {
        assertEquals("¥506.33", StatsFormat.money(506.32911392405066, 2))
        assertEquals("¥0.00", StatsFormat.money(0.0, 2))
        assertEquals("¥63.291", StatsFormat.money(63.29113924050633, 3))
    }

    @Test
    fun multiplierTextKeepsOneDecimal() {
        assertEquals("1.0×", StatsFormat.multiplierText(1.0))
        assertEquals("1.5×", StatsFormat.multiplierText(1.5))
        assertEquals("3.0×", StatsFormat.multiplierText(3.0))
    }

    @Test
    fun timeRangeShowsStartAndEnd() {
        val start = LocalDate.of(2026, 12, 8).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val end = LocalDate.of(2026, 12, 8).atTime(12, 5).atZone(zone).toInstant().toEpochMilli()
        assertEquals("09:00 - 12:05", StatsFormat.timeRange(start, end, zone))
    }

    @Test
    fun barFractionFollowsHighestDay() {
        assertEquals(1f, StatsFormat.barFraction(100L, 100L), 0f)
        assertEquals(0.5f, StatsFormat.barFraction(50L, 100L), 0f)
        assertEquals(0f, StatsFormat.barFraction(0L, 100L), 0f)
        assertEquals(0f, StatsFormat.barFraction(0L, 0L), 0f)
        assertEquals(1f, StatsFormat.barFraction(150L, 100L), 0f)
    }

    @Test
    fun currentMonthListsDaysUpToTodayOnly() {
        val today = LocalDate.of(2026, 12, 8)
        val period = StatsFormat.MonthPeriod(2026, 12)
        // 聚合器返回日期倒序，这里保持同样的顺序，验证过滤后今天仍在最上方。
        val days = (31 downTo 1).map { day(LocalDate.of(2026, 12, it)) }
        val visible = StatsFormat.visibleDays(days, period, today)
        assertEquals(8, visible.size)
        assertEquals("2026-12-08", visible.first().dayKey)
        assertEquals("2026-12-01", visible.last().dayKey)
    }

    @Test
    fun pastMonthListsWholeMonth() {
        val today = LocalDate.of(2026, 12, 8)
        val period = StatsFormat.MonthPeriod(2026, 11)
        val days = (1..30).map { day(LocalDate.of(2026, 11, it)) }
        assertEquals(30, StatsFormat.visibleDays(days, period, today).size)
    }

    @Test
    fun otherMonthsAreNotTrimmedByToday() {
        val today = LocalDate.of(2026, 12, 8)
        val days = (1..31).map { day(LocalDate.of(2027, 1, it)) }
        val visible = StatsFormat.visibleDays(days, StatsFormat.MonthPeriod(2027, 1), today)
        assertEquals(31, visible.size)
    }

    private fun day(date: LocalDate): StatsAggregator.DayStat = StatsAggregator.DayStat(
        dayKey = date.toString(),
        date = date,
        durationMs = 0L,
        amount = 0.0,
        roundedAmount = 0.0,
        amountCents = 0L,
        isHighest = false,
        barFraction = 0f,
        segments = emptyList(),
    )
}
