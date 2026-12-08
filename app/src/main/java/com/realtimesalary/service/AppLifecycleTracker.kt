package com.realtimesalary.service

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference

/**
 * 应用级前台判定与当前 Activity 引用。
 *
 * 两个用途：
 * - 5.5 与任务书第 5 条要求“startForegroundService 只在应用前台调用”，
 *   [isForeground] 用 onActivityStarted / onActivityStopped 计数判断应用是否可见。
 *   权限对话框只会让 Activity 进入 onPause 而不触发 onStop，因此计数在权限弹窗期间保持非零。
 * - 通知权限与电池优化引导需要 Activity 上下文，这里保存最近一个 RESUMED 的 Activity 弱引用。
 *
 * 6 节的“启动后检查电池优化”也在 [install] 时挂到第一次 onActivityResumed 上，
 * 由 [BackgroundRetention.promptBatteryOptimizationOnce] 判断是否需要弹窗。
 */
object AppLifecycleTracker {

    private const val TAG = "AppLifecycleTracker"

    @Volatile
    private var startedActivities: Int = 0

    @Volatile
    private var resumedActivity: WeakReference<Activity>? = null

    @Volatile
    private var installed: Boolean = false

    @Volatile
    private var batteryPromptPending: Boolean = false

    /** 应用是否有处于 started 状态的 Activity，等价于“应用在前台”。 */
    val isForeground: Boolean
        get() = startedActivities > 0

    /** 最近一个 RESUMED 的 Activity，已销毁或正在结束时返回 null。 */
    fun currentActivity(): Activity? {
        val activity = resumedActivity?.get() ?: return null
        if (activity.isFinishing || activity.isDestroyed) return null
        return activity
    }

    /** 在 Application.onCreate 里调用一次；重复调用是安全的。 */
    fun install(application: Application) {
        if (installed) return
        installed = true
        batteryPromptPending = true
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities += 1
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                }

                override fun onActivityResumed(activity: Activity) {
                    resumedActivity = WeakReference(activity)
                    if (batteryPromptPending) {
                        batteryPromptPending = false
                        // 等首帧绘制完再弹，避免与 Compose 首屏同时抢占窗口
                        activity.window.decorView.post {
                            BackgroundRetention.promptBatteryOptimizationOnce(activity)
                        }
                    }
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivity?.get() === activity) resumedActivity = null
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit

                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

                override fun onActivityDestroyed(activity: Activity) {
                    if (resumedActivity?.get() === activity) resumedActivity = null
                }
            },
        )
        Log.i(TAG, "已注册 Activity 生命周期回调")
    }
}
