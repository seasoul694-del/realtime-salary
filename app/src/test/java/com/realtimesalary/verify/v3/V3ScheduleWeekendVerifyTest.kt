package com.realtimesalary.verify.v3

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.StatsAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0 T12 独立验收：需求 1 的数据模型、计费内核与结算物化。
 *
 * 覆盖交接文档 7.1 表的 W-01 至 W-11 与 W-08b。所有期望值由本文件与 [Calc] 独立复算，
 * 不调用被验收实现的推导结果作为期望。
 */
class V3ScheduleWeekendVerifyTest {

    private fun win(startHour: Int, startMinute: Int, endHour: Int, endMinute: Int, multiplier: Double): ScheduleWindow =
        ScheduleWindow(startHour * 60 + startMinute, endHour * 60 + endMinute, multiplier)

    private val weekday8: List<ScheduleWindow> = listOf(
        win(9, 0, 12, 0, 1.0),
        win(13, 0, 18, 0, 1.0),
    )

    private val weekend4: List<ScheduleWindow> = listOf(win(10, 0, 14, 0, 1.0))

    private fun schedule(
        weekday: List<ScheduleWindow> = weekday8,
        weekend: List<ScheduleWindow> = weekend4,
        weekendEnabled: Boolean = true,
        enabled: Boolean = true,
        enabledFromDayKey: String = "2026-12-01",
    ): WorkSchedule = WorkSchedule(
        windows = weekday,
        enabled = enabled,
        enabledFromDayKey = enabledFromDayKey,
        weekendWindows = weekend,
        weekendEnabled = weekendEnabled,
    )

    private fun at(day: java.time.LocalDate, hour: Int, minute: Int): java.time.LocalDateTime =
        java.time.LocalDateTime.of(day.year, day.monthValue, day.dayOfMonth, hour, minute)

    private fun ledger(schedule: WorkSchedule = schedule()): Ledger = Ledger(
        version = 1,
        settings = v3Settings(),
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
        schedule = schedule,
        scheduleDays = emptyList(),
    )

    // ---------- W-01 至 W-05 ----------

    @Test
    fun `W-01 isWeekend 七天判定 周六周日为真 周一至周五为假`() {
        // 2026-12-07 是周一，连续七天从周一到周日。
        val monday = v3Day(2026, 12, 7)
        assertEquals("起点应为周一", java.time.DayOfWeek.MONDAY, monday.dayOfWeek)
        val expected = mapOf(
            0 to false, 1 to false, 2 to false, 3 to false, 4 to false,
            5 to true, 6 to true,
        )
        for ((offset, want) in expected) {
            val date = monday.plusDays(offset.toLong())
            assertEquals("$date 的 isWeekend 判定", want, ScheduleRules.isWeekend(date))
        }
        // 换一个月再验证一次，避免只对 12 月成立。
        val feb = v3Day(2026, 2, 2)
        assertEquals(java.time.DayOfWeek.MONDAY, feb.dayOfWeek)
        for (offset in 0..6) {
            val date = feb.plusDays(offset.toLong())
            assertEquals(
                "$date 的 isWeekend 判定应与星期一致",
                date.dayOfWeek == java.time.DayOfWeek.SATURDAY || date.dayOfWeek == java.time.DayOfWeek.SUNDAY,
                ScheduleRules.isWeekend(date),
            )
        }
    }

    @Test
    fun `W-02 windowsFor 工作日返回工作日套`() {
        val s = schedule()
        // 周一至周五都取工作日套，与周末套内容无关。
        for (date in listOf(v3Day(2026, 12, 7), v3Day(2026, 12, 8), v3Day(2026, 12, 9), v3Day(2026, 12, 10), v3Day(2026, 12, 11))) {
            assertEquals("$date 应返回工作日套", weekday8, ScheduleRules.windowsFor(s, date))
            assertFalse("$date 不是周末", ScheduleRules.isWeekend(date))
        }
    }

