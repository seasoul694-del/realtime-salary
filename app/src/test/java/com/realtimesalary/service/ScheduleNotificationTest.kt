package com.realtimesalary.service

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖设计文档 12.1 至 12.3 与排期计划书 7 节的排期模式通知口径（T8）。
 *
 * 只依赖纯 JVM 类，因此四件事都可以在单元测试里逐项断言：
 * - 启动条件：`homeMode`、`schedule.enabled`、当日在启用日之后三个条件；
 * - 标题金额与正文排期时薪按 d 位小数输出；
 * - 今日已计取当日全部窗口的已过时长之和，13:45 为 13500 秒即 03:45:00，
 *   不是 8100 秒即 02:15:00，依据设计文档 12.2 第 953 行；
 * - 四态的段号与起止文案，以及跨日时内容自动切到次日统计；
 * - 启动与停止的动作判定：进入应用或从实时切到排期时启动，从排期切回实时时只停排期自己拉起的服务，
 *   不误停实时会话的前台服务；
 * - 今日作废后标题金额与今日已计都按 0 输出，与首页主金额一致。
 *
 * 刷新频率复用 [NotificationContentTest] 已有的两档断言，本文件不重复。
 */
class ScheduleNotificationTest {

    private val zoneId: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 设计文档 12.2 与第 14 节的样例设定：M = 10000、p = 21.75、x = 2、h = 8。 */
    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 2,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    /** 样例配置：09:00–12:00 倍率 1.0，13:00–18:00 倍率 1.5。 */
    private val twoWindows = WorkSchedule(
        windows = listOf(
            ScheduleWindow(startMinute = 9 * 60, endMinute = 12 * 60, multiplier = 1.0),
            ScheduleWindow(startMinute = 13 * 60, endMinute = 18 * 60, multiplier = 1.5),
        ),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    // ---------- 启动条件（设计文档 12.1 表第 2、3 行） ----------

    @Test
    fun startsOnlyWhenAllThreeConditionsHold() {
        val base = ledger()
        val noon = at(2026, 12, 11, 12, 30)
        assertTrue("三个条件都成立时应当启动", NotificationContent.shouldRunScheduleService(base, noon, zoneId))
        assertFalse(
            "homeMode 为实时时不启动",
            NotificationContent.shouldRunScheduleService(base.copy(homeMode = HomeMode.REALTIME), noon, zoneId),
        )
        assertFalse(
            "排期未启用时不启动",
            NotificationContent.shouldRunScheduleService(
                base.copy(schedule = twoWindows.copy(enabled = false)),
                noon,
                zoneId,
            ),
        )
        assertFalse(
            "没有任何工作段时不启动",
            NotificationContent.shouldRunScheduleService(
                base.copy(schedule = twoWindows.copy(windows = emptyList())),
                noon,
                zoneId,
            ),
        )
        assertFalse("账本尚未载入时不启动", NotificationContent.shouldRunScheduleService(null, noon, zoneId))
    }

    @Test
    fun startsOnlyOnOrAfterEnabledDay() {
        val enabledAt11 = ledger(schedule = twoWindows.copy(enabledFromDayKey = "2026-12-11"))
        assertFalse(
            "早于启用日不启动",
            NotificationContent.shouldRunScheduleService(enabledAt11, at(2026, 12, 10, 12, 30), zoneId),
        )
        assertTrue(
            "启用日当天启动",
            NotificationContent.shouldRunScheduleService(enabledAt11, at(2026, 12, 11, 12, 30), zoneId),
        )
        assertTrue(
            "启用日之后启动",
            NotificationContent.shouldRunScheduleService(enabledAt11, at(2026, 12, 12, 12, 30), zoneId),
        )
    }

    @Test
    fun blankEnabledFromDayKeyMeansNotLimited() {
        val blank = ledger(schedule = twoWindows.copy(enabledFromDayKey = ""))
        assertTrue(
            "空串是合法默认值，表示用户尚未设置，按不限处理，依据 data/Models.kt:134",
            NotificationContent.shouldRunScheduleService(blank, at(2026, 12, 11, 12, 30), zoneId),
        )
    }

    @Test
    fun illegalEnabledFromDayKeyDoesNotBlockStartup() {
        val broken = ledger(schedule = twoWindows.copy(enabledFromDayKey = "2026-13-45"))
        assertTrue(
            "非法启用日已由账本修复改为当日，此处按不限处理，不得因此停掉服务",
            NotificationContent.shouldRunScheduleService(broken, at(2026, 12, 11, 12, 30), zoneId),
        )
    }

    // ---------- 标题与正文（设计文档 12.2 两行表） ----------

    @Test
    fun fieldsMatchDesignSampleAt1345() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals("标题金额按 F-10 未取整值过 R-1 得 261.08", "¥261.08", fields.todayAmountText)
        assertEquals("13:45 落在第 2 段", 2, fields.windowIndex)
        assertEquals("第 2 段起止", "13:00–18:00", fields.segmentClockText)
        assertEquals(
            "今日已计取当日全部窗口已过时长之和，13500 秒即 03:45:00，不是 02:15:00",
            "03:45:00",
            fields.elapsedText,
        )
        assertEquals("排期时薪取 H_eff", "¥63.29", fields.hourlyText)
        assertEquals(ScheduleCalculator.State.IN_WINDOW, fields.state)
    }

