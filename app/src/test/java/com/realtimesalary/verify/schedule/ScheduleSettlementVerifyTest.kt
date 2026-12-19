package com.realtimesalary.verify.schedule

import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.ui.schedule.LedgerScheduleActions
import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.ui.schedule.ScheduleSaveResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：日结算物化（排期计划书 5.2、设计文档 4.2 至 4.7）。
 *
 * 逐条覆盖：S-1 跨日结算并开启次日、幂等、增量不重复计费、S-2 与 S-3 的配置与薪资变更样例、
 * S-4 启动补结算、S-5 写盘失败不切换状态。
 */
class ScheduleSettlementVerifyTest {

    private val schedule15 = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-08")

    private fun amountOf(record: ScheduleDayRecord): Double =
        record.wires.sumOf { Ref.segmentAmount(it.durationMs, it.hourlyRate, it.multiplier) }

    // ---------- S-1 跨日 ----------

    @Test
    fun `S_1 日期递增时补结算前一日并保留已有日`() {
        val existing = ScheduleDayRecord(
            dayKey = "2026-12-10",
            wires = listOf(
                Segment(
                    startWallMs = wallOf(2026, 12, 10, 9, 0),
                    durationMs = 10_800_000L,
                    hourlyRate = Ref.standardHourlyRate,
                    multiplier = 1.0,
                ),
            ),
        )
        val ledger = verifyLedger(schedule = schedule15, scheduleDays = listOf(existing))

        val (settled, days) = ScheduleMaterializer.planBackfill(
            ledger = ledger,
            today = day(2026, 12, 12),
            settings = settings(),
            zoneId = VZONE,
        )

        // 2026-12-20 起补结算从启用日 12-08 逐日检查缺失日：12-08 与 12-09 没有记录也补齐，12-10 已有记录跳过，12-11 补齐。
        assertEquals(listOf(day(2026, 12, 8), day(2026, 12, 9), day(2026, 12, 11)), days)
        assertEquals(4, settled.scheduleDays.size)
        // 已有日原样保留，不被重算。
        assertEquals(existing, settled.scheduleDays.first { it.dayKey == "2026-12-10" })
        // 新结算日按整日 24:00 与配置算出：3 小时 1.0 与 5 小时 1.5。
        val newDay = settled.scheduleDays.first { it.dayKey == "2026-12-11" }
        assertEquals(664.5569620253165, amountOf(newDay), 0.0)
        assertFalse(newDay.voided)
    }

