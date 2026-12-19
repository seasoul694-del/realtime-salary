package com.realtimesalary.ui.schedule

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.verify.schedule.MemoryGateway
import com.realtimesalary.verify.schedule.VZONE
import com.realtimesalary.verify.schedule.day
import com.realtimesalary.verify.schedule.verifyLedger
import com.realtimesalary.verify.schedule.wallOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T7 单元测试：排期设置页两套编辑。
 *
 * 覆盖交接文档 6.4 的六条完成标准里可在纯 JVM 上验证的部分：
 * - 草稿同时保存工作日与周末两套，编辑其中一套不改动另一套；
 * - 周末单独设置关闭时沿用工作日；开启且为空时表示周末不工作，仍可保存；
 * - 预览卡随日期类型切换，工作日 W=8 与周末 W=4 的读数不同；
 * - 保存时两套经 [LedgerScheduleActions.save] 一次整文件写入账本；
 * - 页面结构在源码级别核对：顶部两段切换、周末开关、预览随选择传入。
 */
class ScheduleWeekendDraftTest {

    private val workday = listOf(
        ScheduleWindow(startMinute = 9 * 60, endMinute = 12 * 60, multiplier = 1.0),
        ScheduleWindow(startMinute = 13 * 60, endMinute = 18 * 60, multiplier = 1.5),
    )

