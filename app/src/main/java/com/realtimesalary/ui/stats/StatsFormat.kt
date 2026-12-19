package com.realtimesalary.ui.stats

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.home.ScheduleHomeFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 统计页的纯格式化函数，不依赖 Android 与 Compose，可被 JVM 单元测试直接覆盖。
 *
 * 覆盖 4.4 与 8.1、8.2 的展示口径：年月标题、行内日期与星期、工时到分钟、金额小数位、
 * 倍率一位小数、分段起止时间、条纹填充比例。
 *
 * 文件末尾一组函数服务排期模式的每秒同步：今日实时金额、月合计的整数分累加与日均金额。
 * 它们全部是纯函数，可被 JVM 单元测试直接覆盖，逐秒重组的界面代码只负责把墙钟传进来。
 */
object StatsFormat {

    private val WEEK_SHORT: List<String> = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    /**
     * 统计页当前查看的年月，月份切换按钮直接对它做加减。
     *
     * 只允许 1 至 12 月，跨年由 [previous] 与 [next] 处理。
     */
    data class MonthPeriod(val year: Int, val month: Int) {

        init {
            require(month in 1..12) { "月份必须在 1 至 12 之间，实际为 $month" }
        }

        /** 4.4 第 1 项：左箭头，上一月；1 月减到上一年 12 月。 */
        fun previous(): MonthPeriod = if (month == 1) MonthPeriod(year - 1, 12) else MonthPeriod(year, month - 1)

        /** 4.4 第 1 项：右箭头，下一月；12 月加到下一年 1 月。 */
        fun next(): MonthPeriod = if (month == 12) MonthPeriod(year + 1, 1) else MonthPeriod(year, month + 1)

        /** 4.4 第 1 项：年月文案，例如“2026年12月”。 */
        fun label(): String = "${year}年${month}月"
    }

    /** 4.4 第 1 项：年月文案。 */
    fun monthLabel(period: MonthPeriod): String = period.label()

    /** 4.4 第 3 项与 8.2：行内左侧日期与星期，例如“12-08 周二”。 */
    fun dateShort(date: LocalDate): String = String.format(
        Locale.ROOT,
        "%02d-%02d %s",
        date.monthValue,
        date.dayOfMonth,
        WEEK_SHORT[date.dayOfWeek.value - 1],
    )

    /** 8.1：工时显示到分钟，格式 H:MM，分钟向下取整。 */
    fun hoursMinutes(millis: Long): String {
        val totalMinutes = millis.coerceAtLeast(0L) / 60_000L
        return "${totalMinutes / 60}:${String.format(Locale.ROOT, "%02d", totalMinutes % 60)}"
    }

    /** 金额文案，小数位取 3.6 的自适应或手动覆盖值。 */
    fun money(amount: Double, decimals: Int): String = "¥" + MoneyFormat.format(amount, decimals)

    /** 4.4 第 7 项：分段倍率，一位小数，例如“1.5×”。 */
    fun multiplierText(value: Double): String = String.format(Locale.CHINA, "%.1f×", value)

    /** 4.4 第 7 项：分段起止时间，例如“09:00 - 12:00”。 */
    fun timeRange(startWallMs: Long, endWallMs: Long, zoneId: ZoneId): String =
        "${timeText(startWallMs, zoneId)} - ${timeText(endWallMs, zoneId)}"

