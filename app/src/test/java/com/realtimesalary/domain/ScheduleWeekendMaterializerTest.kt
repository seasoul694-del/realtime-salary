package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T4：结算物化按日期取时间段的测试。
 *
 * 覆盖 2026-12-19 主人裁决「按新的一天那套」与交接文档裁决第 3 条字面：
 * - 每个自然日的窗口、凌晨尾巴与倍率都取当日生效那套（[ScheduleRules.windowsFor]）；
 * - 周五晚 22:00-02:00 的周五部分用工作日套，周六凌晨用周末套；周六周末套无跨午夜段时凌晨不计金额；
 * - 结算金额与同日 dayBilling 实时读数一致。
 *
 * 统一设定 M = 10000、p = 21.75、x = 2、h = 8，D = 506.32911392405066。
 * 2026-12-11 周五，12-12 周六，12-13 周日，12-14 周一。
 */
class ScheduleWeekendMaterializerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val dailyWage: Double = 506.32911392405066
    private val friday: LocalDate = LocalDate.of(2026, 12, 11)
    private val saturday: LocalDate = LocalDate.of(2026, 12, 12)
    private val sunday: LocalDate = LocalDate.of(2026, 12, 13)
    private val monday: LocalDate = LocalDate.of(2026, 12, 14)

    private fun settings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute, endMinute, multiplier)

    private fun weekdayWindows(): List<ScheduleWindow> = listOf(
        window(540, 720, 1.0),
        window(780, 1080, 1.0),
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

    private fun baseLedger(sched: WorkSchedule): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings(),
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
        schedule = sched,
        scheduleDays = emptyList(),
    )

    private fun atMs(date: LocalDate, hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute, second))
            .atZone(zone).toInstant().toEpochMilli()

    // ---------- 本日窗口按当日那套取 ----------

    @Test
    fun `周六整日结算按周末套的时薪计算且全天等于 D`() {
        val ledger = baseLedger(schedule())

        val result = ScheduleMaterializer.settleFullDay(ledger, saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        assertEquals(dailyWage, result.amount, 1e-9)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(1, wires.size)
        val w = wires.single()
        assertEquals(126.58227848101266, w.hourlyRate, 1e-12)
        assertEquals(10_800_000L * 4 / 3, w.durationMs) // 4 小时 = 14,400,000 ms
        assertEquals(1.0, w.multiplier, 0.0)
        assertEquals(atMs(saturday, 10, 0), w.startWallMs)
    }

    @Test
    fun `周五整日结算仍按工作日套的时薪计算`() {
        val ledger = baseLedger(schedule())

        val result = ScheduleMaterializer.settleFullDay(ledger, friday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        assertEquals(dailyWage, result.amount, 1e-9)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(2, wires.size)
        assertEquals(63.29113924050633, wires[0].hourlyRate, 1e-12)
        assertEquals(atMs(friday, 9, 0), wires[0].startWallMs)
        assertEquals(atMs(friday, 13, 0), wires[1].startWallMs)
    }

    @Test
    fun `周末未启用时周六仍按工作日套结算`() {
        val ledger = baseLedger(schedule(weekendEnabled = false))

        val result = ScheduleMaterializer.settleFullDay(ledger, saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(2, wires.size)
        assertEquals(63.29113924050633, wires[0].hourlyRate, 1e-12)
        assertEquals(atMs(saturday, 9, 0), wires[0].startWallMs)
    }

    @Test
    fun `周末启用但周末套为空时周六结算跳过且不写记录`() {
        val ledger = baseLedger(schedule(weekend = emptyList(), weekendEnabled = true))

        val result = ScheduleMaterializer.settleFullDay(ledger, saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_DISABLED, result.status)
        assertTrue(result.ledger.scheduleDays.isEmpty())
        // 工作日仍正常结算
        val fridayResult = ScheduleMaterializer.settleFullDay(ledger, friday, settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, fridayResult.status)
        assertEquals(dailyWage, fridayResult.amount, 1e-9)
    }

    // ---------- 跨午夜按新的一天当日那套取（2026-12-19 裁决） ----------

    @Test
    fun `周五工作日跨午夜段周五部分按工作日套 周六凌晨取周六周末套 周末套无跨午夜段时不计尾巴`() {
        // 工作日套：09:00-12:00(1.0) 与 22:00-02:00(2.0)，W=7h；周末套：10:00-14:00(1.0)，W=4h。
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0)),
        )
        val ledger = baseLedger(sched)
        val ratesSat = ScheduleCalculator.rates(settings(), sched, saturday)
        assertEquals(126.58227848101266, ratesSat.hourlyRate, 1e-12)

        // 周五：本日只有 09:00-12:00(1.0) 与 22:00-24:00(2.0)，按周五工作日套的时薪与倍率，全天等于 D。
        val friResult = ScheduleMaterializer.settleFullDay(ledger, friday, settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, friResult.status)
        val friWires = friResult.ledger.scheduleDays.single().wires
        // 周五工作日套的 22:00-02:00 窗口在周五这天含凌晨 00:00-02:00 的 2 小时与晚间 22:00-24:00 的 2 小时，
        // 共 4 小时，两段之间隔 09:00-12:00，sweep 按时间顺序产出三段。
        assertEquals(3, friWires.size)
        // 工作日套 W=7h → H_eff(周五)=D/7=72.33273056057867。
        assertEquals(72.33273056057867, friWires[0].hourlyRate, 1e-12)
        assertEquals(atMs(friday, 0, 0), friWires[0].startWallMs)
        assertEquals(2 * 3_600_000L, friWires[0].durationMs)
        assertEquals(2.0, friWires[0].multiplier, 0.0)
        assertEquals(atMs(friday, 9, 0), friWires[1].startWallMs)
        assertEquals(3 * 3_600_000L, friWires[1].durationMs)
        assertEquals(1.0, friWires[1].multiplier, 0.0)
        assertEquals(atMs(friday, 22, 0), friWires[2].startWallMs)
        assertEquals(2 * 3_600_000L, friWires[2].durationMs)
        assertEquals(2.0, friWires[2].multiplier, 0.0)
        assertEquals(72.33273056057867, friWires[2].hourlyRate, 1e-12)
        assertEquals("周五全天 11h × H_eff(周五) = 11 × D/7", 11.0 * dailyWage / 7.0, friResult.amount, 1e-9)

        val result = ScheduleMaterializer.settleFullDay(ledger, saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        val wires = result.ledger.scheduleDays.single().wires
        // 周六凌晨：周六周末套只有 10:00-14:00、没有跨午夜段，不产生任何来自周五的尾巴金额。
        assertEquals("周六只结算周末套自己的 10:00-14:00 一段", 1, wires.size)
        val own = wires.single()
        assertEquals(atMs(saturday, 10, 0), own.startWallMs)
        assertEquals(14_400_000L, own.durationMs)
        assertEquals(1.0, own.multiplier, 0.0)
        assertEquals(ratesSat.hourlyRate, own.hourlyRate, 0.0)
        // 周六全天等于 D，不再叠加周五晚间段的尾巴。
        assertEquals(dailyWage, result.amount, 1e-9)
    }

    @Test
    fun `周六周末套有跨午夜段时 周六凌晨尾巴取周末套自己的窗口倍率 不含周五部分`() {
        // 工作日套 09:00-18:00(1.0)，W=9h；周末套 10:00-14:00(1.0) 与 22:00-02:00(1.5)，W=8h。
        val sched = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val ledger = baseLedger(sched)
        val ratesSat = ScheduleCalculator.rates(settings(), sched, saturday)
        assertEquals(480, ratesSat.windowMinutes)
        assertEquals(dailyWage / 8.0, ratesSat.hourlyRate, 1e-12)

        val result = ScheduleMaterializer.settleFullDay(ledger, saturday, settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        val wires = result.ledger.scheduleDays.single().wires
        // 三段：周六凌晨 00:00-02:00（周末套第 2 段 1.5）、10:00-14:00（周末套第 1 段 1.0）、
        // 22:00-24:00（周末套第 2 段 1.5）。没有工作日套 09:00-18:00 的段，也没有工作日套的倍率。
        assertEquals(3, wires.size)
        val dawn = wires[0]
        assertEquals(atMs(saturday, 0, 0), dawn.startWallMs)
        assertEquals(2 * 3_600_000L, dawn.durationMs)
        assertEquals(1.5, dawn.multiplier, 0.0)
        assertEquals(ratesSat.hourlyRate, dawn.hourlyRate, 0.0)
        val noon = wires[1]
        assertEquals(atMs(saturday, 10, 0), noon.startWallMs)
        assertEquals(4 * 3_600_000L, noon.durationMs)
        assertEquals(1.0, noon.multiplier, 0.0)
        val evening = wires[2]
        assertEquals(atMs(saturday, 22, 0), evening.startWallMs)
        assertEquals(2 * 3_600_000L, evening.durationMs)
        assertEquals(1.5, evening.multiplier, 0.0)
        // 全天金额 = 周末套自己各段按周末 H_eff 计：4 小时 × 1.0 + 4 小时 × 1.5。
        val expected = ratesSat.hourlyRate * (4.0 * 1.0 + 4.0 * 1.5)
        assertEquals(expected, result.amount, 1e-9)
        assertTrue("不含工作日套的倍率", wires.none { it.multiplier == 2.0 })
    }

    @Test
    fun `周六结算与同日实时读数 dayBilling 金额一致`() {
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0)),
        )
        val ratesSat = ScheduleCalculator.rates(settings(), sched, saturday)
        val settled = ScheduleMaterializer.settleFullDay(baseLedger(sched), saturday, settings(), zone)

        val billed = ScheduleCalculator.dayBilling(
            nowWallMs = atMs(saturday, 23, 59, 59),
            schedule = sched,
            hourlyRate = ratesSat.hourlyRate,
            zoneId = zone,
            includePreviousDayTail = true,
        )

        assertEquals(billed.amount, settled.amount, 0.005)
        // 逐段：结算 wires 与实时 segments 数量与总时长相符
        assertEquals(billed.segments.size, settled.ledger.scheduleDays.single().wires.size)
        assertEquals(
            billed.segments.sumOf { it.durationMs },
            settled.ledger.scheduleDays.single().wires.sumOf { it.durationMs },
        )
    }

    @Test
    fun `周一凌晨取周一工作日套 工作日套无跨午夜段时不计来自周日周末套的尾巴`() {
        // 工作日套 09:00-18:00(1.0)，W=9h；周末套 10:00-14:00(1.0) 与 22:00-02:00(1.5)，W=8h。
        val sched = schedule(
            weekday = listOf(window(540, 1080, 1.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val ratesMon = ScheduleCalculator.rates(settings(), sched, monday)
        assertEquals(540, ratesMon.windowMinutes)
        val hourlyMon = dailyWage / 9.0
        assertEquals(hourlyMon, ratesMon.hourlyRate, 1e-12)

        val result = ScheduleMaterializer.settleFullDay(baseLedger(sched), monday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        val wires = result.ledger.scheduleDays.single().wires
        // 周一工作日套只有 09:00-18:00 一段、没有跨午夜段：周一凌晨不计周日周末套的 22:00-02:00。
        assertEquals("周一只有工作日套 09:00-18:00 一段", 1, wires.size)
        val own = wires.single()
        assertEquals(atMs(monday, 9, 0), own.startWallMs)
        assertEquals(1.0, own.multiplier, 0.0)
        assertEquals(9 * 3_600_000L, own.durationMs)
        assertEquals(hourlyMon, own.hourlyRate, 1e-12)
        assertEquals("周一全天按工作日套 H_eff 得 D", dailyWage, result.amount, 1e-9)
        // 周日自己仍按周日周末套结算：10:00-14:00(1.0) 与 22:00-24:00(1.5)，合计 4h×1.0+2h×1.5×H_eff(周日)。
        val ratesSun = ScheduleCalculator.rates(settings(), sched, sunday)
        val sun = ScheduleMaterializer.settleFullDay(baseLedger(sched), sunday, settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, sun.status)
        val sunWires = sun.ledger.scheduleDays.single().wires
        // 周日周末套的 22:00-02:00 窗口在周日这天含凌晨 00:00-02:00 的 2 小时与晚间 22:00-24:00 的 2 小时，共 3 段。
        assertEquals(3, sunWires.size)
        assertEquals(atMs(sunday, 0, 0), sunWires[0].startWallMs)
        assertEquals(2 * 3_600_000L, sunWires[0].durationMs)
        assertEquals(1.5, sunWires[0].multiplier, 0.0)
        assertEquals(atMs(sunday, 10, 0), sunWires[1].startWallMs)
        assertEquals(1.0, sunWires[1].multiplier, 0.0)
        assertEquals(atMs(sunday, 22, 0), sunWires[2].startWallMs)
        assertEquals(1.5, sunWires[2].multiplier, 0.0)
        assertEquals(ratesSun.hourlyRate * (4.0 * 1.0 + 4.0 * 1.5), sun.amount, 1e-9)
    }

    @Test
    fun `启用首日是周六时不计周五尾巴`() {
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0)),
            enabledFrom = "2026-12-12",
        )
        val result = ScheduleMaterializer.settleFullDay(baseLedger(sched), saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(1, wires.size)
        assertEquals(atMs(saturday, 10, 0), wires.single().startWallMs)
        assertEquals(dailyWage, result.amount, 1e-9)
    }

    @Test
    fun `补结算跨周末三日时周六用周末套`() {
        // 启用日周四 12-10，补结算到今日周日 12-13 的前一日：补 12-10、12-11、12-12 三天。
        val ledger = baseLedger(schedule(enabledFrom = "2026-12-10"))
        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, sunday, settings(), zone)

        assertEquals(listOf(LocalDate.of(2026, 12, 10), friday, saturday), days)
        val byKey = backfilled.scheduleDays.associateBy { it.dayKey }
        assertEquals(dailyWage, byKey["2026-12-10"]!!.wires.sumOf { RateCalculator.segmentAmount(it) }, 1e-9)
        assertEquals(dailyWage, byKey["2026-12-11"]!!.wires.sumOf { RateCalculator.segmentAmount(it) }, 1e-9)
        assertEquals(dailyWage, byKey["2026-12-12"]!!.wires.sumOf { RateCalculator.segmentAmount(it) }, 1e-9)
        // 周六的 wires 用周末套时薪
        val satWires = byKey["2026-12-12"]!!.wires
        assertEquals(126.58227848101266, satWires.single().hourlyRate, 1e-12)
        assertEquals(atMs(saturday, 10, 0), satWires.single().startWallMs)
    }

    @Test
    fun `周末日已有记录时增量结算只补之后的部分`() {
        val sched = schedule()
        val ledger = baseLedger(sched)
        val before = ScheduleMaterializer.settle(ledger, saturday, atMs(saturday, 12, 0), settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, before.status)
        // 10:00-12:00 两小时 × 126.58227848101266
        assertEquals(2.0 * 126.58227848101266, before.amount, 1e-9)

        val after = ScheduleMaterializer.settle(before.ledger, saturday, atMs(saturday, 14, 0), settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SETTLED, after.status)
        assertEquals(dailyWage, after.amount, 1e-9)
        assertEquals(2, after.ledger.scheduleDays.single().wires.size)
    }

    @Test
    fun `周末作废后仍被跳过不被重建`() {
        val sched = schedule()
        val ledger = baseLedger(sched)
        val voided = ScheduleMaterializer.voidDay(ledger, saturday)

        val result = ScheduleMaterializer.settleFullDay(voided, saturday, settings(), zone)
        assertEquals(ScheduleMaterializer.Status.SKIPPED_VOIDED, result.status)
        assertTrue(result.ledger.scheduleDays.single().wires.isEmpty())
        assertTrue(result.ledger.scheduleDays.single().voided)
    }

    @Test
    fun `两套相同时既有结算行为逐位不变`() {
        // 周末未启用，两套都等于工作日套：行为应与 v0.2.0 一致。
        val sched = schedule(weekendEnabled = false)
        val result = ScheduleMaterializer.settleFullDay(baseLedger(sched), saturday, settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        assertEquals(dailyWage, result.amount, 1e-9)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(2, wires.size)
        assertEquals(63.29113924050633, wires[0].hourlyRate, 1e-12)
    }
}