    @Test
    fun `W-03 windowsFor 周末未启用返回工作日套沿用`() {
        val s = schedule(weekendEnabled = false)
        assertEquals("周六未启用独立排期应沿用工作日套", weekday8, ScheduleRules.windowsFor(s, SAT))
        assertEquals("周日未启用独立排期应沿用工作日套", weekday8, ScheduleRules.windowsFor(s, SUN))
        // 周末套里有内容但开关关闭，仍沿用工作日套。
        val withContent = schedule(weekend = listOf(win(10, 0, 16, 0, 2.0)), weekendEnabled = false)
        assertEquals("开关关闭时周末套内容不生效", weekday8, ScheduleRules.windowsFor(withContent, SAT))
    }

    @Test
    fun `W-04 windowsFor 周末启用且有段返回周末套`() {
        val s = schedule()
        assertEquals("周六返回周末套", weekend4, ScheduleRules.windowsFor(s, SAT))
        assertEquals("周日返回周末套", weekend4, ScheduleRules.windowsFor(s, SUN))
        val custom = schedule(weekend = listOf(win(10, 0, 12, 0, 1.5), win(14, 0, 18, 0, 2.0)))
        assertEquals("周日也返回同一套周末段", custom.weekendWindows, ScheduleRules.windowsFor(custom, SUN))
    }

    @Test
    fun `W-05 windowsFor 周末启用但空返回空列表`() {
        val s = schedule(weekend = emptyList(), weekendEnabled = true)
        assertTrue("周六启用但空应为空列表", ScheduleRules.windowsFor(s, SAT).isEmpty())
        assertTrue("周日启用但空应为空列表", ScheduleRules.windowsFor(s, SUN).isEmpty())
        assertEquals("工作日不受影响", weekday8, ScheduleRules.windowsFor(s, MON))
    }

    // ---------- W-06 与 W-07 ----------

    @Test
    fun `W-06 两套 H_eff 不同 工作日 63_29113924050633 周末 126_58227848101266`() {
        val s = schedule()
        val weekday = ScheduleCalculator.rates(v3Settings(), s, MON)
        val weekend = ScheduleCalculator.rates(v3Settings(), s, SAT)

        assertEquals("工作日 W=8 小时", 480, weekday.windowMinutes)
        assertEquals("工作日 H_eff", 63.29113924050633, weekday.hourlyRate, 1e-12)
        assertEquals("周末 W=4 小时", 240, weekend.windowMinutes)
        assertEquals("周末 H_eff", 126.58227848101266, weekend.hourlyRate, 1e-12)

        // 与独立复算表逐位比对。
        assertEquals("工作日 H_eff 与独立复算一致", Calc.hourlyRate(480), weekday.hourlyRate, 1e-12)
        assertEquals("周末 H_eff 与独立复算一致", Calc.hourlyRate(240), weekend.hourlyRate, 1e-12)
        assertEquals("工作日每秒跳动", 0.017580872011251757, weekday.perSecondAmount, 1e-18)
        assertEquals("周末每秒跳动", 0.035161744022503515, weekend.perSecondAmount, 1e-18)
        assertEquals("两套自适应小数位都是 2", 2, weekday.decimals)
        assertEquals("两套自适应小数位都是 2", 2, weekend.decimals)
        // 周日与周六用同一套，结果相同。
        val sunday = ScheduleCalculator.rates(v3Settings(), s, SUN)
        assertEquals("周日与周六同套 H_eff 相同", weekend.hourlyRate, sunday.hourlyRate, 0.0)
        assertTrue("工作日与周末 H_eff 必须不同", weekday.hourlyRate != weekend.hourlyRate)
    }

    @Test
    fun `W-07 两套当日窗口全额都等于 D 且 W 乘 H_eff 等于 D`() {
        val s = schedule()
        // D = M / (p - x) = 10000 / (21.75 - 2)，实测 506.32911392405066。
        assertEquals("D 实测值", 506.32911392405066, Calc.dailyWage, 1e-12)
        for ((label, date) in listOf("工作日" to MON, "周末" to SAT)) {
            val rates = ScheduleCalculator.rates(v3Settings(), s, date)
            // 核心性质：W × H_eff == D。
            assertEquals("$label 的 W × H_eff 应等于 D", Calc.dailyWage, rates.windowHours * rates.hourlyRate, 1e-9)
            // 当日窗口全额等于 W × H_eff。
            assertEquals("$label 的当日窗口全额应等于 D", Calc.dailyWage, rates.fullAmount, 1e-9)
            // 整日结算（两套都只有本日段时）应等于 D。
            val whole = ScheduleCalculator.fullDayBilling(date, s, rates.hourlyRate, V3_ZONE, includePreviousDayTail = false)
            assertEquals("$label 整日金额应等于 D", Calc.dailyWage, whole.amount, 1e-9)
            assertEquals("$label 整日窗口秒数应为 W×3600", rates.windowMinutes * 60L, whole.totalWindowSeconds)
            assertEquals("$label 整日进度应为 1", 1.0, whole.progressFraction, 1e-12)
        }
    }

