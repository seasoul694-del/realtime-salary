package com.realtimesalary.ui

import android.content.Context
import com.realtimesalary.core.DebugMetricsRecord
import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.InitializationResult
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.DayClearOutcome
import com.realtimesalary.domain.TimerState
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.ui.settings.CsvExport
import com.realtimesalary.ui.settings.CsvShare
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * 主界面结构状态：只包含每秒不变的部分，供整屏布局订阅。
 *
 * 每秒变化的时间、金额、进度等数值由各个叶子可组合项单独订阅 [AppState.engineState]，
 * 对应 9.3“金额文本订阅粒度控制在单个可组合项内，避免整屏重组”。
 */
data class HomeStructure(
    val timerState: TimerState,
    val multiplier: Double,
    val dayKey: String,
    val notice: String?,
    val clockWarning: String?,
    val settingsError: String?,
    val hasRecovery: Boolean,
) {
    /** 当天日期，用于 4.2 第 1 项的日期星期与第 9 项的今日记录筛选。 */
    val today: LocalDate
        get() = runCatching { LocalDate.parse(dayKey) }.getOrElse { LocalDate.now() }

    companion object {
        fun from(state: EarningUiState): HomeStructure = HomeStructure(
            timerState = state.timerState,
            multiplier = state.multiplier,
            dayKey = state.sample.dayKey,
            notice = state.notice,
            clockWarning = state.clockWarning,
            settingsError = state.settingsError,
            hasRecovery = state.recovery != null,
        )
    }
}

/**
 * M3 的界面状态持有者，对应 9.3 的“ViewModel 订阅该流并转换为主界面状态”。
 *
 * 本类不使用 androidx.lifecycle.ViewModel，原因是 9.4 的依赖清单虽列有
 * lifecycle-viewmodel-compose，但 M0 到 M2 的构建脚本没有引入它，而 M3 的写域只允许改
 * app/build.gradle.kts 的 debug applicationIdSubffix。状态持有者的职责与 ViewModel 相同：
 * 它订阅 [SessionController]，把引擎状态转换成界面状态，并转发所有写操作。
 *
 * 计时引擎与仓储来自 [SessionController.getInstance]，本类不构造 [com.realtimesalary.domain.SessionEngine]；
 * 设置保存与数据清除在 [SessionController] 上尚未暴露入口，因此通过同一进程内的
 * [SalaryRepository.getInstance] 完成，二者共用同一个 DataStore 实例。
 */