    @Test
    fun elapsedIsSumOfAllWindowsNotOnlyCurrentWindow() {
        // 13:45 时第 2 段自己只过了 45 分钟即 2700 秒，若误按当前段算会得 00:45:00。
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals(
            "今日已计是全部窗口之和 3 小时加 45 分钟，等于 13500 秒",
            13_500L,
            parseClockSeconds(fields.elapsedText),
        )
        assertTrue("不得退化为只算当前段的 2700 秒", parseClockSeconds(fields.elapsedText) > 2_700L)
    }

    @Test
    fun notStartedBeforeFirstWindow() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 8, 0), zoneId),
        )
        assertEquals(ScheduleCalculator.State.NOT_STARTED, fields.state)
        assertEquals("未上班时段号取下一段", 1, fields.windowIndex)
        assertEquals("未上班时给出下一段的上班时刻", "09:00", fields.segmentClockText)
        assertEquals("还没有任何窗口过去", "00:00:00", fields.elapsedText)
        assertEquals("¥0.00", fields.todayAmountText)
    }

    @Test
    fun onBreakBetweenWindows() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 12, 30), zoneId),
        )
        assertEquals(ScheduleCalculator.State.ON_BREAK, fields.state)
        assertEquals("休息中时段号取下一段", 2, fields.windowIndex)
        assertEquals("休息中时给出下一段的上班时刻", "13:00", fields.segmentClockText)
        assertEquals("第 1 段已全部过去，3 小时", "03:00:00", fields.elapsedText)
        assertEquals("只结算已完成的第 1 段", "¥189.87", fields.todayAmountText)
    }

    @Test
    fun finishedAfterLastWindow() {
        val fields = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 21, 0), zoneId),
        )
        assertEquals(ScheduleCalculator.State.FINISHED, fields.state)
        assertEquals("已下班没有段号", 0, fields.windowIndex)
        assertEquals("已下班没有起止文案", "", fields.segmentClockText)
        assertEquals("两个窗口共 8 小时", "08:00:00", fields.elapsedText)
        assertEquals("满额取含倍率的当日合计", "¥664.56", fields.todayAmountText)
    }

    @Test
    fun windowBoundaryIsHalfOpen() {
        // 12:00 整点这一秒只属于后一段的判定之外：12:00–13:00 是休息，13:00 才进第 2 段。
        val atNoon = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 12, 0), zoneId),
        )
        assertEquals("12:00 整点不在第 1 段内", ScheduleCalculator.State.ON_BREAK, atNoon.state)
        assertEquals("12:00 整点的今日已计正好 3 小时", "03:00:00", atNoon.elapsedText)

        val atOne = requireNotNull(
            NotificationContent.scheduleFields(ledger(), at(2026, 12, 11, 13, 0), zoneId),
        )
        assertEquals("13:00 整点进入第 2 段", ScheduleCalculator.State.IN_WINDOW, atOne.state)
        assertEquals(2, atOne.windowIndex)
    }

    // ---------- 跨日（设计文档 12.1、排期计划书 7 节表第 2 行） ----------

    @Test
    fun crossesMidnightWithoutStoppingService() {
        val evening = ledger()
        val beforeMidnight = at(2026, 12, 11, 23, 59)
        val afterMidnight = at(2026, 12, 12, 0, 1)
        assertTrue(
            "零点前服务应当运行",
            NotificationContent.shouldRunScheduleService(evening, beforeMidnight, zoneId),
        )
        assertTrue(
            "零点后条件照旧成立，服务不停，只有通知内容换成次日统计",
            NotificationContent.shouldRunScheduleService(evening, afterMidnight, zoneId),
        )
        val fieldsBefore = requireNotNull(NotificationContent.scheduleFields(evening, beforeMidnight, zoneId))
        val fieldsAfter = requireNotNull(NotificationContent.scheduleFields(evening, afterMidnight, zoneId))
        assertEquals("零点前是当日满额", "¥664.56", fieldsBefore.todayAmountText)
        assertEquals("零点后次日从零起算", "¥0.00", fieldsAfter.todayAmountText)
        assertEquals("零点后次日未上班", ScheduleCalculator.State.NOT_STARTED, fieldsAfter.state)
        assertEquals("零点后今日已计归零", "00:00:00", fieldsAfter.elapsedText)
    }

    @Test
    fun crossMidnightWindowCountsTailOnNextDay() {
        // 22:00–02:00 一段，W = 4 小时，H_eff = 506.32911392405066 ÷ 4 = 126.58227848101266。
        val overnight = WorkSchedule(
            windows = listOf(ScheduleWindow(startMinute = 22 * 60, endMinute = 2 * 60, multiplier = 1.0)),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(schedule = overnight),
                at(2026, 12, 12, 0, 30),
                zoneId,
            ),
        )
        assertEquals("跨午夜段在次日 00:30 仍在第 1 段内", 1, fields.windowIndex)
        assertEquals("该段起止", "22:00–02:00", fields.segmentClockText)
        assertEquals(
            "今日已计只算落在本日且已过去的部分，00:30 为 30 分钟",
            "00:30:00",
            fields.elapsedText,
        )
        assertEquals(
            "0.5 小时乘 126.58227848101266 得 63.29113924050633，过 R-1 为 63.29",
            "¥63.29",
            fields.todayAmountText,
        )
    }

    @Test
    fun crossMidnightTailCoversWholeElapsedPortionOfToday() {
        // 同一段跨午夜配置，在次日 01:30 时今日已计应为 1 小时 30 分，验证读数随墙钟推进。
        val overnight = WorkSchedule(
            windows = listOf(ScheduleWindow(startMinute = 22 * 60, endMinute = 2 * 60, multiplier = 1.0)),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(schedule = overnight),
                at(2026, 12, 12, 1, 30),
                zoneId,
            ),
        )
        assertEquals("次日 01:30 已过 1 小时 30 分", "01:30:00", fields.elapsedText)
        assertEquals(
            "1.5 小时乘 126.58227848101266 得 189.873417721519，过 R-1 为 189.87",
            "¥189.87",
            fields.todayAmountText,
        )
    }

    @Test
    fun firstEnabledDayDoesNotCountPreviousDayTail() {
        // 启用排期的第一日没有昨日窗口，若照样计入会在 00:00 至 02:00 之间凭空多出一段。
        val firstDay = WorkSchedule(
            windows = listOf(ScheduleWindow(startMinute = 22 * 60, endMinute = 2 * 60, multiplier = 1.0)),
            enabled = true,
            enabledFromDayKey = "2026-12-11",
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(schedule = firstDay),
                at(2026, 12, 11, 0, 30),
                zoneId,
            ),
        )
        assertEquals("第一日的 00:30 不该有昨日尾巴", "00:00:00", fields.elapsedText)
        assertEquals("金额为 0", "¥0.00", fields.todayAmountText)
    }

    // ---------- 文案细节 ----------

    @Test
    fun amountAndHourlyFollowFixedDecimals() {
        val fourDecimals = settings.copy(decimals = 4)
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(settings = fourDecimals),
                at(2026, 12, 11, 13, 45),
                zoneId,
            ),
        )
        assertEquals("用户在设置页固定 4 位时按 4 位输出", "¥261.0759", fields.todayAmountText)
        assertEquals("¥63.2911", fields.hourlyText)
    }

    @Test
    fun adaptiveDecimalsWhenOverrideIsZero() {
        val adaptive = settings.copy(decimals = 0)
        val fields = requireNotNull(
            NotificationContent.scheduleFields(
                ledger(settings = adaptive),
                at(2026, 12, 11, 13, 45),
                zoneId,
            ),
        )
        // H_eff = 63.29113924050633，按 3.6 得 d = 2。
        assertEquals("¥261.08", fields.todayAmountText)
        assertEquals("¥63.29", fields.hourlyText)
    }

    @Test
    fun clockRangeUsesEnDashAndSupports24h() {
        assertEquals(
            "起止分隔符取 U+2013，与设计文档 12.2 表第 2 行样例一致",
            "13:00\u201318:00",
            NotificationContent.clockRangeText(ScheduleWindow(13 * 60, 18 * 60, 1.5)),
        )
        assertEquals(
            "endMinute 为 1440 表示当日 24:00",
            "09:00\u201324:00",
            NotificationContent.clockRangeText(ScheduleWindow(9 * 60, 1440, 1.0)),
        )
        assertEquals(
            "跨午夜段的下班时刻是次日时刻",
            "22:00\u201302:00",
            NotificationContent.clockRangeText(ScheduleWindow(22 * 60, 2 * 60, 1.0)),
        )
    }

    @Test
    fun fieldsAreNullWhenRatesCannotBeComputed() {
        assertNull(
            "没有工作段时算不出排期时薪",
            NotificationContent.scheduleFields(
                ledger(schedule = twoWindows.copy(windows = emptyList())),
                at(2026, 12, 11, 13, 45),
                zoneId,
            ),
        )
        assertNull(
            "薪资设置通不过校验时算不出排期时薪",
            NotificationContent.scheduleFields(
                ledger(settings = settings.copy(amount = 0.0)),
                at(2026, 12, 11, 13, 45),
                zoneId,
            ),
        )
    }

    @Test
    fun dayRecordDoesNotChangeRealtimeReadings() {
        // 通知只用账本里的配置与当日墙钟，不读 scheduleDays 的落盘记录。
        // 该断言防止实现退化为「读昨日已结算金额」，那会让未结算的今日读数恒为 0。
        val withRecords = ledger(
            scheduleDays = listOf(
                ScheduleDayRecord(dayKey = "2026-12-10", wires = emptyList(), voided = false),
            ),
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(withRecords, at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals("今日读数由墙钟算出，不受历史日记录影响", "¥261.08", fields.todayAmountText)
        assertNotNull(fields.elapsedText)
    }

    @Test
    fun realtimeNotificationUnchangedByScheduleFields() {
        // 排期字段只在被调用时计算，实时模式的通知口径一字未动，仍由 NotificationContent.fields 提供。
        val ledger = ledger()
        val fields = NotificationContent.fields(
            state = com.realtimesalary.domain.EarningUiState(
                timerState = com.realtimesalary.domain.TimerState.RUNNING,
                settings = settings,
                rates = com.realtimesalary.domain.RateCalculator.computeRates(settings),
                settingsError = null,
                multiplier = 1.5,
                segments = emptyList(),
                sample = com.realtimesalary.domain.EarningSample(
                    dayKey = "2026-12-11",
                    sessionElapsedMs = 5_025_000L,
                    sessionAmount = 0.0,
                    todayElapsedMs = 5_025_000L,
                    todayAmount = 123.45,
                ),
                recovery = null,
                clockWarning = null,
                notice = null,
            ),
            settings = ledger.settings,
        )
        assertEquals("实时模式标题金额口径不变", "¥123.45", fields.todayAmountText)
        assertEquals("01:23:45", fields.clockText)
        assertEquals("¥63.29", fields.hourlyText)
        assertEquals("1.5", fields.multiplierText)
    }

    @Test
    fun modeSwitchConditionIsReadFromHomeModeOnly() {
        val schedule = ledger()
        val realtime = ledger(homeMode = HomeMode.REALTIME)
        val now = at(2026, 12, 11, 13, 45)
        assertTrue(NotificationContent.shouldRunScheduleService(schedule, now, zoneId))
        assertFalse(
            "从排期切回实时后不再满足启动条件，服务据此停止",
            NotificationContent.shouldRunScheduleService(realtime, now, zoneId),
        )
    }

    @Test
    fun scheduleModeIgnoresRealtimeTimerState() {        // 排期模式不依赖引擎会话：账本没有进行中的会话时排期通知照常成立。
        val noSession = ledger().copy(activeSessionId = null)
        val fields = requireNotNull(
            NotificationContent.scheduleFields(noSession, at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals("没有实时会话也能给出排期读数", "¥261.08", fields.todayAmountText)
    }

    // ---------- 启动与停止的动作判定（设计文档 12.1 表第 2、3 行） ----------

    @Test
    fun actionStartsServiceWhenConditionsHoldAndServiceIdle() {
        val now = at(2026, 12, 11, 13, 45)
        assertEquals(
            "进入应用且三个条件成立、服务未运行时应当启动，从实时切到排期走同一个 START",
            NotificationContent.ScheduleServiceAction.START,
            NotificationContent.scheduleServiceAction(
                ledger = ledger(),
                nowWallMs = now,
                serviceRunning = false,
                startedForSchedule = false,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun actionStopsServiceOnlyWhenScheduleStartedIt() {
        val now = at(2026, 12, 11, 13, 45)
        val realtime = ledger(homeMode = HomeMode.REALTIME)
        assertEquals(
            "从排期切回实时，排期自己拉起的服务应当停止",
            NotificationContent.ScheduleServiceAction.STOP,
            NotificationContent.scheduleServiceAction(
                ledger = realtime,
                nowWallMs = now,
                serviceRunning = true,
                startedForSchedule = true,
                zoneId = zoneId,
            ),
        )
        assertEquals(
            "实时会话的前台服务不得被排期判定误停，既有行为保持不变",
            NotificationContent.ScheduleServiceAction.NONE,
            NotificationContent.scheduleServiceAction(
                ledger = realtime,
                nowWallMs = now,
                serviceRunning = true,
                startedForSchedule = false,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun actionIsNoneWhenScheduleServiceAlreadyRunning() {
        assertEquals(
            "服务已在运行时不重复启动，通知由服务自己的 1 秒循环刷新",
            NotificationContent.ScheduleServiceAction.NONE,
            NotificationContent.scheduleServiceAction(
                ledger = ledger(),
                nowWallMs = at(2026, 12, 11, 13, 45),
                serviceRunning = true,
                startedForSchedule = true,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun actionIsNoneWhenLedgerMissing() {
        assertEquals(
            "账本尚未载入时既不启动也不停止",
            NotificationContent.ScheduleServiceAction.NONE,
            NotificationContent.scheduleServiceAction(
                ledger = null,
                nowWallMs = at(2026, 12, 11, 13, 45),
                serviceRunning = false,
                startedForSchedule = false,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun actionStopsScheduleServiceWhenScheduleDisabled() {
        assertEquals(
            "排期被停用后同样停止排期自己拉起的服务",
            NotificationContent.ScheduleServiceAction.STOP,
            NotificationContent.scheduleServiceAction(
                ledger = ledger(schedule = twoWindows.copy(enabled = false)),
                nowWallMs = at(2026, 12, 11, 13, 45),
                serviceRunning = true,
                startedForSchedule = true,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun actionKeepsRunningAcrossMidnight() {
        assertEquals(
            "跨日时条件照旧成立，服务不停，通知内容自动切到次日统计",
            NotificationContent.ScheduleServiceAction.NONE,
            NotificationContent.scheduleServiceAction(
                ledger = ledger(),
                nowWallMs = at(2026, 12, 12, 0, 1),
                serviceRunning = true,
                startedForSchedule = true,
                zoneId = zoneId,
            ),
        )
    }

    @Test
    fun voidedDayShowsZeroAmountAndZeroElapsed() {
        // 设计文档 9.2 表第 3 行与 9.4 表第 3 行：作废后当日金额 0.00、今日已计归零，
        // 通知标题必须与首页主金额一致，依据 12.2 第 946 行「数值口径与首页一致」。
        val voidedToday = ledger(
            scheduleDays = listOf(
                ScheduleDayRecord(dayKey = "2026-12-11", wires = emptyList(), voided = true),
            ),
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(voidedToday, at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals("作废后标题金额为 0", "¥0.00", fields.todayAmountText)
        assertEquals("作废后今日已计归零", "00:00:00", fields.elapsedText)
        assertEquals("作废不改段号判定，仍按墙钟落在第 2 段", 2, fields.windowIndex)
        assertEquals("排期时薪不受作废影响", "¥63.29", fields.hourlyText)
    }

    @Test
    fun voidedOtherDayDoesNotAffectToday() {
        // 作废只作用于当日，昨天的作废标记不影响今天，依据设计文档 9.1 表第 6 行。
        val voidedYesterday = ledger(
            scheduleDays = listOf(
                ScheduleDayRecord(dayKey = "2026-12-10", wires = emptyList(), voided = true),
            ),
        )
        val fields = requireNotNull(
            NotificationContent.scheduleFields(voidedYesterday, at(2026, 12, 11, 13, 45), zoneId),
        )
        assertEquals("¥261.08", fields.todayAmountText)
        assertEquals("03:45:00", fields.elapsedText)
    }

    // ---------- 辅助 ----------

    private fun ledger(
        homeMode: HomeMode = HomeMode.SCHEDULE,
        settings: SalarySettings = this.settings,
        schedule: WorkSchedule = twoWindows,
        scheduleDays: List<ScheduleDayRecord> = emptyList(),
    ): Ledger = Ledger(
        version = 1,
        settings = settings,
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
        homeMode = homeMode,
        schedule = schedule,
        scheduleDays = scheduleDays,
    )

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute)
            .atZone(zoneId)
            .toInstant()
            .toEpochMilli()

    /** `HH:MM:SS` 转秒数，用于把文案读数与其秒数口径对齐断言。 */
    private fun parseClockSeconds(text: String): Long {
        val parts = text.split(":")
        assertEquals("计时器文案必须是三段", 3, parts.size)
        val hours = parts[0].toLong()
        val minutes = parts[1].toLong()
        val seconds = parts[2].toLong()
        return hours * 3_600L + minutes * 60L + seconds
    }
}
