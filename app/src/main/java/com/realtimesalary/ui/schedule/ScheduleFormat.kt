package com.realtimesalary.ui.schedule

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.util.Locale

/**
 * 排期设置页的纯格式化函数，不依赖 Android 与 Compose，可被 JVM 单元测试直接覆盖。
 *
 * 覆盖排期计划书 6.4 的六项里需要文案的部分，取整口径逐条对应设计文档 2.2 的表：
 * - 时间文案 `HH:mm`，分钟数 0 至 1440，1440 表示当日 24:00，依据设计文档 10.4。
 * - 窗口时长 `H:MM`，取 R-6 的同款形式，与首页 `HomeFormat.hoursMinutes` 一致。
 * - 金额一律走 [MoneyFormat] 的 HALF_UP，即 R-1；本文件不出现第二套舍入。
 * - 每秒跳动按 R-7 固定 6 位小数，只用于说明，不参与计算。
 *
 * 本文件不自行实现 W、H_eff、每秒跳动、当日窗口全额任何一个公式：这些值全部取自
 * [ScheduleCalculator.ratesOrNull] 返回的 [ScheduleCalculator.Rates]，依据设计文档 2.3 的
 * F-4 至 F-7 与 F-11。含倍率满额是唯一在界面层相加的量，口径见设计文档 2.5 与 7.3 表第 6 行，
 * 它以每小时时长乘 H_eff 乘该段倍率求和，只作参考值展示，不参与任何计费。
 */
object ScheduleFormat {

    /** R-7：每秒跳动的文案小数位。设计文档 7.3 表第 3 行的样例为 0.017581。 */
    const val PER_SECOND_DECIMALS: Int = 6

    /**
     * 分钟数转 `HH:mm` 文案，[minute] 取 0 至 1440。
     *
     * 1440 输出 `24:00`，这是 `endMinute` 表示当日 24:00 的唯一显示形式；
     * 超出范围的值先夹到 0 至 1440，避免界面出现 25:30 这类不存在的时刻。
     */
    fun timeLabel(minute: Int): String {
        val clamped = minute.coerceIn(0, ScheduleRules.MINUTES_PER_DAY)
        return String.format(Locale.ROOT, "%02d:%02d", clamped / 60, clamped % 60)
    }

    /**
     * 一段的起止文案，形如 `09:00 - 12:00`。
     *
     * 跨午夜时下班时刻是次日时刻，例如 22:00 起步的一段显示 `22:00 - 02:00`，
     * 「次日」标记由调用方用独立标签表达，不拼进本字符串。
     */
    fun windowTimeLabel(window: ScheduleWindow): String =
        "${timeLabel(window.startMinute)} - ${timeLabel(window.endMinute)}"

    /** 时长文案 `H:MM`，分钟数向下取整到分钟，与 R-6 同口径。W 为 480 时输出 `8:00`。 */
    fun durationLabel(totalMinutes: Int): String {
        val minutes = totalMinutes.coerceAtLeast(0)
        return "${minutes / 60}:${String.format(Locale.ROOT, "%02d", minutes % 60)}"
    }

    /** 金额文案，前缀货币符号，小数位由调用方按 [displayDecimals] 决定。 */
    fun money(amount: Double, decimals: Int): String = "¥" + MoneyFormat.format(amount, decimals)

    /**
     * 金额显示小数位。
     *
     * [ScheduleCalculator.Rates.decimals] 是 F-7 的按小时薪自适应值；用户在薪资设置页把小数位
     * 固定为 2、3、4 时，显示以固定值为准，与实时页 `EarningUiState.decimals` 的口径一致。
     * 非法的固定值不会流到此处，[com.realtimesalary.domain.RateCalculator.validate] 已拒绝，
     * 这里仍然回落成自适应值，保证本函数不抛异常。
     */
    fun displayDecimals(rates: ScheduleCalculator.Rates, override: Int): Int = when {
        override == MoneyFormat.AUTO_DECIMALS -> rates.decimals
        override in MoneyFormat.OVERRIDE_DECIMALS -> override
        else -> rates.decimals
    }

    /** 小数位说明是否属于自适应，供界面选择「（自适应）」或「（固定）」措辞。 */
    fun decimalsIsAdaptive(override: Int): Boolean =
        override !in MoneyFormat.OVERRIDE_DECIMALS

    /** 每秒跳动文案，R-7 固定 6 位小数，例如 0.017581。 */
    fun perSecondLabel(perSecondAmount: Double): String =
        MoneyFormat.formatPlain(perSecondAmount, PER_SECOND_DECIMALS)

    /**
     * 含倍率满额，等于各段时长（小时）乘 H_eff 再乘该段倍率之和，见设计文档 2.5。
     *
     * 该值只作参考展示，不得取代当日窗口全额，也不得用作当日窗口目标：当日窗口全额与目标
     * 一律取 D，见设计文档 2.8、F-11 与 F-13。
     */
    fun fullAmountWithMultiplier(
        schedule: WorkSchedule,
        hourlyRate: Double,
        weekend: Boolean = false,
    ): Double {
        var total = 0.0
        for (window in selectedWindows(schedule, weekend)) {
            total += (window.durationMinutes.toDouble() / 60.0) * hourlyRate * window.multiplier
        }
        return total
    }

