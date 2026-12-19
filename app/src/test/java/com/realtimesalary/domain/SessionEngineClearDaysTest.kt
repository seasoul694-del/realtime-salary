package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎的清除指定日期操作，对应计划书第 16 节 2026-12-19 第 4 条里「计时中的处理」。
 *
 * 清除与开始、暂停、继续、结束共用同一把锁，写入以存储里的最新账本为底，
 * 因此计时中清除过去日期既不打断计时，也不会被随后的心跳写回覆盖。
 */
class SessionEngineClearDaysTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec5 = F.day(2026, 12, 5)
    private val dec7 = F.day(2026, 12, 7)
    private val dec8 = F.day(2026, 12, 8)

    private class Rig(val engine: SessionEngine, val gateway: FakeLedgerGateway, val clock: FakeClock)

    /** 夹具时刻是 12 月 8 日 10:00，引擎空闲。 */
    private fun rig(ledger: Ledger): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(F.wallMs(dec8, 10), 5_000_000L)
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = F.zone,
            idGenerator = { "live" },
        )
        return Rig(engine, gateway, clock)
    }

    @Test
    fun `计时中清除过去日期不影响当前计时且不会被心跳写回`() = runBlocking {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            sessions = listOf(F.session("old", F.wallMs(dec5, 9), F.hourMs(2))),
            scheduleDays = listOf(F.dayRecord(dec5, 8), F.dayRecord(dec7, 8)),
        )
        val rig = rig(ledger)
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        val before = rig.engine.uiState.value

        assertEquals(DayClearOutcome.Cleared(listOf("2026-12-05")), rig.engine.clearDays(setOf(dec5)))

        assertEquals(TimerState.RUNNING, rig.engine.uiState.value.timerState)
        assertEquals(before.sample.sessionAmount, rig.engine.uiState.value.sample.sessionAmount, 0.0)
        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        val stored = rig.gateway.stored
        assertTrue("所选日期的实时会话已删除", stored.sessions.none { it.id == "old" })
        val record = stored.scheduleDays.first { it.dayKey == "2026-12-05" }
        assertTrue("排期记录按今日作废处理", record.voided && record.wires.isEmpty())
        assertEquals(F.dayRecord(dec7, 8), stored.scheduleDays.first { it.dayKey == "2026-12-07" })
        assertEquals("live", stored.activeSessionId)
        assertEquals(F.hourMs(1) + 30_000L, stored.sessions.single().segments.single().durationMs)
    }

    @Test
    fun `所选日期含今天且正在计时时被拒绝且账本不变`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        val storedBefore = rig.gateway.stored

        val outcome = rig.engine.clearDays(setOf(dec8))

        assertEquals(DayClearOutcome.Failed("所选日期里有仍在记录的日期，请先结束计时"), outcome)
        assertEquals(storedBefore, rig.gateway.stored)
        assertEquals(TimerState.RUNNING, rig.engine.uiState.value.timerState)
    }

    @Test
    fun `空闲时清除今天成功并写入作废记录`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)))
        rig.engine.initialize()

        assertEquals(DayClearOutcome.Cleared(listOf("2026-12-08")), rig.engine.clearDays(setOf(dec8)))

        val record = rig.gateway.stored.scheduleDays.single()
        assertTrue(record.dayKey == "2026-12-08" && record.voided && record.wires.isEmpty())
    }

    @Test
    fun `清除后引擎的今日累计随之更新，再次开始也不会写回`() = runBlocking {
        val today = F.session("today", F.wallMs(dec8, 9), F.hourMs(1))
        val rig = rig(F.ledger(sessions = listOf(today)))
        rig.engine.initialize()
        assertEquals(50.0, rig.engine.uiState.value.sample.todayAmount, 0.0)

        assertEquals(DayClearOutcome.Cleared(listOf("2026-12-08")), rig.engine.clearDays(setOf(dec8)))

        assertEquals(0.0, rig.engine.uiState.value.sample.todayAmount, 0.0)
        assertEquals(OperationResult.Success, rig.engine.start())
        assertTrue("再次开始不得把已清除的会话写回", rig.gateway.stored.sessions.none { it.id == "today" })
        assertEquals("live", rig.gateway.stored.activeSessionId)
    }

    @Test
    fun `写盘失败时返回失败且账本不变`() = runBlocking {
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = listOf(F.dayRecord(dec5, 8)),
        )
        val rig = rig(ledger)
        rig.engine.initialize()
        rig.gateway.failSaves = true

        val outcome = rig.engine.clearDays(setOf(dec5))

        assertTrue(outcome is DayClearOutcome.Failed)
        assertEquals(ledger, rig.gateway.stored)
        assertTrue(rig.gateway.savedSnapshots.isEmpty())
    }

    @Test
    fun `未选择日期时不写盘`() = runBlocking {
        val ledger = F.ledger(schedule = F.eightHourSchedule(dec1))
        val rig = rig(ledger)
        rig.engine.initialize()

        assertTrue(rig.engine.clearDays(emptySet()) is DayClearOutcome.Failed)

        assertTrue(rig.gateway.savedSnapshots.isEmpty())
    }
}
