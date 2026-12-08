package com.realtimesalary.domain

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖计划书 12.1 的 UT-01 至 UT-10，以及 3.3、3.7 两张表、3.8 的校验与提示分支。
 */
class RateCalculatorTest {

    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun settings(
        mode: PayMode = PayMode.MONTHLY,
        amount: Double = 10_000.0,
        dailyHours: Double = 8.0,
        holidayDays: Int = 0,
        payDaysPerMonth: Double = 21.75,
        decimals: Int = MoneyFormat.AUTO_DECIMALS,
    ): SalarySettings = SalarySettings(
        mode = mode,
        amount = amount,
        dailyHours = dailyHours,
        holidayDays = holidayDays,
        payDaysPerMonth = payDaysPerMonth,
        decimals = decimals,
        keepScreenOn = false,
        backgroundNotification = true,
    )

    private fun segmentOf(
        startWallMs: Long,
        durationMs: Long,
        hourlyRate: Double,
        multiplier: Double = 1.0,
    ): Segment = Segment(
        startWallMs = startWallMs,
        durationMs = durationMs,
        hourlyRate = hourlyRate,
        multiplier = multiplier,
    )

    private fun accepted(settings: SalarySettings): RateCalculator.SettingsValidation.Accepted =
        when (val result = RateCalculator.validate(settings)) {
            is RateCalculator.SettingsValidation.Accepted -> result
            is RateCalculator.SettingsValidation.Rejected -> throw AssertionError(
                "期望通过校验，实际被拒绝：${result.reason}",
            )
        }

    private fun startOf(year: Int, month: Int, day: Int, hour: Int): Long =
        LocalDateTime.of(year, month, day, hour, 0)
            .atZone(shanghai)
            .toInstant()
            .toEpochMilli()

    /** UT-01：时薪模式折算，H 等于输入值，假期天数不参与时薪模式的摊薄。 */
    @Test
    fun ut01_hourlyModeKeepsHourlyRate() {
        val rates = RateCalculator.computeRates(
            settings(mode = PayMode.HOURLY, amount = 57.47, holidayDays = 2),
        )
        assertEquals(57.47, rates.hourlyRate, 0.0)
        assertEquals(459.76, rates.dailyWage, 1e-9)
        assertEquals("57.47", MoneyFormat.formatPlain(rates.hourlyRate, 2))
        assertEquals("459.76", MoneyFormat.formatPlain(rates.dailyWage, 2))
    }

    /** UT-02：日薪模式折算，H 等于日薪除以工时。 */
    @Test
    fun ut02_dailyModeDividesByDailyHours() {
        val rates = RateCalculator.computeRates(settings(mode = PayMode.DAILY, amount = 400.0))
        assertEquals(400.0, rates.dailyWage, 0.0)
        assertEquals(50.0, rates.hourlyRate, 0.0)
        assertEquals("50.00", MoneyFormat.formatPlain(rates.hourlyRate, 2))
    }

    /** UT-03：月薪模式无假期，H = M ÷ (21.75 × 8) = M ÷ 174。 */
    @Test
    fun ut03_monthlyModeWithoutHoliday() {
        val rates = RateCalculator.computeRates(settings(holidayDays = 0))
        assertEquals(21.75, rates.payDaysPerMonth, 0.0)
        assertEquals(10_000.0 / 174.0, rates.hourlyRate, 1e-12)
        assertEquals(10_000.0 / 21.75, rates.dailyWage, 1e-12)
        assertEquals("57.47", MoneyFormat.formatPlain(rates.hourlyRate, 2))
        assertEquals("459.77", MoneyFormat.formatPlain(rates.dailyWage, 2))
    }

    /** UT-04：月薪模式假期 2 天，H = M ÷ (19.75 × 8) = M ÷ 158。 */
    @Test
    fun ut04_monthlyModeWithTwoHolidayDays() {
        val rates = RateCalculator.computeRates(settings(holidayDays = 2))
        assertEquals(19.75, rates.payDaysPerMonth, 0.0)
        assertEquals(10_000.0 / 158.0, rates.hourlyRate, 1e-12)
        assertEquals(10_000.0 / 19.75, rates.dailyWage, 1e-12)
        assertEquals("63.29", MoneyFormat.formatPlain(rates.hourlyRate, 2))
        assertEquals("506.33", MoneyFormat.formatPlain(rates.dailyWage, 2))
    }

