package com.realtimesalary.verify.schedule

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.schedule.LedgerScheduleActions
import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.ui.schedule.ScheduleSaveResult
import com.realtimesalary.ui.schedule.ScheduleVoidResult
import com.realtimesalary.ui.stats.StatsFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：今日作废（排期计划书 6.3.1、8.4，设计文档 9.1 至 9.6）。
 *
 * 逐条覆盖：作废后当日金额为 0、次日恢复、再次触发结算仍为 0、不动实时会话与其他日期、
 * 重复执行幂等。撤销入口的存在性由 [ScheduleUiConstraintVerifyTest] 做静态核对。
 */
class ScheduleVoidVerifyTest {

    private val schedule = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-10")

    private fun settledRecord(dayKey: String, amountMs: Long): ScheduleDayRecord = ScheduleDayRecord(
        dayKey = dayKey,
        wires = listOf(
            Segment(
                startWallMs = wallOf(2026, 12, 11, 9, 0),
                durationMs = amountMs,
                hourlyRate = 63.29113924050633,
                multiplier = 1.0,
            ),
        ),
    )

    private fun realtimeSession(): WorkSession = WorkSession(
        id = "sess-verify-1211",
        dayKey = "2026-12-11",
        startWallMs = wallOf(2026, 12, 11, 10, 0),
        endWallMs = wallOf(2026, 12, 11, 12, 0),
        segments = listOf(
            Segment(
                startWallMs = wallOf(2026, 12, 11, 10, 0),
                durationMs = 7_200_000L,
                hourlyRate = 63.29113924050633,
                multiplier = 1.0,
            ),
        ),
    )

