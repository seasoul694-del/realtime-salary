package com.realtimesalary.ui.schedule

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.R
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.ConfirmDialog
import com.realtimesalary.ui.components.DangerTextAction
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.ModeSegmentedRow
import com.realtimesalary.ui.components.PageHeader
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.components.SelectChip
import com.realtimesalary.ui.home.HomeFormat
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlinx.coroutines.launch

/**
 * 排期设置页，对应排期计划书 6.4 的六项与设计文档 7.1 至 7.4。
 *
 * 六项的落点：
 * 1. 段数选择：横向可滚动的 1 至 6 段胶囊，对应计划书原文「横向滚动的数字选择，1 至 6 段」。
 * 2. 与 3. 每段上下班时间：两行 [TimeFieldRow]，点按读数弹出 [TimeWheelDialog] 上下滚动选择，
 *    5 分钟一档；下班时刻早于上班时刻时标注「次日」。
 * 4. 每段倍率：复用 [ModeSegmentedRow] 的四段按钮，1.0、1.5、2.0、3.0。
 * 5. 折算预览卡：W、H_eff、每秒跳动、d、当日窗口全额，另把含倍率满额分列并标注为参考。
 * 6. 保存：校验通过后先结算到修改时刻，再写回配置。
 *
 * 页底另设「今日作废」入口，二次确认文案写明当日已记录的金额将被删除。
 * 本页不提供「结束今日」按钮，依据裁决 E-3 与设计文档 5.5 第 3、4 条。
 *
 * v0.3.0 起，页头下方另有日期类型切换「工作日」「周末」两套。当前显示哪一套由界面层的
 * [editingWeekend] 记录，不进草稿，避免编辑周末时误改工作日。两套在草稿里并存，保存时一起写入。
 * 周末一套另有「周末单独设置」开关：关闭时周末沿用工作日，周末页的时间编辑置灰不可点；
 * 打开且 0 段时表示周末不工作，此时仍可保存。
 *
 * 视觉约束按排期计划书 6.5：颜色只取 [AppColors] 的 12 个色值，字号只取 [AppType]；
 * 本页不出现蒂芙尼绿，保存用主紫填充，作废用危险红，两处都不碰绿色。
 *
 * 本页只写草稿，点保存才经 [ScheduleActions] 落盘，因此编辑途中随时可以返回而不留下半套配置。
 */
