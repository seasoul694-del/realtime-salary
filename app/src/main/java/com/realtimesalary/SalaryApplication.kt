package com.realtimesalary

import android.app.Application
import com.realtimesalary.core.DebugMetrics
import com.realtimesalary.service.AppLifecycleTracker
import com.realtimesalary.service.ForegroundHooks

/**
 * 应用入口，对应 9.2 的 `SalaryApplication.kt`。
 *
 * 三件事：
 * - 启动 debug 自检采样（M3 任务书第 7 条），release 构建自动跳过；
 * - 注册 Activity 生命周期回调（M4），提供“应用是否在前台”的判定与当前 Activity 引用；
 * - 注册 M2 预留的前台服务回调（M4），把引擎的开始、暂停、继续、结束接到 [com.realtimesalary.service.EarningsService]。
 *
 * 不在这里创建计时引擎或仓储实例：两者都来自进程内单例 getInstance，
 * 与 MainActivity、AppState 共用同一个对象。
 */
class SalaryApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        DebugMetrics.install(this)
        AppLifecycleTracker.install(this)
        ForegroundHooks.install(this)
    }
}
