package com.realtimesalary.domain

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T3：计费内核按日期取时间段的测试。
 *
 * 覆盖交接文档 6.3 节 T3 完成标准：
 * 1. 3.4 节清单里 ScheduleCalculator.kt 的 8 处全部改为按日期取（其行为由本文件逐条验证）；
 * 2. validate 校验两套，Validation.Valid 带两个总时长；
 * 3. 工作日与周末的 H_eff 不同；两套的当日窗口全额都等于 D；跨午夜段按自然日当日那套取
 *    （2026-12-19 主人裁决「按新的一天那套」，周六凌晨用周末套，周一凌晨用工作日套）；
 *    24 小时上限对两套分别可达；
 * 4. W × H_eff == D 对工作日套与周末套都成立。
 *
 * 固定时区 Asia/Shanghai；基准设定 M = 10000、p = 21.75、x = 2、h = 8，得 D = 506.32911392405066。
 * 日期：2026-12-11 周五（工作日），12-12 周六，12-13 周日，12-14 周一。
 */
class ScheduleWeekendCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private val friday: LocalDate = LocalDate.of(2026, 12, 11)
    private val saturday: LocalDate = LocalDate.of(2026, 12, 12)
    private val sunday: LocalDate = LocalDate.of(2026, 12, 13)
    private val monday: LocalDate = LocalDate.of(2026, 12, 14)

    private val dailyWage: Double = 506.32911392405066

    private fun settings(
        amount: Double = 10_000.0,
        mode: PayMode = PayMode.MONTHLY,
        dailyHours: Double = 8.0,
        holidayDays: Int = 2,
    ): SalarySettings = SalarySettings(
        mode = mode,
        amount = amount,
        dailyHours = dailyHours,
        holidayDays = holidayDays,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute, endMinute, multiplier)

    /** 工作日套：09:00-12:00（1.0）与 13:00-18:00（1.0），W = 8 小时，H_eff = 63.29113924050633。 */
    private fun weekdayWindows(): List<ScheduleWindow> = listOf(
        window(540, 720, 1.0),
        window(780, 1080, 1.0),
    )

    /** 周末套：10:00-14:00（1.0），W = 4 小时，H_eff = 126.58227848101266。 */
    private fun weekendWindows(): List<ScheduleWindow> = listOf(
        window(600, 840, 1.0),
    )

    private fun schedule(
        weekday: List<ScheduleWindow> = weekdayWindows(),
        weekend: List<ScheduleWindow> = weekendWindows(),
        weekendEnabled: Boolean = true,
        enabledFromDayKey: String = "2026-12-01",
    ): WorkSchedule = WorkSchedule(
        windows = weekday,
        enabled = true,
        enabledFromDayKey = enabledFromDayKey,
        weekendWindows = weekend,
        weekendEnabled = weekendEnabled,
    )

    private fun at(date: LocalDate, hour: Int, minute: Int, second: Int = 0): LocalDateTime =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute, second))

    private fun hitOf(position: ScheduleCalculator.Position): ScheduleCalculator.WindowHit =
        position.hit ?: throw AssertionError("期望落在某段窗口内，实际状态为 ${position.state}")

    // ---------- W-06 工作日与周末的 H_eff 不同 ----------

    @Test
    fun `W-06 工作日与周末的排期时薪不同`() {
        val s = schedule()
        val weekday = ScheduleCalculator.rates(settings(), s, friday)
        val sat = ScheduleCalculator.rates(settings(), s, saturday)
        val sun = ScheduleCalculator.rates(settings(), s, sunday)

        assertEquals(480, weekday.windowMinutes)
        assertTrue(weekday.hourlyRate == 63.29113924050633)

        assertEquals(240, sat.windowMinutes)
        assertTrue(sat.hourlyRate == 126.58227848101266)
        assertEquals("周六与周日同一套", sat.hourlyRate, sun.hourlyRate, 0.0)
        assertEquals("周日与周六同一套 W", 240, sun.windowMinutes)

        // 周一回到工作日套
        val mon = ScheduleCalculator.rates(settings(), s, monday)
        assertTrue(mon.hourlyRate == weekday.hourlyRate)
        assertEquals(480, mon.windowMinutes)
    }

    @Test
    fun `周末启用但周末套为空时时薪为 null`() {
        val s = schedule(weekend = emptyList(), weekendEnabled = true)

        assertNull("周末不工作，算不出时薪", ScheduleCalculator.ratesOrNull(settings(), s, saturday))
        assertNotNull("工作日不受影响", ScheduleCalculator.ratesOrNull(settings(), s, friday))
    }

    @Test
    fun `周末未启用时周末沿用法日套`() {
        val s = schedule(weekendEnabled = false)

        val sat = ScheduleCalculator.rates(settings(), s, saturday)
        val fri = ScheduleCalculator.rates(settings(), s, friday)

        assertEquals(480, sat.windowMinutes)
        assertTrue(sat.hourlyRate == fri.hourlyRate)
    }

    // ---------- W-07 与核心性质：W × H_eff == D 对两套都成立 ----------

    @Test
    fun `W-07 工作日与周末两套的当日窗口全额都等于 D`() {
        val s = schedule()
        val weekday = ScheduleCalculator.rates(settings(), s, friday)
        val sat = ScheduleCalculator.rates(settings(), s, saturday)

        assertTrue("工作日套 fullAmount == D", weekday.fullAmount == dailyWage)
        assertTrue("周末套 fullAmount == D", sat.fullAmount == dailyWage)
        assertEquals(dailyWage, weekday.dailyWage, 0.0)
        assertEquals(dailyWage, sat.dailyWage, 0.0)
    }

    @Test
    fun `核心性质 W 乘 H_eff 等于 D 对两套都成立`() {
        val s = schedule()
        val weekday = ScheduleCalculator.rates(settings(), s, friday)
        val sat = ScheduleCalculator.rates(settings(), s, saturday)

        assertTrue("工作日套 W × H_eff == D", weekday.windowHours * weekday.hourlyRate == dailyWage)
        assertTrue("周末套 W × H_eff == D", sat.windowHours * sat.hourlyRate == dailyWage)
        assertEquals("工作日套 fullAmount 与乘积一致", weekday.fullAmount, weekday.windowHours * weekday.hourlyRate, 0.0)
        assertEquals("周末套 fullAmount 与乘积一致", sat.fullAmount, sat.windowHours * sat.hourlyRate, 0.0)
    }

    @Test
    fun `周末套与工作日套的每秒跳动与小数位各按自己的时薪推导`() {
        val s = schedule()
        val weekday = ScheduleCalculator.rates(settings(), s, friday)
        val sat = ScheduleCalculator.rates(settings(), s, saturday)

        assertTrue(weekday.perSecondAmount == 0.017580872011251757)
        assertTrue(sat.perSecondAmount == 0.035161744022503515)
        assertEquals(2, weekday.decimals)
        assertEquals(2, sat.decimals)
    }

    // ---------- validate：两套校验与两个总时长 ----------

    @Test
    fun `validate 通过时 Valid 带两个总时长`() {
        val s = schedule()
        val result = ScheduleCalculator.validate(s)

        assertTrue(result is ScheduleCalculator.Validation.Valid)
        val valid = result as ScheduleCalculator.Validation.Valid
        assertEquals("工作日套总时长", 480, valid.totalMinutes)
        assertEquals("周末套总时长", 240, valid.weekendTotalMinutes)
    }

    @Test
    fun `周末未启用时 Valid 的 weekendTotalMinutes 等于工作日总时长`() {
        val s = schedule(weekendEnabled = false)
        val valid = ScheduleCalculator.validate(s) as ScheduleCalculator.Validation.Valid

        assertEquals(480, valid.totalMinutes)
        assertEquals("周末沿用工作日", 480, valid.weekendTotalMinutes)
    }

    @Test
    fun `周末启用但周末套为空是合法且 weekendTotalMinutes 为 0`() {
        val s = schedule(weekend = emptyList(), weekendEnabled = true)
        val result = ScheduleCalculator.validate(s)

        assertTrue("周末不工作是合法配置", result is ScheduleCalculator.Validation.Valid)
        val valid = result as ScheduleCalculator.Validation.Valid
        assertEquals(480, valid.totalMinutes)
        assertEquals(0, valid.weekendTotalMinutes)
    }

    @Test
    fun `周末套重叠被拒且工作日套不受影响`() {
        val s = schedule(weekend = listOf(window(600, 840), window(800, 900)))
        val result = ScheduleCalculator.validate(s)

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        val message = (result as ScheduleCalculator.Validation.Invalid).message
        assertTrue("文案应指向周末套的重叠段：$message", message.contains("第 2 段与第 1 段") && message.contains("重叠"))
    }

    @Test
    fun `周末套非法而工作日套合法时仍拒绝保存`() {
        val s = schedule(weekend = listOf(window(600, 603)))
        val result = ScheduleCalculator.validate(s)

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals("每段至少 5 分钟", (result as ScheduleCalculator.Validation.Invalid).message)
    }

    @Test
    fun `周末套下班时间等于上班时间时拒绝保存`() {
        val s = schedule(weekend = listOf(window(600, 600)))
        val result = ScheduleCalculator.validate(s)

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals("上下班时间不能相同", (result as ScheduleCalculator.Validation.Invalid).message)
    }

    @Test
    fun `周末未启用时不校验周末套内容`() {
        // 周末未启用时即使周末套里有一段时长 3 分钟的数据也不影响校验，因为周末套此时不生效。
        val s = schedule(weekend = listOf(window(600, 603)), weekendEnabled = false)

        assertTrue(
            "周末未启用时不校验周末套，工作日套合法即通过",
            ScheduleCalculator.validate(s) is ScheduleCalculator.Validation.Valid,
        )
    }

    @Test
    fun `24 小时上限对工作日套可达`() {
        // 00:00-23:59 与 23:59-23:58 两段，端点相接不算重叠，总时长 2878 分钟超过 1440。
        val badWeekday = listOf(window(0, 1439), window(1439, 1438))
        val s = schedule(weekday = badWeekday, weekend = weekendWindows())

        val result = ScheduleCalculator.validate(s)
        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals("当日工作时间不能超过 24 小时", (result as ScheduleCalculator.Validation.Invalid).message)
    }

    @Test
    fun `24 小时上限对周末套可达`() {
        val badWeekend = listOf(window(0, 1439), window(1439, 1438))
        val s = schedule(weekday = weekdayWindows(), weekend = badWeekend)

        val result = ScheduleCalculator.validate(s)
        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals("当日工作时间不能超过 24 小时", (result as ScheduleCalculator.Validation.Invalid).message)
    }

    @Test
    fun `周末套恰好 24 小时允许保存`() {
        val wholeDay = listOf(window(0, 1440))
        val s = schedule(weekend = wholeDay)
        val valid = ScheduleCalculator.validate(s) as ScheduleCalculator.Validation.Valid

        assertEquals(1440, valid.weekendTotalMinutes)
    }

    // ---------- windowAt 与 position 按日期取 ----------

    @Test
    fun `周六 10 点到 14 点之间命中周末套的段`() {
        val s = schedule()
        val position = ScheduleCalculator.position(at(saturday, 11, 0), s)

        assertTrue(position.isInsideWindow)
        assertEquals(1, position.windowIndex)
        assertEquals(60, hitOf(position).elapsedMinutes)
        // 周末段 10:00-14:00 共 4 小时，11:00 已过 1 小时，剩余 3 小时 = 10800 秒
        assertEquals(3 * 3600L, hitOf(position).remainingSeconds)
        assertFalse("周六 09:00 不在周末套窗口内", ScheduleCalculator.position(at(saturday, 9, 30), s).isInsideWindow)
    }

    @Test
    fun `周五仍在工作日套的上午与下午段内`() {
        val s = schedule()
        val position = ScheduleCalculator.position(at(friday, 13, 45), s)

        assertTrue(position.isInsideWindow)
        assertEquals(2, position.windowIndex)
        assertEquals(45, hitOf(position).elapsedMinutes)
    }

    @Test
    fun `周六不在工作日套的 09 点到 12 点内`() {
        val s = schedule()
        // 工作日套的 09:00-12:00 在周六不生效，周末套 10:00 才开始。
        assertFalse(ScheduleCalculator.position(at(saturday, 9, 30), s).isInsideWindow)
    }

    @Test
    fun `周末启用但周末套为空时 position 返回已下班`() {
        val s = schedule(weekend = emptyList(), weekendEnabled = true)
        val position = ScheduleCalculator.position(at(saturday, 10, 0), s)

        assertEquals(ScheduleCalculator.State.FINISHED, position.state)
        assertNull(position.hit)
    }

    @Test
    fun `周末未启用时周六与周五同样落在工作日套窗口内`() {
        val s = schedule(weekendEnabled = false)
        val sat = ScheduleCalculator.position(at(saturday, 9, 30), s)

        assertTrue(sat.isInsideWindow)
        assertEquals(1, sat.windowIndex)
    }

    // ---------- dayBilling 按日期取 ----------

    @Test
    fun `周六 11 点的当日金额按周末套时薪计算`() {
        val s = schedule()
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        val billing = ScheduleCalculator.dayBilling(at(saturday, 11, 0), s, rates.hourlyRate)

        // 10:00-11:00 1 小时 × 126.58227848101266 × 1.0
        assertTrue(billing.amount == 126.58227848101266)
        assertEquals(3600L, billing.elapsedWindowSeconds)
        assertEquals(4 * 3600L, billing.totalWindowSeconds)
        assertEquals(1, billing.slices.size)
    }

    @Test
    fun `周五 13 点 45 分的当日金额按工作日套时薪计算`() {
        val s = schedule()
        val rates = ScheduleCalculator.rates(settings(), s, friday)
        val billing = ScheduleCalculator.dayBilling(at(friday, 13, 45), s, rates.hourlyRate)

        // 3 小时 × 63.29113924050633 + 0.75 小时 × 63.29113924050633 = 237.34177215189874
        assertTrue(billing.amount == 237.34177215189874)
        assertEquals(2, billing.slices.size)
    }

    @Test
    fun `周末套启用后周六 15 点金额已满 4 小时等于 D`() {
        val s = schedule()
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        val billing = ScheduleCalculator.dayBilling(at(saturday, 15, 0), s, rates.hourlyRate)

        assertTrue(billing.amount == dailyWage)
        assertEquals(4 * 3600L, billing.elapsedWindowSeconds)
        assertEquals(0.0, billing.progressFraction - 1.0, 0.0)
    }

    // ---------- 跨午夜：按自然日当日那套取（2026-12-19 主人裁决「按新的一天那套」） ----------

    @Test
    fun `跨午夜段开始日是周六时用周末套的倍率`() {
        // 周末套设 22:00-02:00（1.5），工作日套 09:00-18:00。
        val s = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(1320, 120, 1.5)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        // 周末 W = 4 小时 → H_eff = 126.58227848101266
        assertTrue(rates.hourlyRate == 126.58227848101266)

        val at2330 = ScheduleCalculator.dayBilling(at(saturday, 23, 30), s, rates.hourlyRate, includePreviousDayTail = false)
        // 22:00-23:30 1.5 小时 × 126.58227848101266 × 1.5
        assertTrue(at2330.amount == 1.5 * 126.58227848101266 * 1.5)

        // 周日 00:30 仍命中周六开始的跨午夜段，倍率取周六（周末套）的 1.5
        val at0030 = ScheduleCalculator.position(at(sunday, 0, 30), s)
        assertTrue(at0030.isInsideWindow)
        assertEquals(1.5, hitOf(at0030).window.multiplier, 0.0)
        assertEquals(saturday, hitOf(at0030).startDate)
    }

    @Test
    fun `周六凌晨取周六周末套 周末套无跨午夜段时金额为 0 且不命中窗口`() {
        val s = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = at(saturday, 1, 0).atZone(zone).toInstant().toEpochMilli(),
            schedule = s,
            hourlyRate = rates.hourlyRate,
            zoneId = zone,
        )

        // 周六周末套只有 10:00-14:00、没有跨午夜段：周六 00:00-01:00 不产生任何金额，
        // 周五工作日套的 22:00-02:00 尾巴不计入周六，周六也不重复借用周五的倍率 2.0。
        assertEquals("周六凌晨金额为 0", 0.0, billing.amount, 0.0)
        assertEquals("周六本日窗口只有周末套一段", 1, billing.slices.size)
        assertTrue("slices 里周末套那段尚未开始", billing.slices[0].isPending)
        assertTrue("没有独立尾巴", billing.previousDayTail.isEmpty())
        assertEquals("已过秒数为 0", 0L, billing.elapsedWindowSeconds)
        // 窗口判定同样按周六周末套：00:00-01:00 不在任何窗口内。
        val pos = ScheduleCalculator.position(at(saturday, 1, 0), s)
        assertFalse("周六 01:00 不在窗口内", pos.isInsideWindow)
        assertEquals(ScheduleCalculator.State.NOT_STARTED, pos.state)
        // 周五自己仍按周五工作日套：该套的 22:00-02:00 窗口在周五这天含凌晨 00:00-02:00 的 2h 与晚间 22:00-24:00 的 2h，
        // 早上 09:00-12:00 为 3h × 1.0，全部用周五工作日套 H_eff = D / 7；两段合计 3h + 2h + 2h = 7h，正好是 W。
        val friRate = ScheduleCalculator.rates(settings(), s, friday).hourlyRate
        assertEquals("周五 H_eff = D / 7", dailyWage / 7.0, friRate, 1e-12)
        val fri = ScheduleCalculator.fullDayBilling(friday, s, friRate, zone, includePreviousDayTail = true)
        assertEquals("周五两段", 2, fri.slices.size)
        assertEquals("周五 09:00-12:00 3h × 1.0", 3.0 * friRate * 1.0, fri.slices[0].amount, 1e-9)
        assertEquals("周五 22:00-02:00 窗口含凌晨 2h 与晚间 2h 共 4h × 2.0", 4.0 * friRate * 2.0, fri.slices[1].amount, 1e-9)
        assertEquals("周五全天 (3×1.0 + 4×2.0) × H_eff(周五)", 11.0 * friRate, fri.amount, 1e-9)
    }

    @Test
    fun `周六凌晨的尾巴取周六周末套自己的窗口与倍率`() {
        // 工作日套 09:00-12:00(1.0) 与 22:00-02:00(2.0)；周末套 10:00-14:00(1.0) 与 22:00-02:00(1.5)。
        val s = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val satRate = ScheduleCalculator.rates(settings(), s, saturday)
        // 周六周末套 W = 4 + 4 = 8h → H_eff = D / 8 = 63.29113924050633。
        assertEquals(480, satRate.windowMinutes)
        assertEquals(dailyWage / 8.0, satRate.hourlyRate, 1e-12)
        val billing = ScheduleCalculator.dayBilling(at(saturday, 1, 0), s, satRate.hourlyRate)
        // 周六 00:00-01:00 一小时 × H_eff(周六) × 倍率取周末套 1.5，而不是周五工作日套的 2.0。
        val expected = 1.0 * satRate.hourlyRate * 1.5
        assertEquals(expected, billing.amount, 1e-9)
        assertEquals("slices 为周六周末套两段", 2, billing.slices.size)
        assertTrue("previousDayTail 恒为空", billing.previousDayTail.isEmpty())
        // 跨午夜段是周末套第 2 段：倍率 1.5，凌晨已过 1 小时归入该段。
        val tailSlice = billing.slices[1]
        assertEquals(1.5, tailSlice.window.multiplier, 0.0)
        assertEquals(3600L, tailSlice.elapsedSecondsInDay)
        assertEquals(expected, tailSlice.amount, 1e-9)
        assertEquals(1, billing.segments.size)
        // 窗口判定：周六 01:00 命中周六周末套第 2 段 22:00-02:00，归属新的一天（周六）。
        val hit = hitOf(ScheduleCalculator.position(at(saturday, 1, 0), s))
        assertEquals(saturday, hit.startDate)
        assertEquals(2, hit.index)
        assertEquals(1.5, hit.window.multiplier, 0.0)
        // 到了周六中午 12:00，该窗口的凌晨部分（2h）与晚间部分（0）合并计入，金额为 2h × H_eff × 1.5。
        val noon = ScheduleCalculator.dayBilling(at(saturday, 12, 0), s, satRate.hourlyRate)
        assertEquals(2.0 * satRate.hourlyRate * 1.5, noon.slices[1].amount, 1e-9)
        assertEquals(2 * 3600L, noon.slices[1].elapsedSecondsInDay)
        assertEquals("整日分母仍为 W×3600 秒", 8 * 3600L, noon.totalWindowSeconds)
    }

    @Test
    fun `周日与周六同为周末套时尾巴并入 slices 不走 previousDayTail`() {
        // 周六与周日都用周末套，dayWindows == previousWindows，走 v0.2.0 单遍写法：
        // 周六 22:00-02:00 的尾巴并入周日 00:00-01:00 对应窗口，previousDayTail 为空。
        val s = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, sunday)
        val billing = ScheduleCalculator.dayBilling(at(sunday, 1, 0), s, rates.hourlyRate)

        assertEquals(1.0 * rates.hourlyRate * 1.5, billing.amount, 1e-9)
        assertTrue("两套相同：尾巴并入 slices", billing.previousDayTail.isEmpty())
        val crossSlice = billing.slices.single { it.window.multiplier == 1.5 }
        assertEquals(1.5, crossSlice.window.multiplier, 0.0)
        assertEquals(3600L, crossSlice.elapsedSecondsInDay)
    }

    @Test
    fun `周一凌晨取周一日工作日套 工作日套无跨午夜段时金额为 0`() {
        // 周末套有 22:00-02:00（1.5），工作日套只有 09:00-18:00（1.0）。
        // 周一按周一自己的工作日套取：工作日套没有跨午夜段，因此周一凌晨不产生任何金额，
        // 也不沿用周日周末套的 1.5 倍率或 22:00-02:00 窗口。
        val s = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, monday)
        // 周一按工作日套 W = 9 小时，H_eff = 506.32911392405066 / 9
        assertEquals(540, rates.windowMinutes)
        val expectedHourly = dailyWage / 9.0
        assertEquals(expectedHourly, rates.hourlyRate, 1e-9)

        val billing = ScheduleCalculator.dayBilling(at(monday, 1, 0), s, rates.hourlyRate)
        assertEquals("周一凌晨金额为 0", 0.0, billing.amount, 0.0)
        assertTrue("previousDayTail 恒为空", billing.previousDayTail.isEmpty())
        assertEquals("周一凌晨已过秒数为 0", 0L, billing.elapsedWindowSeconds)
        // 本日工作日套 09:00-18:00 一段尚未开始，slices 里仍只有它
        assertEquals(1, billing.slices.size)
        assertEquals(1.0, billing.slices[0].window.multiplier, 0.0)
        assertTrue(billing.slices[0].isPending)
        assertEquals("周一 01:00 尚未上班", ScheduleCalculator.State.NOT_STARTED, ScheduleCalculator.position(at(monday, 1, 0), s).state)
    }

    @Test
    fun `周一凌晨的尾巴取周一工作日套自己的窗口与倍率`() {
        // 工作日套 09:00-12:00(1.0) 与 22:00-02:00(2.0)；周末套 10:00-14:00(1.0) 与 22:00-02:00(1.5)。
        val s = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val monRate = ScheduleCalculator.rates(settings(), s, monday)
        // 周一工作日套 W = 3 + 4 = 7h → H_eff = D / 7。
        assertEquals(420, monRate.windowMinutes)
        assertEquals(dailyWage / 7.0, monRate.hourlyRate, 1e-12)
        val billing = ScheduleCalculator.dayBilling(at(monday, 1, 0), s, monRate.hourlyRate)
        // 周一 00:00-01:00 取周一工作日套第 2 段 22:00-02:00 的倍率 2.0，不是周日周末套的 1.5。
        val expected = 1.0 * monRate.hourlyRate * 2.0
        assertEquals(expected, billing.amount, 1e-9)
        assertEquals(2, billing.slices.size)
        assertEquals(2.0, billing.slices[1].window.multiplier, 0.0)
        assertEquals(3600L, billing.slices[1].elapsedSecondsInDay)
        assertTrue(billing.previousDayTail.isEmpty())
        val hit = hitOf(ScheduleCalculator.position(at(monday, 1, 0), s))
        assertEquals(monday, hit.startDate)
        assertEquals(2.0, hit.window.multiplier, 0.0)
        // 周日自己的晚间段仍按周日周末套：22:00-24:00 两小时 × H_eff(周日) × 1.5。
        val sunRate = ScheduleCalculator.rates(settings(), s, sunday)
        val sun = ScheduleCalculator.fullDayBilling(sunday, s, sunRate.hourlyRate, zone, includePreviousDayTail = false)
        assertEquals(2.0 * sunRate.hourlyRate * 1.5, sun.slices[1].amount, 1e-9)
    }

    @Test
    fun `周末未启用时两套相同 沿用单套写法且 previousDayTail 为空`() {
        // 周末未启用：周六与周日都取工作日套，与 v0.2.0 单套口径逐位一致。
        val s = schedule(weekendEnabled = false)
        val rates = ScheduleCalculator.rates(settings(), s, friday)
        val billing = ScheduleCalculator.dayBilling(at(friday, 10, 0), s, rates.hourlyRate)

        assertEquals(2, billing.slices.size)
        assertTrue("两套相同时尾巴并入 slices，previousDayTail 为空", billing.previousDayTail.isEmpty())
    }

    @Test
    fun `两套不同周末套有跨午夜段时 DayBilling segments 含本日与尾巴全部分段`() {
        val s = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        val billing = ScheduleCalculator.dayBilling(at(saturday, 1, 0), s, rates.hourlyRate)

        // 周六 01:00：周末套 22:00-02:00 的凌晨部分已过 1 小时，倍率取周末套 1.5；10:00-14:00 尚未开始。
        assertEquals(1, billing.segments.size)
        assertTrue(billing.segments.any { it.multiplier == 1.5 && it.durationMs == 3_600_000L })
        // 再把时刻挪到周六 11:00：10:00-14:00 已开始 1 小时，再加凌晨尾巴共 2 段。
        val noon = ScheduleCalculator.dayBilling(at(saturday, 11, 0), s, rates.hourlyRate)
        assertEquals(2, noon.segments.size)
        // 两个分段的倍率都来自周六周末套：10:00-14:00 是 1.0，22:00-02:00 是 1.5。
        assertEquals(listOf(1.0, 1.5), noon.segments.map { it.multiplier })
    }

    @Test
    fun `两套不同时周六 00 点到 01 点按周六周末套取 无跨午夜段时金额为 0`() {
        val s = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(600, 840, 1.0)),
        )
        val rates = ScheduleCalculator.rates(settings(), s, saturday)
        val billing = ScheduleCalculator.dayBilling(at(saturday, 1, 0), s, rates.hourlyRate)

        // 周六周末套没有跨午夜段，周六凌晨不产生尾巴，本日周末套 10:00 才开始，所以为 0。
        assertEquals(0.0, billing.amount, 0.0)
        assertTrue(billing.slices.all { it.isPending })
        assertTrue(billing.previousDayTail.isEmpty())
    }

    @Test
    fun `小时薪入口的 ratesOrNull 默认今天不传日期仍可用`() {
        // 不传 date 的旧两参调用方式仍可用，只是按设备今天取套。
        val s = schedule()
        val today = LocalDate.now()
        val rates = ScheduleCalculator.ratesOrNull(settings(), s)
        val expected = ScheduleCalculator.ratesOrNull(settings(), s, today)
        if (expected == null) {
            assertNull(rates)
        } else {
            assertEquals(expected, rates)
        }
    }

    @Test
    fun `周末套的区间半小时判断沿用半开区间规则`()
    {
        val s = schedule()
        // 周末 10:00 含，14:00 不含
        assertTrue(ScheduleCalculator.position(at(saturday, 10, 0), s).isInsideWindow)
        assertFalse(ScheduleCalculator.position(at(saturday, 14, 0), s).isInsideWindow)
        assertEquals(ScheduleCalculator.State.FINISHED, ScheduleCalculator.position(at(saturday, 14, 0), s).state)
    }
}
