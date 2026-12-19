package com.realtimesalary.domain

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 计费内核，对应计划书第 3 章。本文件只做纯函数计算，不持有状态、不读写存储。
 *
 * 覆盖关系：
 * - 3.2 四种模式的折算：[validate]、[computeRates]。
 * - 3.3 假期摊薄：p′ = max(p − x, 1)，见 [effectivePayDays] 与 [holidayLiftRatio]。
 * - 3.4 倍率：倍率由分段携带，见 [segmentAmount]。
 * - 3.5 金额与精度：分段金额 = 分段时长毫秒 ÷ 3600000 × H × m，会话金额为各段之和，
 *   只按累计时长一次算出，不逐秒累加，见 [sessionAmount]。
 * - 3.6 小数位：交给 [MoneyFormat]。
 * - 3.7 完整算例：由上面的函数组合复现。
 * - 3.8 边界与异常：每日工时越界、薪资金额非正、假期天数为负、假期天数触及上限、
 *   时薪过小、会话跨零点，在本文件对应分支处理；系统时间回拨与设备重启属于计时引擎，
 *   按计划书 9.2 归 SessionEngine（M2），不在本文件实现。
 */
object RateCalculator {

    /** 一小时的毫秒数，3.5 节公式的分母。 */
    const val MILLIS_PER_HOUR: Double = 3_600_000.0

    /** 3.8 节：每日工时上限，等于 24 时允许保存。 */
    const val HOURS_PER_DAY_LIMIT: Double = 24.0

    /** 3.8 节：假期天数触及上限时的界面提示原文。 */
    const val HOLIDAY_LIMIT_MESSAGE: String = "假期天数已达上限"

    private const val MONTHS_PER_YEAR: Double = 12.0

    /** 折算结果。[payDaysPerMonth] 是摊薄后的计薪天数 p′，不是设置里的 p。 */
    data class DerivedRates(
        val payDaysPerMonth: Double,
        val dailyWage: Double,
        val hourlyRate: Double,
        val decimals: Int,
    )

    /** 拒绝保存的原因，[message] 可直接作为提示文案使用。 */
    enum class RejectReason(val message: String) {
        DAILY_HOURS_OUT_OF_RANGE("每日工时必须大于 0 且不超过 24"),
        AMOUNT_NOT_POSITIVE("薪资金额必须大于 0"),
        DECIMALS_NOT_SUPPORTED("小数位只允许自动（0）或 2、3、4"),
    }

    /**
     * 设置校验结果。
     *
     * [Accepted.holidayClampedToZero] 对应 3.8“假期天数小于 0 限制为 0”，该分支不拒绝保存。
     * [Accepted.holidayAtLimit] 对应 3.8“假期天数大于等于 p，p′ 取下限 1，界面提示”，
     * 提示文案见 [HOLIDAY_LIMIT_MESSAGE] 与 [holidayLimitPrompt]。
     */
    sealed interface SettingsValidation {
        data class Accepted(
            val rates: DerivedRates,
            val holidayClampedToZero: Boolean,
            val holidayAtLimit: Boolean,
        ) : SettingsValidation

        data class Rejected(val reason: RejectReason) : SettingsValidation
    }

    /** 3.3 节：p′ = max(p − x, 1)，x 为负时先归 0。 */
    fun effectivePayDays(payDaysPerMonth: Double, holidayDays: Int): Double =
        maxOf(payDaysPerMonth - holidayDays.coerceAtLeast(0), 1.0)

    /**
     * 实时模式在 [date] 生效的每日工时 h。
     *
     * 2026-12-19 主人裁决「实时页的每日工时跟随排期」（计划书第 16 节），取值顺序：
     * 1. 排期已启用且 [date] 当日有工作段：取当日窗口总时长，工作日与周末各按各的那一套，
     *    判定入口是 [ScheduleRules.windowsFor]。
     * 2. 排期已启用但当日不工作（周末单独设置且 0 段）：取工作日那套的窗口总时长。
     * 3. 其余情形取 [SalarySettings.dailyHours]，即账本里保存的值，新装默认 8。
     *
     * 返回值只用于折算，不写回 [SalarySettings]；薪资设置页已没有每日工时的编辑入口。
     */
    fun effectiveDailyHours(
        settings: SalarySettings,
        schedule: WorkSchedule,
        date: LocalDate = LocalDate.now(),
    ): Double {
        if (!schedule.enabled) return settings.dailyHours
        val ownMinutes = ScheduleRules.windowsFor(schedule, date).sumOf { it.durationMinutes }
        if (ownMinutes > 0) return ownMinutes / 60.0
        val weekdayMinutes = schedule.windows.sumOf { it.durationMinutes }
        if (weekdayMinutes > 0) return weekdayMinutes / 60.0
        return settings.dailyHours
    }

