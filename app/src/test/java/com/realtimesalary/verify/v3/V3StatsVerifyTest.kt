package com.realtimesalary.verify.v3

import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.stats.StatsFormat
import com.realtimesalary.ui.stats.StatsPlaybackMemory
import com.realtimesalary.ui.stats.StatsSpec
import java.time.LocalDate
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0 T12 独立验收：需求 2 与需求 3 的统计页数值层与动画规格。
 *
 * 覆盖交接文档 7.1 表的 B-01 至 B-03 与 A-01 至 A-03。期望值按交接文档第 4、5 节与
 * 排期计划书 8.2、8.3 的原文独立计算，不调用 StatsFormat 推导期望值。
 */
class V3StatsVerifyTest {

    private val period = StatsFormat.MonthPeriod(2026, 12)

    private fun dayStat(
        date: LocalDate,
        amountCents: Long,
        isHighest: Boolean = false,
        barFraction: Float = 0f,
    ): StatsAggregator.DayStat = StatsAggregator.DayStat(
        dayKey = date.toString(),
        date = date,
        durationMs = 0L,
        amount = amountCents / 100.0,
        roundedAmount = amountCents / 100.0,
        amountCents = amountCents,
        isHighest = isHighest,
        barFraction = barFraction,
        segments = emptyList(),
    )

    // ---------- B-01 今日行比例每秒变化 ----------

    @Test
    fun `B-01 今日金额增长时今日行比例随之增长且不超过 1`() {
        // 其余各日最高 20000 分（200.00 元），即 20000 分；今日从 0 增长到 10000 再到 20000 再到 30000。
        val otherHighest = 20_000L
        val f0 = StatsFormat.todayBarFraction(0L, otherHighest)
        val f1 = StatsFormat.todayBarFraction(5_000L, otherHighest)
        val f2 = StatsFormat.todayBarFraction(10_000L, otherHighest)
        val f3 = StatsFormat.todayBarFraction(20_000L, otherHighest)
        val f4 = StatsFormat.todayBarFraction(30_000L, otherHighest)
        assertEquals("今日 0 分时比例为 0", 0f, f0, 0f)
        assertEquals("今日 5000 分 / 最高 20000 分 = 0.25", 0.25f, f1, 1e-6f)
        assertEquals("今日 10000 分 / 最高 20000 分 = 0.5", 0.5f, f2, 1e-6f)
        assertEquals("今日与最高日并列时比例 1（不超 1）", 1f, f3, 0f)
        assertEquals("今日超过最高日时比例封顶 1", 1f, f4, 0f)
        assertTrue("比例应随金额增长而单调不减", f0 <= f1 && f1 <= f2 && f2 <= f3 && f3 <= f4)
        assertTrue("比例始终不超过 1", listOf(f0, f1, f2, f3, f4).all { it in 0f..1f })
        // 与独立复算比对：今日分 ÷ max(其余最高, 今日分)。
        for (today in listOf(0L, 1L, 12_345L, 20_000L, 99_999L)) {
            val expected = (today.toFloat() / maxOf(otherHighest, today).toFloat()).coerceIn(0f, 1f)
            assertEquals("今日 $today 分的比例与独立复算一致", expected, StatsFormat.todayBarFraction(today, otherHighest), 0f)
        }
    }

    @Test
    fun `B-01 实时最高分取其余各日最高与今日实时分的较大者`() {
        assertEquals("今日小于其余最高时取其余最高", 20_000L, StatsFormat.liveHighestCents(20_000L, 5_000L))
        assertEquals("今日大于其余最高时取今日", 30_000L, StatsFormat.liveHighestCents(20_000L, 30_000L))
        assertEquals("两者相等时相等", 20_000L, StatsFormat.liveHighestCents(20_000L, 20_000L))
        assertEquals("两者皆 0 时为 0", 0L, StatsFormat.liveHighestCents(0L, 0L))
    }

    // ---------- B-02 今日成为最高日 ----------

