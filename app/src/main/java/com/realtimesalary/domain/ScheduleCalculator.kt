package com.realtimesalary.domain

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 排期模式的计费内核与窗口判定，对应排期计划书第 3 章与设计文档 2.3、5.3、5.4、6.4。
 *
 * 本文件只做纯函数计算，不持有状态、不读写存储、不依赖 Android 与 Compose，
 * 因此整个内核都可以跑在纯 JVM 单元测试里。
 *
 * 三条区间口径由 2026-12-11 的裁定固定，全文件统一使用，不得各函数各写一套：
 * 1. 窗口端点取半开区间 `[startMinute, endMinute)`，上班时刻含、下班时刻不含。
 *    相邻的 09:00–12:00 与 12:00–13:00 因此不重叠，12:00 整点这一秒只属于后一段。
 * 2. `endMinute` 允许取 1440 表示当日 24:00，只在下班时刻合法，不得作为上班时刻。
 * 3. 跨午夜段表示跨到次日，归属开始日，按设计文档 2.7 自然落到两天：
 *    开始日只计 22:00 至 24:00，次日只计 00:00 至 02:00。
 *
 * 区间换算集中在 [ScheduleWindow.durationMinutes] 与 [ScheduleWindow.endMinuteFromDayStart]，
 * 本文件不重复实现跨午夜加 1440 的算术。
 */
object ScheduleCalculator {

    /** 一小时的秒数，用于把时薪换算成每秒跳动。 */
    const val SECONDS_PER_HOUR: Double = 3600.0

    /** 一天的秒数。跨午夜段的结束秒数会超过该值。 */
    const val SECONDS_PER_DAY: Long = 86_400L

    private const val SECONDS_PER_MINUTE: Long = 60L

    /**
     * 排期时薪与派生读数，对应设计文档 2.3 的 F-4 至 F-7 与 F-11。
     *
     * @property windowMinutes 当日窗口总时长 W，单位分钟，取自 [WorkSchedule.totalWindowMinutes]。
     * @property windowHours W 换成的单位小时值。
     * @property dailyWage 日工资 D，由 [RateCalculator] 算出，实时模式与排期模式同一套公式。
     * @property standardHourlyRate 标准时薪 H，即 D ÷ h。W 等于 h 时与 [hourlyRate] 逐位相等。
     * @property hourlyRate 排期时薪 H_eff，等于 D ÷ W。
     * @property perSecondAmount 每秒跳动，等于 H_eff ÷ [SECONDS_PER_HOUR]，未取整。
     * @property decimals 金额显示小数位 d，由 `MoneyFormat.adaptiveDecimals(H_eff)` 自适应推出。
     * @property fullAmount 当日窗口全额，等于 W × H_eff，按 F-11 取未取整值。
     */
    data class Rates(
        val windowMinutes: Int,
        val windowHours: Double,
        val dailyWage: Double,
        val standardHourlyRate: Double,
        val hourlyRate: Double,
        val perSecondAmount: Double,
        val decimals: Int,
        val fullAmount: Double,
    )

    /**
     * 计算排期模式的折算读数。
     *
     * 返回 null 表示当前配置算不出时薪，有两种情形：排期没有任何工作段，或 [settings] 本身
     * 通不过 [RateCalculator.validate]。这两种情形都应在进入排期页之前被界面拦下，
     * 这里返回 null 而不抛异常，是为了让每秒重算的循环不需要 try-catch。
     */
    fun ratesOrNull(settings: SalarySettings, schedule: WorkSchedule): Rates? {
        val windowMinutes = schedule.totalWindowMinutes
        if (windowMinutes <= 0) return null
        val derived = when (val validation = RateCalculator.validate(settings)) {
            is RateCalculator.SettingsValidation.Accepted -> validation.rates
            is RateCalculator.SettingsValidation.Rejected -> return null
        }
        val windowHours = windowMinutes.toDouble() / 60.0
        val hourlyRate = derived.dailyWage / windowHours
        if (!hourlyRate.isFinite() || hourlyRate <= 0.0) return null
        return Rates(
            windowMinutes = windowMinutes,
            windowHours = windowHours,
            dailyWage = derived.dailyWage,
            standardHourlyRate = derived.hourlyRate,
            hourlyRate = hourlyRate,
            perSecondAmount = perSecond(hourlyRate),
            decimals = MoneyFormat.adaptiveDecimals(hourlyRate),
            fullAmount = windowHours * hourlyRate,
        )
    }

