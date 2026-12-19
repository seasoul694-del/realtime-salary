package com.realtimesalary.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.HomeStructure
import com.realtimesalary.ui.components.ConfirmDialog
import com.realtimesalary.ui.components.EndActionButton
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.MetricColumn
import com.realtimesalary.ui.components.MultiplierChip
import com.realtimesalary.ui.components.MultiplierTag
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 首页，对应计划书 4.2 的十项。
 *
 * 订阅粒度：本函数只订阅每秒不变的结构状态 [HomeStructure] 与设置；
 * 主金额、累计行、计时器、进度条、概览卡、倍率胶囊等数值分别由各自的私有可组合项
 * 订阅 [AppState.engineState]，每秒只让这些叶子重组，对应 9.3 与 M3 任务书第 5 条。
 */
@Composable
fun HomeScreen(
    app: AppState,
    onOpenSetup: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val structure by app.structure.collectAsState()
    val settings by app.settings.collectAsState()
    // 2026-12-19：每日工时跟随排期，按当日生效的工时折算，见 RateCalculator.effectiveDailyHours。
    val ledger by app.ledger.collectAsState()
    val schedule = ledger?.schedule ?: WorkSchedule()
    val rates = remember(settings, schedule, structure.dayKey) {
        validatedRates(settings, schedule, structure.today)
    }
    var primaryIsToday by rememberSaveable { mutableStateOf(false) }
    var showStopConfirm by remember { mutableStateOf(false) }
    var localHint by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(modifier = Modifier.height(6.dp))
        TopInfoRow(structure = structure)
        Spacer(modifier = Modifier.height(14.dp))
        MainAmountBlock(
            app = app,
            primaryIsToday = primaryIsToday,
            onTogglePriority = {
                primaryIsToday = !primaryIsToday
                localHint = if (primaryIsToday) "已切换为今日累计优先" else "已切换为本次已赚优先"
            },
        )
        Spacer(modifier = Modifier.height(6.dp))
        CumulativeRow(app = app)
        Spacer(modifier = Modifier.height(14.dp))
        TimerText(app = app)
        Spacer(modifier = Modifier.height(12.dp))
        ProgressBlock(app = app)
        Spacer(modifier = Modifier.height(20.dp))
        MultiplierBlock(app = app)
        Spacer(modifier = Modifier.height(16.dp))
        OverviewCard(app = app)
        Spacer(modifier = Modifier.height(16.dp))
        ActionRow(
            app = app,
            rates = rates,
            timerState = structure.timerState,
            onOpenSetup = onOpenSetup,
            onRequestStop = { showStopConfirm = true },
            onHint = { localHint = it },
        )
        if (rates == null) {
            Text(
                text = "尚未设置有效薪资，先完成薪资设置再开始计时",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        structure.clockWarning?.let { warning ->
            Text(
                text = "时钟提示：$warning",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(modifier = Modifier.height(20.dp))
        TodayRecordsBlock(app = app)
        HintArea(app = app, localHint = localHint, onLocalHintConsumed = { localHint = null })
        Spacer(modifier = Modifier.height(20.dp))
    }

    if (showStopConfirm) {
        ConfirmDialog(
            title = "结束本次计时",
            message = "结束后本次会话写入账本，不能再继续累加。",
            confirmText = "结束",
            onConfirm = {
                showStopConfirm = false
                scope.launch {
                    val result = app.stop()
                    if (result is OperationResult.Failed) localHint = result.message
                }
            },
            onDismiss = { showStopConfirm = false },
        )
    }
}

/**
 * 4.2 第 1 项：左侧日期与星期。
 *
 * 2026-12-19 主人裁决：右侧的薪资模式胶囊去掉，薪资设置入口移到设置页「排期设置」上方，
 * 见 `docs/项目计划书.md` 第 16 节 2026-12-19 第 1 条。薪资未通过校验时的引导仍由
 * [ActionRow] 的「设置薪资」按钮负责。
 */
@Composable
private fun TopInfoRow(structure: HomeStructure) {
    Text(
        text = HomeFormat.dateLabel(structure.today),
        style = AppType.Caption,
        color = AppColors.TextSecondary,
    )
}

/**
 * 4.2 第 2 项：主金额 48sp 等宽数字，前缀货币符号。
 * 交互约定：长按可在本次已赚与今日累计之间切换显示优先级。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MainAmountBlock(
    app: AppState,
    primaryIsToday: Boolean,
    onTogglePriority: () -> Unit,
) {
    val state by app.engineState.collectAsState()
    val (_, _, rates) = collectRates(app)
    val decimals = rates?.decimals ?: state.decimals
    val amountText = HomeFormat.mainAmount(
        timerState = state.timerState,
        primaryIsToday = primaryIsToday,
        sessionAmount = state.sample.sessionAmount,
        todayAmount = state.sample.todayAmount,
        decimals = decimals,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = {}, onLongClick = onTogglePriority)
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = HomeFormat.mainAmountLabel(primaryIsToday),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = HomeFormat.YUAN,
                style = AppType.Title,
                color = AppColors.TextPrimary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = amountText,
                style = AppType.MainAmount,
                color = AppColors.TextPrimary,
                maxLines = 1,
            )
        }
        Text(
            text = "长按切换显示优先级",
            style = AppType.Caption,
            color = AppColors.TextWeak,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 4.2 第 3 项：左侧今日累计金额，右侧标准时薪，字号小于主金额。
 *
 * 2026-12-19 主人裁决：实时页用于补全临时工作。「今日累计」仍只算实时会话；排期启用且今天已有
 * 排期记录时，下面另起一行显示排期今日已记的金额，两个数在统计页相加。
 */
@Composable
private fun CumulativeRow(app: AppState) {
    val state by app.engineState.collectAsState()
    val (_, _, rates) = collectRates(app)
    val decimals = rates?.decimals ?: 2
    val hourly = rates?.hourlyRate ?: 0.0
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(text = "今日累计 ", style = AppType.Caption, color = AppColors.TextSecondary)
            Text(
                text = HomeFormat.money(state.sample.todayAmount, decimals),
                style = AppType.CaptionTnum,
                color = AppColors.TextPrimary,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(text = "标准时薪 ", style = AppType.Caption, color = AppColors.TextSecondary)
            Text(
                text = HomeFormat.money(hourly, decimals),
                style = AppType.CaptionTnum,
                color = AppColors.TextSecondary,
            )
        }
        if (state.sample.scheduleTodayElapsedMs > 0L || state.sample.scheduleTodayAmount > 0.0) {
            Text(
                text = "排期今日已记 ${HomeFormat.money(state.sample.scheduleTodayAmount, decimals)}",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** 4.2 第 4 项：计时器 HH:MM:SS，32sp 等宽数字，使用主紫色。 */
@Composable
private fun TimerText(app: AppState) {
    val state by app.engineState.collectAsState()
    Text(
        text = HomeFormat.clock(state.sample.sessionElapsedMs),
        style = AppType.Timer,
        color = AppColors.PurplePrimary,
    )
}

/**
 * 4.2 第 5 项：今日进度条与完成百分比。
 *
 * 加班段原要求用蒂芙尼绿，与 4.6.3 的绿色三处限定冲突，未裁决前加班段与常规段同为
 * [AppColors.PurplePrimary]，完成百分比用 [AppColors.PurpleLight]，不使用绿色。
 */
@Composable
private fun ProgressBlock(app: AppState) {
    val state by app.engineState.collectAsState()
    val (_, hours) = collectRates(app)
    // 2026-12-19 主人裁决：排期启用时，今日进度按「排期已计加手动已计」合计。
    val todayElapsedMs = state.sample.todayElapsedMs + state.sample.scheduleTodayElapsedMs
    val fraction = HomeFormat.progressFraction(todayElapsedMs, hours)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(AppColors.CardHighlight),
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(AppColors.PurplePrimary),
            )
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "今日进度 ${HomeFormat.hoursMinutes(todayElapsedMs)} / " +
                HomeFormat.targetHours(hours),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = HomeFormat.percentText(todayElapsedMs, hours),
            style = AppType.CaptionTnum,
            color = AppColors.PurpleLight,
        )
    }
}

/** 4.2 第 6 项：四个倍率胶囊，1.0、1.5、2.0、3.0，选中项为深紫填充加紫描边。 */
@Composable
private fun MultiplierBlock(app: AppState) {
    val structure by app.structure.collectAsState()
    val scope = rememberCoroutineScope()
    Text(text = "当天倍率", style = AppType.Caption, color = AppColors.TextSecondary)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (value in SessionEngine.ALLOWED_MULTIPLIERS) {
            MultiplierChip(
                text = HomeFormat.multiplierLabel(value),
                selected = structure.multiplier == value,
                onClick = { scope.launch { app.setMultiplier(value) } },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 4.2 第 7 项：今日概览卡，三列数值加“还差”与完成百分比。 */
@Composable
private fun OverviewCard(app: AppState) {
    val state by app.engineState.collectAsState()
    val (_, hours, rates) = collectRates(app)
    val decimals = rates?.decimals ?: 2
    val hourly = rates?.hourlyRate ?: 0.0
    val targetAmount = hourly * hours
    // 2026-12-19 主人裁决：排期启用时，已工作、还差与已完成都按「排期加手动」合计。
    val todayElapsedMs = state.sample.todayElapsedMs + state.sample.scheduleTodayElapsedMs
    val todayAmount = state.sample.todayAmount + state.sample.scheduleTodayAmount
    val remaining = HomeFormat.remainingAmount(targetAmount, todayAmount)
    SectionCard {
        Row(modifier = Modifier.fillMaxWidth()) {
            MetricColumn(
                label = "已工作",
                value = HomeFormat.hoursMinutes(todayElapsedMs),
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "今日目标",
                value = HomeFormat.targetHours(hours),
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "目标金额",
                value = HomeFormat.money(targetAmount, decimals),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Hairline()
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "还差 ${HomeFormat.money(remaining, decimals)}",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "已完成 ${HomeFormat.percentText(todayElapsedMs, hours)}",
                style = AppType.CaptionTnum,
                color = AppColors.PurpleLight,
            )
        }
    }
}

/**
 * 4.2 第 8 项：操作按钮行。
 *
 * 未开始显示“开始工作”；计时中显示“暂停”主操作与“结束”描边次要操作；
 * 暂停状态主按钮为“继续”。设置未通过 3.8 校验时主按钮改为进入薪资设置页。
 */
@Composable
private fun ActionRow(
    app: AppState,
    rates: RateCalculator.DerivedRates?,
    timerState: TimerState,
    onOpenSetup: () -> Unit,
    onRequestStop: () -> Unit,
    onHint: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    if (rates == null) {
        PrimaryActionButton(
            text = "设置薪资",
            onClick = onOpenSetup,
            modifier = Modifier.fillMaxWidth(),
        )
        return
    }
    when (timerState) {
        TimerState.IDLE -> PrimaryActionButton(
            text = "开始工作",
            onClick = {
                scope.launch {
                    val result = app.start()
                    if (result is OperationResult.Failed) onHint(result.message)
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        TimerState.RUNNING -> Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PrimaryActionButton(
                text = "暂停",
                onClick = {
                    scope.launch {
                        val result = app.pause()
                        if (result is OperationResult.Failed) onHint(result.message)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            EndActionButton(
                text = "结束",
                onClick = onRequestStop,
                modifier = Modifier.weight(1f),
            )
        }

        TimerState.PAUSED -> Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PrimaryActionButton(
                text = "继续",
                onClick = {
                    scope.launch {
                        val result = app.resume()
                        if (result is OperationResult.Failed) onHint(result.message)
                    }
                },
                modifier = Modifier.weight(1f),
            )
            EndActionButton(
                text = "结束",
                onClick = onRequestStop,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 4.2 第 9 项：今日记录三条，进行中的一条用紫色高亮。 */
@Composable
private fun TodayRecordsBlock(app: AppState) {
    val structure by app.structure.collectAsState()
    val ledger by app.ledger.collectAsState()
    val (_, _, rates) = collectRates(app)
    val decimals = rates?.decimals ?: 2
    val records = remember(ledger, structure.dayKey, decimals) {
        HomeFormat.todayRecords(
            sessions = ledger?.sessions ?: emptyList(),
            today = structure.today,
            zoneId = ZoneId.systemDefault(),
            decimals = decimals,
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = "今日记录", style = AppType.Caption, color = AppColors.TextSecondary)
        Spacer(modifier = Modifier.weight(1f))
        Text(text = "最多显示三条", style = AppType.Caption, color = AppColors.TextWeak)
    }
    if (records.isEmpty()) {
        Text(
            text = "今日还没有记录",
            style = AppType.Body,
            color = AppColors.TextWeak,
            modifier = Modifier.padding(top = 10.dp),
        )
        return
    }
    Column(modifier = Modifier.padding(top = 4.dp)) {
        records.forEach { record ->
            TodayRecordRow(record = record)
        }
    }
}

@Composable
private fun TodayRecordRow(record: HomeFormat.TodayRecord) {
    val rowColor = if (record.inProgress) AppColors.PurplePrimary else AppColors.TextPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "${record.startText} - ${record.endText}",
            style = AppType.CaptionTnum,
            color = if (record.inProgress) AppColors.PurplePrimary else AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        MultiplierTag(text = record.multiplierText)
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = record.amountText,
            style = AppType.CaptionTnum,
            color = rowColor,
        )
    }
}

/**
 * 4.2 第 10 项：提示区，切换倍率等操作显示 2 秒轻提示。
 *
 * 引擎自己写入的提示通过 [AppState.consumeNotice] 取走并清空，避免同一提示重复显示；
 * 界面内部的提示（长按切换优先级、操作失败原因）由 [localHint] 传入。
 */
@Composable
private fun HintArea(
    app: AppState,
    localHint: String?,
    onLocalHintConsumed: () -> Unit,
) {
    val structure by app.structure.collectAsState()
    var visibleText by remember { mutableStateOf<String?>(null) }
    // 引擎的提示一到就取走并显示。取走后 structure.notice 立刻变空，本效果会被重启，
    // 所以「2 秒后消失」不放在这里，放在下面只跟 visibleText 走的效果里。
    // 2026-12-19 修复：此前计时中一次心跳或暂停会把 notice 清空并取消计时，提示就一直挂在屏幕上。
    LaunchedEffect(structure.notice) {
        val notice = structure.notice ?: return@LaunchedEffect
        visibleText = notice
        app.consumeNotice()
    }
    LaunchedEffect(localHint) {
        val hint = localHint ?: return@LaunchedEffect
        visibleText = hint
        onLocalHintConsumed()
    }
    LaunchedEffect(visibleText) {
        if (visibleText == null) return@LaunchedEffect
        delay(2_000L)
        visibleText = null
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(34.dp),
        contentAlignment = Alignment.Center,
    ) {
        val text = visibleText
        if (text != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(AppColors.CardHighlight)
                    .border(1.dp, AppColors.Outline, RoundedCornerShape(percent = 50))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(text = text, style = AppType.Caption, color = AppColors.PurpleLight)
            }
        }
    }
}

/**
 * 首页用到的设置与折算值：账本设置、当日生效的每日工时、折算结果。解构顺序同此。
 *
 * 2026-12-19 主人裁决「实时页的每日工时跟随排期」：[hours] 取 [RateCalculator.effectiveDailyHours]，
 * 折算走 [RateCalculator.validateForDate]，因此今日目标、目标金额、进度条与标准时薪都随排期的工作时段变化。
 */
private data class HomeRates(
    val settings: SalarySettings,
    val hours: Double,
    val rates: RateCalculator.DerivedRates?,
)

/**
 * 读取当前设置、排期与当日工时并折算，三者任一变化时才重新计算。
 *
 * 采样日取引擎结构状态里的今天，只读当前值、不新增订阅；跨过零点后日期变化，自然触发重算。
 */
@Composable
private fun collectRates(app: AppState): HomeRates {
    val settings by app.settings.collectAsState()
    val ledger by app.ledger.collectAsState()
    val schedule = ledger?.schedule ?: WorkSchedule()
    val today = app.structure.value.today
    return remember(settings, schedule, today) {
        HomeRates(
            settings = settings,
            hours = RateCalculator.effectiveDailyHours(settings, schedule, today),
            rates = validatedRates(settings, schedule, today),
        )
    }
}

private fun validatedRates(
    settings: SalarySettings,
    schedule: WorkSchedule,
    today: LocalDate,
): RateCalculator.DerivedRates? =
    (RateCalculator.validateForDate(settings, schedule, today) as? RateCalculator.SettingsValidation.Accepted)?.rates
