package com.realtimesalary.ui

import android.content.Context
import android.content.pm.ApplicationInfo

/**
 * 构建类型判定，替代 `BuildConfig`，对应 M3 任务书第 7 条“用 ApplicationInfo.FLAG_DEBUGGABLE 判断”。
 *
 * 自检页只允许在 debuggable 构建可见，release 构建的 4.5 设置页不得出现入口。
 * [isDebuggable] 是不依赖 Android 运行时的纯函数，便于用单元测试固定判定口径。
 */
object AppAccess {

    /** [ApplicationInfo.FLAG_DEBUGGABLE] 的数值，写成常量便于纯 JVM 测试引用。 */
    const val FLAG_DEBUGGABLE: Int = 0x2

    /** 纯判定：flags 里是否包含 debuggable 位。 */
    fun isDebuggable(flags: Int): Boolean = (flags and FLAG_DEBUGGABLE) != 0

    /** 读取应用自身的 ApplicationInfo.flags 后做纯判定。 */
    fun isDebuggable(context: Context): Boolean = isDebuggable(context.applicationInfo.flags)
}