    /** 与 [ratesOrNull] 相同，但算不出时抛出 [IllegalArgumentException]，供已校验过的调用方使用。 */
    fun rates(settings: SalarySettings, schedule: WorkSchedule): Rates =
        ratesOrNull(settings, schedule)
            ?: throw IllegalArgumentException("排期配置或薪资设置无法算出排期时薪")

    /** 每秒跳动 = H_eff ÷ 3600，按设计文档 2.3 的 F-6 不做取整。 */
    fun perSecond(hourlyRate: Double): Double = hourlyRate / SECONDS_PER_HOUR

    /**
     * 一段工作窗口的当前状态。
     *
     * @property state 未上班、段内、休息中、已下班，四态互斥，见设计文档 6.4。
     * @property hit 落在窗口内时的命中信息，其余三态为 null。
     * @property nextWindowIndex 休息中时的下一段段号，1 起。
     * @property secondsUntilNextStart 未上班或休息中时距下一段开始的秒数，其余两态为 null。
     */
    data class Position(
        val state: State,
        val hit: WindowHit? = null,
        val nextWindowIndex: Int? = null,
        val secondsUntilNextStart: Long? = null,
    ) {

        /** 当前时刻是否落在任一工作段窗口内，这是排期页切往实时页的锁定的唯一判定来源。 */
        val isInsideWindow: Boolean
            get() = state == State.IN_WINDOW

        /** 落在第几段，1 起；不在窗内时为 null。 */
        val windowIndex: Int?
            get() = hit?.index
    }

    /** 设计文档 6.4 的四种状态。 */
    enum class State {
        /** 当前时刻早于第一段的开始。 */
        NOT_STARTED,

        /** 当前时刻落在某一段内。 */
        IN_WINDOW,

        /** 当前时刻落在两段之间。 */
        ON_BREAK,

        /** 当前时刻晚于最后一段的结束。 */
        FINISHED,
    }

    /**
     * 一次窗口命中。
     *
     * @property index 段号，1 起，与用户配置里的顺序一致。
     * @property window 命中的窗口。
     * @property startDate 该窗口所属的配置日。跨午夜段在次日凌晨仍属于前一日，此处给出前一日。
     * @property elapsedSeconds 从该窗口上班时刻起算的已过秒数，跨午夜时含前一日那部分。
     * @property totalSeconds 该窗口的整段秒数。
     */
    data class WindowHit(
        val index: Int,
        val window: ScheduleWindow,
        val startDate: LocalDate,
        val elapsedSeconds: Long,
        val totalSeconds: Long,
    ) {

        /** 当前段已过分钟数，向下取整，供计时器与进度条使用。 */
        val elapsedMinutes: Int
            get() = (elapsedSeconds / SECONDS_PER_MINUTE).toInt()

        /** 距该段下班还剩的秒数。 */
        val remainingSeconds: Long
            get() = (totalSeconds - elapsedSeconds).coerceAtLeast(0L)

        /** 距该段下班还剩的分钟数，向下取整。 */
        val remainingMinutes: Int
            get() = (remainingSeconds / SECONDS_PER_MINUTE).toInt()
    }

