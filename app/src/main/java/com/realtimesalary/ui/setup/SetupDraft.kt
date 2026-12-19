package com.realtimesalary.ui.setup

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.domain.RateCalculator
import java.math.BigDecimal

/**
 * 薪资设置页的草稿模型，不依赖 Android 与 Compose。
 *
 * 2026-12-19 主人裁决（计划书第 16 节）：4.3 第 3 项「每日工时」与第 4 项「假期天数」从页面去掉。
 * [dailyHours] 只用于原样保留账本里已保存的值，页面不再编辑它；实时页实际使用的工时由
 * [RateCalculator.effectiveDailyHours] 按当日排期折算。[SalarySettings.holidayDays] 保存时恒为 0。
 *
 * 校验与折算全部复用 3.2、3.3、3.6、3.8 的 [RateCalculator]，本类只负责：
 * - 把已保存的设置转成可编辑草稿，编辑期间不写回存储；
 * - 生成折算预览卡需要的四个数值与校验结论；
 * - 保存时把草稿还原成完整的 [SalarySettings]，未在页面上出现的字段原样保留。
 */
data class SetupDraft(
    val mode: PayMode,
    val amountText: String,
    val dailyHours: Double,
    val decimals: Int,
    val payDaysPerMonth: Double,
    val keepScreenOn: Boolean,
    val backgroundNotification: Boolean,
) {

    fun withMode(value: PayMode): SetupDraft = copy(mode = value)

    fun withAmountText(value: String): SetupDraft = copy(amountText = value)

    /**
     * 换算后的设置对象；金额无法解析时按 0 处理，交给 3.8 的校验拒绝保存。
     *
     * [dailyHours] 原样保留账本里已保存的值。假期天数恒为 0：旧账本里的非 0 值在下一次
     * 保存薪资设置时归 0。
     */
    fun toSettings(): SalarySettings = SalarySettings(
        mode = mode,
        amount = parseAmount(amountText) ?: 0.0,
        dailyHours = clampHours(dailyHours),
        holidayDays = 0,
        payDaysPerMonth = payDaysPerMonth,
        decimals = decimals,
        keepScreenOn = keepScreenOn,
        backgroundNotification = backgroundNotification,
    )

    /**
     * 保存前校验，4.3 第 6 项“校验通过后写回设置”。
     *
     * @param dailyHours 预览折算使用的每日工时，页面传跟随排期后的当日工时；传 null 时用账本保存的值。
     *   只影响预览，不写回草稿。
     */
    fun preview(dailyHours: Double? = null): SetupPreview = buildPreview(this, dailyHours)

    companion object {

        /** 4.3 第 3 项步进 0.5。 */
        const val HOURS_STEP: Double = 0.5

        /** 4.3 第 3 项下限 0.5。 */
        const val MIN_DAILY_HOURS: Double = 0.5

        /** 4.3 第 3 项上限 24。 */
        const val MAX_DAILY_HOURS: Double = 24.0

        /** 打开页面时用已保存的设置填充草稿。假期天数不再进入草稿，保存时恒为 0。 */
        fun fromSettings(settings: SalarySettings): SetupDraft = SetupDraft(
            mode = settings.mode,
            amountText = amountToInput(settings.amount),
            dailyHours = clampHours(settings.dailyHours),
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

        /**
         * 草稿的扁平保存形式，供旋转屏幕重建界面后恢复，2026-12-19 新增。
         * 依次是模式名、金额文本、每日工时、小数位、月计薪天数、保持常亮、后台通知。
         * [toSaved] 与 [fromSaved] 互为逆运算；空列表表示没有草稿。
         */
        fun toSaved(draft: SetupDraft?): List<String> {
            if (draft == null) return emptyList()
            return listOf(
                draft.mode.name,
                draft.amountText,
                draft.dailyHours.toString(),
                draft.decimals.toString(),
                draft.payDaysPerMonth.toString(),
                draft.keepScreenOn.toString(),
                draft.backgroundNotification.toString(),
            )
        }

        /** 从 [toSaved] 的保存形式恢复草稿；长度不对或内容无法解析时按默认值兜底，空列表返回 null。 */
        fun fromSaved(values: List<String>): SetupDraft? {
            if (values.isEmpty()) return null
            if (values.size < 7) return null
            return SetupDraft(
                mode = PayMode.entries.firstOrNull { it.name == values[0] } ?: PayMode.MONTHLY,
                amountText = values[1],
                dailyHours = clampHours(values[2].toDoubleOrNull() ?: MIN_DAILY_HOURS),
                decimals = values[3].toIntOrNull() ?: 0,
                payDaysPerMonth = values[4].toDoubleOrNull() ?: 21.75,
                keepScreenOn = values[5].toBooleanStrictOrNull() ?: true,
                backgroundNotification = values[6].toBooleanStrictOrNull() ?: true,
            )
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
 * @property errorText 保存被拒绝的原因，可直接展示；null 表示可以保存。
 */
data class SetupPreview(
    val dailyWageText: String?,
    val hourlyText: String?,
    val perSecondText: String?,
    val decimalsText: String,
    val errorText: String?,
) {
    val canSave: Boolean get() = errorText == null
}

/**
 * 4.3 第 5、6 项的实现，输入为草稿，输出为预览文案与校验结论。
 *
 * [dailyHours] 是预览折算使用的每日工时。页面传跟随排期后的当日工时，使预览卡的时薪与每秒收入
 * 同实时页、排期页一致；传 null 时用账本里保存的值。只影响预览，不写回草稿。
 */
fun buildPreview(draft: SetupDraft, dailyHours: Double? = null): SetupPreview {
    val amount = SetupDraft.parseAmount(draft.amountText)
    if (amount == null) {
        return SetupPreview(
            dailyWageText = null,
            hourlyText = null,
            perSecondText = null,
            decimalsText = decimalsLabel(draft.decimals, null),
            errorText = AMOUNT_REQUIRED_MESSAGE,
        )
    }
    val saved = draft.toSettings()
    val settings = if (dailyHours == null) saved else saved.copy(dailyHours = dailyHours)
    return when (val validation = RateCalculator.validate(settings)) {
        is RateCalculator.SettingsValidation.Rejected -> SetupPreview(
            dailyWageText = null,
            hourlyText = null,
            perSecondText = null,
            decimalsText = decimalsLabel(draft.decimals, null),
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
