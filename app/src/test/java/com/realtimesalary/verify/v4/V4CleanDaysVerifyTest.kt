package com.realtimesalary.verify.v4

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.DayClearOutcome
import com.realtimesalary.domain.DayDataCleaner
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.TimerState
import com.realtimesalary.ui.settings.ClearDaysFormat
import com.realtimesalary.ui.stats.StatsFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收专项 3：清除指定日期数据（计划书第 16 节 2026-12-19 第 4 条）。
 *
 * 覆盖排期记录作废与移除、实时会话裁剪与拆分、仍在记录范围的阻挡、清理页纯函数与引擎写操作。
 * 期望值由 [V4Calc] 独立复算。
 */
class V4CleanDaysVerifyTest {

    private val dec1 = v4Day(2026, 12, 1)
    private val dec2 = v4Day(2026, 12, 2)
    private val dec3 = v4Day(2026, 12, 3)
    private val dec4 = v4Day(2026, 12, 4)
    private val dec5 = v4Day(2026, 12, 5)
    private val dec6 = v4Day(2026, 12, 6)
    private val dec7 = v4Day(2026, 12, 7)
    private val dec8 = v4Day(2026, 12, 8)
    private val dec9 = v4Day(2026, 12, 9)
    private val dec20 = v4Day(2026, 12, 20)
    private val december = StatsFormat.MonthPeriod(2026, 12)

