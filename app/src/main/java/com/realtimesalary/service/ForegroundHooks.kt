package com.realtimesalary.service

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
 *
 * 排期模式（设计文档 12.1）除了上面四个引擎回调，还有两个触发源，都在本类收口：
 * - 账本变化：`homeMode` 从实时改成排期、排期配置保存或停用，都会让账本流发出新值；
 * - 应用进入前台：Application 的 Activity 生命周期回调在每次 Activity 进入 started 时触发。
 * 两者的动作判定都交给 [NotificationContent.scheduleServiceAction]，本类只负责执行，
 * 因此不需要在界面里再写一遍启动条件。
 */
object ForegroundHooks : SessionEngine.ForegroundServiceHooks {

    private const val TAG = "ForegroundHooks"

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serviceRunning: Boolean = false

    /**
     * 当前这次运行是否由排期模式拉起。
     *
     * 用途只有一个：在排期条件不再成立时只停排期自己拉起的服务，不误停实时会话的前台服务。
     * 实时模式启动时在 [onTimingStarted] 置 false，排期模式启动成功后置 true，
     * 服务停止时由 [onServiceStopped] 复位。
     */
    @Volatile
    private var startedForSchedule: Boolean = false

    @Volatile
    private var scheduleTriggersInstalled: Boolean = false

    /** 进程级作用域，只用于收集账本流，不承载任何定时任务。 */
    private val scheduleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 在 SalaryApplication.onCreate 里调用，注册 M2 预留的回调与排期模式的两个触发源。 */
    fun install(context: Context) {
        val applicationContext = context.applicationContext
        appContext = applicationContext
        EarningsService.createChannel(applicationContext)
        SessionController.getInstance(applicationContext).bindForegroundService(this)
        installScheduleTriggers(applicationContext)
        Log.i(TAG, "已注册前台服务回调")
    }

    /** 由服务在 onCreate / onDestroy 调用，避免向未运行的服务发送指令。 */
    internal fun onServiceStarted() {
        serviceRunning = true
    }

    internal fun onServiceStopped() {
        serviceRunning = false
        startedForSchedule = false
    }

