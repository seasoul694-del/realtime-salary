package com.realtimesalary.ui.stats

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.StatsAggregator
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 4.4 与 8.1、8.2 的展示口径检查：年月标题、行内日期星期、工时到分钟、金额与倍率文案、
 * 分段起止时间、条纹比例、月份加减。
 */
class StatsFormatTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 排期读数样例统一取的今日，与设计文档 2.3、6.1、8.4 的样例日期一致。 */
    private val TODAY: LocalDate = LocalDate.of(2026, 12, 11)

    /** 设计文档 2.3 的排期时薪 H_eff，M = 10000、p = 21.75、x = 2、W = 8 小时。 */
    private val H_EFF: Double = 63.29113924050633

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

    // ---------- 排期模式的每秒实时同步，设计文档 8.2 与 8.4 ----------

    /** 指定整数分的单日读数，用于月合计与日均的取整口径检查。 */
    private fun dayOf(date: LocalDate, amountCents: Long): StatsAggregator.DayStat = StatsAggregator.DayStat(
        dayKey = date.toString(),
        date = date,
        durationMs = 0L,
        amount = amountCents / 100.0,
        roundedAmount = amountCents / 100.0,
        amountCents = amountCents,
        isHighest = false,
        barFraction = 0f,
        segments = emptyList(),
    )

    /** 设计文档 2.3 的基准设定：M = 10000、p = 21.75、x = 2、h = 8。 */
    private fun scheduleSettings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    /** 设计文档 2.3 的基准排期：09:00-12:00 倍率 1.0 与 13:00-18:00 倍率 1.5，W = 8 小时。 */
    private fun baseSchedule(): WorkSchedule = WorkSchedule(
        windows = listOf(
            ScheduleWindow(540, 720, 1.0),
            ScheduleWindow(780, 1080, 1.5),
        ),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private fun atMs(hour: Int, minute: Int, day: Int = 11): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun wire(startHour: Int, durationMs: Long, multiplier: Double): Segment = Segment(
        startWallMs = atMs(startHour, 0),
        durationMs = durationMs,
        hourlyRate = H_EFF,
        multiplier = multiplier,
    )

    @Test
    fun settledScheduleAmountSumsTodaysWires() {
        val records = listOf(
            ScheduleDayRecord(
                dayKey = "2026-12-11",
                wires = listOf(
                    wire(9, 3L * 3_600_000L, 1.0),
                    wire(13, 45L * 60_000L, 1.5),
                ),
            ),
            // 其他日期的记录不参与今日金额。
            ScheduleDayRecord(dayKey = "2026-12-10", wires = listOf(wire(9, 3_600_000L, 1.0))),
        )
        assertEquals(261.0759493670886, StatsFormat.settledScheduleAmount(records, TODAY), 1e-9)
    }

    @Test
    fun settledScheduleAmountIsZeroWithoutRecordOrWhenVoided() {
        assertEquals(0.0, StatsFormat.settledScheduleAmount(emptyList(), TODAY), 0.0)
        val voided = listOf(ScheduleDayRecord(dayKey = "2026-12-11", wires = emptyList(), voided = true))
        assertEquals(0.0, StatsFormat.settledScheduleAmount(voided, TODAY), 0.0)
    }

    @Test
    fun todayDisplayAmountReplacesOnlyTheSettledSchedulePart() {
        // 基准聚合 150（含 100 已落盘排期与 50 实时会话），此刻排期实时值 261.0759493670886。
        assertEquals(
            311.0759493670886,
            StatsFormat.todayDisplayAmount(150.0, 100.0, 261.0759493670886),
            1e-9,
        )
        // 今日作废后此刻的排期金额是 0，只剩实时会话那部分。
        assertEquals(50.0, StatsFormat.todayDisplayAmount(150.0, 100.0, 0.0), 1e-9)
        // null 表示今天不该有排期实时值，直接返回基准聚合值。
        assertEquals(150.0, StatsFormat.todayDisplayAmount(150.0, 100.0, null), 0.0)
    }

    @Test
    fun liveScheduleAmountAt1345MatchesDesignSample() {
        val amount = StatsFormat.liveScheduleAmount(
            nowWallMs = atMs(13, 45),
            today = TODAY,
            schedule = baseSchedule(),
            hourlyRate = H_EFF,
            voided = false,
            zoneId = zone,
        )
        assertEquals(261.0759493670886, amount ?: Double.NaN, 1e-9)
    }

    @Test
    fun liveScheduleAmountAt0930MatchesDesignSample() {
        val amount = StatsFormat.liveScheduleAmount(
            nowWallMs = atMs(9, 30),
            today = TODAY,
            schedule = baseSchedule(),
            hourlyRate = H_EFF,
            voided = false,
            zoneId = zone,
        )
        assertEquals(31.645569620253166, amount ?: Double.NaN, 1e-9)
    }

    @Test
    fun liveScheduleAmountIsNullWhenScheduleCannotApply() {
        // 排期未启用。
        assertNull(
            StatsFormat.liveScheduleAmount(
                atMs(13, 45), TODAY, baseSchedule().copy(enabled = false), H_EFF, false, zone,
            ),
        )
        // 算不出 H_eff。
        assertNull(StatsFormat.liveScheduleAmount(atMs(13, 45), TODAY, baseSchedule(), null, false, zone))
        // 墙钟已经跨日，今日行必须冻结在已落盘口径。
        assertNull(StatsFormat.liveScheduleAmount(atMs(0, 30, day = 12), TODAY, baseSchedule(), H_EFF, false, zone))
        // 今天早于排期启用日。
        assertNull(
            StatsFormat.liveScheduleAmount(
                atMs(13, 45),
                LocalDate.of(2026, 11, 30),
                baseSchedule(),
                H_EFF,
                false,
                zone,
            ),
        )
    }

    @Test
    fun liveScheduleAmountIsZeroForVoidedDay() {
        val amount = StatsFormat.liveScheduleAmount(atMs(13, 45), TODAY, baseSchedule(), H_EFF, true, zone)
        assertEquals(0.0, amount ?: Double.NaN, 0.0)
    }

    @Test
    fun liveScheduleAmountCountsPreviousDayTailOnlyAfterFirstDay() {
        // 22:00-02:00，W = 4 小时，00:30 的当日金额由昨日溢出到本日的半小时构成。
        val crossMidnight = WorkSchedule(
            windows = listOf(ScheduleWindow(1320, 120, 1.0)),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        val hourly = ScheduleCalculator.rates(scheduleSettings(), crossMidnight).hourlyRate
        val withTail = StatsFormat.liveScheduleAmount(atMs(0, 30), TODAY, crossMidnight, hourly, false, zone)
        assertEquals(hourly * 0.5, withTail ?: Double.NaN, 1e-9)

        // 启用排期的第一日没有昨日窗口，凌晨那半小时不能凭空多算。
        val firstDay = LocalDate.of(2026, 12, 1)
        val withoutTail = StatsFormat.liveScheduleAmount(
            nowWallMs = LocalDateTime.of(2026, 12, 1, 0, 30).atZone(zone).toInstant().toEpochMilli(),
            today = firstDay,
            schedule = crossMidnight,
            hourlyRate = hourly,
            voided = false,
            zoneId = zone,
        )
        assertEquals(0.0, withoutTail ?: Double.NaN, 1e-9)
    }

    @Test
    fun centsHelpersFollowHalfUp() {
        assertEquals(50633L, StatsFormat.centsOf(506.32911392405066))
        assertEquals(26108L, StatsFormat.centsOf(261.0759493670886))
        assertEquals(0L, StatsFormat.centsOf(Double.NaN))
        // 这三个值若写成 `roundToCents(amount) * 100.0` 再截断会少一分：
        // 1.15 * 100 的双精度结果是 114.99999999999999。
        assertEquals(115L, StatsFormat.centsOf(1.15))
        assertEquals(29L, StatsFormat.centsOf(0.29))
        assertEquals(101L, StatsFormat.centsOf(1.005))
        assertEquals(261.08, StatsFormat.amountOfCents(26108L), 1e-12)
        assertEquals(193830L, StatsFormat.totalCents(167722L, 26108L))
    }

    @Test
    fun centsExceptSkipsToday() {
        val days = listOf(
            dayOf(LocalDate.of(2026, 12, 11), 26108L),
            dayOf(LocalDate.of(2026, 12, 10), 66456L),
            dayOf(LocalDate.of(2026, 12, 9), 50633L),
        )
        assertEquals(117089L, StatsFormat.centsExcept(days, "2026-12-11"))
        // 今日不在该月时等于全部日期之和。
        assertEquals(143197L, StatsFormat.centsExcept(days, "2026-12-30"))
    }

    @Test
    fun dailyAverageDividesLiveTotalByAttendance() {
        assertEquals(484.575, StatsFormat.dailyAverageOf(193830L, 4), 1e-9)
        assertEquals("¥484.58", StatsFormat.money(StatsFormat.dailyAverageOf(193830L, 4), 2))
        assertEquals(0.0, StatsFormat.dailyAverageOf(193830L, 0), 0.0)
    }

    @Test
    fun monthTotalMatchesDesignSampleAfterReplacingTodayWithLiveAmount() {
        val days = listOf(
            dayOf(LocalDate.of(2026, 12, 11), 26108L), // 已落盘 261.08，本次被实时读数替换
            dayOf(LocalDate.of(2026, 12, 10), 66456L),
            dayOf(LocalDate.of(2026, 12, 9), 50633L),
            dayOf(LocalDate.of(2026, 12, 8), 50633L),
        )
        val other = StatsFormat.centsExcept(days, "2026-12-11")
        // 12-11 的实时读数 = 排期 261.0759493670886 + 实时会话 126.58227848101266。
        val liveCents = StatsFormat.centsOf(387.65822784810126)
        val total = StatsFormat.totalCents(other, liveCents)
        assertEquals(206488L, total)
        assertEquals("¥2064.88", StatsFormat.money(StatsFormat.amountOfCents(total), 2))
    }
}
