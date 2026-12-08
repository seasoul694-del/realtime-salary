package com.realtimesalary.ui.theme

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 4.6.4 排版表的自动化检查：六行的字号与字重逐项相等，金额与计时器开启 tnum。
 */
class AppTypeTest {

    @Test
    fun mainAmountIs48SpBoldWithTnum() {
        assertEquals(48f, AppType.MainAmount.fontSize.value, 0f)
        assertEquals(FontWeight.Bold, AppType.MainAmount.fontWeight)
        assertEquals("tnum", AppType.MainAmount.fontFeatureSettings)
    }

    @Test
    fun timerIs32SpBoldWithTnum() {
        assertEquals(32f, AppType.Timer.fontSize.value, 0f)
        assertEquals(FontWeight.Bold, AppType.Timer.fontWeight)
        assertEquals("tnum", AppType.Timer.fontFeatureSettings)
    }

    @Test
    fun monthTotalIs40SpBoldWithTnum() {
        assertEquals(40f, AppType.MonthTotal.fontSize.value, 0f)
        assertEquals(FontWeight.Bold, AppType.MonthTotal.fontWeight)
        assertEquals("tnum", AppType.MonthTotal.fontFeatureSettings)
    }

    @Test
    fun titleIs20SpMedium() {
        assertEquals(20f, AppType.Title.fontSize.value, 0f)
        assertEquals(FontWeight.Medium, AppType.Title.fontWeight)
        assertNull(AppType.Title.fontFeatureSettings)
    }

    @Test
    fun bodyIs15SpNormal() {
        assertEquals(15f, AppType.Body.fontSize.value, 0f)
        assertEquals(FontWeight.Normal, AppType.Body.fontWeight)
    }

    @Test
    fun captionIs13SpNormal() {
        assertEquals(13f, AppType.Caption.fontSize.value, 0f)
        assertEquals(FontWeight.Normal, AppType.Caption.fontWeight)
    }

    @Test
    fun derivedNumericStylesReuseTableSizes() {
        assertEquals(AppType.Title.fontSize, AppType.Number.fontSize)
        assertEquals(AppType.Title.fontWeight, AppType.Number.fontWeight)
        assertEquals("tnum", AppType.Number.fontFeatureSettings)
        assertEquals(AppType.Caption.fontSize, AppType.CaptionTnum.fontSize)
        assertEquals("tnum", AppType.CaptionTnum.fontFeatureSettings)
        assertEquals(15f, AppType.ButtonLabel.fontSize.value, 0f)
        assertEquals(FontWeight.Medium, AppType.ButtonLabel.fontWeight)
    }

    @Test
    fun materialTypographyDoesNotIntroduceOtherSizes() {
        val allowed = setOf(48f, 40f, 32f, 20f, 15f, 13f)
        val sizes = AppType.material.run {
            listOf(
                displayLarge, displayMedium, displaySmall,
                headlineMedium, headlineSmall,
                titleLarge, titleMedium, titleSmall,
                bodyLarge, bodyMedium, bodySmall,
                labelLarge, labelMedium, labelSmall,
            )
        }.map { it.fontSize.value }
        assertEquals(emptyList<Float>(), sizes.filterNot { it in allowed })
    }
}