    /** 构造「工作日套有跨午夜段、周末套是 10:00–14:00」的两套配置。 */
    private fun crossWeekdaySchedule(): WorkSchedule = schedule(
        weekday = listOf(win(22, 0, 2, 0, 1.0)),
        weekend = listOf(win(10, 0, 14, 0, 1.0)),
        weekendEnabled = true,
    )

    /**
     * W-08 口径已由主人 2026-12-19 裁决「按新的一天那套」固定，本测试组按裁决字面重写：
     * - 周五部分用周五工作日套的时段与倍率；
     * - 周六凌晨用周六周末套的时段与倍率（周六周末套无跨午夜段时为 0，有跨午夜段时取周六周末套的窗口与倍率）；
     * - 周一凌晨同理取周一工作日套。
     */
    @Test
    fun `W-08 周五 22 点至 24 点用工作日套时段与倍率`() {
        val s = crossWeekdaySchedule()
        val fridayRate = ScheduleCalculator.rates(v3Settings(), s, FRI).hourlyRate
        // 工作日套只有一段 22:00–02:00，跨午夜按整段 4 小时计 W，W=240 分钟。
        assertEquals("周五 W 为 4 小时", 240, ScheduleCalculator.rates(v3Settings(), s, FRI).windowMinutes)
        assertEquals("周五 H_eff 与独立复算一致", Calc.hourlyRate(240), fridayRate, 0.0)
        val billing = ScheduleCalculator.dayBilling(at(FRI, 23, 59), s, fridayRate)
        // 到 23:59 本日已过 22:00–23:59 = 119 分钟；周五那套含跨午夜段，凌晨 00:00–02:00 的 120 分钟
        // 也取周五工作日套的窗口（倍率 1.0），合并成一个 slice。
        val expectedElapsed = Calc.segmentAmount(119 * 60_000L + 7_200_000L, fridayRate, 1.0)
        assertEquals("周五到 23:59 的金额 = 本日 119 分钟 + 凌晨 120 分钟，按 1.0", expectedElapsed, billing.amount, 1e-9)
        assertEquals("周五工作日套只有 1 段，合并成一个 slice", 1, billing.slices.size)
        assertEquals("周五的窗口倍率为 1.0", 1.0, billing.slices[0].window.multiplier, 0.0)
        assertTrue("没有独立的昨日尾巴列表", billing.previousDayTail.isEmpty())
        // 整日 24:00：22:00–24:00 两小时。
        val whole = ScheduleCalculator.fullDayBilling(FRI, s, fridayRate, V3_ZONE, includePreviousDayTail = true)
        assertEquals("周五整日含凌晨段 2h + 晚间段 2h，倍率 1.0，等于 4h × H_eff = D", Calc.dailyWage, whole.amount, 1e-9)
    }

