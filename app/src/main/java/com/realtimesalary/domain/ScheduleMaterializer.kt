package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 排期模式的日结算物化，对应排期计划书 5.2 与设计文档 4.2 至 4.7、9.2、9.3。
 *
 * 术语按设计文档 1.1 与 1.2：本文件只做「结算」，即系统按窗口与墙钟算出当日金额并写进账本；
 * 「今日作废」是用户主动清空当日金额，见 [voidDay]。两者不是同一件事，代码里不得混用。
 *
 * 五个触发点在本文件的落点：
 * | 编号 | 触发 | 本文件入口 |
 * | --- | --- | --- |
 * | S-1 | 本地日期递增或墙钟跨过当日 23:59 | [settlePreviousDays] 的最后一日的整日结算，或 [settleFullDay] |
 * | S-2 | 用户保存排期配置 | [settleTodayAndSave]，用旧配置调用 |
 * | S-3 | 用户保存薪资设置或假期天数 | [saveSettingsAndSettle]，用旧薪资结算后写入新设置 |
 * | S-4 | 应用启动补结算缺失历史日 | [backfillAndSave] |
 * | S-5 | 结算写盘失败 | 各 suspend 入口在写入失败时返回 [Status.FAILED]，不返回新账本 |
 *
 * 幂等以 `dayKey` 为键覆盖：同一日重复结算不会重复计费，见排期计划书 5.2 末段。
 *
 * 作废抑制：`voided = true` 的日期在任何结算入口都被跳过，不重建金额，见设计文档 9.2 与 9.3。
 *
 * 增量结算：当日已有记录时，本次结算只补「上一次结算时刻之后」的部分。已落盘的分段原样保留，
 * 新补的分段用本次传入的设置与配置折算。这样改配置或改薪资后，修改时刻之前的部分仍按旧口径，
 * 与设计文档 4.5 的三个样例逐位一致。
 */
object ScheduleMaterializer {

    /** 一次结算的结局。 */
    enum class Status {
        /** 已结算，返回的账本包含新写入或覆盖后的日记录。 */
        SETTLED,

        /** 该日已被今日作废，跳过不写，账本原样返回。 */
        SKIPPED_VOIDED,

        /** 排期未启用，跳过。 */
        SKIPPED_DISABLED,

        /** 该日早于排期启用日，跳过。 */
        SKIPPED_BEFORE_ENABLED,

        /** 结算写盘失败，账本原样返回，调用方不得切换界面状态。 */
        FAILED,
    }

    /**
     * 一次结算的结果。
     *
     * @property ledger 结算后的账本。状态不是 [Status.SETTLED] 时与入参账本相同。
     * @property status 结局。
     * @property dayKey 被结算的日期键，格式 yyyy-MM-dd。
     * @property amount 该日结算后的金额，未取整；跳过时为 0。
     * @property message 失败原因，可直接展示；其余状态为 null。
     */
    data class Result(
        val ledger: Ledger,
        val status: Status,
        val dayKey: String,
        val amount: Double,
        val message: String? = null,
    ) {

        /** 是否真的写入了新记录。 */
        val settled: Boolean
            get() = status == Status.SETTLED
    }

    /**
     * 补结算的结果，对应 S-4。
     *
     * @property ledger 补结算后的账本。
     * @property settledDayKeys 本次补结算成功的日期键，按日期升序。
     * @property failedDayKey 中途写盘失败的日期，null 表示没有失败。
     * @property ledger 之外的失败原因见 [message]。
     */
    data class BackfillResult(
        val ledger: Ledger,
        val settledDayKeys: List<String>,
        val failedDayKey: String?,
        val message: String? = null,
    ) {
        /** 是否全部补结算成功。 */
        val allSaved: Boolean
            get() = failedDayKey == null
    }

