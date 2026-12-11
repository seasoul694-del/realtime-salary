package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.Segment
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 统计聚合，对应计划书 8.1 的口径与 4.4 的统计页数据需求。
 *
 * 8.1 逐条落实：
 * - 按设备本地时区切分日期：所有日期换算都走 [ZoneId]，默认取系统时区；
 * - 跨零点会话拆成两段计入各自日期：见 [distribute]，按本地零点切块；
 * - 单日金额先四舍五入到分，月合计为各日之和：见 [MutableDay.toDayStat] 与 [aggregate] 的
 *   [MonthStats.totalAmount]，用 BigDecimal 累加，对应 UT-10；
 * - 工时显示到分钟：本类只保留毫秒，格式化交给界面层 [com.realtimesalary.ui.stats.StatsFormat]；
 * - 出勤天数为当日金额大于零的天数：按取整到分后的金额判断，见 [MonthStats.attendanceDays]。
 *
 * 本类只依赖 7.1 的账本模型与 3.5 的分段金额公式，不读写存储、不依赖 Android，可纯 JVM 测试。
 */
object StatsAggregator {

    /** 4.4 第 3 项：一个月最多 31 行。 */
    const val MAX_DAYS_IN_MONTH: Int = 31

    /**
     * 当日的一段明细，供 4.4 第 7 项的展开行使用。
     *
     * 跨零点的分段会在这里被切成多段，[startWallMs] 与 [endWallMs] 都被裁剪到当天范围内。
     */
    data class DaySegment(
        val startWallMs: Long,
        val endWallMs: Long,
        val durationMs: Long,
        val hourlyRate: Double,
        val multiplier: Double,
        val amount: Double,
    )

    /**
     * 单日统计。
     *
     * @property amount 当天全部明细的未舍入金额之和。
     * @property roundedAmount 按 3.5 与 8.1 四舍五入到分后的金额，界面显示与月合计都使用它。
     * @property amountCents 取整到分后的整数分，用于最高日比较与条纹比例，避免浮点误差。
     * @property isHighest 是否为当月最高金额日，最高日条纹与金额使用蒂芙尼绿（4.4 第 5 项）。
     * @property barFraction 条纹填充比例，等于当日金额除以当月最高日金额，最高日为 1，零金额为 0（8.2）。
     */
    data class DayStat(
        val dayKey: String,
        val date: LocalDate,
        val durationMs: Long,
        val amount: Double,
        val roundedAmount: Double,
        val amountCents: Long,
        val isHighest: Boolean,
        val barFraction: Float,
        val segments: List<DaySegment>,
    ) {
        /** 当日是否有金额，false 时只画空槽（4.4 第 5 项）。 */
        val hasAmount: Boolean get() = amountCents > 0L
    }

    /**
     * 单月统计。
     *
     * @property totalAmount 月合计，等于各日取整到分后的金额之和（UT-10）。
     * @property totalDurationMs 当月总工时，毫秒，界面按 8.1 显示到分钟。
     * @property attendanceDays 出勤天数，当日取整金额大于零的天数。
     * @property dailyAverageAmount 日均金额，计算式为月合计除以出勤天数，出勤为零时为 0。
     * @property highestDay 当月最高金额日，整月无金额时为 null。
     * @property days 当月每一天，日期倒序，长度等于当月天数，最多 [MAX_DAYS_IN_MONTH]。
     * @property hasRecords 当月是否存在任何分段，false 时界面显示 4.4 第 8 项的空态。
     */
    data class MonthStats(
        val year: Int,
        val month: Int,
        val totalAmount: Double,
        val totalDurationMs: Long,
        val attendanceDays: Int,
        val dailyAverageAmount: Double,
        val highestDay: DayStat?,
        val days: List<DayStat>,
        val hasRecords: Boolean,
    )

    /**
     * 聚合指定月份，并把排期模式的日记录一并计入，对应设计文档 8.1 的合并口径。
     *
     * 合并是加法：`ledger.sessions` 与 `ledger.scheduleDays` 展开出的虚拟会话同日金额直接相加。
     * 两种模式同一天都有记录时，总额为两者之和，依据排期计划书 8.3 表第 5 行与裁决 E-6
     * 「两个页面的数据为同一个人服务，只是计算方式不同，因此一起计算，不分账本」。
     *
     * 被今日作废的日期与没有分段的日期不参与合并，因为它们展开不出虚拟会话，
     * 见 [ScheduleMaterializer.virtualSessions]。
     *
     * [aggregate] 的既有重载与全部口径一字不动，本函数只是在它之上多加一路输入。
     */
    fun aggregateWithSchedule(
        ledger: Ledger,
        year: Int,
        month: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): MonthStats = aggregate(
        ledger = ledger.copy(sessions = ledger.sessions + ScheduleMaterializer.virtualSessions(ledger)),
        year = year,
        month = month,
        zoneId = zoneId,
    )

