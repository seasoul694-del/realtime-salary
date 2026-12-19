package com.realtimesalary.ui.schedule

import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleMaterializer
import java.time.LocalDate
import java.time.ZoneId

/**
 * 排期设置页的草稿模型与保存、作废动作。
 *
 * 本文件不依赖 Android 与 Compose，因此草稿的编辑规则与两个写盘动作都能在纯 JVM 单元测试里覆盖。
 * 界面的渲染在 [ScheduleScreen]，文案格式化在 [ScheduleFormat]。
 *
 * 三项由 2026-12-11 裁定固定的区间口径，本文件与内核保持一致，不另立一套：
 * 1. 窗口端点取半开区间 `[上班, 下班)`，相邻段不算重叠，判定统一交给
 *    [com.realtimesalary.domain.ScheduleCalculator.validate]。
 * 2. `endMinute` 允许取 1440，表示当日 24:00，只在下班时刻合法。
 * 3. `endMinute` 早于 `startMinute` 表示跨到次日，界面据此标注「次日」。
 *
 * 时间编辑按 5 分钟一档推进。两个时间都在环形序列上推进，到头回绕，因此任何一个合法取值都能靠
 * 减号或加号到达：上班时刻的环是 0 至 1435，下班时刻的环是 0 至 1440 共 289 个档位，
 * 其中最后一档 1440 就是当日 24:00。若把下班时刻做成两端夹取，1440 与跨午夜两端就有一个方向
 * 到不了，所以这里选择回绕。
 */

/** 时间编辑的步长，单位分钟。排期计划书 6.4 第 2、3 项要求 5 分钟粒度。 */
const val MINUTE_STEP: Int = 5

/** 一天的总分钟数，等于 [ScheduleRules.MINUTES_PER_DAY]，此处另起常量只为让本文件的算式可读。 */
private const val MINUTES_PER_DAY: Int = ScheduleRules.MINUTES_PER_DAY

/**
 * 排期配置的编辑草稿，对应排期计划书 6.4 的第 1 至 4 项。
 *
 * @property windows 工作段列表，顺序即界面上的段号顺序。
 * @property weekendWindows 周末（周六、周日）单独设置时使用的工作段列表，只有 [weekendEnabled] 为真时才生效；
 *   为空表示周末不工作。周末未启用时周末沿用 [windows]。
 * @property weekendEnabled 周末是否单独设置。关闭时周末沿用 [windows]。
 * @property enabledFromDayKey 账本里已保存的启用日。保存时若为空则写入当日，
 *   依据设计文档 4.6 第 1 条与排期计划书 7 节的启动条件。
 */
