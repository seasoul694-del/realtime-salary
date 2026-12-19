package com.realtimesalary.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T1：工作日与周末两套排期的数据模型与判定函数测试。
 *
 * 覆盖交接文档 6.2 节 T1 完成标准的三条单测要求：
 * 1. [ScheduleRules.isWeekend] 对周一至周日七天的判定；
 * 2. [ScheduleRules.windowsFor] 的四种情形（工作日、周末未启用、周末启用且有段、周末启用但空）；
 * 3. 旧账本（无新字段）解析后行为与 v0.2.0 一致。
 *
 * 全部是纯 JVM 测试，不依赖 Android 与文件系统。
 */
class ScheduleWeekendRulesTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 2026-12-07 是周一，连续七天覆盖周一到周日。日期取自实际日历，不手写星期。 */
    private val monday: LocalDate = LocalDate.of(2026, 12, 7)
    private val saturday: LocalDate = LocalDate.of(2026, 12, 12)
    private val sunday: LocalDate = LocalDate.of(2026, 12, 13)

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute = startMinute, endMinute = endMinute, multiplier = multiplier)

    /** 工作日套：09:00–12:00 与 13:00–18:00，W = 8 小时。 */
    private fun weekdayWindows(): List<ScheduleWindow> = listOf(
        window(540, 720, 1.0),
        window(780, 1080, 1.0),
    )

    /** 周末套：10:00–14:00，W = 4 小时。 */
    private fun weekendWindows(): List<ScheduleWindow> = listOf(
        window(600, 840, 1.0),
    )

    private fun baseSettings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun weekdayOnlySchedule(): WorkSchedule = WorkSchedule(
        windows = weekdayWindows(),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private fun weekendSchedule(): WorkSchedule = weekdayOnlySchedule().copy(
        weekendWindows = weekendWindows(),
        weekendEnabled = true,
    )

    // ---------- 完成标准 1：isWeekend 对周一至周日七天的判定 ----------

    @Test
    fun `W-01 isWeekend 对周一至周日七天的判定`() {
        // 起点自查：2026-12-07 确实是周一，避免测试日期写错导致整组断言失去意义
        assertEquals(DayOfWeek.MONDAY, monday.dayOfWeek)

        val expected = mapOf(
            monday to false,
            monday.plusDays(1) to false,
            monday.plusDays(2) to false,
            monday.plusDays(3) to false,
            monday.plusDays(4) to false,
            saturday to true,
            sunday to true,
        )
        for ((date, weekend) in expected) {
            assertEquals("$date 是否周末判定不符", weekend, ScheduleRules.isWeekend(date))
        }
    }

    @Test
    fun `W-01b isWeekend 对跨年的周六也判定为周末`() {
        // 2027-01-02 是周六，确认判据只看星期不看月份或年份
        val newYearSaturday = LocalDate.of(2027, 1, 2)
        assertEquals(DayOfWeek.SATURDAY, newYearSaturday.dayOfWeek)
        assertTrue(ScheduleRules.isWeekend(newYearSaturday))
        assertFalse(ScheduleRules.isWeekend(LocalDate.of(2026, 12, 31)))
    }

    // ---------- 完成标准 2：windowsFor 的三种情形（实为四种分支）----------

    @Test
    fun `W-02 windowsFor 工作日返回工作日套`() {
        val schedule = weekendSchedule()

        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, monday))
        // 周五也属于工作日
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, monday.plusDays(4)))
    }

    @Test
    fun `W-03 windowsFor 周末未启用时沿用工作日`() {
        val schedule = weekendSchedule().copy(weekendEnabled = false)

        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, saturday))
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, sunday))
    }

    @Test
    fun `W-04 windowsFor 周末启用且有段时返回周末套`() {
        val schedule = weekendSchedule()

        assertEquals(weekendWindows(), ScheduleRules.windowsFor(schedule, saturday))
        assertEquals(weekendWindows(), ScheduleRules.windowsFor(schedule, sunday))
    }

    @Test
    fun `W-05 windowsFor 周末启用但周末套为空时返回空列表`() {
        val schedule = weekdayOnlySchedule().copy(weekendEnabled = true)

        assertTrue(ScheduleRules.windowsFor(schedule, saturday).isEmpty())
        assertTrue(ScheduleRules.windowsFor(schedule, sunday).isEmpty())
        // 工作日不受影响
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, monday))
    }

    @Test
    fun `周末启用但周末套为空时只影响周末不影响工作日`() {
        val schedule = weekdayOnlySchedule().copy(weekendEnabled = true)

        // 周五仍是工作日套，周六才空
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, monday.plusDays(4)))
        assertTrue(ScheduleRules.windowsFor(schedule, saturday).isEmpty())
    }

    // ---------- 数据模型默认值与序列化 ----------

    @Test
    fun `WorkSchedule 新增两个字段的默认值`() {
        val defaults = WorkSchedule()

        assertEquals(emptyList<ScheduleWindow>(), defaults.weekendWindows)
        assertFalse(defaults.weekendEnabled)
    }

    @Test
    fun `周末套与开关能完整往返序列化`() {
        val original = weekendSchedule()

        // T2 修好 repairSchedule 之后，这里走 encode → decode 的完整路径，
        // 证明周末字段经账本编解码与修复后仍然保留。
        val encoded = LedgerCodec.encode(
            Ledger(
                version = LedgerCodec.CURRENT_VERSION,
                settings = baseSettings(),
                sessions = emptyList(),
                activeSessionId = null,
                lastHeartbeatWallMs = 0L,
                schedule = original,
            ),
        )
        val decoded = LedgerCodec.decode(encoded, zone)

        assertEquals(original, decoded.ledger.schedule)
        assertEquals(weekendWindows(), decoded.ledger.schedule.weekendWindows)
        assertTrue(decoded.ledger.schedule.weekendEnabled)
        assertTrue("合法配置不应产生修复警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    // ---------- 完成标准 3：旧账本兼容 ----------

    @Test
    fun `W-09 旧账本没有周末字段时按默认值解析且行为与 v0_2_0 一致`() {
        // 手工构造 v0.2.0 的账本 JSON：schedule 里只有 windows、enabled、enabledFromDayKey
        val legacy = """
            {"version":1,
             "settings":{"mode":"MONTHLY","amount":10000.0,"dailyHours":8.0,"holidayDays":2,
               "payDaysPerMonth":21.75,"decimals":0,"keepScreenOn":true,"backgroundNotification":true},
             "sessions":[],
             "activeSessionId":null,
             "lastHeartbeatWallMs":0,
             "homeMode":"SCHEDULE",
             "schedule":{"windows":[{"startMinute":540,"endMinute":720,"multiplier":1.0},
                                    {"startMinute":780,"endMinute":1080,"multiplier":1.0}],
                         "enabled":true,
                         "enabledFromDayKey":"2026-12-01"},
             "scheduleDays":[]}
        """.trimIndent()

        val decoded = LedgerCodec.decode(legacy, zone)
        val schedule = decoded.ledger.schedule

        assertEquals(weekdayWindows(), schedule.windows)
        assertTrue(schedule.enabled)
        assertEquals("2026-12-01", schedule.enabledFromDayKey)
        assertEquals(emptyList<ScheduleWindow>(), schedule.weekendWindows)
        assertFalse(schedule.weekendEnabled)
        // v0.2.0 的行为：周六与工作日用同一套时间段
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, saturday))
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(schedule, monday))
        assertTrue("旧账本不应产生修复警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    @Test
    fun `W-09b v0_2_0 编码的账本经新模型解码后周末沿用工作日`() {
        // 用旧版字段构造账本（新字段取默认值），编码后再由新模型解码，模拟一次真实的旧账本读写往返
        val oldStyleSchedule = WorkSchedule(
            windows = weekdayWindows(),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        val oldLedger = Ledger(
            version = 1,
            settings = baseSettings(),
            sessions = emptyList(),
            activeSessionId = null,
            lastHeartbeatWallMs = 0L,
            homeMode = HomeMode.SCHEDULE,
            schedule = oldStyleSchedule,
        )

        val roundTripped = LedgerCodec.decode(LedgerCodec.encode(oldLedger), zone).ledger.schedule

        assertFalse(roundTripped.weekendEnabled)
        assertTrue(roundTripped.weekendWindows.isEmpty())
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(roundTripped, saturday))
    }

    @Test
    fun `encodeDefaults 开启时周末字段即便取默认值也写出`() {
        val encoded = LedgerCodec.json.encodeToString(Ledger.serializer(), Ledger(
            version = 1,
            settings = baseSettings(),
            sessions = emptyList(),
            activeSessionId = null,
            lastHeartbeatWallMs = 0L,
        ))

        assertTrue(encoded.contains("\"weekendWindows\":[]"))
        assertTrue(encoded.contains("\"weekendEnabled\":false"))
    }

    // ---------- 与既有行为的边界 ----------

    @Test
    fun `totalWindowMinutes 仍只算工作日套`() {
        val schedule = weekendSchedule()

        // 文档写的是「工作日套的窗口总时长」，改字段后语义保持，不把周末套加进来
        assertEquals(480, schedule.totalWindowMinutes)
    }

    @Test
    fun `周末套的上午与下午时刻不改变工作日套的段`() {
        val schedule = weekendSchedule()

        assertEquals(listOf(540, 780), schedule.windows.map { it.startMinute })
        assertEquals(listOf(600), schedule.weekendWindows.map { it.startMinute })
    }
}
