package com.realtimesalary.ui.schedule

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.realtimesalary.R
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlin.math.abs
import kotlinx.coroutines.flow.filter

/** 滚轮一行的固定高度。 */
private val WHEEL_ROW_HEIGHT = 44.dp

/** 滚轮同时可见的行数，中间一行是当前读数。 */
private const val WHEEL_VISIBLE_ROWS: Int = 5

/** 滚轮到中心行的行数，用作上下留白，使首项与末项也能停在中心。 */
private const val WHEEL_EDGE_ROWS: Int = (WHEEL_VISIBLE_ROWS - 1) / 2

/**
 * 排期设置页的上下班时间滚轮弹窗。
 *
 * 左列小时、右列分钟，均使用 [LazyColumn] 配合中心吸附，上下滑动选择后点确定写回草稿。
 * 小时读数与分钟读数的合法范围、拆合规则统一交给 [TimeWheelRules]。
 *
 * @param title 弹窗标题，已由调用方带上段号。
 * @param isEnd 是否为下班时间；为真时小时列可选到 24，表示当日 24:00。
 * @param initialMinute 打开弹窗时的初始分钟数，来自当前段。
 * @param onConfirm 点确定时回调合成的当日分钟数。
 * @param onDismiss 点取消或点弹窗外部时回调。
 */
@Composable
internal fun TimeWheelDialog(
    title: String,
    isEnd: Boolean,
    initialMinute: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val hourOptions = remember(isEnd) { TimeWheelRules.hourOptions(isEnd) }
    var hour by remember { mutableStateOf(TimeWheelRules.initialHour(initialMinute)) }
    var minute by remember { mutableStateOf(TimeWheelRules.initialMinute(initialMinute)) }
    val hourState = rememberLazyListState(
        initialFirstVisibleItemIndex = hourOptions.indexOf(hour).coerceAtLeast(0),
    )
    // 小时滚轮停稳后同步读数；停到 24 时把分钟读数归零。
    LaunchedEffect(hourState) {
        snapshotFlow { hourState.isScrollInProgress }
            .filter { scrolling -> !scrolling }
            .collect {
                val picked = hourOptions.getOrElse(centeredIndex(hourState)) { hour }
                hour = picked
                if (picked == 24) minute = 0
            }
    }
    val minuteOptions = TimeWheelRules.minuteOptions(hour)
    // 小时为 24 时分钟列只剩 0 一项，滚动状态随之重建；离开 24 时从 0 分钟起重新开始。
    val minuteState = remember(hour == 24) {
        LazyListState(
            firstVisibleItemIndex = if (hour == 24) {
                0
            } else {
                minuteOptions.indexOf(minute).coerceAtLeast(0)
            },
        )
    }
    LaunchedEffect(minuteState) {
        snapshotFlow { minuteState.isScrollInProgress }
            .filter { scrolling -> !scrolling }
            .collect {
                minute = minuteOptions.getOrElse(centeredIndex(minuteState)) { minute }
            }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = title, style = AppType.Title, color = AppColors.TextPrimary)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    WheelColumn(
                        options = hourOptions,
                        state = hourState,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = ":",
                        style = AppType.Title,
                        color = AppColors.TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    WheelColumn(
                        options = minuteOptions,
                        state = minuteState,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = stringResource(R.string.schedule_time_picker_hint),
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val pickedHour = hourOptions.getOrElse(centeredIndex(hourState)) { hour }
                    val pickedMinute = if (pickedHour == 24) {
                        0
                    } else {
                        minuteOptions.getOrElse(centeredIndex(minuteState)) { minute }
                    }
                    onConfirm(TimeWheelRules.combine(pickedHour, pickedMinute, isEnd))
                },
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.PurpleLight),
            ) {
                Text(text = stringResource(R.string.schedule_time_picker_confirm), style = AppType.ButtonLabel)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = AppColors.TextSecondary),
            ) {
                Text(text = stringResource(R.string.schedule_time_picker_cancel), style = AppType.ButtonLabel)
            }
        },
        containerColor = AppColors.Card,
        titleContentColor = AppColors.TextPrimary,
        textContentColor = AppColors.TextSecondary,
    )
}

/**
 * 单列滚轮：固定行高，上下留白 [WHEEL_EDGE_ROWS] 行，滑动松手后由中心吸附停在整行上。
 * 中间一条浅底高亮标出当前读数，数字只引用 [AppType.Number]。
 */
@Composable
private fun WheelColumn(
    options: List<Int>,
    state: LazyListState,
    modifier: Modifier = Modifier,
) {
    val flingBehavior = rememberSnapFlingBehavior(
        lazyListState = state,
        snapPosition = SnapPosition.Center,
    )
    Box(
        modifier = modifier.height(WHEEL_ROW_HEIGHT * WHEEL_VISIBLE_ROWS),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(WHEEL_ROW_HEIGHT)
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.CardHighlight),
        )
        LazyColumn(
            state = state,
            flingBehavior = flingBehavior,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = WHEEL_ROW_HEIGHT * WHEEL_EDGE_ROWS),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            items(count = options.size) { index ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(WHEEL_ROW_HEIGHT),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = options[index].toString().padStart(2, '0'),
                        style = AppType.Number,
                        color = AppColors.TextPrimary,
                    )
                }
            }
        }
    }
}

/** 取当前最靠近视口中心的列表项下标；列表尚未完成首次布局时退回首项下标。 */
private fun centeredIndex(state: LazyListState): Int {
    val info = state.layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return state.firstVisibleItemIndex
    val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2
    return info.visibleItemsInfo
        .minByOrNull { item -> abs(item.offset + item.size / 2 - viewportCenter) }
        ?.index
        ?: state.firstVisibleItemIndex
}

/**
 * 段编辑卡里的一行时间读数：左侧标题与提示，右侧圆角框内的时刻文字。
 * 可点时点按打开 [TimeWheelDialog]；周末未启用时整行置灰且不接受点按。
 */
@Composable
internal fun TimeFieldRow(
    title: String,
    valueText: String,
    hint: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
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
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.CardHighlight)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = valueText,
                style = AppType.Number,
                color = if (enabled) AppColors.TextPrimary else AppColors.TextWeak,
            )
        }
    }
}
