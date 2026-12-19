package com.realtimesalary.ui.home

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T6：排期首页按日期取时间段的测试。
 *
 * 覆盖交接文档 3.9 节与 3.4 节 ScheduleHomeFormat.kt 的四行清单：
 * 169 未上班第一段、184 休息中下一段、279 作废日窗口总时长、285 作废日各段列表，
 * 以及首页新增的「今日按哪一套排期计算」小字与「今日不工作」状态。
 *
 * 统一设定 M = 10000、p = 21.75、x = 2、h = 8，D = 506.32911392405066。
 * 2026-12-11 周五，12-12 周六，12-13 周日，12-14 周一。
 */
class ScheduleWeekendHomeTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val dailyWage: Double = 506.32911392405066
    private val friday: LocalDate = LocalDate.of(2026, 12, 11)
    private val saturday: LocalDate = LocalDate.of(2026, 12, 12)
    private val sunday: LocalDate = LocalDate.of(2026, 12, 13)
    private val monday: LocalDate = LocalDate.of(2026, 12, 14)

    private fun settings(decimals: Int = 2): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = decimals,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute, endMinute, multiplier)

    private fun weekdayWindows(): List<ScheduleWindow> = listOf(
        window(540, 720, 1.0),
        window(780, 1080, 1.5),
    )

    private fun weekendWindows(): List<ScheduleWindow> = listOf(window(600, 840, 1.0))

    private fun schedule(
        weekday: List<ScheduleWindow> = weekdayWindows(),
        weekend: List<ScheduleWindow> = weekendWindows(),
        weekendEnabled: Boolean = true,
        enabledFrom: String = "2026-12-01",
    ): WorkSchedule = WorkSchedule(
        windows = weekday,
        enabled = true,
        enabledFromDayKey = enabledFrom,
        weekendWindows = weekend,
        weekendEnabled = weekendEnabled,
    )

    private fun at(date: LocalDate, hour: Int, minute: Int): LocalDateTime =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute))

    private fun atMs(date: LocalDate, hour: Int, minute: Int): Long =
        at(date, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun readout(
        date: LocalDate,
        hour: Int,
        minute: Int,
        sched: WorkSchedule = schedule(),
    ): ScheduleHomeFormat.StatusReadout {
        val position = ScheduleCalculator.position(at(date, hour, minute), sched)
        return ScheduleHomeFormat.statusReadout(position, sched, date)
    }

    // ---------- 第 169 行：未上班第一段按当日取 ----------

    @Test
    fun `周六未上班时的第一段取周末套的 10 点`() {
        val r = readout(saturday, 9, 0)
        assertEquals("距上班 01:00:00", "距上班 01:00:00", r.clockText)
        assertEquals("周六第一段从周末套的 10:00 开始", "未上班，第 1 段 10:00 开始", r.statusTitle)
        assertEquals("到上班时间后自动按排期计算", r.statusDetail)
        assertEquals("今日按周末排期计算", r.basisText)
    }

    @Test
    fun `周五未上班时的第一段仍取工作日套的 9 点`() {
        val r = readout(friday, 8, 0)
        assertEquals("未上班，第 1 段 09:00 开始", r.statusTitle)
        assertEquals("距上班 01:00:00", "距上班 01:00:00", r.clockText)
        assertEquals("今日按工作日排期计算", r.basisText)
    }

    @Test
    fun `周末未启用时周六未上班仍按工作日套的 9 点`() {
        val sched = schedule(weekendEnabled = false)
        val r = readout(saturday, 8, 0, sched)
        assertEquals("未上班，第 1 段 09:00 开始", r.statusTitle)
        assertEquals("今日按工作日排期计算", r.basisText)
    }

    // ---------- 第 184 行：休息中下一段按当日取 ----------

    @Test
    fun `周五休息中下一段取工作日套的第二段 13 点`() {
        val r = readout(friday, 12, 30)
        assertEquals("休息中", r.clockText)
        assertEquals("休息中，下一段 13:00 开始", r.statusTitle)
        assertNull(r.windowIndex)
        assertNull(r.multiplier)
        assertEquals("今日按工作日排期计算", r.basisText)
    }

    @Test
    fun `周六休息中下一段取周末套的时刻`() {
        // 周末套两段：10:00-12:00 与 13:00-17:00，周六 12:30 在休息中，下一段 13:00。
        val sched = schedule(
            weekend = listOf(window(600, 720, 1.0), window(780, 1020, 2.0)),
        )
        val r = readout(saturday, 12, 30, sched)
        assertEquals("休息中", r.clockText)
        assertEquals("休息中，下一段 13:00 开始", r.statusTitle)
        assertEquals("今日按周末排期计算", r.basisText)
    }

    // ---------- 段内与已下班：倍率与文案 ----------

    @Test
    fun `周六段内状态行用周末套的段起止与倍率`() {
        val sched = schedule(
            weekend = listOf(window(600, 720, 1.0), window(780, 1020, 2.0)),
        )
        val r = readout(saturday, 14, 0, sched)
        assertEquals("第 2 段 上班中", r.statusTitle)
        assertEquals("13:00 - 17:00，距下班还有 03:00:00", r.statusDetail)
        assertEquals(2, r.windowIndex)
        assertEquals(2.0, r.multiplier!!, 0.0)
        // 14:00 在 13:00-17:00 的第 2 段内，已过 1 小时
        assertEquals("01:00:00", r.clockText)
        assertEquals("今日按周末排期计算", r.basisText)
    }

    @Test
    fun `周五已下班文案与 v0_2_0 逐字相同`() {
        val r = readout(friday, 20, 0)
        assertEquals("今日已结束", r.clockText)
        assertEquals("今日已结束，次日恢复", r.statusTitle)
        assertEquals("次日零点按排期配置自动恢复计算", r.statusDetail)
        assertEquals("今日按工作日排期计算", r.basisText)
    }

    @Test
    fun `周六已下班文案与周五逐字相同`() {
        val r = readout(saturday, 15, 0)
        assertEquals("今日已结束", r.clockText)
        assertEquals("今日已结束，次日恢复", r.statusTitle)
        assertEquals("次日零点按排期配置自动恢复计算", r.statusDetail)
        assertEquals("今日按周末排期计算", r.basisText)
        assertFalse("不是周末不工作的那种已下班", r.noWork)
    }

    // ---------- 周末不工作：今日不工作 ----------

    @Test
    fun `周末启用但周末套为空时状态为今日不工作`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        val r = readout(saturday, 11, 0, sched)
        assertTrue("应标记为周末不工作", r.noWork)
        assertEquals("—", r.clockText)
        assertEquals("今日不工作", r.statusTitle)
        assertEquals("周末未设置工作时间，当日不计算金额", r.statusDetail)
        assertNull(r.windowIndex)
        assertNull(r.multiplier)
        assertEquals("今日按周末排期计算", r.basisText)
    }

    @Test
    fun `周末不工作的判定为真且工作日与未启用排期时为假`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        assertTrue(ScheduleHomeFormat.isNoWorkDay(sched, saturday))
        assertTrue(ScheduleHomeFormat.isNoWorkDay(sched, sunday))
        assertFalse(ScheduleHomeFormat.isNoWorkDay(sched, friday))
        assertFalse("周末未启用沿用工作日，不工作判定为假", ScheduleHomeFormat.isNoWorkDay(schedule(weekendEnabled = false), saturday))
        assertFalse("周末套有段，不是不工作", ScheduleHomeFormat.isNoWorkDay(schedule(), saturday))
        assertFalse("工作日套为空不是周末不工作判定", ScheduleHomeFormat.isNoWorkDay(schedule(weekday = emptyList()), friday))
    }

    @Test
    fun `周末不工作判定与周末套为空的其他情况区分`() {
        // 周末未启用且周末套为空：沿用工作日套，不是不工作。
        val disabledWithEmpty = schedule(weekend = emptyList(), weekendEnabled = false)
        assertFalse(ScheduleHomeFormat.isNoWorkDay(disabledWithEmpty, saturday))
        // 周末启用的日期是周一：工作日，不是周末不工作。
        val enabled = schedule(weekend = emptyList(), weekendEnabled = true)
        assertFalse(ScheduleHomeFormat.isNoWorkDay(enabled, monday))
    }

    // ---------- 时薪与全额按当日取 ----------

    @Test
    fun `周六的排期时薪为周末套的 126_58 且全额仍为 D`() {
        val sched = schedule()
        val sat = ScheduleCalculator.rates(settings(), sched, saturday)
        val fri = ScheduleCalculator.rates(settings(), sched, friday)

        assertEquals(126.58227848101266, sat.hourlyRate, 1e-12)
        assertEquals(63.29113924050633, fri.hourlyRate, 1e-12)
        assertEquals(dailyWage, sat.fullAmount, 0.0)
        assertEquals(dailyWage, fri.fullAmount, 0.0)
        assertEquals("周六 W × H_eff == D", dailyWage, sat.windowHours * sat.hourlyRate, 0.0)
        assertEquals("100 小时窗口全额显示 506.33", "¥506.33", ScheduleHomeFormat.money(sat.fullAmount, 2))
    }

    @Test
    fun `周六的实时计费按周末套算出主金额`() {
        val sched = schedule()
        val rates = ScheduleCalculator.rates(settings(), sched, saturday)
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 11, 0),
            schedule = sched,
            hourlyRate = rates.hourlyRate,
            today = saturday,
            voided = false,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        assertEquals(126.58227848101266, billing.amount, 1e-9)
        assertEquals("01:00:00", ScheduleHomeFormat.clock(billing.elapsedWindowSeconds))
        assertEquals("1:00 / 4:00", ScheduleHomeFormat.hoursMinutes((billing.elapsedWindowSeconds / 60).toInt()) + " / " + ScheduleHomeFormat.hoursMinutes((billing.totalWindowSeconds / 60).toInt()))
        assertEquals(1, billing.slices.size)
        assertEquals("10:00 - 14:00", ScheduleHomeFormat.windowRows(billing, 2).single().spanText)
    }

    // ---------- 第 279 与 285 行：作废日分支按当日取 ----------

    @Test
    fun `周六作废日的窗口总时长与各段取周末套`() {
        val sched = schedule()
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 11, 0),
            schedule = sched,
            hourlyRate = 0.0,
            today = saturday,
            voided = true,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        assertEquals("周六作废日 W 取周末套 4 小时", 4 * 3600L, billing.totalWindowSeconds)
        val rows = ScheduleHomeFormat.windowRows(billing, 2)
        assertEquals("各段取周末套只有 1 段", 1, rows.size)
        assertEquals("10:00 - 14:00", rows.single().spanText)
        assertEquals("1.0×", rows.single().multiplierText)
        assertEquals(0.0, billing.amount, 0.0)
        assertEquals(0L, billing.elapsedWindowSeconds)
    }

    @Test
    fun `周五作废日的窗口总时长与各段取工作日套`() {
        val sched = schedule()
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(friday, 11, 0),
            schedule = sched,
            hourlyRate = 0.0,
            today = friday,
            voided = true,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        assertEquals("工作日作废日 W 取工作日套 8 小时", 8 * 3600L, billing.totalWindowSeconds)
        val rows = ScheduleHomeFormat.windowRows(billing, 2)
        assertEquals(2, rows.size)
        assertEquals("09:00 - 12:00", rows[0].spanText)
        assertEquals("13:00 - 18:00", rows[1].spanText)
    }

    @Test
    fun `周六作废日的空段列表为空`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 11, 0),
            schedule = sched,
            hourlyRate = 0.0,
            today = saturday,
            voided = true,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        assertEquals(0, billing.slices.size)
        assertEquals(0L, billing.totalWindowSeconds)
        assertTrue(ScheduleHomeFormat.windowRows(billing, 2).isEmpty())
    }

    // ---------- 节假日口径与判据边界 ----------

    @Test
    fun `排期依据小字按日期与周末开关判定`() {
        val enabled = schedule()
        val disabled = schedule(weekendEnabled = false)
        assertEquals("今日按周末排期计算", ScheduleHomeFormat.basisText(enabled, saturday))
        assertEquals("今日按周末排期计算", ScheduleHomeFormat.basisText(enabled, sunday))
        assertEquals("今日按工作日排期计算", ScheduleHomeFormat.basisText(enabled, friday))
        assertEquals("今日按工作日排期计算", ScheduleHomeFormat.basisText(enabled, monday))
        assertEquals("周末未启用时按工作日排期计算", "今日按工作日排期计算", ScheduleHomeFormat.basisText(disabled, saturday))
    }

    @Test
    fun `周六按周末套的两段窗口逐行金额与进度`() {
        val sched = schedule(
            weekend = listOf(window(600, 720, 1.0), window(780, 1020, 2.0)),
        )
        val rates = ScheduleCalculator.rates(settings(), sched, saturday)
        // 周末两段 10:00-12:00 为 120 分钟，13:00-17:00 为 240 分钟，合计 360 分钟 = 6 小时
        assertEquals("周末两段总时长 W = 6 小时", 360, rates.windowMinutes)
        val hourly = dailyWage / 6.0
        assertEquals(hourly, rates.hourlyRate, 1e-12)
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 14, 30),
            schedule = sched,
            hourlyRate = hourly,
            today = saturday,
            voided = false,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        // 第 1 段 10:00-12:00 已结束 2h × 1.0；第 2 段 13:00-14:30 已过 1.5h × 2.0
        val expected = hourly * (2.0 * 1.0 + 1.5 * 2.0)
        assertEquals(expected, billing.amount, 1e-9)
        val rows = ScheduleHomeFormat.windowRows(billing, 2)
        assertEquals(2, rows.size)
        assertEquals("已结束", rows[0].stateText)
        assertEquals("进行中", rows[1].stateText)
        assertEquals("13:00 - 17:00", rows[1].spanText)
        assertEquals("2.0×", rows[1].multiplierText)
        assertTrue(rows[0].inProgress.not())
        assertTrue(rows[1].inProgress)
    }

    @Test
    fun `周末不工作日的窗口行列表为空`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 11, 0),
            schedule = sched,
            hourlyRate = 0.0,
            today = saturday,
            voided = false,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        assertEquals(0L, billing.totalWindowSeconds)
        assertTrue(ScheduleHomeFormat.windowRows(billing, 2).isEmpty())
    }

    @Test
    fun `作废日在周末启用后仍按当日窗口画空段`() {
        val sched = schedule()
        val records = listOf(ScheduleDayRecord(dayKey = saturday.toString(), voided = true))
        assertTrue(ScheduleHomeFormat.isVoided(records, saturday))
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = atMs(saturday, 11, 0),
            schedule = sched,
            hourlyRate = 126.58227848101266,
            today = saturday,
            voided = true,
            includePreviousDayTail = true,
            zoneId = zone,
        )
        val rows = ScheduleHomeFormat.windowRows(billing, 2)
        assertEquals("作废日的各段仍按当日窗口列出，取周末套 1 段", 1, rows.size)
        assertEquals("10:00 - 14:00", rows.single().spanText)
        // 作废日 slices 的 elapsed 与 total 都是 0，v0.2.0 的既有口径下 isDone 为 true，
        // 状态显示「已结束」；同时 isPending 也为 true（elapsed 为 0），windowRows 在 isPending 时
        // 金额文案返回 null，这是 v0.2.0 的既有行为，本版不改。
        assertEquals("已结束", rows.single().stateText)
        assertNull(rows.single().amountText)
        // 当日合计金额仍为 0。
        assertEquals(0.0, billing.amount, 0.0)
    }
}