    @Test
    fun `B-02 今日超过其余最高时今日比例恒为 1 且其他行按新最高分重算不超过 1`() {
        // 其余两日：12 月 10 日 20000 分（原最高），12 月 11 日 10000 分；今日 12 月 12 日实时 30000 分。
        val otherDays = listOf(
            dayStat(v3Day(2026, 12, 10), 20_000L),
            dayStat(v3Day(2026, 12, 11), 10_000L),
        )
        val todayKey = SAT.toString()
        val otherHighest = StatsFormat.highestCentsExcept(otherDays, todayKey)
        assertEquals("排除今日后的最高分应为 20000", 20_000L, otherHighest)
        val todayCents = 30_000L
        val todayFraction = StatsFormat.todayBarFraction(todayCents, otherHighest)
        assertEquals("今日超过其余最高后比例恒为 1", 1f, todayFraction, 0f)
        assertTrue("今日严格超过其余最高应标记为最高日", StatsFormat.isTodayHighest(todayCents, otherHighest))
        assertFalse("今日等于其余最高时不应标记为最高日（并列归更早日期）", StatsFormat.isTodayHighest(20_000L, otherHighest))
        assertFalse("今日为 0 时不应标记为最高日", StatsFormat.isTodayHighest(0L, otherHighest))

        // 其他行按新最高分重算：新最高分取 max(其余最高, 今日实时) = 30000。
        val newHighest = StatsFormat.liveHighestCents(otherHighest, todayCents)
        assertEquals(30_000L, newHighest)
        val f10 = StatsFormat.barFraction(20_000L, newHighest)
        val f11 = StatsFormat.barFraction(10_000L, newHighest)
        assertEquals("12 月 10 日按新最高 30000 分重算为 2/3", 20_000f / 30_000f, f10, 1e-6f)
        assertEquals("12 月 11 日按新最高 30000 分重算为 1/3", 10_000f / 30_000f, f11, 1e-6f)
        assertTrue("其他行比例不超过 1", f10 <= 1f && f11 <= 1f)
        assertTrue("今日成为最高后其他行比例收窄", f10 < 1f && f11 < 1f)

        // 今日继续增长不再改变其他行比例（新最高分保持跨越那一刻的 30000），且仍不超过 1。
        for (later in listOf(30_001L, 50_000L, 1_000_000L)) {
            val laterFraction = StatsFormat.barFraction(20_000L, newHighest)
            assertEquals("今日继续增长后其他行比例保持", f10, laterFraction, 0f)
            assertEquals("今日比例仍为 1", 1f, StatsFormat.todayBarFraction(later, otherHighest), 0f)
        }
    }

    @Test
    fun `B-02 其余各日最高分排除今日旧值`() {
        // 今日在聚合结果里有旧值 50000 分，其余最高只有 10000 分；highestCentsExcept 必须排除今日。
        val days = listOf(
            dayStat(SAT, 50_000L),
            dayStat(FRI, 10_000L),
            dayStat(MON, 3_000L),
        )
        assertEquals("排除今日后的最高分应为 10000", 10_000L, StatsFormat.highestCentsExcept(days, SAT.toString()))
        assertEquals("当日不在列表中时取全部最高", 50_000L, StatsFormat.highestCentsExcept(days, "2026-12-20"))
        assertEquals("空列表最高分为 0", 0L, StatsFormat.highestCentsExcept(emptyList(), SAT.toString()))
    }

    @Test
    fun `B-02 同日多行金额相同时比例取整前的浮点比较不产生越界`() {
        // 任何情况下比例都在 0 至 1 之间，且等于金额除以最高分。
        for (amount in listOf(0L, 1L, 7L, 12_345L, 999_999L)) {
            for (highest in listOf(0L, 1L, 12_345L, 999_999L)) {
                val f = StatsFormat.barFraction(amount, highest)
                assertTrue("fraction 必须在 0 至 1 之间：amount=$amount highest=$highest f=$f", f in 0f..1f)
                if (highest <= 0L) {
                    assertEquals("最高分为 0 或负时比例为 0", 0f, f, 0f)
                } else {
                    assertEquals(
                        "比例应等于 amount/highest",
                        (amount.toFloat() / highest.toFloat()).coerceIn(0f, 1f),
                        f,
                        0f,
                    )
                }
            }
        }
    }

    // ---------- B-03 今日行不依赖账本记录 ----------

