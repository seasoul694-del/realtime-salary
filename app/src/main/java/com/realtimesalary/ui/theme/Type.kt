package com.realtimesalary.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 计划书 4.6.4 排版表，唯一允许使用的字号与字重。
 *
 * 表格六行一一对应：[MainAmount] 48sp Bold、[Timer] 32sp Bold、[MonthTotal] 40sp Bold、
 * [Title] 20sp Medium、[Body] 15sp Regular、[Caption] 13sp Regular。
 * 金额与计时器必须开启等宽数字特性，即 `fontFeatureSettings = "tnum"`。
 *
 * 表格没有单列的行，一律复用这六行的字号与字重，不新造字号：
 * - [Number] 卡片内数值沿用 20sp Medium，并加 tnum 避免末位变化抖动。
 * - [CaptionTnum] 小号数值沿用 13sp Regular，并加 tnum。
 * - [ButtonLabel] 按钮文字沿用 15sp，字重取表格内 Medium，避免 15sp Regular 在深紫填充上偏细。
 */
object AppType {

    /** 主金额：48sp Bold tnum，对应 4.6.4 第一行。 */
    val MainAmount: TextStyle = TextStyle(
        fontSize = 48.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 计时器：32sp Bold tnum，对应 4.6.4 第二行。 */
    val Timer: TextStyle = TextStyle(
        fontSize = 32.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 月合计金额：40sp Bold tnum，对应 4.6.4 第三行，统计页（M5）使用。 */
    val MonthTotal: TextStyle = TextStyle(
        fontSize = 40.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
    )

    /** 页面标题：20sp Medium，对应 4.6.4 第四行。 */
    val Title: TextStyle = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Medium,
    )

    /** 正文：15sp Regular，对应 4.6.4 第五行。 */
    val Body: TextStyle = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 辅助说明：13sp Regular，对应 4.6.4 第六行。 */
    val Caption: TextStyle = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Normal,
    )

    /** 卡片内数值：字号与字重同 [Title]，额外开启 tnum。 */
    val Number: TextStyle = Title.copy(fontFeatureSettings = "tnum")

    /** 小号数值：字号与字重同 [Caption]，额外开启 tnum。 */
    val CaptionTnum: TextStyle = Caption.copy(fontFeatureSettings = "tnum")

    /** 按钮文字：15sp Medium。 */
    val ButtonLabel: TextStyle = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Medium,
    )

    /** Material3 组件的字号映射，全部指向上面六个字号，不引入表格外的字号。 */
    val material: Typography = Typography(
        displayLarge = MainAmount,
        displayMedium = MainAmount,
        displaySmall = MonthTotal,
        headlineMedium = Timer,
        headlineSmall = Timer,
        titleLarge = Title,
        titleMedium = Number,
        titleSmall = Caption,
        bodyLarge = Body,
        bodyMedium = Body,
        bodySmall = Caption,
        labelLarge = ButtonLabel,
        labelMedium = Caption,
        labelSmall = Caption,
    )
}