    @Test
    fun `W-08 周六凌晨用周末套时段与倍率 周末套无跨午夜段时为 0`() {
        val s = crossWeekdaySchedule()
        val satRate = ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate
        assertEquals("周六 H_eff 按周六周末套 W=4h", Calc.hourlyRate(240), satRate, 0.0)
        val billing = ScheduleCalculator.dayBilling(at(SAT, 1, 0), s, satRate)
        // 周六周末套是 10:00–14:00、没有跨午夜段：按裁决周六 00:00–02:00 不产生任何金额。
        assertEquals("周六凌晨金额为 0", 0.0, billing.amount, 0.0)
        assertTrue("没有来自周五工作日套的尾巴", billing.previousDayTail.isEmpty())
        assertTrue("周六 weekend 套 10:00 尚未开始，无已产生分段", billing.segments.isEmpty())
        assertEquals("周六已过窗口秒数为 0", 0L, billing.elapsedWindowSeconds)
        assertEquals("周六总窗口秒数仍为周末套 W×3600", 4 * 3600L, billing.totalWindowSeconds)
        // 窗口判定同样取周六周末套：周六 01:00 尚未上班。
        val pos = ScheduleCalculator.position(at(SAT, 1, 0), s)
        assertFalse("周六 01:00 不在窗口内", pos.isInsideWindow)
        assertEquals(ScheduleCalculator.State.NOT_STARTED, pos.state)
        assertEquals("下一段为周末套第 1 段 10:00", 1, pos.nextWindowIndex)
        // 周六整日：本日只有周末套 10:00–14:00 一段 4 小时，等于 D。
        val whole = ScheduleCalculator.fullDayBilling(SAT, s, satRate, V3_ZONE, includePreviousDayTail = true)
        assertEquals("周六整日只按周末套 10:00–14:00 得 D", Calc.dailyWage, whole.amount, 1e-9)
        assertEquals("周六整日只有一段", 1, whole.segments.size)
        assertEquals("该段起点为周六 10:00", at(SAT, 10, 0).atZone(V3_ZONE).toInstant().toEpochMilli(), whole.segments[0].startWallMs)
        assertEquals("倍率取周末套 1.0", 1.0, whole.segments[0].multiplier, 0.0)
        // 周五与周六两日金额之和：周五 D + 周六 D（两日各自按自己那套结算），没有跨日尾巴重叠。
        val fri = ScheduleCalculator.fullDayBilling(FRI, s, ScheduleCalculator.rates(v3Settings(), s, FRI).hourlyRate, V3_ZONE, includePreviousDayTail = true)
        assertEquals(2.0 * Calc.dailyWage, fri.amount + whole.amount, 1e-9)
    }

    @Test
    fun `W-08 主情景 工作日 22-02(2_0) 与周末 10-14(1_0) 周五 22 至 24 工作日套 周六用周末套`() {
        // 主情景：工作日套 09:00–12:00(1.0) + 22:00–02:00(2.0)，W=7h；周末套 10:00–14:00(1.0)，W=4h。
        val s = schedule(
            weekday = listOf(win(9, 0, 12, 0, 1.0), win(22, 0, 2, 0, 2.0)),
            weekend = listOf(win(10, 0, 14, 0, 1.0)),
            weekendEnabled = true,
        )
        val friRate = Calc.hourlyRate(420)
        val satRate = Calc.hourlyRate(240)
        assertEquals(friRate, ScheduleCalculator.rates(v3Settings(), s, FRI).hourlyRate, 1e-12)
        assertEquals(satRate, ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate, 1e-12)
        // 周五全天：09:00–12:00 的 3 小时 × 1.0，加 22:00–02:00 窗口在周五的凌晨 2 小时与晚间 2 小时共 4 小时 × 2.0，
        // 全部用周五工作日套 H_eff = D / 7；22:00–24:00 这部分为 2 小时 × H_eff(周五) × 2.0。
        val friWhole = ScheduleCalculator.fullDayBilling(FRI, s, friRate, V3_ZONE, includePreviousDayTail = true)
        val friMidnightPart = Calc.segmentAmount(2 * 3_600_000L, friRate, 2.0)
        assertEquals(
            "周五全天含 09–12(1.0) 3h 与 22:00–02:00 窗口 4h×2.0",
            3.0 * friRate * 1.0 + 4.0 * friRate * 2.0,
            friWhole.amount,
            1e-9,
        )
        assertEquals("周五 22:00–24:00 部分 = 2h × H_eff(周五) × 2.0", friMidnightPart, friRate * 2.0 * 2.0, 1e-9)
        // 周六 00:00–02:00：周六周末套没有跨午夜段，金额为 0；周六 10:00–14:00 按周末套 4 小时 × H_eff(周六) × 1.0。
        val satDawn = ScheduleCalculator.dayBilling(at(SAT, 1, 0), s, satRate)
        assertEquals("周六凌晨 00:00–02:00 不计", 0.0, satDawn.amount, 0.0)
        val satWhole = ScheduleCalculator.fullDayBilling(SAT, s, satRate, V3_ZONE, includePreviousDayTail = true)
        assertEquals("周六全天只按周末套 10–14 得 D", Calc.dailyWage, satWhole.amount, 1e-9)
        assertEquals("周六只有周末套一段", 1, satWhole.segments.size)
        assertEquals("周六段倍率取周末套 1.0", 1.0, satWhole.segments[0].multiplier, 0.0)
        assertEquals("周六段起点 10:00", at(SAT, 10, 0).atZone(V3_ZONE).toInstant().toEpochMilli(), satWhole.segments[0].startWallMs)
        // 两日金额之和 = 周五（含倍率 2.0）× 周五 H_eff + 周六 D。
        assertEquals(friWhole.amount + Calc.dailyWage, friWhole.amount + satWhole.amount, 1e-9)
    }