data class ScheduleDraft(
    val windows: List<ScheduleWindow>,
    val weekendWindows: List<ScheduleWindow> = emptyList(),
    val weekendEnabled: Boolean = false,
    val enabledFromDayKey: String = "",
) {

    /** 段数，界面显示在「工作段数」行。 */
    val count: Int get() = windows.size

    /**
     * 当前展示的那一套窗口：工作日显示 [windows]；
     * 周末单独设置开启时显示 [weekendWindows]，关闭时周末沿用工作日，仍显示 [windows]。
     */
    fun displayedWindows(weekend: Boolean): List<ScheduleWindow> =
        if (weekend && weekendEnabled) weekendWindows else windows

    /** 是否可以减少段数，下限 1 段。 */
    val canRemoveSegment: Boolean get() = windows.size > MIN_WINDOWS

    /** 是否可以增加段数，上限 6 段。 */
    val canAddSegment: Boolean get() = windows.size < ScheduleRules.MAX_WINDOWS

    /** 当前草稿折算出的排期配置。保存与预览卡都走这一个出口，避免两处形状不一致。 */
    fun toSchedule(todayKey: String = ""): WorkSchedule = WorkSchedule(
        windows = windows,
        weekendWindows = weekendWindows,
        weekendEnabled = weekendEnabled,
        // 页面上没有独立的启用开关，计划书 6.4 的六项里也没有这一项；保存一次即视为启用，
        // 否则配置写进账本却永远不生效。启用日只在首次保存时确定为当日，之后不再改写。
        enabled = windows.isNotEmpty(),
        enabledFromDayKey = enabledFromDayKey.ifBlank { todayKey },
    )

    /**
     * 段数增减，对应 6.4 第 1 项「1 至 6 段，默认 1 段」。
     *
     * 减少时从末尾截断。增加时新段接在最后一段下班时刻之后、时长 1 小时、倍率 1.0，
     * 便于用户在此基础上微调；若接不上当日剩余时长则回绕到次日零点起算，形成跨午夜段。
     *
     * 工作日一套下限 1 段；[weekend] 为真时编辑周末一套，允许 0 段表示周末不工作，
     * 上限仍为 6 段。两套各自独立增减，互不影响。
     */
    fun withCount(value: Int, weekend: Boolean = false): ScheduleDraft {
        if (weekend) {
            val target = value.coerceIn(MIN_WEEKEND_WINDOWS, ScheduleRules.MAX_WINDOWS)
            if (target == weekendWindows.size) return this
            if (target < weekendWindows.size) return copy(weekendWindows = weekendWindows.take(target))
            val added = weekendWindows.toMutableList()
            while (added.size < target) {
                added += nextSegmentAfter(added.lastOrNull())
            }
            return copy(weekendWindows = added.toList())
        }
        val target = value.coerceIn(MIN_WINDOWS, ScheduleRules.MAX_WINDOWS)
        if (target == windows.size) return this
        if (target < windows.size) return copy(windows = windows.take(target))
        val added = windows.toMutableList()
        while (added.size < target) {
            added += nextSegmentAfter(added.lastOrNull())
        }
        return copy(windows = added.toList())
    }

    /** 修改某段的上班时刻。越界值先夹到 0 至 1435 并按 5 分钟对齐。 */
    fun withStart(index: Int, minute: Int, weekend: Boolean = false): ScheduleDraft {
        val window = (if (weekend) weekendWindows else windows).getOrNull(index) ?: return this
        val aligned = alignStart(minute)
        if (aligned == window.startMinute) return this
        return replace(index, window.copy(startMinute = aligned), weekend)
    }

    /** 修改某段的下班时刻。越界值先夹到 0 至 1440（1440 表示当日 24:00）并按 5 分钟对齐。 */
    fun withEnd(index: Int, minute: Int, weekend: Boolean = false): ScheduleDraft {
        val window = (if (weekend) weekendWindows else windows).getOrNull(index) ?: return this
        val aligned = alignEnd(minute)
        if (aligned == window.endMinute) return this
        return replace(index, window.copy(endMinute = aligned), weekend)
    }

    /** 修改某段的倍率。非法值不写入草稿，仍由保存校验兜底。 */
    fun withMultiplier(index: Int, multiplier: Double, weekend: Boolean = false): ScheduleDraft {
        val window = (if (weekend) weekendWindows else windows).getOrNull(index) ?: return this
        if (!ScheduleRules.isAllowedMultiplier(multiplier)) return this
        if (multiplier == window.multiplier) return this
        return replace(index, window.copy(multiplier = multiplier), weekend)
    }

    /** 上班时刻按 5 分钟一档推进，[steps] 为负表示往前，回绕范围 0 至 1435。 */
    fun stepStart(index: Int, steps: Int, weekend: Boolean = false): ScheduleDraft {
        val window = (if (weekend) weekendWindows else windows).getOrNull(index) ?: return this
        val slots = MINUTES_PER_DAY / MINUTE_STEP
        val current = alignStart(window.startMinute) / MINUTE_STEP
        val next = wrap(current + steps, slots)
        return withStart(index, next * MINUTE_STEP, weekend)
    }

    /** 下班时刻按 5 分钟一档推进，[steps] 为负表示往前，回绕范围 0 至 1440 共 289 档。 */
    fun stepEnd(index: Int, steps: Int, weekend: Boolean = false): ScheduleDraft {
        val window = (if (weekend) weekendWindows else windows).getOrNull(index) ?: return this
        val slots = MINUTES_PER_DAY / MINUTE_STEP + 1
        val current = alignEnd(window.endMinute) / MINUTE_STEP
        val next = wrap(current + steps, slots)
        return withEnd(index, next * MINUTE_STEP, weekend)
    }

    private fun replace(index: Int, window: ScheduleWindow, weekend: Boolean = false): ScheduleDraft =
        if (weekend) {
            copy(weekendWindows = weekendWindows.toMutableList().also { it[index] = window }.toList())
        } else {
            copy(windows = windows.toMutableList().also { it[index] = window }.toList())
        }

    companion object {

        /** 段数下限，排期计划书 6.4 第 1 项与设计文档 7.1 表第 1 行的「1 至 6 段」与「默认 1 段」。 */
        const val MIN_WINDOWS: Int = 1

        /** 周末一套的段数下限。0 段表示周末不工作，依据交接文档 3.2 节。 */
        const val MIN_WEEKEND_WINDOWS: Int = 0

        /** 首个默认段的上班时刻 09:00，取自设计文档 7.3 的样例。 */
        const val DEFAULT_START_MINUTE: Int = 9 * 60

        /** 首个默认段的下班时刻 12:00，取自设计文档 7.3 的样例。 */
        const val DEFAULT_END_MINUTE: Int = 12 * 60

        /** 新增段的默认时长，单位分钟。 */
        const val DEFAULT_NEW_SEGMENT_MINUTES: Int = 60

        /** 空配置或首次进入时的默认值：1 段 09:00 至 12:00，倍率 1.0。 */
        val default: ScheduleDraft = ScheduleDraft(
            windows = listOf(
                ScheduleWindow(
                    startMinute = DEFAULT_START_MINUTE,
                    endMinute = DEFAULT_END_MINUTE,
                    multiplier = 1.0,
                ),
            ),
        )

        /**
         * 用账本里已保存的配置填充草稿。工作日为空时取 [default]，
         * 因为页面的保存校验会拒绝工作日 0 段，界面不该一进来就是非法状态。
         * 周末一套原样保留：空列表在开关打开时表示周末不工作，不补默认段。
         */
        fun fromSchedule(schedule: WorkSchedule): ScheduleDraft = ScheduleDraft(
            windows = schedule.windows.ifEmpty { default.windows },
            weekendWindows = schedule.weekendWindows,
            weekendEnabled = schedule.weekendEnabled,
            enabledFromDayKey = schedule.enabledFromDayKey,
        )

        /**
         * 上班时刻对齐到 5 分钟并夹在 0 至 1435。
         *
         * 对齐取向下取整而不是四舍五入：1439 分钟不是 5 的整数倍，向上会得到 1440，
         * 而 1440 只在下班时刻合法，不能用作上班时刻，所以必须向下落到 1435。
         */
        fun alignStart(minute: Int): Int {
            val clamped = minute.coerceIn(0, ScheduleRules.LAST_START_MINUTE)
            return ((clamped / MINUTE_STEP) * MINUTE_STEP).coerceIn(0, ScheduleRules.LAST_START_MINUTE)
        }

        /** 下班时刻对齐到 5 分钟并夹在 0 至 1440，1440 表示当日 24:00。 */
        fun alignEnd(minute: Int): Int {
            val clamped = minute.coerceIn(0, MINUTES_PER_DAY)
            return ((clamped / MINUTE_STEP) * MINUTE_STEP).coerceIn(0, MINUTES_PER_DAY)
        }

        /** 取模回绕，保证结果落在 0 至 [slots] 减 1。 */
        private fun wrap(value: Int, slots: Int): Int = ((value % slots) + slots) % slots

        /** 在 [previous] 之后接一段默认新段，接不下当日剩余时长时跨到次日零点。 */
        private fun nextSegmentAfter(previous: ScheduleWindow?): ScheduleWindow {
            if (previous == null) {
                return ScheduleWindow(DEFAULT_START_MINUTE, DEFAULT_END_MINUTE, 1.0)
            }
            val start = alignStart(previous.endMinuteFromDayStart % MINUTES_PER_DAY)
            val rawEnd = start + DEFAULT_NEW_SEGMENT_MINUTES
            val end = if (rawEnd <= MINUTES_PER_DAY) rawEnd else rawEnd - MINUTES_PER_DAY
            return ScheduleWindow(startMinute = start, endMinute = end, multiplier = 1.0)
        }

        /**
         * 草稿的扁平保存形式，供旋转屏幕重建界面后恢复，2026-12-19 新增。
         * 依次是启用日、周末是否单独设置、工作日段数与每段的上班分钟数、下班分钟数、倍率、周末段数与同样的三元组。
         * [toSaved] 与 [fromSaved] 互为逆运算。
         */
        fun toSaved(draft: ScheduleDraft): List<String> = buildList {
            add(draft.enabledFromDayKey)
            add(draft.weekendEnabled.toString())
            appendWindows(draft.windows)
            appendWindows(draft.weekendWindows)
        }

        /** 从 [toSaved] 的保存形式恢复草稿；内容无法解析时返回 null，界面会按已保存的配置重新生成草稿。 */
        fun fromSaved(values: List<String>): ScheduleDraft? = try {
            var index = 0
            fun next(): String = values[index++]
            val enabledFromDayKey = next()
            val weekendEnabled = next().toBooleanStrict()
            val windows = readWindows(::next)
            val weekendWindows = readWindows(::next)
            ScheduleDraft(
                windows = windows,
                weekendWindows = weekendWindows,
                weekendEnabled = weekendEnabled,
                enabledFromDayKey = enabledFromDayKey,
            )
        } catch (error: RuntimeException) {
            null
        }

        private fun MutableList<String>.appendWindows(windows: List<ScheduleWindow>) {
            add(windows.size.toString())
            windows.forEach { window ->
                add(window.startMinute.toString())
                add(window.endMinute.toString())
                add(window.multiplier.toString())
            }
        }

        private fun readWindows(next: () -> String): List<ScheduleWindow> {
            val count = next().toInt()
            return List(count) {
                ScheduleWindow(next().toInt(), next().toInt(), next().toDouble())
            }
        }
    }
}

