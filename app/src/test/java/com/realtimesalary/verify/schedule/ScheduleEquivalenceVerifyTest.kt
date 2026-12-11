package com.realtimesalary.verify.schedule

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.schedule.ScheduleFormat
import java.time.LocalDate
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：计费口径与排期计划书第 3 章（并入后 3.9 节）的逐条复算。
 *
 * 覆盖内容：
 * - 排期计划书 3.4（3.9.4）的等价性证明：W 等于 h 与时薪、全天金额的逐位关系。
 * - 排期计划书 3.7（3.9.7）的三组数值样例：W = 8 小时、7 小时、24 小时。
 * - 带倍率的 664.5569620253165 样例。
 * - 【专项】当日窗口全额与当日窗口目标必须取 D（W × H_eff），不得取含倍率满额；
 *   「还差」在该口径下为 245.25。
 *
 * 期望值一律由 [Ref] 按文档原文复算，或直接照抄设计文档印刷的数值；
 * 本文件不调用被验收实现的公式来推导期望值。
 */
class ScheduleEquivalenceVerifyTest {

    // ---------- 3.9.4 等价性证明 ----------

    @Test
    fun `3_9_4 基准量 D 与标准时薪按文档复算`() {
        val rates = ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule(1.0))!!
        // 设计文档 F-1：p′ = max(21.75 − 2, 1) = 19.75
        assertEquals(19.75, Ref.effectivePayDays, 0.0)
        // 设计文档 F-2：D = 10000 ÷ 19.75 = 506.32911392405066
        assertEquals(506.32911392405066, Ref.dailyWage, 0.0)
        assertEquals(506.32911392405066, rates.dailyWage, 0.0)
        // 设计文档 F-3：H = D ÷ 8 = 63.29113924050633
        assertEquals(63.29113924050633, Ref.standardHourlyRate, 0.0)
        assertEquals(63.29113924050633, rates.standardHourlyRate, 0.0)
    }

    @Test
    fun `3_9_4 W 等于 h 时排期时薪与标准时薪逐位相等`() {
        val rates = ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule(1.0))!!
        assertEquals(480, rates.windowMinutes)
        assertEquals(8.0, rates.windowHours, 0.0)
        // 排期计划书 3.4 原文「当 W 等于 h 时，H_eff = D ÷ W = D ÷ h = H，逐位相同」。
        assertEquals(rates.standardHourlyRate, rates.hourlyRate, 0.0)
        assertEquals(Ref.standardHourlyRate, rates.hourlyRate, 0.0)
    }

    @Test
    fun `3_9_4 W 等于 h 时全天金额逐位等于 D`() {
        val schedule = twoWindowSchedule(1.0)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val billing = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 10),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        // 排期计划书 3.4 原文「W × H_eff = D」。
        assertEquals(506.32911392405066, billing.amount, 0.0)
        assertEquals(Ref.dailyWage, billing.amount, 0.0)
        // 实时模式的同类对照：h × H = D，两者同值。
        assertEquals(rates.hourlyRate * 8.0, billing.amount, 0.0)
        assertEquals(28800L, billing.totalWindowSeconds)
    }

    @Test
    fun `3_9_4 W 不等于 h 时当日合计仍等于 D`() {
        // W = 7 小时：09:00–12:00 与 13:00–17:00
        val seven = scheduleOf(listOf(window(9, 0, 12, 0, 1.0), window(13, 0, 17, 0, 1.0)))
        val sevenRates = ScheduleCalculator.ratesOrNull(settings(), seven)!!
        val sevenBilling = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 10),
            schedule = seven,
            hourlyRate = sevenRates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(420, sevenRates.windowMinutes)
        assertEquals(Ref.dailyWage, sevenBilling.amount, 0.0)

        // W = 24 小时：00:00–24:00
        val wholeDay = scheduleOf(listOf(ScheduleWindow(0, 1440, 1.0)))
        val wholeRates = ScheduleCalculator.ratesOrNull(settings(), wholeDay)!!
        val wholeBilling = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 10),
            schedule = wholeDay,
            hourlyRate = wholeRates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(1440, wholeRates.windowMinutes)
        // W = 24 时 24 × (D ÷ 24) 的末位与 D 相差 1 个二进制末位，显示值仍为 506.33。
        assertEquals(Ref.dailyWage, wholeBilling.amount, 1e-12)
        assertEquals("506.33", MoneyFormat.format(wholeBilling.amount, 2))
    }

    // ---------- 3.9.7 三组数值样例 ----------

    @Test
    fun `3_9_7 样例 W 等于 8 小时`() {
        val rates = ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule(1.5))!!
        assertEquals(480, rates.windowMinutes)
        assertEquals(63.29113924050633, rates.hourlyRate, 0.0)
        assertEquals(0.017580872011251757, rates.perSecondAmount, 0.0)
        assertEquals(2, rates.decimals)
        assertEquals("0.017581", ScheduleFormat.perSecondLabel(rates.perSecondAmount))
        assertEquals(506.32911392405066, rates.fullAmount, 0.0)
        assertEquals("8:00", ScheduleFormat.durationLabel(rates.windowMinutes))
    }

    @Test
    fun `3_9_7 样例 W 等于 7 小时`() {
        val schedule = scheduleOf(listOf(window(9, 0, 12, 0, 1.0), window(13, 0, 17, 0, 1.0)))
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        assertEquals(420, rates.windowMinutes)
        assertEquals(72.33273056057867, rates.hourlyRate, 0.0)
        assertEquals(0.020092425155716298, rates.perSecondAmount, 0.0)
        assertEquals(2, rates.decimals)
        assertEquals("0.020092", ScheduleFormat.perSecondLabel(rates.perSecondAmount))
        assertEquals(506.32911392405066, rates.fullAmount, 0.0)
        assertEquals("7:00", ScheduleFormat.durationLabel(rates.windowMinutes))
    }

    @Test
    fun `3_9_7 样例 W 等于 24 小时`() {
        val schedule = scheduleOf(listOf(ScheduleWindow(0, 1440, 1.0)))
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        assertEquals(1440, rates.windowMinutes)
        assertEquals(21.09704641350211, rates.hourlyRate, 0.0)
        assertEquals(0.005860290670417253, rates.perSecondAmount, 1e-18)
        // W = 24 小时时 d 从 2 位升到 3 位，设计文档 2.4 第 170 行。
        assertEquals(3, rates.decimals)
        assertEquals("0.005860", ScheduleFormat.perSecondLabel(rates.perSecondAmount))
        assertEquals(Ref.dailyWage, rates.fullAmount, 1e-12)
        assertEquals("24:00", ScheduleFormat.timeLabel(1440))
        assertEquals("24:00", ScheduleFormat.durationLabel(1440))
    }

    @Test
    fun `3_9_7 带倍率样例合计 664_5569620253165`() {
        val schedule = twoWindowSchedule(1.5)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val billing = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 10),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        // 排期计划书 3.7 第 147 行：两段之和 664.5569620253165，显示 664.56。
        assertEquals(664.5569620253165, billing.amount, 0.0)
        assertEquals("664.56", MoneyFormat.format(billing.amount, 2))
        // 逐段：189.873417721519 与 474.6835443037975。
        assertEquals(189.873417721519, billing.slices[0].amount, 0.0)
        assertEquals(474.6835443037975, billing.slices[1].amount, 0.0)
        // 设计文档 2.6：逐段显示值之和 664.55 与当日合计显示 664.56 差一分，属既定口径。
        val displayedSum = MoneyFormat.roundTo(189.87 + 474.68, 2)
        assertEquals(664.55, displayedSum, 1e-9)
        assertFalse(displayedSum == MoneyFormat.roundTo(billing.amount, 2))
    }

    // ---------- 【专项】当日窗口全额与当日窗口目标取 D ----------

    @Test
    fun `专项 当日窗口全额取 D 不取含倍率满额`() {
        val schedule = twoWindowSchedule(1.5)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!

        // 专项要求：必须是 506.32911392405066，不得是 664.5569620253165。
        assertEquals(506.32911392405066, ScheduleHomeFormat.windowFullAmount(rates), 0.0)
        assertEquals("506.33", MoneyFormat.format(ScheduleHomeFormat.windowFullAmount(rates), 2))
        assertNotEquals(664.5569620253165, ScheduleHomeFormat.windowFullAmount(rates), 1e-9)

        // 含倍率满额确实存在，但不是本口径：差值 158.22784810126581 全部来自第二段的 1.5 倍率。
        val withMultiplier = ScheduleFormat.fullAmountWithMultiplier(schedule, rates.hourlyRate)
        assertEquals(664.5569620253165, withMultiplier, 0.0)
        assertEquals(158.22784810126581, withMultiplier - ScheduleHomeFormat.windowFullAmount(rates), 0.0)
    }

    @Test
    fun `专项 当日窗口目标取 D 且与含倍率满额不同`() {
        val rates = ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule(1.5))!!
        assertEquals(
            ScheduleHomeFormat.windowFullAmount(rates),
            ScheduleHomeFormat.windowTargetAmount(rates),
            0.0,
        )
        assertEquals(506.32911392405066, ScheduleHomeFormat.windowTargetAmount(rates), 0.0)
    }

    @Test
    fun `专项 13点45分的今日已赚与还差按 D 口径`() {
        val schedule = twoWindowSchedule(1.5)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        // 设计文档 F-10：189.873417721519 + 71.20253164556962 = 261.0759493670886
        assertEquals(261.0759493670886, billing.amount, 0.0)
        assertEquals(71.20253164556962, billing.slices[1].amount, 0.0)

        val remaining = ScheduleHomeFormat.remainingAmount(rates, billing.amount)
        // 专项要求：还差 = D − 今日已赚，未取整 245.25316455696208，显示 245.25。
        assertEquals(245.25316455696208, remaining, 0.0)
        assertEquals("245.25", MoneyFormat.format(remaining, 2))
        // 若误把含倍率满额当目标，会得到 403.48，必须被这张断言挡下。
        assertFalse(
            "还差不得按含倍率满额 664.5569620253165 计算",
            abs(remaining - 403.48101265822788) < 1e-6,
        )
    }

    @Test
    fun `专项 倍率四行不改变当日窗口全额与还差`() {
        val amountAt1345 = 261.0759493670886
        val expectedWithMultiplier = mapOf(
            1.0 to "506.33",
            1.5 to "664.56",
            2.0 to "822.78",
            3.0 to "1139.24",
        )
        for ((multiplier, withMultiplierText) in expectedWithMultiplier) {
            val schedule = twoWindowSchedule(multiplier)
            val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
            assertEquals(
                "第 2 段倍率 $multiplier 时当日窗口全额必须不变",
                506.32911392405066,
                ScheduleHomeFormat.windowFullAmount(rates),
                0.0,
            )
            assertEquals(
                "第 2 段倍率 $multiplier 时当日窗口全额显示必须不变",
                "506.33",
                MoneyFormat.format(ScheduleHomeFormat.windowFullAmount(rates), 2),
            )
            assertEquals(
                "第 2 段倍率 $multiplier 时还差必须不变",
                "245.25",
                MoneyFormat.format(ScheduleHomeFormat.remainingAmount(rates, amountAt1345), 2),
            )
            assertEquals(
                "含倍率满额随倍率变化",
                withMultiplierText,
                MoneyFormat.format(
                    ScheduleFormat.fullAmountWithMultiplier(schedule, rates.hourlyRate),
                    2,
                ),
            )
        }
    }

    @Test
    fun `F_11 与 F_13 的读数关系自洽`() {
        val rates = ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule(1.5))!!
        // W × H_eff = D 恒成立，不引入第二个变量，设计文档 2.8 第 3 条理由。
        assertEquals(rates.windowHours * rates.hourlyRate, rates.fullAmount, 0.0)
        assertEquals(Ref.dailyWage, rates.windowHours * rates.hourlyRate, 0.0)
    }

    // ---------- 13:45 其余读数 ----------

    @Test
    fun `13点45分进度与百分比符合 F_12`() {
        val schedule = twoWindowSchedule(1.5)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(13500L, billing.elapsedWindowSeconds)
        assertEquals(28800L, billing.totalWindowSeconds)
        assertEquals(0.46875, billing.progressFraction, 0.0)
        assertEquals("46%", ScheduleHomeFormat.percentText(billing))
        assertEquals("3:45 / 8:00", ScheduleHomeFormat.progressCaption(billing).removePrefix("当日窗口进度 "))
    }

    @Test
    fun `半开区间 12 点整属于第 2 段`() {
        // 首尾相接的两段：09:00–12:00 与 12:00–18:00，端点相接不算重叠。
        val adjacent = scheduleOf(listOf(window(9, 0, 12, 0, 1.0), window(12, 0, 18, 0, 1.5)))
        val rates = ScheduleCalculator.ratesOrNull(settings(), adjacent)!!
        assertTrue(ScheduleCalculator.validate(adjacent) is ScheduleCalculator.Validation.Valid)

        val atNoon = ScheduleCalculator.windowAt(wallOf(2026, 12, 11, 12, 0), adjacent, VZONE)!!
        assertEquals(2, atNoon.index)
        assertEquals(0L, atNoon.elapsedSeconds)

        val beforeNoon = ScheduleCalculator.windowAt(wallOf(2026, 12, 11, 11, 59, 59), adjacent, VZONE)!!
        assertEquals(1, beforeNoon.index)
        assertEquals(10799L, beforeNoon.elapsedSeconds)

        // 这两段的 W 为 540 分钟，H_eff = D ÷ 9 = 56.258790436005626。
        assertEquals(56.258790436005626, rates.hourlyRate, 0.0)
        val before = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 11, 59, 59),
            schedule = adjacent,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(Ref.segmentAmount(10_799_000L, Ref.hourlyRate(540), 1.0), before.amount, 1e-12)
        val noon = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 12, 0),
            schedule = adjacent,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(Ref.segmentAmount(10_800_000L, Ref.hourlyRate(540), 1.0), noon.amount, 1e-12)
        assertEquals("12:00 整点只把第 1 段补满一秒", 1.0, (noon.amount - before.amount) / Ref.perSecond(rates.hourlyRate), 1e-9)
        assertEquals(0.0, noon.slices[1].amount, 0.0)
    }

    @Test
    fun `跨午夜 W 等于 4 小时且开始日与次日凌晨合计等于 D`() {
        val schedule = scheduleOf(listOf(ScheduleWindow(1320, 120, 1.0)))
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        assertEquals(240, rates.windowMinutes)
        assertEquals(4.0, rates.windowHours, 0.0)
        assertEquals(126.58227848101266, rates.hourlyRate, 0.0)
        assertEquals(0.035161744022503515, rates.perSecondAmount, 0.0)
        assertEquals("0.035162", ScheduleFormat.perSecondLabel(rates.perSecondAmount))
        assertEquals(2, rates.decimals)

        // 开始日 12-10 只算 22:00 至 24:00，2 小时，253.16455696202533。
        val startDay = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 10),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(253.16455696202533, startDay.amount, 0.0)

        // 次日 12-11 到 02:00 只算 00:00 至 02:00 的尾巴，同样 253.16455696202533。
        val dawn = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 2, 0),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = true,
        )
        assertEquals(253.16455696202533, dawn.amount, 0.0)

        // 两日合计等于 D，设计文档 2.7 第 224 行「两日合计 506.33」。
        assertEquals(Ref.dailyWage, startDay.amount + dawn.amount, 0.0)

        // 次日作为完整自然日（含尾巴）金额等于 D，与 F-11 自洽。
        val nextDayFull = ScheduleCalculator.fullDayBilling(
            day = day(2026, 12, 11),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = true,
        )
        assertEquals(Ref.dailyWage, nextDayFull.amount, 0.0)

        // 开始日 23:30 已过 1.5 小时，189.873417721519，设计文档 2.7 第 226 行。
        val at2330 = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 10, 23, 30),
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(189.873417721519, at2330.amount, 1e-9)
    }

    @Test
    fun `跨午夜窗口在次日凌晨仍属开始日`() {
        val schedule = scheduleOf(listOf(ScheduleWindow(1320, 120, 1.0)))
        val hit = ScheduleCalculator.windowAt(wallOf(2026, 12, 11, 1, 30), schedule, VZONE)!!
        assertEquals(1, hit.index)
        assertEquals(LocalDate.of(2026, 12, 10), hit.startDate)
        assertEquals(12600L, hit.elapsedSeconds)
        assertEquals(14400L, hit.totalSeconds)
    }

    @Test
    fun `W 等于各段时长之和含跨午夜整段`() {
        assertEquals(480, twoWindowSchedule(1.5).totalWindowMinutes)
        assertEquals(240, scheduleOf(listOf(ScheduleWindow(1320, 120, 1.0))).totalWindowMinutes)
        assertEquals(1440, scheduleOf(listOf(ScheduleWindow(0, 1440, 1.0))).totalWindowMinutes)
        assertTrue(scheduleOf(listOf(ScheduleWindow(1320, 120, 1.0))).windows[0].crossesMidnight)
    }

    // ---------- 逐秒跳动序列（设计文档 2.4） ----------

    @Test
    fun `逐秒跳动序列 W 等于 8 小时与设计文档 2_4 逐格相同`() {
        val schedule = twoWindowSchedule(1.5)
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val expected = listOf(
            "0.00", "0.02", "0.04", "0.05", "0.07", "0.09", "0.11", "0.12", "0.14", "0.16", "0.18",
        )
        val actual = (0..10).map { second ->
            val billing = ScheduleCalculator.dayBilling(
                nowWallMs = wallOf(2026, 12, 11, 9, 0) + second * 1_000L,
                schedule = schedule,
                hourlyRate = rates.hourlyRate,
                zoneId = VZONE,
                includePreviousDayTail = false,
            )
            MoneyFormat.format(billing.amount, rates.decimals)
        }
        assertEquals(expected, actual)
    }

    @Test
    fun `逐秒跳动序列 W 等于 24 小时与设计文档 2_4 逐格相同`() {
        val schedule = scheduleOf(listOf(ScheduleWindow(0, 1440, 1.0)))
        val rates = ScheduleCalculator.ratesOrNull(settings(), schedule)!!
        val expected = listOf(
            "0.000", "0.006", "0.012", "0.018", "0.023", "0.029", "0.035", "0.041", "0.047", "0.053", "0.059",
        )
        val actual = (0..10).map { second ->
            val billing = ScheduleCalculator.dayBilling(
                nowWallMs = wallOf(2026, 12, 11, 0, 0) + second * 1_000L,
                schedule = schedule,
                hourlyRate = rates.hourlyRate,
                zoneId = VZONE,
                includePreviousDayTail = false,
            )
            MoneyFormat.format(billing.amount, rates.decimals)
        }
        assertEquals(expected, actual)
    }

    @Test
    fun `每秒跳动按 R_7 固定六位小数`() {
        assertEquals("0.017581", ScheduleFormat.perSecondLabel(Ref.perSecond(63.29113924050633)))
        assertEquals("0.020092", ScheduleFormat.perSecondLabel(Ref.perSecond(72.33273056057867)))
        assertEquals("0.005860", ScheduleFormat.perSecondLabel(Ref.perSecond(21.09704641350211)))
        assertEquals("0.035162", ScheduleFormat.perSecondLabel(Ref.perSecond(126.58227848101266)))
        assertEquals(6, ScheduleFormat.PER_SECOND_DECIMALS)
    }

    @Test
    fun `小数位自适应与文档 F_7 一致`() {
        assertEquals(2, Ref.decimals(63.29113924050633))
        assertEquals(2, Ref.decimals(72.33273056057867))
        assertEquals(3, Ref.decimals(21.09704641350211))
        assertEquals(2, Ref.decimals(126.58227848101266))
        assertEquals(2, ScheduleCalculator.ratesOrNull(settings(), twoWindowSchedule())!!.decimals)
    }

    @Test
    fun `保存校验文案与 8_2 原文一致`() {
        assertEquals(
            "至少需要一段工作时间",
            invalidMessage(scheduleOf(emptyList())),
        )
        assertEquals(
            "上下班时间不能相同",
            invalidMessage(scheduleOf(listOf(window(9, 0, 9, 0, 1.0)))),
        )
        assertEquals(
            "每段至少 5 分钟",
            invalidMessage(scheduleOf(listOf(ScheduleWindow(540, 543, 1.0)))),
        )
        assertEquals(
            "第 2 段与第 1 段时间重叠",
            invalidMessage(scheduleOf(listOf(window(9, 0, 12, 0, 1.0), window(11, 0, 18, 0, 1.0)))),
        )
        // 首尾相接不算重叠，半开区间 [上班, 下班)。
        assertTrue(
            ScheduleCalculator.validate(
                scheduleOf(listOf(window(9, 0, 12, 0, 1.0), window(12, 0, 18, 0, 1.0))),
            ) is ScheduleCalculator.Validation.Valid,
        )
        assertEquals(1440, (ScheduleCalculator.validate(
            scheduleOf(listOf(ScheduleWindow(0, 1440, 1.0))),
        ) as ScheduleCalculator.Validation.Valid).totalMinutes)
        assertTrue(ScheduleCalculator.validate(twoWindowSchedule()) is ScheduleCalculator.Validation.Valid)
    }

    /** 取校验失败文案；若意外通过则让断言失败并给出可读信息。 */
    private fun invalidMessage(schedule: com.realtimesalary.data.WorkSchedule): String =
        when (val validation = ScheduleCalculator.validate(schedule)) {
            is ScheduleCalculator.Validation.Invalid -> validation.message
            is ScheduleCalculator.Validation.Valid -> "意外通过校验，totalMinutes=${validation.totalMinutes}"
        }
}
