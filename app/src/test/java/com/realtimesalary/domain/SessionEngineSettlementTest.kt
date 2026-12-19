package com.realtimesalary.domain

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排期结算触发点的引擎级测试，对应设计文档 4.2 的 S-1（跨日）、S-4（启动补结算）、S-5（写盘失败），
 * 以及外部写账本的写锁 [SessionEngine.writeLedger]。
 */
class SessionEngineSettlementTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec2 = F.day(2026, 12, 2)
    private val dec3 = F.day(2026, 12, 3)
    private val dec4 = F.day(2026, 12, 4)
    private val dec5 = F.day(2026, 12, 5)
    private val dec7 = F.day(2026, 12, 7)
    private val dec8 = F.day(2026, 12, 8)
    private val dec9 = F.day(2026, 12, 9)

    private class Rig(val engine: SessionEngine, val gateway: LedgerGateway, val clock: FakeClock)

    private fun rig(ledger: Ledger, wallMs: Long = F.wallMs(dec8, 20)): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(wallMs, 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { "live" })
        return Rig(engine, gateway, clock)
    }

    /** 12 月 7 日已结算到 15:00 的记录：09:00-12:00 与 13:00-15:00 两段。 */
    private fun partialSeventh(): ScheduleDayRecord = ScheduleDayRecord(
        dayKey = dec7.toString(),
        wires = listOf(
            Segment(F.wallMs(dec7, 9), F.hourMs(3), 57.47, 1.0),
            Segment(F.wallMs(dec7, 13), F.hourMs(2), 57.47, 1.0),
        ),
    )

    /** 在第 [failOnSave] 次写盘时失败一次的网关，用来模拟补结算中途写盘失败。 */
    private class FlakyGateway(
        @Volatile var stored: Ledger,
        private val failOnSave: Int,
    ) : LedgerGateway {
        var saves: Int = 0

        override suspend fun loadLedger(): LedgerLoad = LedgerLoad(stored, LedgerSource.PRIMARY)

        override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
            saves += 1
            if (saves == failOnSave) return SaveOutcome(false, "磁盘写入失败")
            stored = ledger
            return SaveOutcome(true)
        }
    }

    // ---------- S-1 跨日 ----------

    @Test
    fun `跨日结算把前一日补成整日记录，已落盘的部分与进行中的会话都不动`() = runBlocking {
        // 1 至 6 日已有完整记录，7 日只结算到 15:00，今天 9 日零点刚过：只缺 8 日这一天。
        val earlierDays = (1..6).map { day -> F.dayRecord(F.day(2026, 12, day), 8) }
        val ledger = F.ledger(
            schedule = F.eightHourSchedule(dec1),
            scheduleDays = earlierDays + partialSeventh(),
        )
        val rig = rig(ledger)
        val gateway = rig.gateway as FakeLedgerGateway
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        // 实时会话跨过零点仍在计时。
        rig.clock.advance(F.hourMs(4) + 5_000L)

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-08"), result.settledDayKeys)
        assertNull(result.failedDayKey)
        val stored = gateway.stored
        assertEquals("7 日已有的分段原样保留", partialSeventh(), stored.scheduleDays.first { it.dayKey == "2026-12-07" })
        val eighth = stored.scheduleDays.first { it.dayKey == "2026-12-08" }
        assertEquals(F.hourMs(8), eighth.wires.sumOf { it.durationMs })
        assertNull("补结算不用于今日", stored.scheduleDays.firstOrNull { it.dayKey == "2026-12-09" })
        assertEquals("live", stored.activeSessionId)
        assertEquals(TimerState.RUNNING, rig.engine.uiState.value.timerState)
    }

    // ---------- S-4 启动补结算 ----------

    @Test
    fun `启动补结算从启用日补到昨日，逐日写盘`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)), F.wallMs(dec4, 8))
        val gateway = rig.gateway as FakeLedgerGateway

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), result.settledDayKeys)
        assertEquals(3, gateway.stored.scheduleDays.size)
        assertEquals(F.hourMs(8), gateway.stored.scheduleDays.first().wires.sumOf { it.durationMs })
        assertEquals("逐日写盘，三天三次", 3, gateway.savedSnapshots.size)
    }

    @Test
    fun `账本里有晚于今天的日记录时补结算照常进行`() = runBlocking {
        // 系统日期曾被改到未来时会留下这种记录；它不能把补结算的起点顶到未来。
        val bogus = ScheduleDayRecord(
            dayKey = F.day(2026, 12, 20).toString(),
            wires = listOf(Segment(F.wallMs(dec3, 9), F.hourMs(8), 57.47, 1.0)),
        )
        val rig = rig(
            F.ledger(schedule = F.eightHourSchedule(dec1), scheduleDays = listOf(bogus)),
            F.wallMs(dec4, 8),
        )

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), result.settledDayKeys)
    }

    @Test
    fun `补结算中途失败后先写了今日记录，中间缺失日仍会补齐`() = runBlocking {
        // 2026-12-20 修复的缺陷：补结算写盘失败留下空档，随后保存薪资写入了今日记录，
        // 旧实现只从最后一条记录的次日往后补，中间缺失日会被越过、永远不再回补。
        val gateway = FlakyGateway(F.ledger(schedule = F.eightHourSchedule(dec1)), failOnSave = 2)
        val clock = FakeClock(F.wallMs(dec4, 8), 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { "live" })
        engine.initialize()
        assertEquals("2026-12-02", engine.settleScheduleDays().failedDayKey)
        assertEquals(listOf("2026-12-01"), gateway.stored.scheduleDays.map { it.dayKey })

        // 用户当天先保存薪资：S-3 写入今日（12-04）的记录，跳过缺失的 12-02 与 12-03。
        val saved = ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(amount = 12000.0),
            F.wallMs(dec4, 10),
            F.zone,
        )
        assertEquals(true, saved.saved)
        assertEquals(listOf("2026-12-01", "2026-12-04"), gateway.stored.scheduleDays.map { it.dayKey })

        // 次日补结算：仍从启用日逐日检查，缺失的 12-02 与 12-03 被补齐，已有记录原样保留。
        clock.advance(F.hourMs(24))
        val result = engine.settleScheduleDays()

        assertEquals(listOf("2026-12-02", "2026-12-03"), result.settledDayKeys)
        assertNull(result.failedDayKey)
        assertEquals(
            listOf("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04"),
            gateway.stored.scheduleDays.map { it.dayKey },
        )
    }

    @Test
    fun `补结算从启用日逐日补齐所有缺失日，已有记录的日子跳过`() = runBlocking {
        val rig = rig(
            F.ledger(
                schedule = F.eightHourSchedule(dec1),
                scheduleDays = listOf(
                    ScheduleDayRecord(dayKey = dec1.toString(), wires = listOf(Segment(F.wallMs(dec1, 9), F.hourMs(8), 57.47, 1.0))),
                    ScheduleDayRecord(dayKey = dec2.toString(), voided = true),
                    ScheduleDayRecord(dayKey = dec4.toString(), wires = listOf(Segment(F.wallMs(dec4, 9), F.hourMs(8), 57.47, 1.0))),
                ),
            ),
            F.wallMs(dec5, 8),
        )
        val gateway = rig.gateway as FakeLedgerGateway

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-03"), result.settledDayKeys)
        assertNull(result.failedDayKey)
        assertEquals(4, gateway.stored.scheduleDays.size)
        assertEquals(
            listOf("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04"),
            gateway.stored.scheduleDays.map { it.dayKey },
        )
    }

    @Test
    fun `补结算从最后一条记录的次日开始，已清除的日期保持作废`() = runBlocking {
        val first = ScheduleDayRecord(
            dayKey = dec1.toString(),
            wires = listOf(Segment(F.wallMs(dec1, 9), F.hourMs(8), 57.47, 1.0)),
        )
        val voidedSecond = ScheduleDayRecord(dayKey = dec2.toString(), wires = emptyList(), voided = true)
        val rig = rig(
            F.ledger(schedule = F.eightHourSchedule(dec1), scheduleDays = listOf(first, voidedSecond)),
            F.wallMs(dec4, 8),
        )
        val gateway = rig.gateway as FakeLedgerGateway

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-03"), result.settledDayKeys)
        val records = gateway.stored.scheduleDays
        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), records.map { it.dayKey })
        assertEquals(first, records[0])
        assertTrue("已清除的日期保持 0 元作废记录", records[1].voided && records[1].wires.isEmpty())
        assertEquals(1, gateway.savedSnapshots.size)
    }

    @Test
    fun `没有缺失日期时不写盘`() = runBlocking {
        // 启用日 1 日到今天 8 日之前（7 日）每天都有记录，补结算无事可做。
        val everyDay = (1..7).map { day -> F.dayRecord(F.day(2026, 12, day), 8) }
        val ledger = F.ledger(schedule = F.eightHourSchedule(dec1), scheduleDays = everyDay)
        val rig = rig(ledger)
        val gateway = rig.gateway as FakeLedgerGateway

        val result = rig.engine.settleScheduleDays()

        assertTrue(result.settledDayKeys.isEmpty())
        assertNull(result.failedDayKey)
        assertTrue(gateway.savedSnapshots.isEmpty())
    }

    @Test
    fun `排期未启用时不写盘`() = runBlocking {
        val rig = rig(F.ledger())

        val result = rig.engine.settleScheduleDays()

        assertTrue(result.settledDayKeys.isEmpty())
        assertTrue((rig.gateway as FakeLedgerGateway).savedSnapshots.isEmpty())
    }

    // ---------- S-5 写盘失败 ----------

    @Test
    fun `补结算中途写盘失败时保留已写入部分并把原因送进提示区`() = runBlocking {
        val gateway = FlakyGateway(F.ledger(schedule = F.eightHourSchedule(dec1)), failOnSave = 2)
        val clock = FakeClock(F.wallMs(dec4, 8), 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { "live" })
        engine.initialize()

        val result = engine.settleScheduleDays()

        assertEquals(listOf("2026-12-01"), result.settledDayKeys)
        assertEquals("2026-12-02", result.failedDayKey)
        assertEquals(listOf("2026-12-01"), gateway.stored.scheduleDays.map { it.dayKey })
        assertEquals("排期结算失败：磁盘写入失败", engine.uiState.value.notice)
        assertEquals("排期结算失败：磁盘写入失败", engine.consumeNotice())
        assertNull(engine.uiState.value.notice)
    }

    @Test
    fun `失败后的下一次触发从断点继续`() = runBlocking {
        val gateway = FlakyGateway(F.ledger(schedule = F.eightHourSchedule(dec1)), failOnSave = 2)
        val clock = FakeClock(F.wallMs(dec4, 8), 5_000_000L)
        val engine = SessionEngine(gateway = gateway, timeSource = clock, zoneId = F.zone, idGenerator = { "live" })
        engine.initialize()
        assertEquals("2026-12-02", engine.settleScheduleDays().failedDayKey)

        val retried = engine.settleScheduleDays()

        assertEquals(listOf("2026-12-02", "2026-12-03"), retried.settledDayKeys)
        assertNull(retried.failedDayKey)
        assertEquals(3, gateway.stored.scheduleDays.size)
    }

    // ---------- 外部写账本的写锁 ----------

    @Test
    fun `外部写入走写锁后引擎视图立即同步`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        val newSettings = F.settings.copy(amount = 20000.0, decimals = 3)
        val newSchedule = WorkSchedule(
            windows = listOf(ScheduleWindow(540, 780, 1.0)),
            enabled = true,
            enabledFromDayKey = dec1.toString(),
        )

        val saved = rig.engine.writeLedger { gateway ->
            gateway.saveLedger(
                gateway.loadLedger().ledger.copy(settings = newSettings, schedule = newSchedule),
            ).saved
        }

        assertTrue(saved)
        assertEquals(newSettings, rig.engine.uiState.value.settings)
        assertEquals("每日工时跟随新排期", 4.0, rig.engine.uiState.value.dailyHours, 0.0)
        assertNull(rig.engine.uiState.value.notice)
    }

    @Test
    fun `计时中的外部写入与心跳互不覆盖`() = runBlocking {
        val rig = rig(F.ledger())
        val gateway = rig.gateway as FakeLedgerGateway
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        rig.engine.writeLedger { it.saveLedger(it.loadLedger().ledger.copy(homeMode = HomeMode.SCHEDULE)) }
        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        assertEquals(HomeMode.SCHEDULE, gateway.stored.homeMode)
        assertEquals(F.hourMs(1) + 30_000L, gateway.stored.sessions.single().segments.single().durationMs)
    }

    @Test
    fun `写锁内的写入失败时原样返回结果并保留提示通道`() = runBlocking {
        val rig = rig(F.ledger())
        val gateway = rig.gateway as FakeLedgerGateway
        gateway.failSaves = true

        val outcome = rig.engine.writeLedger { it.saveLedger(it.loadLedger().ledger.copy(homeMode = HomeMode.SCHEDULE)) }

        assertEquals(SaveOutcome(false, "磁盘写入失败"), outcome)
        assertEquals(HomeMode.REALTIME, gateway.stored.homeMode)
        rig.engine.postNotice("排期结算失败：磁盘写入失败")
        assertEquals("排期结算失败：磁盘写入失败", rig.engine.uiState.value.notice)
    }
}
