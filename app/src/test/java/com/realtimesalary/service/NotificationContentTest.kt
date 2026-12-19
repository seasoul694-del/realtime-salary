package com.realtimesalary.service

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EarningSample
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.TimerState
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖计划书 5.3 的通知刷新策略与通知文案数值口径（M4）。
 *
 * 这些用例只依赖纯 JVM 类，验证四件事：
 * - 刷新间隔：亮屏 1 秒、熄屏 10 秒；
 * - 标题金额与正文时薪按 3.6 的显示小数位 d 输出；
 * - 正文计时器 HH:MM:SS，小时位不封顶，负时长按 0；
 * - 暂停态标记，以及时薪优先取仓储当前设置（队长补充口径第 2 条）。
 */
class NotificationContentTest {

    private val defaultSettings = SalarySettings(
        mode = PayMode.HOURLY,
        amount = 63.29,
        dailyHours = 8.0,
        holidayDays = 0,
        payDaysPerMonth = 21.75,
        decimals = 2,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    @Test
    fun runningFieldsMatchSection53Sample() {
        val fields = NotificationContent.fields(
            state(
                timerState = TimerState.RUNNING,
                elapsedMs = 5_025_000L,
                todayAmount = 123.45,
                multiplier = 1.5,
            ),
        )
        assertEquals("¥123.45", fields.todayAmountText)
        assertEquals("01:23:45", fields.clockText)
        assertEquals("¥63.29", fields.hourlyText)
        assertEquals("1.5", fields.multiplierText)
        assertEquals(false, fields.paused)
    }

    @Test
    fun pausedStateIsMarkedForTitleSwitch() {
        val fields = NotificationContent.fields(
            state(timerState = TimerState.PAUSED, elapsedMs = 61_000L, todayAmount = 1.0),
        )
        assertTrue("暂停态必须让通知标题改为「已暂停」", fields.paused)
        assertEquals("00:01:01", fields.clockText)
    }

    @Test
    fun hourlyRateFollowsScheduleHoursOfThatDate() {
        // 2026-12-19 主人裁决：实时页的每日工时跟随排期。月薪 10000、排期每天 4 小时时，
        // 通知里的时薪按 D ÷ 4 折算，不再按账本工时 8 小时。
        val monthly = defaultSettings.copy(mode = PayMode.MONTHLY, amount = 10000.0)
        val schedule = WorkSchedule(
            windows = listOf(ScheduleWindow(540, 780, 1.0)),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        val engineState = state(timerState = TimerState.RUNNING, elapsedMs = 0L)

        val fields = NotificationContent.fields(engineState, monthly, schedule, LocalDate.of(2026, 12, 18))

        assertEquals("时薪必须按当日排期窗口折算", "¥114.94", fields.hourlyText)
    }

    @Test
    fun hourlyRatePrefersRepositorySettingsOverEngineCache() {
        val engineState = state(timerState = TimerState.RUNNING, elapsedMs = 3_600_000L)
        assertEquals("¥63.29", NotificationContent.fields(engineState).hourlyText)
        val updatedSettings = defaultSettings.copy(amount = 100.0)
        val fields = NotificationContent.fields(engineState, updatedSettings)
        assertEquals("时薪必须取仓储当前设置重新折算", "¥100.00", fields.hourlyText)
    }

    @Test
    fun invalidRepositorySettingsFallBackToEngineRates() {
        val engineState = state(timerState = TimerState.RUNNING, elapsedMs = 0L)
        val invalid = defaultSettings.copy(amount = 0.0)
        val fields = NotificationContent.fields(engineState, invalid)
        assertEquals("设置未通过 3.8 校验时退回引擎折算值", "¥63.29", fields.hourlyText)
    }

    @Test
    fun decimalsFollowSection36() {
        val fourDecimals = defaultSettings.copy(decimals = 4)
        val fields = NotificationContent.fields(
            state(timerState = TimerState.RUNNING, todayAmount = 1.234567, settings = fourDecimals),
            fourDecimals,
        )
        assertEquals("¥1.2346", fields.todayAmountText)
        assertEquals("¥63.2900", fields.hourlyText)
    }

    @Test
    fun adaptiveDecimalsForSmallHourlyRate() {
        // H = 0.5 时 d = clamp(ceil(log10(7200)), 2, 6) = 4，对应 3.6 的自适应规则。
        val smallRate = defaultSettings.copy(amount = 0.5, decimals = 0)
        val fields = NotificationContent.fields(
            state(timerState = TimerState.RUNNING, todayAmount = 0.512345, settings = smallRate),
            smallRate,
        )
        assertEquals("¥0.5123", fields.todayAmountText)
        assertEquals("¥0.5000", fields.hourlyText)
    }

    @Test
    fun amountRoundingIsHalfUp() {
        val fields = NotificationContent.fields(
            state(timerState = TimerState.RUNNING, todayAmount = 0.125),
        )
        assertEquals("3.5 的舍入一律 HALF_UP，0.125 保留两位是 0.13", "¥0.13", fields.todayAmountText)
    }

    @Test
    fun clockTextNeverShowsNegativeOrTruncatesHours() {
        assertEquals("00:00:00", NotificationContent.clockText(0L))
        assertEquals("00:00:00", NotificationContent.clockText(999L))
        assertEquals("00:00:00", NotificationContent.clockText(-5_000L))
        assertEquals("01:01:01", NotificationContent.clockText(3_661_000L))
        assertEquals("10:00:00", NotificationContent.clockText(36_000_000L))
    }

    @Test
    fun refreshIntervalFollowsScreenState() {
        assertEquals(1_000L, NotificationContent.refreshIntervalMs(screenOn = true))
        assertEquals(10_000L, NotificationContent.refreshIntervalMs(screenOn = false))
    }

    @Test
    fun multiplierTextUsesOneDecimal() {
        assertEquals("1.0", NotificationContent.multiplierText(1.0))
        assertEquals("1.5", NotificationContent.multiplierText(1.5))
        assertEquals("2.0", NotificationContent.multiplierText(2.0))
        assertEquals("3.0", NotificationContent.multiplierText(3.0))
    }

    @Test
    fun idleStateStillProducesZeroTexts() {
        val fields = NotificationContent.fields(state(timerState = TimerState.IDLE))
        assertEquals("¥0.00", fields.todayAmountText)
        assertEquals("00:00:00", fields.clockText)
        assertEquals("1.0", fields.multiplierText)
        assertEquals(false, fields.paused)
    }

    private fun state(
        timerState: TimerState = TimerState.RUNNING,
        elapsedMs: Long = 0L,
        todayAmount: Double = 0.0,
        multiplier: Double = 1.0,
        settings: SalarySettings = defaultSettings,
    ): EarningUiState {
        val validation = RateCalculator.validate(settings)
        val rates = (validation as RateCalculator.SettingsValidation.Accepted).rates
        return EarningUiState(
            timerState = timerState,
            settings = settings,
            rates = rates,
            settingsError = null,
            multiplier = multiplier,
            segments = emptyList(),
            sample = EarningSample(
                dayKey = "2026-12-08",
                sessionElapsedMs = elapsedMs,
                sessionAmount = 0.0,
                todayElapsedMs = elapsedMs,
                todayAmount = todayAmount,
            ),
            recovery = null,
            clockWarning = null,
            notice = null,
        )
    }
}
