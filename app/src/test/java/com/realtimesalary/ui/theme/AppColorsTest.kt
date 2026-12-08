package com.realtimesalary.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 4.6.2 色板硬约束的自动化检查：只有 12 个色值，且每个色值与计划书表格逐一相等。
 */
class AppColorsTest {

    @Test
    fun paletteHasExactlyTwelveEntries() {
        assertEquals(12, AppColors.palette.size)
    }

    @Test
    fun paletteValuesAreDistinct() {
        val distinct = AppColors.palette.map { it.color }.distinct()
        assertEquals(12, distinct.size)
    }

    @Test
    fun paletteMatchesDocumentedHexValues() {
        assertEquals(Color(0xFF000000), AppColors.Background)
        assertEquals(Color(0xFF0B0612), AppColors.Card)
        assertEquals(Color(0xFF160D22), AppColors.CardHighlight)
        assertEquals(Color(0xFF2A1B3D), AppColors.Outline)
        assertEquals(Color(0xFFA855F7), AppColors.PurplePrimary)
        assertEquals(Color(0xFF7C3AED), AppColors.PurpleDeep)
        assertEquals(Color(0xFFC084FC), AppColors.PurpleLight)
        assertEquals(Color(0xFFF4F0FA), AppColors.TextPrimary)
        assertEquals(Color(0xFF9A8FB0), AppColors.TextSecondary)
        assertEquals(Color(0xFF6B6078), AppColors.TextWeak)
        assertEquals(Color(0xFF0ABAB5), AppColors.Tiffany)
        assertEquals(Color(0xFFF87171), AppColors.Danger)
    }

    @Test
    fun paletteKeepsDocumentedOrder() {
        val names = AppColors.palette.map { it.name }
        assertEquals(
            listOf("背景", "卡片", "卡片高亮", "描边", "主紫", "深紫", "浅紫", "主文字", "次文字", "弱文字", "蒂芙尼绿", "危险红"),
            names,
        )
    }

    @Test
    fun paletteEntriesPointToTheSameColorsAsProperties() {
        assertEquals(AppColors.Background, AppColors.palette[0].color)
        assertEquals(AppColors.Tiffany, AppColors.palette[10].color)
        assertEquals(AppColors.Danger, AppColors.palette[11].color)
        assertNotEquals(AppColors.PurplePrimary, AppColors.PurpleDeep)
    }
}
