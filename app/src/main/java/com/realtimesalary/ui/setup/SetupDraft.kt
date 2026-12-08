package com.realtimesalary.ui.setup

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.domain.RateCalculator
import java.math.BigDecimal

/**
 * 薪资设置页的草稿模型，对应 4.3 的六项，不依赖 Android 与 Compose。
 *
 * 校验与折算全部复用 3.2、3.3、3.6、3.8 的 [RateCalculator]，本类只负责：
 * - 把已保存的设置转成可编辑草稿，编辑期间不写回存储；
 * - 按 4.3 第 3、4 项的步进与范围调整工时和假期天数；
 * - 生成折算预览卡需要的四个数值与提示文案；
 * - 保存时把草稿还原成完整的 [SalarySettings]，未在页面上出现的字段原样保留。
 */
data class SetupDraft(
    val mode: PayMode,
    val amountText: String,
    val dailyHours: Double,
    val holidayDays: Int,
    val decimals: Int,
    val payDaysPerMonth: Double,
    val keepScreenOn: Boolean,
    val backgroundNotification: Boolean,
) {

    /** 4.3 第 4 项：假期天数仅月薪与年薪模式显示。 */
    val holidayVisible: Boolean
        get() = mode == PayMode.MONTHLY || mode == PayMode.YEARLY

    fun withMode(value: PayMode): SetupDraft {
        val nextVisible = value == PayMode.MONTHLY || value == PayMode.YEARLY
        // 4.3 第 4 项：假期天数只对月薪与年薪生效，切到其他模式时清零，避免隐藏的旧值继续参与折算。
        return copy(mode = value, holidayDays = if (nextVisible) holidayDays else 0)
    }

    fun withAmountText(value: String): SetupDraft = copy(amountText = value)

    /** 4.3 第 3 项：减号、加号按钮，步进 0.5，范围 0.5 至 24。 */
    fun stepHours(delta: Double): SetupDraft = copy(dailyHours = clampHours(dailyHours + delta))

    /** 4.3 第 4 项：减号、加号按钮，步进 1，范围 0 至 21。 */
    fun stepHoliday(delta: Int): SetupDraft =
        copy(holidayDays = (holidayDays + delta).coerceIn(MIN_HOLIDAY_DAYS, MAX_HOLIDAY_DAYS))

    /** 换算后的设置对象；金额无法解析时按 0 处理，交给 3.8 的校验拒绝保存。 */
    fun toSettings(): SalarySettings = SalarySettings(
        mode = mode,
        amount = parseAmount(amountText) ?: 0.0,
        dailyHours = clampHours(dailyHours),
        holidayDays = holidayDays.coerceIn(MIN_HOLIDAY_DAYS, MAX_HOLIDAY_DAYS),
        payDaysPerMonth = payDaysPerMonth,
        decimals = decimals,
        keepScreenOn = keepScreenOn,
        backgroundNotification = backgroundNotification,
    )

    /** 保存前校验，4.3 第 6 项“校验通过后写回设置”。 */
    fun preview(): SetupPreview = buildPreview(this)

    companion object {

        /** 4.3 第 3 项步进 0.5。 */
        const val HOURS_STEP: Double = 0.5

        /** 4.3 第 3 项下限 0.5。 */
        const val MIN_DAILY_HOURS: Double = 0.5

        /** 4.3 第 3 项上限 24。 */
        const val MAX_DAILY_HOURS: Double = 24.0

        /** 4.3 第 4 项步进 1。 */
        const val HOLIDAY_STEP: Int = 1

        /** 4.3 第 4 项下限 0。 */
        const val MIN_HOLIDAY_DAYS: Int = 0

        /** 4.3 第 4 项上限 21。 */
        const val MAX_HOLIDAY_DAYS: Int = 21

        /** 打开页面时用已保存的设置填充草稿。 */
        fun fromSettings(settings: SalarySettings): SetupDraft = SetupDraft(
            mode = settings.mode,
            amountText = amountToInput(settings.amount),
            dailyHours = clampHours(settings.dailyHours),
            holidayDays = settings.holidayDays.coerceIn(MIN_HOLIDAY_DAYS, MAX_HOLIDAY_DAYS),
            decimals = settings.decimals,
            payDaysPerMonth = settings.payDaysPerMonth,
            keepScreenOn = settings.keepScreenOn,
            backgroundNotification = settings.backgroundNotification,
        )

        /** 金额转输入框文本：整数不带小数点，小数保留原始位数。 */
        fun amountToInput(amount: Double): String {
            if (!amount.isFinite() || amount <= 0.0) return ""
            return BigDecimal.valueOf(amount).stripTrailingZeros().toPlainString()
        }

        /** 解析输入框金额，空文本、非数字、NaN 与无穷返回 null。 */
        fun parseAmount(text: String): Double? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val value = trimmed.toDoubleOrNull() ?: return null
            if (!value.isFinite()) return null
            return value
        }

        /** 把工时吸附到 0.5 的整数倍并限制在 0.5 至 24。 */
        fun clampHours(value: Double): Double {
            if (!value.isFinite()) return MIN_DAILY_HOURS
            val grid = Math.round(value / HOURS_STEP) * HOURS_STEP
            return grid.coerceIn(MIN_DAILY_HOURS, MAX_DAILY_HOURS)
        }
    }
}

