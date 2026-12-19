package com.realtimesalary.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType

/** 卡片容器：4.6.2 的卡片底色与描边，圆角 16dp。 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AppColors.Card)
            .border(1.dp, AppColors.Outline, RoundedCornerShape(16.dp))
            .padding(16.dp),
        content = content,
    )
}

/** 1dp 分隔线，颜色为 4.6.2 的描边色。 */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier, thickness = 1.dp, color = AppColors.Outline)
}

/**
 * 主操作按钮：4.6.3 规定深紫填充加紫色描边，文字为主文字色。
 *
 * 用于 4.2 第 8 项的开始工作、暂停、继续三个主操作。
 */
@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(14.dp)
    Button(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        enabled = enabled,
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = AppColors.PurpleDeep,
            contentColor = AppColors.TextPrimary,
            disabledContainerColor = AppColors.CardHighlight,
            disabledContentColor = AppColors.TextWeak,
        ),
        border = BorderStroke(1.dp, AppColors.PurplePrimary),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        Text(text = text, style = AppType.ButtonLabel, textAlign = TextAlign.Center)
    }
}

/**
 * 结束按钮：4.6.3 规定次要操作按钮为透明底加蒂芙尼绿描边与绿文字，仅“结束”使用这一样式。
 * 该按钮是 4.6.3 允许使用蒂芙尼绿的三处之一。
 */
@Composable
fun EndActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, AppColors.Tiffany),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Transparent,
            contentColor = AppColors.Tiffany,
            disabledContentColor = AppColors.TextWeak,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        Text(text = text, style = AppType.ButtonLabel, textAlign = TextAlign.Center)
    }
}

/**
 * 破坏性操作按钮：透明底加危险红描边与红文字，用于「清除所选日期」这类需要醒目的破坏性主操作。
 * 危险红按 4.6.3 只用于清除数据等破坏性操作。
 */
@Composable
fun DangerActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.height(52.dp),
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, AppColors.Danger),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = Color.Transparent,
            contentColor = AppColors.Danger,
            disabledContentColor = AppColors.TextWeak,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) {
        Text(text = text, style = AppType.ButtonLabel, textAlign = TextAlign.Center)
    }
}

/** 纯文字操作按钮，“查看全部”“去设置”这类次级入口使用。 */
@Composable
fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = AppColors.PurpleLight,
    enabled: Boolean = true,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(
            contentColor = color,
            disabledContentColor = AppColors.TextWeak,
        ),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(text = text, style = AppType.Body)
    }
}

/** 破坏性操作文字按钮，4.6.3 规定危险红仅用于清除数据。 */
@Composable
fun DangerTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextAction(text = text, onClick = onClick, modifier = modifier, color = AppColors.Danger)
}

/**
 * 二次确认对话框，4.2 的结束确认与 4.5 第 5 项的清除确认共用。
 *
 * 配色全部取自 4.6.2：卡片底、主文字标题、次文字说明、确认按钮按调用方指定颜色。
 */
@Composable
fun ConfirmDialog(
    title: String,
    message: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmColor: Color = AppColors.PurplePrimary,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = title, style = AppType.Title, color = AppColors.TextPrimary) },
        text = { Text(text = message, style = AppType.Body, color = AppColors.TextSecondary) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = confirmColor),
            ) {
                Text(text = confirmText, style = AppType.ButtonLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.TextSecondary),
            ) {
                Text(text = "取消", style = AppType.ButtonLabel)
            }
        },
        containerColor = AppColors.Card,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
    )
}

/** 压栈页面的页头：左侧返回，标题居中。 */
@Composable
fun PageHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        TextAction(
            text = "返回",
            onClick = onBack,
            modifier = Modifier.align(Alignment.CenterStart),
            color = AppColors.TextSecondary,
        )
        Text(text = title, style = AppType.Title, color = AppColors.TextPrimary)
    }
}

/**
 * 设置类页面的行：左侧标题与说明，右侧控件或开关。
 */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = AppType.Body, color = AppColors.TextPrimary)
            if (description != null) {
                Text(
                    text = description,
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        trailing()
    }
}

/** 4.3 第 3、4 项的减号、数值、加号步进控件。 */
@Composable
fun StepperRow(
    title: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    minusEnabled: Boolean = true,
    plusEnabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = AppType.Body, color = AppColors.TextPrimary)
            if (hint != null) {
                Text(
                    text = hint,
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(symbol = "-", enabled = minusEnabled, onClick = onMinus)
            Text(
                text = valueText,
                style = AppType.Number,
                color = AppColors.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(72.dp),
            )
            StepButton(symbol = "+", enabled = plusEnabled, onClick = onPlus)
        }
    }
}

/** 步进按钮：圆角方块，卡片高亮底加描边。 */
@Composable
private fun StepButton(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.CardHighlight)
            .border(1.dp, AppColors.Outline, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            style = AppType.Title,
            color = if (enabled) AppColors.TextPrimary else AppColors.TextWeak,
        )
    }
}

/** 三段等宽信息列，4.2 第 7 项概览卡的三列布局使用。 */
@Composable
fun MetricColumn(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = AppColors.TextPrimary,
) {
    Column(modifier = modifier) {
        Text(text = label, style = AppType.Caption, color = AppColors.TextSecondary)
        Text(
            text = value,
            style = AppType.Number,
            color = valueColor,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 两列等宽排布，概览卡与统计页使用。 */
@Composable
fun TwoColumnRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}
