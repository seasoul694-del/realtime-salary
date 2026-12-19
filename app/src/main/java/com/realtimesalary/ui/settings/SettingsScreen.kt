package com.realtimesalary.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.realtimesalary.R
import com.realtimesalary.service.BackgroundRetention
import com.realtimesalary.ui.AppAccess
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.ConfirmDialog
import com.realtimesalary.ui.components.DangerTextAction
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.SelectChip
import com.realtimesalary.ui.components.SettingRow
import com.realtimesalary.ui.components.TextAction
import com.realtimesalary.ui.home.HomeFormat
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 设置页，对应计划书 4.5 的条目：小数位单选、保持屏幕常亮开关、后台通知开关与权限状态、
 * 薪资设置入口、排期设置入口、CSV 导出、清除全部数据。
 *
 * 2026-12-19 主人裁决（计划书第 16 节）：薪资设置入口从首页右上角的模式胶囊移到本页，
 * 放在「排期设置」上方，形成「先设薪资、再设排期」的顺序。
 *
 * 开发者自检入口是 2026-12-08 变更记录批准的，仅 debuggable 构建可见，
 * 判定走 [AppAccess.isDebuggable]，不依赖 BuildConfig。
 */
@Composable
fun SettingsScreen(
    app: AppState,
    onOpenDebug: () -> Unit,
    onOpenScheduleSetup: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenClearDays: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by app.settings.collectAsState()
    var hint by remember { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    val debuggable = remember(context) { AppAccess.isDebuggable(context) }
    // 从系统设置页返回时 resumed 会变化，借此重新读取通知权限与电池优化状态。
    val resumed by app.resumed.collectAsState()
    val notificationsEnabled = remember(resumed, settings.backgroundNotification) {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val batteryExempt = remember(resumed) { BackgroundRetention.isBatteryExempt(context) }

    LaunchedEffect(hint) {
        if (hint != null) {
            delay(2_000L)
            hint = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "设置", style = AppType.Title, color = AppColors.TextPrimary)
        Spacer(modifier = Modifier.height(8.dp))

        // 4.5 第 1 项：小数位，自动、2 位、3 位、4 位单选。
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            Text(text = "小数位", style = AppType.Body, color = AppColors.TextPrimary)
            Text(
                text = "自动按 3.6 的公式随标准时薪推算；手动可选 2、3、4 位",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (option in DECIMAL_OPTIONS) {
                    SelectChip(
                        text = optionLabel(option),
                        selected = settings.decimals == option,
                        onClick = {
                            scope.launch {
                                val outcome = app.saveSettings(settings.copy(decimals = option))
                                hint = saveMessage(outcome.saved, outcome.message)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Hairline()

        // 4.5 第 2 项：保持屏幕常亮开关，作用于窗口标志。
        SettingRow(
            title = "保持屏幕常亮",
            description = "开启后使用窗口标志 FLAG_KEEP_SCREEN_ON，计时期间不熄屏",
        ) {
            Switch(
                checked = settings.keepScreenOn,
                onCheckedChange = { checked ->
                    scope.launch {
                        val outcome = app.saveSettings(settings.copy(keepScreenOn = checked))
                        hint = saveMessage(outcome.saved, outcome.message)
                    }
                },
                colors = switchColors(),
            )
        }
        Hairline()

        // 4.5 第 3 项：后台通知开关，附通知权限状态提示。
        SettingRow(
            title = "后台通知",
            description = backgroundDescription(
                notificationsEnabled = notificationsEnabled,
                switchOn = settings.backgroundNotification,
                batteryExempt = batteryExempt,
            ),
            trailing = {
                Switch(
                    checked = settings.backgroundNotification,
                    onCheckedChange = { checked ->
                        scope.launch {
                            val outcome = app.saveSettings(settings.copy(backgroundNotification = checked))
                            hint = saveMessage(outcome.saved, outcome.message)
                        }
                    },
                    colors = switchColors(),
                )
            },
        )
        // 5.6 的前两项：通知权限与电池优化，都提供系统设置入口（M4 任务书第 6 条）。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!notificationsEnabled) {
                TextAction(
                    text = "去系统设置开启通知",
                    onClick = {
                        if (!BackgroundRetention.openNotificationSettings(context)) {
                            hint = "无法打开系统通知设置"
                        }
                    },
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            if (batteryExempt) {
                Text(
                    text = stringResource(R.string.notif_battery_exempt),
                    style = AppType.Caption,
                    color = AppColors.TextSecondary,
                )
            } else {
                TextAction(
                    text = stringResource(R.string.notif_battery_action),
                    onClick = {
                        if (!BackgroundRetention.openBatteryOptimizationRequest(context)) {
                            hint = "无法打开电池优化设置"
                        }
                    },
                )
            }
        }
        Hairline()

        // 2026-12-19 主人裁决：薪资设置入口从首页右上角的模式胶囊移到这里，紧挨排期设置，
        // 形成「先设薪资、再设排期」的顺序，见计划书第 16 节 2026-12-19 第 1 条。
        SettingRow(
            title = "薪资设置",
            description = "薪资模式与金额，当前为${HomeFormat.modeLabel(settings.mode)}",
            trailing = {
                TextAction(text = "进入", onClick = onOpenSetup)
            },
        )
        Hairline()

        // 2026-12-16 新增：排期设置的固定入口，避免只能经排期首页倍率胶囊进入。
        SettingRow(
            title = "排期设置",
            description = "修改工作日与周末的工作时段，上下班时间可滚动选择",
            trailing = {
                TextAction(text = "进入", onClick = onOpenScheduleSetup)
            },
        )
        Hairline()

        // 4.5 第 4 项：数据导出，生成 CSV 并调用系统分享。
        SettingRow(
            title = "数据导出",
            description = "导出全部会话与分段为 CSV，列定义见计划书 7.4",
            trailing = {
                TextAction(
                    text = "导出 CSV",
                    onClick = {
                        scope.launch {
                            val error = app.exportLedgerCsv(context)
                            hint = error ?: "已生成 CSV，请在分享面板中选择接收应用"
                        }
                    },
                )
            },
        )
        Hairline()

        // 2026-12-19 主人裁决：按日期清除当天数据，排在「清除全部数据」上方，
        // 见计划书第 16 节 2026-12-19 第 4 条。
        SettingRow(
            title = "清除指定日期数据",
            description = "选择一个或多个日期，删除当天的排期记录与实时会话记录，此操作不可撤销",
            trailing = {
                DangerTextAction(text = "选择日期", onClick = onOpenClearDays)
            },
        )
        Hairline()

        // 4.5 第 5 项：清除全部数据，二次确认。
        SettingRow(
            title = "清除全部数据",
            description = "清空全部会话记录与排期日记录，删除排期配置，并把薪资设置重置为默认值",
            trailing = {
                DangerTextAction(text = "清除", onClick = { showClearConfirm = true })
            },
        )
        Hairline()

        // 2026-12-08 变更记录：仅 debug 构建可见的开发者自检入口。
        if (debuggable) {
            SettingRow(
                title = "开发者自检",
                description = "采集冷启动耗时与内存峰值，仅 debug 构建可见",
                trailing = {
                    TextAction(text = "进入", onClick = onOpenDebug)
                },
            )
            Hairline()
        }

        if (hint != null) {
            Text(
                text = hint ?: "",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showClearConfirm) {
        ConfirmDialog(
            title = "清除全部数据",
            message = "将清空全部会话记录与排期日记录，删除排期配置，并把薪资设置重置为默认值，首页回到实时页。此操作不可撤销。",
            confirmText = "清除",
            confirmColor = AppColors.Danger,
            onConfirm = {
                showClearConfirm = false
                scope.launch {
                    val outcome = app.clearAllData()
                    hint = saveMessage(outcome.saved, outcome.message)
                }
            },
            onDismiss = { showClearConfirm = false },
        )
    }
}

/** 4.5 第 1 项的可选值：0 表示自动，2、3、4 为手动固定位数。 */
private val DECIMAL_OPTIONS: List<Int> = listOf(0, 2, 3, 4)

private fun optionLabel(option: Int): String = if (option == 0) "自动" else "$option 位"

private fun saveMessage(saved: Boolean, message: String?): String =
    if (saved) "已保存" else "保存失败：${message ?: "未知原因"}"

/**
 * 4.5 第 3 项与 5.6 前两项的状态说明：通知权限、后台通知开关、电池优化豁免三个状态。
 * 电池优化状态只在 M4 拥有的这一行内展示，不新增其他设置项。
 */
private fun backgroundDescription(
    notificationsEnabled: Boolean,
    switchOn: Boolean,
    batteryExempt: Boolean,
): String {
    val notificationPart = when {
        !notificationsEnabled -> "通知权限未开启，切换到后台后不会显示金额通知"
        switchOn -> "通知权限已开启，计时中在后台持续显示金额"
        else -> "通知权限已开启，当前关闭后台通知"
    }
    val batteryPart = if (batteryExempt) {
        "电池优化已豁免"
    } else {
        "电池优化未豁免，后台可能被系统限制"
    }
    return "$notificationPart；$batteryPart"
}

@Composable
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = AppColors.TextPrimary,
    checkedTrackColor = AppColors.PurpleDeep,
    checkedBorderColor = AppColors.PurplePrimary,
    uncheckedThumbColor = AppColors.TextSecondary,
    uncheckedTrackColor = AppColors.CardHighlight,
    uncheckedBorderColor = AppColors.Outline,
)