    /**
     * 判定指定时刻落在哪一段，不在任何窗口内时返回 null。
     *
     * 判定顺序固定为两步：先查本日窗口，再查昨日跨午夜窗口溢出到本日的那部分。
     * 之所以要查昨日，是因为 22:00–02:00 这类窗口在次日 00:00 至 02:00 之间仍然有效，
     * 而它属于前一日的配置日，见设计文档 2.7 第 3 条。
     *
     * 两种命中同时成立的情形只在「同一配置日内既有跨午夜段、又有早晨段」时出现。
     * 这种配置能通过 [validate] 的重叠校验，因为重叠判定只在同一配置日内比较。
     * 此时优先返回本日窗口，让首页读数以本日为配置日，跨午夜段的次日部分留给次日结算。
     *
     * @param now 判定时刻，秒级精度足够，毫秒部分被忽略。
     */
    fun windowAt(now: LocalDateTime, schedule: WorkSchedule): WindowHit? {
        val nowSeconds = now.toLocalTime().toSecondOfDay().toLong()
        for ((index, window) in schedule.windows.withIndex()) {
            val startSeconds = window.startMinute * SECONDS_PER_MINUTE
            val endSeconds = window.endMinuteFromDayStart * SECONDS_PER_MINUTE
            if (nowSeconds >= startSeconds && nowSeconds < endSeconds) {
                return WindowHit(
                    index = index + 1,
                    window = window,
                    startDate = now.toLocalDate(),
                    elapsedSeconds = nowSeconds - startSeconds,
                    totalSeconds = window.durationMinutes * SECONDS_PER_MINUTE,
                )
            }
        }
        val yesterday = now.toLocalDate().minusDays(1)
        for ((index, window) in schedule.windows.withIndex()) {
            val endSeconds = window.endMinuteFromDayStart * SECONDS_PER_MINUTE
            val spillSeconds = endSeconds - SECONDS_PER_DAY
            if (spillSeconds > 0L && nowSeconds < spillSeconds) {
                return WindowHit(
                    index = index + 1,
                    window = window,
                    startDate = yesterday,
                    elapsedSeconds = SECONDS_PER_DAY - window.startMinute * SECONDS_PER_MINUTE + nowSeconds,
                    totalSeconds = window.durationMinutes * SECONDS_PER_MINUTE,
                )
            }
        }
        return null
    }

    /** 与 [windowAt] 相同，入参换成墙钟毫秒。排期模式的时间轴一律取墙钟，见设计文档 3.1。 */
    fun windowAt(nowWallMs: Long, schedule: WorkSchedule, zoneId: ZoneId = ZoneId.systemDefault()): WindowHit? =
        windowAt(wallTimeOf(nowWallMs, zoneId), schedule)

    /**
     * 判定指定时刻的页面状态，是切换锁定的唯一判定来源。
     *
     * 供 t6 的界面直接调用，界面层不得自己再实现一份，依据排期计划书 6.2 末段
     * 「锁定判定必须由 `ScheduleCalculator` 提供同一个纯函数，界面不得各写一套」。
     *
     * 四态的判定顺序与设计文档 6.4 一致：
     * 1. 落在任一窗口内为段内，跨夜日窗口一并计入。
     * 2. 否则早于本日第一段的开始为未上班，此处只看本日窗口，不把昨日的跨午夜段算作第一段。
     * 3. 否则晚于本日最后一段的结束为已下班。
     * 4. 其余为休息中。
     */
    fun position(now: LocalDateTime, schedule: WorkSchedule): Position {
        val hit = windowAt(now, schedule)
        if (hit != null) return Position(state = State.IN_WINDOW, hit = hit)
        if (schedule.windows.isEmpty()) return Position(state = State.FINISHED)

        val nowSeconds = now.toLocalTime().toSecondOfDay().toLong()
        val ownIntervals = schedule.windows.map { window ->
            window.startMinute * SECONDS_PER_MINUTE to window.endMinuteFromDayStart * SECONDS_PER_MINUTE
        }
        val firstStart = ownIntervals.minOf { it.first }
        val lastEnd = ownIntervals.maxOf { it.second }
        if (nowSeconds < firstStart) {
            val nextIndex = ownIntervals.indexOfFirst { it.first == firstStart }
            return Position(
                state = State.NOT_STARTED,
                nextWindowIndex = nextIndex + 1,
                secondsUntilNextStart = firstStart - nowSeconds,
            )
        }
        if (nowSeconds >= lastEnd) return Position(state = State.FINISHED)

        val next = ownIntervals
            .withIndex()
            .filter { it.value.first > nowSeconds }
            .minByOrNull { it.value.first }
        return Position(
            state = State.ON_BREAK,
            nextWindowIndex = next?.index?.plus(1),
            secondsUntilNextStart = next?.let { it.value.first - nowSeconds },
        )
    }

    /** 与 [position] 相同，入参换成墙钟毫秒。 */
    fun position(nowWallMs: Long, schedule: WorkSchedule, zoneId: ZoneId = ZoneId.systemDefault()): Position =
        position(wallTimeOf(nowWallMs, zoneId), schedule)