    @Test
    fun `W-08d 周末套自身有跨午夜段时 周六凌晨取周末套窗口与倍率 不含工作日套`() {
        // 工作日套 09:00–12:00(1.0) + 22:00–02:00(2.0)；周末套 10:00–14:00(1.0) + 22:00–02:00(1.5)。
        val s = schedule(
            weekday = listOf(win(9, 0, 12, 0, 1.0), win(22, 0, 2, 0, 2.0)),
            weekend = listOf(win(10, 0, 14, 0, 1.0), win(22, 0, 2, 0, 1.5)),
            weekendEnabled = true,
        )
        val satRate = Calc.hourlyRate(480)
        assertEquals(satRate, ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate, 1e-12)
        val dawn = ScheduleCalculator.dayBilling(at(SAT, 1, 0), s, satRate)
        // 周六 00:00–01:00：1 小时 × H_eff(周六) × 周末套第 2 段倍率 1.5。
        val expectedDawn = Calc.segmentAmount(3_600_000L, satRate, 1.5)
        assertEquals(expectedDawn, dawn.amount, 1e-12)
        assertTrue("previousDayTail 为空", dawn.previousDayTail.isEmpty())
        assertEquals("周六周末套两段", 2, dawn.slices.size)
        assertEquals("凌晨已过 1 小时记在周末套第 2 段", 3600L, dawn.slices[1].elapsedSecondsInDay)
        assertEquals("倍率取周六周末套 1.5 而非周五工作日套 2.0", 1.5, dawn.slices[1].window.multiplier, 0.0)
        // 窗口命中同样取周六周末套：01:00 命中第 2 段 22:00–02:00，归属周六。
        val hit = ScheduleCalculator.windowAt(at(SAT, 1, 0), s)!!
        assertEquals(2, hit.index)
        assertEquals(1.5, hit.window.multiplier, 0.0)
        assertEquals(SAT, hit.startDate)
        assertEquals("从 22:00 起算已过 3 小时（180 分钟）", 180, hit.elapsedMinutes)
        // 不可见周五工作日的 09–12 段与倍率 2.0。
        assertTrue("周六没有任何 2.0 倍率的分段", dawn.segments.none { it.multiplier == 2.0 })
        val satWhole = ScheduleCalculator.fullDayBilling(SAT, s, satRate, V3_ZONE, includePreviousDayTail = true)
        // 周六全天 = 周末套 4h×1.0 + 4h×1.5 = 10h × H_eff(周六) = 10 × 63.29113924050633 = 632.9113924050633。
        assertEquals(satRate * 10.0, satWhole.amount, 1e-9)
        // 实时读数的 slices 为周末套两段：slices[0] 是 10:00–14:00 的 4h（倍率 1.0），
        // slices[1] 是 22:00–02:00 窗口，凌晨 00:00–02:00 的 2h 尾巴与晚间 22:00–24:00 的 2h 共 4h（倍率 1.5），
        // 同一窗口的凌晨段与晚间段按 v0.2.0 既有口径合并成一条 Segment（起点为当日零点，时长为两段之和）。
        assertEquals("实时 slices 为周末套两段", 2, satWhole.slices.size)
        assertEquals("slices[0] 上午 4h，倍率 1.0", 4 * 3_600_000L, satWhole.slices[0].segment!!.durationMs)
        assertEquals(1.0, satWhole.slices[0].window.multiplier, 0.0)
        assertEquals("slices[1] 含凌晨 2h + 晚间 2h = 4h，倍率 1.5", 4 * 3_600_000L, satWhole.slices[1].segment!!.durationMs)
        assertEquals(1.5, satWhole.slices[1].window.multiplier, 0.0)
        assertEquals("slices[1] 已过窗口秒数含凌晨与晚间两部分", 4 * 3600L, satWhole.slices[1].elapsedSecondsInDay)
        // 逐段金额之和等于全天金额：
        assertEquals(satWhole.amount, satWhole.slices.sumOf { it.amount }, 1e-9)
        // 每个分段倍率只可能来自周末套的 1.0 或 1.5，不含工作日套的 2.0。
        assertTrue("周六没有任何 2.0 倍率", satWhole.segments.none { it.multiplier == 2.0 })
    }

