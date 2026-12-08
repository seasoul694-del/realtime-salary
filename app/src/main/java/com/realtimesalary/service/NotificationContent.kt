package com.realtimesalary.service

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.TimerState
import java.util.Locale

/**
 * 通知文案里的数值部分，对应计划书 5.3 的标题与正文。
 *
 * 本类只做格式化，不持有 Android 对象、不读系统状态，因此可以在 JVM 单元测试里直接覆盖
 * 5.3 的数值口径：金额按 3.6 的显示小数位 d 输出、计时器 HH:MM:SS、倍率一位小数。
 * 标题与正文的文案模板放在 `res/values/strings.xml`，由 [EarningsService] 用 `getString` 组装。
 *
 * 时薪与小数位的取值顺序（队长 2026-12-08 补充口径第 2 条）：
 * 1. 优先用调用方传入的仓储当前设置 [SalarySettings] 重新折算，
 *    因为引擎缓存的设置在设置页保存后可能滞后到下一次写账本；
 * 2. 仓储设置缺失或未通过 3.8 校验时，退回引擎状态 [EarningUiState.hourlyRate] 与
 *    [EarningUiState.decimals]。
 *
 * @property todayAmountText 今日累计金额，带货币符号，按 d 位小数输出。
 * @property clockText 本次计时，格式 HH:MM:SS，小时位不封顶。
 * @property hourlyText 标准时薪，带货币符号，按 d 位小数输出。
 * @property multiplierText 当前倍率，保留一位小数，例如 1.5。
 * @property paused 是否处于暂停状态，true 时通知标题改为「已暂停」。
 */
data class NotificationFields(
    val todayAmountText: String,
    val clockText: String,
    val hourlyText: String,
    val multiplierText: String,
    val paused: Boolean,
)

/**
 * 5.3 的通知刷新策略与通知数值口径。
 *
 * 刷新频率的四条口径见 [refreshIntervalMs]：前台与后台亮屏每秒一次，熄屏每 10 秒一次。
 * 通知被用户关闭时不刷新，由 [EarningsService] 停止刷新循环，计时本身继续，回前台补算。
 */
object NotificationContent {

    /** 5.3：应用在前台或后台亮屏时，通知每秒刷新一次。 */
    const val SCREEN_ON_INTERVAL_MS: Long = 1_000L

    /** 5.3：熄屏后每 10 秒刷新一次，降低唤醒频率。 */
    const val SCREEN_OFF_INTERVAL_MS: Long = 10_000L

    /** 5.3：按屏幕状态选择刷新间隔，屏幕亮着 1 秒，熄屏 10 秒。 */
    fun refreshIntervalMs(screenOn: Boolean): Long =
        if (screenOn) SCREEN_ON_INTERVAL_MS else SCREEN_OFF_INTERVAL_MS

    /**
     * 从引擎状态与仓储设置取通知要显示的数值，不修改引擎状态、不读写存储。
     *
     * @param settings 仓储里的当前设置，用于重新折算时薪与小数位；为 null 或校验未通过时
     *   退回引擎状态里的折算值。
     */
    fun fields(state: EarningUiState, settings: SalarySettings? = null): NotificationFields {
        val rates = settings?.let { candidate ->
            (RateCalculator.validate(candidate) as? RateCalculator.SettingsValidation.Accepted)?.rates
        }
        val decimals = rates?.decimals ?: state.decimals
        val hourlyRate = rates?.hourlyRate ?: state.hourlyRate
        return NotificationFields(
            todayAmountText = "¥" + MoneyFormat.formatPlain(state.sample.todayAmount, decimals),
            clockText = clockText(state.sample.sessionElapsedMs),
            hourlyText = "¥" + MoneyFormat.formatPlain(hourlyRate, decimals),
            multiplierText = multiplierText(state.multiplier),
            paused = state.timerState == TimerState.PAUSED,
        )
    }

    /**
     * 计时器文本 HH:MM:SS，与 4.2 第 4 项首页计时器同一口径。
     *
     * 负数按 0 处理，避免时钟回拨在通知里出现负时长。
     */
    fun clockText(elapsedMs: Long): String {
        val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /** 倍率文本，保留一位小数，与 3.4 的四个合法取值 1.0、1.5、2.0、3.0 一致。 */
    fun multiplierText(value: Double): String = String.format(Locale.CHINA, "%.1f", value)
}
