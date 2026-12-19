package com.realtimesalary.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.realtimesalary.R
import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.TimerState
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.NavDot
import com.realtimesalary.ui.components.ReverseSymbol
import com.realtimesalary.ui.debug.DebugScreen
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.home.ScheduleHomeScreen
import com.realtimesalary.ui.home.ScheduleHomeText
import com.realtimesalary.ui.home.ScheduleLock
import com.realtimesalary.ui.home.HomeScreen
import com.realtimesalary.ui.schedule.LedgerScheduleActions
import com.realtimesalary.ui.schedule.ScheduleScreen
import com.realtimesalary.ui.settings.ClearDaysScreen
import com.realtimesalary.ui.settings.SettingsScreen
import com.realtimesalary.ui.setup.SetupScreen
import com.realtimesalary.ui.stats.StatsScreen
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** 底部导航的三个入口，对应 4.1 的信息架构。不因排期模式改为四个，依据裁决 E-3。 */
private val TABS: List<String> = listOf("首页", "统计", "设置")

/**
 * 应用根组合，负责五件事：
 * - 启动时调用一次 [AppState.initialize]；
 * - 在 RESUMED 期间每秒调用 [SessionController.tick] 并刷新墙钟，回到前台立即重算一次（9.3、NFR-01）；
 * - 底部导航三个入口与薪资设置页、排期设置页、清除指定日期页、自检页的压栈；
 * - 「首页」在两页之间的切换与切换锁定，对应排期计划书 6.1、6.2 与设计文档 5.1 至 5.5；
 * - 按设置应用窗口标志 [android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON]（FR-09）。
 *
 * 关于每秒循环：排期页与实时页共用 [LaunchedEffect] 里这一个循环，不新增第二个，
 * 依据设计文档 6.2 第 3 条。循环里既推进实时模式的 [SessionController.tick]，
 * 也推进排期页用的墙钟 [AppState.tickWallClock]，两者互不影响。
 */