    /**
     * 在指定账本上做一次纯函数结算，不写盘。
     *
     * 按日期取时间段（T4）：本日窗口与跨午夜尾巴都取 [day] 当日生效的那一套
     * （[ScheduleRules.windowsFor]），依据 2026-12-19 主人裁决「按新的一天那套」与交接文档第 9 节第 3 条：
     * 周五 22:00-24:00 用周五（工作日套）的时段与倍率，周六 00:00-02:00 用周六（周末套）的时段与倍率；
     * 周六那套没有跨午夜段时，周六凌晨不产生尾巴金额。折算时薪同样取 [day] 当日那一套的 H_eff。
     *
     * @param day 被结算的日期。
     * @param settleToMs 结算时刻的墙钟毫秒，允许超出当日 24:00，超出部分被裁到当日 24:00。
     * @param settings 折算 H_eff 用的薪资设置。S-2 与 S-3 必须传**修改前**的旧设置，
     *   否则修改时刻之前的部分会被新口径重算，与设计文档 4.5 的样例不符。
     * @param zoneId 日期换算使用的时区。
     */
    fun settle(
        ledger: Ledger,
        day: LocalDate,
        settleToMs: Long,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Result {
        val dayKey = day.toString()
        val schedule = ledger.schedule
        if (!schedule.enabled) {
            return Result(ledger, Status.SKIPPED_DISABLED, dayKey, 0.0)
        }
        val existing = ledger.scheduleDays.firstOrNull { it.dayKey == dayKey }
        if (existing?.voided == true) {
            // 设计文档 9.2 与 9.3：作废后的日期只保留 0 元记录，任何结算入口都不得重建金额。
            return Result(ledger, Status.SKIPPED_VOIDED, dayKey, 0.0)
        }
        val enabledFrom = enabledFromDayKeyOrNull(schedule)
        if (enabledFrom != null && day.isBefore(enabledFrom)) {
            return Result(ledger, Status.SKIPPED_BEFORE_ENABLED, dayKey, 0.0)
        }
        val hourlyRate = ScheduleCalculator.ratesOrNull(settings, schedule, day)?.hourlyRate
            ?: return Result(ledger, Status.SKIPPED_DISABLED, dayKey, 0.0)

        val dayStartMs = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEndMs = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val cutoffMs = settleToMs.coerceAtMost(dayEndMs)

        // 已结算过的分段原样保留，本次只补它之后的部分。没有旧记录时从当日零点开始算。
        val kept = existing?.wires.orEmpty()
        val boundaryMs = kept.maxOfOrNull { it.startWallMs + it.durationMs } ?: dayStartMs
        val includeTail = includesPreviousDayTail(day, enabledFrom)

        val appended = if (cutoffMs > boundaryMs) {
            incrementalSegments(
                windowList = ScheduleRules.windowsFor(schedule, day),
                dayStartMs = dayStartMs,
                dayEndMs = dayEndMs,
                fromMs = boundaryMs,
                toMs = cutoffMs,
                hourlyRate = hourlyRate,
                includeTail = includeTail,
            )
        } else {
            emptyList()
        }

        val wires = kept + appended
        val amount = wires.sumOf { RateCalculator.segmentAmount(it) }
        val record = ScheduleDayRecord(
            dayKey = dayKey,
            wires = wires,
            frozenUntilWallMs = existing?.frozenUntilWallMs ?: 0L,
            voided = false,
        )
        val updated = ledger.copy(scheduleDays = replaceRecord(ledger.scheduleDays, record))
        return Result(updated, Status.SETTLED, dayKey, amount)
    }

    /**
     * 结算今日到指定时刻，对应 S-2 与 S-3。纯函数，不写盘。
     *
     * @param nowWallMs 修改发生的墙钟毫秒，即结算到该时刻。
     * @param settings 修改**前**的薪资设置。
     */
    fun settleToday(
        ledger: Ledger,
        nowWallMs: Long,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Result = settle(ledger, dateOf(nowWallMs, zoneId), nowWallMs, settings, zoneId)

    /**
     * 把某一日按配置与当日 24:00 整日结算，对应 S-1 与 S-4。纯函数，不写盘。
     *
     * 若该日已有早先结算的分段，本次只补「上一次结算时刻到当日 24:00」的部分，不重算已落盘部分。
     */
    fun settleFullDay(
        ledger: Ledger,
        day: LocalDate,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Result {
        val dayEndMs = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        return settle(ledger, day, dayEndMs, settings, zoneId)
    }

    /**
     * 今日作废，对应排期计划书 6.3.1、8.4 与设计文档 9.2。纯函数，不写盘。
     *
     * 落盘表现是保留一条 0 元记录：`wires` 清空、`voided` 置 true、`frozenUntilWallMs` 保留原值。
     * 当日没有记录时新建一条这样的记录，因此重复执行是幂等的，符合设计文档 9.6。
     *
     * 只作用于当日一条记录，不动 `ledger.sessions`、不动其他日期的 `scheduleDays`、不改配置，
     * 符合排期计划书 8.4 表第 3 行与设计文档 9.5。
     */
    fun voidDay(ledger: Ledger, day: LocalDate): Ledger {
        val dayKey = day.toString()
        val existing = ledger.scheduleDays.firstOrNull { it.dayKey == dayKey }
        val record = ScheduleDayRecord(
            dayKey = dayKey,
            wires = emptyList(),
            frozenUntilWallMs = existing?.frozenUntilWallMs ?: 0L,
            voided = true,
        )
        return ledger.copy(scheduleDays = replaceRecord(ledger.scheduleDays, record))
    }

    /**
     * 把排期日记录展开成虚拟会话，供统计聚合与 CSV 导出复用，对应设计文档 8.1 与 13.1。
     *
     * `wires` 本身就是 [Segment]，`hourlyRate` 已填结算时刻的 H_eff，因此
     * [RateCalculator.segmentAmount]、[StatsAggregator] 与 `CsvExport` 不需要新口径。
     *
     * 被作废的日期与没有分段的日期不产生虚拟会话，因此不进统计、不进 CSV。
     */
    fun virtualSessions(ledger: Ledger): List<WorkSession> =
        ledger.scheduleDays
            .filter { !it.voided && it.wires.isNotEmpty() }
            .map { record ->
                val wires = record.wires.sortedBy { it.startWallMs }
                val startMs = wires.first().startWallMs
                val endMs = wires.maxOf { it.startWallMs + it.durationMs }
                WorkSession(
                    id = VIRTUAL_SESSION_PREFIX + record.dayKey,
                    dayKey = record.dayKey,
                    startWallMs = startMs,
                    endWallMs = endMs,
                    segments = wires,
                )
            }

    /** 排期虚拟会话的标识前缀，与实时会话的标识不会冲突。 */
    const val VIRTUAL_SESSION_PREFIX: String = "schedule:"

    // ---------- 以下为写盘入口，S-5 的失败处理在这里 ----------

    /**
     * 结算今日并写盘，对应 S-2 与 S-3。
     *
     * 写盘失败时返回 [Status.FAILED] 且账本原样，调用方不得据此切换任何界面状态，
     * 依据设计文档 4.2 的 S-5 与排期计划书 5.2 表第 5 行。
     */
    suspend fun settleTodayAndSave(
        gateway: LedgerGateway,
        nowWallMs: Long,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Result {
        val ledger = gateway.loadLedger().ledger
        val result = settleToday(ledger, nowWallMs, settings, zoneId)
        if (!result.settled) return result
        val outcome = gateway.saveLedger(result.ledger)
        if (!outcome.saved) {
            return Result(
                ledger = ledger,
                status = Status.FAILED,
                dayKey = result.dayKey,
                amount = 0.0,
                message = outcome.message ?: "结算写入失败",
            )
        }
        return result
    }

    /**
     * S-3：用户保存薪资设置。先用修改前的薪资把当日结算到修改时刻，再把新设置写入，
     * 两次变化合并成一次整文件写入，对应排期计划书 5.2 表第 3 行与设计文档 4.2、4.5 的样例三。
     *
     * 用旧薪资结算，是为了让修改时刻之前的部分按旧口径落定，之后的部分按新口径继续；
     * 若直接写入新设置，跨日结算会把整天都按新薪资重算。新设置不影响金额折算
     * （只改了小数位、屏幕常亮、后台通知）时不结算，直接写入。
     *
     * 写盘失败时账本原样，返回失败结果与原因（S-5）。
     *
     * @param nowWallMs 修改发生的墙钟毫秒，即结算到该时刻。
     */
    suspend fun saveSettingsAndSettle(
        gateway: LedgerGateway,
        settings: SalarySettings,
        nowWallMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): SaveOutcome {
        val ledger = gateway.loadLedger().ledger
        val base = if (RateCalculator.affectsRates(ledger.settings, settings)) {
            settleToday(ledger, nowWallMs, ledger.settings, zoneId).ledger
        } else {
            ledger
        }
        return gateway.saveLedger(base.copy(settings = settings))
    }

    /**
     * 当日的结算边界：已落盘分段的最晚结束时刻，即 [settle] 追加新分段的起点。
     * 当日没有记录、没有分段或已作废时返回 null。
     *
     * 首页、统计页与通知据此把当日的显示金额分成两段：边界之前取已结算的金额，
     * 边界之后按当前配置与当前时薪实时计算，见 [ScheduleCalculator.lockSettledPart]。
     */
    fun settledUntilWallMs(records: List<ScheduleDayRecord>, day: LocalDate): Long? =
        records.firstOrNull { it.dayKey == day.toString() && !it.voided }
            ?.wires
            ?.maxOfOrNull { it.startWallMs + it.durationMs }

    /** 当日已结算分段的金额之和，未取整；当日没有记录或已作废时为 0。 */
    fun settledAmount(records: List<ScheduleDayRecord>, day: LocalDate): Double =
        records.firstOrNull { it.dayKey == day.toString() && !it.voided }
            ?.wires
            ?.sumOf { RateCalculator.segmentAmount(it) }
            ?: 0.0

    /**
     * [day] 的读数是否计入跨午夜段溢出到该日凌晨的部分，口径与排期首页、统计页一致：
     * 前一日不早于启用日；启用日为空表示尚未设置，视为没有起始限制。
     *
     * 供引擎给实时页折算「排期今日已记」时使用，引擎不依赖界面层的格式化函数。
     */
    fun includesTailOfPreviousWindow(day: LocalDate, enabledFromDayKey: String): Boolean {
        if (enabledFromDayKey.isBlank()) return true
        val enabledFrom = runCatching { LocalDate.parse(enabledFromDayKey) }.getOrNull() ?: return true
        return !day.minusDays(1).isBefore(enabledFrom)
    }

    /**
     * 此刻所在自然日的排期显示读数，口径与排期首页一致。
     *
     * 排期未启用、当日已清除、当日不工作或薪资无效时返回 null。
     * 当日已有结算记录时，已结算部分锁定，边界之后按当前配置实时计算。
     * 供实时页的「排期今日已记」与清除指定日期页的今天一行使用，两处不各写一套。
     *
     * @param nowWallMs 此刻的墙钟毫秒，自然日由它换算。
     */
    fun todayDisplayBilling(
        ledger: Ledger,
        nowWallMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): ScheduleCalculator.DayBilling? {
        val schedule = ledger.schedule
        if (!schedule.enabled) return null
        val day = Instant.ofEpochMilli(nowWallMs).atZone(zoneId).toLocalDate()
        val records = ledger.scheduleDays
        if (records.any { it.dayKey == day.toString() && it.voided }) return null
        val rates = ScheduleCalculator.ratesOrNull(ledger.settings, schedule, day) ?: return null
        val includeTail = includesTailOfPreviousWindow(day, schedule.enabledFromDayKey)
        val billing = ScheduleCalculator.dayBilling(nowWallMs, schedule, rates.hourlyRate, zoneId, includeTail)
        val settledUntil = settledUntilWallMs(records, day) ?: return billing
        val atBoundary = ScheduleCalculator.dayBilling(settledUntil, schedule, rates.hourlyRate, zoneId, includeTail)
        return ScheduleCalculator.lockSettledPart(billing, atBoundary, settledAmount(records, day))
    }

    /**
     * 启动时补结算缺失的历史日，对应 S-4。纯函数，先算出要补哪些日与补完后的账本。
     *
     * 逐日检查 [起点, 终点] 里没有日记录的日期，按日期升序逐日整日结算；已有记录的日期（含作废日）
     * 原样跳过、不重算。
     * 1. 起点取 `schedule.enabledFromDayKey`；启用日为空串（异常旧账本）时沿用旧口径，取账本中不晚于
     *    今日的最后一条排期日记录的次日，没有记录时为空。
     * 2. 终点为设备本地今日的前一日。
     * 3. 任何一日跳过（早于启用日、当日不工作或作废）都不算失败，继续下一日。
     *
     * 2026-12-20 修复（独立验收观察项，主人批准）：此前只从「最后一条记录的次日」往后补，
     * 若某次补结算中途写盘失败（S-5），随后用户保存排期或薪资（S-2/S-3 会写入当日的日记录），
     * 最后记录日越过中间缺失日，下一次补结算从更晚的日期开始，缺失的那几天永远不会回补。
     */
    fun planBackfill(
        ledger: Ledger,
        today: LocalDate,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<Ledger, List<LocalDate>> {
        val schedule = ledger.schedule
        if (!schedule.enabled) return ledger to emptyList()
        val end = today.minusDays(1)
        val existing = ledger.scheduleDays
            .mapNotNull { runCatching { LocalDate.parse(it.dayKey) }.getOrNull() }
            .toSet()
        val enabledFrom = enabledFromDayKeyOrNull(schedule)
        // 2026-12-19：晚于今天的日记录不参与「最后结算日」的判定。系统日期曾被改到未来时会留下这种记录，
        // 若拿它当起点，之后的跨日结算与启动补结算会一直停摆到真实日期越过它为止。
        val start = if (enabledFrom != null) {
            enabledFrom
        } else {
            val lastSettled = existing.filter { !it.isAfter(today) }.maxOrNull()
                ?: return ledger to emptyList()
            lastSettled.plusDays(1)
        }
        if (start.isAfter(end)) return ledger to emptyList()

        var current = ledger
        val settledDays = mutableListOf<LocalDate>()
        var day = start
        while (!day.isAfter(end)) {
            if (day !in existing) {
                val result = settleFullDay(current, day, settings, zoneId)
                current = result.ledger
                if (result.settled) settledDays += day
            }
            day = day.plusDays(1)
        }
        return current to settledDays
    }

    /**
     * 补结算并逐日写盘，对应 S-4 与设计文档 4.6。
     *
     * 中途任何一日写盘失败即停止，保留已成功写入的部分，返回失败日，供下次启动继续，
     * 依据设计文档 4.6 第 3 条。
     *
     * @param today 设备本地今日，来自墙钟。
     */
    suspend fun backfillAndSave(
        gateway: LedgerGateway,
        today: LocalDate,
        settings: SalarySettings,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): BackfillResult {
        val ledger = gateway.loadLedger().ledger
        val (plannedLedger, days) = planBackfill(ledger, today, settings, zoneId)
        if (days.isEmpty()) {
            return BackfillResult(plannedLedger, emptyList(), null)
        }
        var current = ledger
        val settledKeys = mutableListOf<String>()
        for (day in days) {
            val result = settleFullDay(current, day, settings, zoneId)
            if (!result.settled) {
                // 作废日与早于启用日的日不算失败，跳过即可。
                current = result.ledger
                continue
            }
            val outcome = gateway.saveLedger(result.ledger)
            if (!outcome.saved) {
                return BackfillResult(
                    ledger = current,
                    settledDayKeys = settledKeys,
                    failedDayKey = result.dayKey,
                    message = outcome.message ?: "补结算写入失败",
                )
            }
            current = result.ledger
            settledKeys += result.dayKey
        }
        return BackfillResult(current, settledKeys, null)
    }

    // ---------- 内部实现 ----------

    /**
     * 计算 [fromMs] 到 [toMs] 之间新发生的分段。两套时间段相同或不同都只传当日生效的那一套
     * （callers 已按 [day] 取好），因此这里只有一份逻辑，不存在「昨日那套」的来源分支。
     *
     * 每个窗口在当日最多贡献两个互不相连的时段：跨午夜段溢出到本日凌晨的时段（[includeTail] 为真时），
     * 与本日晚间自己的时段。两者分开计算，否则跨午夜窗口在「次日本已结算一部分」时会算错起点。
     * 跨午夜段归属新的一天：当日那套有跨午夜段，凌晨段与晚间段都取该窗口的倍率；当日那套没有跨午夜段，
     * 凌晨不产生任何分段。
     */
    private fun incrementalSegments(
        windowList: List<com.realtimesalary.data.ScheduleWindow>,
        dayStartMs: Long,
        dayEndMs: Long,
        fromMs: Long,
        toMs: Long,
        hourlyRate: Double,
        includeTail: Boolean,
    ): List<Segment> {
        val segments = mutableListOf<Segment>()
        for (window in windowList) {
            if (window.durationMinutes <= 0) continue
            val ownStartMs = dayStartMs + window.startMinute * 60_000L
            val ownEndMs = minOf(dayStartMs + window.endMinuteFromDayStart * 60_000L, dayEndMs)
            val tailEndMs = dayStartMs +
                (window.endMinuteFromDayStart - ScheduleRules.MINUTES_PER_DAY) * 60_000L

            val portions = buildList {
                if (includeTail && tailEndMs > dayStartMs) add(dayStartMs to tailEndMs)
                if (ownEndMs > ownStartMs) add(ownStartMs to ownEndMs)
            }
            for ((portionStart, portionEnd) in portions) {
                addChunk(segments, portionStart, portionEnd, fromMs, toMs, hourlyRate, window.multiplier)
            }
        }
        return segments.sortedBy { it.startWallMs }
    }

    /** 把一个时段 [portionStart, portionEnd) 落在 [fromMs, toMs] 内的部分追加为一段。 */
    private fun addChunk(
        segments: MutableList<Segment>,
        portionStart: Long,
        portionEnd: Long,
        fromMs: Long,
        toMs: Long,
        hourlyRate: Double,
        multiplier: Double,
    ) {
        val elapsedFrom = elapsedIn(portionStart, portionEnd, fromMs)
        val elapsedTo = elapsedIn(portionStart, portionEnd, toMs)
        val chunkMs = elapsedTo - elapsedFrom
        if (chunkMs <= 0L) return
        segments += Segment(
            startWallMs = portionStart + elapsedFrom,
            durationMs = chunkMs,
            hourlyRate = hourlyRate,
            multiplier = multiplier,
        )
    }

    /** 半开区间 [portionStart, portionEnd) 中早于 [cutoffMs] 的毫秒数。 */
    private fun elapsedIn(portionStart: Long, portionEnd: Long, cutoffMs: Long): Long =
        (minOf(cutoffMs, portionEnd) - portionStart).coerceAtLeast(0L)

    /** 按 `dayKey` 覆盖写入，并保持列表按日期升序，便于账本比对与界面展示。 */
    private fun replaceRecord(
        records: List<ScheduleDayRecord>,
        record: ScheduleDayRecord,
    ): List<ScheduleDayRecord> {
        val others = records.filter { it.dayKey != record.dayKey }
        return (others + record).sortedBy { it.dayKey }
    }

    /**
     * 该日的结算是否要计入昨日跨午夜段溢出到本日凌晨的部分。
     *
     * 判据是「前一日不早于排期启用日」：启用排期的第一日之前没有排期，自然没有可溢出的昨日窗口，
     * 若照样计入就会在 00:00 至 02:00 之间凭空多出一段金额。
     */
    private fun includesPreviousDayTail(day: LocalDate, enabledFrom: LocalDate?): Boolean =
        enabledFrom != null && !day.minusDays(1).isBefore(enabledFrom)

    private fun enabledFromDayKeyOrNull(schedule: WorkSchedule): LocalDate? =
        if (schedule.enabledFromDayKey.isBlank()) {
            null
        } else {
            runCatching { LocalDate.parse(schedule.enabledFromDayKey) }.getOrNull()
        }

    private fun dateOf(wallMs: Long, zoneId: ZoneId): LocalDate =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalDate()
}
