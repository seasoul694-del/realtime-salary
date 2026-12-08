package com.realtimesalary.verify

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.domain.RateCalculator
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 独立验收用例：计划书 3.2 四种模式折算、3.3 假期摊薄表、3.7 完整算例与加班算例。
 *
 * 本文件不引用实现代码里的常量与辅助函数计算期望值，期望值全部按《项目计划书》第 3 章的
 * 公式在本文件内重新书写，或直接采用计划书表格中公布的数值。金额比较用 0.005 元容差，
 * 与验收标准“金额误差不超过 0.005 元”一致；公式复算用 1e-9 以上精度。
 */
class Chapter32ModesAndAmortizationTest {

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

    // ---- 3.2 四种模式的折算 ----

    @Test
    fun section32_hourlyMode() {
        val rates = RateCalculator.computeRates(settings(PayMode.HOURLY, 50.0))
        // 表格第三行：时薪模式，用户输入 H，日工资 D = H × h，标准时薪 H = H。
        assertEquals("时薪模式的 H 必须等于用户输入的 50", 50.0, rates.hourlyRate, 0.0)
        assertEquals("时薪模式的 D = H × h = 50 × 8", 400.0, rates.dailyWage, 0.0)
    }

    @Test
    fun section32_dailyMode() {
        val rates = RateCalculator.computeRates(settings(PayMode.DAILY, 400.0))
        // 表格第四行：日薪模式，D = 输入值，H = D ÷ h。
        assertEquals("日薪模式的 D 必须等于用户输入的 400", 400.0, rates.dailyWage, 0.0)
        assertEquals("日薪模式的 H = D ÷ h = 400 ÷ 8", 400.0 / 8.0, rates.hourlyRate, 0.0)
    }

    @Test
    fun section32_monthlyModeWithoutHoliday() {
        val rates = RateCalculator.computeRates(settings(PayMode.MONTHLY, 10_000.0, holidayDays = 0))
        // 表格第五行：D = M ÷ p′ = 10000 ÷ 21.75，H = M ÷ (p′ × h) = 10000 ÷ 174。
        assertEquals(21.75, rates.payDaysPerMonth, 0.0)
        assertEquals("月薪模式无假期的 D", 10_000.0 / 21.75, rates.dailyWage, 1e-9)
        assertEquals("月薪模式无假期的 H", 10_000.0 / (21.75 * 8.0), rates.hourlyRate, 1e-12)
        // 计划书 3.3 表第一行公布的两位小数值。
        assertEquals("459.77", MoneyFormat.formatPlain(rates.dailyWage, 2))
        assertEquals("57.47", MoneyFormat.formatPlain(rates.hourlyRate, 2))
    }

    @Test
    fun section32_monthlyModeWithTwoHolidays() {
        val rates = RateCalculator.computeRates(settings(PayMode.MONTHLY, 10_000.0, holidayDays = 2))
        // p′ = 21.75 − 2 = 19.75；D = M ÷ p′；H = M ÷ (p′ × h) = M ÷ 158。
        assertEquals(19.75, rates.payDaysPerMonth, 0.0)
        assertEquals("月薪模式假期 2 天的 D", 10_000.0 / 19.75, rates.dailyWage, 1e-9)
        assertEquals("月薪模式假期 2 天的 H", 10_000.0 / 158.0, rates.hourlyRate, 1e-12)
        assertEquals("506.33", MoneyFormat.formatPlain(rates.dailyWage, 2))
        assertEquals("63.29", MoneyFormat.formatPlain(rates.hourlyRate, 2))
    }

    @Test
    fun section32_yearlyMode() {
        // 表格第六行：D = (Y ÷ 12) ÷ p′，H = Y ÷ (12 × p′ × h)。
        val noHoliday = RateCalculator.computeRates(settings(PayMode.YEARLY, 120_000.0))
        assertEquals("年薪 120000 折算后的 D", (120_000.0 / 12.0) / 21.75, noHoliday.dailyWage, 1e-9)
        assertEquals("年薪 120000 折算后的 H", 120_000.0 / (12.0 * 21.75 * 8.0), noHoliday.hourlyRate, 1e-12)

        val withHoliday = RateCalculator.computeRates(
            settings(PayMode.YEARLY, 180_000.0, holidayDays = 2),
        )
        assertEquals(19.75, withHoliday.payDaysPerMonth, 0.0)
        assertEquals("年薪 180000 假期 2 天的 D", (180_000.0 / 12.0) / 19.75, withHoliday.dailyWage, 1e-9)
        assertEquals("年薪 180000 假期 2 天的 H", 180_000.0 / (12.0 * 19.75 * 8.0), withHoliday.hourlyRate, 1e-12)
        assertEquals("759.49", MoneyFormat.formatPlain(withHoliday.dailyWage, 2))
        assertEquals("94.94", MoneyFormat.formatPlain(withHoliday.hourlyRate, 2))
    }

    @Test
    fun section32_payDaysPerMonthIsConfigurable() {
        // 3.2 末段：p 默认 21.75 并在设置中可改，计算使用用户输入值。
        val rates = RateCalculator.computeRates(
            settings(PayMode.MONTHLY, 10_000.0, holidayDays = 2, payDaysPerMonth = 20.0),
        )
        assertEquals(18.0, rates.payDaysPerMonth, 0.0)
        assertEquals(10_000.0 / 18.0, rates.dailyWage, 1e-9)
        assertEquals(10_000.0 / (18.0 * 8.0), rates.hourlyRate, 1e-12)
    }

    // ---- 3.3 假期摊薄表 ----