@Composable
fun RealTimeSalaryApp(app: AppState) {
    val context = LocalContext.current
    val resumed by app.resumed.collectAsState()
    val settings by app.settings.collectAsState()
    val ledger by app.ledger.collectAsState()
    val scope = rememberCoroutineScope()
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showSetup by rememberSaveable { mutableStateOf(false) }
    var showDebug by rememberSaveable { mutableStateOf(false) }
    var showScheduleSetup by rememberSaveable { mutableStateOf(false) }
    var showClearDays by rememberSaveable { mutableStateOf(false) }
    var switchHint by remember { mutableStateOf<String?>(null) }
    var lockDialog by remember { mutableStateOf<LockDialogContent?>(null) }
    var switching by remember { mutableStateOf(false) }

    val homeMode = ledger?.homeMode ?: HomeMode.REALTIME
    val schedule = ledger?.schedule ?: WorkSchedule()
    val scheduleActions = remember(context) {
        LedgerScheduleActions(
            gateway = SalaryRepository.getInstance(context),
            zoneId = ZoneId.systemDefault(),
        )
    }

    LaunchedEffect(Unit) {
        app.initialize()
    }
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        // 立即重算一次，然后每秒刷新；离开 RESUMED 时协程被取消，刷新停止。
        // 同一个循环同时服务实时页的会话 tick 与排期页的墙钟，不重复开第二个循环。
        while (true) {
            app.controller.tick()
            app.tickWallClock()
            delay(1_000L)
        }
    }
    LaunchedEffect(settings.keepScreenOn) {
        WindowFlags.setKeepScreenOn(context, settings.keepScreenOn)
    }
    // 排期的跨日结算与启动补结算（设计文档 4.2 的 S-1、S-4）：首次组合时跑一次，
    // 之后采样日期每变化一次跑一次。回到前台或跨过零点时 dayKey 变化，这里随之触发。
    val structureDayKey by app.structure
        .map { it.dayKey }
        .collectAsState(initial = app.structure.value.dayKey)
    LaunchedEffect(structureDayKey) {
        app.settleScheduleDays()
    }
    LaunchedEffect(switchHint) {
        if (switchHint != null) {
            delay(2_000L)
            switchHint = null
        }
    }

    BackHandler(enabled = showSetup) { showSetup = false }
    BackHandler(enabled = showDebug) { showDebug = false }
    BackHandler(enabled = showScheduleSetup) { showScheduleSetup = false }
    BackHandler(enabled = showClearDays) { showClearDays = false }

    /**
     * 点击底栏「首页」：在实时页与排期页之间切换。
     *
     * 三步顺序固定，依据设计文档 5.2 与 5.5：
     * 1. 判定锁定，被拒绝时弹提示说明原因，不得静默吃掉点击。
     * 2. 先把新的 homeMode 写盘，写盘成功后才切页；失败则停留原页并提示原因。
     * 3. 锁定期间不修改任何计数数据，本函数只写 homeMode 一个字段。
     */
    fun onHomeTabClick() {
        if (switching) return
        val target = if (homeMode == HomeMode.REALTIME) HomeMode.SCHEDULE else HomeMode.REALTIME
        val nowWallMs = System.currentTimeMillis()
        val decision = ScheduleLock.decide(
            target = target,
            // 判定唯一来源是 ScheduleCalculator.position，界面不各写一套。
            position = ScheduleCalculator.position(nowWallMs, schedule),
            realtimeSessionActive = app.engineState.value.timerState != TimerState.IDLE,
            schedule = schedule,
            // 2026-12-19 主人裁决：当天已清除时排期不再计数，工作段内也允许切到实时页。
            todayVoided = ScheduleHomeFormat.isVoided(
                records = ledger?.scheduleDays ?: emptyList(),
                day = Instant.ofEpochMilli(nowWallMs).atZone(ZoneId.systemDefault()).toLocalDate(),
            ),
        )
        when (decision) {
            is ScheduleLock.Decision.Allow -> {
                switching = true
                scope.launch {
                    val outcome = app.saveHomeMode(target)
                    if (!outcome.saved) {
                        switchHint = context.getString(
                            R.string.schedule_switch_failed,
                            outcome.message ?: context.getString(R.string.schedule_unknown_reason),
                        )
                    }
                    switching = false
                }
            }

            is ScheduleLock.Decision.BlockedByRealtimeSession -> {
                lockDialog = LockDialogContent.RealtimeSession
            }

            is ScheduleLock.Decision.BlockedByWorkWindow -> {
                lockDialog = LockDialogContent.WorkWindow(decision)
            }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = AppColors.Background) {
        when {
            showSetup -> SetupScreen(app = app, onBack = { showSetup = false })
            showDebug -> DebugScreen(app = app, onBack = { showDebug = false })
            showScheduleSetup -> ScheduleScreen(
                app = app,
                actions = scheduleActions,
                onBack = { showScheduleSetup = false },
            )
            showClearDays -> ClearDaysScreen(
                app = app,
                onBack = { showClearDays = false },
            )

            else -> Scaffold(
                containerColor = AppColors.Background,
                bottomBar = {
                    BottomBar(
                        selectedIndex = tabIndex,
                        onSelect = { index ->
                            // 三种情形分开处理：
                            // 1. 点非「首页」入口：普通换 Tab，行为与 v0.1.0 一致。
                            // 2. 点在别的 Tab 上的「首页」：先回到首页，不切页。
                            //    这一步不能省，否则停在统计页点「首页」会去切页而不回首页。
                            // 3. 已经在首页上再点「首页」：在实时页与排期页之间切换，走切换锁定。
                            when {
                                index != 0 -> tabIndex = index
                                tabIndex != 0 -> tabIndex = 0
                                else -> onHomeTabClick()
                            }
                        },
                        homeHasTwoPages = true,
                    )
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    when (tabIndex) {
                        0 -> if (homeMode == HomeMode.SCHEDULE) {
                            ScheduleHomeScreen(
                                app = app,
                                onOpenSetup = { showSetup = true },
                                onOpenScheduleSetup = { showScheduleSetup = true },
                            )
                        } else {
                            HomeScreen(app = app, onOpenSetup = { showSetup = true })
                        }

                        1 -> StatsScreen(app = app)
                        else -> SettingsScreen(
                            app = app,
                            onOpenDebug = { showDebug = true },
                            onOpenScheduleSetup = { showScheduleSetup = true },
                            onOpenSetup = { showSetup = true },
                            onOpenClearDays = { showClearDays = true },
                        )
                    }
                    // 切换失败或写盘失败的轻提示，2 秒后自动消失，沿用 4.2 第 10 项的提示区口径。
                    val hint = switchHint
                    if (hint != null) {
                        SwitchHint(text = hint)
                    }
                }
            }
        }
    }

    lockDialog?.let { content ->
        SwitchLockDialog(content = content, onDismiss = { lockDialog = null })
    }
}