    /** HH:mm 时间文案。 */
    fun timeText(wallMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalTime().format(TIME_FORMAT)

    /**
     * 8.2：条纹长度等于当日金额除以当月单日最高金额，最高日满格。
     *
     * 用整数分做比较，避免浮点误差把最高日压到 0.9999；最高分为 0 时返回 0，界面不画前景条。
     */
    fun barFraction(amountCents: Long, highestCents: Long): Float {
        if (highestCents <= 0L) return 0f
        return (amountCents.toFloat() / highestCents.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 4.4 第 3 项：日期倒序，最近一天在最上方。
     *
     * 当月只列到今天为止，未来的日期不占行，保证今天就是第一行；已过去的月份列满整月，
     * 未到达的月份没有可列的行。聚合器本身按月生成完整天数，这里只做展示层的裁剪。
     */
    fun visibleDays(
        days: List<StatsAggregator.DayStat>,
        period: MonthPeriod,
        today: LocalDate,
    ): List<StatsAggregator.DayStat> {
        val isCurrentMonth = period.year == today.year && period.month == today.monthValue
        return if (isCurrentMonth) days.filter { !it.date.isAfter(today) } else days
    }

    // ---------- 以下为排期模式的每秒实时同步（设计文档 8.2）----------

    /**
     * 已落盘的排期当日金额，取 `scheduleDays` 中当日一条记录的全部分段之和，未取整。
     *
     * 当日没有记录或已被今日作废时返回 0：作废日的 `wires` 为空，
     * 因此这里不需要再单独判断 `voided`，见设计文档 9.2 的落盘表现。
     */
    fun settledScheduleAmount(
        records: List<ScheduleDayRecord>,
        today: LocalDate,
    ): Double {
        val record = records.firstOrNull { it.dayKey == today.toString() } ?: return 0.0
        var total = 0.0
        for (segment in record.wires) {
            total += RateCalculator.segmentAmount(segment)
        }
        return total
    }

    /**
     * 今日的实时金额，未取整，对应设计文档 8.2 允许每秒变化的第一处。
     *
     * 计算式是「基准聚合里今日的金额 − 今日已落盘的排期部分 + 排期此刻的实时金额」。
     * 基准聚合里今日的金额已经含实时会话与已落盘排期两部分（[StatsAggregator.aggregateWithSchedule]），
     * 因此这里只替换排期那一部分，实时会话部分原样保留，两种模式同日相加拿法的依据见排期计划书 5.4。
     *
     * @param baseTodayAmount 基准聚合中今日的未取整金额，含实时会话与已落盘排期。
     * @param settledScheduleAmount 今日已落盘的排期金额，未取整。
     * @param liveScheduleAmount 排期此刻按墙钟算出的当日金额，未取整。作废日传 0。
     */
    fun liveTodayAmount(
        baseTodayAmount: Double,
        settledScheduleAmount: Double,
        liveScheduleAmount: Double,
    ): Double = baseTodayAmount - settledScheduleAmount + liveScheduleAmount

    /**
     * 金额按 R-2 取整到分后的整数分，用于最高日比较与条纹比例。
     *
     * 用整数分做比较的理由与 [barFraction] 相同：避免浮点误差把最高日压到 0.9999。
     *
     * 换算必须走 BigDecimal，不能写成 `roundToCents(amount) * 100.0` 再取整：金额乘以 100 之后
     * 仍可能出现 114.99999999999999 这类表示，截断后会少一分，例如 1.15 元本该是 115 分。
     * 这里的写法与 [StatsAggregator] 内部 `MutableDay.toDayStat` 的 `unscaledValue` 逐位一致，
     * 因此基准聚合里某日的 `amountCents` 与对本日金额调用本函数的结果必然相等。
     */
    fun centsOf(amount: Double): Long = if (!amount.isFinite()) {
        0L
    } else {
        BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).unscaledValue().toLong()
    }

    /**
     * 除今日之外各日的整数分之和，供月合计按 R-3 逐日取整后相加。
     *
     * 当日被排除在外，是因为今日的金额每秒都在变，它的整数分由调用方按实时值单独提供。
     */
    fun centsExcept(days: List<StatsAggregator.DayStat>, dayKey: String): Long {
        var total = 0L
        for (day in days) {
            if (day.dayKey != dayKey) total += day.amountCents
        }
        return total
    }

    /**
     * 月合计的整数分，等于除今日外各日整数分与今日整数分之和，对应 R-3 的逐日取整后相加。
     *
     * 之所以逐日取整而不是先加未取整值再取整，依据设计文档 2.2 的 R-3 与计划书 8.1。
     */
    fun totalCents(otherDaysCents: Long, todayCents: Long): Long = otherDaysCents + todayCents

    /** 整数分还原成金额，供月合计的文本格式化。 */
    fun amountOfCents(cents: Long): Double = cents / 100.0

    /**
     * 今日的显示金额，未取整，统计页今日行的金额文本与月汇总卡的两个数字每秒读取它。
     *
     * @param liveScheduleAmount 此刻的排期金额，由 [liveScheduleAmount] 给出；
     *   为 null 表示今天不该有排期实时值，此时直接返回 [baseTodayAmount]，统计页与 v0.1.0 完全一致。
     */
    fun todayDisplayAmount(
        baseTodayAmount: Double,
        settledScheduleAmount: Double,
        liveScheduleAmount: Double?,
    ): Double = if (liveScheduleAmount == null) {
        baseTodayAmount
    } else {
        liveTodayAmount(baseTodayAmount, settledScheduleAmount, liveScheduleAmount)
    }

    /**
     * 此刻的排期今日金额，未取整；返回 null 表示今天不该有排期实时值。
     *
     * 以下四种情形返回 null，统计页据此退回基准聚合值：
     * 1. 排期未启用，用户还没有配置过工作段；
     * 2. 薪资设置算不出 H_eff，此时排期页本身也停在配置引导上；
     * 3. 墙钟的本地日期已经不是 [today]，跨日后今日行冻结在已落盘口径，
     *    否则下一秒的读数会把昨天的金额继续往上加；
     * 4. [today] 早于 `schedule.enabledFromDayKey`，排期从今天才启用之外的历史日没有实时值。
     *
     * 今日被今日作废时返回 0 而不是 null：作废日的当日金额必须是 0，实时读数同样必须是 0，
     * 依据设计文档 9.2 的落盘表现与 9.3 的抑制范围。
     *
     * 金额一律由 [ScheduleCalculator.dayBilling] 按当前墙钟一次算出，不做逐秒累加，
     * 依据排期计划书 3.5 末段与设计文档 6.2 第 2 条。跨午夜尾巴的判据复用
     * [ScheduleHomeFormat.includesPreviousDayTail]，与首页及
     * [com.realtimesalary.domain.ScheduleMaterializer] 同一口径，不另写一套。
     *
     * @param hourlyRate 排期时薪 H_eff，取自 [ScheduleCalculator.ratesOrNull]。
     * @param voided 今日是否已被今日作废，由 [ScheduleHomeFormat.isVoided] 判定。
     * @param settledUntilWallMs 今日的结算边界，取自
     *   [com.realtimesalary.domain.ScheduleMaterializer.settledUntilWallMs]；为 null 表示今日没有已结算部分。
     * @param settledAmount 今日已结算分段的金额之和，未取整。保存排期或薪资之后，今日金额等于
     *   已结算部分加上边界之后的实时部分，见 [ScheduleCalculator.lockSettledPart]。
     */
    fun liveScheduleAmount(
        nowWallMs: Long,
        today: LocalDate,
        schedule: WorkSchedule,
        hourlyRate: Double?,
        voided: Boolean,
        zoneId: ZoneId,
        settledUntilWallMs: Long? = null,
        settledAmount: Double = 0.0,
    ): Double? {
        if (!schedule.enabled) return null
        if (hourlyRate == null || !hourlyRate.isFinite() || hourlyRate <= 0.0) return null
        if (Instant.ofEpochMilli(nowWallMs).atZone(zoneId).toLocalDate() != today) return null
        val enabledFrom = parseDayKey(schedule.enabledFromDayKey)
        if (enabledFrom != null && today.isBefore(enabledFrom)) return null
        if (voided) return 0.0
        val includeTail = ScheduleHomeFormat.includesPreviousDayTail(
            today = today,
            enabledFromDayKey = schedule.enabledFromDayKey,
        )
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = nowWallMs,
            schedule = schedule,
            hourlyRate = hourlyRate,
            zoneId = zoneId,
            includePreviousDayTail = includeTail,
        )
        if (settledUntilWallMs == null) return billing.amount
        val atBoundary = ScheduleCalculator.dayBilling(
            nowWallMs = settledUntilWallMs,
            schedule = schedule,
            hourlyRate = hourlyRate,
            zoneId = zoneId,
            includePreviousDayTail = includeTail,
        )
        return ScheduleCalculator.lockSettledPart(billing, atBoundary, settledAmount).amount
    }

    /**
     * 月汇总卡的日均金额，未取整，等于月合计除以出勤天数，出勤为零时为 0。
     *
     * 与 [StatsAggregator.MonthStats.dailyAverageAmount] 同一口径，只是把分子换成每秒更新的月合计。
     * 日均与月合计是同一个除法关系，必须一起每秒更新，否则同一张卡上会出现合计与日均互相矛盾
     * 的读数，依据设计文档 8.2 第 2 段；分母出勤天数按设计文档 8.2 表不在每秒变化之列，
     * 因此这里只改分子。
     */
    fun dailyAverageOf(totalCents: Long, attendanceDays: Int): Double =
        if (attendanceDays > 0) amountOfCents(totalCents) / attendanceDays else 0.0

    // ---------- 0.3.0 需求 2：今日行条纹跟随今日实时金额（交接文档第 4 节）----------

    /**
     * 除今日外各日整数分中的最高值，作为今日条纹比例的基准最高分。
     *
     * 不含今日，是因为今日的金额每秒由实时值替换，不能把落盘的旧值当作基准。
     */
    fun highestCentsExcept(days: List<StatsAggregator.DayStat>, dayKey: String): Long {
        var highest = 0L
        for (day in days) {
            if (day.dayKey != dayKey && day.amountCents > highest) highest = day.amountCents
        }
        return highest
    }

    /** 当月实时最高分，等于其余各日最高分与今日实时整数分中的较大者。 */
    fun liveHighestCents(otherHighestCents: Long, todayCents: Long): Long =
        maxOf(otherHighestCents, todayCents)

    /**
     * 今日行的条纹比例，每秒重算：今日实时整数分除以当月实时最高分，封顶 1。
     * 最高分为 0 时返回 0。
     */
    fun todayBarFraction(todayCents: Long, otherHighestCents: Long): Float =
        barFraction(todayCents, liveHighestCents(otherHighestCents, todayCents))

    /**
     * 今日是否已成为当月最高日（与其余各日相比严格超过，且今日金额大于 0）。
     *
     * 并列最高时沿用聚合器的口径：最早出现的日期为最高日，今日不抢最高日颜色。
     */
    fun isTodayHighest(todayCents: Long, otherHighestCents: Long): Boolean =
        todayCents > 0L && todayCents > otherHighestCents

    /** 合成一个空的今日行，用于排期启用当日但账本尚无当日记录的展示。 */
    fun emptyTodayDay(today: LocalDate): StatsAggregator.DayStat = StatsAggregator.DayStat(
        dayKey = today.toString(),
        date = today,
        durationMs = 0L,
        amount = 0.0,
        roundedAmount = 0.0,
        amountCents = 0L,
        isHighest = false,
        barFraction = 0f,
        segments = emptyList(),
    )

    /**
     * 今日行是否应当在统计页出现：排期已启用、当前查看的是今日所在月份、
     * 且今日不早于启用日。启用日为空视为没有起始限制，与 [liveScheduleAmount] 一致。
     */
    fun todayRowEligible(
        enabled: Boolean,
        enabledFromDayKey: String,
        today: LocalDate,
        period: MonthPeriod,
    ): Boolean {
        if (!enabled) return false
        if (period.year != today.year || period.month != today.monthValue) return false
        if (enabledFromDayKey.isBlank()) return true
        val from = parseDayKey(enabledFromDayKey) ?: return true
        return !today.isBefore(from)
    }

    /** 若可见行里尚无今日，则把合成的空今日行插到首位；已有今日行时原样返回。 */
    fun withTodayRow(
        visibleDays: List<StatsAggregator.DayStat>,
        today: LocalDate,
    ): List<StatsAggregator.DayStat> {
        val key = today.toString()
        if (visibleDays.any { it.dayKey == key }) return visibleDays
        return listOf(emptyTodayDay(today)) + visibleDays
    }

    /** 解析 `yyyy-MM-dd` 的日期键，空串与非法日期都返回 null。 */
    private fun parseDayKey(dayKey: String): LocalDate? =
        if (dayKey.isBlank()) null else runCatching { LocalDate.parse(dayKey) }.getOrNull()
}
