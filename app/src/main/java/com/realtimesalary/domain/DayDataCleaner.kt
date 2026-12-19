package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 清除指定日期的当天数据，对应计划书第 16 节 2026-12-19 第 4 条。纯函数，不写盘。
 *
 * 两类数据分别处理：
 * - 排期日记录：排期为该日计过费（已启用且不早于启用日）时，按「今日作废」的落盘表现处理，
 *   保留 0 元记录并置 `voided`，当日剩余窗口不再自动记录，启动补结算也不会把它重建，见
 *   [ScheduleMaterializer.voidDay]。排期未启用或该日早于启用日时没有可作废的记录，直接移除已有的日记录。
 * - 实时会话：删除落在所选日期内的分段。跨午夜的会话只裁掉所选日期内的部分，其余日期的部分保留；
 *   整条都在所选日期内的会话删除；所选日期正好在一条跨多日会话的中间时，会话拆成前后两条，
 *   后一条的标识是原标识加 `#clear` 序号。
 *
 * 仍在记录的日期不能清除：未结束的实时会话从开始之日到今天的每一个自然日都在 [recordingDays] 里，
 * 所选日期只要碰到其中一天就返回 [Result.Blocked]，账本原样返回。界面据此改弹「终止并清除」的警告。
 *
 * 设置、排期配置、进行中会话标记与最后心跳时间一律不动。
 */
object DayDataCleaner {

    /** 一次清除的结局。 */
    sealed interface Result {
        /** 已生成清除后的账本。[dayKeys] 是被清除的日期键，升序。 */
        data class Cleared(val ledger: Ledger, val dayKeys: List<String>) : Result

        /** 所选日期里有仍在记录的日期，账本原样返回。[blockedDayKeys] 是触发的日期键，升序。 */
        data class Blocked(val ledger: Ledger, val blockedDayKeys: List<String>) : Result
    }

    /**
     * 仍在记录的日期：未结束的实时会话开始之日到 [today] 的每一个自然日。
     * 没有未结束的会话时为空集。
     */
    fun recordingDays(ledger: Ledger, today: LocalDate, zoneId: ZoneId): Set<LocalDate> {
        val open = ledger.sessions.filter { it.endWallMs == null || it.id == ledger.activeSessionId }
        if (open.isEmpty()) return emptySet()
        val start = open.minOf { dateOf(it.startWallMs, zoneId) }
        var day = start
        val days = mutableSetOf<LocalDate>()
        while (!day.isAfter(today)) {
            days += day
            day = day.plusDays(1)
        }
        return days
    }

    /**
     * 清除 [days] 里各日的当天数据。
     *
     * @param days 要清除的日期，重复与顺序都无所谓；晚于 [today] 的日期忽略。
     * @param today 设备本地今天，用于判断哪些日期仍在记录。
     * @param zoneId 日期换算使用的时区。
     */
    fun clearDays(
        ledger: Ledger,
        days: Set<LocalDate>,
        today: LocalDate,
        zoneId: ZoneId,
    ): Result {
        // 晚于今天的日期只在已经有数据时才处理（系统日期曾被改到未来时留下的记录），没有数据就忽略。
        val sortedDays = days.filter { !it.isAfter(today) || hasDataOn(ledger, it, zoneId) }.sorted()
        if (sortedDays.isEmpty()) return Result.Cleared(ledger, emptyList())

        val blocked = sortedDays.filter { it in recordingDays(ledger, today, zoneId) }
        if (blocked.isNotEmpty()) return Result.Blocked(ledger, blocked.map { it.toString() })

        val enabledFrom = enabledFromDayKeyOrNull(ledger.schedule)
        var updated = ledger
        for (day in sortedDays) {
            val scheduleCountsDay = ledger.schedule.enabled && (enabledFrom == null || !day.isBefore(enabledFrom))
            updated = when {
                // 晚于今天的记录来自被改错的系统日期，直接移除，不留作废标记；真实日期到那天时照常结算。
                day.isAfter(today) -> removeRecord(updated, day)
                scheduleCountsDay -> {
                    // 与「今日作废」同一落盘表现：保留 0 元记录并置 voided，当日后续不再记录，补结算不会重建。
                    ScheduleMaterializer.voidDay(updated, day)
                }
                // 排期未启用或早于启用日：该日本不该有排期记录，直接移除。
                else -> removeRecord(updated, day)
            }
        }

        val intervals = sortedDays.map { day ->
            val start = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
            val end = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
            start to end
        }
        val sessions = mutableListOf<WorkSession>()
        var splitIndex = 0
        for (session in updated.sessions) {
            val runs = keptRuns(session, intervals)
            if (runs.isEmpty()) continue
            val originalEndMs = session.segments.maxOfOrNull { it.startWallMs + it.durationMs }
            val firstRun = runs.first()
            val firstRunEndMs = firstRun.last().startWallMs + firstRun.last().durationMs
            // 末尾没有被裁掉时保留原结束时间：它可能晚于最后一段的结束（恢复流程的「改为现在」），
            // 未结束会话的 null 也由此保留。
            val tailIntact = runs.size == 1 && (originalEndMs == null || firstRunEndMs >= originalEndMs)
            sessions += session.copy(
                dayKey = dateOf(firstRun.first().startWallMs, zoneId).toString(),
                startWallMs = firstRun.first().startWallMs,
                endWallMs = if (tailIntact) session.endWallMs else firstRunEndMs,
                segments = firstRun,
            )
            for (run in runs.drop(1)) {
                splitIndex += 1
                sessions += WorkSession(
                    id = "${session.id}#clear$splitIndex",
                    dayKey = dateOf(run.first().startWallMs, zoneId).toString(),
                    startWallMs = run.first().startWallMs,
                    endWallMs = run.last().startWallMs + run.last().durationMs,
                    segments = run,
                )
            }
        }
        return Result.Cleared(updated.copy(sessions = sessions), sortedDays.map { it.toString() })
    }

