package com.realtimesalary.ui.settings

import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.domain.EngineLedgerFixtures as F
import com.realtimesalary.ui.stats.StatsFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 清除指定日期页面的纯函数测试，对应计划书第 16 节 2026-12-19 第 4 条。
 *
 * 覆盖可清除日期的筛选（有记录的日期、今天、未来日期、只剩作废记录的日期）、勾选与全选、
 * 「终止并清除」警告的判定，以及文案。
 */
class ClearDaysFormatTest {

    private val zone: ZoneId = F.zone
    private val dec1 = F.day(2026, 12, 1)
    private val dec5 = F.day(2026, 12, 5)
    private val dec7 = F.day(2026, 12, 7)
    private val dec8 = F.day(2026, 12, 8)
    private val december = StatsFormat.MonthPeriod(2026, 12)

    private fun day(key: String): ClearDaysFormat.ClearDay = ClearDaysFormat.ClearDay(
        dayKey = key,
        date = LocalDate.parse(key),
        durationMs = 0L,
        amountCents = 0L,
        isToday = false,
    )

    // ---------- 可清除的日期 ----------

    @Test
    fun `列出当月有记录的日期且新的在前，排期启用时今天也列出`() {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            sessions = listOf(F.session("overtime", F.wallMs(dec5, 20), F.hourMs(1))),
            scheduleDays = listOf(F.dayRecord(dec5, 8), F.dayRecord(dec7, 8)),
        )

        val list = ClearDaysFormat.candidates(ledger, december, dec8, zone)