    override fun onTimingStarted() {
        val context = appContext ?: return
        // 引擎发起的会话按实时模式计量，服务不再属于排期模式。
        startedForSchedule = false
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
     * 排期模式的两个触发源，只在 [install] 里挂一次。
     *
     * 一个触发源是账本流：`homeMode` 切换、排期配置保存、排期停用都会让仓储的账本流发出新值，
     * 收到即重算一次动作。另一个触发源是 Activity 生命周期：每次有 Activity 进入 started，
     * 说明应用回到前台，这时按墙钟重新判定一次，覆盖「进入应用」与「进程被系统回收后重新打开」，
     * 依据设计文档 12.1 表第 2 行与排期计划书 7 节表第 2 行。
     *
     * 两处都只做一次判定与一次启动请求，不新增任何定时器，也不申请 RECEIVE_BOOT_COMPLETED 与
     * 精确闹钟；账本流是事件驱动的热流，应用在后台时不会因为本机制产生唤醒。
     */
    private fun installScheduleTriggers(context: Context) {
        if (scheduleTriggersInstalled) return
        scheduleTriggersInstalled = true
        // 触发源一：账本变化。收不到值时（账本尚未载入）动作恒为 NONE，不启动服务。
        scheduleScope.launch {
            SessionController.getInstance(context).ledger.collect {
                reconcileScheduleService()
            }
        }
        // 触发源二：应用进入前台。放到主线程消息队列末尾执行，等 onActivityStarted 的
        // 前台计数更新完毕再判，避免在生命周期回调里同步启动服务。
        (context as? Application)?.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    mainHandler.post { reconcileScheduleService() }
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivityStopped(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
        Log.i(TAG, "已注册排期模式的两个触发源：账本变化与应用进入前台")
    }

    /**
     * 重算一次排期前台服务该启动、该停止还是不动，并执行。
     *
     * 判定本身是纯函数 [NotificationContent.scheduleServiceAction]，本方法只做三件事：
     * 取账本、取当前时刻、按动作调用启动或停止。三处日志分别对应设计文档 12.1 表第 2、3 行。
     */
    private fun reconcileScheduleService() {
        val context = appContext ?: return
        val controller = SessionController.getInstance(context)
        val ledger = controller.ledger.value
        // 2026-12-19：「后台通知」开关对已经在运行的服务也要生效。关掉时停掉服务，计时不受影响；
        // 此前只在启动服务前检查开关，计时中或排期服务运行中关掉开关，通知照样刷新。
        if (ledger?.settings?.backgroundNotification == false) {
            if (serviceRunning) {
                Log.i(TAG, "后台通知已关闭，停止前台服务")
                startedForSchedule = false
                dispatch(EarningsService.ACTION_SERVICE_STOP, "后台通知已关闭")
            }
            return
        }
        val action = NotificationContent.scheduleServiceAction(
            ledger = ledger,
            nowWallMs = System.currentTimeMillis(),
            serviceRunning = serviceRunning,
            startedForSchedule = startedForSchedule,
        )
        when (action) {
            NotificationContent.ScheduleServiceAction.START -> onScheduleModeEntered()
            NotificationContent.ScheduleServiceAction.STOP -> onScheduleModeExited()
            NotificationContent.ScheduleServiceAction.NONE -> Unit
        }
        // 计时中才打开开关：服务此前没有启动，这里补启动，否则本次会话一直没有通知。
        if (action == NotificationContent.ScheduleServiceAction.NONE &&
            !serviceRunning &&
            controller.uiState.value.timerState != TimerState.IDLE
        ) {
            Log.i(TAG, "后台通知已打开且计时进行中，启动前台服务")
            startedForSchedule = false
            startForegroundService(context)
        }
    }

    /**
     * 排期模式：启动条件成立且服务未运行时启动前台服务，对应设计文档 12.1 表第 2 行。
     *
     * 三个启动条件的判定唯一来源是 [NotificationContent.shouldRunScheduleService]，本函数不重复判定；
     * 服务已在运行时不重复启动，只发一条刷新指令。
     *
     * 与 [onTimingStarted] 有两点不同：一是不申请通知权限，那条引导挂在实时会话开始上，
     * 排期模式启动服务时用户已经在应用里，权限状态由通知渠道自身表达；二是重复调用是安全的。
     */
    fun onScheduleModeEntered() {
        val context = appContext ?: return
        if (serviceRunning) {
            dispatch(EarningsService.ACTION_REFRESH, "排期模式刷新")
            return
        }
        Log.i(TAG, "进入排期模式且当日有排期，启动前台服务")
        if (startForegroundService(context)) startedForSchedule = true
    }

    /**
     * 从排期模式切回实时模式，停止前台服务，对应设计文档 12.1 表第 3 行。
     *
     * 只有服务确实在运行时才发指令，避免向未启动的服务投递一个多余的启动请求：
     * startService 到一个已停止的服务会把它重新拉起，反而违背「停止」的意图。
     */
    fun onScheduleModeExited() {
        if (!serviceRunning) {
            Log.i(TAG, "离开排期模式时前台服务未运行，无需停止")
            return
        }
        startedForSchedule = false
        dispatch(EarningsService.ACTION_MODE_REALTIME, "离开排期模式")
    }

    /**
     * 4.5 第 3 项的后台通知开关为关闭时，不启动前台服务；计时仍由引擎继续，
     * 首页金额照常刷新，只是不显示通知。设置页说明文字与这里的行为一致。
     *
     * 排期模式的 [onScheduleModeEntered] 复用本函数，因此该开关对两个模式的效果一致：
     * 关闭后两种模式都不显示通知，但排期金额照常由墙钟算出并显示在首页。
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