    /** UT-05：年薪模式先除以 12，再按 UT-04 的口径计算。 */
    @Test
    fun ut05_yearlyModeDividesByTwelveFirst() {
        val monthly = RateCalculator.computeRates(settings(holidayDays = 2))
        val yearly = RateCalculator.computeRates(
            settings(mode = PayMode.YEARLY, amount = 120_000.0, holidayDays = 2),
        )
        assertEquals(monthly.payDaysPerMonth, yearly.payDaysPerMonth, 0.0)
        assertEquals(monthly.dailyWage, yearly.dailyWage, 1e-12)
        assertEquals(monthly.hourlyRate, yearly.hourlyRate, 1e-12)
        assertEquals("63.29", MoneyFormat.formatPlain(yearly.hourlyRate, 2))
        assertEquals("506.33", MoneyFormat.formatPlain(yearly.dailyWage, 2))
    }

    /**
     * UT-06：假期天数等于计薪天数时，计薪天数取 1。
     *
     * 7.1 的 holidayDays 是 Int，21.75 不能原样输入，因此取两个相邻整数验证同一处下限：
     * x = 21 时 p − x = 0.75，被 3.3 的 max(…, 1) 抬到 1；x = 22 时越过 p，同样取 1。
     */
    @Test
    fun ut06_holidayDaysReachingPayDaysFloorAtOne() {
        for (holidays in listOf(21, 22)) {
            val validation = accepted(settings(holidayDays = holidays))
            assertEquals("x=$holidays 的 p′", 1.0, validation.rates.payDaysPerMonth, 0.0)
            assertEquals("x=$holidays 的 D", 10_000.0, validation.rates.dailyWage, 1e-12)
            assertEquals("x=$holidays 的 H", 1_250.0, validation.rates.hourlyRate, 1e-12)
            assertTrue("x=$holidays 应提示假期天数已达上限", validation.holidayAtLimit)
            assertEquals(
                "假期天数已达上限",
                RateCalculator.holidayLimitPrompt(validation),
            )
        }
    }

    /** UT-07：倍率分段，两段金额之和等于 3.7 节手算值 696.20。 */
    @Test
    fun ut07_multiplierSegmentsSumToManualTotal() {
        val hourlyRate = RateCalculator.computeRates(settings(holidayDays = 2)).hourlyRate
        val normal = segmentOf(0L, 8L * 3_600_000L, hourlyRate, 1.0)
        val overtime = segmentOf(8L * 3_600_000L, 2L * 3_600_000L, hourlyRate, 1.5)
        assertEquals("506.33", MoneyFormat.formatPlain(RateCalculator.segmentAmount(normal), 2))
        assertEquals("189.87", MoneyFormat.formatPlain(RateCalculator.segmentAmount(overtime), 2))
        assertEquals(506.32911392405066, RateCalculator.segmentAmount(normal), 1e-9)
        assertEquals(189.873417721519, RateCalculator.segmentAmount(overtime), 1e-9)
        assertEquals(
            "696.20",
            MoneyFormat.formatPlain(
                RateCalculator.sessionAmount(listOf(normal, overtime)),
                2,
            ),
        )
        assertEquals(696.2025316455697, RateCalculator.sessionAmount(listOf(normal, overtime)), 1e-9)
        assertEquals(
            696.20,
            MoneyFormat.roundToCents(RateCalculator.segmentAmount(normal)) +
                MoneyFormat.roundToCents(RateCalculator.segmentAmount(overtime)),
            1e-9,
        )
    }

    /**
     * 3.5：会话金额由累计时长一次算出，不逐秒累加，也不按时钟跨度累加；
     * 暂停产生的空档不产生金额。
     */
    @Test
    fun sessionAmountUsesSegmentDurationsInOnePass() {
        val hourlyRate = 50.0
        val first = segmentOf(0L, 3_600_000L, hourlyRate)
        val afterPause = segmentOf(5L * 3_600_000L, 3_600_000L, hourlyRate)
        assertEquals(100.0, RateCalculator.sessionAmount(listOf(first, afterPause)), 1e-12)
        assertEquals(0.0, RateCalculator.sessionAmount(emptyList()), 0.0)

        val h = 63.29113924050633
        assertEquals(
            8.0 * h,
            RateCalculator.segmentAmount(segmentOf(0L, 28_800_000L, h)),
            1e-9,
        )
    }

