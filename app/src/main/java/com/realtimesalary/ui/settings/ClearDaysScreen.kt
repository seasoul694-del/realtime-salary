package com.realtimesalary.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.domain.DayClearOutcome
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.ConfirmDialog
import com.realtimesalary.ui.components.DangerActionButton
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.PageHeader
import com.realtimesalary.ui.components.TextAction
import com.realtimesalary.ui.stats.StatsFormat
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 清除指定日期页面，对应计划书第 16 节 2026-12-19 第 4 条。
 *
 * 入口在设置页「清除全部数据」上方。上方切换月份，中间列出当月可清除的日期，点一行勾选或取消勾选，
 * 底部的红色描边按钮执行清除。列表、勾选与警告判定都在 [ClearDaysFormat]，清除规则在
 * [com.realtimesalary.domain.DayDataCleaner]，本文件只负责界面与调用。
 *
 * 实时页有进行中的计时（含暂停）时：所选日期都不在计时范围内则弹普通的二次确认；所选日期含今天
 * 或含这段计时开始之日时，改弹「今日数据仍在记录」的警告，提供「终止并清除」与「知道了」两个按钮。
 * 「终止并清除」先结束本次计时，再清除所选日期。
 *
 * 本页不读墙钟，不新增每秒循环；日期取引擎结构状态里的今天。
 */
@Composable
fun ClearDaysScreen(app: AppState, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ledger by app.ledger.collectAsState()
    val today = remember { app.structure.value.today }
    val zoneId = remember { ZoneId.systemDefault() }
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    var month by rememberSaveable { mutableIntStateOf(today.monthValue) }
    // 勾选的日期键。用列表而不是集合，是因为 rememberSaveable 只能保存可打包进 Bundle 的类型。
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var hint by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    var showWarning by remember { mutableStateOf(false) }

    val period = StatsFormat.MonthPeriod(year, month)
    val current = ledger
    // 今天一行的金额取打开页面或账本变化那一刻的实时读数。本页不读墙钟，不每秒刷新。
    val candidates = remember(current, period, today, zoneId) {
        if (current == null) {
            emptyList()
        } else {
            ClearDaysFormat.candidates(current, period, today, zoneId, System.currentTimeMillis())
        }
    }
    val decimals = remember(current) {
        if (current == null) MoneyFormat.MIN_DECIMALS else ClearDaysFormat.decimals(current)
    }
    val selectedKeys = selected.toSet()

    LaunchedEffect(hint) {
        if (hint != null) {
            delay(2_000L)
            hint = null
        }
    }

    /** 执行清除：[stopFirst] 为真时先结束本次计时。 */
    fun runClear(stopFirst: Boolean) {
        val ledgerNow = app.ledger.value
        val days = ClearDaysFormat.selectedDays(selectedKeys)
        if (ledgerNow == null || days.isEmpty()) return
        clearing = true
        scope.launch {
            if (stopFirst) {
                when (val stopped = app.stop()) {
                    is OperationResult.Failed -> {
                        hint = "终止计时失败：${stopped.message}"
                        clearing = false
                        return@launch
                    }

                    OperationResult.Success -> Unit
                }
            }
            when (val outcome = app.clearDays(days.toSet())) {
                is DayClearOutcome.Cleared -> {
                    selected = emptyList()
                    hint = if (outcome.dayKeys.isEmpty()) "没有可清除的日期" else "已清除 ${outcome.dayKeys.size} 天的数据"
                }

                is DayClearOutcome.Failed -> hint = outcome.message
            }
            clearing = false
        }
    }

    /** 点底部的清除按钮：按所选日期是否落在计时范围内，决定弹普通确认还是警告。 */
    fun requestClear() {
        val ledgerNow = app.ledger.value
        val days = ClearDaysFormat.selectedDays(selectedKeys)
        if (ledgerNow == null || days.isEmpty()) return
        val needsStop = ClearDaysFormat.needsStopWarning(days, ledgerNow, today, zoneId)
        if (needsStop) showWarning = true else showConfirm = true
    }

    fun switchMonth(target: StatsFormat.MonthPeriod) {
        year = target.year
        month = target.month
        selected = emptyList()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        PageHeader(title = "清除指定日期数据", onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))
        MonthSwitcher(
            period = period,
            onPrevious = { switchMonth(period.previous()) },
            onNext = { switchMonth(period.next()) },
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "勾选要清除的日期。当天的排期记录与实时会话记录会一并删除，此操作不可撤销。",
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        if (candidates.isEmpty()) {
            Text(
                text = "本月没有可清除的记录",
                style = AppType.Body,
                color = AppColors.TextWeak,
                modifier = Modifier.padding(top = 16.dp),
            )
        } else {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "共 ${candidates.size} 天",
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                    modifier = Modifier.weight(1f),
                )
                TextAction(
                    text = if (ClearDaysFormat.allSelected(selectedKeys, candidates)) "取消全选" else "全选",
                    onClick = { selected = ClearDaysFormat.toggleAll(selectedKeys, candidates).toList() },
                )
            }
            candidates.forEach { day ->
                ClearDayRow(
                    day = day,
                    selected = day.dayKey in selectedKeys,
                    decimals = decimals,
                    onToggle = { selected = ClearDaysFormat.toggle(selectedKeys, day.dayKey).toList() },
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        DangerActionButton(
            text = if (selectedKeys.isEmpty()) "清除所选日期" else "清除所选 ${selectedKeys.size} 天",
            onClick = { requestClear() },
            modifier = Modifier.fillMaxWidth(),
            enabled = selectedKeys.isNotEmpty() && !clearing,
        )
        if (hint != null) {
            Text(
                text = hint ?: "",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showConfirm) {
        val days = ClearDaysFormat.selectedDays(selectedKeys)
        ConfirmDialog(
            title = "确认清除所选日期",
            message = ClearDaysFormat.confirmMessage(
                count = days.size,
                includesToday = today in days,
            ),
            confirmText = "清除",
            confirmColor = AppColors.Danger,
            onConfirm = {
                showConfirm = false
                runClear(stopFirst = false)
            },
            onDismiss = { showConfirm = false },
        )
    }
    if (showWarning) {
        RecordingWarningDialog(
            onConfirm = {
                showWarning = false
                runClear(stopFirst = true)
            },
            onDismiss = { showWarning = false },
        )
    }
}

/**
 * 警告弹窗：所选日期里有还在记录的日期。
 *
 * 「终止并清除」用危险红，因为会先结束本次计时再删除记录；「知道了」只关闭弹窗，不做任何事。
 * 用 [AlertDialog] 而不复用 [ConfirmDialog]，因为两处文案与按钮语义都不同。
 */
@Composable
private fun RecordingWarningDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "今日数据仍在记录", style = AppType.Title, color = AppColors.TextPrimary)
        },
        text = {
            Text(
                text = "实时页有进行中的计时，所选日期里有还在记录的日期。可以等计时结束后再来清除；" +
                    "也可以现在终止计时，终止后本次记录写入账本，随后连同所选日期一起清除，无法恢复。",
                style = AppType.Body,
                color = AppColors.TextSecondary,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.Danger),
            ) {
                Text(text = "终止并清除", style = AppType.ButtonLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.TextSecondary),
            ) {
                Text(text = "知道了", style = AppType.ButtonLabel)
            }
        },
        containerColor = AppColors.Card,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
    )
}

