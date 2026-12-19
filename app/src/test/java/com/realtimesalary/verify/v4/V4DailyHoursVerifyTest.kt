package com.realtimesalary.verify.v4

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收专项 2：每日工时跟随排期（计划书第 16 节 2026-12-19 第 3 条）。
 *
 * 期望值全部由 [V4Calc] 按文档公式独立复算，不调用被测实现的折算结果作为期望。
 */
class V4DailyHoursVerifyTest {

    private val mon = v4Day(2026, 12, 14)
    private val tue = v4Day(2026, 12, 15)
    private val fri = v4Day(2026, 12, 18)
    private val sat = v4Day(2026, 12, 19)
    private val sun = v4Day(2026, 12, 20)

    private val work8h = listOf(v4Win(9, 12), v4Win(13, 18))
    private val work4h = listOf(v4Win(9, 13))

    // ---------- effectiveDailyHours 的分支 ----------

    @Test
    fun `排期未启用时取账本保存值 默认 8 与自定义 6 均不变`() {
        val schedule = v4Schedule(work4h, enabled = false, enabledFrom = mon)
        val default = RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 8.0), schedule, mon)
        val custom = RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, mon)
        val weekend = RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, sat)

        assertEquals(8.0, default, 0.0)
        assertEquals(6.0, custom, 0.0)
        assertEquals(6.0, weekend, 0.0)
    }

    @Test
    fun `排期启用时工作日与周末各取当日那套窗口总时长`() {
        val schedule = v4Schedule(
            windows = work8h,
            enabled = true,
            enabledFrom = mon,
            weekendWindows = work4h,
            weekendEnabled = true,
        )

        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(), schedule, mon), 0.0)
        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(), schedule, fri), 0.0)
        assertEquals(4.0, RateCalculator.effectiveDailyHours(v4Settings(), schedule, sat), 0.0)
        assertEquals(4.0, RateCalculator.effectiveDailyHours(v4Settings(), schedule, sun), 0.0)
    }

    @Test
    fun `周末未单独设置时周末沿用工作日那套的时长`() {
        val schedule = v4Schedule(windows = work8h, enabled = true, enabledFrom = mon)

        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, sat), 0.0)
        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, sun), 0.0)
    }

    @Test
    fun `周末启用但零段时每日工时取工作日那套的总时长`() {
        val schedule = v4Schedule(
            windows = listOf(v4Win(8, 12), v4Win(13, 17)),
            enabled = true,
            enabledFrom = mon,
            weekendWindows = emptyList(),
            weekendEnabled = true,
        )

        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, sat), 0.0)
        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, sun), 0.0)
        assertEquals(8.0, RateCalculator.effectiveDailyHours(v4Settings(dailyHours = 6.0), schedule, tue), 0.0)
    }

    // ---------- 四种薪资模式逐项复算 ----------

    @Test
    fun `四种薪资模式 validateForDate 的日工资与时薪逐项等于独立复算值`() {
        val schedule = v4Schedule(work4h, enabled = true, enabledFrom = mon)
        val cases = listOf(
            PayMode.HOURLY to 100.0,
            PayMode.DAILY to 500.0,
            PayMode.MONTHLY to 10_000.0,
            PayMode.YEARLY to 120_000.0,
        )
        for ((mode, amount) in cases) {
            val settings = v4Settings(mode = mode, amount = amount, dailyHours = 8.0)
            val validation = RateCalculator.validateForDate(settings, schedule, mon)
            assertTrue("模式 $mode 应通过校验", validation is RateCalculator.SettingsValidation.Accepted)
            val rates = (validation as RateCalculator.SettingsValidation.Accepted).rates
            val expectedD = V4Calc.dailyWage(mode, amount, 4.0)
            val expectedH = V4Calc.hourlyRate(mode, amount, 4.0)

            assertEquals("模式 $mode 的日工资", expectedD, rates.dailyWage, 1e-12)
            assertEquals("模式 $mode 的时薪", expectedH, rates.hourlyRate, 1e-12)
            assertEquals("模式 $mode 的 p′", V4Calc.payDays(), rates.payDaysPerMonth, 0.0)
            assertEquals("模式 $mode 的自适应小数位", V4Calc.decimalsOf(expectedH), rates.decimals)
        }
    }

    @Test
    fun `旧账本非零假期天数仍按摊薄公式参与折算`() {
        // 计划书第 16 节：p′ = max(p − x, 1) 保留在计费内核，x 恒为 0 时 p′ = p。
        val settings = v4Settings(amount = 10_000.0, holidayDays = 2, dailyHours = 8.0)
        val schedule = v4Schedule(work8h, enabled = true, enabledFrom = mon)

        val rates = (RateCalculator.validateForDate(settings, schedule, mon)
            as RateCalculator.SettingsValidation.Accepted).rates

        assertEquals(19.75, rates.payDaysPerMonth, 0.0)
        assertEquals(506.32911392405066, rates.dailyWage, 1e-12)
        assertEquals(V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2), rates.hourlyRate, 1e-12)
    }

    @Test
    fun `月薪年薪日薪三种模式下实时时薪与排期时薪数值一致且显示相同`() {
        val cases = listOf(
            PayMode.DAILY to 500.0,
            PayMode.MONTHLY to 10_000.0,
            PayMode.YEARLY to 120_000.0,
        )
        val schedules = listOf(
            "W=4" to v4Schedule(work4h, enabled = true, enabledFrom = mon),
            "W=9" to v4Schedule(listOf(v4Win(9, 12), v4Win(13, 19)), enabled = true, enabledFrom = mon),
        )
        for ((label, schedule) in schedules) {
            for ((mode, amount) in cases) {
                val settings = v4Settings(mode = mode, amount = amount, dailyHours = 8.0)
                val realtime = (RateCalculator.validateForDate(settings, schedule, mon)
                    as RateCalculator.SettingsValidation.Accepted).rates
                val scheduleRates = ScheduleCalculator.ratesOrNull(settings, schedule, mon)!!
                val windowHours = scheduleRates.windowMinutes / 60.0
                val expectedD = V4Calc.dailyWage(mode, amount, windowHours)
                val expectedHeff = V4Calc.scheduleHourlyRate(mode, amount, windowHours)

                assertTrue(
                    "$label $mode 实时时薪与排期时薪只允许浮点末位差",
                    kotlin.math.abs(realtime.hourlyRate - scheduleRates.hourlyRate) <= 1e-10,
                )
                assertEquals("$label $mode 显示小数位", V4Calc.decimalsOf(expectedHeff), realtime.decimals)
                assertEquals(
                    "$label $mode 显示文本",
                    MoneyFormat.formatPlain(expectedHeff, realtime.decimals),
                    MoneyFormat.formatPlain(realtime.hourlyRate, realtime.decimals),
                )
                assertEquals("$label $mode 显示文本(排期)", MoneyFormat.formatPlain(expectedHeff, realtime.decimals),
                    MoneyFormat.formatPlain(scheduleRates.hourlyRate, scheduleRates.decimals))
                assertEquals("$label $mode 排期日工资 D", expectedD, scheduleRates.dailyWage, 1e-11)
                assertEquals("$label $mode W × H_eff = D", expectedD,
                    windowHours * scheduleRates.hourlyRate, 1e-11)
                assertEquals("$label $mode 当日窗口全额 = D", expectedD, scheduleRates.fullAmount, 1e-11)
            }
        }
    }

    @Test
    fun `时薪模式下排期日工资等于时薪乘当日窗口总时长`() {
        val settings = v4Settings(mode = PayMode.HOURLY, amount = 100.0, dailyHours = 8.0)
        val schedule = v4Schedule(
            windows = listOf(v4Win(9, 13)), // 4 小时
            enabled = true,
            enabledFrom = mon,
            weekendWindows = listOf(v4Win(10, 12, 1.5), v4WinMin(13 * 60, 13 * 60 + 30, 1.5)), // 150 分钟
            weekendEnabled = true,
        )

        val weekday = ScheduleCalculator.ratesOrNull(settings, schedule, mon)!!
        assertEquals(400.0, weekday.dailyWage, 1e-12)
        assertEquals(100.0, weekday.hourlyRate, 1e-12)
        assertEquals(400.0, weekday.fullAmount, 1e-12)

        val weekend = ScheduleCalculator.ratesOrNull(settings, schedule, sat)!!
        assertEquals("周末窗口 2 小时 + 30 分钟 = 2.5 小时", 150, weekend.windowMinutes)
        assertEquals(250.0, weekend.dailyWage, 1e-12)
        assertEquals(100.0, weekend.hourlyRate, 1e-12)
        assertEquals(250.0, weekend.fullAmount, 1e-12)
        assertEquals(
            V4Calc.scheduleHourlyRate(PayMode.HOURLY, 100.0, 2.5),
            weekend.hourlyRate,
            1e-12,
        )

        val realtimeSat = (RateCalculator.validateForDate(settings, schedule, sat)
            as RateCalculator.SettingsValidation.Accepted).rates
        assertEquals(2.5, RateCalculator.effectiveDailyHours(settings, schedule, sat), 0.0)
        assertEquals(100.0, realtimeSat.hourlyRate, 0.0)
        assertEquals(250.0, realtimeSat.dailyWage, 1e-12)
    }

    @Test
    fun `周末不工作时排期算不出时薪但实时页工时仍取工作日总时长`() {
        val settings = v4Settings(mode = PayMode.MONTHLY, amount = 10_000.0, dailyHours = 6.0)
        val schedule = v4Schedule(
            windows = work8h,
            enabled = true,
            enabledFrom = mon,
            weekendWindows = emptyList(),
            weekendEnabled = true,
        )

        assertNull(ScheduleCalculator.ratesOrNull(settings, schedule, sat))
        assertEquals(8.0, RateCalculator.effectiveDailyHours(settings, schedule, sat), 0.0)
        val rates = (RateCalculator.validateForDate(settings, schedule, sat)
            as RateCalculator.SettingsValidation.Accepted).rates
        assertEquals(V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0), rates.hourlyRate, 1e-12)
    }

    // ---------- 引擎分段快照与实时页状态 ----------

    @Test
    fun `引擎开始与切倍率时新分段的时薪按当日窗口总时长快照`() = runBlocking {
        val schedule = v4Schedule(work4h, enabled = true, enabledFrom = mon)
        val rig = v4Rig(
            v4Ledger(settings = v4Settings(mode = PayMode.MONTHLY, amount = 10_000.0), schedule = schedule),
            v4Wall(mon, 9),
        )
        val expectedH = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 4.0)
        rig.engine.initialize()

        assertEquals(OperationResult.Success, rig.engine.start())
        val first = rig.gateway.stored.sessions.single().segments.single()
        assertEquals("开始分段的时薪快照", expectedH, first.hourlyRate, 1e-12)
        assertEquals(4.0, rig.engine.uiState.value.dailyHours, 0.0)
        assertEquals(expectedH, rig.engine.uiState.value.hourlyRate, 1e-12)
        assertEquals(expectedH * 4.0, rig.engine.uiState.value.dailyTargetAmount, 1e-11)
        assertEquals(8.0, rig.engine.uiState.value.settings.dailyHours, 0.0) // 设置对象不被写回

        rig.clock.advance(10 * 60_000L)
        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))
        val segments = rig.gateway.stored.sessions.single().segments
        assertEquals(2, segments.size)
        assertEquals("切倍率新分段的时薪快照", expectedH, segments.last().hourlyRate, 1e-12)
        assertEquals(1.5, segments.last().multiplier, 0.0)
    }

    @Test
    fun `引擎在周末阈值日按当日那一套快照时薪`() = runBlocking {
        // 周六 2026-12-19：工作日 8 小时、周末 4 小时，周六 10:00 开始，时薪按周末 W=4 折算。
        val schedule = v4Schedule(
            windows = work8h,
            enabled = true,
            enabledFrom = mon,
            weekendWindows = work4h,
            weekendEnabled = true,
        )
        val settings = v4Settings(mode = PayMode.YEARLY, amount = 120_000.0)
        val rig = v4Rig(v4Ledger(settings = settings, schedule = schedule), v4Wall(sat, 10))
        val expectedH = V4Calc.hourlyRate(PayMode.YEARLY, 120_000.0, 4.0)
        rig.engine.initialize()

        assertEquals(OperationResult.Success, rig.engine.start())
        val snap = rig.gateway.stored.sessions.single().segments.single()
        assertEquals(expectedH, snap.hourlyRate, 1e-12)
        assertEquals(4.0, rig.engine.uiState.value.dailyHours, 0.0)
        // 实时页的「排期今日已记」同日也按周末套计算：窗口 09:00-13:00，10:30 已过 1.5 小时。
        rig.clock.advance(30 * 60_000L)
        val state = rig.engine.tick()
        val expectedSchedule = V4Calc.segmentAmount(90 * 60_000L, expectedH, 1.0)
        assertEquals(expectedSchedule, state.sample.scheduleTodayAmount, 1e-9)
        assertEquals(90 * 60_000L, state.sample.scheduleTodayElapsedMs)
    }
}