    /** 3.4：倍率只作用于本段时长，分段各带自己的时薪快照。 */
    @Test
    fun segmentAmountUsesSegmentSnapshotRateAndMultiplier() {
        val normalHour = segmentOf(0L, 3_600_000L, 50.0, 1.0)
        val doubleRateHour = segmentOf(3_600_000L, 3_600_000L, 100.0, 1.5)
        assertEquals(50.0, RateCalculator.segmentAmount(normalHour), 1e-12)
        assertEquals(150.0, RateCalculator.segmentAmount(doubleRateHour), 1e-12)
        assertEquals(
            200.0,
            RateCalculator.sessionAmount(listOf(normalHour, doubleRateHour)),
            1e-12,
        )
    }

    /** UT-09：跨天拆分，两日金额之和等于会话金额，两日时长之和等于分段时长。 */
    @Test
    fun ut09_crossMidnightSplitSumsToSessionAmount() {
        val hourlyRate = RateCalculator.computeRates(settings(holidayDays = 2)).hourlyRate
        val session = listOf(segmentOf(startOf(2026, 12, 7, 22), 6L * 3_600_000L, hourlyRate))
        val daily = RateCalculator.splitByDay(session, shanghai)

        assertEquals(2, daily.size)
        assertEquals(listOf("2026-12-07", "2026-12-08"), daily.map { it.dayKey })
        assertEquals(
            listOf(2L * 3_600_000L, 4L * 3_600_000L),
            daily.map { it.durationMs },
        )
        assertEquals(
            RateCalculator.sessionAmount(session),
            daily.sumOf { it.amount },
            1e-9,
        )
        assertEquals(
            6L * 3_600_000L,
            daily.sumOf { it.durationMs },
        )
        assertEquals("126.58", MoneyFormat.formatPlain(daily[0].amount, 2))
        assertEquals("253.16", MoneyFormat.formatPlain(daily[1].amount, 2))
    }

    /** UT-09 的整数分佐证：H = 25.2 时两日金额恰为整分，合计与显示值一致。 */
    @Test
    fun crossMidnightSplitCentsAreExactWhenRateDividesEvenly() {
        val hourlyRate = 25.2
        val session = listOf(segmentOf(startOf(2026, 12, 7, 22), 6L * 3_600_000L, hourlyRate))
        val daily = RateCalculator.splitByDay(session, shanghai)

        assertEquals("50.40", MoneyFormat.formatPlain(daily[0].amount, 2))
        assertEquals("100.80", MoneyFormat.formatPlain(daily[1].amount, 2))
        assertEquals(151.2, daily.sumOf { it.amount }, 1e-9)
        assertEquals(
            "151.20",
            MoneyFormat.formatPlain(RateCalculator.sessionAmount(session), 2),
        )
    }

    /** UT-10：汇总取整，月合计等于各日取整到分之后的相加之值。 */
    @Test
    fun ut10_monthTotalRoundsEachDayToCentsBeforeSumming() {
        val firstDay = 506.32911392405066
        val secondDay = 189.873417721519
        assertEquals(696.20, RateCalculator.monthTotal(listOf(firstDay, secondDay)), 1e-9)
        assertEquals(
            "696.20",
            MoneyFormat.formatPlain(RateCalculator.monthTotal(listOf(firstDay, secondDay)), 2),
        )

        // 0.336 每天取整到分是 0.34，两日合计 0.68；先求和再取整会得到 0.67，两种口径不同。
        assertEquals(0.68, RateCalculator.monthTotal(listOf(0.336, 0.336)), 0.0)
        assertEquals(0.67, MoneyFormat.roundToCents(0.336 + 0.336), 0.0)

        // 0.005 每天取整到分是 0.01，两日合计 0.02；先求和再取整会得到 0.01。
        assertEquals(0.02, RateCalculator.monthTotal(listOf(0.005, 0.005)), 0.0)
        assertEquals(0.01, MoneyFormat.roundToCents(0.005 + 0.005), 0.0)

        // BigDecimal 累加，避免 0.1 + 0.2 的二进制尾差。
        assertEquals(0.3, RateCalculator.monthTotal(listOf(0.1, 0.2)), 0.0)
        assertEquals(0.0, RateCalculator.monthTotal(emptyList()), 0.0)
    }

