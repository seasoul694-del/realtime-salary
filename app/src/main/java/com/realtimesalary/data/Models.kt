package com.realtimesalary.data

import java.time.DayOfWeek
import java.time.LocalDate
import kotlinx.serialization.Serializable

/**
 * 数据模型，字段与计划书 7.1 逐项一致。
 *
 * 序列化方案见计划书 7.2：DataStore 保存单个 ledger.json，使用 kotlinx.serialization。
 * 字段名即 JSON 键名，不做改名，避免与 7.1、7.4 的导出格式产生第二套命名。
 */
@Serializable
enum class PayMode { HOURLY, DAILY, MONTHLY, YEARLY }

/**
 * 薪资设置。
 *
 * @property amount 用户输入的薪资金额，单位元；含义随 [mode] 变化，折算见计划书 3.2。
 * @property dailyHours 每日工时 h，单位小时，默认 8。
 * @property holidayDays 当月假期天数 x，默认 0。
 * @property payDaysPerMonth 月计薪天数 p，默认 21.75。
 * @property decimals 金额显示小数位，0 表示自适应，手动覆盖只允许 2、3、4，见计划书 3.6。
 * @property keepScreenOn 是否保持屏幕常亮。
 * @property backgroundNotification 是否启用后台通知。
 */
@Serializable
data class SalarySettings(
    val mode: PayMode,
    val amount: Double,
    val dailyHours: Double,
    val holidayDays: Int,
    val payDaysPerMonth: Double,
    val decimals: Int,
    val keepScreenOn: Boolean,
    val backgroundNotification: Boolean,
)

/**
 * 计费分段。倍率切换时闭合旧分段并开启新分段，见计划书 3.4。
 *
 * @property startWallMs 分段开始的墙钟毫秒时间戳。
 * @property durationMs 分段时长，单位毫秒。
 * @property hourlyRate 分段创建时刻的标准时薪 H 快照，单位元每小时。
 * @property multiplier 分段倍率 m，取值 1.0、1.5、2.0、3.0。
 */
@Serializable
data class Segment(
    val startWallMs: Long,
    val durationMs: Long,
    val hourlyRate: Double,
    val multiplier: Double,
)

/**
 * 一次工作会话。
 *
 * @property id 会话标识。
 * @property dayKey 会话开始时刻的本地日期，格式 yyyy-MM-dd。
 * @property startWallMs 会话开始的墙钟毫秒时间戳。
 * @property endWallMs 会话结束的墙钟毫秒时间戳，null 表示未结束。
 * @property segments 会话内的分段列表，会话金额为各分段金额之和。
 */
@Serializable
data class WorkSession(
    val id: String,
    val dayKey: String,
    val startWallMs: Long,
    val endWallMs: Long?,
    val segments: List<Segment>,
)

/**
 * 首页当前展示哪一页，见排期计划书 5.3 与 6.1。
 *
 * 底栏仍只有三个入口，「首页」下辖两个页面，靠本枚举区分当前停在那一页。
 */
@Serializable
enum class HomeMode {
    /** 实时页，行为与 v0.1.0 完全一致。 */
    REALTIME,

    /** 排期页，按用户设定的每日工作段与系统墙钟计算。 */
    SCHEDULE,
}

/**
 * 排期配置的一段工作窗口，见排期计划书 5.3。
 *
 * 分钟数一律从当日零点起算：`startMinute` 取 0 至 1439。`endMinute` 早于 `startMinute` 表示跨到次日，
 * 取 0 至 1440，其中 1440 表示当日 24:00（依据设计文档 10.4）。
 *
 * @property startMinute 上班时刻，自当日零点起的分钟数。
 * @property endMinute 下班时刻，自当日零点起的分钟数，允许 1440。
 * @property multiplier 该段倍率，合法值见 [ScheduleRules.MULTIPLIERS]。
 */
