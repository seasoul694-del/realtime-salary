package com.realtimesalary.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.realtimesalary.MainActivity
import com.realtimesalary.R
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 计时前台服务，对应计划书第 5 章与 9.2 的 `service/EarningsService.kt`。
 *
 * 分工（5.1）：本服务只负责“让用户看得见”，不负责金额正确性。通知里的金额每次都由
 * [SessionController.tick] 从时间戳层按当前时刻重新采样，不做逐秒累加；服务被杀掉后
 * 回到前台重算即可，记录本身不受影响。
 *
 * 刷新频率（5.3）：
 * - 屏幕亮着（前台或后台）每秒刷新一次；
 * - 熄屏后每 10 秒刷新一次，由 ACTION_SCREEN_ON / ACTION_SCREEN_OFF 动态广播切换；
 * - 通知被用户关闭（权限关闭或渠道关闭）时不刷新，计时继续，回前台补算。
 *
 * 生命周期（5.4）：
 * - 点击开始 → 由 [ForegroundHooks] 调用 startForegroundService，本服务 startForeground；
 * - 点击暂停 → 停止秒级刷新，通知标题改为「已暂停」；
 * - 点击结束 → stopForeground 并停止服务；
 * - 从最近任务划掉 → 服务保持运行，记录以最后一次心跳为准（6.3）；
 * - 设备重启 → 不自动启动（不申请 RECEIVE_BOOT_COMPLETED），由下次打开应用时恢复。
 */