/** 月份切换，与统计页同一外观：左右各一个 40dp 的箭头按钮，中间是年月。 */
@Composable
private fun MonthSwitcher(
    period: StatsFormat.MonthPeriod,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArrowButton(glyph = "◀", onClick = onPrevious)
        Text(
            text = StatsFormat.monthLabel(period),
            style = AppType.Title,
            color = AppColors.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        ArrowButton(glyph = "▶", onClick = onNext)
    }
}

/** 月份切换的箭头按钮，40dp 触摸区域，箭头字形用 15sp 正文样式。 */
@Composable
private fun ArrowButton(glyph: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = glyph, style = AppType.Body, color = AppColors.TextSecondary)
    }
}

/** 列表的一行：勾选框、日期与星期、右侧金额与工时。点整行切换勾选。 */
@Composable
private fun ClearDayRow(
    day: ClearDaysFormat.ClearDay,
    selected: Boolean,
    decimals: Int,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CheckMark(selected = selected)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = ClearDaysFormat.dateLabel(day),
            style = AppType.Caption,
            color = AppColors.TextPrimary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = ClearDaysFormat.detailText(day, decimals),
            style = AppType.CaptionTnum,
            color = AppColors.TextSecondary,
        )
    }
    Hairline()
}

/**
 * 勾选框：18dp 圆角方块。勾选为深紫填充加主紫描边并带一个主文字色圆点，未勾选为卡片高亮填充加描边。
 * 不引入图标库，与底栏选中圆点同一套表达。
 */
@Composable
private fun CheckMark(selected: Boolean) {
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier = Modifier
            .size(18.dp)
            .clip(shape)
            .background(if (selected) AppColors.PurpleDeep else AppColors.CardHighlight)
            .border(1.dp, if (selected) AppColors.PurplePrimary else AppColors.Outline, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(AppColors.TextPrimary),
            )
        }
    }
}