/** 保存结果。[message] 可直接展示，成功时为 null。 */
sealed interface ScheduleSaveResult {

    /** 已结算到修改时刻并写回配置。 */
    data object Saved : ScheduleSaveResult

    /** 未写入任何内容，账本与界面都保持原状，依据设计文档 4.2 的 S-5。 */
    data class Failed(val message: String?) : ScheduleSaveResult
}

/** 今日作废结果。 */
sealed interface ScheduleVoidResult {

    /** 当日记录已置为 0 元并标记作废。 */
    data object Voided : ScheduleVoidResult

    /** 写盘失败，当日金额与界面都不变，依据排期计划书 8.4 表第 4 行。 */
    data class Failed(val message: String?) : ScheduleVoidResult
}

/**
 * 排期设置页需要的两个写操作，界面只依赖本接口，不直接接触账本与内核。
 *
 * 这样切分有三个好处：界面不重复实现结算与作废的规则；两个操作可以在纯 JVM 测试里
 * 用内存实现替代；后续任务若调整写盘入口，只需替换 [LedgerScheduleActions] 一处。
 */
interface ScheduleActions {

    /** 保存草稿：先按 S-2 结算到修改时刻，再写回新配置。 */
    suspend fun save(draft: ScheduleDraft): ScheduleSaveResult

