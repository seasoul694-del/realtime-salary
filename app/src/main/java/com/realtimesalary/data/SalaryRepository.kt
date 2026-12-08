package com.realtimesalary.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 账本读写端口。
 *
 * 会话引擎（domain 层）只依赖这个接口，不直接接触 DataStore 与文件，
 * 因此引擎可以完全跑在纯 JVM 单元测试里，用内存实现替换真实存储。
 * 生产实现是 [SalaryRepository]。
 */
interface LedgerGateway {

    /** 读取账本。首次启动时返回默认设置，对应 7.3 的“首次启动初始化默认设置”。 */
    suspend fun loadLedger(): LedgerLoad

    /** 整文件保存账本。[SaveOutcome.saved] 为 false 时调用方必须认为自己没有写入成功。 */
    suspend fun saveLedger(ledger: Ledger): SaveOutcome
}

/**
 * 账本落盘审计钩子。
 *
 * 引擎的所有写操作都经 [SalaryRepository.saveLedger]，成功写入主账本后回调一次。
 * M6 用它把“签入即落盘”的顺序写进 logcat：先出现本回调的日志，随后引擎才切换计时态并触发
 * 前台服务启动日志，据此可证明 6.1 第 1 条“写入完成才切换到计时态”；
 * 纯 JVM 测试可以注入记录器替代 `android.util.Log`。
 */
fun interface LedgerSaveAudit {
    fun onSaved(ledger: Ledger)
}

/**
 * 账本仓库，对应计划书 7.2、7.3 与 9.3。
 *
 * 这一层只做三件事：把 [LedgerStore] 的结果缓存成 [StateFlow] 供界面订阅、
 * 串行化读写、把设置读写包装成完整设置对象的写入（7.3 的“保存薪资设置：完整设置对象”）。
 * JSON 序列化、回退与修复都在 [LedgerCodec]，文件原子写入在 [LedgerStore]，本类不含这些逻辑。
 */
class SalaryRepository internal constructor(
    private val store: LedgerStore,
) : LedgerGateway {

    private val mutex = Mutex()

    private var loadedOnce: LedgerLoad? = null

    /** 落盘审计钩子，默认关闭；M6 在 `MainActivity` 里注入 logcat 输出。 */
    @Volatile
    var saveAudit: LedgerSaveAudit? = null

    private val _ledger = MutableStateFlow<Ledger?>(null)

    /** 当前账本，未载入前为 null。 */
    val ledger: StateFlow<Ledger?> = _ledger.asStateFlow()

    private val _loadResult = MutableStateFlow<LedgerLoad?>(null)

    /** 最近一次读取结果，含来源与回退提示，界面可用于展示“已从备份恢复”之类的提示。 */
    val loadResult: StateFlow<LedgerLoad?> = _loadResult.asStateFlow()

    override suspend fun loadLedger(): LedgerLoad = mutex.withLock {
        val cachedLoad = loadedOnce
        if (cachedLoad == null) {
            val load = store.load()
            loadedOnce = load
            _ledger.value = load.ledger
            _loadResult.value = load
            return@withLock load
        }
        // 会话引擎与设置页共用同一个账本视图：保存设置后再次读取应拿到最新设置，
        // 同时保留首次读取的来源与回退提示。
        val current = _ledger.value ?: cachedLoad.ledger
        cachedLoad.copy(ledger = current)
    }

    override suspend fun saveLedger(ledger: Ledger): SaveOutcome = mutex.withLock {
        val outcome = store.save(ledger)
        if (outcome.saved) {
            _ledger.value = ledger
            loadedOnce = loadedOnce?.copy(ledger = ledger)
            saveAudit?.onSaved(ledger)
        }
        outcome
    }

    /**
     * 保存薪资设置。写入的是完整的 [Ledger]，因此会话列表不受影响，
     * 对应 7.3 的“保存薪资设置：完整设置对象”。
     */
    suspend fun saveSettings(settings: SalarySettings): SaveOutcome = mutex.withLock {
        val current = _ledger.value ?: run {
            val load = store.load()
            loadedOnce = load
            _ledger.value = load.ledger
            _loadResult.value = load
            load.ledger
        }
        val updated = current.copy(settings = settings)
        val outcome = store.save(updated)
        if (outcome.saved) {
            _ledger.value = updated
            loadedOnce = loadedOnce?.copy(ledger = updated)
            saveAudit?.onSaved(updated)
        }
        outcome
    }

    companion object {

        @Volatile
        private var instance: SalaryRepository? = null

        /** 生产环境入口，整个进程只创建一个实例，避免两个 DataStore 同时打开同一个文件。 */
        fun getInstance(context: Context): SalaryRepository =
            instance ?: synchronized(this) {
                instance ?: create(context.applicationContext).also { instance = it }
            }

        /** 直接创建，供测试与自检页使用。 */
        fun create(context: Context): SalaryRepository = SalaryRepository(LedgerStore.create(context))

        /** 基于已创建好的 [LedgerStore] 构造，供纯 JVM 测试使用。 */
        fun createForStore(store: LedgerStore): SalaryRepository = SalaryRepository(store)
    }
}
