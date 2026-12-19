package com.realtimesalary.domain

import android.content.Context
import com.realtimesalary.core.AndroidTimeSource
import com.realtimesalary.core.ClockGuard
import com.realtimesalary.core.ClockReading
import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.core.TimeSource
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 计时的三种状态，对应 6.1 的开始、暂停、结束三个操作面。 */
enum class TimerState {
    /** 没有进行中的会话。 */
    IDLE,

    /** 正在计时，存在一个未闭合的当前分段。 */
    RUNNING,

    /** 已暂停，当前分段已闭合，没有开放分段。 */
    PAUSED,
}

/**
 * 一次采样结果。
 *
 * 所有金额都由 [RateCalculator] 按“累计时长一次性算出”，本类不保存任何逐秒累加值，
 * 对应 3.5 的“金额由累计时长一次性算出，不做每秒累加”。
 *
 * @property dayKey 采样时刻的本地日期，yyyy-MM-dd，对应 3.8 的跨零点拆分口径。
 * @property sessionElapsedMs 本次会话已计时的总时长。
 * @property sessionAmount 本次会话金额，未舍入，显示时按 d 位四舍五入。
 * @property todayElapsedMs 今日累计工时，含已结束会话的今日部分与本次会话的今日部分。
 * @property todayAmount 今日累计金额，未舍入。
 * @property scheduleTodayElapsedMs 排期今日已计的窗口时长，毫秒。排期未启用、当日不工作或当日已清除时为 0。
 *   2026-12-19 主人裁决：实时页用于补全临时工作，排期启用时今日进度与概览卡按「排期加手动」合计算。
 * @property scheduleTodayAmount 排期今日已赚，未舍入，口径与排期首页一致（当日已有结算记录时锁定已结算部分）。
 */
data class EarningSample(
    val dayKey: String,
    val sessionElapsedMs: Long,
    val sessionAmount: Double,
    val todayElapsedMs: Long,
    val todayAmount: Double,
    val scheduleTodayElapsedMs: Long = 0L,
    val scheduleTodayAmount: Double = 0.0,
)

/**
 * 待处理的恢复信息，对应 6.2 的启动恢复流程。
 *
 * @property recordedElapsedMs 最后一次心跳时已落盘的会话时长。
 * @property suggestedEndWallMs 建议结束时间，即最后心跳时间；心跳异常时为 null，
 *   此时按 6.2 只允许“改为现在”或“丢弃”。
 * @property paused 会话被关闭时是否处于暂停态（账本 `activeSessionPaused`）。
 *   为 true 时暂停前的工作已完整落盘，恢复选项改为「继续计时」「结束本次」「丢弃本次」，
 *   不提供会把暂停时长计成工时的「改为现在」。2026-12-20 新增。
 */
data class RecoveryInfo(
    val sessionId: String,
    val dayKey: String,
    val sessionStartWallMs: Long,
    val recordedElapsedMs: Long,
    val lastHeartbeatWallMs: Long,
    val suggestedEndWallMs: Long?,
    val observedAtWallMs: Long,
    val paused: Boolean = false,
)

/**
 * 主界面状态，对应 9.3 的 `EarningUiState`。
 *
 * [rates] 为 null 表示当前设置没有通过 3.8 的校验，[settingsError] 给出原因，
 * 界面应引导用户去薪资设置页，而不是显示错误的小时薪。
 */
data class EarningUiState(
    val timerState: TimerState,
    val settings: SalarySettings,
    val rates: RateCalculator.DerivedRates?,
    val settingsError: String?,
    val multiplier: Double,
    val segments: List<Segment>,
    val sample: EarningSample,
    val recovery: RecoveryInfo?,
    val clockWarning: String?,
    val notice: String?,
    // 当日生效的每日工时 h。2026-12-19 主人裁决「实时页的每日工时跟随排期」，取值见
    // [RateCalculator.effectiveDailyHours]；默认值取账本保存的工时，供只构造状态的调用方与测试使用。
    val dailyHours: Double = settings.dailyHours,
) {
    /** 标准时薪 H，设置未通过校验时为 0。 */
    val hourlyRate: Double
        get() = rates?.hourlyRate ?: 0.0

    /** 日工资 D，设置未通过校验时为 0。 */
    val dailyWage: Double
        get() = rates?.dailyWage ?: 0.0

    /** 金额显示小数位 d，设置未通过校验时取 3.6 的下限 2。 */
    val decimals: Int
        get() = rates?.decimals ?: MoneyFormat.MIN_DECIMALS

    /** 3.5 节：每日目标金额，计算式 h × H，h 取当日生效的 [dailyHours]。 */
    val dailyTargetAmount: Double
        get() = hourlyRate * dailyHours
}

/** 一次操作的结果。失败时 [Failed.message] 可直接作为提示文案。 */
sealed interface OperationResult {
    data object Success : OperationResult
    data class Failed(val message: String) : OperationResult
}

/** 初始化结果。[load] 含账本来源与回退提示，[recovery] 非空表示需要按 6.2 弹恢复对话框。 */
data class InitializationResult(
    val load: LedgerLoad,
    val recovery: RecoveryInfo?,
)

/**
 * 计时引擎，对应计划书 3.4、3.8、6.1、6.3、7.3 与 9.3。
 *
 * 状态与数据的关系：
 * - 会话与分段是唯一事实来源，金额只在采样时由分段时长一次算出，引擎不保存逐秒累加值。
 * - 计时中的当前分段保存一个单调时钟锚点 [openAnchor]，实时时长 = 已落盘基数 + 单调差值。
 *   暂停、切倍率、结束时通过锚点一次性闭合分段并写盘。
 * - 所有写操作先构造候选账本，写入成功后 才切换内存状态，对应 6.1 第 1 条
 *   “先把会话与首个分段写入存储，写入完成才切换到计时态”。
 * - 设备重启与系统时间回拨按 3.8 处理：时长以单调时钟为准，重启时改用墙钟差值，
 *   两种情况都通过 [EarningUiState.clockWarning] 提示用户。
 */