    /**
     * 当日单段读数，对应设计文档 6.1 第 9 项的今日记录。
     *
     * @property index 段号，1 起。
     * @property elapsedSecondsInDay 该段落在本日且已过去的秒数。
     * @property totalSecondsInDay 该段落在本日的总秒数，跨午夜段只算落在本日的那部分。
     * @property amount 该段落在本日的金额，未取整。
     * @property segment 该段的 [Segment]，已过秒数为 0 时为 null。
     */
    data class WindowSlice(
        val index: Int,
        val window: ScheduleWindow,
        val elapsedSecondsInDay: Long,
        val totalSecondsInDay: Long,
        val amount: Double,
        val segment: Segment?,
    ) {

        /** 该段落在本日且已全部结束。 */
        val isDone: Boolean
            get() = elapsedSecondsInDay >= totalSecondsInDay

        /** 该段落在本日且尚未开始。 */
        val isPending: Boolean
            get() = elapsedSecondsInDay == 0L
    }

    /**
     * 某一日的计费结果，对应设计文档 2.3 的 F-8 至 F-10 与 F-12。
     *
     * @property dayKey 结算日的本地日期键，格式 yyyy-MM-dd。
     * @property amount 当日金额，等于各段金额之和，未取整。首页按 R-1 直接显示，
     *   统计页按 R-2 先取整到分，两处口径不同是有意为之，见设计文档 2.4 末段。
     * @property elapsedWindowSeconds 当日全部窗口的已过秒数之和，供进度条与通知正文使用。
     * @property totalWindowSeconds 当日窗口总秒数，等于 W × 3600。
     * @property slices 分段读数，顺序与用户配置一致。
     */
    data class DayBilling(
        val dayKey: String,
        val amount: Double,
        val elapsedWindowSeconds: Long,
        val totalWindowSeconds: Long,
        val slices: List<WindowSlice>,
    ) {

        /** 该日全部已结算分段，供 t4 的结算物化与统计聚合复用。 */
        val segments: List<Segment>
            get() = slices.mapNotNull { it.segment }

        /** 当日窗口进度，取值为 0 至 1，W 为 0 时返回 0。 */
        val progressFraction: Double
            get() = if (totalWindowSeconds <= 0L) 0.0 else {
                (elapsedWindowSeconds.toDouble() / totalWindowSeconds).coerceIn(0.0, 1.0)
            }
    }

    /**
     * 结算指定日 `now` 时刻的当日金额，对应设计文档 2.3 的 F-8 至 F-10。
     *
     * 金额由累计时长一次算出，不做逐秒累加，依据排期计划书 3.5 末段。
     *
     * 跨午夜段在两天各计一次，各自只算落在本日的那部分：开始日计 22:00 至 24:00，
     * 次日计 00:00 至 02:00，两日之和等于 D，见设计文档 2.7。因此当日的计算要同时看
     * 本日各段与昨日跨午夜段溢出到本日的那一段。
     *
     * @param hourlyRate 排期时薪 H_eff，取自 [Rates.hourlyRate]。结算历史日时传入该日快照的
     *   H_eff，不重新按当前薪资设置折算，依据设计文档 4.5 第 1 条。
     * @param includePreviousDayTail 是否把昨日跨午夜段溢出到本日零点的尾巴计入本日，
     *   默认计入。跨午夜配置下每一个自然日的金额由两部分组成：本日窗口的晚间部分，加昨日窗口
     *   溢出到本日凌晨的部分，稳定状态下两者合计等于 D。启用排期的第一日没有昨日窗口，
     *   调用方（t4 的结算）必须传 false，否则会在 00:00 至 02:00 之间凭空多出一段金额。
     */
    fun dayBilling(
        now: LocalDateTime,
        schedule: WorkSchedule,
        hourlyRate: Double,
        includePreviousDayTail: Boolean = true,
    ): DayBilling {
        val day = now.toLocalDate()
        val dayStartMs = day.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return dayBillingAt(now, schedule, hourlyRate, day, dayStartMs, ZoneId.systemDefault(), includePreviousDayTail)
    }

    /** 与 [dayBilling] 的纯 JVM 版本，日期换算显式使用 [zoneId]，便于在固定时区下断言。 */
    fun dayBilling(
        nowWallMs: Long,
        schedule: WorkSchedule,
        hourlyRate: Double,
        zoneId: ZoneId,
        includePreviousDayTail: Boolean = true,
    ): DayBilling {
        val now = wallTimeOf(nowWallMs, zoneId)
        val day = now.toLocalDate()
        val dayStartMs = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
        return dayBillingAt(now, schedule, hourlyRate, day, dayStartMs, zoneId, includePreviousDayTail)
    }