        assertEquals(listOf("2026-12-08", "2026-12-07", "2026-12-05"), list.map { it.dayKey })
        val fifth = list.last()
        // 排期 8 小时 × 60 元加实时 1 小时 × 50 元。
        assertEquals(53000L, fifth.amountCents)
        assertEquals(F.hourMs(9), fifth.durationMs)
        assertFalse(fifth.isToday)
        val today = list.first()
        assertTrue(today.isToday)
        assertEquals(0L, today.amountCents)
    }

    @Test
    fun `排期未启用且今天没有记录时不列今天`() {
        val ledger = F.ledger(sessions = listOf(F.session("a", F.wallMs(dec5, 9), F.hourMs(1))))

        val list = ClearDaysFormat.candidates(ledger, december, dec8, zone)

        assertEquals(listOf("2026-12-05"), list.map { it.dayKey })
    }

    @Test
    fun `当天不工作时不列今天`() {
        val saturday = F.day(2026, 12, 19)
        val schedule = F.eightHourSchedule(dec1).copy(weekendWindows = emptyList(), weekendEnabled = true)
        val ledger = F.ledger(schedule = schedule, scheduleDays = listOf(F.dayRecord(dec5, 8)))

        val list = ClearDaysFormat.candidates(ledger, december, saturday, zone)

        assertEquals(listOf("2026-12-05"), list.map { it.dayKey })
    }

    @Test
    fun `清除后只剩作废记录的日期不再列出`() {
        val voided = ScheduleDayRecord(dayKey = dec5.toString(), wires = emptyList(), voided = true)
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec7, 8), voided),
        )

        val list = ClearDaysFormat.candidates(ledger, december, dec8, zone)

        assertEquals(listOf("2026-12-08", "2026-12-07"), list.map { it.dayKey })
    }

    @Test
    fun `过去的月份只列有记录的日期且不补今天`() {
        val nov20 = F.day(2026, 11, 20)
        val ledger = F.ledger(sessions = listOf(F.session("old", F.wallMs(nov20, 9), F.hourMs(1))))

        val list = ClearDaysFormat.candidates(ledger, StatsFormat.MonthPeriod(2026, 11), dec8, zone)

        assertEquals(listOf("2026-11-20"), list.map { it.dayKey })
        assertFalse(list.single().isToday)
    }

    @Test
    fun `今天已清除后不再列出`() {
        val voided = ScheduleDayRecord(dayKey = dec8.toString(), wires = emptyList(), voided = true)
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8), voided),
        )

        val list = ClearDaysFormat.candidates(ledger, december, dec8, zone)

        assertEquals(listOf("2026-12-05"), list.map { it.dayKey })
    }

    @Test
    fun `今天一行取此刻的实时金额与工时，并标明是实时值`() {
        // 早上 08:00-08:30 有一段手动计时 25 元；此刻 10:30，排期从 09:00 起已计 1.5 小时。
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            sessions = listOf(F.session("early", F.wallMs(dec8, 8), 30 * 60_000L)),
        )

        val row = ClearDaysFormat.candidates(ledger, december, dec8, zone, F.wallMs(dec8, 10, 30)).first()

        assertTrue(row.isToday)
        assertTrue(row.isLive)
        val hourly = (10000.0 / 21.75) / 8.0
        assertEquals(StatsFormat.centsOf(25.0 + hourly * 1.5), row.amountCents)
        assertEquals(F.hourMs(2), row.durationMs)
        assertEquals("¥111.21 · 2:00（实时）", ClearDaysFormat.detailText(row, 2))
    }

    @Test
    fun `不传墙钟时今天一行只显示账本里已落盘的部分`() {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            sessions = listOf(F.session("early", F.wallMs(dec8, 8), 30 * 60_000L)),
        )

        val row = ClearDaysFormat.candidates(ledger, december, dec8, zone).first()

        assertTrue(row.isToday)
        assertFalse(row.isLive)
        assertEquals(2500L, row.amountCents)
        assertEquals("¥25.00 · 0:30", ClearDaysFormat.detailText(row, 2))
    }

    @Test
    fun `晚于今天的异常记录也列出，便于清除`() {
        val future = F.day(2026, 12, 20)
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(future, 8)),
        )

        val list = ClearDaysFormat.candidates(ledger, december, dec8, zone)

        assertEquals(listOf("2026-12-20", "2026-12-08"), list.map { it.dayKey })
    }

    // ---------- 勾选 ----------

    @Test
    fun `勾选与全选`() {
        val first = "2026-12-05"
        val second = "2026-12-07"
        val other = "2026-11-20"
        val candidates = listOf(day(first), day(second))

        assertEquals(setOf(first), ClearDaysFormat.toggle(emptySet(), first))
        assertEquals(emptySet<String>(), ClearDaysFormat.toggle(setOf(first), first))

        val all = ClearDaysFormat.toggleAll(emptySet(), candidates)
        assertEquals(setOf(first, second), all)
        assertTrue(ClearDaysFormat.allSelected(all, candidates))
        // 取消全选只移除当前列表里的日期。
        assertEquals(setOf(other), ClearDaysFormat.toggleAll(all + other, candidates))
        assertFalse(ClearDaysFormat.allSelected(emptySet(), candidates))
        assertFalse(ClearDaysFormat.allSelected(emptySet(), emptyList()))
    }

    // ---------- 「终止并清除」的警告 ----------

    @Test
    fun `所选日期落在仍在记录的范围内时需要警告`() {
        val open = F.session("open", F.wallMs(dec8, 9), F.hourMs(1)).copy(endWallMs = null)
        val ledger = F.ledger(sessions = listOf(open)).copy(activeSessionId = "open")

        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec7, dec8), ledger, dec8, zone))
        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec8), ledger, dec8, zone))
        assertFalse("不在计时范围内的过去日期不弹警告", ClearDaysFormat.needsStopWarning(listOf(dec7), ledger, dec8, zone))
        assertFalse("没有进行中的计时时不弹警告", ClearDaysFormat.needsStopWarning(listOf(dec8), F.ledger(), dec8, zone))
    }

    // ---------- 文案 ----------

    @Test
    fun `行内文案与统计页同一口径`() {
        val today = ClearDaysFormat.ClearDay("2026-12-08", dec8, F.hourMs(9), 53000L, isToday = true)

        assertEquals("${StatsFormat.dateShort(dec8)} 今天", ClearDaysFormat.dateLabel(today))
        assertEquals(StatsFormat.dateShort(dec5), ClearDaysFormat.dateLabel(day("2026-12-05")))
        assertEquals("¥530.00 · 9:00", ClearDaysFormat.detailText(today, 2))
        assertEquals("¥530.00", ClearDaysFormat.money(53000L, 2))
    }

    @Test
    fun `确认文案含今天时提醒当天不再自动记录`() {
        assertEquals(
            "将删除 2 个日期当天的排期记录与实时会话记录。此操作不可撤销。",
            ClearDaysFormat.confirmMessage(count = 2, includesToday = false),
        )
        assertEquals(
            "将删除 1 个日期当天的排期记录与实时会话记录。包含今天：清除后今天不再自动记录，次日零点恢复。此操作不可撤销。",
            ClearDaysFormat.confirmMessage(count = 1, includesToday = true),
        )
    }

    @Test
    fun `日期键解析与显示小数位`() {
        assertEquals(listOf(dec7, dec5), ClearDaysFormat.selectedDays(listOf("2026-12-07", "bad", "2026-12-05")))
        // 月薪 10000 的时薪 57.47 对应 2 位；设置无效时退回下限 2。
        assertEquals(2, ClearDaysFormat.decimals(F.ledger()))
        assertEquals(2, ClearDaysFormat.decimals(F.ledger().copy(settings = F.settings.copy(amount = 0.0))))
    }
}
