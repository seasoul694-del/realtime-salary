package com.realtimesalary.service

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.ui.home.ScheduleLock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T5：通知与首页锁定按日期取时间段的测试。
 *
 * 覆盖交接文档 3.4 节 NotificationContent.kt 的两处（启动条件与通知数值）与
 * ScheduleLock.kt 的一处（切换锁定）；跨午夜尾巴按 2026-12-19 主人裁决「按新的一天那套」
 * 取当日生效的那一套。固定时区 Asia/Shanghai，
 * 统一设定 M = 10000、p = 21.75、x = 2、h = 8，D = 506.32911392405066。
 * 2026-12-11 周五，12-12 周六，12-13 周日，12-14 周一。
 */
class ScheduleWeekendNotificationTest {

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

    private fun at(date: LocalDate, hour: Int, minute: Int, second: Int = 0): LocalDateTime =
        LocalDateTime.of(date, java.time.LocalTime.of(hour, minute, second))

    private fun atMs(date: LocalDate, hour: Int, minute: Int, second: Int = 0): Long =
        at(date, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun ledger(
        sched: WorkSchedule = schedule(),
        set: SalarySettings = settings(),
        days: List<ScheduleDayRecord> = emptyList(),
    ): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = set,
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
        schedule = sched,
        scheduleDays = days,
        homeMode = HomeMode.SCHEDULE,
    )

    private fun positionAt(date: LocalDate, hour: Int, minute: Int, sched: WorkSchedule): ScheduleCalculator.Position =
        ScheduleCalculator.position(at(date, hour, minute), sched)

    private fun decideToRealtime(
        date: LocalDate,
        hour: Int,
        minute: Int,
        sched: WorkSchedule,
    ): ScheduleLock.Decision = ScheduleLock.decide(
        target = HomeMode.REALTIME,
        position = positionAt(date, hour, minute, sched),
        realtimeSessionActive = false,
        schedule = sched,
    )

    // ---------- 通知数值：按通知时刻当日那套 ----------