    @Test
    fun section33_amortizationTableThreeRows() {
        // 计划书 3.3：M = 10000、h = 8、p = 21.75；增幅 = p ÷ p′ − 1。
        data class Row(
            val holiday: Int,
            val payDays: Double,
            val dailyWage: Double,
            val hourlyRate: Double,
            val liftPercent: Double,
        )

        val rows = listOf(
            Row(0, 21.75, 459.77, 57.47, 0.00),
            Row(2, 19.75, 506.33, 63.29, 10.13),
            Row(5, 16.75, 597.01, 74.63, 29.85),
        )
        for (row in rows) {
            val rates = RateCalculator.computeRates(
                settings(PayMode.MONTHLY, 10_000.0, holidayDays = row.holiday),
            )
            assertEquals("假期 ${row.holiday} 天的计薪天数", row.payDays, rates.payDaysPerMonth, 0.0)
            assertEquals(
                "假期 ${row.holiday} 天的日工资",
                row.dailyWage,
                rates.dailyWage,
                0.005,
            )
            assertEquals(
                "假期 ${row.holiday} 天的时薪",
                row.hourlyRate,
                rates.hourlyRate,
                0.005,
            )
            val liftPercent = (21.75 / rates.payDaysPerMonth - 1.0) * 100.0
            assertEquals(
                "假期 ${row.holiday} 天的相对增幅（百分比）",
                row.liftPercent,
                liftPercent,
                0.005,
            )
        }
    }

    @Test
    fun section33_effectivePayDaysFormula() {
        // 逐行核对 p′ = max(p − x, 1) 本身。
        assertEquals(21.75, RateCalculator.effectivePayDays(21.75, 0), 0.0)
        assertEquals(19.75, RateCalculator.effectivePayDays(21.75, 2), 0.0)
        assertEquals(16.75, RateCalculator.effectivePayDays(21.75, 5), 0.0)
    }

    @Test
    fun section33_liftRatioFormula() {
        // 增幅计算式为 p ÷ p′ − 1，20 位小数精度核对 2 天与 5 天两行。
        assertEquals(0.0, RateCalculator.holidayLiftRatio(21.75, 21.75), 0.0)
        assertEquals(21.75 / 19.75 - 1.0, RateCalculator.holidayLiftRatio(21.75, 19.75), 1e-12)
        assertEquals(21.75 / 16.75 - 1.0, RateCalculator.holidayLiftRatio(21.75, 16.75), 1e-12)
        assertEquals("10.13", MoneyFormat.formatPlain(RateCalculator.holidayLiftRatio(21.75, 19.75) * 100.0, 2))
        assertEquals("29.85", MoneyFormat.formatPlain(RateCalculator.holidayLiftRatio(21.75, 16.75) * 100.0, 2))
    }

    // ---- 3.7 完整算例 ----

    @Test
    fun section37_fullExampleRowByRow() {
        val rates = RateCalculator.computeRates(
            settings(PayMode.MONTHLY, 10_000.0, holidayDays = 2),
        )
        // 计薪天数 p′ = 21.75 − 2 = 19.75
        assertEquals(19.75, rates.payDaysPerMonth, 0.0)
        // 日工资 D = 10000 ÷ 19.75 = 506.33 元
        assertEquals("506.33", MoneyFormat.formatPlain(rates.dailyWage, 2))
        // 标准时薪 H = 506.3291 ÷ 8 = 63.29 元
        assertEquals("63.29", MoneyFormat.formatPlain(rates.hourlyRate, 2))
        // 每秒收入 = 63.2911 ÷ 3600 = 0.01758 元
        assertEquals("0.01758", MoneyFormat.formatPlain(rates.hourlyRate / 3600.0, 5))
        // 推荐小数位 = 2
        assertEquals(2, rates.decimals)
        // 全天 8 小时金额 = 8 × 63.2911 = 506.33 元
        val fullDay = RateCalculator.dailyTargetAmount(rates.hourlyRate, 8.0)
        assertEquals("506.33", MoneyFormat.formatPlain(fullDay, 2))
        // 出勤 19.75 天 = 19.75 × 506.3291 = 10000.00 元
        assertEquals("10000.00", MoneyFormat.formatPlain(rates.dailyWage * 19.75, 2))
    }

    @Test
    fun section37_overtimeExample() {
        val hourlyRate = RateCalculator.computeRates(
            settings(PayMode.MONTHLY, 10_000.0, holidayDays = 2),
        ).hourlyRate
        val first = Segment(
            startWallMs = 0L,
            durationMs = 8L * 3_600_000L,
            hourlyRate = hourlyRate,
            multiplier = 1.0,
        )
        val second = Segment(
            startWallMs = 8L * 3_600_000L,
            durationMs = 2L * 3_600_000L,
            hourlyRate = hourlyRate,
            multiplier = 1.5,
        )
        // 分段金额 = (分段时长毫秒 ÷ 3600000) × H × m
        assertEquals(8.0 * hourlyRate * 1.0, RateCalculator.segmentAmount(first), 1e-9)
        assertEquals(2.0 * hourlyRate * 1.5, RateCalculator.segmentAmount(second), 1e-9)
        assertEquals("506.33", MoneyFormat.formatPlain(RateCalculator.segmentAmount(first), 2))
        assertEquals("189.87", MoneyFormat.formatPlain(RateCalculator.segmentAmount(second), 2))
        // 合计 = 696.20 元
        val total = RateCalculator.sessionAmount(listOf(first, second))
        assertEquals(8.0 * hourlyRate + 2.0 * hourlyRate * 1.5, total, 1e-9)
        assertEquals("696.20", MoneyFormat.formatPlain(total, 2))
        assertEquals(696.20, total, 0.005)
    }
}