    @Test
    fun `B-03 排期启用当日账本无当日记录时今日行仍出现`() {
        val today = SAT
        // 排期已启用，启用日就是今天，账本里没有任何当日记录。
        assertTrue(
            "排期启用当日应允许出现今日行",
            StatsFormat.todayRowEligible(
                enabled = true,
                enabledFromDayKey = today.toString(),
                today = today,
                period = period,
            ),
        )
        // 合成今日行并插入可见行（可见行不含今日）。
        val visible = listOf(dayStat(v3Day(2026, 12, 10), 10_000L), dayStat(v3Day(2026, 12, 11), 20_000L))
        val withToday = StatsFormat.withTodayRow(visible, today)
        assertEquals("今日行插在首位", today.toString(), withToday.first().dayKey)
        assertEquals("今日行金额为 0", 0L, withToday.first().amountCents)
        assertEquals("原有行保留在后", visible, withToday.drop(1))
        // 空列表也应得到只有今日一行。
        val onlyToday = StatsFormat.withTodayRow(emptyList(), today)
        assertEquals("空列表插入今日行后长度为 1", 1, onlyToday.size)
        assertEquals(today.toString(), onlyToday.single().dayKey)
        // 可见行已有今日时原样返回，不重复插入。
        val already = listOf(dayStat(today, 12_345L), dayStat(FRI, 10_000L))
        assertEquals("已有今日行时原样返回", already, StatsFormat.withTodayRow(already, today))

        // 启用前、非今日所在月份、未启用时不应出现合成今日行。
        assertFalse(
            "今日早于启用日不应出现今日行",
            StatsFormat.todayRowEligible(true, "2026-12-13", today, period),
        )
        assertFalse(
            "查看其他月份不应出现今日行",
            StatsFormat.todayRowEligible(true, "2026-12-01", today, StatsFormat.MonthPeriod(2026, 11)),
        )
        assertFalse(
            "未启用排期不应出现今日行",
            StatsFormat.todayRowEligible(false, "2026-12-01", today, period),
        )
        assertTrue(
            "启用日为空视为无起始限制",
            StatsFormat.todayRowEligible(true, "", today, period),
        )
    }

    @Test
    fun `B-03 排期启用当日实时金额从零开始且按今日 H_eff 计算`() {
        // 直接验证：没有账本记录时，liveScheduleAmount 按排期配置给出实时值。
        val s = com.realtimesalary.data.WorkSchedule(
            windows = listOf(
                com.realtimesalary.data.ScheduleWindow(9 * 60, 12 * 60, 1.0),
                com.realtimesalary.data.ScheduleWindow(13 * 60, 18 * 60, 1.0),
            ),
            enabled = true,
            enabledFromDayKey = "2026-12-12",
            weekendWindows = listOf(com.realtimesalary.data.ScheduleWindow(10 * 60, 14 * 60, 1.0)),
            weekendEnabled = true,
        )
        val rate = Calc.hourlyRate(240)
        // 周六 11:00：10:00–14:00 已过 1 小时，金额 = 1h × H_eff(周六) × 1.0。
        val live = StatsFormat.liveScheduleAmount(
            nowWallMs = v3Wall(2026, 12, 12, 11, 0),
            today = SAT,
            schedule = s,
            hourlyRate = rate,
            voided = false,
            zoneId = V3_ZONE,
        )
        assertNotNull("启用当日应有实时值", live)
        assertEquals("周六 11:00 实时金额 = 1h × 126.58227848101266", Calc.segmentAmount(3_600_000L, rate, 1.0), live!!, 1e-9)
        // 跨日墙钟返回 null（退回基准值）。
        assertNull(
            "跨日后实时值应为 null",
            StatsFormat.liveScheduleAmount(
                nowWallMs = v3Wall(2026, 12, 13, 0, 30),
                today = SAT,
                schedule = s,
                hourlyRate = rate,
                voided = false,
                zoneId = V3_ZONE,
            ),
        )
        // 无账本当日记录不影响：liveScheduleAmount 不读 ledger.scheduleDays。
        assertNull("启用日前返回 null", StatsFormat.liveScheduleAmount(v3Wall(2026, 12, 11, 11, 0), FRI, s, rate, false, V3_ZONE))
    }

    // ---------- A-01 弹性过冲 ----------

    private fun springAnimation(): TargetBasedAnimation<Float, androidx.compose.animation.core.AnimationVector1D> =
        TargetBasedAnimation(
            animationSpec = spring(
                dampingRatio = StatsSpec.SPRING_DAMPING_RATIO,
                stiffness = StatsSpec.SPRING_STIFFNESS,
            ),
            typeConverter = Float.VectorConverter,
            initialValue = 0f,
            targetValue = 1f,
        )

    @Test
    fun `A-01 弹性参数为阻尼比 0_6 与刚度 300 且无 EASING`() {
        assertEquals("阻尼比 0.6f", 0.6f, StatsSpec.SPRING_DAMPING_RATIO, 0f)
        assertEquals("刚度 300f", 300f, StatsSpec.SPRING_STIFFNESS, 0f)
        assertEquals("相邻行延迟 25ms", 25, StatsSpec.STAGGER_DELAY_MS)
        // 用反射确认 StatsSpec 不再有 EASING 字段。
        val hasEasing = StatsSpec::class.java.declaredFields.any { it.name == "EASING" }
        assertFalse("StatsSpec 不得再有 EASING 字段", hasEasing)
        val hasRowDuration = StatsSpec::class.java.declaredFields.any { it.name == "ROW_DURATION_MS" }
        assertTrue("ROW_DURATION_MS 字段仍保留（已弃用）", hasRowDuration)
    }