    @Test
    fun `周六通知时薪与段号取周末套`() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), atMs(saturday, 11, 0), zone),
        )
        assertEquals("周六 W=4h，H_eff=126.58227848101266，输出 ¥126.58", "¥126.58", fields.hourlyText)
        assertEquals("周六 11:00 落在周末套第 1 段", 1, fields.windowIndex)
        assertEquals("第 1 段起止", "10:00\u201314:00", fields.segmentClockText)
        assertEquals("周六 10:00 至 11:00 已过 1 小时", "01:00:00", fields.elapsedText)
        assertEquals(
            "1 小时乘 126.58227848101266 过 R-1 得 126.58",
            "¥126.58",
            fields.todayAmountText,
        )
        assertEquals(ScheduleCalculator.State.IN_WINDOW, fields.state)
    }

    @Test
    fun `周五通知仍按工作日套的时薪与窗口`() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), atMs(friday, 13, 45), zone),
        )
        assertEquals("工作日 W=8h，H_eff=63.29113924050633，输出 ¥63.29", "¥63.29", fields.hourlyText)
        assertEquals("周五 13:45 落在工作日套第 2 段", 2, fields.windowIndex)
        assertEquals("第 2 段起止", "13:00\u201318:00", fields.segmentClockText)
        assertEquals("3 小时 45 分", "03:45:00", fields.elapsedText)
        assertEquals("3.75 小时乘 63.29113924050633 过 R-1 得 237.34", "¥237.34", fields.todayAmountText)
    }

    @Test
    fun `周六未上班时段下一段的段号与上班时刻取周末套`() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), atMs(saturday, 9, 0), zone),
        )
        assertEquals(ScheduleCalculator.State.NOT_STARTED, fields.state)
        assertEquals("周末套第 1 段", 1, fields.windowIndex)
        assertEquals("下一段上班时刻取周末套的 10:00", "10:00", fields.segmentClockText)
        assertEquals("¥0.00", fields.todayAmountText)
        assertEquals("¥126.58", fields.hourlyText)
    }

    @Test
    fun `周末未启用时周六通知沿用工日套`() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(sched = schedule(weekendEnabled = false)),
                atMs(saturday, 9, 30),
                zone,
            ),
        )
        assertEquals("¥63.29", fields.hourlyText)
        assertEquals(1, fields.windowIndex)
        assertEquals("09:00\u201312:00", fields.segmentClockText)
        assertEquals("¥31.65", fields.todayAmountText)
    }

    @Test
    fun `周末启用但周末套为空时通知字段为 null`() {
        val result = NotificationContent.scheduleFields(
            ledger(sched = schedule(weekend = emptyList(), weekendEnabled = true)),
            atMs(saturday, 11, 0),
            zone,
        )
        // 周末不工作，当日 W = 0，算不出时薪，界面与服务据此不显示排期通知。
        assertEquals(null, result)
    }

    @Test
    fun `周末作废后周六通知金额与今日已计按 0`() {
        val voided = listOf(ScheduleDayRecord(dayKey = saturday.toString(), wires = emptyList(), voided = true))
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(days = voided), atMs(saturday, 11, 0), zone),
        )
        assertEquals("¥0.00", fields.todayAmountText)
        assertEquals("00:00:00", fields.elapsedText)
        assertEquals("¥126.58", fields.hourlyText)
    }

    @Test
    fun `周六凌晨取周六周末套 周末套无跨午夜段时尚未上班且金额为零`() {
        // 工作日套：09:00-18:00(1.0) 与 22:00-02:00(2.0)，W=13h；周末套 10:00-14:00(1.0)，W=4h。
        // 2026-12-19 裁决按新的一天那套：周六 00:30 属于周六，周六周末套没有跨午夜段，尚未上班。
        val sched = schedule(
            weekday = listOf(window(540, 1080, 1.0), window(1320, 120, 2.0)),
            weekend = weekendWindows(),
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(sched = sched), atMs(saturday, 0, 30), zone),
        )
        assertEquals(ScheduleCalculator.State.NOT_STARTED, fields.state)
        assertEquals("周六周末套第 1 段", 1, fields.windowIndex)
        assertEquals("下一段上班时刻取周六周末套的 10:00", "10:00", fields.segmentClockText)
        assertEquals("周六凌晨周三，今日已计 0", "00:00:00", fields.elapsedText)
        // 时薪按周六周末套的 H_eff = 126.58227848101266。
        assertEquals("¥126.58", fields.hourlyText)
        assertEquals("凌晨 00:30 不计周五工作日套尾巴", "¥0.00", fields.todayAmountText)
    }

    @Test
    fun `周六凌晨尾巴的倍率取周六周末套自己的 1_5 而不是周五工作日套的 2_0`() {
        // 工作日套 09:00-12:00(1.0) 与 22:00-02:00(2.0)；周末套 10:00-14:00(1.0) 与 22:00-02:00(1.5)。
        // 周六周末套 W = 4 + 4 = 8h → H_eff = 63.29113924050633。
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 2.0)),
            weekend = listOf(window(600, 840, 1.0), window(1320, 120, 1.5)),
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(sched = sched), atMs(saturday, 0, 30), zone),
        )
        assertEquals(ScheduleCalculator.State.IN_WINDOW, fields.state)
        assertEquals("段号取周六周末套的第 2 段", 2, fields.windowIndex)
        assertEquals("段起止取周六周末套的 22:00–02:00", "22:00\u201302:00", fields.segmentClockText)
        assertEquals("已过 30 分钟", "00:30:00", fields.elapsedText)
        // 30 分钟 × H_eff 63.29113924050633 × 1.5 = 47.46835443037975 → ¥47.47
        assertEquals("¥63.29", fields.hourlyText)
        assertEquals("¥47.47", fields.todayAmountText)
        // 周一 00:30 同理取周一工作日套自己的 22:00–02:00(2.0) 与 H_eff=D/7。
        val mondayFields = requireNotNull(
            NotificationContent.scheduleFields(ledger(sched = sched), atMs(monday, 0, 30), zone),
        )
        assertEquals(ScheduleCalculator.State.IN_WINDOW, mondayFields.state)
        assertEquals("段号取周一工作日套第 2 段", 2, mondayFields.windowIndex)
        assertEquals("段起止取周一工作日套的 22:00–02:00", "22:00\u201302:00", mondayFields.segmentClockText)
        assertEquals("¥72.33", mondayFields.hourlyText)
        // 30 分钟 × (506.32911392405066/7=72.33273056057867) × 2.0 = 72.33273056057867 → ¥72.33
        assertEquals("¥72.33", mondayFields.todayAmountText)
    }

    // ---------- 前台服务启动条件：按当日取 ----------

    @Test
    fun `周六有周末套时服务启动且周五照旧`() {
        assertTrue(
            "周六有周末套，三个条件成立",
            NotificationContent.shouldRunScheduleService(ledger(), atMs(saturday, 11, 0), zone),
        )
        assertTrue(
            "周五照旧启动",
            NotificationContent.shouldRunScheduleService(ledger(), atMs(friday, 11, 0), zone),
        )
    }

    @Test
    fun `周末启用但周末套为空时周六不启动服务`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        assertFalse(
            "周末不工作，当日没有生效窗口",
            NotificationContent.shouldRunScheduleService(ledger(sched = sched), atMs(saturday, 11, 0), zone),
        )
        assertTrue(
            "周一回到工作日套仍启动",
            NotificationContent.shouldRunScheduleService(ledger(sched = sched), atMs(monday, 11, 0), zone),
        )
    }

    @Test
    fun `周末未启用时周六服务照旧启动`() {
        val sched = schedule(weekendEnabled = false)
        assertTrue(
            NotificationContent.shouldRunScheduleService(ledger(sched = sched), atMs(saturday, 11, 0), zone),
        )
    }

    @Test
    fun `周六服务动作从启动到停止与星期匹配`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        // 周五服务已在运行，周六零点周末不工作 → STOP（仅当由排期拉起）
        val stop = NotificationContent.scheduleServiceAction(
            ledger = ledger(sched = sched),
            nowWallMs = atMs(saturday, 0, 0),
            serviceRunning = true,
            startedForSchedule = true,
            zoneId = zone,
        )
        assertEquals(NotificationContent.ScheduleServiceAction.STOP, stop)
        // 周一 00:00 服务未运行 → START
        val start = NotificationContent.scheduleServiceAction(
            ledger = ledger(sched = sched),
            nowWallMs = atMs(monday, 0, 0),
            serviceRunning = false,
            startedForSchedule = false,
            zoneId = zone,
        )
        assertEquals(NotificationContent.ScheduleServiceAction.START, start)
    }

    // ---------- 切换锁定：按当日取 ----------

    @Test
    fun `周六在周末套窗口内切实时被拒且段号与起止来自周末套`() {
        val decision = decideToRealtime(saturday, 11, 0, schedule())
        assertTrue("周六 11:00 在周末套 10:00-14:00 内应被拒绝", decision is ScheduleLock.Decision.BlockedByWorkWindow)
        val blocked = decision as ScheduleLock.Decision.BlockedByWorkWindow
        assertEquals(1, blocked.windowIndex)
        assertEquals(600, blocked.startMinute)
        assertEquals(840, blocked.endMinute)
    }

    @Test
    fun `周六在周末套之外允许切换`() {
        val sched = schedule()
        assertSame(
            "周六 09:30 工作日套窗口不生效，周末套 10:00 才开始，允许切换",
            ScheduleLock.Decision.Allow,
            decideToRealtime(saturday, 9, 30, sched),
        )
        assertSame(
            "周六 14:00 是半开区间终点，允许切换",
            ScheduleLock.Decision.Allow,
            decideToRealtime(saturday, 14, 0, sched),
        )
    }

    @Test
    fun `周五仍在工作日套窗口内被拒`() {
        val decision = decideToRealtime(friday, 13, 45, schedule())
        val blocked = decision as ScheduleLock.Decision.BlockedByWorkWindow
        assertEquals(2, blocked.windowIndex)
        assertEquals(780, blocked.startMinute)
        assertEquals(1080, blocked.endMinute)
    }

    @Test
    fun `周末启用但周末套为空时周六不锁且 scheduleCounting 为假`() {
        val sched = schedule(weekend = emptyList(), weekendEnabled = true)
        assertFalse("周六当日无生效窗口，不计数", ScheduleLock.scheduleCounting(sched, saturday))
        assertSame(
            "周六不锁，避免死路",
            ScheduleLock.Decision.Allow,
            decideToRealtime(saturday, 11, 0, sched),
        )
        assertTrue("周五仍计数", ScheduleLock.scheduleCounting(sched, friday))
        assertTrue(
            "周五仍被拒绝",
            decideToRealtime(friday, 11, 0, sched) is ScheduleLock.Decision.BlockedByWorkWindow,
        )
    }

    @Test
    fun `周末未启用时周六按工作日套锁定`() {
        val sched = schedule(weekendEnabled = false)
        assertTrue("周六沿用工作日套，有生效窗口", ScheduleLock.scheduleCounting(sched, saturday))
        val decision = decideToRealtime(saturday, 9, 30, sched)
        assertTrue(decision is ScheduleLock.Decision.BlockedByWorkWindow)
        assertEquals(1, (decision as ScheduleLock.Decision.BlockedByWorkWindow).windowIndex)
    }

    @Test
    fun `周六开始的跨午夜段在周日凌晨按周日周末套取而非周六旧尾巴`() {
        // 工作日套 09:00-12:00(1.0)，周末套 22:00-02:00(1.0)。
        // 周六与周日都是周末套、两点相同：沿用单套口径，周日凌晨仍命中 22:00–02:00、归属周六并锁。
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0)),
            weekend = listOf(window(1320, 120, 1.0)),
        )
        val decision = decideToRealtime(sunday, 0, 30, sched)
        assertTrue("周日 00:30 在周末套 22:00-02:00 内", decision is ScheduleLock.Decision.BlockedByWorkWindow)
        val blocked = decision as ScheduleLock.Decision.BlockedByWorkWindow
        assertEquals(1, blocked.windowIndex)
        assertEquals(1320, blocked.startMinute)
        assertEquals(120, blocked.endMinute)
        assertTrue("跨午夜段下班时刻要标次日", ScheduleLock.endsNextDay(blocked))
        assertTrue("周日 02:00 为半开区间终点，允许切换", decideToRealtime(sunday, 2, 0, sched) === ScheduleLock.Decision.Allow)
    }

    @Test
    fun `周六凌晨周末不工作时不锁 周五晚间跨午夜段不延续到周六`() {
        // 工作日套 09:00-12:00(1.0) 与 22:00-02:00(1.0)，周末套为空且启用：周末不工作。
        // 2026-12-19 裁决按新的一天那套：周六凌晨归周六，周六周末套为空，没有窗口，不锁且允许切换。
        val sched = schedule(
            weekday = listOf(window(540, 720, 1.0), window(1320, 120, 1.0)),
            weekend = emptyList(),
            weekendEnabled = true,
        )
        assertFalse("周六当日无生效窗口", ScheduleLock.scheduleCounting(sched, saturday))
        val pos = positionAt(saturday, 0, 30, sched)
        assertFalse("周六 00:30 不在任何窗口内", pos.isInsideWindow)
        assertEquals(ScheduleCalculator.State.FINISHED, pos.state)
        assertSame(
            "周六不工作，允许切换到实时页",
            ScheduleLock.Decision.Allow,
            decideToRealtime(saturday, 0, 30, sched),
        )
        // 作为对照：周五 23:00 仍按工作日套锁在 22:00–02:00 第 2 段内。
        val fri = decideToRealtime(friday, 23, 0, sched)
        assertTrue(fri is ScheduleLock.Decision.BlockedByWorkWindow)
        assertEquals(2, (fri as ScheduleLock.Decision.BlockedByWorkWindow).windowIndex)
        assertEquals(1320, fri.startMinute)
    }

    @Test
    fun `锁定判定只有五个入参且不含账本`() {
        // 2026-12-19 主人裁决：当天已清除时允许切到实时页，为此新增第五个入参 todayVoided。
        // 它是一个布尔值而不是账本，判定仍然是纯函数，不读取也不修改任何计数数据。
        val decideMethod = ScheduleLock::class.java.methods.first { it.name == "decide" }
        assertEquals(5, decideMethod.parameterTypes.size)
        assertTrue(decideMethod.parameterTypes.none { it == Ledger::class.java })
    }

    @Test
    fun `按日期默认参数不传时与旧两参调用等价`() {
        val sched = schedule()
        val today = LocalDate.now()
        assertEquals(ScheduleLock.scheduleCounting(sched, today), ScheduleLock.scheduleCounting(sched))
    }

    @Test
    fun `周日与周六同按周末套处理`() {
        val sched = schedule()
        val satFields = requireNotNull(NotificationContent.scheduleFields(ledger(), atMs(saturday, 11, 0), zone))
        val sunFields = requireNotNull(NotificationContent.scheduleFields(ledger(), atMs(sunday, 11, 0), zone))
        assertEquals(satFields.hourlyText, sunFields.hourlyText)
        assertEquals(satFields.windowIndex, sunFields.windowIndex)
        assertEquals(satFields.segmentClockText, sunFields.segmentClockText)
        assertEquals(satFields.todayAmountText, sunFields.todayAmountText)
        assertTrue(decideToRealtime(sunday, 11, 0, sched) is ScheduleLock.Decision.BlockedByWorkWindow)
    }
}
