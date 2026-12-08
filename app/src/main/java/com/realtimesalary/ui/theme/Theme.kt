package com.realtimesalary.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

/**
 * 计划书 4.6.1：固定深色主题，不提供浅色模式，不使用动态取色。
 *
 * ColorScheme 的每个槽位都显式指向 4.6.2 的 12 个色值，不保留 Material 默认调色板，
 * 避免任何组件回落到色板外的颜色。派生色（例如涟漪的透明叠加）由这些槽位加透明度得到。
 */
private val RealTimeSalaryColors = darkColorScheme(
    primary = AppColors.PurplePrimary,
    onPrimary = AppColors.TextPrimary,
    primaryContainer = AppColors.PurpleDeep,
    onPrimaryContainer = AppColors.TextPrimary,
    inversePrimary = AppColors.PurpleLight,
    secondary = AppColors.PurpleLight,
    onSecondary = AppColors.Background,
    secondaryContainer = AppColors.CardHighlight,
    onSecondaryContainer = AppColors.TextPrimary,
    tertiary = AppColors.PurpleLight,
    onTertiary = AppColors.Background,
    tertiaryContainer = AppColors.CardHighlight,
    onTertiaryContainer = AppColors.TextPrimary,
    background = AppColors.Background,
    onBackground = AppColors.TextPrimary,
    surface = AppColors.Card,
    onSurface = AppColors.TextPrimary,
    surfaceVariant = AppColors.CardHighlight,
    onSurfaceVariant = AppColors.TextSecondary,
    surfaceTint = AppColors.PurplePrimary,
    inverseSurface = AppColors.TextPrimary,
    inverseOnSurface = AppColors.Background,
    error = AppColors.Danger,
    onError = AppColors.Background,
    errorContainer = AppColors.CardHighlight,
    onErrorContainer = AppColors.Danger,
    outline = AppColors.Outline,
    outlineVariant = AppColors.Outline,
    scrim = AppColors.Background,
    surfaceBright = AppColors.CardHighlight,
    surfaceDim = AppColors.Background,
    surfaceContainer = AppColors.Card,
    surfaceContainerHigh = AppColors.CardHighlight,
    surfaceContainerHighest = AppColors.CardHighlight,
    surfaceContainerLow = AppColors.Card,
    surfaceContainerLowest = AppColors.Background,
)

/** 全应用唯一的主题包装，只提供深色一套。 */
@Composable
fun RealTimeSalaryTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = RealTimeSalaryColors,
        typography = AppType.material,
        content = content,
    )
}