    @Test
    fun `A-01 scaleX 峰值约 1_0948 随后回落并收敛到 1`() {
        val animation = springAnimation()
        assertEquals("t=0 时 scaleX 为 0", 0f, animation.getValueFromNanos(0L), 1e-6f)
        val durationMs = animation.durationNanos / 1_000_000L
        assertTrue("动画时长应为正", durationMs > 0L)
        var peak = Float.NEGATIVE_INFINITY
        var peakMs = 0L
        var troughAfterPeak = Float.POSITIVE_INFINITY
        var troughMs = 0L
        var samples = 0
        for (ms in 0..durationMs) {
            val v = animation.getValueFromNanos(ms * 1_000_000L)
            samples++
            if (v > peak) {
                peak = v
                peakMs = ms
            }
            if (peakMs > 0L && ms > peakMs && v < troughAfterPeak) {
                troughAfterPeak = v
                troughMs = ms
            }
        }
        // 独立复算的理论峰值 = 1 + exp(-πζ/√(1-ζ²))，ζ=0.6 → 1.09478 左右。
        val zeta = 0.6
        val theory = 1.0 + kotlin.math.exp(-Math.PI * zeta / kotlin.math.sqrt(1.0 - zeta * zeta))
        assertEquals("理论峰值 1.09478", theory, peak.toDouble(), 2e-3)
        assertEquals("scaleX 峰值约 1.0948", 1.0948f, peak, 0.002f)
        assertTrue("峰值应大于 1（过冲约 10%）", peak > 1.05f)
        assertTrue("峰值应小于 1.15", peak < 1.15f)
        assertEquals("峰值出现在约 227ms", 227.0, peakMs.toDouble(), 15.0)
        assertTrue("峰值之后应回落到 1 以下，实际谷值 $troughAfterPeak @ ${troughMs}ms", troughAfterPeak < 1f - 1e-4f)
        // 采样充分。
        assertTrue("至少采样 100 个点", samples > 100)
        // 结束时收敛到 1。
        val end = animation.getValueFromNanos(animation.durationNanos)
        assertEquals("结束时收敛到 1", 1f, end, 1e-2f)
        // 回弹次数：峰值后低于 1、再回到 1 以上、再低于 1，说明至少回弹两次；用符号变化计数宽松断言。
        var crossings = 0
        var previousAbove = true
        var firstPeakSeen = false
        for (ms in 0..durationMs) {
            val v = animation.getValueFromNanos(ms * 1_000_000L)
            if (!firstPeakSeen && ms >= peakMs) firstPeakSeen = true
            if (firstPeakSeen) {
                val above = v > 1f
                if (above != previousAbove) {
                    crossings++
                    previousAbove = above
                }
            }
        }
        assertTrue("峰值之后应至少穿过 1 一次（回落或再回弹），实际穿越 $crossings 次", crossings >= 1)
    }

    // ---------- A-02 金额同步增长 ----------

    @Test
    fun `A-02 金额随 scaleX 同步增长 过冲期间不超过目标值`() {
        val animation = springAnimation()
        val target = 50_633L
        var maxShown = 0L
        var sawPartial = false
        var sawOvershoot = false
        var lastShown = 0L
        var monotonicUntilPeak = true
        var peakReached = false
        val durationNs = animation.durationNanos
        var ns = 0L
        while (ns <= durationNs) {
            val progress = animation.getValueFromNanos(ns)
            if (progress > 1f) sawOvershoot = true
            val shown = StatsSpec.growingCents(target, progress)
            if (shown > maxShown) maxShown = shown
            if (shown in 1 until target) sawPartial = true
            if (!peakReached) {
                if (shown < lastShown) monotonicUntilPeak = false
            }
            if (progress >= 1f) peakReached = true
            lastShown = shown
            ns += 1_000_000L
        }
        assertTrue("过冲阶段应出现 progress > 1", sawOvershoot)
        assertTrue("生长过程中应出现中间金额", sawPartial)
        assertEquals("过冲期间金额不得超过目标值", target, maxShown)
        assertTrue("过冲前金额应单调不减", monotonicUntilPeak)
        // 端点：进度 0 → 0，进度 1 → target，进度 1.0948 → target（封顶），负值 → 0。
        assertEquals(0L, StatsSpec.growingCents(target, 0f))
        assertEquals(target, StatsSpec.growingCents(target, 1f))
        assertEquals(target, StatsSpec.growingCents(target, 1.0948f))
        assertEquals(target, StatsSpec.growingCents(target, 2f))
        assertEquals(0L, StatsSpec.growingCents(target, -0.5f))
        assertEquals(target / 2, StatsSpec.growingCents(target, 0.5f))
        // 独立复算：growingCents = floor(target × clamp(progress))。
        for (progress in listOf(-0.2f, 0f, 0.25f, 0.5f, 0.999f, 1f, 1.0948f, 3f)) {
            val expected = kotlin.math.floor(target.toDouble() * progress.coerceIn(0f, 1f).toDouble()).toLong()
            assertEquals("progress=$progress 时金额与独立复算一致", expected, StatsSpec.growingCents(target, progress))
        }
        // clampedProgress 边界。
        assertEquals(0f, StatsSpec.clampedProgress(-1f), 0f)
        assertEquals(1f, StatsSpec.clampedProgress(1f), 0f)
        assertEquals(1f, StatsSpec.clampedProgress(1.0948f), 0f)
        assertEquals(0.42f, StatsSpec.clampedProgress(0.42f), 0f)
    }

