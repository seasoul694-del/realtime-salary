package com.realtimesalary.ui.setup

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.data.PayMode
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.ModeSegmentedRow
import com.realtimesalary.ui.components.PageHeader
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.components.StepperRow
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * 薪资设置页，对应计划书 4.3 的六项：
 * 模式选择、金额输入、每日工时、假期天数、折算预览、保存校验。
 *
 * 本页是压栈页面，从首页顶部的模式胶囊或主按钮进入，返回后回到首页。
 * 编辑期间只改本地草稿，点保存且通过 3.8 校验后才写回完整设置对象。
 */
@Composable
fun SetupScreen(
    app: AppState,
    onBack: () -> Unit,
) {
    val settings by app.settings.collectAsState()
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf<SetupDraft?>(null) }
    var hint by remember { mutableStateOf<String?>(null) }

    // 账本异步载入，第一次拿到设置时初始化草稿；之后不再覆盖用户正在编辑的内容。
    LaunchedEffect(settings) {
        if (draft == null) draft = SetupDraft.fromSettings(settings)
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
        PageHeader(title = "薪资设置", onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))
        if (current == null) {
            return@Column
        }
        val preview = remember(current) { current.preview() }

        // 4.3 第 1 项：四段模式选择。
        Text(text = "薪资模式", style = AppType.Caption, color = AppColors.TextSecondary)
        Spacer(modifier = Modifier.height(8.dp))
        ModeSegmentedRow(
            labels = PayMode.entries.map { com.realtimesalary.ui.home.HomeFormat.modeShortLabel(it) },
            selectedIndex = PayMode.entries.indexOf(current.mode),
            onSelect = { index -> draft = current.withMode(PayMode.entries[index]) },
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(20.dp))

        // 4.3 第 2 项：金额输入，数字键盘、右侧对齐、带货币符号。
        Text(text = "薪资金额", style = AppType.Caption, color = AppColors.TextSecondary)
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = current.amountText,
            onValueChange = { draft = current.withAmountText(it) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            textStyle = AppType.Number.copy(textAlign = TextAlign.End),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Decimal,
                imeAction = ImeAction.Done,
            ),
            prefix = {
                Text(text = "¥", style = AppType.Number, color = AppColors.TextPrimary)
            },
            placeholder = {
                Text(
                    text = "0",
                    style = AppType.Number.copy(textAlign = TextAlign.End),
                    color = AppColors.TextWeak,
                )
            },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = AppColors.Card,
                unfocusedContainerColor = AppColors.Card,
                focusedBorderColor = AppColors.PurplePrimary,
                unfocusedBorderColor = AppColors.Outline,
                cursorColor = AppColors.PurplePrimary,
                focusedTextColor = AppColors.TextPrimary,
                unfocusedTextColor = AppColors.TextPrimary,
                focusedPrefixColor = AppColors.TextPrimary,
                unfocusedPrefixColor = AppColors.TextSecondary,
                focusedPlaceholderColor = AppColors.TextWeak,
                unfocusedPlaceholderColor = AppColors.TextWeak,
            ),
        )

        Spacer(modifier = Modifier.height(8.dp))

        // 4.3 第 3 项：每日工时步进 0.5，范围 0.5 至 24。
        StepperRow(
            title = "每日工时",
            valueText = String.format(Locale.ROOT, "%.1f", current.dailyHours),
            hint = "步进 ${SetupDraft.HOURS_STEP} 小时，范围 ${SetupDraft.MIN_DAILY_HOURS} 至 ${SetupDraft.MAX_DAILY_HOURS}",
            onMinus = { draft = current.stepHours(-SetupDraft.HOURS_STEP) },
            onPlus = { draft = current.stepHours(SetupDraft.HOURS_STEP) },
            minusEnabled = current.dailyHours > SetupDraft.MIN_DAILY_HOURS,
            plusEnabled = current.dailyHours < SetupDraft.MAX_DAILY_HOURS,
        )

        // 4.3 第 4 项：假期天数步进 1，范围 0 至 21，仅月薪与年薪模式显示。
        if (current.holidayVisible) {
            StepperRow(
                title = "当月假期天数",
                valueText = "${current.holidayDays}",
                hint = "步进 ${SetupDraft.HOLIDAY_STEP} 天，范围 ${SetupDraft.MIN_HOLIDAY_DAYS} 至 ${SetupDraft.MAX_HOLIDAY_DAYS}",
                onMinus = { draft = current.stepHoliday(-SetupDraft.HOLIDAY_STEP) },
                onPlus = { draft = current.stepHoliday(SetupDraft.HOLIDAY_STEP) },
                minusEnabled = current.holidayDays > SetupDraft.MIN_HOLIDAY_DAYS,
                plusEnabled = current.holidayDays < SetupDraft.MAX_HOLIDAY_DAYS,
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 4.3 第 5 项：折算预览卡，实时显示日工资、时薪、每秒收入与跳动小数位。
        SectionCard {
            Text(text = "折算预览", style = AppType.Caption, color = AppColors.TextSecondary)
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                PreviewCell(
                    label = "日工资",
                    value = preview.dailyWageText ?: "—",
                    modifier = Modifier.weight(1f),
                )
                PreviewCell(
                    label = "时薪",
                    value = preview.hourlyText ?: "—",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth()) {
                PreviewCell(
                    label = "每秒收入",
                    value = preview.perSecondText ?: "—",
                    modifier = Modifier.weight(1f),
                )
                PreviewCell(
                    label = "小数位",
                    value = preview.decimalsText,
                    modifier = Modifier.weight(1f),
                )
            }
            if (preview.holidayHint != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = preview.holidayHint,
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                )
            }
            if (preview.errorText != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "无法保存：${preview.errorText}",
                    style = AppType.Caption,
                    color = AppColors.TextPrimary,
                )
            }
        }

        // 4.3 第 6 项：校验通过后写回设置。
        Spacer(modifier = Modifier.height(20.dp))
        PrimaryActionButton(
            text = "保存",
            onClick = {
                scope.launch {
                    val outcome = app.saveSettings(current.toSettings())
                    if (outcome.saved) {
                        hint = "已保存"
                        onBack()
                    } else {
                        hint = "保存失败：${outcome.message ?: "未知原因"}"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = preview.canSave,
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
}

/** 预览卡的一格：说明文字在上，数值在下。 */
@Composable
private fun PreviewCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = label, style = AppType.Caption, color = AppColors.TextSecondary)
        Text(text = value, style = AppType.Number, color = AppColors.TextPrimary)
    }
}
