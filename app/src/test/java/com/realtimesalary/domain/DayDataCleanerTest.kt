package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.EngineLedgerFixtures as F
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 清除指定日期的当天数据的纯函数测试，对应计划书第 16 节 2026-12-19 第 4 条。
 *
 * 覆盖排期日记录的作废与补结算不重建、实时会话的整条删除与跨午夜裁剪、仍在记录的日期拒绝清除。
 */
class DayDataCleanerTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec2 = F.day(2026, 12, 2)
    private val dec3 = F.day(2026, 12, 3)
    private val dec4 = F.day(2026, 12, 4)
    private val dec5 = F.day(2026, 12, 5)
    private val dec6 = F.day(2026, 12, 6)
    private val dec7 = F.day(2026, 12, 7)
    private val dec8 = F.day(2026, 12, 8)
    private val dec9 = F.day(2026, 12, 9)

    private fun cleared(ledger: Ledger, vararg days: LocalDate, today: LocalDate = dec8): Ledger =
        when (val result = DayDataCleaner.clearDays(ledger, days.toSet(), today, F.zone)) {
            is DayDataCleaner.Result.Cleared -> result.ledger
            is DayDataCleaner.Result.Blocked ->
                throw AssertionError("不应被拒绝，触发日期 ${result.blockedDayKeys}")
        }

    // ---------- 排期日记录 ----------

    @Test
    fun `排期计过费的日期保留 0 元记录并置作废标记`() {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8), F.dayRecord(dec6, 4), F.dayRecord(dec7, 8)),
        )

        val result = DayDataCleaner.clearDays(ledger, setOf(dec6), dec8, F.zone)
            as DayDataCleaner.Result.Cleared

        assertEquals(listOf("2026-12-06"), result.dayKeys)
        val records = result.ledger.scheduleDays
        assertEquals(3, records.size)
        val clearedRecord = records.first { it.dayKey == "2026-12-06" }
        assertTrue(clearedRecord.voided)
        assertTrue(clearedRecord.wires.isEmpty())
        assertEquals(F.dayRecord(dec5, 8), records.first { it.dayKey == "2026-12-05" })
        assertEquals(F.dayRecord(dec7, 8), records.first { it.dayKey == "2026-12-07" })
    }

    @Test
    fun `清除最后一日后补结算不会把它重建`() {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8), F.dayRecord(dec7, 8)),
        )

        val result = cleared(ledger, dec7)
        val (backfilled, settledDays) = ScheduleMaterializer.planBackfill(result, dec9, F.settings, F.zone)

        // 2026-12-20 起补结算从启用日逐日检查缺失日：1 至 4 日、6 日与 8 日没有记录，全部补齐；
        // 已清除的 7 日保持 0 元作废记录，补结算不会把它重建。
        assertEquals(listOf(dec1, dec2, dec3, dec4, dec6, dec8), settledDays)
        val record = backfilled.scheduleDays.first { it.dayKey == "2026-12-07" }
        assertTrue("补结算不得重建已清除的日期", record.voided && record.wires.isEmpty())
    }

    @Test
    fun `排期未启用或早于启用日时直接移除日记录`() {
        val disabled = F.ledger(scheduleDays = listOf(F.dayRecord(dec5, 8)))
        assertTrue(cleared(disabled, dec5).scheduleDays.isEmpty())

        val beforeEnabled = F.ledger(
            schedule = F.eightHourSchedule(dec7),
            scheduleDays = listOf(F.dayRecord(dec5, 8)),
        )
        assertTrue(cleared(beforeEnabled, dec5).scheduleDays.isEmpty())

        val today = cleared(F.ledger(schedule = F.eightHourSchedule(dec7)), dec8)
        val record = today.scheduleDays.single()
        assertTrue("启用之后的日期即使原本没有记录也写入作废记录", record.dayKey == "2026-12-08" && record.voided)
    }

    @Test
    fun `同时清除排期记录与实时会话后统计页该日为零`() {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8)),
            sessions = listOf(F.session("evening", F.wallMs(dec5, 20), F.hourMs(1))),
        )

        val result = cleared(ledger, dec5)

        val stats = StatsAggregator.aggregateWithSchedule(result, 2026, 12, F.zone)
        val day = stats.days.first { it.dayKey == "2026-12-05" }
        assertEquals(0L, day.amountCents)
        assertTrue(day.segments.isEmpty())
    }

    // ---------- 实时会话 ----------

    @Test
    fun `实时会话整条在所选日期内时删除，其他会话不变`() {
        val target = F.session("target", F.wallMs(dec5, 10), F.hourMs(2))
        val other = F.session("other", F.wallMs(dec6, 10), F.hourMs(2))

        val result = cleared(F.ledger(sessions = listOf(target, other)), dec5)

        assertEquals(listOf(other), result.sessions)
    }

    @Test
    fun `跨午夜会话只裁掉落在所选日期内的后半段`() {
        val start = F.wallMs(dec5, 22)
        val session = F.session("night", start, F.hourMs(4))

        val trimmed = cleared(F.ledger(sessions = listOf(session)), dec6).sessions.single()

        assertEquals("night", trimmed.id)
        assertEquals("2026-12-05", trimmed.dayKey)
        assertEquals(start, trimmed.startWallMs)
        assertEquals(F.wallMs(dec6, 0), trimmed.endWallMs)
        assertEquals(1, trimmed.segments.size)
        assertEquals(F.hourMs(2), trimmed.segments.single().durationMs)
    }

    @Test
    fun `跨午夜会话只裁掉落在所选日期内的前半段`() {
        val start = F.wallMs(dec5, 22)
        val session = F.session("night", start, F.hourMs(4))

        val trimmed = cleared(F.ledger(sessions = listOf(session)), dec5).sessions.single()

        assertEquals("night", trimmed.id)
        assertEquals("2026-12-06", trimmed.dayKey)
        assertEquals(F.wallMs(dec6, 0), trimmed.startWallMs)
        assertEquals(F.wallMs(dec6, 2), trimmed.endWallMs)
        assertEquals(F.hourMs(2), trimmed.segments.single().durationMs)
    }

    @Test
    fun `跨多日会话清除中间一天后拆成前后两条`() {
        val session = WorkSession(
            id = "long",
            dayKey = "2026-12-05",
            startWallMs = F.wallMs(dec5, 10),
            endWallMs = F.wallMs(dec7, 12),
            segments = listOf(
                Segment(F.wallMs(dec5, 10), F.hourMs(2), 50.0, 1.0),
                Segment(F.wallMs(dec6, 10), F.hourMs(2), 50.0, 1.5),
                Segment(F.wallMs(dec7, 10), F.hourMs(2), 50.0, 1.0),
            ),
        )

        val sessions = cleared(F.ledger(sessions = listOf(session)), dec6).sessions

        assertEquals(2, sessions.size)
        val head = sessions[0]
        val tail = sessions[1]
        assertEquals("long", head.id)
        assertEquals("2026-12-05", head.dayKey)
        assertEquals(F.wallMs(dec5, 12), head.endWallMs)
        assertEquals(listOf(Segment(F.wallMs(dec5, 10), F.hourMs(2), 50.0, 1.0)), head.segments)
        assertEquals("long#clear1", tail.id)
        assertEquals("2026-12-07", tail.dayKey)
        assertEquals(F.wallMs(dec7, 10), tail.startWallMs)
        assertEquals(F.wallMs(dec7, 12), tail.endWallMs)
        assertEquals(listOf(Segment(F.wallMs(dec7, 10), F.hourMs(2), 50.0, 1.0)), tail.segments)
    }

    @Test
    fun `零时长分段落在所选日期内时随会话一起丢弃`() {
        val session = WorkSession(
            id = "mark",
            dayKey = "2026-12-05",
            startWallMs = F.wallMs(dec5, 10),
            endWallMs = F.wallMs(dec5, 11),
            segments = listOf(
                Segment(F.wallMs(dec5, 10), F.hourMs(1), 50.0, 1.0),
                Segment(F.wallMs(dec5, 11), 0L, 50.0, 1.0),
            ),
        )

        assertTrue(cleared(F.ledger(sessions = listOf(session)), dec5).sessions.isEmpty())
        // 清除别的日期时会话原样保留。
        assertEquals(listOf(session), cleared(F.ledger(sessions = listOf(session)), dec6).sessions)
    }

    // ---------- 仍在记录的日期 ----------

    @Test
    fun `所选日期含仍在记录的日期时拒绝且账本原样返回`() {
        val open = F.session("open", F.wallMs(dec8, 9), F.hourMs(1)).copy(endWallMs = null)
        val ledger = F.ledger(sessions = listOf(open)).copy(activeSessionId = "open")

        val blocked = DayDataCleaner.clearDays(ledger, setOf(dec7, dec8), dec8, F.zone)

        assertTrue(blocked is DayDataCleaner.Result.Blocked)
        assertEquals(listOf("2026-12-08"), (blocked as DayDataCleaner.Result.Blocked).blockedDayKeys)
        assertSame(ledger, blocked.ledger)
    }

    @Test
    fun `跨午夜仍在计时的会话其开始之日也在记录范围内`() {
        val night = F.session("night", F.wallMs(dec7, 22), F.hourMs(1)).copy(endWallMs = null)
        val ledger = F.ledger(sessions = listOf(night)).copy(activeSessionId = "night")

        assertEquals(setOf(dec7, dec8), DayDataCleaner.recordingDays(ledger, dec8, F.zone))
        assertTrue(DayDataCleaner.clearDays(ledger, setOf(dec7), dec8, F.zone) is DayDataCleaner.Result.Blocked)

        // 不在记录范围内的过去日期照常清除，进行中的会话原样保留。
        val past = F.session("past", F.wallMs(dec5, 9), F.hourMs(1))
        val ok = DayDataCleaner.clearDays(
            ledger.copy(sessions = ledger.sessions + past),
            setOf(dec5),
            dec8,
            F.zone,
        ) as DayDataCleaner.Result.Cleared
        assertEquals(listOf(night), ok.ledger.sessions)
    }

    @Test
    fun `没有未结束会话时没有仍在记录的日期`() {
        val done = F.session("done", F.wallMs(dec5, 9), F.hourMs(1))
        assertTrue(DayDataCleaner.recordingDays(F.ledger(sessions = listOf(done)), dec8, F.zone).isEmpty())

        val open = F.session("open", F.wallMs(dec5, 9), F.hourMs(1)).copy(endWallMs = null)
        val ledger = F.ledger(sessions = listOf(open)).copy(activeSessionId = "open")
        assertEquals(setOf(dec5, dec6, dec7, dec8), DayDataCleaner.recordingDays(ledger, dec8, F.zone))
    }

    @Test
    fun `晚于今天的日期被忽略`() {
        val ledger = F.ledger()

        val result = DayDataCleaner.clearDays(ledger, setOf(dec9), dec8, F.zone) as DayDataCleaner.Result.Cleared

        assertEquals(emptyList<String>(), result.dayKeys)
        assertSame(ledger, result.ledger)
    }

    @Test
    fun `晚于今天的异常日记录可以直接清除`() {
        // 系统日期曾被改到未来时留下的日记录：没有数据的日子被忽略，有记录的可以直接清掉。
        val future = F.day(2026, 12, 20)
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8), F.dayRecord(future, 8)),
        )

        val result = DayDataCleaner.clearDays(ledger, setOf(future), dec8, F.zone)
            as DayDataCleaner.Result.Cleared

        assertEquals(listOf("2026-12-20"), result.dayKeys)
        assertEquals(listOf(F.dayRecord(dec5, 8)), result.ledger.scheduleDays)
    }
}
