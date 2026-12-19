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
import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.TimerState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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
 *
 * 排期模式（设计文档 12.1 至 12.3）：
 * 本服务在两个模式下共用同一套刷新循环与同一个通知渠道，只在「通知写什么」与「什么条件下停」上分叉。
 * - 启动条件：`homeMode = SCHEDULE` 且 `schedule.enabled` 且当日在启用日之后，进入应用即启动，
 *   不等用户点「开始」，判定唯一来源是 [NotificationContent.shouldRunScheduleService]；
 * - 刷新频率：与实时模式完全相同，亮屏 1 秒、熄屏 10 秒，沿用 5.3；
 * - 通知内容：标题为今日已赚金额，正文为当前段、今日已计、排期时薪，口径见
 *   [NotificationContent.scheduleFields]；
 * - 动作按钮：排期模式不提供任何手动截止按钮，只保留点击打开应用，依据设计文档 12.3 与
 *   排期计划书 7 节表第 6 行；
 * - 跨日：三个启动条件在零点之后照旧成立，服务不停，通知内容自动切换到次日统计；
 * - 从排期切回实时：收到 [ACTION_MODE_REALTIME] 或 [ACTION_SERVICE_STOP] 即停止前台服务。
 *
 * 三个「不新增」的清单，依据排期计划书 7 节表第 8 行与本次任务书：不新增 RECEIVE_BOOT_COMPLETED、
 * 不新增精确闹钟、不新增任何网络调用。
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

    /**
     * 本服务当前在跑哪个模式的通知，null 表示尚未判定。
     *
     * 判定来源只有一个：账本的 `homeMode`，见 [NotificationContent.shouldRunScheduleService]。
     * 该字段只记录「上次写进通知的是哪个模式」，用于跨日与模式切换时的日志与文案分叉，
     * 不参与任何计费，排期金额一律由墙钟一次算出。
     */
    private var activeMode: HomeMode? = null

    /** 上次做排期结算检查时的本地日期；null 表示服务重建后还没有检查过。 */
    private var settleCheckDay: LocalDate? = null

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
            // 排期模式从排期切回实时时停止前台服务，依据设计文档 12.1 表第 3 行。
            ACTION_MODE_REALTIME -> stopForegroundAndSelf("首页已切回实时模式")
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
        val payload = currentPayload() ?: realtimePayload(controller.uiState.value, paused = false)
        val notification = buildNotification(payload)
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
            postedTitle = payload.title
            postedBody = payload.body
            activeMode = payload.mode
            Log.i(TAG, "已进入前台服务，模式 ${payload.mode}，通知标题：${payload.title}")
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

    /**
     * 一次刷新。先判模式，再走各自的路径，两条路径共用同一个刷新循环与同一个通知渠道。
     *
     * 排期模式优先：只要账本仍是排期页且配置已启用，就按排期口径写通知，不依赖引擎是否有会话。
     * 这一步必须在实时分支的 IDLE 判断之前，否则排期模式下引擎常年空闲会把服务直接停掉。
     */
    private fun refreshNow() {
        if (stopping) return
        val ledger = repository.ledger.value
        // 进程被系统按 START_STICKY 重新拉起时没有界面，账本还没载入、引擎也没初始化。
        // 先载入账本并初始化引擎，再回来判定模式；否则会被当成「引擎空闲」立即自停，
        // 排期通知与后台的跨日结算都要等用户下次打开应用才恢复（2026-12-19 修复）。
        if (ledger == null) {
            scope.launch {
                try {
                    controller.initialize()
                } catch (error: RuntimeException) {
                    Log.w(TAG, "账本载入失败，前台服务无法判定模式，停止自身", error)
                    stopForegroundAndSelf("账本载入失败")
                    return@launch
                }
                refreshNow()
            }
            return
        }
        if (NotificationContent.shouldRunScheduleService(ledger, System.currentTimeMillis())) {
            refreshSchedule(ledger)
            return
        }
        // 从排期切回实时、或排期被停用：本服务此前在跑排期通知，此时停止，
        // 依据设计文档 12.1 表第 3 行与排期计划书 7 节表第 3 行。
        if (activeMode == HomeMode.SCHEDULE) {
            Log.i(TAG, "首页已离开排期模式，停止前台服务")
            stopForegroundAndSelf("首页已离开排期模式")
            return
        }
        refreshRealtime()
    }

    /**
     * 排期模式的刷新，对应设计文档 12.1 与 12.2。
     *
     * 与实时模式的区别只有两点，其余（可见性复查、间隔、去重、前台服务行为）完全相同：
     * 1. 读数由墙钟一次算出，不调用 `controller.tick()`，因为排期金额与时长为纯函数，不需要引擎状态；
     * 2. 三个启动条件在此重新判定一次，跨日时本地日期变化，条件照旧成立，通知内容随之切到次日统计。
     */
    private fun refreshSchedule(ledger: Ledger) {
        val nowWallMs = System.currentTimeMillis()
        // 排期的跨日结算与启动补结算（S-1、S-4）：服务可能在没有界面时运行或被系统重新拉起，
        // 这里是它在后台的入口，与界面侧入口是同一个函数。
        settleScheduleIfDayChanged(ledger, nowWallMs)
        val fields = NotificationContent.scheduleFields(ledger, nowWallMs)
        if (fields == null) {
            // 薪资设置通不过校验或窗口总时长为 0，算不出排期时薪，不显示排期通知。
            Log.i(TAG, "排期配置算不出排期时薪，停止前台服务")
            stopForegroundAndSelf("排期配置无法折算时薪")
            return
        }
        val canPost = canPostNotification()
        if (canPost && notificationsSuppressed) {
            notificationsSuppressed = false
            Log.i(TAG, "通知恢复可见，重新开始秒级刷新")
        }
        if (!canPost && !notificationsSuppressed) {
            notificationsSuppressed = true
            Log.i(TAG, "通知被关闭，停止刷新通知，计时继续（5.3 第 4 行）")
        }
        // 排期模式没有「暂停」这个概念，循环常驻，间隔只由屏幕状态与通知可见性决定。
        ensureRefreshLoop()
        if (canPost) post(schedulePayload(fields))
    }

    /**
     * 排期的跨日结算与启动补结算（设计文档 4.2 的 S-1、S-4）在服务侧的入口。
     *
     * 服务重建后的第一次刷新补结算缺失的历史日：进程可能在没有界面时被系统拉起，界面侧的入口不会跑。
     * 之后本地日期每变化一次（墙钟跨过 23:59，或休眠后一次跨过多日），把前一日结算成日记录并补齐
     * 中间日期。排期未启用时什么都不做。结算与计时写盘共用引擎的写锁，失败原因经首页提示区显示。
     */
    private fun settleScheduleIfDayChanged(ledger: Ledger, nowWallMs: Long) {
        val today = Instant.ofEpochMilli(nowWallMs).atZone(ZoneId.systemDefault()).toLocalDate()
        if (settleCheckDay == today) return
        settleCheckDay = today
        if (!ledger.schedule.enabled) return
        scope.launch { controller.settleScheduleDays() }
    }

    /** 实时模式的刷新，行为与 v0.1.0 逐行一致。 */
    private fun refreshRealtime() {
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
                if (canPost) post(realtimePayload(state, paused = false))
            }

            TimerState.PAUSED -> {
                // 5.4：暂停时停止秒级刷新，通知标题改为「已暂停」。
                cancelRefreshLoop()
                post(realtimePayload(state, paused = true))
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
     * 排期模式沿用这两档，不新增第三档，依据设计文档 12.1 表第 4、5 行。
     */
    private fun currentIntervalMs(): Long = when {
        notificationsSuppressed -> NotificationContent.SCREEN_OFF_INTERVAL_MS
        else -> NotificationContent.refreshIntervalMs(screenOn)
    }

    private fun cancelRefreshLoop() {
        refreshJob?.cancel()
        refreshJob = null
    }

    /**
     * 一条待写入通知的标题、正文与模式标记。
     *
     * @property mode 该条通知属于哪个模式，写入后记到 [activeMode]，用于模式切换时决定是否停服务。
     * @property paused 是否处于暂停态。排期模式没有暂停，恒为 false。
     * @property actionsEnabled 是否挂动作按钮。排期模式恒为 false，见设计文档 12.3。
     */
    private data class NotificationPayload(
        val title: String,
        val body: String,
        val mode: HomeMode,
        val paused: Boolean = false,
        val actionsEnabled: Boolean = true,
    )

    /** 当前应当显示哪条通知；判不出排期时返回 null，由调用方退回实时口径。 */
    private fun currentPayload(): NotificationPayload? {
        val ledger = repository.ledger.value ?: return null
        if (!NotificationContent.shouldRunScheduleService(ledger, System.currentTimeMillis())) return null
        val fields = NotificationContent.scheduleFields(ledger, System.currentTimeMillis()) ?: return null
        return schedulePayload(fields)
    }

    private fun post(payload: NotificationPayload) {
        if (!foregroundStarted || !canPostNotification()) return
        if (payload.title == postedTitle && payload.body == postedBody) return
        val notification = buildNotification(payload)
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
            postedTitle = payload.title
            postedBody = payload.body
            activeMode = payload.mode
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
    private fun realtimePayload(state: EarningUiState, paused: Boolean): NotificationPayload {
        val ledger = repository.ledger.value
        // 2026-12-19：实时页的每日工时跟随排期，时薪按账本里的排期配置折算。
        val fields = NotificationContent.fields(
            state,
            ledger?.settings,
            ledger?.schedule ?: WorkSchedule(),
        )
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
        return NotificationPayload(title, body, HomeMode.REALTIME, paused = paused)
    }

    /**
     * 排期模式的通知文案，对应设计文档 12.2 的两行表。
     *
     * 标题固定为「今日已赚 ¥金额」，与实时模式共用 `R.string.notif_title_running`，
     * 两者文案完全相同，不另建一个同义键。
     *
     * 正文按设计文档 6.4 的四态分叉，四态的判定来源是 `ScheduleCalculator.position`，
     * 本类不自己再判一次窗口。正文不出现折合金额，因此「今日已计」不与标题金额做除法校验，
     * 依据设计文档 12.2 第 955 行。
     */
    private fun schedulePayload(fields: ScheduleNotificationFields): NotificationPayload {
        val title = getString(R.string.notif_title_running, fields.todayAmountText)
        val body = when (fields.state) {
            ScheduleCalculator.State.IN_WINDOW -> getString(
                R.string.schedule_notif_body_in_window,
                fields.windowIndex,
                fields.segmentClockText,
                fields.elapsedText,
                fields.hourlyText,
            )

            ScheduleCalculator.State.NOT_STARTED -> getString(
                R.string.schedule_notif_body_not_started,
                fields.windowIndex,
                fields.segmentClockText,
                fields.elapsedText,
                fields.hourlyText,
            )

            ScheduleCalculator.State.ON_BREAK -> getString(
                R.string.schedule_notif_body_on_break,
                fields.windowIndex,
                fields.segmentClockText,
                fields.elapsedText,
                fields.hourlyText,
            )

            ScheduleCalculator.State.FINISHED -> getString(
                R.string.schedule_notif_body_finished,
                fields.elapsedText,
                fields.hourlyText,
            )
        }
        return NotificationPayload(
            title = title,
            body = body,
            mode = HomeMode.SCHEDULE,
            actionsEnabled = false,
        )
    }

    private fun buildNotification(payload: NotificationPayload): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle(payload.title)
            .setContentText(payload.body)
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
        if (payload.actionsEnabled) {
            // 5.3 的实时模式：暂停/继续与结束两个动作按钮。
            builder.addAction(0, pauseActionLabel(payload.paused), actionIntent(if (payload.paused) ACTION_RESUME else ACTION_PAUSE))
            builder.addAction(0, getString(R.string.notif_action_stop), actionIntent(ACTION_STOP))
        }
        // 排期模式不挂任何动作按钮，只保留点击打开应用，见设计文档 12.3。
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

        /**
         * 首页从排期页切回实时页，停止排期模式的前台服务。
         *
         * 与 [ACTION_SERVICE_STOP] 分开命名：前者由引擎的结束会话回调发出，语义是「会话结束」；
         * 本指令语义是「模式切换」，两者都不调用引擎，但日志与排查需要区分，
         * 依据设计文档 12.1 表第 3 行与排期计划书 7 节表第 3 行。
         */
        const val ACTION_MODE_REALTIME: String = "com.realtimesalary.action.MODE_REALTIME"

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
