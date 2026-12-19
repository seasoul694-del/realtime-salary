package com.realtimesalary.verify.v4

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.domain.TimerState
import com.realtimesalary.service.NotificationContent
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.schedule.LedgerScheduleActions
import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.ui.schedule.ScheduleSaveResult
import com.realtimesalary.ui.stats.StatsFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收专项 4 与 5：排期结算触发点接线、设计文档 4.5 的当日显示口径。
 *
 * 覆盖 planBackfill/backfillAndSave 的三个边界与失败处理、saveSettingsAndSettle 的 S-3 行为、
 * SessionEngine.settleScheduleDays、LedgerScheduleActions.save 的 S-2 行为，以及首页、统计页、
 * 通知三处与材料化模块同口径（样例一、二、三）。
 */
class V4SettlementVerifyTest {

    private val dec1 = v4Day(2026, 12, 1)
    private val dec2 = v4Day(2026, 12, 2)
    private val dec3 = v4Day(2026, 12, 3)
    private val dec4 = v4Day(2026, 12, 4)
    private val dec5 = v4Day(2026, 12, 5)
    private val dec6 = v4Day(2026, 12, 6)
    private val dec8 = v4Day(2026, 12, 8)
    private val dec9 = v4Day(2026, 12, 9)
    private val day = v4Day(2026, 12, 11)
    private val changeMs = v4Wall(day, 9, 45)

