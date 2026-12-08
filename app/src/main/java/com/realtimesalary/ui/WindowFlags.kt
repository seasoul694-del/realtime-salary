package com.realtimesalary.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager

/**
 * 窗口标志控制，对应 FR-09 与 4.5 第 2 项“保持屏幕常亮”。
 *
 * 使用 [WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON] 而不是 WakeLock：
 * 该标志随窗口可见性自动生效与释放，不会出现忘记释放导致耗电的问题，也不需要额外权限。
 */
object WindowFlags {

    /** 按设置开或关保持屏幕常亮。找不到宿主 Activity 时静默返回。 */
    fun setKeepScreenOn(context: Context, enabled: Boolean) {
        val activity = context.findActivity() ?: return
        if (enabled) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }
}
