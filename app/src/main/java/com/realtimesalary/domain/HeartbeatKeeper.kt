package com.realtimesalary.domain

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 一次心跳判定的结果，用于日志与测试断言。 */
enum class HeartbeatOutcome {
    /** 当前不在计时中，跳过本次心跳，不写盘。 */
    SKIPPED,

    /** 已把当前分段时长与最后心跳时间写回账本。 */
    WRITTEN,

    /** 写盘失败，下一个周期重试。 */
    FAILED,
}

/**
 * 6.1 三重机制的第 2 条：每 30 秒把当前分段累计时长与最后心跳时间写回存储。
 *
 * 设计约束：
 * - 心跳只在 [TimerState.RUNNING] 时写盘，暂停与空闲时只做判定不写盘，避免无意义的整文件写入；
 * - 写盘由 [SessionEngine.writeHeartbeat] 完成，不闭合分段、不改变单调锚点，因此不会影响金额正确性；
 * - 心跳协程持有自己的进程级作用域 [scope]，不随 Activity 的销毁而取消，界面退到后台、
 *   从最近任务划掉后仍然继续；进程被系统杀死后心跳随之中断，最后一次写盘距今最多
 *   [HEARTBEAT_INTERVAL_MS] 毫秒，对应 NFR-04“进程被强杀时最多丢失 30 秒的工时”。
 *
 * 关于“挂在服务生命周期上”的口径：M6 的写域不含 `service/EarningsService.kt`，
 * 因此本类把心跳放在进程级作用域，并由 `MainActivity` 在进程启动时拉起。前台服务与
 * 心跳同属一个进程，服务运行期间心跳必然运行，行为上等价于挂在服务上；
 * 若后续允许改服务文件，只需在 `onCreate` 调 [start]、在 `onDestroy` 调 [stop] 即可，
 * 本类的 [start] 与 [stop] 已按幂等调用设计。
 */
class HeartbeatKeeper(
    private val heartbeat: suspend () -> OperationResult,
    private val isTimingRunning: () -> Boolean,
    private val intervalMs: Long = HEARTBEAT_INTERVAL_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val onBeat: (HeartbeatOutcome) -> Unit = {},
) {

    private val gate = Any()

    @Volatile
    private var job: Job? = null

    /** 已成功写盘的心跳次数，供诊断与测试使用。 */
    @Volatile
    var beatsWritten: Long = 0L
        private set

    /** 心跳协程是否在运行。 */
    val isRunning: Boolean
        get() = job?.isActive == true

    /**
     * 启动心跳协程。重复调用无副作用，返回本次是否真的新启动。
     *
     * 第一次写盘发生在启动后满一个间隔，符合“每 30 秒写回一次”的口径。
     */
    fun start(): Boolean {
        synchronized(gate) {
            if (job?.isActive == true) return false
            job = scope.launch { loop() }
            return true
        }
    }

    /** 停止心跳协程，并取消尚未完成的等待。重复调用无副作用。 */
    fun stop() {
        synchronized(gate) {
            job?.cancel()
            job = null
        }
    }

    /** 停止心跳并取消作用域，测试与进程退出时使用。 */
    fun shutdown() {
        stop()
        scope.cancel()
    }

    /**
     * 执行一次心跳判定。
     *
     * 计时中调用 [heartbeat] 写盘并返回 [HeartbeatOutcome.WRITTEN]；
     * 不在计时中返回 [HeartbeatOutcome.SKIPPED]；写盘失败返回 [HeartbeatOutcome.FAILED]，
     * 循环不会因此退出，下个周期继续重试。
     */
    suspend fun beatOnce(): HeartbeatOutcome {
        if (!isTimingRunning()) {
            onBeat(HeartbeatOutcome.SKIPPED)
            return HeartbeatOutcome.SKIPPED
        }
        return when (val result = heartbeat()) {
            OperationResult.Success -> {
                beatsWritten += 1L
                onBeat(HeartbeatOutcome.WRITTEN)
                HeartbeatOutcome.WRITTEN
            }

            is OperationResult.Failed -> {
                onBeat(HeartbeatOutcome.FAILED)
                HeartbeatOutcome.FAILED
            }
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            pause(intervalMs)
            beatOnce()
        }
    }

    companion object {

        /** 6.1 第 2 条与 NFR-04：心跳间隔 30 秒。 */
        const val HEARTBEAT_INTERVAL_MS: Long = 30_000L

        private const val TAG = "HeartbeatKeeper"

        @Volatile
        private var instance: HeartbeatKeeper? = null

        /** 生产环境入口，整个进程只创建一个心跳协程。 */
        fun getInstance(context: Context): HeartbeatKeeper = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(context: Context): HeartbeatKeeper {
            val controller = SessionController.getInstance(context)
            return HeartbeatKeeper(
                heartbeat = { controller.writeHeartbeat() },
                isTimingRunning = {
                    controller.uiState.value.timerState == TimerState.RUNNING
                },
                onBeat = { outcome ->
                    when (outcome) {
                        HeartbeatOutcome.WRITTEN ->
                            Log.i(TAG, "心跳写入成功：当前分段时长与最后心跳时间已落盘")

                        HeartbeatOutcome.FAILED ->
                            Log.w(TAG, "心跳写入失败，下一个 30 秒周期重试")

                        HeartbeatOutcome.SKIPPED -> Unit
                    }
                },
            )
        }
    }
}