    @Test
    fun `W-08b 周末套无跨午夜段时 周日凌晨不产生来自周五的尾巴`() {
        // 周末套 10:00–14:00 无跨午夜段；周六与周日 00:00–02:00 都没有窗口，金额为 0。
        val s = crossWeekdaySchedule()
        val satRate = ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate
        // 周六 09:00 前：周末套尚未开始。
        val before = ScheduleCalculator.dayBilling(at(SAT, 9, 0), s, satRate)
        // 周六 09:00 前没有任何已产生的分段：周六周末套无跨午夜段，不取周五工作日套的尾巴。
        assertEquals("周六 09:00 金额为 0", 0.0, before.amount, 0.0)
        val ownStarted = before.slices.filter { it.segment != null }
        assertTrue("周六自己的窗口 10:00 前不应开始", ownStarted.isEmpty())
        // 周日 00:00–02:00：周六、周日周末套都没有跨午夜段，周日凌晨没有任何金额。
        val sunRate = ScheduleCalculator.rates(v3Settings(), s, SUN).hourlyRate
        val sundayDawn = ScheduleCalculator.dayBilling(at(SUN, 1, 0), s, sunRate)
        assertEquals("周日凌晨 01:00 金额为 0", 0.0, sundayDawn.amount, 0.0)
        assertTrue("周日凌晨无尾巴分段", sundayDawn.previousDayTail.isEmpty())
        assertTrue("周日无任何产生的分段", sundayDawn.segments.isEmpty())
        val sundayAt14 = ScheduleCalculator.fullDayBilling(SUN, s, sunRate, V3_ZONE, includePreviousDayTail = true)
        assertEquals("周日整天只按周日周末套 10:00–14:00 得 D", Calc.dailyWage, sundayAt14.amount, 1e-9)
        assertEquals("周日整天只有一段", 1, sundayAt14.segments.size)
        val hit = ScheduleCalculator.windowAt(sundayAt14.segments[0].startWallMs, s, V3_ZONE)
        assertEquals("该段为 10:00 开始的周末套", 600, hit?.window?.startMinute ?: -1)
    }

    @Test
    fun `W-08 周六凌晨不计 周五工作日套有跨午夜段时 传入当日 H_eff 也得不到周五尾巴`() {
        // 2026-12-19 裁决「按新的一天那套」：周五 22:00–02:00 属工作日套，周六周末套是 10:00–14:00，
        // 因此周六凌晨 00:00–02:00 不产生任何金额，即使调用方传入不同 H_eff，金额仍为 0。
        val s = crossWeekdaySchedule()
        val fridayRate = ScheduleCalculator.rates(v3Settings(), s, FRI).hourlyRate
        val satRate = ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate
        val satDawn = ScheduleCalculator.dayBilling(at(SAT, 1, 0), s, satRate)
        assertEquals("周六 01:00 金额为 0", 0.0, satDawn.amount, 0.0)
        assertTrue("没有独立尾巴", satDawn.previousDayTail.isEmpty())
        assertTrue("周六周末套 10:00 尚未开始，无已产生分段", satDawn.segments.isEmpty())
        assertEquals("周六本日窗口尚未开始（10:00）", 0, satDawn.slices.count { it.segment != null })
        assertEquals("两套 W 相同时 H_eff 相同", fridayRate, satRate, 0.0)
        val customRate = 100.0
        val withCustom = ScheduleCalculator.dayBilling(at(SAT, 1, 0), s, customRate)
        assertEquals("周六凌晨无窗口，金额与 H_eff 无关恒为 0", 0.0, withCustom.amount, 0.0)
        assertTrue("传入 H_eff 与周五 H_eff 不同", customRate != fridayRate)
    }