    /**
     * 把一条会话的分段按所选日期裁剪后，剩下的分段按时间顺序分成若干段连续的运行段。
     *
     * 运行段之间一定隔着被裁掉的日期；同一段里的分段可以有时间空档（暂停），不算隔开。
     * 零时长分段只是一个标记，落在所选日期内就丢弃，否则保留。
     */
    private fun keptRuns(session: WorkSession, intervals: List<Pair<Long, Long>>): List<List<Segment>> {
        val runs = mutableListOf<MutableList<Segment>>()
        var current: MutableList<Segment>? = null
        var pendingBreak = false

        fun emit(segment: Segment) {
            if (pendingBreak || current == null) {
                current = mutableListOf()
                runs += current
                pendingBreak = false
            }
            checkNotNull(current) { "运行段必须在追加分段前创建" }.add(segment)
        }

        for (segment in session.segments.sortedBy { it.startWallMs }) {
            val hourlyRate = segment.hourlyRate
            val multiplier = segment.multiplier
            var cursor = segment.startWallMs
            val end = segment.startWallMs + segment.durationMs
            if (segment.durationMs <= 0L) {
                val inside = intervals.any { cursor >= it.first && cursor < it.second }
                if (!inside) emit(segment)
                continue
            }
            for ((intervalStart, intervalEnd) in intervals) {
                if (intervalStart >= end) break
                if (intervalEnd <= cursor) continue
                if (intervalStart > cursor) {
                    val pieceEnd = minOf(intervalStart, end)
                    emit(Segment(cursor, pieceEnd - cursor, hourlyRate, multiplier))
                    cursor = pieceEnd
                }
                val removedEnd = minOf(intervalEnd, end)
                if (removedEnd > cursor) {
                    cursor = removedEnd
                    pendingBreak = true
                }
                if (cursor >= end) break
            }
            if (cursor < end) {
                emit(Segment(cursor, end - cursor, hourlyRate, multiplier))
            }
        }
        return runs
    }

    private fun removeRecord(ledger: Ledger, day: LocalDate): Ledger =
        ledger.copy(scheduleDays = ledger.scheduleDays.filterNot { it.dayKey == day.toString() })

    /** 该日是否有任何已落盘的数据：一条排期日记录，或时间上落在该日内的实时会话。 */
    private fun hasDataOn(ledger: Ledger, day: LocalDate, zoneId: ZoneId): Boolean {
        val dayKey = day.toString()
        if (ledger.scheduleDays.any { it.dayKey == dayKey }) return true
        val dayStartMs = day.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEndMs = day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        return ledger.sessions.any { session ->
            val endMs = session.endWallMs ?: Long.MAX_VALUE
            session.startWallMs < dayEndMs && endMs > dayStartMs
        }
    }

    private fun enabledFromDayKeyOrNull(schedule: com.realtimesalary.data.WorkSchedule): LocalDate? =
        if (schedule.enabledFromDayKey.isBlank()) {
            null
        } else {
            runCatching { LocalDate.parse(schedule.enabledFromDayKey) }.getOrNull()
        }

    private fun dateOf(wallMs: Long, zoneId: ZoneId): LocalDate =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalDate()
}

/** 引擎清除指定日期的结局，失败时 [Failed.message] 可直接作为提示文案。 */
sealed interface DayClearOutcome {
    /** 已写入账本。[dayKeys] 是被清除的日期键，升序。 */
    data class Cleared(val dayKeys: List<String>) : DayClearOutcome

    /** 账本未改动：写盘失败，或所选日期里有仍在记录的日期。 */
    data class Failed(val message: String) : DayClearOutcome
}