/**
 * 4.3 第 5、6 项的折算预览与保存校验结果。
 *
 * @property dailyWageText 日工资 D，小数位取 d；金额无效时为 null，界面显示占位。
 * @property hourlyText 时薪 H，小数位取 d。
 * @property perSecondText 每秒收入 H ÷ 3600，至少 4 位小数，最多 6 位。
 * @property decimalsText 跳动小数位说明，例如“2 位（自适应）”。
 * @property holidayHint 3.8 的假期上限提示，未触及时为 null。
 * @property errorText 保存被拒绝的原因，可直接展示；null 表示可以保存。
 */
data class SetupPreview(
    val dailyWageText: String?,
    val hourlyText: String?,
    val perSecondText: String?,
    val decimalsText: String,
    val holidayHint: String?,
    val errorText: String?,
) {
    val canSave: Boolean get() = errorText == null
}

/** 4.3 第 5、6 项的实现，输入为草稿，输出为预览文案与校验结论。 */
fun buildPreview(draft: SetupDraft): SetupPreview {
    val amount = SetupDraft.parseAmount(draft.amountText)
    if (amount == null) {
        return SetupPreview(
            dailyWageText = null,
            hourlyText = null,
            perSecondText = null,
            decimalsText = decimalsLabel(draft.decimals, null),
            holidayHint = null,
            errorText = AMOUNT_REQUIRED_MESSAGE,
        )
    }
    val settings = draft.copy(amountText = draft.amountText).toSettings()
    return when (val validation = RateCalculator.validate(settings)) {
        is RateCalculator.SettingsValidation.Rejected -> SetupPreview(
            dailyWageText = null,
            hourlyText = null,
            perSecondText = null,
            decimalsText = decimalsLabel(draft.decimals, null),
            holidayHint = null,
            errorText = validation.reason.message,
        )

        is RateCalculator.SettingsValidation.Accepted -> {
            val rates = validation.rates
            val d = rates.decimals
            val perSecondDecimals = d.coerceAtLeast(PER_SECOND_MIN_DECIMALS).coerceAtMost(MoneyFormat.MAX_DECIMALS)
            SetupPreview(
                dailyWageText = HomeAmounts.money(rates.dailyWage, d),
                hourlyText = HomeAmounts.money(rates.hourlyRate, d),
                perSecondText = HomeAmounts.money(rates.hourlyRate / 3600.0, perSecondDecimals),
                decimalsText = decimalsLabel(draft.decimals, d),
                holidayHint = if (draft.holidayVisible) {
                    RateCalculator.holidayLimitPrompt(validation)
                } else {
                    null
                },
                errorText = null,
            )
        }
    }
}

/** 金额文案工具，与首页共用同一套舍入与货币符号。 */
internal object HomeAmounts {
    fun money(amount: Double, decimals: Int): String = "¥" + MoneyFormat.format(amount, decimals)
}

private const val AMOUNT_REQUIRED_MESSAGE = "请输入有效金额"

/** 每秒收入至少显示 4 位小数。 */
private const val PER_SECOND_MIN_DECIMALS = 4

private fun decimalsLabel(override: Int, resolved: Int?): String = when {
    resolved == null -> {
        if (override == MoneyFormat.AUTO_DECIMALS) "自动" else "$override 位（固定）"
    }

    override == MoneyFormat.AUTO_DECIMALS -> "$resolved 位（自适应）"
    else -> "$resolved 位（固定）"
}