    @Test
    fun `W-08c 两套倍率不同 周五 22 至 24 用工作日倍率 周六本日 10 至 14 用周末倍率`() {
        // 工作日套 22:00–02:00 倍率 2.0，周末套 10:00–14:00 倍率 1.5。
        val s = schedule(
            weekday = listOf(win(22, 0, 2, 0, 2.0)),
            weekend = listOf(win(10, 0, 14, 0, 1.5)),
            weekendEnabled = true,
        )
        val fridayRate = ScheduleCalculator.rates(v3Settings(), s, FRI).hourlyRate
        val satRate = ScheduleCalculator.rates(v3Settings(), s, SAT).hourlyRate
        val friWhole = ScheduleCalculator.fullDayBilling(FRI, s, fridayRate, V3_ZONE, includePreviousDayTail = false)
        assertEquals("周五 22:00–24:00 = 2h × H_eff(周五) × 2.0", Calc.segmentAmount(7_200_000L, fridayRate, 2.0), friWhole.amount, 1e-9)
        val satWhole = ScheduleCalculator.fullDayBilling(SAT, s, satRate, V3_ZONE, includePreviousDayTail = true)
        // 周六：周末套 10:00–14:00 倍率 1.5 = 4h × H_eff(周六) × 1.5；周六周末套没有跨午夜段，凌晨不产生尾巴。
        val own = Calc.segmentAmount(14_400_000L, satRate, 1.5)
        assertEquals("周六本日部分按周末套 1.5", own, satWhole.slices.sumOf { it.amount }, 1e-9)
        assertTrue("周六无独立尾巴", satWhole.previousDayTail.isEmpty())
        assertEquals("周六整日合计只有本日周末套部分", own, satWhole.amount, 1e-9)
        assertEquals("周六整日只有一段", 1, satWhole.segments.size)
        assertEquals("倍率取周末套 1.5", 1.5, satWhole.segments[0].multiplier, 0.0)
    }

    // ---------- W-09 旧账本兼容 ----------

    @Test
    fun `W-09 无新字段的旧 JSON 解析后与默认值一致且行为不变`() {
        // 这是 v0.2.0 之前形态的账本 JSON：没有 weekendWindows、weekendEnabled 两个键。
        val old = """
            {"version":1,"settings":{"mode":"MONTHLY","amount":10000.0,"dailyHours":8.0,"holidayDays":2,"payDaysPerMonth":21.75,"decimals":0,"keepScreenOn":false,"backgroundNotification":false},"sessions":[],"activeSessionId":null,"lastHeartbeatWallMs":0,"homeMode":"REALTIME","schedule":{"windows":[{"startMinute":540,"endMinute":720,"multiplier":1.0},{"startMinute":780,"endMinute":1080,"multiplier":1.0}],"enabled":true,"enabledFromDayKey":"2026-12-01"},"scheduleDays":[]}
        """.trimIndent()
        val decoded = com.realtimesalary.data.LedgerCodec.decode(old, V3_ZONE)
        val schedule = decoded.ledger.schedule
        assertTrue("旧账本无 weekendWindows 应为默认空列表", schedule.weekendWindows.isEmpty())
        assertFalse("旧账本无 weekendEnabled 应为默认 false", schedule.weekendEnabled)
        assertEquals("旧账本工作日套原样保留", weekday8, schedule.windows)
        // 行为：周末沿用工作日套，H_eff 与 v0.2.0 相同。
        val satRate = ScheduleCalculator.rates(v3Settings(), schedule, SAT)
        assertEquals("旧账本周六沿用工作日套 W=8h", 480, satRate.windowMinutes)
        assertEquals("旧账本周六 H_eff = 63.29113924050633", 63.29113924050633, satRate.hourlyRate, 1e-12)
        val sat = ScheduleCalculator.fullDayBilling(SAT, schedule, satRate.hourlyRate, V3_ZONE, includePreviousDayTail = false)
        assertEquals("旧账本周六整天按工作日套得 D", Calc.dailyWage, sat.amount, 1e-9)
        // 编码往返后周末字段仍为默认值。
        val round = com.realtimesalary.data.LedgerCodec.decode(com.realtimesalary.data.LedgerCodec.encode(decoded.ledger), V3_ZONE)
        assertEquals("往返后与解析结果一致", decoded.ledger, round.ledger)
        assertTrue("旧账本无警告", decoded.warnings.isEmpty())
    }