    /**
     * 今日作废：按排期计划书 8.4 与设计文档 9.2 把当日记录置为 0 元。
     *
     * 2026-12-19 主人裁决（计划书第 16 节第 5 条）：排期设置页不再调用本方法，按日期清除统一走
     * 引擎的 [com.realtimesalary.domain.DayDataCleaner]。方法保留，落盘表现与验收用例不变。
     */
    suspend fun voidToday(): ScheduleVoidResult
}

/**
 * [ScheduleActions] 的生产实现，口径对应设计文档 4.2 的 S-2 与 9.2。
 *
 * 保存的两步顺序不能颠倒，理由见设计文档 4.5：
 * 1. 先用**修改前**的薪资设置与**修改前**的排期结算当日到修改时刻，这段金额就此落定。
 * 2. 再把新配置写进同一个账本。
 * 两次写入合并成一次整文件写入，既满足「先结算再改配置」，也不会出现只写了一半的中间状态。
 *
 * 作废只读当日一条记录并按设计文档 9.2 置为 0 元，不动会话、不动其他日期、不改配置。
 */
class LedgerScheduleActions(
    private val gateway: LedgerGateway,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val todayProvider: () -> LocalDate = { LocalDate.now(zoneId) },
) : ScheduleActions {

    override suspend fun save(draft: ScheduleDraft): ScheduleSaveResult {
        val ledger = gateway.loadLedger().ledger
        val today = todayProvider()
        val settled = ScheduleMaterializer.settleToday(
            ledger = ledger,
            nowWallMs = wallClock(),
            settings = ledger.settings,
            zoneId = zoneId,
        )
        if (settled.status == ScheduleMaterializer.Status.FAILED) {
            return ScheduleSaveResult.Failed(settled.message)
        }
        val updated = settled.ledger.copy(schedule = draft.toSchedule(today.toString()))
        val outcome = gateway.saveLedger(updated)
        return if (outcome.saved) {
            ScheduleSaveResult.Saved
        } else {
            ScheduleSaveResult.Failed(outcome.message)
        }
    }

    override suspend fun voidToday(): ScheduleVoidResult {
        val ledger = gateway.loadLedger().ledger
        val updated = ScheduleMaterializer.voidDay(ledger, todayProvider())
        val outcome = gateway.saveLedger(updated)
        return if (outcome.saved) {
            ScheduleVoidResult.Voided
        } else {
            ScheduleVoidResult.Failed(outcome.message)
        }
    }
}