    @Test
    fun `S_1 墙钟跨过 23_59 时整日结算并开启次日`() {
        val ledger = verifyLedger(schedule = schedule15)
        val settled = ScheduleMaterializer.settleFullDay(
            ledger = ledger,
            day = day(2026, 12, 10),
            settings = settings(),
            zoneId = VZONE,
        )
        assertSame(ScheduleMaterializer.Status.SETTLED, settled.status)
        assertEquals("664.56", com.realtimesalary.core.MoneyFormat.format(settled.amount, 2))

        // 12-11 00:00:00.500 这一刻：今日换成 12-11，金额从 0 起算。
        val next = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 0, 0, 0, 500),
            schedule = schedule15,
            hourlyRate = Ref.hourlyRate(480),
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals("2026-12-11", next.dayKey)
        assertEquals(0.0, next.amount, 0.0)
        assertEquals(0L, next.elapsedWindowSeconds)
    }

    @Test
    fun `幂等 同一日三次结算只有一条记录且金额不累加`() {
        var ledger = verifyLedger(schedule = schedule15)
        repeat(3) {
            val result = ScheduleMaterializer.settleFullDay(
                ledger = ledger,
                day = day(2026, 12, 10),
                settings = settings(),
                zoneId = VZONE,
            )
            assertSame(ScheduleMaterializer.Status.SETTLED, result.status)
            assertEquals(664.5569620253165, result.amount, 0.0)
            ledger = result.ledger
            assertEquals(1, ledger.scheduleDays.size)
        }
    }

    @Test
    fun `增量结算只补修改时刻之后的部分不重复计费`() {
        val schedule = twoWindowSchedule(1.0, enabledFromDayKey = "2026-12-11")
        val ledger = verifyLedger(schedule = schedule)

        val morning = ScheduleMaterializer.settle(
            ledger = ledger,
            day = day(2026, 12, 11),
            settleToMs = wallOf(2026, 12, 11, 9, 45),
            settings = settings(),
            zoneId = VZONE,
        )
        assertSame(ScheduleMaterializer.Status.SETTLED, morning.status)
        assertEquals(47.46835443037975, morning.amount, 0.0)
        assertEquals(1, morning.ledger.scheduleDays.single().wires.size)

        val full = ScheduleMaterializer.settleFullDay(
            ledger = morning.ledger,
            day = day(2026, 12, 11),
            settings = settings(),
            zoneId = VZONE,
        )
        // 全天仍等于 D，说明 09:45 之前那 45 分钟没有被算第二遍。
        assertEquals(506.32911392405066, full.amount, 0.0)
        assertEquals(3, full.ledger.scheduleDays.single().wires.size)
        assertTrue("若重复计费会超过 D", full.amount < 506.4)
    }

    @Test
    fun `启用首日不计昨日跨午夜尾巴`() {
        val cross = scheduleOf(listOf(ScheduleWindow(1320, 120, 1.0)), enabledFromDayKey = "2026-12-10")
        val ledger = verifyLedger(schedule = cross)

        val firstDay = ScheduleMaterializer.settleFullDay(ledger, day(2026, 12, 10), settings(), VZONE)
        assertEquals(253.16455696202533, firstDay.amount, 0.0)

        val secondDay = ScheduleMaterializer.settleFullDay(firstDay.ledger, day(2026, 12, 11), settings(), VZONE)
        assertEquals(Ref.dailyWage, secondDay.amount, 0.0)
    }

    // ---------- S-2 与 S-3 变更样例 ----------

    @Test
    fun `S_2 样例一 先结算再写配置得 743_6708860759494`() {
        val old = WorkSchedule(
            windows = listOf(window(9, 0, 12, 0, 1.0), window(13, 0, 18, 0, 1.5)),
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
        val draft = ScheduleDraft(
            windows = listOf(window(10, 0, 12, 0, 1.0), window(13, 0, 19, 0, 1.5)),
            enabledFromDayKey = "2026-12-11",
        )

        val result = runBlocking { actions.save(draft) }
        assertSame(ScheduleSaveResult.Saved, result)

        val saved = gateway.currentLedger
        // 修改瞬间落定的 45 分钟分段，连 hourRate 快照一起锁定。
        val settledRecord = saved.scheduleDays.single()
        assertEquals("2026-12-11", settledRecord.dayKey)
        assertEquals(1, settledRecord.wires.size)
        val firstWire = settledRecord.wires.single()
        assertEquals(2_700_000L, firstWire.durationMs)
        assertEquals(63.29113924050633, firstWire.hourlyRate, 0.0)
        assertEquals(1.0, firstWire.multiplier, 0.0)
        assertEquals(47.46835443037975, amountOf(settledRecord), 0.0)

        // 新配置已写入账本。
        assertEquals(600, saved.schedule.windows[0].startMinute)
        assertEquals(1140, saved.schedule.windows[1].endMinute)

        // 同一日结算到 24:00，用新配置续算。
        val full = ScheduleMaterializer.settleFullDay(saved, day(2026, 12, 11), settings(), VZONE)
        assertEquals(743.6708860759494, full.amount, 0.0)
        // 若错误地从 00:00 按新配置整日重算，会得到 696.20，差额正是被丢掉的 47.47。
        assertFalse(
            "不得从 00:00 按新配置重算",
            kotlin.math.abs(full.amount - 696.20253164556959) < 1e-6,
        )
    }

    @Test
    fun `S_2 样例二 W 由 8 变 9 得 750_70323488045`() {
        val old = WorkSchedule(
            windows = listOf(window(9, 0, 12, 0, 1.0), window(13, 0, 18, 0, 1.5)),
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
        val draft = ScheduleDraft(
            windows = listOf(window(10, 0, 12, 0, 1.0), window(13, 0, 20, 0, 1.5)),
            enabledFromDayKey = "2026-12-11",
        )

        assertSame(ScheduleSaveResult.Saved, runBlocking { actions.save(draft) })
        val saved = gateway.currentLedger
        val rates = ScheduleCalculator.ratesOrNull(settings(), saved.schedule)!!
        assertEquals(540, rates.windowMinutes)
        assertEquals(56.258790436005626, rates.hourlyRate, 0.0)

        val full = ScheduleMaterializer.settleFullDay(saved, day(2026, 12, 11), settings(), VZONE)
        assertEquals(750.70323488045, full.amount, 1e-9)
        // 已结算的 45 分钟仍按旧 H_eff 63.29，不随 W 变化。
        assertEquals(47.46835443037975, full.ledger.scheduleDays.single().wires.first().let {
            Ref.segmentAmount(it.durationMs, it.hourlyRate, it.multiplier)
        }, 0.0)
        assertEquals(63.29113924050633, full.ledger.scheduleDays.single().wires.first().hourlyRate, 0.0)
    }

    @Test
    fun `S_3 样例三 薪资由 10000 变 12000 得 787_9746835443038`() {
        val schedule = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-11")
        val ledger = verifyLedger(schedule = schedule)
        val morning = ScheduleMaterializer.settle(
            ledger = ledger,
            day = day(2026, 12, 11),
            settleToMs = wallOf(2026, 12, 11, 9, 45),
            settings = settings(),
            zoneId = VZONE,
        )
        assertEquals(47.46835443037975, morning.amount, 0.0)

        val raised = settings(amount = 12_000.0)
        val newRate = ScheduleCalculator.ratesOrNull(raised, schedule)!!.hourlyRate
        assertEquals(75.9493670886076, newRate, 0.0)

        val full = ScheduleMaterializer.settleFullDay(morning.ledger, day(2026, 12, 11), raised, VZONE)
        assertEquals(787.9746835443038, full.amount, 1e-9)
        // 若整天按新薪资重算会得 797.47，本例凭差值判定修改时刻之前按旧口径。
        assertFalse(
            "不得整天按新薪资重算",
            kotlin.math.abs(full.amount - 797.467) < 0.01,
        )
        assertEquals("787.97", com.realtimesalary.core.MoneyFormat.format(full.amount, 2))
    }

    // ---------- S-4 与 S-5 ----------

    @Test
    fun `S_4 补结算缺几日补几日`() {
        val schedule = twoWindowSchedule(1.0, enabledFromDayKey = "2026-12-08")
        val ledger = verifyLedger(schedule = schedule)
        val (settled, days) = ScheduleMaterializer.planBackfill(
            ledger = ledger,
            today = day(2026, 12, 11),
            settings = settings(),
            zoneId = VZONE,
        )
        assertEquals(listOf(day(2026, 12, 8), day(2026, 12, 9), day(2026, 12, 10)), days)
        assertEquals(3, settled.scheduleDays.size)
        val total = settled.scheduleDays.sumOf { record -> amountOf(record) }
        // 设计文档 14 节第 23 行：补结算 3 日 1518.99。
        assertEquals(1518.99, com.realtimesalary.core.MoneyFormat.roundTo(total, 2), 0.0)
    }

    @Test
    fun `S_5 结算写盘失败返回 FAILED 且账本原样`() = runBlocking {
        val gateway = MemoryGateway(verifyLedger(schedule = schedule15), failNextSave = true)
        val result = ScheduleMaterializer.settleTodayAndSave(
            gateway = gateway,
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            settings = settings(),
            zoneId = VZONE,
        )
        assertSame(ScheduleMaterializer.Status.FAILED, result.status)
        assertFalse(result.settled)
        assertNotNull(result.message)
        assertEquals(0.0, result.amount, 0.0)
        assertTrue("失败时账本必须原样", result.ledger.scheduleDays.isEmpty())
        assertTrue("写盘失败不得落到存储", gateway.savedLedgers.isEmpty())
        assertTrue(gateway.currentLedger.scheduleDays.isEmpty())
    }

    @Test
    fun `S_5 保存配置写盘失败时不切换状态`() = runBlocking {
        val old = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-11")
        val gateway = MemoryGateway(verifyLedger(schedule = old), failNextSave = true)
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = VZONE,
            wallClock = { wallOf(2026, 12, 11, 9, 45) },
            todayProvider = { day(2026, 12, 11) },
        )
        val result = actions.save(
            ScheduleDraft(
                windows = listOf(window(10, 0, 12, 0, 1.0), window(13, 0, 19, 0, 1.5)),
                enabledFromDayKey = "2026-12-11",
            ),
        )
        assertTrue("写盘失败必须返回 Failed，实际 $result", result is ScheduleSaveResult.Failed)
        assertNotNull((result as ScheduleSaveResult.Failed).message)
        assertTrue(gateway.savedLedgers.isEmpty())
        // 配置与日记录都没有被改动。
        assertEquals(old, gateway.currentLedger.schedule)
        assertTrue(gateway.currentLedger.scheduleDays.isEmpty())
    }

    @Test
    fun `S_5 补结算中途写盘失败时停止并保留已成功部分`() = runBlocking {
        val schedule = twoWindowSchedule(1.0, enabledFromDayKey = "2026-12-08")
        val gateway = MemoryGateway(verifyLedger(schedule = schedule), failAfterSuccess = 1)
        val result = ScheduleMaterializer.backfillAndSave(
            gateway = gateway,
            today = day(2026, 12, 11),
            settings = settings(),
            zoneId = VZONE,
        )
        assertFalse(result.allSaved)
        assertEquals(listOf("2026-12-08"), result.settledDayKeys)
        assertEquals("2026-12-09", result.failedDayKey)
        assertNotNull(result.message)
        assertEquals(1, gateway.savedLedgers.size)
        assertEquals(1, gateway.currentLedger.scheduleDays.size)
    }

    @Test
    fun `未启用与早于启用日的结算一律跳过且不写记录`() {
        val disabled = ScheduleMaterializer.settleFullDay(
            ledger = verifyLedger(schedule = twoWindowSchedule(1.5, enabled = false)),
            day = day(2026, 12, 10),
            settings = settings(),
            zoneId = VZONE,
        )
        assertSame(ScheduleMaterializer.Status.SKIPPED_DISABLED, disabled.status)
        assertTrue(disabled.ledger.scheduleDays.isEmpty())

        val beforeEnabled = ScheduleMaterializer.settleFullDay(
            ledger = verifyLedger(schedule = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-11")),
            day = day(2026, 12, 10),
            settings = settings(),
            zoneId = VZONE,
        )
        assertSame(ScheduleMaterializer.Status.SKIPPED_BEFORE_ENABLED, beforeEnabled.status)
        assertTrue(beforeEnabled.ledger.scheduleDays.isEmpty())
        assertNull(beforeEnabled.message)
    }

    @Test
    fun `补结算终点为今日前一日不结算今日`() {
        val schedule = twoWindowSchedule(1.0, enabledFromDayKey = "2026-12-09")
        val ledger = verifyLedger(schedule = schedule)
        val (_, days) = ScheduleMaterializer.planBackfill(
            ledger = ledger,
            today = day(2026, 12, 11),
            settings = settings(),
            zoneId = VZONE,
        )
        assertEquals(listOf(day(2026, 12, 9), day(2026, 12, 10)), days)
        assertFalse(days.contains(day(2026, 12, 11)))
    }
}
