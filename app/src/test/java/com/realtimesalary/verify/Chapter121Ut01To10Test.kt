package com.realtimesalary.verify

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.domain.RateCalculator
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 独立验收用例：计划书 12.1 的 UT-01 至 UT-10，逐条按表格“期望”列自行复算。
 *
 * UT-11 至 UT-14 属于心跳恢复、时钟回拨与存储损坏，按 9.2 归 SessionEngine 与存储层，
 * 由 M2、M6 验收，不在 M1 范围。
 */
class Chapter121Ut01To10Test {

    private fun settings(
        mode: PayMode,
        amount: Double,
        dailyHours: Double = 8.0,
        holidayDays: Int = 0,
        payDaysPerMonth: Double = 21.75,
        decimals: Int = 0,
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

    /** UT-01 时薪模式折算：H 等于输入值。 */
    @Test
    fun ut01_hourlyModeHourlyRateEqualsInput() {
        val input = 81.5
        val rates = RateCalculator.computeRates(settings(PayMode.HOURLY, input))
        assertEquals(input, rates.hourlyRate, 0.0)
        assertEquals(input * 8.0, rates.dailyWage, 0.0)
    }

    /** UT-02 日薪模式折算：H 等于日薪除以工时。 */
    @Test
    fun ut02_dailyModeHourlyRateEqualsDailyDividedByHours() {
        val daily = 812.5
        val hours = 7.5
        val rates = RateCalculator.computeRates(
            settings(PayMode.DAILY, daily, dailyHours = hours),
        )
        assertEquals(daily, rates.dailyWage, 0.0)
        assertEquals(daily / hours, rates.hourlyRate, 1e-12)
    }

    /** UT-03 月薪模式无假期：H 等于 M 除以 174（21.75 × 8）。 */
    @Test
    fun ut03_monthlyModeWithoutHolidayEqualsMOver174() {
        val monthly = 10_000.0
        val rates = RateCalculator.computeRates(settings(PayMode.MONTHLY, monthly, holidayDays = 0))
        assertEquals(monthly / 174.0, rates.hourlyRate, 1e-12)
        assertEquals(monthly / 21.75, rates.dailyWage, 1e-9)
    }

    /** UT-04 月薪模式假期 2 天：H 等于 M 除以 158（19.75 × 8）。 */
    @Test
    fun ut04_monthlyModeWithTwoHolidaysEqualsMOver158() {
        val monthly = 10_000.0
        val rates = RateCalculator.computeRates(settings(PayMode.MONTHLY, monthly, holidayDays = 2))
        assertEquals(monthly / 158.0, rates.hourlyRate, 1e-12)
        assertEquals(monthly / 19.75, rates.dailyWage, 1e-9)
    }

    /** UT-05 年薪模式：先除 12 再按 UT-04 计算。 */
    @Test
    fun ut05_yearlyModeDividesByTwelveThenFollowsUt04() {
        val yearly = 240_000.0
        val rates = RateCalculator.computeRates(settings(PayMode.YEARLY, yearly, holidayDays = 2))
        val monthly = yearly / 12.0
        assertEquals(monthly / 158.0, rates.hourlyRate, 1e-12)
        assertEquals(monthly / 19.75, rates.dailyWage, 1e-9)
        // 与 UT-04 的口径一致：240000 年薪等同 20000 月薪。
        val monthlyRates = RateCalculator.computeRates(
            settings(PayMode.MONTHLY, 20_000.0, holidayDays = 2),
        )
        assertEquals(monthlyRates.hourlyRate, rates.hourlyRate, 0.0)
        assertEquals(monthlyRates.dailyWage, rates.dailyWage, 0.0)
    }

    /**
     * UT-06 假期天数等于 21.75：计薪天数取 1。
     *
     * 7.1 的 holidayDays 是 Int，21.75 无法表示，因此用相邻的 21 与 22 两个整数覆盖该边界，
     * 两者按 p′ = max(p − x, 1) 都得到 1。
     */
    @Test
    fun ut06_holidayEqualsPayDaysTakesFloorOne() {
        val at21 = RateCalculator.computeRates(settings(PayMode.MONTHLY, 10_000.0, holidayDays = 21))
        assertEquals(1.0, at21.payDaysPerMonth, 0.0)
        val at22 = RateCalculator.computeRates(settings(PayMode.MONTHLY, 10_000.0, holidayDays = 22))
        assertEquals(1.0, at22.payDaysPerMonth, 0.0)
        // p′ = 1 时 H = M ÷ (1 × h)，D = M。
        assertEquals(10_000.0, at22.dailyWage, 0.0)
        assertEquals(1_250.0, at22.hourlyRate, 0.0)
    }

    /** UT-07 倍率分段：两段金额之和等于手算值。 */
    @Test
    fun ut07_multiplierSegmentsSumEqualsHandCalculation() {
        val hourlyRate = 63.29113924050633
        val first = Segment(0L, 8L * 3_600_000L, hourlyRate, 1.0)
        val second = Segment(8L * 3_600_000L, 2L * 3_600_000L, hourlyRate, 1.5)
        // 手算：8 × H × 1.0 + 2 × H × 1.5 = 11 × H = 696.2025316455696。
        val handCalculated = 11.0 * hourlyRate
        val total = RateCalculator.sessionAmount(listOf(first, second))
        assertEquals(handCalculated, total, 1e-9)
        assertEquals("696.20", MoneyFormat.formatPlain(total, 2))
        assertEquals("506.33", MoneyFormat.formatPlain(RateCalculator.segmentAmount(first), 2))
        assertEquals("189.87", MoneyFormat.formatPlain(RateCalculator.segmentAmount(second), 2))
    }

    /** UT-08 小数位自适应：第 3.6 节表格逐行一致。 */
    @Test
    fun ut08_decimalTableRowByRow() {
        val table = listOf(
            200.0 to 2,
            63.29 to 2,
            36.0 to 2,
            30.0 to 3,
            20.0 to 3,
            3.6 to 3,
            3.0 to 4,
        )
        for ((hourlyRate, decimals) in table) {
            assertEquals("H=$hourlyRate 的推荐小数位", decimals, MoneyFormat.adaptiveDecimals(hourlyRate))
        }
    }

    /** UT-09 跨天拆分：两日金额之和等于会话金额，比较在取整之前。 */
    @Test
    fun ut09_crossDaySplitSumsToSessionAmountBeforeRounding() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDateTime.of(2026, 12, 7, 23, 0).atZone(zone).toInstant().toEpochMilli()
        val hourlyRate = 63.29113924050633
        val segment = Segment(start, 2L * 3_600_000L, hourlyRate, 1.0)

        val days = RateCalculator.splitByDay(listOf(segment), zone)
        val sessionAmount = RateCalculator.sessionAmount(listOf(segment))

        assertEquals(2, days.size)
        // 取整前的两日金额之和必须等于会话金额。
        assertEquals(sessionAmount, days.sumOf { it.amount }, 1e-9)
        // 两日时长之和必须等于会话时长。
        assertEquals(7_200_000L, days.sumOf { it.durationMs })
    }

    /** UT-10 汇总取整：月合计等于各日取整后之和。 */
    @Test
    fun ut10_monthTotalEqualsSumOfRoundedDays() {
        // 19 个 506.3291139… 元与 1 个 100.005 元。
        val dailyAmounts = List(19) { 506.3291139240506 } + 100.005
        // 各日 HALF_UP 取整到分：506.33 × 19 = 9620.27，100.005 → 100.01，合计 9720.28。
        assertEquals(9720.28, RateCalculator.monthTotal(dailyAmounts), 1e-9)

        // 三个 0.005 元：逐日进位得 0.03，先求和再取整只会得 0.02。
        assertEquals(0.03, RateCalculator.monthTotal(listOf(0.005, 0.005, 0.005)), 1e-12)

        // 空集合的月合计为 0。
        assertEquals(0.0, RateCalculator.monthTotal(emptyList()), 0.0)
    }
}