    private val weekend = listOf(
        ScheduleWindow(startMinute = 9 * 60, endMinute = 12 * 60, multiplier = 1.0),
        ScheduleWindow(startMinute = 13 * 60, endMinute = 14 * 60, multiplier = 1.5),
    )

    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = false,
        backgroundNotification = false,
    )

    private fun draft(): ScheduleDraft = ScheduleDraft(
        windows = workday,
        weekendWindows = weekend,
        weekendEnabled = true,
        enabledFromDayKey = "2026-12-11",
    )

    // ---------- 草稿两套互不影响 ----------

    @Test
    fun `编辑周末一套不改动工作日一套`() {
        val base = draft()
        val edited = base.withStart(0, 10 * 60 + 30, weekend = true)
        assertEquals(workday, edited.windows)
        assertEquals(10 * 60 + 30, edited.weekendWindows[0].startMinute)
    }

    @Test
    fun `编辑工作日一套不改动周末一套`() {
        val base = draft()
        val edited = base.withStart(0, 8 * 60, weekend = false)
        assertEquals(8 * 60, edited.windows[0].startMinute)
        assertEquals(weekend, edited.weekendWindows)
    }

    @Test
    fun `下班时刻与倍率的周末编辑只写回周末一套`() {
        val base = draft()
        val byEnd = base.withEnd(1, 15 * 60, weekend = true)
        assertEquals(workday, byEnd.windows)
        assertEquals(15 * 60, byEnd.weekendWindows[1].endMinute)

        val byMultiplier = base.withMultiplier(0, 2.0, weekend = true)
        assertEquals(workday, byMultiplier.windows)
        assertEquals(2.0, byMultiplier.weekendWindows[0].multiplier, 0.0)
    }

    @Test
    fun `步进编辑按周末参数写回对应一套`() {
        val base = draft()
        val steppedStart = base.stepStart(0, 1, weekend = true)
        assertEquals(9 * 60 + 5, steppedStart.weekendWindows[0].startMinute)
        assertEquals(workday, steppedStart.windows)

        val steppedEnd = base.stepEnd(0, -1, weekend = true)
        assertEquals(12 * 60 - 5, steppedEnd.weekendWindows[0].endMinute)
        assertEquals(workday, steppedEnd.windows)
    }

    @Test
    fun `段数增减两套各自独立且周末下限为零`() {
        val base = draft()
        val workdayUp = base.withCount(3, weekend = false)
        assertEquals(3, workdayUp.windows.size)
        assertEquals(2, workdayUp.weekendWindows.size)

        val weekendUp = base.withCount(3, weekend = true)
        assertEquals(2, weekendUp.windows.size)
        assertEquals(3, weekendUp.weekendWindows.size)

        val weekendZero = base.withCount(0, weekend = true)
        assertEquals(2, weekendZero.windows.size)
        assertTrue(weekendZero.weekendWindows.isEmpty())

        // 工作日下限仍是 1 段，不受周末允许 0 段影响。
        val workdayFloor = base.withCount(0, weekend = false)
        assertEquals(1, workdayFloor.windows.size)
        assertEquals(2, workdayFloor.weekendWindows.size)
    }

    // ---------- 沿用与不工作 ----------

    @Test
    fun `周末未单独设置时显示沿用工作日一套`() {
        val off = draft().copy(weekendEnabled = false)
        assertEquals(off.windows, off.displayedWindows(true))
        assertEquals(off.windows, off.displayedWindows(false))
    }

    @Test
    fun `周末单独设置开启时显示周末一套含空列表`() {
        val on = draft()
        assertEquals(on.weekendWindows, on.displayedWindows(true))
        assertEquals(on.windows, on.displayedWindows(false))

        val emptyWeekend = on.withCount(0, weekend = true)
        assertTrue(emptyWeekend.displayedWindows(true).isEmpty())
    }

    @Test
    fun `周末启用且零段校验通过且周末总时长为零`() {
        val emptyWeekend = draft().withCount(0, weekend = true).toSchedule()
        val validation = ScheduleCalculator.validate(emptyWeekend)
        assertTrue(validation is ScheduleCalculator.Validation.Valid)
        validation as ScheduleCalculator.Validation.Valid
        assertEquals(480, validation.totalMinutes)
        assertEquals(0, validation.weekendTotalMinutes)
    }

    @Test
    fun `从账本填充草稿不补周末默认段且原样保留开关`() {
        val schedule = WorkSchedule(
            windows = workday,
            weekendWindows = emptyList(),
            weekendEnabled = true,
            enabled = true,
            enabledFromDayKey = "2026-12-11",
        )
        val filled = ScheduleDraft.fromSchedule(schedule)
        assertTrue(filled.weekendWindows.isEmpty())
        assertTrue(filled.weekendEnabled)
        assertEquals(workday, filled.windows)
        assertEquals("2026-12-11", filled.enabledFromDayKey)
    }

    @Test
    fun `草稿转排期配置透传两套与开关`() {
        val schedule = draft().toSchedule("2026-12-15")
        assertEquals(workday, schedule.windows)
        assertEquals(weekend, schedule.weekendWindows)
        assertTrue(schedule.weekendEnabled)
        assertTrue(schedule.enabled)
        assertEquals("2026-12-11", schedule.enabledFromDayKey)
    }

    // ---------- 预览卡随日期类型切换 ----------

    @Test
    fun `预览卡工作日读数为 W8 H_eff63_29 全额D`() {
        val preview = ScheduleFormat.preview(draft(), settings, weekend = false)
        assertEquals("8:00", preview.windowText)
        assertEquals(2, preview.decimals)
        assertTrue("实际 ${preview.hourlyText}", preview.hourlyText!!.startsWith("¥63.29"))
        assertTrue("实际 ${preview.fullDayText}", preview.fullDayText!!.startsWith("¥506.33"))
        assertEquals("0.017581", preview.perSecondText)
        assertTrue("实际 ${preview.withMultiplierText}", preview.withMultiplierText!!.startsWith("¥664.56"))
        assertNull(preview.errorText)
        assertFalse(preview.ratesMissing)
        assertTrue(preview.canSave)
    }

    @Test
    fun `预览卡周末读数为 W4 H_eff126_58 全额D`() {
        val preview = ScheduleFormat.preview(draft(), settings, weekend = true)
        assertEquals("4:00", preview.windowText)
        assertTrue("实际 ${preview.hourlyText}", preview.hourlyText!!.startsWith("¥126.58"))
        assertTrue("实际 ${preview.fullDayText}", preview.fullDayText!!.startsWith("¥506.33"))
        assertEquals("0.035162", preview.perSecondText)
        assertTrue("实际 ${preview.withMultiplierText}", preview.withMultiplierText!!.startsWith("¥569.62"))
        assertNull(preview.errorText)
        assertFalse(preview.ratesMissing)
        assertTrue(preview.canSave)
    }

    @Test
    fun `周末未开启时预览周末仍显示工作日读数`() {
        val off = draft().copy(weekendEnabled = false)
        val preview = ScheduleFormat.preview(off, settings, weekend = true)
        assertEquals("8:00", preview.windowText)
        assertTrue(preview.hourlyText!!.startsWith("¥63.29"))
        assertTrue(preview.fullDayText!!.startsWith("¥506.33"))
    }

    @Test
    fun `周末启用零段预览显示占位且仍可保存`() {
        val emptyWeekend = draft().withCount(0, weekend = true)
        val preview = ScheduleFormat.preview(emptyWeekend, settings, weekend = true)
        assertEquals("0:00", preview.windowText)
        assertNull(preview.hourlyText)
        assertNull(preview.fullDayText)
        assertNull(preview.perSecondText)
        assertNull(preview.withMultiplierText)
        assertNull(preview.errorText)
        assertFalse("零段是合法的周末不工作，不是薪资设置缺失", preview.ratesMissing)
        assertTrue(preview.canSave)
    }

    @Test
    fun `周末套重叠时两套一起校验给出拒绝原因`() {
        val overlapping = draft().copy(
            weekendWindows = listOf(
                ScheduleWindow(9 * 60, 12 * 60, 1.0),
                ScheduleWindow(11 * 60, 13 * 60, 1.0),
            ),
        )
        val preview = ScheduleFormat.preview(overlapping, settings, weekend = false)
        assertFalse(preview.canSave)
        assertTrue("实际 ${preview.errorText}", preview.errorText?.contains("时间重叠") == true)
    }

    // ---------- 保存：两套一起写入账本，一次整文件写入 ----------

    @Test
    fun `保存将两套与开关一次写入账本`() = runBlocking {
        val old = WorkSchedule(
            windows = workday,
            enabled = true,
            enabledFromDayKey = "2026-12-11",
        )
        val gateway = MemoryGateway(verifyLedger(schedule = old))
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 9, 45) },
            todayProvider = { day(2026, 12, 11) },
        )

        val newWorkday = listOf(ScheduleWindow(10 * 60, 12 * 60, 1.0), ScheduleWindow(13 * 60, 19 * 60, 1.5))
        val newWeekend = listOf(ScheduleWindow(10 * 60, 14 * 60, 2.0))
        val saved = actions.save(
            ScheduleDraft(
                windows = newWorkday,
                weekendWindows = newWeekend,
                weekendEnabled = true,
                enabledFromDayKey = "2026-12-11",
            ),
        )
        assertSame(ScheduleSaveResult.Saved, saved)
        assertEquals("整份账本只写一次", 1, gateway.savedLedgers.size)

        val stored = gateway.currentLedger
        assertEquals(newWorkday, stored.schedule.windows)
        assertEquals(newWeekend, stored.schedule.weekendWindows)
        assertTrue(stored.schedule.weekendEnabled)
        assertEquals("2026-12-11", stored.schedule.enabledFromDayKey)
        // 保存前先按旧配置结算到 09:45，再写新配置：旧结算记录仍在。
        assertEquals("2026-12-11", stored.scheduleDays.single().dayKey)
    }

    @Test
    fun `关闭周末开关保存时仍把周末一套写入账本`() = runBlocking {
        val gateway = MemoryGateway(
            verifyLedger(
                schedule = WorkSchedule(
                    windows = workday,
                    weekendWindows = weekend,
                    weekendEnabled = true,
                    enabled = true,
                    enabledFromDayKey = "2026-12-11",
                ),
            ),
        )
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 9, 45) },
            todayProvider = { day(2026, 12, 11) },
        )
        val off = draft().copy(weekendEnabled = false)
        assertSame(ScheduleSaveResult.Saved, actions.save(off))

        val stored = gateway.currentLedger.schedule
        assertFalse(stored.weekendEnabled)
        assertEquals(weekend, stored.weekendWindows)
        assertEquals(workday, stored.windows)
    }

    // ---------- 页面结构（源码级核对） ----------

    private val screenSource: String
        get() = com.realtimesalary.verify.schedule.Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleScreen.kt")

    @Test
    fun `设置页顶部有工作日周末两段切换并复用组件`() {
        assertTrue(screenSource.contains("R.string.schedule_daytype_weekday"))
        assertTrue(screenSource.contains("R.string.schedule_daytype_weekend"))
        assertTrue(screenSource.contains("ModeSegmentedRow("))
        assertTrue(screenSource.contains("selectedIndex = if (editingWeekend) 1 else 0"))
        // 当前显示哪一套由界面层状态决定，不进草稿构造参数。
        assertFalse(
            "editingWeekend 不得成为 ScheduleDraft 的构造参数",
            screenSource.contains("ScheduleDraft(") && screenSource.contains("editingWeekend ="),
        )
    }

    @Test
    fun `设置页周末页有单独设置开关且关闭时编辑不可用`() {
        assertTrue(screenSource.contains("R.string.schedule_weekend_toggle"))
        assertTrue(screenSource.contains("Switch("))
        assertTrue(screenSource.contains("checked = current.weekendEnabled"))
        assertTrue(screenSource.contains("current.copy(weekendEnabled = checked)"))
        assertTrue(screenSource.contains("val editingEnabled = !editingWeekend || current.weekendEnabled"))
    }

    @Test
    fun `设置页预览随当前日期类型传入并含零段文案`() {
        assertTrue(screenSource.contains("ScheduleFormat.preview(current, settings, editingWeekend)"))
        assertTrue(screenSource.contains("R.string.schedule_count_option_none"))
        assertTrue(screenSource.contains("R.string.schedule_weekend_empty_hint"))
    }
}
