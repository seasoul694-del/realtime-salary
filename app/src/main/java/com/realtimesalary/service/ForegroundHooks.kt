package com.realtimesalary.service

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.SessionEngine

/**
 * 前台服务桥接，对应计划书 5.4 的生命周期表与任务书第 7 条。
 *
 * M2 在 [SessionEngine] 里预留了 [SessionEngine.ForegroundServiceHooks]，本类实现它，
 * 并由 [com.realtimesalary.SalaryApplication] 在进程启动时注册。四个回调的职责：
 * - [onTimingStarted]：应用在前台时启动前台服务，随后申请通知权限（5.5 Android 13）；
 * - [onTimingPaused] / [onTimingResumed]：让服务按引擎状态刷新通知，不直接改通知文案；
 * - [onTimingStopped]：让服务执行 stopForeground 并停止自身。
 *
 * Android 12 的后台启动限制（5.5）通过两条措施规避：只在应用处于前台时调用
 * startForegroundService；把系统抛出的 ForegroundServiceStartNotAllowedException 按
 * 其父类 IllegalStateException 捕获后降级为“只计时不显示通知”，不把异常抛给界面。
 */
object ForegroundHooks : SessionEngine.ForegroundServiceHooks {

    private const val TAG = "ForegroundHooks"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serviceRunning: Boolean = false

    /** 在 SalaryApplication.onCreate 里调用，注册 M2 预留的回调。 */
    fun install(context: Context) {
        val applicationContext = context.applicationContext
        appContext = applicationContext
        EarningsService.createChannel(applicationContext)
        SessionController.getInstance(applicationContext).bindForegroundService(this)
        Log.i(TAG, "已注册前台服务回调")
    }

    /** 由服务在 onCreate / onDestroy 调用，避免向未运行的服务发送指令。 */
    internal fun onServiceStarted() {
        serviceRunning = true
    }

    internal fun onServiceStopped() {
        serviceRunning = false
    }

    override fun onTimingStarted() {
        val context = appContext ?: return
        if (!startForegroundService(context)) return
        // 先启动服务再申请通知权限，权限对话框出现时前台服务已经开始，不受后台启动限制影响。
        AppLifecycleTracker.currentActivity()?.let { activity ->
            activity.runOnUiThread {
                BackgroundRetention.requestNotificationPermissionOnce(activity)
            }
        }
    }

    override fun onTimingPaused() {
        dispatch(EarningsService.ACTION_REFRESH, "暂停")
    }

    /**
     * 继续计时时刷新通知。
     *
     * 进程被系统回收后重新打开应用，引擎会从账本恢复成 PAUSED 且服务尚未运行；
     * 这时点“继续”需要重新启动前台服务，否则通知不会出现。
     */
    override fun onTimingResumed() {
        val context = appContext ?: return
        if (serviceRunning) {
            dispatch(EarningsService.ACTION_REFRESH, "继续")
            return
        }
        Log.i(TAG, "继续计时时前台服务未运行，重新启动前台服务")
        startForegroundService(context)
    }

    /**
     * 启动前台服务，返回是否已提交启动请求。
     *
     * Android 12 的后台启动限制（5.5）通过两层措施规避：只在应用处于前台时调用；
     * 把 ForegroundServiceStartNotAllowedException 按其父类 IllegalStateException 捕获后
     * 降级为“只计时不显示通知”，不把异常抛给界面。
     */
    private fun startForegroundService(context: Context): Boolean {
        if (!shouldStartService(context)) return false
        if (!AppLifecycleTracker.isForeground) {
            Log.i(TAG, "应用不在前台，按 5.5 不启动前台服务，计时仍由引擎继续")
            return false
        }
        return try {
            ContextCompat.startForegroundService(
                context,
                EarningsService.intent(context, EarningsService.ACTION_START),
            )
            Log.i(TAG, "startForegroundService 已提交")
            true
        } catch (error: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException 继承自 IllegalStateException，
            // 用父类捕获可以避免在 Android 12 以下引用仅 API 31 存在的类。
            Log.w(TAG, "前台服务启动被系统拒绝，降级为只计时不显示通知", error)
            false
        }
    }

    override fun onTimingStopped() {
        dispatch(EarningsService.ACTION_SERVICE_STOP, "结束")
    }

    /**
     * 4.5 第 3 项的后台通知开关为关闭时，不启动前台服务；计时仍由引擎继续，
     * 首页金额照常刷新，只是不显示通知。设置页说明文字与这里的行为一致。
     */
    private fun shouldStartService(context: Context): Boolean {
        val enabled = SessionController.getInstance(context).ledger.value?.settings?.backgroundNotification
        if (enabled == false) {
            Log.i(TAG, "后台通知已在设置中关闭，不启动前台服务")
            return false
        }
        return true
    }

    private fun dispatch(action: String, event: String) {
        val context = appContext ?: return
        if (!serviceRunning) {
            Log.i(TAG, "$event 时前台服务未运行，跳过通知刷新")
            return
        }
        try {
            context.startService(EarningsService.intent(context, action))
        } catch (error: IllegalStateException) {
            Log.w(TAG, "$event 时无法向前台服务发送指令", error)
        }
    }
}