    private fun dayBillingAt(
        now: LocalDateTime,
        schedule: WorkSchedule,
        hourlyRate: Double,
        day: LocalDate,
        dayStartMs: Long,
        zoneId: ZoneId,
        includePreviousDayTail: Boolean,
    ): DayBilling {
        val dayEndMs = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val nowMs = now.atZone(zoneId).toInstant().toEpochMilli()
        val cutoffMs = minOf(nowMs, dayEndMs)

        var amount = 0.0
        var elapsedSecondsTotal = 0L
        var totalSeconds = 0L
        val slices = mutableListOf<WindowSlice>()

        for ((index, window) in schedule.windows.withIndex()) {
            // durationMinutes 为 0 的非法段在 validate 与账本 repair 里已被拦下，这里直接跳过：
            // 跳过而不是算出 0 再补回，避免在金额累加里出现一次无意义的加减对。
            if (window.durationMinutes <= 0) continue
            val ownStartMs = dayStartMs + window.startMinute * 60_000L
            val ownEndMs = dayStartMs + window.endMinuteFromDayStart * 60_000L
            // 昨日跨午夜段溢出到本日的部分，起点固定为本日零点。
            val spillEndMs = dayStartMs +
                (window.endMinuteFromDayStart - ScheduleRules.MINUTES_PER_DAY) * 60_000L

            val ownElapsed = overlapMs(ownStartMs, ownEndMs, dayStartMs, cutoffMs)
            val spillElapsed = if (includePreviousDayTail && spillEndMs > dayStartMs) {
                overlapMs(dayStartMs, spillEndMs, dayStartMs, cutoffMs)
            } else {
                0L
            }
            val ownTotal = overlapMs(ownStartMs, ownEndMs, dayStartMs, dayEndMs)
            val spillTotal = if (includePreviousDayTail && spillEndMs > dayStartMs) {
                overlapMs(dayStartMs, spillEndMs, dayStartMs, dayEndMs)
            } else {
                0L
            }

            val elapsedMs = ownElapsed + spillElapsed
            val sliceAmount = RateCalculator.segmentAmount(elapsedMs, hourlyRate, window.multiplier)
            amount += sliceAmount
            elapsedSecondsTotal += elapsedMs / 1000L
            // 进度分母固定为 W × 3600，按设计文档 2.3 的 F-12 直接取配置里的当日窗口总时长，
            // 不随「本日实际可计部分」变化。跨午夜段因此每天都以整段 4 小时作分母，
            // 与首页第 5 项「已过窗口秒数 ÷ W」的口径一致。
            totalSeconds += window.durationMinutes.toLong() * SECONDS_PER_MINUTE

            val segment = if (elapsedMs > 0L) {
                Segment(
                    startWallMs = if (spillElapsed > 0L) dayStartMs else ownStartMs,
                    durationMs = elapsedMs,
                    hourlyRate = hourlyRate,
                    multiplier = window.multiplier,
                )
            } else {
                null
            }
            slices += WindowSlice(
                index = index + 1,
                window = window,
                elapsedSecondsInDay = (elapsedMs / 1000L),
                totalSecondsInDay = ((ownTotal + spillTotal) / 1000L),
                amount = sliceAmount,
                segment = segment,
            )
        }

        return DayBilling(
            dayKey = day.toString(),
            amount = amount,
            elapsedWindowSeconds = elapsedSecondsTotal,
            totalWindowSeconds = totalSeconds,
            slices = slices,
        )
    }

    /**
     * 整日结算，对应设计文档 4.2 的 S-1 与 S-4：把某一日按配置与当日 24:00 结算成一条日记录。
     *
     * 与 [dayBilling] 的区别只有结算时刻固定为当日 24:00，其余口径完全相同，
     * 因此历史日重算与今日实时读数不会出现两套公式。
     *
     * @param includePreviousDayTail 含义与 [dayBilling] 相同。补结算缺几日时，
     *   第一日的一日若前一日未启用排期，应传 false，理由见 [dayBilling] 的同名参数。
     */
    fun fullDayBilling(
        day: LocalDate,
        schedule: WorkSchedule,
        hourlyRate: Double,
        zoneId: ZoneId = ZoneId.systemDefault(),
        includePreviousDayTail: Boolean = true,
    ): DayBilling {
        // 结算时刻写成次日零点而不是当日 23:59:59：前者与 [dayBillingAt] 里的 cutoffMs
        // 取 min(nowMs, dayEndMs) 后正好等于当日 24:00，不会丢掉最后一秒；
        // 用 23:59:59 会让 22:00–02:00 这类段的开始日少算 1 秒，两日之和就不再逐位等于 D。
        val endOfDay = day.plusDays(1).atStartOfDay()
        val dayStartMs = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
        return dayBillingAt(endOfDay, schedule, hourlyRate, day, dayStartMs, zoneId, includePreviousDayTail)
    }