    // ---------- W-10 与 W-11 校验 ----------

    @Test
    fun `W-10 周末套重叠被拒 工作日套不受影响`() {
        val overlapped = schedule(
            weekday = weekday8,
            weekend = listOf(win(10, 0, 14, 0, 1.0), win(12, 0, 16, 0, 1.0)),
            weekendEnabled = true,
        )
        val result = ScheduleCalculator.validate(overlapped)
        assertTrue("周末套重叠应被拒", result is ScheduleCalculator.Validation.Invalid)
        val message = (result as ScheduleCalculator.Validation.Invalid).message
        assertTrue("拒绝文案应指出重叠：$message", message.contains("时间重叠"))
        // 工作日套本身是合法的：单独校验它应通过。
        val weekdayOnly = schedule(weekend = emptyList(), weekendEnabled = false)
        assertTrue("工作日套本身合法应通过", ScheduleCalculator.validate(weekdayOnly) is ScheduleCalculator.Validation.Valid)
        // 周末套合法的工作日套非法时，也应被拒。
        val badWeekday = schedule(weekday = listOf(win(9, 0, 12, 0, 1.0), win(11, 0, 13, 0, 1.0)))
        assertTrue("工作日套重叠也应被拒", ScheduleCalculator.validate(badWeekday) is ScheduleCalculator.Validation.Invalid)
        // 开关关闭时不校验周末套：即使周末套重叠也通过。
        val off = overlapped.copy(weekendEnabled = false)
        val offValid = ScheduleCalculator.validate(off)
        assertTrue("周末未启用时不校验周末套", offValid is ScheduleCalculator.Validation.Valid)
        assertEquals("weekendEnabled=false 时 weekendTotalMinutes 等于工作日总时长", 480, (offValid as ScheduleCalculator.Validation.Valid).weekendTotalMinutes)
    }

    @Test
    fun `W-11 24 小时上限对两套分别可达 00-00 到 23-59 与 23-59 到 23-58`() {
        // 反例：00:00–23:59（1439 分钟）与 23:59–23:58（1439 分钟），端点相接不算重叠，总时长 2878 分钟 > 1440。
        val overflow = listOf(win(0, 0, 23, 59, 1.0), win(23, 59, 23, 58, 1.0))
        // 工作日在周末未启用时溢出。
        val weekdayOverflow = WorkSchedule(windows = overflow, enabled = true, enabledFromDayKey = "2026-12-01")
        val r1 = ScheduleCalculator.validate(weekdayOverflow)
        assertTrue("工作日套超 24 小时应被拒", r1 is ScheduleCalculator.Validation.Invalid)
        assertEquals("当日工作时间不能超过 24 小时", (r1 as ScheduleCalculator.Validation.Invalid).message)
        // 周末套同样反例，且工作日套合法。
        val weekendOverflow = schedule(weekday = weekday8, weekend = overflow, weekendEnabled = true)
        val r2 = ScheduleCalculator.validate(weekendOverflow)
        assertTrue("周末套超 24 小时应被拒", r2 is ScheduleCalculator.Validation.Invalid)
        assertEquals("周末套超 24 小时文案与工作日相同", "当日工作时间不能超过 24 小时", (r2 as ScheduleCalculator.Validation.Invalid).message)
        // 周末未启用时该周末套不参与校验，工作日套合法则通过。
        val off = weekendOverflow.copy(weekendEnabled = false)
        val r3 = ScheduleCalculator.validate(off)
        assertTrue("周末未启用时周末套溢出不参与校验", r3 is ScheduleCalculator.Validation.Valid)
        // 24 小时整可达上限但合法：00:00–24:00 一段。
        val full = listOf(win(0, 0, 24, 0, 1.0))
        val fullSchedule = schedule(weekday = full, weekend = full, weekendEnabled = true)
        val r4 = ScheduleCalculator.validate(fullSchedule)
        assertTrue("整 24 小时合法应通过：$r4", r4 is ScheduleCalculator.Validation.Valid)
        val valid = r4 as ScheduleCalculator.Validation.Valid
        assertEquals("工作日总时长 1440", 1440, valid.totalMinutes)
        assertEquals("周末总时长 1440", 1440, valid.weekendTotalMinutes)
    }
}