    /** 3.3 节表格逐行：假期天数、p′、D、H、相对无假期增幅。 */
    @Test
    fun section33HolidayDilutionTableRowByRow() {
        data class Row(
            val holidayDays: Int,
            val payDays: Double,
            val dailyWage: String,
            val hourlyRate: String,
            val liftPercent: String,
        )
        val rows = listOf(
            Row(0, 21.75, "459.77", "57.47", "0.00"),
            Row(2, 19.75, "506.33", "63.29", "10.13"),
            Row(5, 16.75, "597.01", "74.63", "29.85"),
        )
        for (row in rows) {
            val validation = accepted(settings(holidayDays = row.holidayDays))
            val rates = validation.rates
            assertEquals("x=${row.holidayDays} 的 p′", row.payDays, rates.payDaysPerMonth, 0.0)
            assertEquals(
                "x=${row.holidayDays} 的 D",
                row.dailyWage,
                MoneyFormat.formatPlain(rates.dailyWage, 2),
            )
            assertEquals(
                "x=${row.holidayDays} 的 H",
                row.hourlyRate,
                MoneyFormat.formatPlain(rates.hourlyRate, 2),
            )
            assertEquals(
                "x=${row.holidayDays} 的增幅 p ÷ p′ − 1",
                row.liftPercent,
                MoneyFormat.formatPlain(
                    RateCalculator.holidayLiftRatio(21.75, rates.payDaysPerMonth) * 100.0,
                    2,
                ),
            )
            assertFalse("x=${row.holidayDays} 不应触发上限提示", validation.holidayAtLimit)
        }
    }

    /** 3.7 节完整算例逐行，含 8 小时 + 2 小时加班表。 */
    @Test
    fun section37CompleteExampleRowByRow() {
        val rates = accepted(settings(holidayDays = 2)).rates

        assertEquals("计薪天数 p′", 19.75, rates.payDaysPerMonth, 0.0)
        assertEquals("日工资 D", "506.33", MoneyFormat.formatPlain(rates.dailyWage, 2))
        assertEquals("标准时薪 H", "63.29", MoneyFormat.formatPlain(rates.hourlyRate, 2))
        assertEquals(
            "每秒收入",
            "0.01758",
            MoneyFormat.formatPlain(rates.hourlyRate / 3600.0, 5),
        )
        assertEquals("推荐小数位", 2, rates.decimals)
        assertEquals(
            "全天 8 小时金额",
            "506.33",
            MoneyFormat.formatPlain(
                RateCalculator.dailyTargetAmount(rates.hourlyRate, 8.0),
                2,
            ),
        )
        assertEquals(
            "出勤 19.75 天",
            "10000.00",
            MoneyFormat.formatPlain(rates.dailyWage * rates.payDaysPerMonth, 2),
        )

        val normal = segmentOf(0L, 8L * 3_600_000L, rates.hourlyRate, 1.0)
        val overtime = segmentOf(8L * 3_600_000L, 2L * 3_600_000L, rates.hourlyRate, 1.5)
        assertEquals(
            "第 1 段",
            "506.33",
            MoneyFormat.formatPlain(RateCalculator.segmentAmount(normal), 2),
        )
        assertEquals(
            "第 2 段",
            "189.87",
            MoneyFormat.formatPlain(RateCalculator.segmentAmount(overtime), 2),
        )
        assertEquals(
            "合计",
            "696.20",
            MoneyFormat.formatPlain(
                RateCalculator.sessionAmount(listOf(normal, overtime)),
                2,
            ),
        )
    }

    /** 3.7：全天金额与 3.2 的日工资 D 在四种模式下恒等。 */
    @Test
    fun dailyTargetEqualsDailyWageForAllModes() {
        val cases = listOf(
            settings(mode = PayMode.HOURLY, amount = 57.47),
            settings(mode = PayMode.DAILY, amount = 400.0),
            settings(mode = PayMode.MONTHLY, amount = 10_000.0, holidayDays = 2),
            settings(mode = PayMode.YEARLY, amount = 120_000.0, holidayDays = 2),
        )
        for (case in cases) {
            val rates = RateCalculator.computeRates(case)
            assertEquals(
                "mode=${case.mode} 的全天金额应等于日工资",
                rates.dailyWage,
                RateCalculator.dailyTargetAmount(rates.hourlyRate, case.dailyHours),
                1e-9,
            )
        }
    }