    /** 半开区间 [startA, endA) 与 [startB, endB) 的交集长度，单位毫秒，无交集时为 0。 */
    private fun overlapMs(startA: Long, endA: Long, startB: Long, endB: Long): Long {
        val start = maxOf(startA, startB)
        val end = minOf(endA, endB)
        return (end - start).coerceAtLeast(0L)
    }

    /**
     * 排期配置的保存校验，逐条对应排期计划书 8.2 与设计文档 7.2。
     *
     * 校验顺序与 8.2 表的行序一致：段数为 0、下班等于上班、时长小于 5 分钟、两段重叠、
     * 段总时长超过 24 小时。区间越界在时长判定之前先查，因为越界值算出的时长没有意义。
     *
     * 重叠判定复用半开区间，端点相接不算重叠，22:00–02:00 与 03:00–06:00 也不算重叠，
     * 与设计文档 7.2 表的三行样例逐行一致。判定轴与 [com.realtimesalary.data.LedgerCodec]
     * 的账本修复完全相同，因此修复结果必定能通过本校验。
     */
    fun validate(schedule: WorkSchedule): Validation {
        val windows = schedule.windows
        if (windows.isEmpty()) {
            return Validation.Invalid("至少需要一段工作时间")
        }
        for ((index, window) in windows.withIndex()) {
            val position = "第 ${index + 1} 段"
            if (window.startMinute !in 0..ScheduleRules.LAST_START_MINUTE) {
                return Validation.Invalid("${position}的上班时间不在 00:00 至 23:59 之间")
            }
            if (window.endMinute !in 0..ScheduleRules.MINUTES_PER_DAY) {
                return Validation.Invalid("${position}的下班时间不在 00:00 至 24:00 之间")
            }
            if (window.endMinute == window.startMinute) {
                return Validation.Invalid("上下班时间不能相同")
            }
            if (window.durationMinutes < ScheduleRules.MIN_WINDOW_MINUTES) {
                return Validation.Invalid("每段至少 5 分钟")
            }
            if (!ScheduleRules.isAllowedMultiplier(window.multiplier)) {
                return Validation.Invalid("${position}的倍率只允许 1.0、1.5、2.0、3.0")
            }
        }

        val ordered = windows.withIndex().sortedBy { it.value.startMinute }
        val kept = mutableListOf<IndexedValue<ScheduleWindow>>()
        for (entry in ordered) {
            val start = entry.value.startMinute
            val end = entry.value.endMinuteFromDayStart
            val blocker = kept.firstOrNull { keptEntry ->
                val keptStart = keptEntry.value.startMinute
                val keptEnd = keptEntry.value.endMinuteFromDayStart
                start < keptEnd && keptStart < end
            }
            if (blocker != null) {
                return Validation.Invalid(
                    "第 ${entry.index + 1} 段与第 ${blocker.index + 1} 段时间重叠",
                )
            }
            kept += entry
        }

        val totalMinutes = schedule.totalWindowMinutes
        if (totalMinutes > ScheduleRules.MAX_WINDOW_MINUTES) {
            return Validation.Invalid("当日工作时间不能超过 24 小时")
        }
        return Validation.Valid(totalMinutes)
    }

    /** 保存校验结果。[Valid.totalMinutes] 是段总时长，界面可直接用于预览卡。 */
    sealed interface Validation {

        /** 通过校验。[totalMinutes] 为段总时长，可能等于 1440 即 24 小时。 */
        data class Valid(val totalMinutes: Int) : Validation

        /** 未通过校验，[message] 是可直接展示的中文提示。 */
        data class Invalid(val message: String) : Validation
    }

    private fun wallTimeOf(wallMs: Long, zoneId: ZoneId): LocalDateTime =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalDateTime()
}
