package com.realtimesalary

import android.app.Application
import com.realtimesalary.core.DebugMetrics

/**
 * 应用入口。
 *
 * 只做一件与业务无关的事：启动 debug 自检采样（M3 任务书第 7 条）。
 * 采样器在 release 构建会自动跳过，不写文件、不启动协程。
 */
class SalaryApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        DebugMetrics.install(this)
    }
}
