package com.realtimesalary.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType

/** 胶囊通用外观：选中为深紫填充加主紫描边，未选中为卡片高亮填充加描边，对应 4.2 第 6 项。 */
@Composable
private fun capsuleAppearance(selected: Boolean): Pair<Color, Color> =
    if (selected) AppColors.PurpleDeep to AppColors.PurplePrimary else AppColors.CardHighlight to AppColors.Outline

/** 4.2 第 6 项：倍率胶囊，文案形如“1.5×”。 */
@Composable
fun MultiplierChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (fill, border) = capsuleAppearance(selected)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(fill)
            .border(1.dp, border, RoundedCornerShape(percent = 50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = AppType.Body,
            color = if (selected) AppColors.TextPrimary else AppColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/** 单选胶囊，设置页小数位与薪资设置页的模式短标签使用。 */
@Composable
fun SelectChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val (fill, border) = capsuleAppearance(selected)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(fill)
            .border(1.dp, border, RoundedCornerShape(percent = 50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = AppType.Body,
            color = when {
                !enabled -> AppColors.TextWeak
                selected -> AppColors.TextPrimary
                else -> AppColors.TextSecondary
            },
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 4.2 第 1 项：当前薪资模式胶囊，点击进入薪资设置页（4.1 规定从首页顶部进入）。
 *
 * 文案使用浅紫 [AppColors.PurpleLight]，与 4.6.2 的“模式胶囊文字”一致。
 */
@Composable
fun ModeChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(AppColors.CardHighlight)
            .border(1.dp, AppColors.Outline, RoundedCornerShape(percent = 50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = text, style = AppType.Caption, color = AppColors.PurpleLight)
        Text(
            text = " ›",
            style = AppType.Caption,
            color = AppColors.PurpleLight,
            modifier = Modifier.padding(start = 2.dp),
        )
    }
}

/**
 * 4.3 第 1 项：四段 SegmentedButton，用于时薪、日薪、月薪、年薪。
 *
 * 关闭默认的选中图标，避免引入 material-icons 依赖，选中态由深紫填充与主紫描边表达。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModeSegmentedRow(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    SingleChoiceSegmentedButtonRow(modifier = modifier) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == selectedIndex,
                onClick = { onSelect(index) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = index, count = labels.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = AppColors.PurpleDeep,
                    activeContentColor = if (enabled) AppColors.TextPrimary else AppColors.TextWeak,
                    activeBorderColor = AppColors.PurplePrimary,
                    inactiveContainerColor = AppColors.CardHighlight,
                    inactiveContentColor = if (enabled) AppColors.TextSecondary else AppColors.TextWeak,
                    inactiveBorderColor = AppColors.Outline,
                ),
                icon = {},
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 10.dp),
            ) {
                Text(text = label, style = AppType.Body)
            }
        }
    }
}

/** 4.2 第 9 项：今日记录行内的倍率标签，尺寸小于倍率胶囊。 */
@Composable
fun MultiplierTag(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(percent = 50))
            .background(AppColors.CardHighlight)
            .border(1.dp, AppColors.Outline, RoundedCornerShape(percent = 50))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, style = AppType.Caption, color = AppColors.TextSecondary)
    }
}

/** 底部导航项的圆点，未引入图标依赖，仅用形状表达选中态。 */
@Composable
fun NavDot(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(6.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (selected) AppColors.PurplePrimary else AppColors.TextWeak),
    )
}