@Serializable
data class ScheduleWindow(
    val startMinute: Int,
    val endMinute: Int,
    val multiplier: Double,
) {

    /** 是否跨到次日，即下班时刻早于上班时刻。 */
    val crossesMidnight: Boolean
        get() = endMinute < startMinute

    /**
     * 该段时长，单位分钟，按跨午夜口径计算。
     *
     * 三种情形：下班晚于上班时取差值；下班早于上班时取 1440 减上班加下班；
     * 两者相等时取 0，表示非法段，由 8.2 的保存校验拒绝。
     */
    val durationMinutes: Int
        get() = when {
            endMinute > startMinute -> endMinute - startMinute
            endMinute < startMinute -> ScheduleRules.MINUTES_PER_DAY - startMinute + endMinute
            else -> 0
        }

    /**
     * 该段结束时刻自当日零点起的分钟数。
     *
     * 跨午夜时会大于 [ScheduleRules.MINUTES_PER_DAY]，用于把一段工作窗口表达成半开区间
     * `[startMinute, endMinuteFromDayStart)`，供重叠判定使用。
     */
    val endMinuteFromDayStart: Int
        get() = startMinute + durationMinutes
}

/**
 * 排期模式的配置，见排期计划书 5.3。
 *
 * @property windows 工作日（周一至周五）的工作段列表，顺序即用户配置顺序。
 *   账本解析时按 [ScheduleRules.MAX_WINDOWS] 截断。
 * @property enabled 是否启用排期模式。
 * @property enabledFromDayKey 启用日，格式 yyyy-MM-dd。空串表示用户尚未设置，不算非法值。
 * @property weekendWindows 周末（周六、周日）的工作段列表，默认空列表。只有 [weekendEnabled]
 *   为 true 时才生效；为 true 且该列表为空时表示周末不工作，当日金额为 0。
 * @property weekendEnabled 周末是否使用单独的一套排期。默认 false，此时周末沿用 [windows]。
 *   周末是否单独设置由用户显式开启，不按日期自动判断。
 */
@Serializable
data class WorkSchedule(
    val windows: List<ScheduleWindow> = emptyList(),
    val enabled: Boolean = false,
    val enabledFromDayKey: String = "",
    val weekendWindows: List<ScheduleWindow> = emptyList(),
    val weekendEnabled: Boolean = false,
) {

    /** 工作日套的窗口总时长 W，单位分钟，等于 [windows] 各段时长之和。换算成小时的除 60 由计费层负责。 */
    val totalWindowMinutes: Int
        get() = windows.sumOf { it.durationMinutes }
}

/**
 * 排期模式某一日的记录，见排期计划书 5.3 与设计文档 9.2。
 *
 * `wires` 复用 [Segment]，因此 `RateCalculator`、`StatsAggregator` 与 `CsvExport` 不需要新口径。
 *
 * @property dayKey 该日期的本地日期键，格式 yyyy-MM-dd，同一天只有一条记录。
 * @property wires 该日已结算的分段，每段一个 [Segment]，金额由分段时薪与时长得出。
 * @property frozenUntilWallMs 排期计划书 5.3 保留的字段，默认 0。本版不为它定义任何行为，
 *   它不是「今日作废」的标记，作废标记见 [voided]。设计文档 1.3 已把该字段的用法排除在本次实现之外。
 * @property voided 当日是否被「今日作废」，见排期计划书 6.3.1 与设计文档 9.2。
 *   为 true 时该日记录保留但金额为 0，且后续结算跳过该日，次日零点由新的一天自然恢复。
 */
@Serializable
data class ScheduleDayRecord(
    val dayKey: String,
    val wires: List<Segment> = emptyList(),
    val frozenUntilWallMs: Long = 0L,
    val voided: Boolean = false,
)

/**
 * 排期配置的取值边界，集中在一处，供账本修复、保存校验与计费内核共用。
 *
 * 数值依据：段数 1 至 6 见排期计划书 6.4 第 1 项；每段至少 5 分钟见 8.2 第 3 行；
 * 段时长上限 1440 分钟与总时长上限 24 小时见 8.2 第 5 行；
 * 倍率四个合法值见计划书 3.4；`endMinute` 允许 1440 见设计文档 10.4。
 */
object ScheduleRules {

    /** 一天的总分钟数，也是 `endMinute` 允许的最大值，表示当日 24:00。 */
    const val MINUTES_PER_DAY: Int = 1440

    /** 段数上限。 */
    const val MAX_WINDOWS: Int = 6

    /** `startMinute` 允许的最大值。 */
    const val LAST_START_MINUTE: Int = 1439