class AppState(
    val controller: SessionController,
    private val repository: SalaryRepository,
    val resumed: StateFlow<Boolean>,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _wallClock = MutableStateFlow(System.currentTimeMillis())

    /**
     * 当前墙钟毫秒，每秒由 `RealTimeSalaryApp` 既有的 RESUMED 循环推进一次。
     *
     * 排期页的金额只依赖墙钟与排期配置两个已知量，因此它需要的是一个每秒可见的墙钟，
     * 而不是实时模式的会话时长。这里复用同一个循环，不新增第二个循环，
     * 依据设计文档 6.2 第 3 条「复用 ui/RealTimeSalaryApp.kt 的既有 RESUMED 循环」。
     *
     * 实时页不订阅本流，因此本流每秒发出新值不会让实时页多一次重组。
     */
    val wallClock: StateFlow<Long> = _wallClock.asStateFlow()

    /** 由根组合的每秒循环调用，刷新墙钟。 */
    fun tickWallClock(nowWallMs: Long = System.currentTimeMillis()) {
        _wallClock.value = nowWallMs
    }

    /** 引擎状态流，每秒刷新，由各叶子可组合项单独订阅。 */
    val engineState: StateFlow<EarningUiState> = controller.uiState

    /** 账本状态流，今日记录、导出与清除数据使用。 */
    val ledger: StateFlow<Ledger?> = controller.ledger

    /** 当前薪资设置，优先取账本里的完整设置对象。 */
    val settings: StateFlow<SalarySettings> = controller.ledger
        .map { it?.settings ?: SalaryDefaults.settings }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = controller.ledger.value?.settings ?: SalaryDefaults.settings,
        )

    /** 结构状态流，只在计时状态、倍率、提示等变化时发出新值。 */
    val structure: StateFlow<HomeStructure> = engineState
        .map { HomeStructure.from(it) }
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = HomeStructure.from(engineState.value),
        )

    /** 进程启动时调用一次，对应 M2 交付的 initialize。 */
    suspend fun initialize(): InitializationResult = controller.initialize()

    suspend fun start(): OperationResult = controller.start()

    suspend fun pause(): OperationResult = controller.pause()

    suspend fun resume(): OperationResult = controller.resume()

    suspend fun stop(): OperationResult = controller.stop()

    suspend fun setMultiplier(value: Double): OperationResult = controller.setMultiplier(value)

    /**
     * 清除指定日期的当天数据。走引擎的写操作，与计时共用同一把锁；
     * 清除规则见 [com.realtimesalary.domain.DayDataCleaner]，对应计划书第 16 节 2026-12-19 第 4 条。
     */
    suspend fun clearDays(days: Set<LocalDate>): DayClearOutcome = controller.clearDays(days)

    /**
     * 切换首页当前页并持久化到账本 `homeMode`。
     *
     * 顺序是「先写盘，成功后才更新界面」，依据排期计划书 6.1 第 4 行、8.4 表第 4 行与
     * 设计文档 5.2 已确认的口径：写盘失败则停留原页并提示原因。
     *
     * 本方法只写 `homeMode` 一个字段，其余字段整份沿用当前账本，因此不产生任何计数数据变更，
     * 符合设计文档 5.5 第 2 条「锁定期间不得修改任何计数数据」。
     * 写入经 [writeLedger] 与引擎的计时写盘串行，读到的也是锁内的最新账本。
     */
    suspend fun saveHomeMode(mode: HomeMode): SaveOutcome = writeLedger {
        val current = repository.loadLedger().ledger
        if (current.homeMode == mode) SaveOutcome(true) else repository.saveLedger(current.copy(homeMode = mode))
    }

    /** 取出一次提示文案，用于 4.2 第 10 项的 2 秒轻提示。 */
    fun consumeNotice(): String? = controller.consumeNotice()

    /**
     * 保存薪资设置：写完整设置对象，写完让引擎重新同步账本视图。
     *
     * 2026-12-19 接线 S-3（设计文档 4.2、4.5 样例三）：排期启用时，先用修改前的薪资把当日结算到修改时刻，
     * 再写入新设置，合并成一次写盘。修改时刻之前的排期金额按旧口径落定，之后按新口径继续。
     * 新设置不影响金额折算时不结算。写入经 [writeLedger] 与计时写盘串行。
     *
     * 引擎在计时中时内存里有进行中的会话，进行中会话的金额按 3.5 使用分段创建时刻的时薪快照，
     * 符合“分段携带时薪快照”的设计；首页显示的标准时薪与日目标直接由 [settings] 流折算，改动即时可见。
     */
    suspend fun saveSettings(settings: SalarySettings): SaveOutcome = writeLedger {
        ScheduleMaterializer.saveSettingsAndSettle(
            gateway = repository,
            settings = settings,
            nowWallMs = System.currentTimeMillis(),
        )
    }

    /**
     * 在引擎的写锁内执行一次外部写账本，见 [SessionController.writeLedger]。
     * 切换首页、保存薪资、保存排期、排期结算都走这里，与开始、暂停、结束、心跳串行。
     */
    suspend fun <T> writeLedger(block: suspend (LedgerGateway) -> T): T = controller.writeLedger(block)

    /**
     * 排期的跨日结算与启动补结算，对应设计文档 4.2 的 S-1 与 S-4。
     *
     * 把启用日之后、昨日之前缺的每一天按配置补成日记录；没有缺失的日期时不写盘。
     * 写盘中途失败即停，已写入的部分保留，下一次触发继续（S-5），失败原因经首页提示区显示。
     * 界面在启动与采样日期变化时各调用一次，排期前台服务在服务重建与跨日时也调用，
     * 入口不同、函数同一个，幂等且与计时写盘共用引擎的写锁。
     */
    suspend fun settleScheduleDays() {
        controller.settleScheduleDays()
    }

    /**
     * 清除全部数据，口径按 M3 任务书第 4 条“全部数据”：
     * 先结束进行中的会话，再清空会话列表并把薪资设置重置为 [SalaryDefaults.settings]。
     */
    suspend fun clearAllData(): SaveOutcome {
        if (engineState.value.timerState != TimerState.IDLE) {
            val stopResult = controller.stop()
            if (stopResult is OperationResult.Failed) {
                return SaveOutcome(false, stopResult.message)
            }
        }
        val cleared = Ledger(
            version = LedgerCodec.CURRENT_VERSION,
            settings = SalaryDefaults.settings,
            sessions = emptyList(),
            activeSessionId = null,
            lastHeartbeatWallMs = System.currentTimeMillis(),
        )
        val outcome = writeLedger { repository.saveLedger(cleared) }
        if (outcome.saved) controller.initialize()
        return outcome
    }

    /** 导出账本 CSV，成功返回 null，失败返回可直接展示的原因。 */
    suspend fun exportLedgerCsv(context: Context): String? {
        val ledger = controller.ledger.value ?: return "账本尚未载入"
        val text = CsvExport.buildLedgerCsv(
            ledger = ledger,
            zoneId = ZoneId.systemDefault(),
            decimals = displayRates().decimals,
        )
        return CsvShare.share(context, "realtime-salary", text)
    }

    /** 导出 debug 自检 CSV，复用同一个 FileProvider 与分享入口。 */
    suspend fun exportDebugCsv(context: Context): String? {
        val text = com.realtimesalary.core.DebugMetrics.csv()
        return CsvShare.share(context, "debug-metrics", text)
    }

    /** 自检记录快照，供自检页展示。 */
    fun debugRecord(): DebugMetricsRecord = com.realtimesalary.core.DebugMetrics.record.value

    /**
     * 当前生效的折算值。设置未通过 3.8 校验时返回 0 值兜底，界面据此显示 0.00 并引导去薪资设置页。
     *
     * 2026-12-19 起每日工时跟随排期：按引擎当前采样日的排期窗口折算，
     * 见 [RateCalculator.validateForDate]。
     */
    fun displayRates(): RateCalculator.DerivedRates =
        (currentValidation(settings.value) as? RateCalculator.SettingsValidation.Accepted)?.rates
            ?: FALLBACK_RATES

    /** 设置是否可以开始计时：按当日生效的工时折算后通过 3.8 校验。 */
    fun canStart(): Boolean =
        currentValidation(settings.value) is RateCalculator.SettingsValidation.Accepted

    /** 按引擎当前采样日与账本里的排期配置折算；采样日取不到时用设备本地今天。 */
    private fun currentValidation(settings: SalarySettings): RateCalculator.SettingsValidation {
        val schedule = controller.ledger.value?.schedule ?: WorkSchedule()
        val today = runCatching { LocalDate.parse(engineState.value.sample.dayKey) }
            .getOrElse { LocalDate.now() }
        return RateCalculator.validateForDate(settings, schedule, today)
    }

    /** 释放内部作用域，界面销毁时调用。 */
    fun close() {
        scope.cancel()
    }

    private companion object {

        /** 设置未通过校验时的显示兜底：小数位取 3.6 下限 2，时薪与日工资按 0 显示。 */
        val FALLBACK_RATES: RateCalculator.DerivedRates = RateCalculator.DerivedRates(
            payDaysPerMonth = SalaryDefaults.PAY_DAYS_PER_MONTH,
            dailyWage = 0.0,
            hourlyRate = 0.0,
            decimals = 2,
        )
    }
}
