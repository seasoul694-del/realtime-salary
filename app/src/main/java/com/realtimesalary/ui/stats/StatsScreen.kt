package com.realtimesalary.ui.stats

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType

/**
 * 统计页占位，4.4 的月份切换、月汇总卡与条形列表属于 M5 范围。
 *
 * M3 只保证底部导航三个入口齐全，本页保持纯黑背景与说明文字，不引入任何未完成的图表元素。
 */
@Composable
fun StatsScreen() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "统计", style = AppType.Title, color = AppColors.TextPrimary)
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "月汇总与按日条形列表按计划书 4.4 与 8.2 在 M5 实现。",
            style = AppType.Body,
            color = AppColors.TextSecondary,
        )
    }
}