    /** 单段时长下限，单位分钟。 */
    const val MIN_WINDOW_MINUTES: Int = 5

    /** 单段时长上限，单位分钟，等于 24 小时。 */
    const val MAX_WINDOW_MINUTES: Int = 1440

    /** 倍率的四个合法值，见计划书 3.4。 */
    val MULTIPLIERS: List<Double> = listOf(1.0, 1.5, 2.0, 3.0)

    /** 判断倍率是否落在四个合法值上。NaN 与 Infinity 一律视为非法。 */
    fun isAllowedMultiplier(multiplier: Double): Boolean =
        multiplier.isFinite() && MULTIPLIERS.any { it == multiplier }

    /**
     * 判断某一天是否属于周末。判据只有 [LocalDate.dayOfWeek]，即周六或周日。
     *
     * 不处理法定节假日与调休，依据排期计划书 1.4 与 2026-12-15 的主人裁决。
     */
    fun isWeekend(date: LocalDate): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    /**
     * 取某一天实际生效的时间段列表，是「某一天用哪一套时间段」的唯一判定入口。
     *
     * 四种情形：
     * 1. 工作日（周一至周五）：返回 [WorkSchedule.windows]，行为与 v0.2.0 完全一致。
     * 2. 周末且 [WorkSchedule.weekendEnabled] 为 true 且 [WorkSchedule.weekendWindows] 非空：
     *    返回 [WorkSchedule.weekendWindows]。
     * 3. 周末且 [WorkSchedule.weekendEnabled] 为 true 但 [WorkSchedule.weekendWindows] 为空：
     *    返回空列表，表示周末不工作，当日金额为 0。
     * 4. 周末且 [WorkSchedule.weekendEnabled] 为 false：返回 [WorkSchedule.windows]，沿用工作日。
     *
     * 不处理法定节假日与调休，判据只有 [isWeekend]。
     */
    fun windowsFor(schedule: WorkSchedule, date: LocalDate): List<ScheduleWindow> = when {
        !isWeekend(date) -> schedule.windows
        schedule.weekendEnabled && schedule.weekendWindows.isNotEmpty() -> schedule.weekendWindows
        schedule.weekendEnabled -> emptyList()
        else -> schedule.windows
    }
}

/**
 * 应用账本，整文件替换写入，见计划书 7.2。
 *
 * @property version 数据版本号，用于后续迁移。
 * @property settings 当前薪资设置。
 * @property sessions 全部会话。
 * @property activeSessionId 正在计时的会话标识，null 表示当前没有进行中的会话。
 * @property lastHeartbeatWallMs 最后一次心跳的墙钟毫秒时间戳，用于记录保护，见计划书第 6 章。
 * @property homeMode 首页当前展示哪一页，默认实时页，见排期计划书 5.3 与 6.1。
 * @property schedule 排期配置，默认空排期且未启用，见排期计划书 5.3。
 * @property scheduleDays 排期模式的日记录，默认空列表，见排期计划书 5.3。
 * @property multiplier 实时页上次选中的倍率，取值 1.0、1.5、2.0、3.0，默认 1.0，旧账本可直接解析。
 *   2026-12-19 主人裁决「倍率记住上次选择」：此前倍率只在引擎内存里，结束计时与进程重启后都回到 1.0。
 * @property activeSessionPaused 进行中的会话当前是否处于暂停态。默认 false，旧账本可直接解析。
 *   2026-12-20 主人裁决：暂停状态下进程被杀时，恢复对话框要区分暂停态，不把暂停期间的时长计成工时。
 *   为 false 表示会话在计时中被关闭（运行态），为 true 表示在暂停中被关闭。
 */
@Serializable
data class Ledger(
    val version: Int,
    val settings: SalarySettings,
    val sessions: List<WorkSession>,
    val activeSessionId: String?,
    val lastHeartbeatWallMs: Long,
    val homeMode: HomeMode = HomeMode.REALTIME,
    val schedule: WorkSchedule = WorkSchedule(),
    val scheduleDays: List<ScheduleDayRecord> = emptyList(),
    val multiplier: Double = 1.0,
    val activeSessionPaused: Boolean = false,
)