    /**
     * 按 [date] 生效的每日工时折算的校验结果，规则与 [validate] 完全相同，
     * 只是把每日工时换成 [effectiveDailyHours]。
     *
     * 实时页的读数、实时会话新分段的时薪快照、薪资设置页预览与实时通知都走本入口。
     * 月薪、年薪、日薪三种模式下得到的时薪与排期页的排期时薪 H_eff 是同一个数。
     */
    fun validateForDate(
        settings: SalarySettings,
        schedule: WorkSchedule,
        date: LocalDate = LocalDate.now(),
    ): SettingsValidation =
        validate(settings.copy(dailyHours = effectiveDailyHours(settings, schedule, date)))

    /**
     * 两份设置的差异是否影响金额折算：薪资模式、金额、每日工时、假期天数、月计薪天数。
     * 只改小数位、屏幕常亮、后台通知时返回 false，保存这类设置不需要先做排期结算。
     */
    fun affectsRates(a: SalarySettings, b: SalarySettings): Boolean =
        a.mode != b.mode || a.amount != b.amount || a.dailyHours != b.dailyHours ||
            a.holidayDays != b.holidayDays || a.payDaysPerMonth != b.payDaysPerMonth

    /**
     * 解析并校验设置，同时算出 p′、D、H、d。
     *
     * 校验顺序与提示文案严格按 3.8：先工时，再金额，最后小数位。
     * 3.8 没有规定小数位越界的情形，但 3.6 限定手动覆盖只允许 2、3、4，
     * 因此这里对非法小数位也给出拒绝，避免非法值流入显示层。
     */
    fun validate(settings: SalarySettings): SettingsValidation {
        val hours = settings.dailyHours
        if (!hours.isFinite() || hours <= 0.0 || hours > HOURS_PER_DAY_LIMIT) {
            return SettingsValidation.Rejected(RejectReason.DAILY_HOURS_OUT_OF_RANGE)
        }
        val amount = settings.amount
        if (!amount.isFinite() || amount <= 0.0) {
            return SettingsValidation.Rejected(RejectReason.AMOUNT_NOT_POSITIVE)
        }
        if (settings.decimals != MoneyFormat.AUTO_DECIMALS &&
            settings.decimals !in MoneyFormat.OVERRIDE_DECIMALS
        ) {
            return SettingsValidation.Rejected(RejectReason.DECIMALS_NOT_SUPPORTED)
        }

        val holidays = settings.holidayDays.coerceAtLeast(0)
        val payDays = effectivePayDays(settings.payDaysPerMonth, holidays)
        val (dailyWage, hourlyRate) = when (settings.mode) {
            PayMode.HOURLY -> amount * hours to amount
            PayMode.DAILY -> amount to amount / hours
            PayMode.MONTHLY -> (amount / payDays) to (amount / (payDays * hours))
            PayMode.YEARLY -> {
                val monthly = amount / MONTHS_PER_YEAR
                (monthly / payDays) to (monthly / (payDays * hours))
            }
        }
        val decimals = MoneyFormat.resolveDecimals(hourlyRate, settings.decimals)
        return SettingsValidation.Accepted(
            rates = DerivedRates(
                payDaysPerMonth = payDays,
                dailyWage = dailyWage,
                hourlyRate = hourlyRate,
                decimals = decimals,
            ),
            holidayClampedToZero = settings.holidayDays < 0,
            // 3.3 的 max(…, 1) 与 3.8 的“工作日数取 1”是同一处下限：
            // 只要 p − x 已经不大于 1，假期再增加也不会改变 p′，就属于已达上限。
            holidayAtLimit = holidays > 0 && settings.payDaysPerMonth - holidays <= 1.0,
        )
    }

