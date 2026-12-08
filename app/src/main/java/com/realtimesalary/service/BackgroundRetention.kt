package com.realtimesalary.service

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import com.realtimesalary.R

/**
 * 后台留存相关的系统状态查询与引导，对应计划书 5.2、5.5 与 5.6。
 *
 * 三件事：
 * - 通知权限（Android 13 及以上）：查询授权状态，并在首次点击开始时申请一次；
 * - 电池优化豁免（2026-12-08 变更记录批准的 REQUEST_IGNORE_BATTERY_OPTIMIZATIONS）：
 *   查询是否已豁免，未豁免时弹一次带理由的对话框，确认后跳系统豁免页；
 * - 设置页的两个系统设置入口：通知设置、电池优化设置。
 *
 * 所有“只提醒一次”的状态保存在独立的 SharedPreferences `background_retention` 里：
 * 对话框在弹出时就记为已提醒，用户选择拒绝后不会在下次启动时反复弹出，入口保留在设置页。
 */
object BackgroundRetention {

    private const val TAG = "BackgroundRetention"

    private const val PREFS_NAME = "background_retention"

    private const val KEY_BATTERY_PROMPTED = "battery_optimization_prompted"

    private const val KEY_NOTIFICATION_REQUESTED = "notification_permission_requested"

    /** 运行时权限请求码，MainActivity 不处理回调，仅用于系统弹窗识别。 */
    const val REQUEST_POST_NOTIFICATIONS: Int = 4101

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 5.6 第 2 项：电池优化是否已豁免。
     *
     * Android 8.0 及以上才有该接口；取不到 PowerManager 时按已豁免处理，避免误弹对话框。
     */
    fun isBatteryExempt(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return true
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** 通知权限是否已授予。Android 13 以下没有该运行时权限，视为已授予。 */
    fun isNotificationPermissionGranted(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 5.5 Android 13：首次点击开始时申请通知权限。
     *
     * 只在进程内第一次点击开始时申请；申请过一次后由系统记录结果，不再重复弹窗。
     * 调用方应在启动前台服务之后调用，避免权限对话框把应用切到后台而影响服务启动。
     */
    fun requestNotificationPermissionOnce(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (activity.isFinishing || activity.isDestroyed) return
        if (isNotificationPermissionGranted(activity)) return
        val preferences = prefs(activity)
        if (preferences.getBoolean(KEY_NOTIFICATION_REQUESTED, false)) return
        preferences.edit { putBoolean(KEY_NOTIFICATION_REQUESTED, true) }
        Log.i(TAG, "首次点击开始，申请 POST_NOTIFICATIONS")
        ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            REQUEST_POST_NOTIFICATIONS,
        )
    }

    /**
     * 6 节：启动后检查电池优化，未豁免时弹一次带理由的对话框。
     *
     * 对话框弹出时即记为已提醒，用户点“以后再说”或返回后不再反复弹出；
     * 设置页保留「去设置电池优化」入口。
     */
    fun promptBatteryOptimizationOnce(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (isBatteryExempt(activity)) return
        val preferences = prefs(activity)
        if (preferences.getBoolean(KEY_BATTERY_PROMPTED, false)) return
        preferences.edit { putBoolean(KEY_BATTERY_PROMPTED, true) }
        Log.i(TAG, "未豁免电池优化，弹出一次性说明对话框")
        AlertDialog.Builder(activity)
            .setTitle(R.string.notif_battery_title)
            .setMessage(R.string.notif_battery_message)
            .setPositiveButton(R.string.notif_battery_confirm) { _, _ ->
                openBatteryOptimizationRequest(activity)
            }
            .setNegativeButton(R.string.notif_battery_dismiss, null)
            .show()
    }

    /**
     * 跳系统电池优化豁免页，对应 6 节的 ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 加 package 参数。
     *
     * 部分定制系统没有该页面时退回电池优化列表页，返回是否成功启动了系统界面。
     */
    fun openBatteryOptimizationRequest(context: Context): Boolean {
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            ("package:" + context.packageName).toUri(),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (startSafely(context, direct)) return true
        val list = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(context, list)
    }

    /** 跳本应用的通知设置页，供设置页「后台通知」行使用。 */
    fun openNotificationSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafely(context, intent)
    }

    private fun startSafely(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (error: ActivityNotFoundException) {
        Log.w(TAG, "系统设置页不可用：${intent.action}", error)
        false
    } catch (error: SecurityException) {
        Log.w(TAG, "打开系统设置页被拒绝：${intent.action}", error)
        false
    }
}