class EarningsService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val controller: SessionController by lazy { SessionController.getInstance(this) }

    /**
     * 通知正文的「时薪」取仓储当前设置重新折算（队长补充口径第 2 条），
     * 避免引擎缓存的设置在设置页保存后滞后。仓储是进程内单例，不新建实例。
     */
    private val repository: SalaryRepository by lazy { SalaryRepository.getInstance(this) }

    private var refreshJob: Job? = null

    private var screenOn: Boolean = true

    private var foregroundStarted: Boolean = false

    private var notificationsSuppressed: Boolean = false

    private var stopping: Boolean = false

    private var screenReceiverRegistered: Boolean = false

    private var postedTitle: String? = null

    private var postedBody: String? = null

    private var refreshCount: Long = 0L

    /** 5.3：屏幕亮/灭切换刷新频率。两个广播只能在运行时注册，清单里声明无效。 */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    Log.i(TAG, "屏幕点亮，通知刷新间隔切换为 ${NotificationContent.SCREEN_ON_INTERVAL_MS}ms")
                    refreshNow()
                }

                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    Log.i(TAG, "屏幕熄灭，通知刷新间隔切换为 ${NotificationContent.SCREEN_OFF_INTERVAL_MS}ms")
                    refreshNow()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel(this)
        screenOn = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true
        ForegroundHooks.onServiceStarted()
        Log.i(TAG, "服务创建，当前屏幕状态 screenOn=$screenOn")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // startForeground 必须在 startForegroundService 之后 5 秒内调用，放在最前面。
        startForegroundIfNeeded()
        when (intent?.action) {
            ACTION_PAUSE -> handlePauseRequest()
            ACTION_RESUME -> handleResumeRequest()
            ACTION_STOP -> handleStopRequest()
            ACTION_SERVICE_STOP -> stopForegroundAndSelf("应用内已结束计时")
            else -> refreshNow()
        }
        // 5.4 与 8 小时后台计时：进程被系统回收后由 START_STICKY 重新拉起。
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 5.4 与 6.3：从最近任务划掉时服务可能被系统杀死，记录以最后一次心跳为准；
        // 这里不主动停止服务，能继续运行就继续刷新通知。
        Log.i(TAG, "应用从最近任务移除，前台服务保持运行，记录以最后一次心跳为准（6.3）")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cancelRefreshLoop()
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver)
            } catch (error: IllegalArgumentException) {
                Log.w(TAG, "注销屏幕广播接收器失败", error)
            }
            screenReceiverRegistered = false
        }
        scope.cancel()
        ForegroundHooks.onServiceStopped()
        Log.i(TAG, "服务销毁，累计刷新通知 $refreshCount 次")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * 启动前台服务并立即写入首条通知。
     *
     * Android 12 起在后台启动前台服务会抛 ForegroundServiceStartNotAllowedException，
     * 该异常继承自 IllegalStateException，这里按父类捕获后降级：停止服务、不显示通知，
     * 计时仍由引擎继续，界面回到前台再补算。
     */
    private fun startForegroundIfNeeded() {
        if (foregroundStarted) return
        val state = controller.uiState.value
        val (title, body) = notificationTexts(state, state.timerState == TimerState.PAUSED)
        val notification = buildNotification(title, body, state.timerState == TimerState.PAUSED)
        val foregroundServiceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                foregroundServiceType,
            )
            foregroundStarted = true
            postedTitle = title
            postedBody = body
            Log.i(TAG, "已进入前台服务，通知标题：$title")
            if (!canPostNotification()) {
                notificationsSuppressed = true
                Log.i(TAG, "通知不可见（权限关闭或渠道关闭），前台服务继续运行但不显示通知（5.3 第 4 行）")
            }
        } catch (error: IllegalStateException) {
            Log.w(TAG, "startForeground 被系统拒绝，降级为只计时不显示通知", error)
            stopping = true
            stopForegroundAndSelf("startForeground 被拒绝")
        }
    }

    private fun refreshNow() {
        if (stopping) return
        val state = controller.tick()
        when (state.timerState) {
            TimerState.RUNNING -> {
                val canPost = canPostNotification()
                if (canPost && notificationsSuppressed) {
                    notificationsSuppressed = false
                    Log.i(TAG, "通知恢复可见，重新开始秒级刷新")
                }
                if (!canPost && !notificationsSuppressed) {
                    notificationsSuppressed = true
                    Log.i(TAG, "通知被关闭，停止刷新通知，计时继续（5.3 第 4 行）")
                }
                // 通知不可见时把循环降为 10 秒一次，只做可见性复查，不调用 notify；
                // 用户在系统设置里重新打开通知后最多 10 秒自动恢复每秒刷新。
                ensureRefreshLoop()
                if (canPost) post(state, paused = false)
            }

            TimerState.PAUSED -> {
                // 5.4：暂停时停止秒级刷新，通知标题改为「已暂停」。
                cancelRefreshLoop()
                post(state, paused = true)
            }

            TimerState.IDLE -> {
                Log.i(TAG, "引擎已没有进行中的会话，停止前台服务")
                stopForegroundAndSelf("计时已结束")
            }
        }
    }

    private fun ensureRefreshLoop() {
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            while (isActive && !stopping) {
                delay(currentIntervalMs())
                refreshNow()
            }
        }
    }

    /**
     * 每秒一次还是 10 秒一次，取决于屏幕状态与通知可见性。
     *
     * 5.3：亮屏 1 秒、熄屏 10 秒；通知被用户关闭时不做通知刷新，循环降为 10 秒一次
     * 仅用于复查可见性，既不再调用 notify，也能在通知重新打开后自动恢复刷新。
     */
    private fun currentIntervalMs(): Long = when {
        notificationsSuppressed -> NotificationContent.SCREEN_OFF_INTERVAL_MS
        else -> NotificationContent.refreshIntervalMs(screenOn)
    }

    private fun cancelRefreshLoop() {
        refreshJob?.cancel()
        refreshJob = null
    }

    private fun post(state: EarningUiState, paused: Boolean) {
        if (!foregroundStarted || !canPostNotification()) return
        val (title, body) = notificationTexts(state, paused)
        if (title == postedTitle && body == postedBody) return
        val notification = buildNotification(title, body, paused)
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
            postedTitle = title
            postedBody = body
            refreshCount += 1
            if (refreshCount % 60L == 0L) {
                Log.i(TAG, "通知刷新累计 $refreshCount 次，当前间隔 ${currentIntervalMs()}ms")
            }
        } catch (error: SecurityException) {
            notificationsSuppressed = true
            Log.w(TAG, "通知更新被系统拒绝，停止刷新通知，计时继续", error)
        }
    }

    /** 5.3 的通知文案：标题「今日已赚 ¥金额」，正文「本次 HH:MM:SS，时薪 ¥金额，倍率 m」。 */
    private fun notificationTexts(state: EarningUiState, paused: Boolean): Pair<String, String> {
        val fields = NotificationContent.fields(state, repository.ledger.value?.settings)
        val title = if (paused) {
            getString(R.string.notif_title_paused)
        } else {
            getString(R.string.notif_title_running, fields.todayAmountText)
        }
        val body = getString(
            R.string.notif_body_running,
            fields.clockText,
            fields.hourlyText,
            fields.multiplierText,
        )
        return title to body
    }

    private fun buildNotification(title: String, body: String, paused: Boolean): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent())
            // 5.3：常驻、不可滑动清除。
            .setOngoing(true)
            .setAutoCancel(false)
            // 无声、不震动、不重复提醒。
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, pauseActionLabel(paused), actionIntent(if (paused) ACTION_RESUME else ACTION_PAUSE))
            .addAction(0, getString(R.string.notif_action_stop), actionIntent(ACTION_STOP))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // 让前台服务通知立即显示，不要按系统默认延迟约 10 秒出现。
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun pauseActionLabel(paused: Boolean): String =
        if (paused) getString(R.string.notif_action_resume) else getString(R.string.notif_action_pause)

    private fun actionIntent(action: String): PendingIntent = PendingIntent.getService(
        this,
        action.hashCode(),
        intent(this, action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun handlePauseRequest() {
        scope.launch {
            when (val result = controller.pause()) {
                is OperationResult.Failed -> Log.w(TAG, "通知栏暂停失败：${result.message}")
                OperationResult.Success -> Log.i(TAG, "通知栏暂停成功")
            }
            refreshNow()
        }
    }

    private fun handleResumeRequest() {
        scope.launch {
            when (val result = controller.resume()) {
                is OperationResult.Failed -> Log.w(TAG, "通知栏继续失败：${result.message}")
                OperationResult.Success -> Log.i(TAG, "通知栏继续成功")
            }
            refreshNow()
        }
    }

    private fun handleStopRequest() {
        if (stopping) return
        stopping = true
        scope.launch {
            when (val result = controller.stop()) {
                is OperationResult.Failed ->
                    // 结束写盘失败时仍然移除通知，避免通知长期停留在“计时中”，界面会显示失败原因。
                    Log.w(TAG, "通知栏结束失败，仍停止前台服务：${result.message}")

                OperationResult.Success -> Log.i(TAG, "通知栏结束成功，会话已写入账本")
            }
            stopForegroundAndSelf("用户点击通知的结束按钮")
        }
    }

    private fun stopForegroundAndSelf(reason: String) {
        cancelRefreshLoop()
        if (foregroundStarted) {
            // 5.4：点击结束 → stopForeground，停止服务。
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        Log.i(TAG, "停止前台服务：$reason")
        ForegroundHooks.onServiceStopped()
        stopSelf()
    }

    /**
     * 5.3：通知是否真的可见。
     *
     * `areNotificationsEnabled()` 覆盖“通知权限关闭”，渠道 importance 为 NONE 覆盖
     * “用户在系统设置里单独关闭了本渠道”。两种情况都不刷新通知，计时继续。
     */
    private fun canPostNotification(): Boolean {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(CHANNEL_ID) ?: return true
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    companion object {

        const val TAG: String = "EarningsService"

        /** 5.2 的 property 取值与通知渠道标识，渠道名与说明在 res/values/strings.xml。 */
        const val CHANNEL_ID: String = "salary_ticker"

        const val NOTIFICATION_ID: Int = 1001

        const val ACTION_START: String = "com.realtimesalary.action.START"

        /** 通知栏暂停按钮。 */
        const val ACTION_PAUSE: String = "com.realtimesalary.action.PAUSE"

        /** 通知栏继续按钮。 */
        const val ACTION_RESUME: String = "com.realtimesalary.action.RESUME"

        /** 通知栏结束按钮：结束会话并停止服务。 */
        const val ACTION_STOP: String = "com.realtimesalary.action.STOP"

        /** 引擎状态变化后让服务重算并刷新通知。 */
        const val ACTION_REFRESH: String = "com.realtimesalary.action.REFRESH"

        /** 应用内已经结束会话，只需要停止服务，不再调用引擎。 */
        const val ACTION_SERVICE_STOP: String = "com.realtimesalary.action.SERVICE_STOP"

        /** 5.3 与 5.5：IMPORTANCE_LOW 渠道，无声、不震动、不显示角标。 */
        fun createChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
            Log.i(TAG, "已创建通知渠道 $CHANNEL_ID，重要性 IMPORTANCE_LOW")
        }

        /** 构造发往本服务的指令 Intent。 */
        fun intent(context: Context, action: String): Intent =
            Intent(context, EarningsService::class.java).setAction(action)
    }
}
