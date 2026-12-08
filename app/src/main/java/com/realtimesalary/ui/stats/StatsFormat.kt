package com.realtimesalary.ui.stats

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.domain.StatsAggregator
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
}
