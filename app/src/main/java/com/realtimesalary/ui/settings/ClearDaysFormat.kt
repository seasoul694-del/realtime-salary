package com.realtimesalary.ui.settings

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.domain.DayDataCleaner
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.stats.StatsFormat
import java.time.LocalDate
import java.time.ZoneId

/**
 * 清除指定日期页面的纯函数：可清除日期列表、勾选逻辑、警告判定与文案。
 * 不依赖 Android 与 Compose，对应计划书第 16 节 2026-12-19 第 4 条。
 */
object ClearDaysFormat {

    /** 列表里的一行。 */
    data class ClearDay(
        val dayKey: String,
        val date: LocalDate,
        val durationMs: Long,
        val amountCents: Long,
        val isToday: Boolean,
        /** 金额与工时是否取自此刻的实时读数（只有排期启用时的今天才为真）。 */
        val isLive: Boolean = false,
    )

    /**
     * [period] 所在月份里可清除的日期，新的在前。
     *
     * 有记录的日期（实时会话或排期日记录落在这天）全部列出，晚于今天的异常记录也列出，以便清除。
     * 排期启用、今天不早于启用日、今天有工作段且今天未被清除时，今天即使还没有落盘记录也列出，
     * 因为今天的金额仍按墙钟实时累计，用户需要能把它清掉；此时若传入 [nowWallMs]，今天一行的
     * 金额与工时取实时值。当天不工作的日子没有可清的内容，不列今天。
     * 清除后只剩 0 元作废记录的日期没有可清的内容，也不列。
     *
     * @param nowWallMs 取今天实时读数用的墙钟毫秒；传 null 时今天一行只显示账本里已落盘的部分。
     */
    fun candidates(
        ledger: Ledger,
        period: StatsFormat.MonthPeriod,
        today: LocalDate,
        zoneId: ZoneId,
        nowWallMs: Long? = null,
    ): List<ClearDay> {
        val stats = StatsAggregator.aggregateWithSchedule(ledger, period.year, period.month, zoneId)
        val todayKey = today.toString()
        val todayRecorded = StatsFormat.todayRowEligible(
            enabled = ledger.schedule.enabled,
            enabledFromDayKey = ledger.schedule.enabledFromDayKey,
            today = today,
            period = period,
        ) &&
            ScheduleRules.windowsFor(ledger.schedule, today).isNotEmpty() &&
            !ScheduleHomeFormat.isVoided(ledger.scheduleDays, today)
        val scheduleLive = if (nowWallMs == null || !todayRecorded) {
            null
        } else {
            ScheduleMaterializer.todayDisplayBilling(ledger, nowWallMs, zoneId)
        }
        // 聚合器的 days 本身按日期倒序，这里只做筛选。
        return stats.days.asSequence()
            .filter { it.segments.isNotEmpty() || (todayRecorded && it.dayKey == todayKey) }
            .map { day ->
                if (day.dayKey == todayKey && scheduleLive != null) {
                    // 今天 = 实时会话部分 + 排期此刻的实时金额；账本里已落盘的排期部分被实时值替换。
                    val settled = ScheduleMaterializer.settledAmount(ledger.scheduleDays, today)
                    val settledDurationMs = settledDurationMs(ledger.scheduleDays, today)
                    val amount = StatsFormat.todayDisplayAmount(day.amount, settled, scheduleLive.amount)
                    ClearDay(
                        dayKey = day.dayKey,
                        date = day.date,
                        durationMs = day.durationMs - settledDurationMs + scheduleLive.elapsedWindowSeconds * 1_000L,
                        amountCents = StatsFormat.centsOf(amount),
                        isToday = true,
                        isLive = true,
                    )
                } else {
                    ClearDay(
                        dayKey = day.dayKey,
                        date = day.date,
                        durationMs = day.durationMs,
                        amountCents = day.amountCents,
                        isToday = day.dayKey == todayKey,
                    )
                }
            }
            .toList()
    }

    /** 当日已落盘的排期分段时长之和，毫秒；没有记录或已作废时为 0。 */
    private fun settledDurationMs(records: List<com.realtimesalary.data.ScheduleDayRecord>, day: LocalDate): Long =
        records.firstOrNull { it.dayKey == day.toString() && !it.voided }
            ?.wires
            ?.sumOf { it.durationMs }
            ?: 0L

    /** 勾选或取消勾选一个日期，返回新的勾选集合。 */
    fun toggle(selected: Set<String>, dayKey: String): Set<String> =
        if (dayKey in selected) selected - dayKey else selected + dayKey

    /** 列表里的日期是否已全部勾选；列表为空时为 false。 */
    fun allSelected(selected: Set<String>, candidates: List<ClearDay>): Boolean =
        candidates.isNotEmpty() && selected.containsAll(candidates.map { it.dayKey })

    /** 全选或取消全选：已全部勾选时清空，否则把列表里的日期全部并入勾选集合。 */
    fun toggleAll(selected: Set<String>, candidates: List<ClearDay>): Set<String> {
        if (candidates.isEmpty()) return selected
        val keys = candidates.map { it.dayKey }.toSet()
        return if (selected.containsAll(keys)) selected - keys else selected + keys
    }

    /**
     * 所选日期里是否有仍在记录的日期。有则界面改弹「终止并清除」的警告，而不是普通的清除确认。
     * 记录范围的判定与清除内核同一个入口，见 [DayDataCleaner.recordingDays]。
     */
    fun needsStopWarning(
        selectedDays: Collection<LocalDate>,
        ledger: Ledger,
        today: LocalDate,
        zoneId: ZoneId,
    ): Boolean {
        val recording = DayDataCleaner.recordingDays(ledger, today, zoneId)
        return recording.isNotEmpty() && selectedDays.any { it in recording }
    }

    /** 行内日期文案，例如“12-08 周一”；今天带后缀，例如“12-08 周一 今天”。 */
    fun dateLabel(day: ClearDay): String =
        if (day.isToday) "${StatsFormat.dateShort(day.date)} 今天" else StatsFormat.dateShort(day.date)

    /** 行内金额文案，小数位与统计页同一口径。 */
    fun money(amountCents: Long, decimals: Int): String =
        StatsFormat.money(StatsFormat.amountOfCents(amountCents), decimals)

    /** 行内金额与工时文案，例如“¥530.00 · 9:00”；取实时值的今天带后缀，例如“¥218.35 · 3:00（实时）”。 */
    fun detailText(day: ClearDay, decimals: Int): String {
        val text = "${money(day.amountCents, decimals)} · ${StatsFormat.hoursMinutes(day.durationMs)}"
        return if (day.isLive) "$text（实时）" else text
    }

    /** 金额显示小数位，与统计页同一口径；设置未通过校验时取下限 2。 */
    fun decimals(ledger: Ledger): Int =
        (RateCalculator.validate(ledger.settings) as? RateCalculator.SettingsValidation.Accepted)
            ?.rates?.decimals ?: MoneyFormat.MIN_DECIMALS

    /** 把勾选的日期键解析成日期；无法解析的键丢弃。 */
    fun selectedDays(selected: Collection<String>): List<LocalDate> =
        selected.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }

    /**
     * 普通清除确认弹窗的说明文字，写明将删除多少个日期的记录；含今天时提醒今天不再自动记录。
     */
    fun confirmMessage(count: Int, includesToday: Boolean): String = buildString {
        append("将删除 $count 个日期当天的排期记录与实时会话记录。")
        if (includesToday) append("包含今天：清除后今天不再自动记录，次日零点恢复。")
        append("此操作不可撤销。")
    }
}