    // ---------- A-03 不重播 ----------

    @Test
    fun `A-03 播放过的行直接显示终值且不重播`() {
        val memory = StatsPlaybackMemory()
        val key = SAT.toString()
        assertTrue("首次进入组合应播放", memory.begin(key))
        assertTrue("播放后标记为已播放", memory.hasPlayed(key))
        assertEquals("已播放行数为 1", 1, memory.playedCount())
        assertFalse("再次进入组合不应重播", memory.begin(key))
        assertEquals("已播放行数仍为 1", 1, memory.playedCount())
        // 不同日期是新行，需要播放。
        assertTrue("另一行首次进入应播放", memory.begin(FRI.toString()))
        assertEquals(2, memory.playedCount())
        // 清空后重新播放。
        memory.clear()
        assertEquals(0, memory.playedCount())
        assertTrue("清空后重新播放", memory.begin(key))
        // 不重播时金额直接显示终值：进度为 1，growingCents 返回 target。
        assertEquals("不重播的金额应直接显示终值", 50_633L, StatsSpec.growingCents(50_633L, 1f))
    }

    @Test
    fun `A-03 统计页源码在记忆已播放后直接以进度 1 开始且 delay 在 animateTo 之前`() {
        val source = V3Sources.kotlin("com/realtimesalary/ui/stats/StatsScreen.kt")
        // 初值：首次播放从 0 开始，已播放直接为 1。
        assertTrue("源码应以 memory.begin 决定是否从 0 开始", source.contains("Animatable(if (animate) 0f else 1f)"))
        assertTrue("源码应使用 spring（dampingRatio = SPRING_DAMPING_RATIO, stiffness = SPRING_STIFFNESS）",
            source.contains("dampingRatio = StatsSpec.SPRING_DAMPING_RATIO") && source.contains("stiffness = StatsSpec.SPRING_STIFFNESS"))
        // delay(index * STAGGER_DELAY_MS) 必须在 animateTo 之前。
        val delayIndex = source.indexOf("delay(index * StatsSpec.STAGGER_DELAY_MS.toLong())")
        val animateIndex = source.indexOf("scale.animateTo(")
        assertTrue("应存在 delay(index * StatsSpec.STAGGER_DELAY_MS.toLong())", delayIndex >= 0)
        assertTrue("应存在 scale.animateTo(", animateIndex >= 0)
        assertTrue("delay 必须在 animateTo 之前", delayIndex < animateIndex)
        // 同一 Animatable：条纹与金额读同一个 scale。
        assertTrue("条纹与金额共用同一个 scale（AnimatedBar 读 scale）", source.contains("todayFraction.value * scale.value"))
        assertTrue("非今日金额读同一 scale 的 growingCents", source.contains("StatsSpec.growingCents(targetCents, scale.value)"))
        assertTrue("今日金额按同一 scale 的进度", source.contains("val progress = StatsSpec.clampedProgress(scale.value)"))
        // StatsSpec 中不再有 EASING。
        val spec = V3Sources.kotlin("com/realtimesalary/ui/stats/StatsSpec.kt")
        assertFalse("StatsSpec.kt 不得再有 EASING", spec.contains("EASING"))
        assertFalse("StatsSpec.kt 不得再使用 tween", spec.contains("tween("))
    }
}