    private val sampleSettings = v4Settings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
    )
    private val freshSettings = v4Settings(mode = PayMode.MONTHLY, amount = 10_000.0, dailyHours = 8.0)

    /** 设计文档 4.5 的旧配置：09:00-12:00(1.0) 与 13:00-18:00(1.5)。 */
    private val oldWindows = listOf(v4Win(9, 12, 1.0), v4Win(13, 18, 1.5))
    private val newWindows1 = listOf(v4Win(10, 12, 1.0), v4Win(13, 19, 1.5))
    private val newWindows2 = listOf(v4Win(10, 12, 1.0), v4Win(13, 20, 1.5))
    private val oldSchedule = v4Schedule(oldWindows, enabled = true, enabledFrom = dec1)

    private fun draftOf(windows: List<ScheduleWindow>): ScheduleDraft = ScheduleDraft(
        windows = windows,
        enabledFromDayKey = dec1.toString(),
    )

    private fun gatewayOf(
        settings: com.realtimesalary.data.SalarySettings = sampleSettings,
        schedule: WorkSchedule = oldSchedule,
        scheduleDays: List<com.realtimesalary.data.ScheduleDayRecord> = emptyList(),
    ): V4Gateway = V4Gateway(v4Ledger(settings = settings, schedule = schedule, scheduleDays = scheduleDays))

    // ---------- 设计文档 4.5 数值自检 ----------

    @Test
    fun `设计文档 4_5 三个样例的独立公式复算与文档表格一致`() {
        val d = V4Calc.dailyWage(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        assertEquals(506.32911392405066, d, 1e-12)
        val h8 = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        assertEquals(63.29113924050633, h8, 1e-12)
        val settled = V4Calc.segmentAmount(45 * 60_000L, h8, 1.0)
        assertEquals(47.46835443037975, settled, 1e-12)

        // 样例一
        val s1a = V4Calc.segmentAmount(2 * V4_HOUR_MS, h8, 1.0)
        val s1b = V4Calc.segmentAmount(6 * V4_HOUR_MS, h8, 1.5)
        assertEquals(126.58227848101266, s1a, 1e-12)
        assertEquals(569.620253164557, s1b, 1e-12)
        assertEquals(743.6708860759494, settled + s1a + s1b, 1e-11)
        assertEquals(696.2025316455697, s1a + s1b, 1e-11)

        // 样例二
        val h9 = V4Calc.scheduleHourlyRate(PayMode.MONTHLY, 10_000.0, 9.0, 21.75, 2)
        assertEquals(56.25879043600563, h9, 1e-12)
        val s2a = V4Calc.segmentAmount(2 * V4_HOUR_MS, h9, 1.0)
        val s2b = V4Calc.segmentAmount(7 * V4_HOUR_MS, h9, 1.5)
        assertEquals(112.51758087201125, s2a, 1e-12)
        assertEquals(590.717299578059, s2b, 1e-12)
        assertEquals(750.70323488045, settled + s2a + s2b, 1e-11)
        val s2DisplaySum = V4Calc.centsOf(settled) + V4Calc.centsOf(s2a) + V4Calc.centsOf(s2b)
        assertEquals(1L, s2DisplaySum - V4Calc.centsOf(settled + s2a + s2b))

        // 样例三
        val h12 = V4Calc.hourlyRate(PayMode.MONTHLY, 12_000.0, 8.0, 21.75, 2)
        assertEquals(75.9493670886076, h12, 1e-12)
        val s3a = V4Calc.segmentAmount(135 * 60_000L, h12, 1.0)
        val s3b = V4Calc.segmentAmount(5 * V4_HOUR_MS, h12, 1.5)
        assertEquals(170.8860759493671, s3a, 1e-12)
        assertEquals(569.620253164557, s3b, 1e-12)
        assertEquals(787.9746835443038, settled + s3a + s3b, 1e-11)
        val s3WholeDayNew = V4Calc.segmentAmount(3 * V4_HOUR_MS, h12, 1.0) +
            V4Calc.segmentAmount(5 * V4_HOUR_MS, h12, 1.5)
        assertEquals(797.4683544303798, s3WholeDayNew, 1e-11)
        assertEquals(740.5063291139241, s3a + s3b, 1e-11)
    }

    // ---------- planBackfill ----------

    @Test
    fun `planBackfill 从启用日补到昨日 每日整日结算`() {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val hourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0)
        val fullDay = V4Calc.segmentAmount(3 * V4_HOUR_MS, hourly, 1.0) +
            V4Calc.segmentAmount(5 * V4_HOUR_MS, hourly, 1.5)

        val (planned, days) = ScheduleMaterializer.planBackfill(ledger, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf(dec1, dec2, dec3), days)
        assertEquals(3, planned.scheduleDays.size)
        assertTrue(planned.scheduleDays.none { it.dayKey == dec4.toString() })
        for (record in planned.scheduleDays) {
            assertFalse(record.voided)
            assertEquals(2, record.wires.size)
            assertEquals(V4Calc.centsOf(fullDay), V4Calc.centsOf(
                record.wires.sumOf { V4Calc.segmentAmount(it.durationMs, it.hourlyRate, it.multiplier) },
            ))
            assertEquals(hourly, record.wires.first().hourlyRate, 1e-12)
        }
        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), planned.scheduleDays.map { it.dayKey })
    }

    @Test
    fun `planBackfill 从启用日起逐日补齐缺失日 已有记录跳过`() {
        val record2 = v4DayRecord(
            dec2,
            listOf(v4Segment(v4Wall(dec2, 9), V4_HOUR_MS, 57.0, 1.0)),
        )
        val ledger = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, true, dec1),
            scheduleDays = listOf(record2),
        )
        // 2026-12-20 起补结算从启用日逐日检查缺失日：12-01 没有记录也补齐，12-02 已有记录跳过，
        // 12-03 与 12-04 补齐。
        val (plannedAfterRecord, daysAfterRecord) =
            ScheduleMaterializer.planBackfill(ledger, dec5, freshSettings, V4_ZONE)
        assertEquals(listOf(dec1, dec3, dec4), daysAfterRecord)
        assertEquals(
            "已有记录原样保留、不重算",
            record2,
            plannedAfterRecord.scheduleDays.first { it.dayKey == "2026-12-02" },
        )

        val enabledLater = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, true, dec4),
            scheduleDays = listOf(record2),
        )
        val (plannedLater, daysAfterEnabled) =
            ScheduleMaterializer.planBackfill(enabledLater, dec5, freshSettings, V4_ZONE)
        assertEquals("从启用日 12-04 起检查，只有 12-04 缺失", listOf(dec4), daysAfterEnabled)
        assertEquals(
            "早于启用日的旧记录原样保留",
            record2,
            plannedLater.scheduleDays.first { it.dayKey == "2026-12-02" },
        )

        val noGap = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, enabled = true, enabledFrom = dec4),
        )
        val (sameLedger, emptyDays) = ScheduleMaterializer.planBackfill(noGap, dec4, freshSettings, V4_ZONE)
        assertEquals(emptyList<Any>(), emptyDays)
        assertSame(noGap, sameLedger)

        val disabled = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, enabled = false, enabledFrom = dec1),
        )
        assertEquals(emptyList<Any>(), ScheduleMaterializer.planBackfill(disabled, dec4, freshSettings, V4_ZONE).second)
    }

    @Test
    fun `补结算中途失败后先写入今日记录 次日仍补齐中间缺失日`() = runBlocking {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val rig = v4Rig(ledger, v4Wall(dec4, 8))
        rig.engine.initialize()
        rig.gateway.failOnSave = 2

        val first = rig.engine.settleScheduleDays()

        assertEquals("首次补结算在第 2 日写盘失败", "2026-12-02", first.failedDayKey)
        assertEquals(listOf("2026-12-01"), rig.gateway.stored.scheduleDays.map { it.dayKey })

        // 当日保存薪资（S-3）：只写今日 12-04 的部分记录，跳过缺失的 12-02 与 12-03。
        val saved = ScheduleMaterializer.saveSettingsAndSettle(
            rig.gateway,
            freshSettings.copy(amount = 12_000.0),
            v4Wall(dec4, 10),
            V4_ZONE,
        )
        assertTrue(saved.saved)
        val afterSave = rig.gateway.stored
        assertEquals(listOf("2026-12-01", "2026-12-04"), afterSave.scheduleDays.map { it.dayKey })
        val todayRecord = afterSave.scheduleDays.first { it.dayKey == "2026-12-04" }
        assertFalse(todayRecord.voided)
        assertEquals(1, todayRecord.wires.size)
        assertEquals(v4Wall(dec4, 9), todayRecord.wires.single().startWallMs)
        assertEquals(V4_HOUR_MS, todayRecord.wires.single().durationMs)

        // 次日启动补结算：仍从启用日逐日检查，缺失的 12-02 与 12-03 补齐；已有记录原样保留。
        rig.clock.advance(V4_DAY_MS)
        val second = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-02", "2026-12-03"), second.settledDayKeys)
        assertNull(second.failedDayKey)
        assertEquals(
            listOf("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04"),
            rig.gateway.stored.scheduleDays.map { it.dayKey },
        )
        assertEquals(
            "已有记录跳过、不重算",
            todayRecord,
            rig.gateway.stored.scheduleDays.first { it.dayKey == "2026-12-04" },
        )
        assertEquals(
            "已有记录跳过、不重算",
            afterSave.scheduleDays.first { it.dayKey == "2026-12-01" },
            rig.gateway.stored.scheduleDays.first { it.dayKey == "2026-12-01" },
        )
    }

    @Test
    fun `启用日为空串的异常旧账本沿用从最后记录次日补的旧口径`() {
        val record6 = v4DayRecord(dec6, listOf(v4Segment(v4Wall(dec6, 9), V4_HOUR_MS, 57.0, 1.0)))
        val legacy = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, enabled = true, enabledFrom = null),
            scheduleDays = listOf(record6),
        )

        val (planned, days) = ScheduleMaterializer.planBackfill(legacy, dec9, freshSettings, V4_ZONE)

        assertEquals("启用日为空时只从最后记录的次日补", listOf(v4Day(2026, 12, 7), dec8), days)
        assertEquals(listOf("2026-12-06", "2026-12-07", "2026-12-08"), planned.scheduleDays.map { it.dayKey })
        assertEquals(record6, planned.scheduleDays.first { it.dayKey == "2026-12-06" })

        val emptyLegacy = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, enabled = true, enabledFrom = null),
        )
        val (same, emptyDays) = ScheduleMaterializer.planBackfill(emptyLegacy, dec4, freshSettings, V4_ZONE)
        assertTrue("启用日为空且没有记录时不补", emptyDays.isEmpty())
        assertSame(emptyLegacy, same)
    }

    @Test
    fun `planBackfill 不被晚于今天的日记录卡住 并保留未来记录`() {
        val bogusFuture = v4DayRecord(
            v4Day(2026, 12, 20),
            listOf(v4Segment(v4Wall(2026, 12, 20, 9), 8 * V4_HOUR_MS, 50.0, 1.0)),
        )
        val ledger = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, true, dec1),
            scheduleDays = listOf(bogusFuture),
        )

        val (planned, days) = ScheduleMaterializer.planBackfill(ledger, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf(dec1, dec2, dec3), days)
        assertEquals(bogusFuture, planned.scheduleDays.first { it.dayKey == "2026-12-20" })
        assertEquals(4, planned.scheduleDays.size)
    }

    @Test
    fun `planBackfill 作废日保持零元 其余缺失日继续补结算`() {
        val voidedDec2 = v4DayRecord(dec2, emptyList(), voided = true)
        val recordDec1 = v4DayRecord(dec1, listOf(v4Segment(v4Wall(dec1, 9), V4_HOUR_MS, 57.0, 1.0)))
        val ledger = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, true, dec1),
            scheduleDays = listOf(recordDec1, voidedDec2),
        )

        val (planned, days) = ScheduleMaterializer.planBackfill(ledger, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf(dec3), days)
        val stillVoided = planned.scheduleDays.first { it.dayKey == "2026-12-02" }
        assertTrue(stillVoided.voided)
        assertTrue(stillVoided.wires.isEmpty())
        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), planned.scheduleDays.map { it.dayKey })
    }

    // ---------- backfillAndSave ----------

    @Test
    fun `backfillAndSave 逐日写盘并返回已结算日期`() = runBlocking {
        val gateway = gatewayOf(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))

        val result = ScheduleMaterializer.backfillAndSave(gateway, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), result.settledDayKeys)
        assertNull(result.failedDayKey)
        assertTrue(result.allSaved)
        assertEquals(3, gateway.saves)
        assertEquals(3, gateway.stored.scheduleDays.size)
        assertEquals(3, gateway.savedSnapshots.size)
        assertEquals(1, gateway.savedSnapshots[0].scheduleDays.size)
        assertEquals(2, gateway.savedSnapshots[1].scheduleDays.size)
        assertEquals(3, gateway.savedSnapshots[2].scheduleDays.size)
    }

    @Test
    fun `backfillAndSave 中途写盘失败即停并保留已写部分`() = runBlocking {
        val gateway = gatewayOf(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        gateway.failOnSave = 2

        val result = ScheduleMaterializer.backfillAndSave(gateway, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf("2026-12-01"), result.settledDayKeys)
        assertEquals("2026-12-02", result.failedDayKey)
        assertEquals("模拟写入失败", result.message)
        assertFalse(result.allSaved)
        assertEquals(2, gateway.saves)
        assertEquals(listOf("2026-12-01"), gateway.stored.scheduleDays.map { it.dayKey })
    }

    @Test
    fun `backfillAndSave 失败后的下一次触发从断点继续`() = runBlocking {
        val gateway = gatewayOf(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        gateway.failOnSave = 2
        ScheduleMaterializer.backfillAndSave(gateway, dec4, freshSettings, V4_ZONE)

        val second = ScheduleMaterializer.backfillAndSave(gateway, dec4, freshSettings, V4_ZONE)

        assertEquals(listOf("2026-12-02", "2026-12-03"), second.settledDayKeys)
        assertNull(second.failedDayKey)
        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), gateway.stored.scheduleDays.map { it.dayKey })
        assertEquals("共写盘 4 次：失败 1 次 + 成功 3 次", 4, gateway.saves)
    }

    @Test
    fun `backfillAndSave 没有缺失日或未启用时不写盘`() = runBlocking {
        val upToDate = gatewayOf(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec4))
        val first = ScheduleMaterializer.backfillAndSave(upToDate, dec4, freshSettings, V4_ZONE)
        assertTrue(first.settledDayKeys.isEmpty())
        assertNull(first.failedDayKey)
        assertEquals(0, upToDate.saves)

        val disabled = gatewayOf(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, enabled = false, enabledFrom = dec1),
        )
        val second = ScheduleMaterializer.backfillAndSave(disabled, dec4, freshSettings, V4_ZONE)
        assertTrue(second.settledDayKeys.isEmpty())
        assertEquals(0, disabled.saves)
    }

    // ---------- saveSettingsAndSettle（S-3） ----------

    @Test
    fun `S-3 样例三 先用旧薪资结算到修改时刻再写入新设置 只写盘一次`() = runBlocking {
        val gateway = gatewayOf()
        val raised = sampleSettings.copy(amount = 12_000.0)
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(gateway, raised, changeMs, V4_ZONE)

        assertEquals(SaveOutcome(true), outcome)
        assertEquals(1, gateway.saves)
        assertEquals(raised, gateway.stored.settings)
        val record = gateway.stored.scheduleDays.single()
        assertEquals("2026-12-11", record.dayKey)
        assertFalse(record.voided)
        val wire = record.wires.single()
        assertEquals(v4Wall(day, 9), wire.startWallMs)
        assertEquals(45 * 60_000L, wire.durationMs)
        assertEquals("修改时刻之前按旧时薪落定", oldHourly, wire.hourlyRate, 1e-12)
        assertEquals(1.0, wire.multiplier, 0.0)
        assertEquals(changeMs, ScheduleMaterializer.settledUntilWallMs(gateway.stored.scheduleDays, day))
        assertEquals(
            47.46835443037975,
            ScheduleMaterializer.settledAmount(gateway.stored.scheduleDays, day),
            1e-11,
        )
    }

    @Test
    fun `S-3 只改小数位或开关时不结算也不产生日记录`() = runBlocking {
        val variants = listOf(
            sampleSettings.copy(decimals = 3),
            sampleSettings.copy(keepScreenOn = true),
            sampleSettings.copy(backgroundNotification = false),
        )
        for (target in variants) {
            val gateway = gatewayOf()
            val outcome = ScheduleMaterializer.saveSettingsAndSettle(gateway, target, changeMs, V4_ZONE)

            assertEquals(SaveOutcome(true), outcome)
            assertEquals("只写一次设置", 1, gateway.saves)
            assertEquals(target, gateway.stored.settings)
            assertTrue("不影响金额折算的修改不得先结算", gateway.stored.scheduleDays.isEmpty())
            assertNull(ScheduleMaterializer.settledUntilWallMs(gateway.stored.scheduleDays, day))
        }
    }

    @Test
    fun `S-3 排期未启用时只写设置不创建日记录`() = runBlocking {
        val gateway = gatewayOf(
            settings = sampleSettings,
            schedule = v4Schedule(oldWindows, enabled = false, enabledFrom = dec1),
        )
        val raised = sampleSettings.copy(amount = 12_000.0)

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(gateway, raised, changeMs, V4_ZONE)

        assertEquals(SaveOutcome(true), outcome)
        assertEquals(1, gateway.saves)
        assertEquals(raised, gateway.stored.settings)
        assertTrue(gateway.stored.scheduleDays.isEmpty())
    }

    @Test
    fun `S-3 写盘失败时账本原样并返回失败原因`() = runBlocking {
        val original = v4Ledger(settings = sampleSettings, schedule = oldSchedule)
        val gateway = V4Gateway(original)
        gateway.failNextSave()
        val raised = sampleSettings.copy(amount = 12_000.0)

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(gateway, raised, changeMs, V4_ZONE)

        assertFalse(outcome.saved)
        assertEquals("模拟写入失败", outcome.message)
        assertEquals(1, gateway.saves)
        assertEquals(original, gateway.stored)
    }

    @Test
    fun `S-3 旧假期天数归零前先用旧设置结算`() = runBlocking {
        val gateway = gatewayOf()
        val clearedHoliday = sampleSettings.copy(holidayDays = 0)
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(gateway, clearedHoliday, changeMs, V4_ZONE)

        assertTrue(outcome.saved)
        assertEquals(clearedHoliday, gateway.stored.settings)
        val wire = gateway.stored.scheduleDays.single().wires.single()
        assertEquals("结算使用修改前的旧设置（x=2）", oldHourly, wire.hourlyRate, 1e-12)
    }

    // ---------- SessionEngine.settleScheduleDays ----------

    @Test
    fun `引擎 settleScheduleDays 补写到昨日且不动进行中会话`() = runBlocking {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val rig = v4Rig(ledger, v4Wall(dec4, 8))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(V4_HOUR_MS)

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-01", "2026-12-02", "2026-12-03"), result.settledDayKeys)
        assertNull(result.failedDayKey)
        assertEquals(TimerState.RUNNING, rig.engine.uiState.value.timerState)
        assertEquals("v4-session-1", rig.gateway.stored.activeSessionId)
        assertEquals(V4_HOUR_MS, rig.engine.uiState.value.sample.sessionElapsedMs)
        assertEquals(3, rig.gateway.stored.scheduleDays.size)
        assertTrue(rig.gateway.stored.scheduleDays.none { it.dayKey == "2026-12-04" })
    }

    @Test
    fun `引擎 settleScheduleDays 使用存储里的最新配置与首页模式`() = runBlocking {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val rig = v4Rig(ledger, v4Wall(dec4, 8))
        rig.engine.initialize()
        val updatedSchedule = v4Schedule(
            windows = listOf(v4Win(10, 12, 1.0)),
            enabled = true,
            enabledFrom = dec2,
        )
        rig.gateway.stored = rig.gateway.stored.copy(
            schedule = updatedSchedule,
            homeMode = com.realtimesalary.data.HomeMode.SCHEDULE,
        )

        val result = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-02", "2026-12-03"), result.settledDayKeys)
        assertEquals(com.realtimesalary.data.HomeMode.SCHEDULE, rig.gateway.stored.homeMode)
        assertEquals(updatedSchedule, rig.gateway.stored.schedule)
        val record = rig.gateway.stored.scheduleDays.first { it.dayKey == "2026-12-02" }
        assertEquals(2 * V4_HOUR_MS, record.wires.sumOf { it.durationMs })
    }

    @Test
    fun `引擎 settleScheduleDays 中途失败把原因送进提示区且保留已写部分`() = runBlocking {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val rig = v4Rig(ledger, v4Wall(dec4, 8))
        rig.engine.initialize()
        rig.gateway.consumeInitialSaves(failOn = 2)

        val first = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-01"), first.settledDayKeys)
        assertEquals("2026-12-02", first.failedDayKey)
        assertEquals(listOf("2026-12-01"), rig.gateway.stored.scheduleDays.map { it.dayKey })
        val notice = rig.engine.uiState.value.notice
        assertTrue("失败原因应进入首页提示区：$notice", notice != null && notice.contains("排期结算失败"))
        assertEquals("模拟写入失败", rig.gateway.failMessage)

        val second = rig.engine.settleScheduleDays()

        assertEquals(listOf("2026-12-02", "2026-12-03"), second.settledDayKeys)
        assertNull(second.failedDayKey)
        assertEquals(3, rig.gateway.stored.scheduleDays.size)
    }

    @Test
    fun `引擎 settleScheduleDays 无缺失日或排期未启用时不写盘`() = runBlocking {
        val disabled = v4Rig(
            v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, enabled = false, enabledFrom = dec1)),
            v4Wall(dec4, 8),
        )
        disabled.engine.initialize()
        val first = disabled.engine.settleScheduleDays()
        assertTrue(first.settledDayKeys.isEmpty())
        assertEquals(0, disabled.gateway.saves)

        val upToDate = v4Rig(
            v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, enabled = true, enabledFrom = dec4)),
            v4Wall(dec4, 8),
        )
        upToDate.engine.initialize()
        val second = upToDate.engine.settleScheduleDays()
        assertTrue(second.settledDayKeys.isEmpty())
        assertEquals(0, upToDate.gateway.saves)
    }

    // ---------- LedgerScheduleActions.save（S-2） ----------

    @Test
    fun `S-2 保存排期先按旧配置结算到修改时刻再写入新配置`() = runBlocking {
        val gateway = gatewayOf()
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { changeMs },
            todayProvider = { day },
        )

        val result = actions.save(draftOf(newWindows1))

        assertTrue(result is ScheduleSaveResult.Saved)
        assertEquals(1, gateway.saves)
        assertEquals(newWindows1, gateway.stored.schedule.windows)
        assertTrue(gateway.stored.schedule.enabled)
        assertEquals("2026-12-01", gateway.stored.schedule.enabledFromDayKey)
        val wire = gateway.stored.scheduleDays.single().wires.single()
        assertEquals(V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2), wire.hourlyRate, 1e-12)
        assertEquals(45 * 60_000L, wire.durationMs)
        assertEquals(v4Wall(day, 9), wire.startWallMs)
    }

    @Test
    fun `S-2 排期未启用时直接写入新配置并把首次启用日写为当日`() = runBlocking {
        val gateway = gatewayOf(
            settings = freshSettings,
            schedule = v4Schedule(emptyList(), enabled = false),
        )
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { changeMs },
            todayProvider = { day },
        )

        val result = actions.save(ScheduleDraft(windows = oldWindows))

        assertTrue(result is ScheduleSaveResult.Saved)
        assertEquals(1, gateway.saves)
        assertTrue(gateway.stored.schedule.enabled)
        assertEquals("2026-12-11", gateway.stored.schedule.enabledFromDayKey)
        assertTrue(gateway.stored.scheduleDays.isEmpty())
    }

    @Test
    fun `S-2 写盘失败返回失败且旧配置保持不变`() = runBlocking {
        val gateway = gatewayOf()
        gateway.failNextSave()
        val before = gateway.stored
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { changeMs },
            todayProvider = { day },
        )

        val result = actions.save(draftOf(newWindows1))

        assertTrue(result is ScheduleSaveResult.Failed)
        assertEquals(1, gateway.saves)
        assertEquals(before, gateway.stored)
    }

    // ---------- 设计文档 4.5 样例一、二、三：三处显示同口径 ----------

    private suspend fun afterSample1(): Ledger {
        val gateway = gatewayOf()
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { changeMs },
            todayProvider = { day },
        )
        assertTrue(actions.save(draftOf(newWindows1)) is ScheduleSaveResult.Saved)
        return gateway.stored
    }

    private suspend fun afterSample2(): Ledger {
        val gateway = gatewayOf()
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = V4_ZONE,
            wallClock = { changeMs },
            todayProvider = { day },
        )
        assertTrue(actions.save(draftOf(newWindows2)) is ScheduleSaveResult.Saved)
        return gateway.stored
    }

    private suspend fun afterSample3(): Ledger {
        val gateway = gatewayOf()
        val outcome = ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            sampleSettings.copy(amount = 12_000.0),
            changeMs,
            V4_ZONE,
        )
        assertTrue(outcome.saved)
        return gateway.stored
    }

    private fun scheduleHourly(ledger: Ledger, date: java.time.LocalDate = day): Double =
        ScheduleCalculator.ratesOrNull(ledger.settings, ledger.schedule, date)!!.hourlyRate

    private fun homeScheduleAmount(ledger: Ledger, nowWallMs: Long): Double {
        val voided = ScheduleHomeFormat.isVoided(ledger.scheduleDays, day)
        return ScheduleHomeFormat.dayBilling(
            nowWallMs = nowWallMs,
            schedule = ledger.schedule,
            hourlyRate = scheduleHourly(ledger),
            today = day,
            voided = voided,
            includePreviousDayTail = true,
            zoneId = V4_ZONE,
            settledUntilWallMs = ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day),
            settledAmount = ScheduleMaterializer.settledAmount(ledger.scheduleDays, day),
        ).amount
    }

    private fun statsScheduleAmount(ledger: Ledger, nowWallMs: Long): Double {
        val voided = ScheduleHomeFormat.isVoided(ledger.scheduleDays, day)
        return StatsFormat.liveScheduleAmount(
            nowWallMs = nowWallMs,
            today = day,
            schedule = ledger.schedule,
            hourlyRate = scheduleHourly(ledger),
            voided = voided,
            zoneId = V4_ZONE,
            settledUntilWallMs = ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day),
            settledAmount = ScheduleMaterializer.settledAmount(ledger.scheduleDays, day),
        )!!
    }

    private fun notificationScheduleText(ledger: Ledger, nowWallMs: Long): String =
        NotificationContent.scheduleFields(ledger, nowWallMs, V4_ZONE)!!.todayAmountText

    private fun assertThreeSurfacesEqual(ledger: Ledger, nowWallMs: Long, expected: Double, label: String) {
        val rate = scheduleHourly(ledger)
        val decimals = V4Calc.decimalsOf(rate)
        val home = homeScheduleAmount(ledger, nowWallMs)
        val stats = statsScheduleAmount(ledger, nowWallMs)
        val materializer = ScheduleMaterializer.todayDisplayBilling(ledger, nowWallMs, V4_ZONE)!!.amount
        val notice = notificationScheduleText(ledger, nowWallMs)
        val expectedText = "¥" + V4Calc.money(expected, decimals)

        assertEquals("$label 首页", expected, home, 1e-9)
        assertEquals("$label 统计页", expected, stats, 1e-9)
        assertEquals("$label 材料化今日读数", expected, materializer, 1e-9)
        assertEquals("$label 通知标题", expectedText, notice)
        val settled = ScheduleMaterializer.settledAmount(ledger.scheduleDays, day)
        assertEquals(
            "$label 统计页今日行替换后",
            expected,
            StatsFormat.todayDisplayAmount(
                settled, // 这些样例没有实时会话，聚合器今日金额就是已结算部分
                settled,
                stats,
            ),
            1e-9,
        )
    }

    @Test
    fun `样例一 改排期后首页 统计页 通知同口径`() = runBlocking {
        val after = afterSample1()
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        val settled = V4Calc.segmentAmount(45 * 60_000L, oldHourly, 1.0)
        val partA = V4Calc.segmentAmount(2 * V4_HOUR_MS, oldHourly, 1.0)
        val partB = V4Calc.segmentAmount(6 * V4_HOUR_MS, oldHourly, 1.5)

        assertThreeSurfacesEqual(after, changeMs, settled, "样例一 09:45")
        assertThreeSurfacesEqual(after, v4Wall(day, 12), settled + partA, "样例一 12:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 19), settled + partA + partB, "样例一 19:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 23, 59), settled + partA + partB, "样例一 23:59")

        // 若整天按新配置重算会得到 696.20，与实际差 47.47。
        val wrongWholeDay = partA + partB
        assertEquals("¥696.20", "¥" + V4Calc.money(wrongWholeDay, 2))
        assertEquals(47.46835443037975, (settled + partA + partB) - wrongWholeDay, 1e-11)
    }

    @Test
    fun `样例二 改排期使 W 变化后按新排期时薪计算边界之后部分`() = runBlocking {
        val after = afterSample2()
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        val newHourly = V4Calc.scheduleHourlyRate(PayMode.MONTHLY, 10_000.0, 9.0, 21.75, 2)
        assertEquals(56.25879043600563, newHourly, 1e-12)
        val settled = V4Calc.segmentAmount(45 * 60_000L, oldHourly, 1.0)
        val partA = V4Calc.segmentAmount(2 * V4_HOUR_MS, newHourly, 1.0)
        val partB = V4Calc.segmentAmount(7 * V4_HOUR_MS, newHourly, 1.5)

        assertThreeSurfacesEqual(after, changeMs, settled, "样例二 09:45")
        assertThreeSurfacesEqual(after, v4Wall(day, 12), settled + partA, "样例二 12:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 20), settled + partA + partB, "样例二 20:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 23, 59), settled + partA + partB, "样例二 23:59")

        // 文档：三段显示值 47.47 + 112.52 + 590.72 = 750.71，与合计显示 750.70 差 1 分。
        val total = settled + partA + partB
        assertEquals("¥750.70", "¥" + V4Calc.money(total, 2))
        val displaySumCents = V4Calc.centsOf(settled) + V4Calc.centsOf(partA) + V4Calc.centsOf(partB)
        assertEquals("¥750.71", "¥" + V4Calc.money(displaySumCents / 100.0, 2))
        assertEquals(1L, displaySumCents - V4Calc.centsOf(total))
    }

    @Test
    fun `样例三 改薪资后首页 统计页 通知同口径`() = runBlocking {
        val after = afterSample3()
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        val newHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 12_000.0, 8.0, 21.75, 2)
        val settled = V4Calc.segmentAmount(45 * 60_000L, oldHourly, 1.0)
        val partA = V4Calc.segmentAmount(135 * 60_000L, newHourly, 1.0)
        val partB = V4Calc.segmentAmount(5 * V4_HOUR_MS, newHourly, 1.5)

        assertThreeSurfacesEqual(after, changeMs, settled, "样例三 09:45")
        assertThreeSurfacesEqual(after, v4Wall(day, 12), settled + partA, "样例三 12:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 18), settled + partA + partB, "样例三 18:00")
        assertThreeSurfacesEqual(after, v4Wall(day, 23, 59), settled + partA + partB, "样例三 23:59")

        // 整天按新薪资重算会得 797.47，比正确值 787.97 多 9.50。
        val wrongWholeDay = V4Calc.segmentAmount(3 * V4_HOUR_MS, newHourly, 1.0) +
            V4Calc.segmentAmount(5 * V4_HOUR_MS, newHourly, 1.5)
        val correctTotal = settled + partA + partB
        assertEquals("¥797.47", "¥" + V4Calc.money(wrongWholeDay, 2))
        assertEquals("¥787.97", "¥" + V4Calc.money(correctTotal, 2))
        assertEquals(950L, V4Calc.centsOf(wrongWholeDay) - V4Calc.centsOf(correctTotal))
        assertEquals(9.49367088607599, wrongWholeDay - correctTotal, 1e-6)

        val displaySumCents = V4Calc.centsOf(settled) + V4Calc.centsOf(partA) + V4Calc.centsOf(partB)
        assertEquals("¥787.98", "¥" + V4Calc.money(displaySumCents / 100.0, 2))
        assertEquals(1L, displaySumCents - V4Calc.centsOf(settled + partA + partB))
    }

    @Test
    fun `样例三 墙钟拨回边界之前时只显示已结算金额`() = runBlocking {
        val after = afterSample3()
        val settled = V4Calc.segmentAmount(45 * 60_000L, V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2), 1.0)

        assertThreeSurfacesEqual(after, v4Wall(day, 9), settled, "09:00 早于边界")
        assertThreeSurfacesEqual(after, v4Wall(day, 9, 44), settled, "09:44 早于边界")
    }

    @Test
    fun `没有已结算记录时三处显示与整日实时值一致`() {
        val ledger = v4Ledger(settings = freshSettings, schedule = v4Schedule(oldWindows, true, dec1))
        val hourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0)
        val now = v4Wall(day, 14, 30)
        val expected = V4Calc.segmentAmount(3 * V4_HOUR_MS, hourly, 1.0) +
            V4Calc.segmentAmount(90 * 60_000L, hourly, 1.5)

        assertNull(ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day))
        assertEquals(expected, homeScheduleAmount(ledger, now), 1e-9)
        assertEquals(expected, statsScheduleAmount(ledger, now), 1e-9)
        assertEquals("¥" + V4Calc.money(expected, 2), notificationScheduleText(ledger, now))
        assertEquals(expected, ScheduleMaterializer.todayDisplayBilling(ledger, now, V4_ZONE)!!.amount, 1e-9)
        // 统计页的今日行：基准聚合今日为 0，替换后等于实时值。
        assertEquals(
            expected,
            StatsFormat.todayDisplayAmount(0.0, 0.0, statsScheduleAmount(ledger, now)),
            1e-9,
        )
        // 实时页的「排期今日已记」走同一个 todayDisplayBilling。
        assertEquals(expected, ScheduleMaterializer.todayDisplayBilling(ledger, now, V4_ZONE)!!.amount, 1e-9)
    }

    @Test
    fun `当天已作废时三处显示均为零`() {
        val voided = v4DayRecord(day, emptyList(), voided = true)
        val ledger = v4Ledger(
            settings = freshSettings,
            schedule = v4Schedule(oldWindows, true, dec1),
            scheduleDays = listOf(voided),
        )

        assertNull(ScheduleMaterializer.todayDisplayBilling(ledger, v4Wall(day, 14), V4_ZONE))
        assertEquals(0.0, homeScheduleAmount(ledger, v4Wall(day, 14)), 0.0)
        assertEquals(0.0, statsScheduleAmount(ledger, v4Wall(day, 14)), 0.0)
        assertEquals("¥0.00", notificationScheduleText(ledger, v4Wall(day, 14)))
    }

    @Test
    fun `统计页今日行在有实时会话与结算边界时按实时加锁定排期合计`() = runBlocking {
        val after = afterSample3()
        val manual = v4Session("manual", v4Wall(day, 8), 30 * 60_000L, hourlyRate = 100.0)
        val ledger = after.copy(sessions = after.sessions + manual)
        val now = v4Wall(day, 18)
        val oldHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 10_000.0, 8.0, 21.75, 2)
        val newHourly = V4Calc.hourlyRate(PayMode.MONTHLY, 12_000.0, 8.0, 21.75, 2)
        val settled = V4Calc.segmentAmount(45 * 60_000L, oldHourly, 1.0)
        val expectedSchedule = settled +
            V4Calc.segmentAmount(135 * 60_000L, newHourly, 1.0) +
            V4Calc.segmentAmount(5 * V4_HOUR_MS, newHourly, 1.5)
        val expectedManual = V4Calc.segmentAmount(30 * 60_000L, 100.0, 1.0)

        val aggregate = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, V4_ZONE)
        val baseToday = aggregate.days.first { it.dayKey == day.toString() }.amount
        val live = statsScheduleAmount(ledger, now)
        val displayed = StatsFormat.todayDisplayAmount(
            baseToday,
            ScheduleMaterializer.settledAmount(ledger.scheduleDays, day),
            live,
        )

        assertEquals(expectedSchedule, live, 1e-9)
        assertEquals(expectedManual + expectedSchedule, displayed, 1e-9)
        assertEquals(V4Calc.centsOf(expectedManual + expectedSchedule), StatsFormat.centsOf(displayed))
        assertEquals(expectedSchedule, homeScheduleAmount(ledger, now), 1e-9)
        assertEquals("¥" + V4Calc.money(expectedSchedule, 2), notificationScheduleText(ledger, now))
    }
}

/** 供引擎测试把「初始化本身可能产生的写盘」排除在失败计数之外。 */
private fun V4Gateway.consumeInitialSaves(failOn: Int) {
    failOnSave = saves + failOn
}