@Composable
fun ScheduleScreen(
    app: AppState,
    actions: ScheduleActions,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val settings by app.settings.collectAsState()
    val ledger by app.ledger.collectAsState()
    val scope = rememberCoroutineScope()

    var draft by remember { mutableStateOf<ScheduleDraft?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmVoid by remember { mutableStateOf(false) }
    var editingWeekend by remember { mutableStateOf(false) }
    // 时间滚轮弹窗的请求：哪一段、上班或下班、打开时的当前分钟数。null 表示弹窗未打开。
    var wheelRequest by remember { mutableStateOf<TimeWheelRequest?>(null) }

    // 账本异步载入，第一次拿到排期配置时初始化草稿；之后不再覆盖用户正在编辑的内容。
    val savedSchedule = ledger?.schedule
    LaunchedEffect(savedSchedule) {
        if (draft == null) {
            draft = ScheduleDraft.fromSchedule(savedSchedule ?: WorkSchedule())
        }
    }
    LaunchedEffect(hint) {
        if (hint != null) {
            kotlinx.coroutines.delay(2_000L)
            hint = null
        }
    }

    val current = draft
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        PageHeader(title = stringResource(R.string.schedule_title), onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))
        if (current == null) {
            return@Column
        }
        val preview = remember(current, settings, editingWeekend) {
            ScheduleFormat.preview(current, settings, editingWeekend)
        }
        // 当前页的编辑是否可用：工作日页始终可用；周末页只有打开「周末单独设置」后可用。
        val editingEnabled = !editingWeekend || current.weekendEnabled
        val shownWindows = current.displayedWindows(editingWeekend)

        // 日期类型切换：工作日一套、周末一套，切换只改变下方编辑哪一套。
        Text(
            text = stringResource(R.string.schedule_daytype_label),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        ModeSegmentedRow(
            labels = listOf(
                stringResource(R.string.schedule_daytype_weekday),
                stringResource(R.string.schedule_daytype_weekend),
            ),
            selectedIndex = if (editingWeekend) 1 else 0,
            onSelect = { position -> editingWeekend = position == 1 },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.schedule_daytype_hint),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )

        // 周末页顶部：是否单独设置。关闭时周末沿用工作日，下面的周末编辑置灰。
        if (editingWeekend) {
            Spacer(modifier = Modifier.height(16.dp))
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.schedule_weekend_toggle),
                        style = AppType.Body,
                        color = AppColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = current.weekendEnabled,
                        onCheckedChange = { checked -> draft = current.copy(weekendEnabled = checked) },
                        colors = weekendSwitchColors(),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(16.dp))

        // 第 1 项：段数选择，工作日 1 至 6 段，周末另含 0 段（不工作）。
        Text(
            text = stringResource(R.string.schedule_count_label),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        CountSelector(
            count = shownWindows.size,
            weekend = editingWeekend,
            enabled = editingEnabled,
            onSelect = { value -> draft = current.withCount(value, editingWeekend) },
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = if (editingWeekend && current.weekendEnabled && current.weekendWindows.isEmpty()) {
                stringResource(R.string.schedule_weekend_empty_hint)
            } else {
                stringResource(R.string.schedule_count_hint)
            },
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )

        // 顺序提示。计划书 8.2 的六条拒绝情形里没有「顺序」，因此这里只提示不阻断保存。
        if (editingEnabled && !ScheduleFormat.isAscendingByStart(current.toSchedule(), editingWeekend)) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.schedule_order_hint),
                style = AppType.Caption,
                color = AppColors.PurpleLight,
            )
        }

        // 第 2 至 4 项：逐段编辑上班、下班与倍率。
        shownWindows.forEachIndexed { index, window ->
            Spacer(modifier = Modifier.height(16.dp))
            SegmentEditor(
                index = index,
                window = window,
                enabled = editingEnabled,
                onPickStart = { wheelRequest = TimeWheelRequest(index, isEnd = false, initialMinute = window.startMinute) },
                onPickEnd = { wheelRequest = TimeWheelRequest(index, isEnd = true, initialMinute = window.endMinute) },
                onMultiplier = { value -> draft = current.withMultiplier(index, value, editingWeekend) },
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        // 第 5 项：折算预览卡。
        PreviewCard(preview = preview)

        // 第 6 项：保存。校验不通过时按钮不可点，下方给出与 8.2 原文一致的拒绝原因。
        Spacer(modifier = Modifier.height(20.dp))
        PrimaryActionButton(
            text = stringResource(R.string.schedule_save),
            onClick = {
                if (saving) {
                    return@PrimaryActionButton
                }
                saving = true
                scope.launch {
                    when (val result = actions.save(current)) {
                        // 保存成功后返回上一页，与薪资设置页同一套交互。
                        // 「排期已保存」的轻提示由首页第 10 项负责，不在本页停留展示。
                        is ScheduleSaveResult.Saved -> onBack()

                        is ScheduleSaveResult.Failed -> {
                            hint = context.getString(
                                R.string.schedule_save_failed,
                                result.message ?: context.getString(R.string.schedule_unknown_reason),
                            )
                            saving = false
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = preview.canSave && !saving,
        )
        if (preview.errorText != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = context.getString(R.string.schedule_cannot_save, preview.errorText),
                style = AppType.Caption,
                color = AppColors.TextPrimary,
            )
        }
        if (hint != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = hint ?: "",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
            )
        }

        // 页底的今日作废入口。危险红只用于破坏性操作，符合计划书 4.6.3 的限定。
        Spacer(modifier = Modifier.height(24.dp))
        Hairline()
        Spacer(modifier = Modifier.height(12.dp))
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            DangerTextAction(
                text = stringResource(R.string.schedule_void_entry),
                onClick = { confirmVoid = true },
            )
        }
        Text(
            text = stringResource(R.string.schedule_void_caption),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(24.dp))
    }

    if (confirmVoid) {
        ConfirmDialog(
            title = stringResource(R.string.schedule_void_dialog_title),
            message = stringResource(R.string.schedule_void_dialog_message),
            confirmText = stringResource(R.string.schedule_void_confirm),
            confirmColor = AppColors.Danger,
            onConfirm = {
                confirmVoid = false
                scope.launch {
                    hint = when (val result = actions.voidToday()) {
                        is ScheduleVoidResult.Voided ->
                            context.getString(R.string.schedule_void_succeeded)

                        is ScheduleVoidResult.Failed -> context.getString(
                            R.string.schedule_void_failed,
                            result.message ?: context.getString(R.string.schedule_unknown_reason),
                        )
                    }
                }
            },
            onDismiss = { confirmVoid = false },
        )
    }

    wheelRequest?.let { request ->
        TimeWheelDialog(
            title = stringResource(
                if (request.isEnd) R.string.schedule_time_picker_end_title else R.string.schedule_time_picker_start_title,
                request.index + 1,
            ),
            isEnd = request.isEnd,
            initialMinute = request.initialMinute,
            onConfirm = { minute ->
                current?.let { base ->
                    draft = if (request.isEnd) {
                        base.withEnd(request.index, minute, editingWeekend)
                    } else {
                        base.withStart(request.index, minute, editingWeekend)
                    }
                }
                wheelRequest = null
            },
            onDismiss = { wheelRequest = null },
        )
    }
}

/** 时间滚轮弹窗的一次请求，只记录界面层需要的信息，不改动草稿。 */
private data class TimeWheelRequest(val index: Int, val isEnd: Boolean, val initialMinute: Int)

/**
 * 第 1 项：段数选择。工作日 1 至 6 段；周末多一个 0 段选项，文案为「不工作」。
 *
 * 一排横向可滚动的胶囊，直接复用既有 [SelectChip]，不新增控件。六个胶囊在窄屏上排不下时
 * 可横向滚动，对应计划书原文「横向滚动的数字选择」。
 */
@Composable
private fun CountSelector(
    count: Int,
    weekend: Boolean,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val values = if (weekend) {
        ScheduleDraft.MIN_WEEKEND_WINDOWS..ScheduleRules.MAX_WINDOWS
    } else {
        ScheduleDraft.MIN_WINDOWS..ScheduleRules.MAX_WINDOWS
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (value in values) {
            SelectChip(
                text = if (value == 0) {
                    stringResource(R.string.schedule_count_option_none)
                } else {
                    stringResource(R.string.schedule_count_option, value)
                },
                selected = value == count,
                onClick = { if (enabled) onSelect(value) },
                enabled = enabled,
            )
        }
    }
}

/**
 * 第 2 至 4 项的一段编辑卡：段号、上班、下班、倍率。
 *
 * 上班与下班各是一行 [TimeFieldRow]，点按读数弹出 [TimeWheelDialog]，上下滑动滚轮选择后点确定，
 * 结果经 [ScheduleDraft.withStart]、[ScheduleDraft.withEnd] 写回当前编辑的一套草稿。
 * 小时与分钟的可选值、合成规则见 [TimeWheelRules]；周末未启用时两行置灰不可点。
 * 下班时刻早于上班时刻时，段号右侧显示「次日 02:00」这类标签。
 */
@Composable
private fun SegmentEditor(
    index: Int,
    window: ScheduleWindow,
    enabled: Boolean,
    onPickStart: () -> Unit,
    onPickEnd: () -> Unit,
    onMultiplier: (Double) -> Unit,
) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.schedule_segment_title, index + 1),
                style = AppType.Body,
                color = AppColors.TextPrimary,
            )
            if (window.crossesMidnight) {
                Spacer(modifier = Modifier.width(8.dp))
                NextDayTag(endMinute = window.endMinute)
            }
        }

        TimeFieldRow(
            title = stringResource(R.string.schedule_start_label),
            valueText = ScheduleFormat.timeLabel(window.startMinute),
            hint = stringResource(R.string.schedule_time_step_hint),
            enabled = enabled,
            onClick = onPickStart,
        )
        TimeFieldRow(
            title = stringResource(R.string.schedule_end_label),
            valueText = ScheduleFormat.timeLabel(window.endMinute),
            hint = if (window.crossesMidnight) {
                stringResource(R.string.schedule_cross_midnight_hint)
            } else {
                null
            },
            enabled = enabled,
            onClick = onPickEnd,
        )

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.schedule_multiplier_label),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        ModeSegmentedRow(
            labels = ScheduleRules.MULTIPLIERS.map { HomeFormat.multiplierLabel(it) },
            selectedIndex = ScheduleRules.MULTIPLIERS.indexOf(window.multiplier).coerceAtLeast(0),
            onSelect = { position -> onMultiplier(ScheduleRules.MULTIPLIERS[position]) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        )
    }
}

