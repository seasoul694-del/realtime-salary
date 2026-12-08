package com.realtimesalary.data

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
 * 应用账本，整文件替换写入，见计划书 7.2。
 *
 * @property version 数据版本号，用于后续迁移。
 * @property settings 当前薪资设置。
 * @property sessions 全部会话。
 * @property activeSessionId 正在计时的会话标识，null 表示当前没有进行中的会话。
 * @property lastHeartbeatWallMs 最后一次心跳的墙钟毫秒时间戳，用于记录保护，见计划书第 6 章。
 */
@Serializable
data class Ledger(
    val version: Int,
    val settings: SalarySettings,
    val sessions: List<WorkSession>,
    val activeSessionId: String?,
    val lastHeartbeatWallMs: Long,
)
