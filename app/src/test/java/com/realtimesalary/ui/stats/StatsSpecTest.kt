package com.realtimesalary.ui.stats

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.PI
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 8.3 动画参数、4.4 条纹几何与播放记忆的自动化检查。
 *
 * 0.3.0 起条纹生长改用 Compose 的弹性动画，本文件把 5.2、5.3 的弹簧参数固定成常量断言，
 * 并用 Compose 自己的 TargetBasedAnimation 逐毫秒采样 0 到 1 的弹簧曲线，作为过冲与回落的证据。
 * 本机没有设备，不运行界面；这里验证的是动画规格本身。
 */
class StatsSpecTest {

    @Test
    fun animationParametersMatchSection83() {
        assertEquals(0.6f, StatsSpec.SPRING_DAMPING_RATIO, 0f)
        assertEquals(300f, StatsSpec.SPRING_STIFFNESS, 0f)
        assertEquals(25, StatsSpec.STAGGER_DELAY_MS)
    }

    @Test
    fun springSpecIsUnderDampedWithSection83Parameters() {
        val spec: SpringSpec<Float> = spring(
            dampingRatio = StatsSpec.SPRING_DAMPING_RATIO,
            stiffness = StatsSpec.SPRING_STIFFNESS,
        )
        assertEquals(0.6f, spec.dampingRatio, 0f)
        assertEquals(300f, spec.stiffness, 0f)
        assertTrue("阻尼比必须小于 1 才有过冲与回弹", spec.dampingRatio < 1f)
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
    fun analyticOvershootMatchesSection52() {
        // exp(-π·ζ / sqrt(1-ζ²))，ζ = 0.6。
        val zeta = StatsSpec.SPRING_DAMPING_RATIO.toDouble()
        val theoretical = exp(-PI * zeta / sqrt(1.0 - zeta * zeta))
        assertEquals(0.09478, theoretical, 1e-4)
        // 首个峰值理论时刻 π / (ω0·sqrt(1-ζ²))，ω0 = sqrt(300)。
        val omega0 = sqrt(StatsSpec.SPRING_STIFFNESS.toDouble())
        val peakSeconds = PI / (omega0 * sqrt(1.0 - zeta * zeta))
        assertEquals(227.0, peakSeconds * 1000.0, 1.0)
    }

    @Test
    fun composeSpringOvershootsThenFallsBackAndSettles() {
        val animation = TargetBasedAnimation(
            animationSpec = spring(
                dampingRatio = StatsSpec.SPRING_DAMPING_RATIO,
                stiffness = StatsSpec.SPRING_STIFFNESS,
            ),
            typeConverter = Float.VectorConverter,
            initialValue = 0f,
            targetValue = 1f,
        )
        assertEquals(0f, animation.getValueFromNanos(0L), 1e-6f)
        val durationMs = animation.durationNanos / 1_000_000L
        var peak = Float.NEGATIVE_INFINITY
        var peakMs = 0L
        var troughAfterPeak = Float.POSITIVE_INFINITY
        var troughMs = 0L
        for (ms in 0..durationMs) {
            val value = animation.getValueFromNanos(ms * 1_000_000L)
            if (value > peak) {
                peak = value
                peakMs = ms
            }
            if (peakMs > 0L && ms > peakMs && value < troughAfterPeak) {
                troughAfterPeak = value
                troughMs = ms
            }
        }
        // 峰值约 1.0948，时刻约 227 毫秒。
        assertEquals(1.0948f, peak, 0.002f)
        assertEquals(227.0, peakMs.toDouble(), 15.0)
        // 峰值之后回落到 1 以下，形成可见回弹。
        assertTrue("峰值之后应回落，谷值实际 $troughAfterPeak @ ${troughMs}ms", troughAfterPeak < 1f - 1e-4f)
        // 动画结束时收敛到目标值 1。
        val end = animation.getValueFromNanos(animation.durationNanos)
        assertEquals(1f, end, 1e-2f)
        assertTrue(durationMs > 0L)
    }

    @Test
    fun growingCentsClampsDuringOvershoot() {
        // 过冲阶段进度大于 1 时金额封顶在目标值，不超过目标值。
        val target = 123_456L
        assertEquals(0f, StatsSpec.clampedProgress(-0.2f), 0f)
        assertEquals(1f, StatsSpec.clampedProgress(1.0948f), 0f)
        assertEquals(1f, StatsSpec.clampedProgress(1f), 0f)
        assertEquals(0L, StatsSpec.growingCents(target, 0f))
        assertEquals(target / 2, StatsSpec.growingCents(target, 0.5f))
        assertEquals(target, StatsSpec.growingCents(target, 1f))
        assertEquals(target, StatsSpec.growingCents(target, 1.0948f))
        assertEquals(target, StatsSpec.growingCents(target, 2f))
        assertEquals(0L, StatsSpec.growingCents(target, -1f))
    }

    @Test
    fun growingCentsNeverExceedsTargetAlongSpringCurve() {
        val animation = TargetBasedAnimation(
            animationSpec = spring(
                dampingRatio = StatsSpec.SPRING_DAMPING_RATIO,
                stiffness = StatsSpec.SPRING_STIFFNESS,
            ),
            typeConverter = Float.VectorConverter,
            initialValue = 0f,
            targetValue = 1f,
        )
        val target = 50_633L
        var maxShown = 0L
        var sawPartial = false
        var sawOvershoot = false
        val durationNs = animation.durationNanos
        var ns = 0L
        while (ns <= durationNs) {
            val progress = animation.getValueFromNanos(ns)
            if (progress > 1f) sawOvershoot = true
            val shown = StatsSpec.growingCents(target, progress)
            if (shown in 1 until target) sawPartial = true
            if (shown > maxShown) maxShown = shown
            assertTrue("金额超过目标值：$shown > $target", shown <= target)
            ns += 1_000_000L
        }
        assertTrue("曲线应出现大于 1 的过冲", sawOvershoot)
        assertTrue("生长期间应出现 0 与目标值之间的中间读数", sawPartial)
        assertEquals(target, maxShown)
    }

    @Test
    fun staggerCompletesLastRowWithinReasonableWindow() {
        // 错开延迟在 animateTo 之前，由协程 delay 完成；每行延迟为 index × 25 毫秒。
        val lastRowStartDelay = (StatsSpec.MAX_ROWS - 1) * StatsSpec.STAGGER_DELAY_MS
        assertEquals(750, lastRowStartDelay)
        val screen = File("src/main/java/com/realtimesalary/ui/stats/StatsScreen.kt")
            .takeIf { it.isFile }
            ?: File("app/src/main/java/com/realtimesalary/ui/stats/StatsScreen.kt")
        if (screen.isFile) {
            val text = screen.readText(Charsets.UTF_8)
            val delayIndex = text.indexOf("delay(index * StatsSpec.STAGGER_DELAY_MS.toLong())")
            val animateIndex = text.indexOf("scale.animateTo(")
            assertTrue("应使用协程 delay 实现错开延迟", delayIndex > 0)
            assertTrue("delay 必须出现在 animateTo 之前", animateIndex > delayIndex)
            assertFalse("不再使用 tween 缓动", text.contains("StatsSpec.EASING"))
        }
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
    fun writesSpringSamplesForMilestoneReport() {
        val animation = TargetBasedAnimation(
            animationSpec = spring(
                dampingRatio = StatsSpec.SPRING_DAMPING_RATIO,
                stiffness = StatsSpec.SPRING_STIFFNESS,
            ),
            typeConverter = Float.VectorConverter,
            initialValue = 0f,
            targetValue = 1f,
        )
        val builder = StringBuilder()
        builder.append("t_ms,progress,clamped,overshoot").append("\r\n")
        val durationMs = animation.durationNanos / 1_000_000L
        var ms = 0L
        while (ms <= durationMs) {
            val value = animation.getValueFromNanos(ms * 1_000_000L)
            val clamped = StatsSpec.clampedProgress(value)
            builder.append(
                String.format(Locale.ROOT, "%d,%.6f,%.6f,%.6f", ms, value, clamped, value - 1f),
            ).append("\r\n")
            ms += 1_000_000L // 1 毫秒
        }
        val directory = File("build/reports/m5")
        directory.mkdirs()
        val file = File(directory, "animation-spring-samples.csv")
        file.writeText(builder.toString(), Charsets.UTF_8)
        assertTrue(file.isFile)
        assertTrue(file.length() > 0L)
        assertTrue(abs(animation.durationNanos) > 0L)
    }
}