/** 切换锁定的弹窗内容，两种拒绝原因各一份文案，依据设计文档 5.3 的两个方向。 */
private sealed interface LockDialogContent {

    /** 实时页有进行中的会话。 */
    data object RealtimeSession : LockDialogContent

    /** 排期页当前落在第 N 段的工作时间内。 */
    data class WorkWindow(val decision: ScheduleLock.Decision.BlockedByWorkWindow) : LockDialogContent
}

/**
 * 切换锁定的提示弹窗。
 *
 * 只有一个「知道了」按钮，不提供跳转出口，更不提供「结束今日」，依据设计文档 5.5 第 3 条
 * 「排期页不提供「结束今日」出口，也不得在提示里给出这个出口」。
 *
 * 用 [AlertDialog] 而不是复用 [com.realtimesalary.ui.components.ConfirmDialog]：后者是二次确认语义，
 * 带「取消」按钮，本提示只需一个确认按钮，语义不同。配色仍只取 4.6.2 的 12 个色值。
 */
@Composable
private fun SwitchLockDialog(content: LockDialogContent, onDismiss: () -> Unit) {
    val title = when (content) {
        is LockDialogContent.RealtimeSession -> stringResource(R.string.schedule_lock_realtime_title)
        is LockDialogContent.WorkWindow -> stringResource(R.string.schedule_lock_window_title)
    }
    val message = when (content) {
        is LockDialogContent.RealtimeSession -> stringResource(R.string.schedule_lock_realtime_message)
        is LockDialogContent.WorkWindow -> {
            val decision = content.decision
            val start = ScheduleHomeText.timeOfDay(decision.startMinute)
            val end = ScheduleHomeText.timeOfDay(decision.endMinute)
            if (ScheduleLock.endsNextDay(decision)) {
                stringResource(
                    R.string.schedule_lock_window_message_cross,
                    decision.windowIndex,
                    start,
                    end,
                )
            } else {
                stringResource(
                    R.string.schedule_lock_window_message,
                    decision.windowIndex,
                    "$start - $end",
                )
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, style = AppType.Title, color = AppColors.TextPrimary) },
        text = { Text(text = message, style = AppType.Body, color = AppColors.TextSecondary) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.PurplePrimary),
            ) {
                Text(text = stringResource(R.string.schedule_lock_acknowledge), style = AppType.ButtonLabel)
            }
        },
        containerColor = AppColors.Card,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
    )
}

/** 切换结果的轻提示，浮在内容区底部中央。 */
@Composable
private fun SwitchHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 24.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            text = text,
            style = AppType.Caption,
            color = AppColors.PurpleLight,
            modifier = Modifier
                .background(AppColors.CardHighlight)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/**
 * 底部导航：三个入口，首页、统计、设置。
 *
 * 不引入图标库，选中态用主紫圆点与主紫文字表达，未选中态用弱文字。
 *
 * 「首页」文案右侧带逆转符号，表示该按钮下辖实时页与排期页两页，依据排期计划书 6.1 表第 2 行
 * 与设计文档 5.1。符号颜色跟选中态走：选中主紫、未选中弱文字，不出现蒂芙尼绿。
 *
 * @param homeHasTwoPages 恒为 true，保留参数是为了让「首页下辖两页」这件事在调用处可见。
 */
@Composable
private fun BottomBar(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    homeHasTwoPages: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(AppColors.Background)
            .navigationBarsPadding(),
    ) {
        Hairline()
        Row(modifier = Modifier.fillMaxWidth().height(56.dp)) {
            TABS.forEachIndexed { index, label ->
                val selected = index == selectedIndex
                val contentColor = if (selected) AppColors.PurplePrimary else AppColors.TextWeak
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { onSelect(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    NavDot(selected = selected)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = label,
                            style = AppType.Caption,
                            color = contentColor,
                        )
                        if (index == 0 && homeHasTwoPages) {
                            Spacer(modifier = Modifier.width(4.dp))
                            val description = stringResource(R.string.schedule_home_toggle_description)
                            ReverseSymbol(
                                tint = contentColor,
                                modifier = Modifier.semanticsDescription(description),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 给无文字图形补一条无障碍说明，读屏时能读出这个符号的含义。 */
private fun Modifier.semanticsDescription(description: String): Modifier =
    this.semantics { contentDescription = description }