    private val settings = v4Settings(mode = PayMode.MONTHLY, amount = 10_000.0, dailyHours = 8.0)
    private val hourly8 = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0)
    private val fullDaySchedule = v4Schedule(
        windows = listOf(v4Win(9, 12, 1.0), v4Win(13, 18, 1.5)),
        enabled = true,
        enabledFrom = dec1,
    )

    private fun cleared(ledger: com.realtimesalary.data.Ledger, vararg days: java.time.LocalDate): DayDataCleaner.Result.Cleared =
        DayDataCleaner.clearDays(ledger, days.toSet(), dec8, V4_ZONE) as DayDataCleaner.Result.Cleared

    // ---------- 排期日记录 ----------

    @Test
    fun `排期启用且不早于启用日时保留零元记录并置作废标记`() {
        val keptRecord = v4DayRecord(dec7, listOf(v4Segment(v4Wall(dec7, 9), 8 * V4_HOUR_MS, hourly8, 1.0)))
        val targetRecord = v4DayRecord(dec5, listOf(v4Segment(v4Wall(dec5, 9), 8 * V4_HOUR_MS, hourly8, 1.0)))
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            scheduleDays = listOf(targetRecord, keptRecord),
        )

        val result = cleared(ledger, dec5)

        assertEquals(listOf("2026-12-05"), result.dayKeys)
        val record = result.ledger.scheduleDays.first { it.dayKey == "2026-12-05" }
        assertTrue("保留记录并置 voided", record.voided)
        assertTrue("作废后分段清空", record.wires.isEmpty())
        assertEquals(0L, StatsFormat.settledScheduleAmount(result.ledger.scheduleDays, dec5).let { V4Calc.centsOf(it) })
        assertEquals(listOf(keptRecord), result.ledger.scheduleDays.filter { it.dayKey != "2026-12-05" })
        assertEquals(ledger.sessions, result.ledger.sessions)
        assertEquals(ledger.settings, result.ledger.settings)
        assertEquals(ledger.schedule, result.ledger.schedule)
    }

    @Test
    fun `已清除日期的后续结算与补结算不会重建金额`() {
        val voidedRecord = v4DayRecord(dec5, emptyList(), voided = true)
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            scheduleDays = listOf(voidedRecord),
        )

        val direct = ScheduleMaterializer.settleFullDay(ledger, dec5, settings, V4_ZONE)
        assertEquals(ScheduleMaterializer.Status.SKIPPED_VOIDED, direct.status)
        assertEquals(emptyList<Segment>(), direct.ledger.scheduleDays.single().wires)

        // 2026-12-20 起补结算从启用日 dec1 到昨日逐日检查缺失日：1 至 4 日与 6 日没有记录会补齐；
        // 作废的 5 日跳过不重建。
        val (planned, days) = ScheduleMaterializer.planBackfill(ledger, dec7, settings, V4_ZONE)
        assertEquals(listOf(dec1, dec2, dec3, dec4, dec6), days)
        val fifth = planned.scheduleDays.first { it.dayKey == "2026-12-05" }
        assertTrue(fifth.voided)
        assertTrue(fifth.wires.isEmpty())
        val sixth = planned.scheduleDays.first { it.dayKey == "2026-12-06" }
        assertFalse(sixth.voided)
        val expectedSixth = V4Calc.segmentAmount(3 * V4_HOUR_MS, hourly8, 1.0) +
            V4Calc.segmentAmount(5 * V4_HOUR_MS, hourly8, 1.5)
        assertEquals(V4Calc.centsOf(expectedSixth), V4Calc.centsOf(
            sixth.wires.sumOf { V4Calc.segmentAmount(it.durationMs, it.hourlyRate, it.multiplier) },
        ))
    }

    @Test
    fun `排期未启用或早于启用日时直接移除已有的日记录`() {
        val before = v4DayRecord(dec3, listOf(v4Segment(v4Wall(dec3, 9), V4_HOUR_MS, hourly8, 1.0)))
        val kept = v4DayRecord(dec7, listOf(v4Segment(v4Wall(dec7, 9), V4_HOUR_MS, hourly8, 1.0)))
        val enabledLedger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule.copy(enabledFromDayKey = "2026-12-05"),
            scheduleDays = listOf(before, kept),
        )

        val clearedBefore = cleared(enabledLedger, dec3)
        assertEquals(listOf("2026-12-03"), clearedBefore.dayKeys)
        assertEquals(listOf(kept), clearedBefore.ledger.scheduleDays)

        val disabledLedger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule.copy(enabled = false),
            scheduleDays = listOf(kept),
        )
        val clearedDisabled = cleared(disabledLedger, dec7)
        assertTrue("排期未启用时移除记录而不是留作废记录", clearedDisabled.ledger.scheduleDays.isEmpty())
    }

    @Test
    fun `晚于今天且无数据的日期被忽略 有异常记录的日期直接移除`() {
        val empty = v4Ledger(settings = settings, schedule = fullDaySchedule)
        val ignored = DayDataCleaner.clearDays(empty, setOf(dec9), dec8, V4_ZONE)
        assertTrue(ignored is DayDataCleaner.Result.Cleared)
        assertTrue((ignored as DayDataCleaner.Result.Cleared).dayKeys.isEmpty())
        assertSame("没有可处理日期时账本原样返回", empty, ignored.ledger)

        val future = v4DayRecord(dec20, listOf(v4Segment(v4Wall(dec20, 9), V4_HOUR_MS, hourly8, 1.0)))
        val past = v4DayRecord(dec5, listOf(v4Segment(v4Wall(dec5, 9), V4_HOUR_MS, hourly8, 1.0)))
        val ledger = v4Ledger(settings = settings, schedule = fullDaySchedule, scheduleDays = listOf(past, future))

        val removed = cleared(ledger, dec20)
        assertEquals(listOf("2026-12-20"), removed.dayKeys)
        assertEquals(listOf(past), removed.ledger.scheduleDays)
    }

    // ---------- 实时会话裁剪 ----------

    @Test
    fun `整条实时会话在所选日期内时删除 其他会话保留`() {
        val target = v4Session("target", v4Wall(dec5, 10), 2 * V4_HOUR_MS)
        val other = v4Session("other", v4Wall(dec6, 10), 2 * V4_HOUR_MS)
        val result = cleared(v4Ledger(sessions = listOf(target, other)), dec5)
        assertEquals(listOf(other), result.ledger.sessions)
    }

    @Test
    fun `跨午夜会话清除后半段保留前半段并收口结束时间`() {
        val start = v4Wall(dec5, 22)
        val session = v4Session("night", start, 4 * V4_HOUR_MS)
        val trimmed = cleared(v4Ledger(sessions = listOf(session)), dec6).ledger.sessions.single()

        assertEquals("night", trimmed.id)
        assertEquals("2026-12-05", trimmed.dayKey)
        assertEquals(start, trimmed.startWallMs)
        assertEquals(v4Wall(dec6, 0), trimmed.endWallMs)
        assertEquals(1, trimmed.segments.size)
        assertEquals(2 * V4_HOUR_MS, trimmed.segments.single().durationMs)
        assertEquals(start, trimmed.segments.single().startWallMs)
    }

    @Test
    fun `跨午夜会话清除前半段保留后半段并重算日期与开始时间`() {
        val session = v4Session("night", v4Wall(dec5, 22), 4 * V4_HOUR_MS)
        val trimmed = cleared(v4Ledger(sessions = listOf(session)), dec5).ledger.sessions.single()

        assertEquals("night", trimmed.id)
        assertEquals("2026-12-06", trimmed.dayKey)
        assertEquals(v4Wall(dec6, 0), trimmed.startWallMs)
        assertEquals(v4Wall(dec6, 2), trimmed.endWallMs)
        assertEquals(1, trimmed.segments.size)
        assertEquals(v4Wall(dec6, 0), trimmed.segments.single().startWallMs)
        assertEquals(2 * V4_HOUR_MS, trimmed.segments.single().durationMs)
    }

    @Test
    fun `跨多日会话清除中间一天后拆成前后两条`() {
        val session = WorkSession(
            id = "long",
            dayKey = "2026-12-05",
            startWallMs = v4Wall(dec5, 10),
            endWallMs = v4Wall(dec7, 12),
            segments = listOf(
                Segment(v4Wall(dec5, 10), 2 * V4_HOUR_MS, 50.0, 1.0),
                Segment(v4Wall(dec6, 10), 2 * V4_HOUR_MS, 50.0, 1.5),
                Segment(v4Wall(dec7, 10), 2 * V4_HOUR_MS, 50.0, 1.0),
            ),
        )

        val sessions = cleared(v4Ledger(sessions = listOf(session)), dec6).ledger.sessions

        assertEquals(2, sessions.size)
        val head = sessions[0]
        val tail = sessions[1]
        assertEquals("long", head.id)
        assertEquals("2026-12-05", head.dayKey)
        assertEquals(v4Wall(dec5, 10), head.startWallMs)
        assertEquals(v4Wall(dec5, 12), head.endWallMs)
        assertEquals(listOf(Segment(v4Wall(dec5, 10), 2 * V4_HOUR_MS, 50.0, 1.0)), head.segments)
        assertEquals("long#clear1", tail.id)
        assertEquals("2026-12-07", tail.dayKey)
        assertEquals(v4Wall(dec7, 10), tail.startWallMs)
        assertEquals(v4Wall(dec7, 12), tail.endWallMs)
        assertEquals(listOf(Segment(v4Wall(dec7, 10), 2 * V4_HOUR_MS, 50.0, 1.0)), tail.segments)
    }

    @Test
    fun `零时长分段落在所选日期内随会话丢弃 否则原样保留`() {
        val session = WorkSession(
            id = "mark",
            dayKey = "2026-12-05",
            startWallMs = v4Wall(dec5, 10),
            endWallMs = v4Wall(dec5, 11),
            segments = listOf(
                Segment(v4Wall(dec5, 10), V4_HOUR_MS, 50.0, 1.0),
                Segment(v4Wall(dec5, 11), 0L, 50.0, 1.0),
            ),
        )
        assertTrue(cleared(v4Ledger(sessions = listOf(session)), dec5).ledger.sessions.isEmpty())
        assertEquals(listOf(session), cleared(v4Ledger(sessions = listOf(session)), dec6).ledger.sessions)
    }

    // ---------- 仍在记录范围的阻挡 ----------

    @Test
    fun `recordingDays 是未结束会话开始之日到今天的每个自然日`() {
        val open = v4Session("open", v4Wall(dec7, 22), V4_HOUR_MS, endWallMs = null)
        val closed = v4Session("closed", v4Wall(dec5, 9), V4_HOUR_MS)
        val ledger = v4Ledger(sessions = listOf(open, closed)).copy(activeSessionId = "open")

        assertEquals(setOf(dec7, dec8), DayDataCleaner.recordingDays(ledger, dec8, V4_ZONE))
        assertTrue(
            "暂停态标记不影响仍在记录的范围",
            dec7 in DayDataCleaner.recordingDays(ledger.copy(activeSessionPaused = true), dec8, V4_ZONE),
        )
        assertTrue(DayDataCleaner.recordingDays(v4Ledger(sessions = listOf(closed)), dec8, V4_ZONE).isEmpty())
    }

    @Test
    fun `所选日期碰到仍在记录范围时拒绝且账本原样返回 范围外可清除`() {
        val open = v4Session("open", v4Wall(dec7, 22), V4_HOUR_MS, endWallMs = null)
        val closed = v4Session("past", v4Wall(dec5, 9), V4_HOUR_MS)
        val ledger = v4Ledger(sessions = listOf(open, closed)).copy(activeSessionId = "open")

        val blocked = DayDataCleaner.clearDays(ledger, setOf(dec5, dec7, dec8), dec8, V4_ZONE)
        assertTrue(blocked is DayDataCleaner.Result.Blocked)
        assertEquals(listOf("2026-12-07", "2026-12-08"), (blocked as DayDataCleaner.Result.Blocked).blockedDayKeys)
        assertSame(ledger, blocked.ledger)

        val allowed = DayDataCleaner.clearDays(ledger, setOf(dec5), dec8, V4_ZONE)
        assertTrue(allowed is DayDataCleaner.Result.Cleared)
        assertEquals(listOf(open), (allowed as DayDataCleaner.Result.Cleared).ledger.sessions)
    }

    // ---------- ClearDaysFormat 纯函数 ----------

    @Test
    fun `清理页按日期倒序列出有记录的日期并包含今天`() {
        val day5Record = v4DayRecord(dec5, listOf(v4Segment(v4Wall(dec5, 9), 8 * V4_HOUR_MS, hourly8, 1.0)))
        val day7Record = v4DayRecord(dec7, listOf(v4Segment(v4Wall(dec7, 9), 8 * V4_HOUR_MS, hourly8, 1.0)))
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            sessions = listOf(v4Session("manual", v4Wall(dec5, 19), V4_HOUR_MS, hourlyRate = 50.0)),
            scheduleDays = listOf(day5Record, day7Record),
        )

        val list = ClearDaysFormat.candidates(ledger, december, dec8, V4_ZONE, v4Wall(dec8, 10, 30))

        assertEquals(listOf("2026-12-08", "2026-12-07", "2026-12-05"), list.map { it.dayKey })
        val today = list[0]
        assertTrue(today.isToday)
        assertTrue(today.isLive)
        val expectedLive = V4Calc.segmentAmount(90 * 60_000L, hourly8, 1.0)
        assertEquals(V4Calc.centsOf(expectedLive), today.amountCents)
        assertEquals(90 * 60_000L, today.durationMs)
        assertEquals("${StatsFormat.dateShort(dec8)} 今天", ClearDaysFormat.dateLabel(today))
        assertEquals(
            "¥${V4Calc.money(V4Calc.centsOf(expectedLive) / 100.0, 2)} · 1:30（实时）",
            ClearDaysFormat.detailText(today, 2),
        )

        val day7 = list[1]
        assertFalse(day7.isToday)
        assertFalse(day7.isLive)
        assertEquals(V4Calc.centsOf(V4Calc.segmentAmount(8 * V4_HOUR_MS, hourly8, 1.0)), day7.amountCents)

        val day5 = list[2]
        val expectedDay5 = V4Calc.segmentAmount(8 * V4_HOUR_MS, hourly8, 1.0) +
            V4Calc.segmentAmount(V4_HOUR_MS, 50.0, 1.0)
        assertEquals(V4Calc.centsOf(expectedDay5), day5.amountCents)
        assertEquals(9 * V4_HOUR_MS, day5.durationMs)
    }

    @Test
    fun `今天一行按已结算部分锁定加边界后的实时值并叠加实时会话`() {
        val oldH = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        val newH = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 0)
        val settled = V4Calc.segmentAmount(45 * 60_000L, oldH, 1.0)
        val live = V4Calc.segmentAmount(90 * 60_000L, newH, 1.0)
        val atBoundary = V4Calc.segmentAmount(45 * 60_000L, newH, 1.0)
        val lockedSchedule = settled + (live - atBoundary)
        val manual = V4Calc.segmentAmount(30 * 60_000L, 100.0, 1.0)
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            sessions = listOf(v4Session("manual", v4Wall(dec8, 8), 30 * 60_000L, hourlyRate = 100.0)),
            scheduleDays = listOf(v4DayRecord(dec8, listOf(v4Segment(v4Wall(dec8, 9), 45 * 60_000L, oldH, 1.0)))),
        )

        val today = ClearDaysFormat.candidates(ledger, december, dec8, V4_ZONE, v4Wall(dec8, 10, 30)).first()

        assertTrue(today.isLive)
        assertEquals(V4Calc.centsOf(manual + lockedSchedule), today.amountCents)
        assertEquals("2 小时 = 实时会话 30 分 + 排期实时 90 分", 2 * V4_HOUR_MS, today.durationMs)
        assertEquals(
            "¥${V4Calc.money(V4Calc.centsOf(manual + lockedSchedule) / 100.0, 2)} · 2:00（实时）",
            ClearDaysFormat.detailText(today, 2),
        )
    }

    @Test
    fun `今天清除后不再列出 今天不工作或早于启用日也不列今天`() {
        val day5Record = v4DayRecord(dec5, listOf(v4Segment(v4Wall(dec5, 9), V4_HOUR_MS, hourly8, 1.0)))
        val voidedToday = v4DayRecord(dec8, emptyList(), voided = true)
        val clearedLedger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            scheduleDays = listOf(day5Record, voidedToday),
        )
        assertEquals(
            listOf("2026-12-05"),
            ClearDaysFormat.candidates(clearedLedger, december, dec8, V4_ZONE, v4Wall(dec8, 10)).map { it.dayKey },
        )

        val noWork = fullDaySchedule.copy(weekendEnabled = true, weekendWindows = emptyList())
        val satLedger = v4Ledger(settings = settings, schedule = noWork, scheduleDays = listOf(day5Record))
        assertEquals(
            listOf("2026-12-05"),
            ClearDaysFormat.candidates(satLedger, december, v4Day(2026, 12, 19), V4_ZONE).map { it.dayKey },
        )

        val notYet = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule.copy(enabledFromDayKey = "2026-12-09"),
            scheduleDays = listOf(day5Record),
        )
        assertEquals(
            listOf("2026-12-05"),
            ClearDaysFormat.candidates(notYet, december, dec8, V4_ZONE).map { it.dayKey },
        )
    }

    @Test
    fun `排期未启用且无记录时只列有实时记录的日期 今天不补列`() {
        val ledger = v4Ledger(sessions = listOf(v4Session("a", v4Wall(dec5, 9), V4_HOUR_MS)))
        assertEquals(
            listOf("2026-12-05"),
            ClearDaysFormat.candidates(ledger, december, dec8, V4_ZONE).map { it.dayKey },
        )
        // 过去月份不补今天。
        val nov5 = v4Day(2026, 11, 5)
        val past = v4Ledger(sessions = listOf(v4Session("old", v4Wall(nov5, 9), V4_HOUR_MS)))
        val list = ClearDaysFormat.candidates(past, StatsFormat.MonthPeriod(2026, 11), dec8, V4_ZONE)
        assertEquals(listOf("2026-11-05"), list.map { it.dayKey })
        assertFalse(list.single().isToday)
    }

    @Test
    fun `勾选切换 全选与取消全选`() {
        val a = "2026-12-05"
        val b = "2026-12-07"
        val other = "2026-11-20"
        val rows = listOf(
            ClearDaysFormat.ClearDay(a, dec5, 0L, 0L, false),
            ClearDaysFormat.ClearDay(b, dec7, 0L, 0L, false),
        )

        assertEquals(setOf(a), ClearDaysFormat.toggle(emptySet(), a))
        assertEquals(emptySet<String>(), ClearDaysFormat.toggle(setOf(a), a))
        val all = ClearDaysFormat.toggleAll(emptySet(), rows)
        assertEquals(setOf(a, b), all)
        assertTrue(ClearDaysFormat.allSelected(all, rows))
        assertFalse(ClearDaysFormat.allSelected(emptySet(), rows))
        assertFalse(ClearDaysFormat.allSelected(emptySet(), emptyList()))
        assertEquals(setOf(other), ClearDaysFormat.toggleAll(all + other, rows))
        assertEquals(setOf(other, a, b), ClearDaysFormat.toggleAll(setOf(other), rows))
        assertEquals(setOf(other), ClearDaysFormat.toggleAll(setOf(other), emptyList()))
    }

    @Test
    fun `needsStopWarning 按仍在记录范围判定`() {
        val open = v4Session("open", v4Wall(dec8, 9), V4_HOUR_MS, endWallMs = null)
        val ledger = v4Ledger(sessions = listOf(open)).copy(activeSessionId = "open", activeSessionPaused = true)

        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec8), ledger, dec8, V4_ZONE))
        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec7, dec8), ledger, dec8, V4_ZONE))
        assertFalse(ClearDaysFormat.needsStopWarning(listOf(dec7), ledger, dec8, V4_ZONE))
        assertFalse(ClearDaysFormat.needsStopWarning(listOf(dec9), ledger, dec8, V4_ZONE))

        val night = v4Session("night", v4Wall(dec7, 22), V4_HOUR_MS, endWallMs = null)
        val nightLedger = v4Ledger(sessions = listOf(night)).copy(activeSessionId = "night")
        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec7), nightLedger, dec8, V4_ZONE))
        assertTrue(ClearDaysFormat.needsStopWarning(listOf(dec8), nightLedger, dec8, V4_ZONE))

        assertFalse(
            "没有进行中的计时时不弹警告",
            ClearDaysFormat.needsStopWarning(listOf(dec8), v4Ledger(), dec8, V4_ZONE),
        )
    }

    @Test
    fun `确认文案写明清除日期数量并在含今天时提醒不再自动记录`() {
        assertEquals(
            "将删除 3 个日期当天的排期记录与实时会话记录。此操作不可撤销。",
            ClearDaysFormat.confirmMessage(3, includesToday = false),
        )
        assertTrue(ClearDaysFormat.confirmMessage(2, includesToday = true).contains("将删除 2 个日期"))
        assertTrue(ClearDaysFormat.confirmMessage(2, includesToday = true).contains("包含今天"))
        assertTrue(ClearDaysFormat.confirmMessage(2, includesToday = true).contains("次日零点恢复"))
        assertTrue(ClearDaysFormat.confirmMessage(2, includesToday = true).contains("此操作不可撤销"))
    }

    @Test
    fun `日期键解析丢弃非法键 小数位随账本设置`() {
        assertEquals(listOf(dec7, dec5), ClearDaysFormat.selectedDays(listOf("2026-12-07", "bad", "2026-12-05")))
        assertEquals(2, ClearDaysFormat.decimals(v4Ledger(settings = settings)))
        assertEquals(4, ClearDaysFormat.decimals(v4Ledger(settings = settings.copy(decimals = 4))))
        assertEquals(2, ClearDaysFormat.decimals(v4Ledger(settings = settings.copy(amount = 0.0))))
    }

    // ---------- 引擎清除操作 ----------

    @Test
    fun `引擎在仍未结束的会话范围内拒绝清除且不写盘`() = runBlocking {
        val open = v4Session("open", v4Wall(dec8, 9), V4_HOUR_MS, endWallMs = null)
        val ledger = v4Ledger(schedule = fullDaySchedule, sessions = listOf(open)).copy(activeSessionId = "open")
        val rig = v4Rig(ledger, v4Wall(dec8, 10))
        rig.engine.initialize()
        val savesBefore = rig.gateway.saves

        val outcome = rig.engine.clearDays(setOf(dec8))

        assertTrue(outcome is DayClearOutcome.Failed)
        assertTrue((outcome as DayClearOutcome.Failed).message.contains("仍在记录"))
        assertEquals(savesBefore, rig.gateway.saves)
        assertEquals(ledger.sessions, rig.gateway.stored.sessions)
        assertNull(rig.gateway.stored.scheduleDays.firstOrNull { it.dayKey == "2026-12-08" })
    }

    @Test
    fun `引擎计时中清除过去日期不影响计时且心跳不会写回已清除内容`() = runBlocking {
        val pastRecord = v4DayRecord(dec5, listOf(v4Segment(v4Wall(dec5, 9), V4_HOUR_MS, hourly8, 1.0)))
        val pastSession = v4Session("past", v4Wall(dec5, 20), V4_HOUR_MS)
        val ledger = v4Ledger(
            schedule = fullDaySchedule,
            sessions = listOf(pastSession),
            scheduleDays = listOf(pastRecord),
        )
        val rig = v4Rig(ledger, v4Wall(dec8, 9))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(30 * 60_000L)

        val outcome = rig.engine.clearDays(setOf(dec5))

        assertTrue(outcome is DayClearOutcome.Cleared)
        assertEquals(listOf("2026-12-05"), (outcome as DayClearOutcome.Cleared).dayKeys)
        assertEquals(TimerState.RUNNING, rig.engine.uiState.value.timerState)
        val afterClear = rig.gateway.stored
        assertTrue("过去日期的排期记录已作废", afterClear.scheduleDays.first { it.dayKey == "2026-12-05" }.voided)
        assertTrue(afterClear.scheduleDays.first { it.dayKey == "2026-12-05" }.wires.isEmpty())
        assertEquals("过去的实时会话已删除", listOf("v4-session-1"), afterClear.sessions.map { it.id })

        rig.clock.advance(30 * 60_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        val afterHeartbeat = rig.gateway.stored
        assertTrue(
            "心跳写盘不会写回已清除的排期记录",
            afterHeartbeat.scheduleDays.first { it.dayKey == "2026-12-05" }.voided &&
                afterHeartbeat.scheduleDays.first { it.dayKey == "2026-12-05" }.wires.isEmpty(),
        )
        assertEquals(listOf("v4-session-1"), afterHeartbeat.sessions.map { it.id })
        assertEquals(V4_HOUR_MS, rig.engine.uiState.value.sample.sessionElapsedMs)
    }

    @Test
    fun `引擎空闲时清除今天写入作废记录并同步状态`() = runBlocking {
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            scheduleDays = listOf(v4DayRecord(dec7, listOf(v4Segment(v4Wall(dec7, 9), 8 * V4_HOUR_MS, hourly8, 1.0)))),
        )
        val rig = v4Rig(ledger, v4Wall(dec8, 10))
        rig.engine.initialize()
        val before = rig.engine.uiState.value.sample.scheduleTodayAmount
        assertTrue("清除前实时页有排期今日已记", before > 0.0)

        val outcome = rig.engine.clearDays(setOf(dec8))

        assertTrue(outcome is DayClearOutcome.Cleared)
        assertEquals(1, rig.gateway.saves)
        val record = rig.gateway.stored.scheduleDays.first { it.dayKey == "2026-12-08" }
        assertTrue(record.voided)
        assertTrue(record.wires.isEmpty())
        assertEquals(0.0, rig.engine.uiState.value.sample.scheduleTodayAmount, 0.0)
        assertEquals(0L, rig.engine.uiState.value.sample.scheduleTodayElapsedMs)
    }

    @Test
    fun `引擎清除写盘失败返回失败且账本不变`() = runBlocking {
        val ledger = v4Ledger(
            settings = settings,
            schedule = fullDaySchedule,
            scheduleDays = listOf(v4DayRecord(dec7, listOf(v4Segment(v4Wall(dec7, 9), V4_HOUR_MS, hourly8, 1.0)))),
        )
        val rig = v4Rig(ledger, v4Wall(dec8, 10))
        rig.engine.initialize()
        rig.gateway.failNextSave()

        val outcome = rig.engine.clearDays(setOf(dec7))

        assertTrue(outcome is DayClearOutcome.Failed)
        assertTrue((outcome as DayClearOutcome.Failed).message.contains("清除失败"))
        assertEquals(ledger, rig.gateway.stored)
        assertEquals(1, rig.gateway.saves)
    }

    @Test
    fun `引擎未选择日期时不写盘`() = runBlocking {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 10))
        rig.engine.initialize()

        val outcome = rig.engine.clearDays(emptySet())

        assertTrue(outcome is DayClearOutcome.Failed)
        assertEquals(0, rig.gateway.saves)
    }

    @Test
    fun `今天已作废后再次结算或保存排期不会恢复金额`() = runBlocking {
        val voided = v4DayRecord(dec8, emptyList(), voided = true)
        val ledger = v4Ledger(settings = settings, schedule = fullDaySchedule, scheduleDays = listOf(voided))
        val gateway = V4Gateway(ledger)
        val actions = com.realtimesalary.ui.schedule.LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { v4Wall(dec8, 15) },
            todayProvider = { dec8 },
        )
        val draft = com.realtimesalary.ui.schedule.ScheduleDraft(
            windows = listOf(v4Win(10, 12)),
            enabledFromDayKey = dec1.toString(),
        )

        val result = actions.save(draft)

        assertTrue(result is com.realtimesalary.ui.schedule.ScheduleSaveResult.Saved)
        val record = gateway.stored.scheduleDays.first { it.dayKey == "2026-12-08" }
        assertTrue(record.voided)
        assertTrue(record.wires.isEmpty())
        assertEquals(10 * 60, gateway.stored.schedule.windows.single().startMinute)
    }
}