    /** 3.8：每日工时小于等于 0 或大于 24 拒绝保存并提示。 */
    @Test
    fun section38DailyHoursOutOfRangeIsRejected() {
        for (hours in listOf(0.0, -0.5, 24.0001, 25.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(
                "h=$hours 应被拒绝",
                RateCalculator.SettingsValidation.Rejected(
                    RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
                ),
                RateCalculator.validate(settings(dailyHours = hours)),
            )
        }
        assertEquals(
            "每日工时必须大于 0 且不超过 24",
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE.message,
        )
    }

    /** 3.8：每日工时边界值 24 与 0.5 允许保存。 */
    @Test
    fun section38DailyHoursBoundaryIsAccepted() {
        assertEquals(
            21.75,
            accepted(settings(dailyHours = 24.0)).rates.payDaysPerMonth,
            0.0,
        )
        accepted(settings(dailyHours = 0.5))
        accepted(settings(dailyHours = 8.0))
    }

    /** 3.8：薪资金额小于等于 0 拒绝保存并提示。 */
    @Test
    fun section38AmountNotPositiveIsRejected() {
        for (amount in listOf(0.0, -1.0, -0.01, Double.NaN)) {
            assertEquals(
                "amount=$amount 应被拒绝",
                RateCalculator.SettingsValidation.Rejected(
                    RateCalculator.RejectReason.AMOUNT_NOT_POSITIVE,
                ),
                RateCalculator.validate(settings(amount = amount)),
            )
        }
        assertEquals("薪资金额必须大于 0", RateCalculator.RejectReason.AMOUNT_NOT_POSITIVE.message)
        assertThrows(IllegalArgumentException::class.java) {
            RateCalculator.computeRates(settings(amount = 0.0))
        }
    }

    /** 3.8：假期天数小于 0 限制为 0，不拒绝保存，也不触发上限提示。 */
    @Test
    fun section38NegativeHolidayDaysAreClampedToZero() {
        for (holidays in listOf(-1, -30)) {
            val validation = accepted(settings(holidayDays = holidays))
            assertTrue("x=$holidays 应被标记为归零", validation.holidayClampedToZero)
            assertEquals(21.75, validation.rates.payDaysPerMonth, 0.0)
            assertEquals(
                "459.77",
                MoneyFormat.formatPlain(validation.rates.dailyWage, 2),
            )
            assertFalse(validation.holidayAtLimit)
            assertNull(RateCalculator.holidayLimitPrompt(validation))
        }
    }

    /** 3.8：假期天数未到上限时 p′ 正常递减，到达上限后 p′ 固定在 1 并提示。 */
    @Test
    fun section38HolidayLimitFloorsPayDaysAndBuildsPrompt() {
        val belowLimit = accepted(settings(holidayDays = 20))
        assertEquals(1.75, belowLimit.rates.payDaysPerMonth, 0.0)
        assertFalse(belowLimit.holidayAtLimit)
        assertNull(RateCalculator.holidayLimitPrompt(belowLimit))

        val atLimit = accepted(settings(holidayDays = 21))
        assertEquals(1.0, atLimit.rates.payDaysPerMonth, 0.0)
        assertTrue(atLimit.holidayAtLimit)
        assertEquals("假期天数已达上限", RateCalculator.holidayLimitPrompt(atLimit))
        assertEquals("假期天数已达上限", RateCalculator.HOLIDAY_LIMIT_MESSAGE)
    }

    /** 3.8 最后一行：时薪过小导致 d 超过 6 时取 6，并显示到 6 位。 */
    @Test
    fun section38TinyHourlyRateClampsDisplayToSixDecimals() {
        val validation = accepted(settings(amount = 0.0001))
        assertEquals(6, validation.rates.decimals)
        assertEquals(6, MoneyFormat.adaptiveDecimals(validation.rates.hourlyRate))
        assertEquals(
            "0.000001",
            MoneyFormat.formatPlain(validation.rates.hourlyRate, validation.rates.decimals),
        )
    }

    /** 3.6：设置里的小数位只允许 0、2、3、4，其余拒绝保存。 */
    @Test
    fun decimalsSettingOutsideAutoAndOverrideIsRejected() {
        for (decimals in listOf(-1, 1, 5, 6)) {
            assertEquals(
                "decimals=$decimals 应被拒绝",
                RateCalculator.SettingsValidation.Rejected(
                    RateCalculator.RejectReason.DECIMALS_NOT_SUPPORTED,
                ),
                RateCalculator.validate(settings(decimals = decimals)),
            )
        }
        assertEquals(2, accepted(settings(decimals = 2)).rates.decimals)
        assertEquals(3, accepted(settings(decimals = 3)).rates.decimals)
        assertEquals(4, accepted(settings(decimals = 4)).rates.decimals)
        assertEquals(3, accepted(settings(decimals = 3)).rates.decimals)
    }
}