    /**
     * 各段是否按上班时间从早到晚排列。
     *
     * 排期计划书 8.2 的六行拒绝情形里没有「顺序」一条，因此本函数只供界面给出提示，不阻断保存，
     * 也不改变任何判定：重叠校验由 [ScheduleCalculator.validate] 自行按上班时间排序后进行，
     * 段总时长与段号都不受列表顺序影响。跨午夜的段排在当日早班之前时会触发本提示，
     * 那是用户配置的真实形状，提示只说明界面段号与时间先后不一致，不代表配置非法。
     */
    fun isAscendingByStart(schedule: WorkSchedule, weekend: Boolean = false): Boolean {
        val starts = selectedWindows(schedule, weekend).map { it.startMinute }
        return starts == starts.sorted()
    }

    /**
     * 设置页当前展示的那一套窗口。工作日取 [WorkSchedule.windows]；
     * 周末且已开启单独设置时取 [WorkSchedule.weekendWindows]，周末未开启时沿用工作日，仍取工作日一套。
     */
    private fun selectedWindows(schedule: WorkSchedule, weekend: Boolean): List<ScheduleWindow> =
        if (weekend && schedule.weekendEnabled) schedule.weekendWindows else schedule.windows

    /**
     * 折算预览卡的内容，字段与设计文档 7.3 表的六行一一对应。
     *
     * @property windowText 窗口总时长 W，`H:MM` 形式，R-6。
     * @property hourlyText 排期时薪 H_eff，R-1；无法折算时为 null，界面显示占位。
     * @property perSecondText 每秒跳动，R-7。
     * @property fullDayText 当日窗口全额，按 F-11 等于 D，与倍率无关。
     * @property withMultiplierText 含倍率满额，仅作参考，见设计文档 2.5。
     * @property decimals 金额显示小数位 d，来自 F-7 或用户在薪资设置页的固定值。
     * @property decimalsIsAdaptive d 是否由 F-7 自适应得出。
     * @property errorText 保存被拒绝的原因，原文取自 [ScheduleCalculator.validate]，
     *   即排期计划书 8.2 的六条文案；null 表示校验通过。
     * @property ratesMissing 薪资设置本身通不过校验，排期时薪算不出。
     * @property canSave 是否允许保存，要求排期校验通过且能算出排期时薪。
     */
    data class SchedulePreview(
        val windowText: String,
        val hourlyText: String?,
        val perSecondText: String?,
        val fullDayText: String?,
        val withMultiplierText: String?,
        val decimals: Int,
        val decimalsIsAdaptive: Boolean,
        val errorText: String?,
        val ratesMissing: Boolean,
        val canSave: Boolean,
    )

    /**
     * 用当前草稿实时重算预览卡，不读账本已保存值，依据设计文档 7.3 第 1 段。
     *
     * 校验与折算全部复用 [ScheduleCalculator]，界面层不重复实现任何一条规则。
     *
     * @param weekend 当前正在编辑哪一套，false 为工作日、true 为周末，由设置页的选择传入。
     *   预览只展示这一套的读数；整份草稿能否保存始终取两套一起的校验结果。
     *   周末已开启单独设置但为 0 段（周末不工作）时，读数全部显示占位，不视为薪资设置缺失。
     */
    fun preview(
        draft: ScheduleDraft,
        settings: SalarySettings,
        weekend: Boolean = false,
    ): SchedulePreview {
        val schedule = draft.toSchedule()
        val validation = ScheduleCalculator.validate(schedule)
        val errorText = (validation as? ScheduleCalculator.Validation.Invalid)?.message
        val windows = selectedWindows(schedule, weekend)
        // 折算只看当前这一套：把选中的窗口放进 windows 并关掉周末开关，ratesOrNull 的按日期取法
        // 对任意日期都返回这一套，结果与设置页所选的一套一致，不依赖今天是不是周末。
        val single = schedule.copy(windows = windows, weekendEnabled = false)
        val rates = ScheduleCalculator.ratesOrNull(settings, single)
        if (rates == null) {
            return SchedulePreview(
                windowText = durationLabel(windows.sumOf { it.durationMinutes }),
                hourlyText = null,
                perSecondText = null,
                fullDayText = null,
                withMultiplierText = null,
                decimals = MoneyFormat.MIN_DECIMALS,
                decimalsIsAdaptive = decimalsIsAdaptive(settings.decimals),
                errorText = errorText,
                ratesMissing = windows.isNotEmpty(),
                // 周末已单独设置且为 0 段时这一套本来就没有读数，仍可保存；其余算不出时薪的情形不可保存。
                canSave = windows.isEmpty() && validation is ScheduleCalculator.Validation.Valid,
            )
        }
        val decimals = displayDecimals(rates, settings.decimals)
        return SchedulePreview(
            windowText = durationLabel(rates.windowMinutes),
            hourlyText = money(rates.hourlyRate, decimals),
            perSecondText = perSecondLabel(rates.perSecondAmount),
            fullDayText = money(rates.fullAmount, decimals),
            withMultiplierText = money(fullAmountWithMultiplier(schedule, rates.hourlyRate, weekend), decimals),
            decimals = decimals,
            decimalsIsAdaptive = decimalsIsAdaptive(settings.decimals),
            errorText = errorText,
            ratesMissing = false,
            canSave = validation is ScheduleCalculator.Validation.Valid,
        )
    }
}