/** 跨午夜的「次日 hh:mm」标签，浅紫文字，不做成胶囊以免与倍率胶囊混淆。 */
@Composable
private fun NextDayTag(endMinute: Int) {
    Text(
        text = stringResource(R.string.schedule_next_day_time, ScheduleFormat.timeLabel(endMinute)),
        style = AppType.Caption,
        color = AppColors.PurpleLight,
    )
}

/**
 * 第 5 项：折算预览卡，字段与设计文档 7.3 表的六行一一对应。
 *
 * 当日窗口全额与含倍率满额分列，前者是主口径且恒等于 D，后者只作参考，
 * 依据设计文档 2.8 与 7.3 末段。
 */
@Composable
private fun PreviewCard(preview: ScheduleFormat.SchedulePreview) {
    val placeholder = stringResource(R.string.schedule_preview_placeholder)
    SectionCard {
        Text(
            text = stringResource(R.string.schedule_preview_title),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.height(10.dp))
        PreviewRow {
            PreviewCell(
                label = stringResource(R.string.schedule_preview_window),
                value = preview.windowText,
            )
            PreviewCell(
                label = stringResource(R.string.schedule_preview_hourly),
                value = preview.hourlyText ?: placeholder,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        PreviewRow {
            PreviewCell(
                label = stringResource(R.string.schedule_preview_per_second),
                value = preview.perSecondText ?: placeholder,
            )
            PreviewCell(
                label = stringResource(R.string.schedule_preview_decimals),
                value = if (preview.decimalsIsAdaptive) {
                    stringResource(R.string.schedule_preview_decimals_adaptive, preview.decimals)
                } else {
                    stringResource(R.string.schedule_preview_decimals_fixed, preview.decimals)
                },
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        PreviewRow {
            PreviewCell(
                label = stringResource(R.string.schedule_preview_full_day),
                value = preview.fullDayText ?: placeholder,
            )
            PreviewCell(
                label = stringResource(R.string.schedule_preview_with_multiplier),
                value = preview.withMultiplierText ?: placeholder,
            )
        }
        if (preview.ratesMissing) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.schedule_preview_unavailable),
                style = AppType.Caption,
                color = AppColors.TextPrimary,
            )
        }
    }
}

/** 预览卡的两列一行，两格等宽。 */
@Composable
private fun PreviewRow(content: @Composable RowScope.() -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), content = content)
}

/** 预览卡的一格：说明文字在上，数值在下。 */
@Composable
private fun RowScope.PreviewCell(label: String, value: String) {
    Column(modifier = Modifier.weight(1f)) {
        Text(text = label, style = AppType.Caption, color = AppColors.TextSecondary)
        Text(text = value, style = AppType.Number, color = AppColors.TextPrimary)
    }
}

/** 周末单独设置开关的配色，与薪资设置页的开关同一套色板。 */
@Composable
private fun weekendSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = AppColors.TextPrimary,
    checkedTrackColor = AppColors.PurpleDeep,
    checkedBorderColor = AppColors.PurplePrimary,
    uncheckedThumbColor = AppColors.TextSecondary,
    uncheckedTrackColor = AppColors.CardHighlight,
    uncheckedBorderColor = AppColors.Outline,
)
