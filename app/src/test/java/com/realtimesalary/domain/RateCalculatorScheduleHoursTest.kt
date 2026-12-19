package com.realtimesalary.domain

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 2026-12-19 主人裁决「实时页的每日工时跟随排期」（计划书第 16 节）的实现侧测试。
 *
 * 覆盖两件事：
 * - [RateCalculator.effectiveDailyHours] 的三条取值规则（当日有工作段、当日不工作、排期未启用）；
 * - [RateCalculator.validateForDate] 在四种薪资模式下的折算：月薪、年薪、日薪的实时时薪按当日窗口
 *   折算并与排期时薪一致，时薪模式下排期日工资 = 时薪 × 当日窗口总时长。
 */
class RateCalculatorScheduleHoursTest {

    private val friday = LocalDate.of(2026, 12, 18)
    private val saturday = LocalDate.of(2026, 12, 19)

    private fun settings(mode: PayMode, amount: Double, dailyHours: Double = 8.0): SalarySettings =
        SalarySettings(
            mode = mode,
            amount = amount,
            dailyHours = dailyHours,
            holidayDays = 0,
            payDaysPerMonth = 21.75,
            decimals = 0,
            keepScreenOn = true,
            backgroundNotification = true,
        )

    /** 工作日 09:00-13:00 与 14:00-18:00，共 8 小时；周末 10:00-14:00，共 4 小时。 */
    private fun weekendSchedule(): WorkSchedule = WorkSchedule(
        windows = listOf(ScheduleWindow(540, 780, 1.0), ScheduleWindow(840, 1080, 1.0)),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
        weekendWindows = listOf(ScheduleWindow(600, 840, 1.0)),
        weekendEnabled = true,
    )

    private fun accepted(
        settings: SalarySettings,
        schedule: WorkSchedule,
        date: LocalDate,
    ): RateCalculator.DerivedRates {
        val validation = RateCalculator.validateForDate(settings, schedule, date)
        assertTrue("设置应当通过校验，实际为 $validation", validation is RateCalculator.SettingsValidation.Accepted)
        return (validation as RateCalculator.SettingsValidation.Accepted).rates
    }

    @Test
    fun `排期未启用时工时取账本保存的值`() {
        val disabled = WorkSchedule(windows = listOf(ScheduleWindow(540, 780, 1.0)), enabled = false)
        val settings = settings(PayMode.MONTHLY, 10000.0, dailyHours = 6.0)

        assertEquals(6.0, RateCalculator.effectiveDailyHours(settings, disabled, friday), 0.0)
    }

    @Test
    fun `排期启用时工作日与周末各取当日那套的窗口总时长`() {
        val schedule = weekendSchedule()
        val settings = settings(PayMode.MONTHLY, 10000.0)

        assertEquals(8.0, RateCalculator.effectiveDailyHours(settings, schedule, friday), 0.0)
        assertEquals(4.0, RateCalculator.effectiveDailyHours(settings, schedule, saturday), 0.0)
    }

    @Test
    fun `周末不工作时工时取工作日那套的窗口总时长`() {
        val settings = settings(PayMode.MONTHLY, 10000.0)
        val restDay = weekendSchedule().copy(weekendWindows = emptyList())

        assertEquals(8.0, RateCalculator.effectiveDailyHours(settings, restDay, saturday), 0.0)

        // 工作日那套也为空时退回账本保存的值。
        val empty = restDay.copy(windows = emptyList())
        assertEquals(8.0, RateCalculator.effectiveDailyHours(settings, empty, saturday), 0.0)
    }

    @Test
    fun `月薪的实时时薪按当日窗口折算并与排期时薪一致`() {
        val schedule = weekendSchedule()
        val monthly = settings(PayMode.MONTHLY, 10000.0)
        val realtime = accepted(monthly, schedule, saturday)
        val dayWage = 10000.0 / 21.75

        assertEquals(dayWage, realtime.dailyWage, 0.0)
        assertEquals(dayWage / 4.0, realtime.hourlyRate, 1e-12)
        assertEquals(ScheduleCalculator.rates(monthly, schedule, saturday).hourlyRate, realtime.hourlyRate, 1e-9)
    }

    @Test
    fun `排期未启用时按日折算与原口径逐位一致`() {
        val monthly = settings(PayMode.MONTHLY, 10000.0)
        val plain = (RateCalculator.validate(monthly) as RateCalculator.SettingsValidation.Accepted).rates
        val byDate = accepted(monthly, WorkSchedule(), saturday)

        assertEquals(plain.hourlyRate, byDate.hourlyRate, 0.0)
        assertEquals(plain.dailyWage, byDate.dailyWage, 0.0)
        assertEquals(plain.decimals, byDate.decimals)
    }

    @Test
    fun `日薪与年薪同样按当日窗口折算`() {
        val schedule = weekendSchedule()
        val daily = accepted(settings(PayMode.DAILY, 200.0), schedule, saturday)
        assertEquals(200.0, daily.dailyWage, 0.0)
        assertEquals(50.0, daily.hourlyRate, 0.0)

        val yearly = accepted(settings(PayMode.YEARLY, 120000.0), schedule, saturday)
        val yearDayWage = (120000.0 / 12.0) / 21.75
        assertEquals(yearDayWage, yearly.dailyWage, 0.0)
        assertEquals(yearDayWage / 4.0, yearly.hourlyRate, 1e-12)
    }

    @Test
    fun `时薪模式下排期日工资等于时薪乘当日窗口总时长`() {
        val schedule = weekendSchedule()
        val hourly = settings(PayMode.HOURLY, 60.0)

        val saturdayRates = ScheduleCalculator.rates(hourly, schedule, saturday)
        assertEquals(240.0, saturdayRates.dailyWage, 0.0)
        assertEquals(60.0, saturdayRates.hourlyRate, 0.0)
        assertEquals("W × H_eff 必须等于 D", 240.0, saturdayRates.fullAmount, 0.0)

        val fridayRates = ScheduleCalculator.rates(hourly, schedule, friday)
        assertEquals(480.0, fridayRates.dailyWage, 0.0)
        assertEquals(60.0, fridayRates.hourlyRate, 0.0)

        val realtime = accepted(hourly, schedule, saturday)
        assertEquals(240.0, realtime.dailyWage, 0.0)
        assertEquals(60.0, realtime.hourlyRate, 0.0)
    }
}
