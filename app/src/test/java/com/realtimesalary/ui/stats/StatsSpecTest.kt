package com.realtimesalary.ui.stats

import androidx.compose.animation.core.EaseOutCubic
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8.3 动画参数、4.4 条纹几何与播放记忆的自动化检查。
 *
 * 本机没有设备，无法截取动画中间帧；这里把 8.3 的五个参数逐项固定成常量断言，
 * 并把 EaseOutCubic 的实际取值写成 CSV 采样表，作为曲线证据。
 */
class StatsSpecTest {

    @Test
    fun animationParametersMatchSection83() {
        assertEquals(500, StatsSpec.ROW_DURATION_MS)
        assertEquals(25, StatsSpec.STAGGER_DELAY_MS)
    }

    @Test
    fun easingIsEaseOutCubic() {
        assertTrue(StatsSpec.EASING === EaseOutCubic)
    }

    @Test
    fun leftAnchorIsRowStartMiddle() {
        assertEquals(0f, StatsSpec.LEFT_ANCHOR.pivotFractionX, 0f)
        assertEquals(0.5f, StatsSpec.LEFT_ANCHOR.pivotFractionY, 0f)
    }

    @Test
    fun barGeometryMatchesSection44() {
        assertEquals(10, StatsSpec.BAR_HEIGHT_DP)
        assertEquals(4, StatsSpec.BAR_CORNER_DP)
        assertEquals(31, StatsSpec.MAX_ROWS)
    }

    @Test
    fun easingStartsAtZeroAndEndsAtOne() {
        assertEquals(0f, StatsSpec.EASING.transform(0f), 1e-6f)
        assertEquals(1f, StatsSpec.EASING.transform(1f), 1e-6f)
    }

    @Test
    fun easingIsMonotonicAndFrontLoaded() {
        var previous = StatsSpec.EASING.transform(0f)
        var fraction = 0.01f
        while (fraction <= 1.0001f) {
            val value = StatsSpec.EASING.transform(fraction.coerceAtMost(1f))
            assertTrue("缓动曲线在 t=$fraction 处出现回落", value >= previous - 1e-6f)
            previous = value
            fraction += 0.01f
        }
        // EaseOutCubic 起步快：t=0.5 时应明显超过一半。
        assertTrue(StatsSpec.EASING.transform(0.5f) > 0.5f)
        assertTrue(StatsSpec.EASING.transform(0.1f) > 0.1f)
    }

    @Test
    fun staggerCompletesLastRowWithinReasonableWindow() {
        val lastRowStartDelay = (StatsSpec.MAX_ROWS - 1) * StatsSpec.STAGGER_DELAY_MS
        val lastRowEnd = lastRowStartDelay + StatsSpec.ROW_DURATION_MS
        assertEquals(750, lastRowStartDelay)
        assertEquals(1250, lastRowEnd)
    }

    @Test
    fun playbackMemoryPlaysOncePerDay() {
        val memory = StatsPlaybackMemory()
        assertTrue(memory.begin("2026-12-08"))
        assertFalse(memory.begin("2026-12-08"))
        assertTrue(memory.hasPlayed("2026-12-08"))
        assertEquals(1, memory.playedCount())
        assertTrue(memory.begin("2026-12-07"))
        assertEquals(2, memory.playedCount())
        memory.clear()
        assertEquals(0, memory.playedCount())
        assertTrue(memory.begin("2026-12-08"))
    }

    @Test
    fun writesEasingSamplesForMilestoneReport() {
        val builder = StringBuilder()
        builder.append("t,eased,linear,delta").append("\r\n")
        for (step in 0..100) {
            val t = step / 100f
            val eased = StatsSpec.EASING.transform(t)
            builder.append(
                String.format(
                    Locale.ROOT,
                    "%.2f,%.6f,%.2f,%.6f",
                    t,
                    eased,
                    t,
                    eased - t,
                ),
            ).append("\r\n")
        }
        val directory = File("build/reports/m5")
        directory.mkdirs()
        val file = File(directory, "animation-easing-samples.csv")
        file.writeText(builder.toString(), Charsets.UTF_8)
        assertTrue(file.isFile)
        assertTrue(file.length() > 0L)
    }
}