class SessionEngine(
    private val gateway: LedgerGateway,
    private val timeSource: TimeSource = AndroidTimeSource(),
    // 传 null 表示跟随系统时区：每次使用时现取，用户跨时区后日界线随之变化。测试传固定时区。
    private val zoneId: ZoneId? = null,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {

    /** 日期换算用的时区。生产环境每次现取系统时区，不在进程启动时固定；传入固定时区只用于测试。 */
    private val zone: ZoneId
        get() = zoneId ?: ZoneId.systemDefault()

    /**
     * M4 注入点：前台服务的启动与停止回调。
     *
     * 计划书 5.4 规定“点击开始工作 → startForegroundService”“点击结束 → stopForeground”，
     * M2 只预留接口，M4 的 EarningsService 实现它并注入，不改动界面文件。
     */
    interface ForegroundServiceHooks {
        /** 会话开始计时，服务应启动前台服务。 */
        fun onTimingStarted() {}

        /** 会话暂停，通知可改为“已暂停”。 */
        fun onTimingPaused() {}

        /** 会话继续计时。 */
        fun onTimingResumed() {}

        /** 会话结束，服务应停止前台服务。 */
        fun onTimingStopped() {}
    }

    private val mutationMutex = Mutex()

    @Volatile
    private var loadedLedger: Ledger? = null

    @Volatile
    private var lastLoad: LedgerLoad? = null

    @Volatile
    private var session: WorkSession? = null

    @Volatile
    private var openAnchor: ClockReading? = null

    @Volatile
    private var openBaseDurationMs: Long = 0L

    @Volatile
    private var state: TimerState = TimerState.IDLE

    @Volatile
    private var multiplier: Double = 1.0

    @Volatile
    private var completedDaily: Map<String, RateCalculator.DailyEarning> = emptyMap()

    @Volatile
    private var clockWarning: String? = null

    @Volatile
    private var notice: String? = null

    @Volatile
    private var pendingRecovery: RecoveryInfo? = null

    @Volatile
    private var hooks: ForegroundServiceHooks? = null

    private val _uiState = MutableStateFlow(initialUiState())

    /** 主界面状态流，9.3 的唯一对外状态出口。 */
    val uiState: StateFlow<EarningUiState> = _uiState.asStateFlow()

    /** 注入 M4 的前台服务回调，传 null 取消注入。 */
    fun bindForegroundService(hooks: ForegroundServiceHooks?) {
        this.hooks = hooks
    }

    /**
     * 进程启动时调用一次：读取账本、重建进行中的会话。
     *
     * 若账本里存在未结束的会话，引擎进入 [TimerState.PAUSED] 并给出 [RecoveryInfo]，
     * 在用户做出选择前不再累计时间，对应 6.2 的恢复流程。重复调用是安全的。
     */
    suspend fun initialize(): InitializationResult = mutationMutex.withLock {
        if (state != TimerState.IDLE) {
            val current = loadedLedger
            val load = lastLoad ?: if (current != null) {
                LedgerLoad(current, LedgerSource.PRIMARY)
            } else {
                gateway.loadLedger()
            }
            return@withLock InitializationResult(load, pendingRecovery)
        }
        val load = gateway.loadLedger()
        lastLoad = load
        loadedLedger = load.ledger
        completedDaily = computeCompletedDaily(load.ledger)
        val activeId = load.ledger.activeSessionId
        val active = activeId?.let { id -> load.ledger.sessions.firstOrNull { it.id == id } }
        if (active == null) {
            session = null
            openAnchor = null
            openBaseDurationMs = 0L
            pendingRecovery = null
            // 2026-12-19 主人裁决「倍率记住上次选择」：空闲时取账本里记住的倍率，不再回到 1.0。
            multiplier = persistedMultiplier(load.ledger)
            clockWarning = null
            state = TimerState.IDLE
            refreshInternal(timeSource.read())
            return@withLock InitializationResult(load, null)
        }
        val lastSegment = active.segments.lastOrNull()
        session = active
        openAnchor = null
        openBaseDurationMs = lastSegment?.durationMs ?: 0L
        // 2026-12-20 修复（独立验收不通过项）：存在进行中的会话时同样取账本记住的倍率。
        // 此前取最后一个分段的倍率；暂停中改选倍率只写账本 `multiplier`、不产生新分段，
        // 暂停中进程被杀后重启会从最后一个分段读回旧值，违背「倍率记住上次选择」。
        multiplier = persistedMultiplier(load.ledger)
        state = TimerState.PAUSED
        val now = timeSource.read()
        val recovery = buildRecovery(
            current = active,
            lastHeartbeatWallMs = load.ledger.lastHeartbeatWallMs,
            observedWallMs = now.wallMs,
            // 2026-12-20：暂停态被关闭时恢复选项不同，标记取自账本。
            paused = load.ledger.activeSessionPaused,
        )
        pendingRecovery = recovery
        refreshInternal(now)
        InitializationResult(load, recovery)
    }

    /**
     * 开始工作。3.4 的倍率取当前选择值，6.1 的“签入即落盘”在这里落实：
     * 先把会话与首个分段写入账本，写入成功后才进入 [TimerState.RUNNING]。
     */
    suspend fun start(): OperationResult = mutationMutex.withLock {
        if (state != TimerState.IDLE || session != null) {
            return@withLock OperationResult.Failed("已有进行中的会话，不能重复开始")
        }
        if (pendingRecovery != null) {
            return@withLock OperationResult.Failed("存在未结束的会话，请先处理恢复")
        }
        val ledger = latestLedger()
        if (ledger.activeSessionId != null) {
            // 账本里还有未结束的会话，说明调用方没有先走 6.2 的恢复流程；
            // 直接开始会覆盖 activeSessionId，导致旧会话永远无法结束。
            return@withLock OperationResult.Failed("账本里存在未结束的会话，请先重新载入并处理恢复")
        }
        val now = timeSource.read()
        // 2026-12-19：新分段的时薪快照按当日生效的每日工时折算（跟随排期）。
        val validation = RateCalculator.validateForDate(ledger.settings, ledger.schedule, dateOf(now.wallMs))
        val rates = (validation as? RateCalculator.SettingsValidation.Accepted)?.rates
        if (rates == null) {
            val message = (validation as RateCalculator.SettingsValidation.Rejected).reason.message
            notice = message
            refreshInternal(now)
            return@withLock OperationResult.Failed(message)
        }
        val newSessionId = idGenerator()
        val newSession = WorkSession(
            id = newSessionId,
            dayKey = dayKeyOf(now.wallMs),
            startWallMs = now.wallMs,
            endWallMs = null,
            segments = listOf(
                Segment(
                    startWallMs = now.wallMs,
                    durationMs = 0L,
                    hourlyRate = rates.hourlyRate,
                    multiplier = multiplier,
                ),
            ),
        )
        val candidate = ledger.copy(
            sessions = ledger.sessions + newSession,
            activeSessionId = newSessionId,
            lastHeartbeatWallMs = now.wallMs,
            activeSessionPaused = false,
        )
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "开始失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = newSession
        openAnchor = now
        openBaseDurationMs = 0L
        state = TimerState.RUNNING
        clockWarning = null
        notice = outcome.message
        hooks?.onTimingStarted()
        refreshInternal(now)
        OperationResult.Success
    }

    /** 暂停：闭合当前分段并写盘，写成功后才进入 [TimerState.PAUSED]。 */
    suspend fun pause(): OperationResult = mutationMutex.withLock {
        val current = session
        if (state != TimerState.RUNNING || current == null) {
            return@withLock OperationResult.Failed("当前不在计时中，无法暂停")
        }
        val now = timeSource.read()
        val updated = current.copy(segments = closeOpenSegment(current, now))
        val ledger = latestLedger()
        // 2026-12-20：记下「暂停中被关闭」的标记，进程被杀后恢复对话框据此区分暂停态。
        val candidate = ledger.withSession(updated, now.wallMs).copy(activeSessionPaused = true)
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "暂停失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = updated
        openAnchor = null
        openBaseDurationMs = 0L
        state = TimerState.PAUSED
        notice = outcome.message
        hooks?.onTimingPaused()
        refreshInternal(now)
        OperationResult.Success
    }

    /** 继续：开启新分段，新分段的时薪取当前设置折算值，倍率取当前选择值。 */
    suspend fun resume(): OperationResult = mutationMutex.withLock {
        val current = session
        if (state != TimerState.PAUSED || current == null) {
            return@withLock OperationResult.Failed("当前不在暂停中，无法继续")
        }
        if (pendingRecovery != null) {
            return@withLock OperationResult.Failed("存在未结束的会话，请先处理恢复")
        }
        val ledger = latestLedger()
        val now = timeSource.read()
        // 2026-12-19：新分段的时薪快照按当日生效的每日工时折算（跟随排期）。
        val validation = RateCalculator.validateForDate(ledger.settings, ledger.schedule, dateOf(now.wallMs))
        val rates = (validation as? RateCalculator.SettingsValidation.Accepted)?.rates
        if (rates == null) {
            val message = (validation as RateCalculator.SettingsValidation.Rejected).reason.message
            notice = message
            refreshInternal(now)
            return@withLock OperationResult.Failed(message)
        }
        val updated = current.copy(
            segments = current.segments + Segment(
                startWallMs = now.wallMs,
                durationMs = 0L,
                hourlyRate = rates.hourlyRate,
                multiplier = multiplier,
            ),
        )
        // 2026-12-20：恢复运行，清掉暂停标记。
        val candidate = ledger.withSession(updated, now.wallMs).copy(activeSessionPaused = false)
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "继续失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = updated
        openAnchor = now
        openBaseDurationMs = 0L
        state = TimerState.RUNNING
        notice = outcome.message
        hooks?.onTimingResumed()
        refreshInternal(now)
        OperationResult.Success
    }

    /**
     * 3.4 节：切换倍率。计时中切换会闭合旧分段并开启新分段，旧时段按旧倍率结算；
     * 未计时时只记录选择值，供下一次开始或继续使用。
     *
     * 2026-12-19 主人裁决「倍率记住上次选择」：选择值写进账本 `multiplier`，结束计时、丢弃恢复会话与
     * 进程重启后都保留，不再回到 1.0。
     */
    suspend fun setMultiplier(value: Double): OperationResult = mutationMutex.withLock {
        if (value !in ALLOWED_MULTIPLIERS) {
            return@withLock OperationResult.Failed("倍率只允许 1.0、1.5、2.0、3.0")
        }
        val now = timeSource.read()
        if (multiplier == value) {
            refreshInternal(now)
            return@withLock OperationResult.Success
        }
        val current = session
        if (state == TimerState.RUNNING && current != null) {
            val ledger = latestLedger()
            // 2026-12-19：新分段的时薪快照按当日生效的每日工时折算（跟随排期）。
            val rates = (RateCalculator.validateForDate(ledger.settings, ledger.schedule, dateOf(now.wallMs))
                as? RateCalculator.SettingsValidation.Accepted)?.rates
            val hourlyRate = rates?.hourlyRate ?: current.segments.lastOrNull()?.hourlyRate ?: 0.0
            val closed = closeOpenSegment(current, now)
            val updated = current.copy(
                segments = closed + Segment(
                    startWallMs = now.wallMs,
                    durationMs = 0L,
                    hourlyRate = hourlyRate,
                    multiplier = value,
                ),
            )
            // 2026-12-19 主人裁决「倍率记住上次选择」：选择值随本次写盘一并写进账本。
            val candidate = ledger.withSession(updated, now.wallMs).copy(multiplier = value)
            val outcome = gateway.saveLedger(candidate)
            if (!outcome.saved) {
                notice = outcome.message
                refreshInternal(now)
                return@withLock OperationResult.Failed(
                    "切换倍率失败，账本未写入：${outcome.message ?: "未知原因"}",
                )
            }
            loadedLedger = candidate
            session = updated
            openAnchor = now
            openBaseDurationMs = 0L
            multiplier = value
            notice = "已切换为 ${multiplierLabel(value)} 倍"
            refreshInternal(now)
        } else {
            // 未计时（含暂停）时记下选择值，并写进账本记住：2026-12-19 主人裁决「倍率记住上次选择」，
            // 此前倍率只在内存里，结束计时与进程重启后都回到 1.0。
            val ledger = latestLedger()
            val candidate = ledger.copy(multiplier = value)
            val outcome = gateway.saveLedger(candidate)
            if (!outcome.saved) {
                notice = outcome.message
                refreshInternal(now)
                return@withLock OperationResult.Failed(
                    "切换倍率失败，账本未写入：${outcome.message ?: "未知原因"}",
                )
            }
            loadedLedger = candidate
            multiplier = value
            notice = "已切换为 ${multiplierLabel(value)} 倍"
            refreshInternal(now)
        }
        OperationResult.Success
    }

    /**
     * 结束：闭合当前分段并写入结束时间与最后心跳时间，清空进行中的会话标记。
     * 结束时间不早于会话开始时间，避免墙钟被回拨时写出负区间记录。
     */
    suspend fun stop(): OperationResult = mutationMutex.withLock {
        val current = session
        if (current == null || state == TimerState.IDLE) {
            return@withLock OperationResult.Failed("当前没有进行中的会话")
        }
        val now = timeSource.read()
        val segments = if (state == TimerState.RUNNING) {
            closeOpenSegment(current, now)
        } else {
            current.segments
        }
        val endWallMs = now.wallMs.coerceAtLeast(current.startWallMs)
        val ended = current.copy(endWallMs = endWallMs, segments = segments)
        val ledger = latestLedger()
        val candidate = ledger.copy(
            sessions = ledger.sessions.map { if (it.id == ended.id) ended else it },
            activeSessionId = null,
            lastHeartbeatWallMs = endWallMs,
            activeSessionPaused = false,
        )
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "结束失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = null
        openAnchor = null
        openBaseDurationMs = 0L
        state = TimerState.IDLE
        pendingRecovery = null
        clockWarning = null
        completedDaily = computeCompletedDaily(candidate)
        notice = outcome.message
        hooks?.onTimingStopped()
        refreshInternal(now)
        OperationResult.Success
    }

    /**
     * 6.1 第 2 条与 7.3 的“每 30 秒写回当前分段时长与最后心跳时间”。
     *
     * 只更新当前分段的已落盘时长与心跳时间，不闭合分段，也不改变单调锚点；
     * 调用方（M6）负责每 30 秒调用一次。
     */
    suspend fun writeHeartbeat(): OperationResult = mutationMutex.withLock {
        val current = session
        if (state != TimerState.RUNNING || current == null) {
            return@withLock OperationResult.Failed("当前不在计时中，无法写入心跳")
        }
        val anchor = openAnchor ?: return@withLock OperationResult.Failed("当前分段缺少单调时钟锚点")
        val ledger = latestLedger()
        val now = timeSource.read()
        val duration = ClockGuard.durationSince(anchor, now)
        clockWarning = duration.warning
        val last = current.segments.lastOrNull()
            ?: return@withLock OperationResult.Failed("当前会话没有分段")
        val liveDurationMs = openBaseDurationMs + duration.durationMs
        val updated = current.copy(
            segments = current.segments.dropLast(1) + last.copy(durationMs = liveDurationMs),
        )
        val candidate = ledger.withSession(updated, now.wallMs).copy(activeSessionPaused = false)
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "心跳写入失败：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = updated
        // 心跳成功时不抹掉尚未显示的提示：写盘成功时 outcome.message 为 null，
        // 直接赋值会把「已切换为 1.5 倍」这类提示在显示前清掉（2026-12-19 修复）。
        outcome.message?.let { notice = it }
        refreshInternal(now)
        OperationResult.Success
    }

    /** 6.2 的“按建议时间结算”：结束时间取最后心跳时间。 */
    suspend fun resolveRecoveryAtSuggested(): OperationResult = finishRecovery(useSuggestedEnd = true)

    /** 6.2 的“改为现在”：按当前时间结算，心跳有效时把最后心跳到当前时间计入会话。 */
    suspend fun resolveRecoveryAtNow(): OperationResult = finishRecovery(useSuggestedEnd = false)

    /**
     * 暂停态恢复之一的「继续计时」，2026-12-20 新增。
     *
     * 暂停时的工作已完整落盘，这里清除恢复标记并从现在开启一个新分段（时薪按当前设置折算，
     * 倍率取当前选择），暂停期间不计入工时。只适用于暂停态被关闭的会话。
     */
    suspend fun resumeRecoveredPausedSession(): OperationResult = mutationMutex.withLock {
        val recovery = pendingRecovery
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        if (!recovery.paused) {
            return@withLock OperationResult.Failed("本次恢复不是暂停状态，请选择结束时间或丢弃")
        }
        val current = session
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        val ledger = latestLedger()
        val now = timeSource.read()
        // 2026-12-19：新分段的时薪快照按当日生效的每日工时折算（跟随排期）。
        val validation = RateCalculator.validateForDate(ledger.settings, ledger.schedule, dateOf(now.wallMs))
        val rates = (validation as? RateCalculator.SettingsValidation.Accepted)?.rates
        if (rates == null) {
            val message = (validation as RateCalculator.SettingsValidation.Rejected).reason.message
            notice = message
            refreshInternal(now)
            return@withLock OperationResult.Failed(message)
        }
        val updated = current.copy(
            segments = current.segments + Segment(
                startWallMs = now.wallMs,
                durationMs = 0L,
                hourlyRate = rates.hourlyRate,
                multiplier = multiplier,
            ),
        )
        val candidate = ledger.withSession(updated, now.wallMs).copy(activeSessionPaused = false)
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "继续失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = updated
        openAnchor = now
        openBaseDurationMs = 0L
        pendingRecovery = null
        state = TimerState.RUNNING
        clockWarning = null
        notice = outcome.message
        hooks?.onTimingResumed()
        refreshInternal(now)
        OperationResult.Success
    }

    /**
     * 暂停态恢复之一的「结束本次」，2026-12-20 新增。
     *
     * 不补任何时长：结束时间取最后一个分段的结束时刻（即暂停时刻），已记录的工时报留着，
     * 暂停期间不计入。只适用于暂停态被关闭的会话。
     */
    suspend fun endRecoveredPausedSession(): OperationResult = mutationMutex.withLock {
        val recovery = pendingRecovery
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        if (!recovery.paused) {
            return@withLock OperationResult.Failed("本次恢复不是暂停状态，请选择结束时间或丢弃")
        }
        val current = session
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        val ledger = latestLedger()
        val now = timeSource.read()
        val lastSegmentEnd = current.segments.maxOfOrNull { it.startWallMs + it.durationMs } ?: current.startWallMs
        val endWallMs = lastSegmentEnd.coerceAtLeast(current.startWallMs)
        val ended = current.copy(endWallMs = endWallMs)
        val candidate = ledger.copy(
            sessions = ledger.sessions.map { if (it.id == ended.id) ended else it },
            activeSessionId = null,
            lastHeartbeatWallMs = endWallMs,
            activeSessionPaused = false,
        )
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "结束失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = null
        openAnchor = null
        openBaseDurationMs = 0L
        pendingRecovery = null
        state = TimerState.IDLE
        clockWarning = null
        completedDaily = computeCompletedDaily(candidate)
        notice = outcome.message
        refreshInternal(now)
        OperationResult.Success
    }

    /** 6.2 的“丢弃本次”：删除该会话。 */
    suspend fun discardRecoveredSession(): OperationResult = mutationMutex.withLock {
        val recovery = pendingRecovery
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        val ledger = latestLedger()
        val now = timeSource.read()
        val candidate = ledger.copy(
            sessions = ledger.sessions.filterNot { it.id == recovery.sessionId },
            activeSessionId = null,
            lastHeartbeatWallMs = now.wallMs,
            activeSessionPaused = false,
        )
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "丢弃失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = null
        openAnchor = null
        openBaseDurationMs = 0L
        pendingRecovery = null
        state = TimerState.IDLE
        clockWarning = null
        completedDaily = computeCompletedDaily(candidate)
        notice = outcome.message
        refreshInternal(now)
        OperationResult.Success
    }

    /**
     * 清除指定日期的当天数据，对应计划书第 16 节 2026-12-19 第 4 条。
     *
     * 与开始、暂停、继续、结束共用同一把锁，因此不会打断进行中的计时，也不会被随后的心跳写回覆盖。
     * 写入以仓储里的最新账本为底，只把内存里的进行中会话覆盖回去，与 [latestLedger] 同一原则。
     * 所选日期落在仍在记录的范围内时拒绝，账本不动，界面据此改弹「终止并清除」的警告。
     */
    suspend fun clearDays(days: Set<LocalDate>): DayClearOutcome = mutationMutex.withLock {
        if (days.isEmpty()) return@withLock DayClearOutcome.Failed("未选择日期")
        val now = timeSource.read()
        val base = latestLedger()
        when (val result = DayDataCleaner.clearDays(base, days, dateOf(now.wallMs), zone)) {
            is DayDataCleaner.Result.Blocked -> {
                refreshInternal(now)
                DayClearOutcome.Failed("所选日期里有仍在记录的日期，请先结束计时")
            }

            is DayDataCleaner.Result.Cleared -> {
                val outcome = gateway.saveLedger(result.ledger)
                if (!outcome.saved) {
                    refreshInternal(now)
                    DayClearOutcome.Failed("清除失败，账本未写入：${outcome.message ?: "未知原因"}")
                } else {
                    loadedLedger = result.ledger
                    completedDaily = computeCompletedDaily(result.ledger)
                    refreshInternal(now)
                    DayClearOutcome.Cleared(result.dayKeys)
                }
            }
        }
    }

    /**
     * 排期的跨日结算与启动补结算，对应设计文档 4.2 的 S-1 与 S-4。
     *
     * 把启用日之后、昨日之前缺的每一天按配置补成日记录，等价于把前一日结算到 24:00 并补齐中间日期。
     * 没有缺失的日期时不写盘。写盘中途失败即停，已写入的部分保留，下一次触发继续（S-5），
     * 失败原因送进首页提示区。界面在启动与采样日期变化时各调用一次，排期前台服务在服务重建与
     * 跨日时也调用，入口不同、函数同一个，幂等。
     *
     * 与计时写盘共用同一把锁：写入以仓储里的最新账本为底，不碰内存里的进行中会话。
     */
    suspend fun settleScheduleDays(): ScheduleMaterializer.BackfillResult = mutationMutex.withLock {
        val now = timeSource.read()
        val settings = gateway.loadLedger().ledger.settings
        val result = ScheduleMaterializer.backfillAndSave(gateway, dateOf(now.wallMs), settings, zone)
        if (result.settledDayKeys.isNotEmpty() || result.failedDayKey != null) {
            latestLedger()
            if (result.failedDayKey != null) {
                notice = "排期结算失败：${result.message ?: "未知原因"}"
            }
            refreshInternal(now)
        }
        result
    }

    /**
     * 在引擎的写锁内执行一次外部写账本，返回 [block] 的结果。
     *
     * 切换首页、保存薪资设置、保存排期、排期结算都绕过引擎直接写仓储。若与引擎的写盘交错，
     * 后写的一方会覆盖先写的一方，因此外部写入一律经本方法与计时写盘串行。
     * [block] 执行完后引擎按 [latestLedger] 重新同步视图，内存里的账本不会滞后于仓储。
     *
     * [block] 内不得再调用引擎的写操作（开始、暂停、结束、清除等），那些操作要拿同一把非重入锁。
     */
    suspend fun <T> writeLedger(block: suspend (LedgerGateway) -> T): T = mutationMutex.withLock {
        val result = block(gateway)
        latestLedger()
        refreshInternal(timeSource.read())
        result
    }

    /** 把一条提示送进首页提示区，供自动结算失败这类没有界面的路径使用（设计文档 4.2 的 S-5：提示原因）。 */
    fun postNotice(message: String) {
        notice = message
        _uiState.value = _uiState.value.copy(notice = message)
    }

    /** 按当前时刻重算并返回主界面状态，供 UI 与前台服务每秒调用。 */
    fun tick(): EarningUiState = refreshAt(timeSource.read())

    /**
     * 按给定时刻重算主界面状态，对应 9.3 的“回到前台立即按真实时钟重算一次”。
     * 该函数是纯重算，不读写存储，可以在任意线程调用。
     */
    fun refreshAt(reading: ClockReading): EarningUiState {
        val anchor = openAnchor
        if (state == TimerState.RUNNING && anchor != null) {
            clockWarning = ClockGuard.durationSince(anchor, reading).warning
        }
        refreshInternal(reading)
        return _uiState.value
    }

    /**
     * 按给定时刻采样金额，对应 3.5 的“金额由累计时长一次性算出”。
     *
     * 该函数不修改引擎状态，也不读写存储，前台服务更新通知、界面刷新金额都用它。
     */
    fun sampleAt(reading: ClockReading): EarningSample = buildSample(liveSegments(reading), reading)

    /** 当前双钟读数，供调用方自行采样或计算展示时长。 */
    fun currentReading(): ClockReading = timeSource.read()

    /** 取出并清除一次提示文案，界面用它在显示 2 秒轻提示后清空。 */
    fun consumeNotice(): String? {
        val pending = notice ?: return null
        notice = null
        _uiState.value = _uiState.value.copy(notice = null)
        return pending
    }

    private suspend fun finishRecovery(useSuggestedEnd: Boolean): OperationResult = mutationMutex.withLock {
        val recovery = pendingRecovery
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        // 2026-12-20：暂停态被关闭的会话不走「按建议时间结算」与「改为现在」，
        // 否则会把暂停期间计成工时；只接受继续计时或结束本次。
        if (recovery.paused) {
            return@withLock OperationResult.Failed("会话处于暂停状态，请选择继续计时、结束本次或丢弃")
        }
        val current = session
            ?: return@withLock OperationResult.Failed("没有待处理的恢复会话")
        val ledger = latestLedger()
        val now = timeSource.read()
        val endWallMs: Long
        val extendToEnd: Boolean
        if (useSuggestedEnd) {
            val suggested = recovery.suggestedEndWallMs
                ?: return@withLock OperationResult.Failed(
                    "最后心跳时间异常，只能改为当前时间或丢弃本次记录",
                )
            endWallMs = suggested
            extendToEnd = true
        } else {
            endWallMs = now.wallMs
            // 心跳有效时把“最后心跳 → 当前时间”计入会话；心跳异常时只改结束时间，
            // 不把无法确认的时间段计入时长，对应 UT-12。
            extendToEnd = recovery.suggestedEndWallMs != null
        }
        val extraMs = if (extendToEnd) {
            (endWallMs - recovery.lastHeartbeatWallMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val safeEndWallMs = endWallMs.coerceAtLeast(current.startWallMs)
        val ended = current.copy(
            endWallMs = safeEndWallMs,
            segments = extendLastSegment(current.segments, extraMs),
        )
        val candidate = ledger.copy(
            sessions = ledger.sessions.map { if (it.id == ended.id) ended else it },
            activeSessionId = null,
            lastHeartbeatWallMs = safeEndWallMs,
            activeSessionPaused = false,
        )
        val outcome = gateway.saveLedger(candidate)
        if (!outcome.saved) {
            notice = outcome.message
            refreshInternal(now)
            return@withLock OperationResult.Failed(
                "结算失败，账本未写入：${outcome.message ?: "未知原因"}",
            )
        }
        loadedLedger = candidate
        session = null
        openAnchor = null
        openBaseDurationMs = 0L
        pendingRecovery = null
        state = TimerState.IDLE
        clockWarning = null
        completedDaily = computeCompletedDaily(candidate)
        notice = outcome.message
        refreshInternal(now)
        OperationResult.Success
    }

    /**
     * 取写账本前的最新视图：以仓储里的最新账本为底，只把内存里的进行中会话覆盖回去。
     *
     * 2026-12-19 修复（计划书第 16 节第 6 条，主人批准）：此前以引擎内存里的整份账本为底、只合并薪资设置，
     * 而切换首页、保存排期、排期结算都绕过引擎直接写仓储，之后引擎一旦写盘就会把旧的首页模式、
     * 排期配置与日记录写回去。进行中会话仍以内存为准：它的开放分段只由引擎推进，仓储里可能被别处改动。
     * 薪资设置自然取自仓储，设置页保存后立即生效的要求不变。
     */
    private suspend fun latestLedger(): Ledger {
        val load = gateway.loadLedger()
        lastLoad = load
        val inMemory = session
        val merged = if (inMemory == null) {
            load.ledger
        } else {
            val stored = load.ledger.sessions
            val sessions = if (stored.any { it.id == inMemory.id }) {
                stored.map { if (it.id == inMemory.id) inMemory else it }
            } else {
                stored + inMemory
            }
            load.ledger.copy(sessions = sessions)
        }
        loadedLedger = merged
        completedDaily = computeCompletedDaily(merged)
        return merged
    }

    private fun Ledger.withSession(updated: WorkSession, heartbeatWallMs: Long): Ledger = copy(
        sessions = sessions.map { if (it.id == updated.id) updated else it },
        lastHeartbeatWallMs = heartbeatWallMs,
    )

    /**
     * 闭合当前开放分段：时长 = 已落盘基数 + 从锚点到此刻的结算时长。
     * 结算按 3.8 优先单调时钟，设备重启时改用墙钟差值，提示写入 [clockWarning]。
     */
    private fun closeOpenSegment(current: WorkSession, reading: ClockReading): List<Segment> {
        val anchor = openAnchor ?: return current.segments
        val last = current.segments.lastOrNull() ?: return current.segments
        val duration = ClockGuard.durationSince(anchor, reading)
        clockWarning = duration.warning
        return current.segments.dropLast(1) + last.copy(
            durationMs = openBaseDurationMs + duration.durationMs,
        )
    }

    /**
     * 当前时刻的分段列表；计时中时最后一个分段的时长按锚点实时算出，其余分段取已落盘值。
     * 该函数只读，不改变引擎状态。
     */
    private fun liveSegments(reading: ClockReading): List<Segment> {
        val current = session ?: return emptyList()
        val anchor = openAnchor ?: return current.segments
        val last = current.segments.lastOrNull() ?: return current.segments
        val duration = ClockGuard.durationSince(anchor, reading)
        return current.segments.dropLast(1) + last.copy(
            durationMs = openBaseDurationMs + duration.durationMs,
        )
    }

    private fun buildSample(segments: List<Segment>, reading: ClockReading): EarningSample {
        val dayKey = dayKeyOf(reading.wallMs)
        val perDay = RateCalculator.splitByDay(segments, zone)
        val sessionToday = perDay.firstOrNull { it.dayKey == dayKey }
        val completedToday = completedDaily[dayKey]
        return EarningSample(
            dayKey = dayKey,
            sessionElapsedMs = segments.sumOf { it.durationMs },
            sessionAmount = RateCalculator.sessionAmount(segments),
            todayElapsedMs = (completedToday?.durationMs ?: 0L) + (sessionToday?.durationMs ?: 0L),
            todayAmount = (completedToday?.amount ?: 0.0) + (sessionToday?.amount ?: 0.0),
        )
    }

    private fun refreshInternal(reading: ClockReading) {
        val ledger = loadedLedger ?: SalaryDefaults.ledger
        val segments = liveSegments(reading)
        // 2026-12-19：按采样时刻所在自然日生效的每日工时折算（跟随排期）。
        val today = dateOf(reading.wallMs)
        val validation = RateCalculator.validateForDate(ledger.settings, ledger.schedule, today)
        _uiState.value = EarningUiState(
            timerState = state,
            settings = ledger.settings,
            rates = (validation as? RateCalculator.SettingsValidation.Accepted)?.rates,
            settingsError = (validation as? RateCalculator.SettingsValidation.Rejected)?.reason?.message,
            multiplier = multiplier,
            segments = segments,
            sample = buildSample(segments, reading).let { sample ->
                val (scheduleAmount, scheduleElapsedMs) = schedulePartToday(ledger, reading.wallMs)
                sample.copy(scheduleTodayAmount = scheduleAmount, scheduleTodayElapsedMs = scheduleElapsedMs)
            },
            recovery = pendingRecovery,
            clockWarning = clockWarning,
            notice = notice,
            dailyHours = RateCalculator.effectiveDailyHours(ledger.settings, ledger.schedule, today),
        )
    }

    private fun initialUiState(): EarningUiState {
        val reading = timeSource.read()
        val settings = SalaryDefaults.settings
        val validation = RateCalculator.validate(settings)
        return EarningUiState(
            timerState = TimerState.IDLE,
            settings = settings,
            rates = (validation as? RateCalculator.SettingsValidation.Accepted)?.rates,
            settingsError = (validation as? RateCalculator.SettingsValidation.Rejected)?.reason?.message,
            multiplier = 1.0,
            segments = emptyList(),
            sample = EarningSample(
                dayKey = dayKeyOf(reading.wallMs),
                sessionElapsedMs = 0L,
                sessionAmount = 0.0,
                todayElapsedMs = 0L,
                todayAmount = 0.0,
            ),
            recovery = null,
            clockWarning = null,
            notice = null,
        )
    }

    private fun computeCompletedDaily(ledger: Ledger): Map<String, RateCalculator.DailyEarning> {
        val totals = LinkedHashMap<String, RateCalculator.DailyEarning>()
        for (workSession in ledger.sessions) {
            if (workSession.id == ledger.activeSessionId) continue
            if (workSession.endWallMs == null) continue
            for (day in RateCalculator.splitByDay(workSession.segments, zone)) {
                val existing = totals[day.dayKey]
                totals[day.dayKey] = if (existing == null) {
                    day
                } else {
                    RateCalculator.DailyEarning(
                        dayKey = day.dayKey,
                        durationMs = existing.durationMs + day.durationMs,
                        amount = existing.amount + day.amount,
                    )
                }
            }
        }
        return totals
    }

    private fun buildRecovery(
        current: WorkSession,
        lastHeartbeatWallMs: Long,
        observedWallMs: Long,
        paused: Boolean,
    ): RecoveryInfo {
        val heartbeatValid = lastHeartbeatWallMs > 0L &&
            lastHeartbeatWallMs <= observedWallMs &&
            observedWallMs - lastHeartbeatWallMs <= RECOVERY_WINDOW_MS
        return RecoveryInfo(
            sessionId = current.id,
            dayKey = current.dayKey,
            sessionStartWallMs = current.startWallMs,
            recordedElapsedMs = current.segments.sumOf { it.durationMs },
            lastHeartbeatWallMs = lastHeartbeatWallMs,
            suggestedEndWallMs = if (heartbeatValid) lastHeartbeatWallMs else null,
            observedAtWallMs = observedWallMs,
            paused = paused,
        )
    }

    private fun extendLastSegment(segments: List<Segment>, extraMs: Long): List<Segment> {
        if (extraMs <= 0L || segments.isEmpty()) return segments
        val last = segments.last()
        return segments.dropLast(1) + last.copy(durationMs = last.durationMs + extraMs)
    }

    private fun dayKeyOf(wallMs: Long): String =
        Instant.ofEpochMilli(wallMs).atZone(zone).toLocalDate().toString()

    /** 墙钟毫秒所在的本地日期，供按日折算每日工时使用。 */
    private fun dateOf(wallMs: Long): LocalDate =
        Instant.ofEpochMilli(wallMs).atZone(zone).toLocalDate()

    /** 账本里记住的倍率；取值不在四个合法值里（旧账本或损坏数据）时回到 1.0。 */
    private fun persistedMultiplier(ledger: Ledger): Double =
        ledger.multiplier.takeIf { it in ALLOWED_MULTIPLIERS } ?: 1.0

    /**
     * 排期今日已赚与已计窗口时长，口径与排期首页一致，供实时页按「排期加手动」合计。
     * 排期未启用、当日不工作（算不出排期时薪）或当日已清除时返回 0。
     * 当日已有结算记录时，已结算部分锁定，边界之后按当前配置实时计算。
     */
    private fun schedulePartToday(ledger: Ledger, nowWallMs: Long): Pair<Double, Long> {
        val display = ScheduleMaterializer.todayDisplayBilling(ledger, nowWallMs, zone) ?: return 0.0 to 0L
        return display.amount to display.elapsedWindowSeconds * 1_000L
    }

    companion object {

        /** 3.4 节：倍率的全部合法取值，默认 1.0。 */
        val ALLOWED_MULTIPLIERS: List<Double> = listOf(1.0, 1.5, 2.0, 3.0)

        /** 6.2 节：最后心跳时间超过 24 小时视为异常。 */
        const val RECOVERY_WINDOW_MS: Long = 24L * 60L * 60L * 1000L

        /** 4.2 节轻提示里的倍率文本，例如 1.5。 */
        fun multiplierLabel(value: Double): String = String.format(Locale.CHINA, "%.1f", value)
    }
}

/**
 * 会话控制入口，供 M3 界面与 M4 前台服务共用，对应 9.3 的“SessionEngine 为单例”。
 *
 * 本类不包含任何计时逻辑，只做三件事：暴露 [uiState] 与 [ledger] 两个状态流、
 * 转发引擎操作、提供 M4 的前台服务回调注入点。M2 阶段不实现回调，M4 在服务里实现
 * [SessionEngine.ForegroundServiceHooks] 后调用 [bindForegroundService] 注入。
 */
class SessionController internal constructor(
    private val repository: SalaryRepository,
    private val engine: SessionEngine,
) {

    /** 主界面状态流。 */
    val uiState: StateFlow<EarningUiState> = engine.uiState

    /** 账本状态流，统计页与今日记录使用。 */
    val ledger: StateFlow<Ledger?> = repository.ledger

    /** M4 注入点：绑定前台服务回调，传 null 取消绑定。 */
    fun bindForegroundService(hooks: SessionEngine.ForegroundServiceHooks?) {
        engine.bindForegroundService(hooks)
    }

    suspend fun initialize(): InitializationResult = engine.initialize()

    suspend fun start(): OperationResult = engine.start()

    suspend fun pause(): OperationResult = engine.pause()

    suspend fun resume(): OperationResult = engine.resume()

    suspend fun stop(): OperationResult = engine.stop()

    suspend fun setMultiplier(value: Double): OperationResult = engine.setMultiplier(value)

    suspend fun writeHeartbeat(): OperationResult = engine.writeHeartbeat()

    suspend fun resolveRecoveryAtSuggested(): OperationResult = engine.resolveRecoveryAtSuggested()

    suspend fun resolveRecoveryAtNow(): OperationResult = engine.resolveRecoveryAtNow()

    /** 暂停态恢复的「继续计时」，见 [SessionEngine.resumeRecoveredPausedSession]。 */
    suspend fun resumeRecoveredPausedSession(): OperationResult = engine.resumeRecoveredPausedSession()

    /** 暂停态恢复的「结束本次」，见 [SessionEngine.endRecoveredPausedSession]。 */
    suspend fun endRecoveredPausedSession(): OperationResult = engine.endRecoveredPausedSession()

    suspend fun discardRecoveredSession(): OperationResult = engine.discardRecoveredSession()

    suspend fun clearDays(days: Set<LocalDate>): DayClearOutcome = engine.clearDays(days)

    /** 排期的跨日结算与启动补结算，见 [SessionEngine.settleScheduleDays]。 */
    suspend fun settleScheduleDays(): ScheduleMaterializer.BackfillResult = engine.settleScheduleDays()

    /** 在引擎的写锁内执行一次外部写账本，见 [SessionEngine.writeLedger]。 */
    suspend fun <T> writeLedger(block: suspend (LedgerGateway) -> T): T = engine.writeLedger(block)

    /** 把一条提示送进首页提示区，见 [SessionEngine.postNotice]。 */
    fun postNotice(message: String) = engine.postNotice(message)

    fun tick(): EarningUiState = engine.tick()

    fun sampleAt(reading: ClockReading): EarningSample = engine.sampleAt(reading)

    fun consumeNotice(): String? = engine.consumeNotice()

    companion object {

        @Volatile
        private var instance: SessionController? = null

        /** 生产环境入口，整个进程只创建一个实例。 */
        fun getInstance(context: Context): SessionController =
            instance ?: synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }

        private fun build(context: Context): SessionController {
            val repository = SalaryRepository.getInstance(context)
            return SessionController(repository, SessionEngine(repository))
        }
    }
}
