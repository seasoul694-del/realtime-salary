package com.realtimesalary.ui.theme

import androidx.compose.ui.graphics.Color

/** 带名称的色板项，名称取自计划书 4.6.2 表格的“名称”列。 */
data class NamedColor(val name: String, val color: Color)

/**
 * 计划书 4.6.2 色板，唯一允许使用的 12 个色值。
 *
 * 界面代码只允许引用本对象与 [com.realtimesalary.ui.theme.AppType]、[RealTimeSalaryTheme] 提供的颜色，
 * 不得出现其他 `Color(...)` 字面量。检查依据见 [palette] 与 `AppColorsTest`。
 *
 * 4.6.3 的蒂芙尼绿限定三处：月汇总合计金额、当月最高日条纹与金额、结束按钮。
 * 首页加班段原要求使用绿色，与 4.6.3 冲突，按 M3 任务书未裁决前改为 [PurplePrimary]，
 * 完成百分比使用 [PurpleLight]。
 */
object AppColors {

    /** 背景 #000000，页面底色。 */
    val Background: Color = Color(0xFF000000)

    /** 卡片 #0B0612，卡片、汇总卡、概览卡。 */
    val Card: Color = Color(0xFF0B0612)

    /** 卡片高亮 #160D22，未选中胶囊、条纹槽、进度槽。 */
    val CardHighlight: Color = Color(0xFF160D22)

    /** 描边 #2A1B3D，卡片与胶囊描边。 */
    val Outline: Color = Color(0xFF2A1B3D)

    /** 主紫 #A855F7，进度条、计时器、次级强调。 */
    val PurplePrimary: Color = Color(0xFFA855F7)

    /** 深紫 #7C3AED，主按钮填充、选中胶囊填充。 */
    val PurpleDeep: Color = Color(0xFF7C3AED)

    /** 浅紫 #C084FC，标签文字、模式胶囊文字。 */
    val PurpleLight: Color = Color(0xFFC084FC)

    /** 主文字 #F4F0FA，金额、标题、数值。 */
    val TextPrimary: Color = Color(0xFFF4F0FA)

    /** 次文字 #9A8FB0，说明文字、日期。 */
    val TextSecondary: Color = Color(0xFF9A8FB0)

    /** 弱文字 #6B6078，辅助信息、占位。 */
    val TextWeak: Color = Color(0xFF6B6078)

    /** 蒂芙尼绿 #0ABAB5，本月合计、最高日条纹与金额、结束按钮描边。 */
    val Tiffany: Color = Color(0xFF0ABAB5)

    /** 危险红 #F87171，仅用于清除数据等破坏性操作。 */
    val Danger: Color = Color(0xFFF87171)

    /** 4.6.2 表格的全部 12 行，顺序与表格一致。 */
    val palette: List<NamedColor> = listOf(
        NamedColor("背景", Background),
        NamedColor("卡片", Card),
        NamedColor("卡片高亮", CardHighlight),
        NamedColor("描边", Outline),
        NamedColor("主紫", PurplePrimary),
        NamedColor("深紫", PurpleDeep),
        NamedColor("浅紫", PurpleLight),
        NamedColor("主文字", TextPrimary),
        NamedColor("次文字", TextSecondary),
        NamedColor("弱文字", TextWeak),
        NamedColor("蒂芙尼绿", Tiffany),
        NamedColor("危险红", Danger),
    )
}
