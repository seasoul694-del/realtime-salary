package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 实时页「排期今日已记」的引擎级测试，对应 2026-12-19 主人裁决：
 * 实时页用于补全临时工作，排期启用时状态里带上排期此刻的今日金额与已计时长，
 * 供今日进度与概览卡按「排期加手动」合计。
 */
class SessionEngineSchedulePartTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec8 = F.day(2026, 12, 8)

    /** 排期时薪：10000 ÷ 21.75 ÷ 8，工作日 09:00-12:00 与 13:00-18:00。 */
    private val hourly = (10000.0 / 21.75) / 8.0

    private class Rig(val engine: SessionEngine, val gateway: FakeLedgerGateway, val clock: FakeClock)

    private fun rig(ledger: Ledger, day: java.time.LocalDate = dec8, hour: Int, minute: Int = 0): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(F.wallMs(day, hour, minute), 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { "live" })
        return Rig(engine, gateway, clock)
    }

    @Test
    fun `排期启用时状态带排期今日已记的金额与时长，手动部分不受影响`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)), hour = 10, minute = 30)
        rig.engine.initialize()

        val sample = rig.engine.uiState.value.sample
        assertEquals(F.hourMs(1) + 30 * 60_000L, sample.scheduleTodayElapsedMs)
        assertEquals(hourly * 1.5, sample.scheduleTodayAmount, 1e-9)
        assertEquals(0L, sample.todayElapsedMs)
        assertEquals(0.0, sample.todayAmount, 0.0)
    }

    @Test
    fun `排期今日已记随时钟推进，不产生写盘`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)), hour = 10, minute = 30)
        rig.engine.initialize()
        assertEquals(F.hourMs(1) + 30 * 60_000L, rig.engine.uiState.value.sample.scheduleTodayElapsedMs)

        rig.clock.advance(F.hourMs(1))
        rig.engine.tick()

        assertEquals(F.hourMs(2) + 30 * 60_000L, rig.engine.uiState.value.sample.scheduleTodayElapsedMs)
        assertEquals(hourly * 2.5, rig.engine.uiState.value.sample.scheduleTodayAmount, 1e-9)
        assertEquals("没有手动计时时账本不变", 0, rig.gateway.savedSnapshots.size)
    }

    @Test
    fun `排期未启用或当天已清除时为 0`() = runBlocking {
        val disabled = rig(F.ledger(), hour = 10, minute = 30)
        disabled.engine.initialize()
        assertEquals(0L, disabled.engine.uiState.value.sample.scheduleTodayElapsedMs)
        assertEquals(0.0, disabled.engine.uiState.value.sample.scheduleTodayAmount, 0.0)

        val voided = ScheduleDayRecord(dayKey = dec8.toString(), wires = emptyList(), voided = true)
        val cleared = rig(
            F.ledger(schedule = F.eightHourSchedule(dec1), scheduleDays = listOf(voided)),
            hour = 10,
            minute = 30,
        )
        cleared.engine.initialize()
        assertEquals(0L, cleared.engine.uiState.value.sample.scheduleTodayElapsedMs)
        assertEquals(0.0, cleared.engine.uiState.value.sample.scheduleTodayAmount, 0.0)
    }

    @Test
    fun `当天有结算记录时已结算部分锁定，口径与排期首页一致`() = runBlocking {
        // 09:00-09:45 已按 50 元时薪结算落盘，之后按当前时薪实时计算。
        val settled = ScheduleDayRecord(
            dayKey = dec8.toString(),
            wires = listOf(Segment(F.wallMs(dec8, 9), 45 * 60_000L, 50.0, 1.0)),
        )
        val rig = rig(
            F.ledger(schedule = F.eightHourSchedule(dec1), scheduleDays = listOf(settled)),
            hour = 12,
        )
        rig.engine.initialize()

        val sample = rig.engine.uiState.value.sample
        val expected = ScheduleMaterializer.todayDisplayBilling(rig.gateway.stored, F.wallMs(dec8, 12), F.zone)!!
        assertEquals(expected.amount, sample.scheduleTodayAmount, 0.0)
        assertEquals(expected.elapsedWindowSeconds * 1_000L, sample.scheduleTodayElapsedMs)
        // 前 45 分钟锁定为 0.75 × 50 = 37.5，09:45 到 12:00 的 2.25 小时按当前时薪。
        assertEquals(37.5 + hourly * 2.25, sample.scheduleTodayAmount, 1e-9)
        assertEquals(F.hourMs(3), sample.scheduleTodayElapsedMs)
    }

    @Test
    fun `周末不工作的日子为 0`() = runBlocking {
        val saturday = F.day(2026, 12, 19)
        val schedule = WorkSchedule(
            windows = listOf(ScheduleWindow(540, 720, 1.0)),
            enabled = true,
            enabledFromDayKey = dec1.toString(),
            weekendWindows = emptyList(),
            weekendEnabled = true,
        )
        val rig = rig(F.ledger(schedule = schedule), day = saturday, hour = 10)

        rig.engine.initialize()

        assertEquals(0L, rig.engine.uiState.value.sample.scheduleTodayElapsedMs)
        assertEquals(0.0, rig.engine.uiState.value.sample.scheduleTodayAmount, 0.0)
    }
}
