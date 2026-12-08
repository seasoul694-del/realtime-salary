package com.realtimesalary.ui.debug

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.realtimesalary.core.DebugMetrics
import com.realtimesalary.ui.AppAccess
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.PageHeader
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.components.TextAction
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * debug 自检页，对应 2026-12-08 变更记录与 M3 任务书第 7 条。
 *
 * 显示两类数据：
 * - 冷启动耗时：Process.getStartUptimeMillis() 到 MainActivity 首次 onResume；
 * - 内存峰值：Debug.MemoryInfo 的 totalPss，每 30 秒采样取最大值，
 *   每次采样把峰值写入 debug 专用文件，进程被杀后重启仍可读到上一次运行的峰值。
 *
 * 页面仅在 debuggable 构建可达，入口由设置页按 [AppAccess.isDebuggable] 决定是否渲染。
 */
@Composable
fun DebugScreen(
    app: AppState,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val record by DebugMetrics.record.collectAsState()
    val enabled = remember(context) { AppAccess.isDebuggable(context) }
    var hint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (enabled) DebugMetrics.requestSample()
    }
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
        Spacer(modifier = Modifier.height(4.dp))
        PageHeader(title = "开发者自检", onBack = onBack)
        Spacer(modifier = Modifier.height(8.dp))
        if (!enabled) {
            Text(
                text = "自检页只在 debuggable 构建可用。",
                style = AppType.Body,
                color = AppColors.TextSecondary,
            )
            return@Column
        }

        Text(text = "性能采集", style = AppType.Caption, color = AppColors.TextSecondary)
        Spacer(modifier = Modifier.height(8.dp))
        SectionCard {
            MetricRow(
                label = "冷启动耗时",
                value = record.coldStartMillis?.let { "$it 毫秒" } ?: "未完成首次 onResume",
            )
            Spacer(modifier = Modifier.height(10.dp))
            Hairline()
            Spacer(modifier = Modifier.height(10.dp))
            MetricRow(
                label = "本次运行内存峰值 PSS",
                value = "${record.runPeakPssKb} KB",
            )
            Spacer(modifier = Modifier.height(10.dp))
            MetricRow(
                label = "上一次运行内存峰值 PSS",
                value = "${record.lastRunPeakPssKb} KB",
            )
            Spacer(modifier = Modifier.height(10.dp))
            MetricRow(
                label = "历史最大内存峰值 PSS",
                value = "${record.allTimePeakPssKb()} KB",
            )
            Spacer(modifier = Modifier.height(10.dp))
            MetricRow(
                label = "采样次数",
                value = "${record.sampleCount} 次，间隔 ${record.sampleIntervalMs / 1000} 秒",
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "数据按 debug 专用文件持久化，路径：" +
                DebugMetrics.metricsFile(context).absolutePath,
            style = AppType.Caption,
            color = AppColors.TextWeak,
        )
        Spacer(modifier = Modifier.height(20.dp))

        PrimaryActionButton(
            text = "立即采样",
            onClick = {
                DebugMetrics.requestSample()
                hint = "已发起一次采样"
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(12.dp))
        TextAction(
            text = "导出 CSV",
            onClick = {
                scope.launch {
                    val error = app.exportDebugCsv(context)
                    hint = error ?: "已生成 CSV，请在分享面板中选择接收应用"
                }
            },
        )
        if (hint != null) {
            Text(
                text = hint ?: "",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "数值为 debug 构建实测值，release 构建不采集、不写文件。",
            style = AppType.Caption,
            color = AppColors.TextWeak,
        )
        Spacer(modifier = Modifier.height(24.dp))
    }
}

/** 自检页的一行：左侧指标名，右侧数值。 */
@Composable
private fun MetricRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = AppType.Caption,
            color = AppColors.TextSecondary,
            modifier = Modifier.weight(1f),
        )
        Text(text = value, style = AppType.CaptionTnum, color = AppColors.TextPrimary)
    }
}