    /**
     * 与 [validate] 相同，但遇到拒绝分支直接抛出 [IllegalArgumentException]。
     * 供已经通过设置页校验、只需折算数值的调用方使用。
     */
    fun computeRates(settings: SalarySettings): DerivedRates =
        when (val result = validate(settings)) {
            is SettingsValidation.Accepted -> result.rates
            is SettingsValidation.Rejected -> throw IllegalArgumentException(result.reason.message)
        }

    /** 3.8 节：假期天数触及上限时的提示文本，未触及时返回 null。 */
    fun holidayLimitPrompt(validation: SettingsValidation.Accepted): String? =
        if (validation.holidayAtLimit) HOLIDAY_LIMIT_MESSAGE else null

    /** 3.3 节：相对无假期的增幅，计算式为 p ÷ p′ − 1，返回值是比例而非百分数。 */
    fun holidayLiftRatio(payDaysPerMonth: Double, effectivePayDays: Double): Double =
        payDaysPerMonth / effectivePayDays - 1.0

    /** 3.5 节：分段金额 = (分段时长毫秒 ÷ 3600000) × H × m，只算一次，不逐秒累加。 */
    fun segmentAmount(durationMs: Long, hourlyRate: Double, multiplier: Double): Double =
        (durationMs.toDouble() / MILLIS_PER_HOUR) * hourlyRate * multiplier

    /** 3.5 节：分段金额，时薪取分段自身保存的快照值。 */
    fun segmentAmount(segment: Segment): Double =
        segmentAmount(segment.durationMs, segment.hourlyRate, segment.multiplier)

    /** 3.5 节：会话金额 = 全部分段金额之和，按分段遍历，不按秒遍历。 */
    fun sessionAmount(segments: List<Segment>): Double {
        var total = 0.0
        for (segment in segments) {
            total += segmentAmount(segment)
        }
        return total
    }

    /** 3.7 节：全天 h 小时的金额，计算式为 h × H，与 3.2 的日工资 D 恒等。 */
    fun dailyTargetAmount(hourlyRate: Double, dailyHours: Double): Double =
        hourlyRate * dailyHours

    /**
     * 3.5 与 8.1 节：月度汇总先按单日金额四舍五入到分，再把各日相加。
     * 用 BigDecimal 累加保证求和本身没有二进制浮点误差。
     */
    fun monthTotal(dailyAmounts: Iterable<Double>): Double {
        var total = BigDecimal.ZERO
        for (dailyAmount in dailyAmounts) {
            total = total.add(BigDecimal.valueOf(MoneyFormat.roundToCents(dailyAmount)))
        }
        return total.toDouble()
    }

    /** 单日聚合结果。[dayKey] 为 yyyy-MM-dd，[amount] 未舍入。 */
    data class DailyEarning(
        val dayKey: String,
        val durationMs: Long,
        val amount: Double,
    )

    /**
     * 3.8 与 8.1 节：会话跨过零点时，按 [zoneId] 的本地日期把分段时长拆到各自日期。
     *
     * 拆分以墙钟毫秒为边界，跨零点的分段会被切成两段甚至多段（连续多日运行）。
     * 返回结果按日期升序，金额未舍入，是否取整到分由调用方按 3.5 的口径决定。
     */
    fun splitByDay(
        segments: List<Segment>,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<DailyEarning> {
        val buckets = LinkedHashMap<String, DailyEarning>()
        for (segment in segments) {
            var cursor = segment.startWallMs
            val endMs = segment.startWallMs + segment.durationMs
            while (cursor < endMs) {
                val day = Instant.ofEpochMilli(cursor).atZone(zoneId).toLocalDate()
                val nextMidnightMs = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
                check(nextMidnightMs > cursor) {
                    "时区 $zoneId 下无法从 $cursor 前进到次日零点"
                }
                val chunkEndMs = minOf(endMs, nextMidnightMs)
                val chunkMs = chunkEndMs - cursor
                val dayKey = day.toString()
                val chunkAmount = segmentAmount(chunkMs, segment.hourlyRate, segment.multiplier)
                val existing = buckets[dayKey]
                buckets[dayKey] = if (existing == null) {
                    DailyEarning(dayKey, chunkMs, chunkAmount)
                } else {
                    DailyEarning(dayKey, existing.durationMs + chunkMs, existing.amount + chunkAmount)
                }
                cursor = chunkEndMs
            }
        }
        return buckets.values.sortedBy { it.dayKey }
    }
}
