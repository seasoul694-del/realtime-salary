package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8.1 聚合口径与 UT-10 的逐条检查：跨零点拆分、先取整到分再求和、出勤天数、最高单日、空月、
 * 以及 4.4 第 7 项展开行需要的当日分段明细。
 */
class StatsAggregatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0,
    ): Long = LocalDateTime.of(year, month, day, hour, minute, second)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

    private fun settings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 0,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun ledger(sessions: List<WorkSession>): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings(),
        sessions = sessions,
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
    )

    private fun segment(startWallMs: Long, durationMs: Long, rate: Double, multiplier: Double = 1.0): Segment =
        Segment(
            startWallMs = startWallMs,
            durationMs = durationMs,
            hourlyRate = rate,
            multiplier = multiplier,
        )

    private fun session(
        id: String,
        startWallMs: Long,
        endWallMs: Long?,
        vararg segments: Segment,
    ): WorkSession = WorkSession(
        id = id,
        dayKey = Instant.ofEpochMilli(startWallMs).atZone(zone).toLocalDate().toString(),
        startWallMs = startWallMs,
        endWallMs = endWallMs,
        segments = segments.toList(),
    )

    /** 时薪取 3600 时，金额（元）在数值上等于时长的秒数，便于构造边界。 */
    private fun millisForAmount(amountYuan: Double): Long = (amountYuan * 1000.0).toLong()

    @Test
    fun monthTotalEqualsSumOfRoundedDailyAmounts() {
        // 每天 1.005 元，单日取整到分得 1.01，两日合计 2.02；未取整的原始之和为 2.01。
        val day1 = session(
            "a",
            at(2026, 12, 1, 9, 0),
            at(2026, 12, 1, 9, 1),
            segment(at(2026, 12, 1, 9, 0), 1_005L, 3600.0),
        )
        val day2 = session(
            "b",
            at(2026, 12, 2, 9, 0),
            at(2026, 12, 2, 9, 1),
            segment(at(2026, 12, 2, 9, 0), 1_005L, 3600.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(day1, day2)), 2026, 12, zone)
        assertEquals(1.01, stats.days.first { it.dayKey == "2026-12-01" }.roundedAmount, 0.0)
        assertEquals(1.01, stats.days.first { it.dayKey == "2026-12-02" }.roundedAmount, 0.0)
        assertEquals(2.02, stats.totalAmount, 1e-9)
        val rawSum = stats.days.sumOf { it.amount }
        assertEquals(2.01, rawSum, 1e-9)
        assertEquals(2.02, stats.days.sumOf { it.roundedAmount }, 1e-9)
    }

    @Test
    fun crossMidnightSessionSplitsIntoTwoDays() {
        val session = session(
            "night",
            at(2026, 12, 7, 23, 0),
            at(2026, 12, 8, 1, 0),
            segment(at(2026, 12, 7, 23, 0), 2L * 3_600_000L, 60.0),
        )
        val december = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 12, zone)
        assertEquals(60.0, december.days.first { it.dayKey == "2026-12-07" }.roundedAmount, 0.0)
        assertEquals(60.0, december.days.first { it.dayKey == "2026-12-08" }.roundedAmount, 0.0)
        assertEquals(3_600_000L, december.days.first { it.dayKey == "2026-12-08" }.durationMs)
        assertEquals(120.0, december.totalAmount, 1e-9)
        assertEquals(2, december.attendanceDays)
        // 该会话完全落在 12 月，11 月聚合应为空。
        val november = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 11, zone)
        assertEquals(0.0, november.totalAmount, 0.0)
        assertFalse(november.hasRecords)
    }

    @Test
    fun sessionAcrossMonthBoundaryCountsInBothMonths() {
        val session = session(
            "month-end",
            at(2026, 11, 30, 23, 0),
            at(2026, 12, 1, 1, 0),
            segment(at(2026, 11, 30, 23, 0), 2L * 3_600_000L, 60.0),
        )
        val book = ledger(listOf(session))
        assertEquals(60.0, StatsAggregator.aggregate(book, 2026, 11, zone).totalAmount, 1e-9)
        assertEquals(60.0, StatsAggregator.aggregate(book, 2026, 12, zone).totalAmount, 1e-9)
    }

    @Test
    fun halfUpRoundingAtCentBoundary() {
        val session = session(
            "rounding",
            at(2026, 12, 3, 9, 0),
            at(2026, 12, 3, 9, 1),
            segment(at(2026, 12, 3, 9, 0), 1_005L, 3600.0),
            segment(at(2026, 12, 3, 9, 1), 4L, 3600.0),
        )
        val day = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 12, zone)
            .days.first { it.dayKey == "2026-12-03" }
        // 两段金额 1.005 与 0.004 之和约 1.009，取整到分为 1.01。
        assertEquals(1.01, day.roundedAmount, 0.0)
        assertEquals(101L, day.amountCents)
        assertTrue(day.hasAmount)
    }

    @Test
    fun amountsBelowHalfCentRoundToZeroAndAreNotAttendance() {
        val session = session(
            "tiny",
            at(2026, 12, 4, 9, 0),
            at(2026, 12, 4, 9, 0, 1),
            segment(at(2026, 12, 4, 9, 0), 4L, 3600.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 12, zone)
        val day = stats.days.first { it.dayKey == "2026-12-04" }
        assertEquals(0.0, day.roundedAmount, 0.0)
        assertEquals(0L, day.amountCents)
        assertFalse(day.hasAmount)
        assertEquals(0, stats.attendanceDays)
        assertEquals(0.0, stats.totalAmount, 0.0)
    }

    @Test
    fun highestDayIsFlaggedAndFillsTheBar() {
        val high = session(
            "high",
            at(2026, 12, 5, 9, 0),
            at(2026, 12, 5, 10, 0),
            segment(at(2026, 12, 5, 9, 0), 500_000L, 3600.0),
        )
        val low = session(
            "low",
            at(2026, 12, 6, 9, 0),
            at(2026, 12, 6, 10, 0),
            segment(at(2026, 12, 6, 9, 0), 400_000L, 3600.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(high, low)), 2026, 12, zone)
        val highDay = stats.days.first { it.dayKey == "2026-12-05" }
        val lowDay = stats.days.first { it.dayKey == "2026-12-06" }
        assertTrue(highDay.isHighest)
        assertEquals(1f, highDay.barFraction, 0f)
        assertFalse(lowDay.isHighest)
        assertEquals(0.8f, lowDay.barFraction, 0.0001f)
        assertEquals(highDay.dayKey, stats.highestDay?.dayKey)
        assertEquals(900.0, stats.totalAmount, 1e-9)
        assertEquals(450.0, stats.dailyAverageAmount, 1e-9)
    }

    @Test
    fun zeroAmountDaysOnlyDrawEmptySlot() {
        val only = session(
            "only",
            at(2026, 12, 9, 9, 0),
            at(2026, 12, 9, 10, 0),
            segment(at(2026, 12, 9, 9, 0), 60L * 60_000L, 60.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(only)), 2026, 12, zone)
        val emptyDay = stats.days.first { it.dayKey == "2026-12-10" }
        assertEquals(0L, emptyDay.amountCents)
        assertEquals(0f, emptyDay.barFraction, 0f)
        assertFalse(emptyDay.hasAmount)
        assertTrue(emptyDay.segments.isEmpty())
    }

    @Test
    fun dayListIsDescendingAndCoversWholeMonth() {
        val stats = StatsAggregator.aggregate(ledger(emptyList()), 2026, 12, zone)
        assertEquals(31, stats.days.size)
        assertEquals(StatsAggregator.MAX_DAYS_IN_MONTH, stats.days.size)
        assertEquals("2026-12-31", stats.days.first().dayKey)
        assertEquals("2026-12-01", stats.days.last().dayKey)
        assertTrue(stats.days.zipWithNext().all { (a, b) -> a.date > b.date })

        val february = StatsAggregator.aggregate(ledger(emptyList()), 2026, 2, zone)
        assertEquals(28, february.days.size)
    }

    @Test
    fun emptyMonthHasNoRecordsAndNoHighestDay() {
        val stats = StatsAggregator.aggregate(ledger(emptyList()), 2026, 2, zone)
        assertFalse(stats.hasRecords)
        assertNull(stats.highestDay)
        assertEquals(0.0, stats.totalAmount, 0.0)
        assertEquals(0L, stats.totalDurationMs)
        assertEquals(0, stats.attendanceDays)
        assertEquals(0.0, stats.dailyAverageAmount, 0.0)
        assertTrue(stats.days.all { !it.isHighest })
    }

    @Test
    fun dayDetailCarriesMultiplierAndAmountPerSegment() {
        val start = at(2026, 12, 8, 9, 0)
        val second = at(2026, 12, 8, 10, 0)
        val session = session(
            "detail",
            start,
            at(2026, 12, 8, 11, 0),
            segment(start, 3_600_000L, 60.0, 1.0),
            segment(second, 3_600_000L, 60.0, 1.5),
        )
        val day = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 12, zone)
            .days.first { it.dayKey == "2026-12-08" }
        assertEquals(2, day.segments.size)
        assertEquals(1.0, day.segments[0].multiplier, 0.0)
        assertEquals(60.0, day.segments[0].amount, 1e-9)
        assertEquals(1.5, day.segments[1].multiplier, 0.0)
        assertEquals(90.0, day.segments[1].amount, 1e-9)
        assertEquals(start, day.segments[0].startWallMs)
        assertEquals(second, day.segments[1].startWallMs)
        assertEquals(150.0, day.roundedAmount, 0.0)
    }

    @Test
    fun dayDetailClampsCrossMidnightSegmentToDayBounds() {
        val session = session(
            "clamp",
            at(2026, 12, 7, 23, 0),
            at(2026, 12, 8, 1, 0),
            segment(at(2026, 12, 7, 23, 0), 2L * 3_600_000L, 60.0),
        )
        val december8 = StatsAggregator.aggregate(ledger(listOf(session)), 2026, 12, zone)
            .days.first { it.dayKey == "2026-12-08" }
        val chunk = december8.segments.single()
        assertEquals(at(2026, 12, 8, 0, 0), chunk.startWallMs)
        assertEquals(at(2026, 12, 8, 1, 0), chunk.endWallMs)
        assertEquals(3_600_000L, chunk.durationMs)
    }

    @Test
    fun sessionsOutsideMonthAreIgnored() {
        val october = session(
            "oct",
            at(2026, 10, 15, 9, 0),
            at(2026, 10, 15, 10, 0),
            segment(at(2026, 10, 15, 9, 0), 3_600_000L, 60.0),
        )
        val december = StatsAggregator.aggregate(ledger(listOf(october)), 2026, 12, zone)
        assertFalse(december.hasRecords)
        assertEquals(0.0, december.totalAmount, 0.0)
    }

    @Test
    fun zeroDurationSegmentsDoNotCreateRecords() {
        val justStarted = session(
            "new",
            at(2026, 12, 8, 9, 0),
            null,
            segment(at(2026, 12, 8, 9, 0), 0L, 60.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(justStarted)), 2026, 12, zone)
        assertFalse(stats.hasRecords)
        assertEquals(0L, stats.totalDurationMs)
    }

    @Test
    fun totalDurationSumsAllDays() {
        val first = session(
            "d1",
            at(2026, 12, 1, 9, 0),
            at(2026, 12, 1, 10, 0),
            segment(at(2026, 12, 1, 9, 0), 3_600_000L, 60.0),
        )
        val second = session(
            "d2",
            at(2026, 12, 2, 9, 0),
            at(2026, 12, 2, 11, 0),
            segment(at(2026, 12, 2, 9, 0), 7_200_000L, 60.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(first, second)), 2026, 12, zone)
        assertEquals(10_800_000L, stats.totalDurationMs)
        assertEquals(2, stats.attendanceDays)
    }

    @Test
    fun highestDayTiePicksEarliestDate() {
        val first = session(
            "tie1",
            at(2026, 12, 1, 9, 0),
            at(2026, 12, 1, 10, 0),
            segment(at(2026, 12, 1, 9, 0), millisForAmount(100.0), 3600.0),
        )
        val second = session(
            "tie2",
            at(2026, 12, 2, 9, 0),
            at(2026, 12, 2, 10, 0),
            segment(at(2026, 12, 2, 9, 0), millisForAmount(100.0), 3600.0),
        )
        val stats = StatsAggregator.aggregate(ledger(listOf(first, second)), 2026, 12, zone)
        assertEquals("2026-12-01", stats.highestDay?.dayKey)
        assertEquals(1, stats.days.count { it.isHighest })
        assertEquals(200.0, stats.totalAmount, 1e-9)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMonthOutOfRange() {
        StatsAggregator.aggregate(ledger(emptyList()), 2026, 13, zone)
    }
}