    /**
     * 聚合指定月份。
     *
     * @param ledger 7.1 的账本，未结束的会话也参与统计，它贡献已经落盘的分段时长。
     * @param year 年份，例如 2026。
     * @param month 月份，1 至 12。
     * @param zoneId 设备本地时区，默认取系统时区。
     */
    fun aggregate(
        ledger: Ledger,
        year: Int,
        month: Int,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): MonthStats {
        require(month in 1..12) { "月份必须在 1 至 12 之间，实际为 $month" }
        val firstDay = LocalDate.of(year, month, 1)
        val dayCount = firstDay.lengthOfMonth()
        val buckets = LinkedHashMap<String, MutableDay>(dayCount)
        for (offset in 0 until dayCount) {
            val date = firstDay.plusDays(offset.toLong())
            buckets[date.toString()] = MutableDay(date)
        }
        for (session in ledger.sessions) {
            for (segment in session.segments) {
                distribute(segment, buckets, zoneId)
            }
        }
        val rawDays = buckets.values.map { it.toDayStat() }
        val highestCents = rawDays.maxOfOrNull { it.amountCents } ?: 0L
        val highestDayKey = if (highestCents > 0L) {
            rawDays.firstOrNull { it.amountCents == highestCents }?.dayKey
        } else {
            null
        }
        val days = rawDays.map { day ->
            day.copy(
                isHighest = day.dayKey == highestDayKey,
                barFraction = if (highestCents > 0L) {
                    (day.amountCents.toFloat() / highestCents.toFloat())
                } else {
                    0f
                },
            )
        }.sortedByDescending { it.date }
        val totalCents = days.sumOf { it.amountCents }
        val attendanceDays = days.count { it.amountCents > 0L }
        val totalAmount = BigDecimal.valueOf(totalCents).movePointLeft(2).toDouble()
        return MonthStats(
            year = year,
            month = month,
            totalAmount = totalAmount,
            totalDurationMs = days.sumOf { it.durationMs },
            attendanceDays = attendanceDays,
            dailyAverageAmount = if (attendanceDays > 0) totalAmount / attendanceDays else 0.0,
            highestDay = days.firstOrNull { it.isHighest },
            days = days,
            hasRecords = days.any { it.segments.isNotEmpty() },
        )
    }

    /** 把单个分段按本地零点切块，塞进对应日期的桶里；月份外的日期不建桶，直接跳过。 */
    private fun distribute(
        segment: Segment,
        buckets: MutableMap<String, MutableDay>,
        zoneId: ZoneId,
    ) {
        if (segment.durationMs <= 0L) return
        var cursor = segment.startWallMs
        val endWallMs = segment.startWallMs + segment.durationMs
        while (cursor < endWallMs) {
            val date = Instant.ofEpochMilli(cursor).atZone(zoneId).toLocalDate()
            val nextMidnightMs = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            val chunkEndMs = minOf(endWallMs, nextMidnightMs)
            if (chunkEndMs <= cursor) return
            val chunkMs = chunkEndMs - cursor
            val bucket = buckets[date.toString()]
            if (bucket != null) {
                bucket.add(
                    DaySegment(
                        startWallMs = cursor,
                        endWallMs = chunkEndMs,
                        durationMs = chunkMs,
                        hourlyRate = segment.hourlyRate,
                        multiplier = segment.multiplier,
                        amount = RateCalculator.segmentAmount(chunkMs, segment.hourlyRate, segment.multiplier),
                    ),
                )
            }
            cursor = chunkEndMs
        }
    }

    /** 聚合过程中的可变日桶，只在本文件内使用。 */
    private class MutableDay(val date: LocalDate) {

        private var durationMs: Long = 0L

        private var amount: Double = 0.0

        private val segments: MutableList<DaySegment> = mutableListOf()

        fun add(segment: DaySegment) {
            durationMs += segment.durationMs
            amount += segment.amount
            segments += segment
        }

        fun toDayStat(): DayStat {
            // 8.1 与 3.5：单日金额先 HALF_UP 到分，再做后续比较与求和。
            val rounded = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP)
            return DayStat(
                dayKey = date.toString(),
                date = date,
                durationMs = durationMs,
                amount = amount,
                roundedAmount = rounded.toDouble(),
                amountCents = rounded.unscaledValue().toLong(),
                isHighest = false,
                barFraction = 0f,
                segments = segments.sortedBy { it.startWallMs },
            )
        }
    }
}