    @Test
    fun `作废后当日金额为 0 且只留一条空记录`() {
        val ledger = verifyLedger(schedule = schedule)
        val voided = ScheduleMaterializer.voidDay(ledger, day(2026, 12, 11))
        val record = voided.scheduleDays.single()
        assertEquals("2026-12-11", record.dayKey)
        assertTrue(record.voided)
        assertTrue(record.wires.isEmpty())
        assertEquals(0.0, record.wires.sumOf { Ref.segmentAmount(it.durationMs, it.hourlyRate, it.multiplier) }, 0.0)

        // 首页读数直接归零，各段全部按未开始呈现。
        val billing = ScheduleHomeFormat.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            schedule = schedule,
            hourlyRate = Ref.hourlyRate(480),
            today = day(2026, 12, 11),
            voided = true,
            includePreviousDayTail = false,
            zoneId = VZONE,
        )
        assertEquals(0.0, billing.amount, 0.0)
        assertEquals(0L, billing.elapsedWindowSeconds)
        assertTrue(billing.slices.all { it.isPending })
        assertTrue(billing.slices.all { it.segment == null })
        // 进度条分母仍是 W × 3600，界面能画出空槽。
        assertEquals(28800L, billing.totalWindowSeconds)
    }

    @Test
    fun `作废不动实时会话与其他日期与配置`() {
        val yesterday = settledRecord("2026-12-10", 10_800_000L)
        val today = settledRecord("2026-12-11", 2_700_000L)
        val session = realtimeSession()
        val ledger = verifyLedger(
            schedule = schedule,
            scheduleDays = listOf(yesterday, today),
            sessions = listOf(session),
        )

        val voided = ScheduleMaterializer.voidDay(ledger, day(2026, 12, 11))

        assertEquals("记录条数不变，只把当日置为 0 元", 2, voided.scheduleDays.size)
        assertEquals("其他日期的记录逐字段不变", yesterday, voided.scheduleDays.first { it.dayKey == "2026-12-10" })
        assertEquals("实时会话不得改动", ledger.sessions, voided.sessions)
        assertEquals("排期配置不得改动", ledger.schedule, voided.schedule)
        assertEquals("薪资设置不得改动", ledger.settings, voided.settings)
        assertEquals("当前页不得改动", ledger.homeMode, voided.homeMode)
    }

    @Test
    fun `作废后再保存配置仍为 0`() = runBlocking {
        val voided = ScheduleMaterializer.voidDay(verifyLedger(schedule = schedule), day(2026, 12, 11))
        val gateway = MemoryGateway(voided)
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 13, 46) },
            todayProvider = { day(2026, 12, 11) },
        )
        val result = actions.save(
            ScheduleDraft(
                windows = listOf(window(9, 0, 12, 0, 1.0), window(13, 0, 18, 0, 1.5)),
                enabledFromDayKey = "2026-12-10",
            ),
        )
        assertSame(ScheduleSaveResult.Saved, result)
        val record = gateway.currentLedger.scheduleDays.single()
        assertTrue("保存配置不得把作废日重新算出金额", record.voided)
        assertTrue(record.wires.isEmpty())
    }

    @Test
    fun `作废后跨日整日结算仍为 0`() {
        val voided = ScheduleMaterializer.voidDay(verifyLedger(schedule = schedule), day(2026, 12, 11))
        val fullDay = ScheduleMaterializer.settleFullDay(voided, day(2026, 12, 11), settings(), VZONE)
        assertSame(ScheduleMaterializer.Status.SKIPPED_VOIDED, fullDay.status)
        assertEquals(0.0, fullDay.amount, 0.0)
        val record = fullDay.ledger.scheduleDays.single()
        assertTrue(record.voided)
        assertTrue(record.wires.isEmpty())
    }

    @Test
    fun `作废后补结算跳过该日`() {
        val voided = ScheduleMaterializer.voidDay(verifyLedger(schedule = schedule), day(2026, 12, 11))
        val (settled, days) = ScheduleMaterializer.planBackfill(voided, day(2026, 12, 12), settings(), VZONE)
        // 2026-12-20 起补结算从启用日 12-10 逐日检查缺失日：只补缺失的 10 日，作废的 11 日跳过不重建。
        assertEquals(listOf(day(2026, 12, 10)), days)
        assertEquals(2, settled.scheduleDays.size)
        val voidedRecord = settled.scheduleDays.first { it.dayKey == "2026-12-11" }
        assertTrue(voidedRecord.voided)
        assertEquals(0, voidedRecord.wires.size)
    }

    @Test
    fun `次日零点恢复正常计算`() {
        val voided = ScheduleMaterializer.voidDay(verifyLedger(schedule = schedule), day(2026, 12, 11))

        // 12-12 00:00 起算，12-12 是全新的一天，金额从 0 开始。
        val nextDayStart = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 12, 0, 0),
            schedule = schedule,
            hourlyRate = Ref.hourlyRate(480),
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals("2026-12-12", nextDayStart.dayKey)
        assertEquals(0.0, nextDayStart.amount, 0.0)

        // 12-12 09:30 按配置正常计费：半小时 1.0 倍。
        val at0930 = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 12, 9, 30),
            schedule = schedule,
            hourlyRate = Ref.hourlyRate(480),
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals(31.645569620253166, at0930.amount, 0.0)
        assertEquals("31.65", MoneyFormat.format(at0930.amount, 2))

        // 12-12 整日结算落一条正常记录，作废标记为 false，且 12-11 的 0 元记录仍在。
        val settled = ScheduleMaterializer.settleFullDay(voided, day(2026, 12, 12), settings(), VZONE)
        assertSame(ScheduleMaterializer.Status.SETTLED, settled.status)
        val newRecord = settled.ledger.scheduleDays.first { it.dayKey == "2026-12-12" }
        assertFalse(newRecord.voided)
        assertEquals(664.5569620253165, settled.amount, 0.0)
        val oldRecord = settled.ledger.scheduleDays.first { it.dayKey == "2026-12-11" }
        assertTrue(oldRecord.voided)
        assertTrue(oldRecord.wires.isEmpty())
    }

    @Test
    fun `重复作废幂等`() {
        val ledger = verifyLedger(schedule = schedule)
        val once = ScheduleMaterializer.voidDay(ledger, day(2026, 12, 11))
        val twice = ScheduleMaterializer.voidDay(once, day(2026, 12, 11))
        assertEquals(1, twice.scheduleDays.size)
        assertEquals(once.scheduleDays, twice.scheduleDays)
    }

    @Test
    fun `作废入口写盘成功与失败两条路径`() = runBlocking {
        val okGateway = MemoryGateway(verifyLedger(schedule = schedule))
        val okActions = LedgerScheduleActions(
            gateway = okGateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 13, 45) },
            todayProvider = { day(2026, 12, 11) },
        )
        assertSame(ScheduleVoidResult.Voided, okActions.voidToday())
        assertTrue(okGateway.currentLedger.scheduleDays.single().voided)

        val failGateway = MemoryGateway(verifyLedger(schedule = schedule), failNextSave = true)
        val failActions = LedgerScheduleActions(
            gateway = failGateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 13, 45) },
            todayProvider = { day(2026, 12, 11) },
        )
        assertTrue(failActions.voidToday() is ScheduleVoidResult.Failed)
        assertTrue("写盘失败时不得改变任何状态", failGateway.currentLedger.scheduleDays.isEmpty())
    }

    @Test
    fun `统计页作废后今日金额取实时会话部分`() {
        // 真实落盘形态：作废日的记录保留但 wires 为空。
        val voidedRecord = ScheduleDayRecord(dayKey = "2026-12-11", wires = emptyList(), voided = true)
        val realtime = realtimeSession()
        val ledger = verifyLedger(
            schedule = schedule,
            scheduleDays = listOf(voidedRecord),
            sessions = listOf(realtime),
        )
        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, VZONE)
        val today = stats.days.first { it.dayKey == "2026-12-11" }
        // 排期侧的 0 元记录不产生金额，只剩实时会话的 126.58227848101266，取整 126.58。
        assertEquals(126.58227848101266, today.amount, 0.0)
        assertEquals("126.58", MoneyFormat.format(today.roundedAmount, 2))
        assertEquals(12658L, today.amountCents)
        assertEquals(1, stats.attendanceDays)

        // 已落盘的排期金额为 0，统计页的实时排期读数同样必须是 0，而不是作废前的 261.08。
        val settled = StatsFormat.settledScheduleAmount(ledger.scheduleDays, day(2026, 12, 11))
        assertEquals(0.0, settled, 0.0)
        val live = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            today = day(2026, 12, 11),
            schedule = schedule,
            hourlyRate = Ref.hourlyRate(480),
            voided = true,
            zoneId = VZONE,
        )
        assertEquals(0.0, live!!, 0.0)
        assertEquals(
            "今日显示金额不得回填作废前的排期金额",
            126.58227848101266,
            StatsFormat.todayDisplayAmount(today.amount, settled, live),
            1e-9,
        )
    }

    @Test
    fun `作废记录即使残留分段也不进统计`() {
        // 防御性核对：若账本里出现「voided 但 wires 非空」的异常数据，聚合仍不得计入。
        val corrupt = ScheduleDayRecord(
            dayKey = "2026-12-11",
            wires = listOf(
                Segment(
                    startWallMs = wallOf(2026, 12, 11, 9, 0),
                    durationMs = 13_500_000L,
                    hourlyRate = 63.29113924050633,
                    multiplier = 1.0,
                ),
            ),
            voided = true,
        )
        val ledger = verifyLedger(
            schedule = schedule,
            scheduleDays = listOf(corrupt),
            sessions = listOf(realtimeSession()),
        )
        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, VZONE)
        val today = stats.days.first { it.dayKey == "2026-12-11" }
        assertEquals(126.58227848101266, today.amount, 0.0)
    }
}
