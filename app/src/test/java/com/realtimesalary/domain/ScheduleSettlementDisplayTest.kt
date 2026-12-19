package com.realtimesalary.domain

import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EngineLedgerFixtures as F
import com.realtimesalary.service.NotificationContent
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.schedule.LedgerScheduleActions
import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.ui.schedule.ScheduleSaveResult
import com.realtimesalary.ui.stats.StatsFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排期结算接线后的当日显示口径，逐位对照设计文档 4.5 节的三个样例。
 *
 * 样例里的设定：月薪 10000、月计薪天数 21.75、假期 2 天，日工资 D = 506.32911392405066；
 * 旧配置 09:00-12:00（1.0）与 13:00-18:00（1.5），W = 8，H_eff = 63.29113924050633；
 * 修改发生在 12 月 11 日 09:45，此时已结算 45 分钟，金额 47.46835443037975。
 *
 * 口径：修改时刻之前的部分按旧口径落定（已结算金额锁定），之后的部分按新口径实时计算。
 * 整日实时值会把边界之前的部分也按新口径重算，三个样例里它都是文档给出的错误值。
 */
class ScheduleSettlementDisplayTest {

    private val dec1 = F.day(2026, 12, 1)
    private val day = F.day(2026, 12, 11)
    private val changeMs = F.wallMs(day, 9, 45)

    /** 已结算的 45 分钟：0.75 × 63.29113924050633。 */
    private val settled = 47.46835443037975

    private fun window(startHour: Int, endHour: Int, multiplier: Double) =
        ScheduleWindow(startHour * 60, endHour * 60, multiplier)

    private val oldWindows = listOf(window(9, 12, 1.0), window(13, 18, 1.5))

    /** 账本里没有结算记录、薪资与配置都是样例的旧值。 */
    private fun freshGateway(): FakeLedgerGateway = FakeLedgerGateway(
        F.ledger(schedule = WorkSchedule(oldWindows, enabled = true, enabledFromDayKey = dec1.toString()))
            .let { it.copy(settings = it.settings.copy(holidayDays = 2)) },
    )

    /** 当日某时刻的显示金额，带上已结算部分，口径与排期首页逐秒读数一致。 */
    private fun displayAt(ledger: com.realtimesalary.data.Ledger, hour: Int, minute: Int = 0): Double {
        val records = ledger.scheduleDays
        val rates = ScheduleCalculator.rates(ledger.settings, ledger.schedule, day)
        return ScheduleHomeFormat.dayBilling(
            F.wallMs(day, hour, minute),
            ledger.schedule,
            rates.hourlyRate,
            day,
            false,
            true,
            F.zone,
            ScheduleMaterializer.settledUntilWallMs(records, day),
            ScheduleMaterializer.settledAmount(records, day),
        ).amount
    }

    // ---------- S-3 保存薪资：样例三 ----------

    @Test
    fun `样例三 改薪资后先用旧薪资结算再写入新设置`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        val raise = gateway.stored.settings.copy(amount = 12000.0)

        assertEquals(SaveOutcome(true), ScheduleMaterializer.saveSettingsAndSettle(gateway, raise, changeMs, F.zone))

        val after = gateway.stored
        assertEquals("新设置已写入", raise, after.settings)
        val record = after.scheduleDays.single()
        assertEquals("2026-12-11", record.dayKey)
        assertEquals("修改时刻之前的部分按旧时薪落定", 63.29113924050633, record.wires.single().hourlyRate, 0.0)
        assertEquals(2_700_000L, record.wires.single().durationMs)
        assertEquals(changeMs, ScheduleMaterializer.settledUntilWallMs(after.scheduleDays, day))
        assertEquals(settled, ScheduleMaterializer.settledAmount(after.scheduleDays, day), 1e-9)
    }

    @Test
    fun `样例三 当日显示金额等于已结算部分加边界之后的实时部分`() {
        val gateway = freshGateway()
        val after = kotlinx.coroutines.runBlocking {
            ScheduleMaterializer.saveSettingsAndSettle(
                gateway,
                gateway.stored.settings.copy(amount = 12000.0),
                changeMs,
                F.zone,
            )
            gateway.stored
        }

        // 修改时刻本身只剩已结算部分。
        assertEquals(settled, displayAt(after, 9, 45), 1e-9)
        // 12:00：47.46835443037975 + 2.25 × 75.9493670886076 = 218.35443037974685。
        assertEquals(settled + 170.8860759493671, displayAt(after, 12), 1e-9)
        // 18:00：再加 5 × 75.9493670886076 × 1.5，等于文档的当日合计 787.9746835443038。
        assertEquals(787.9746835443038, displayAt(after, 18), 1e-9)
    }

    @Test
    fun `样例三 整日实时值是文档给出的错误值，多出修改前那 45 分钟的差额`() {
        val gateway = freshGateway()
        val after = kotlinx.coroutines.runBlocking {
            ScheduleMaterializer.saveSettingsAndSettle(
                gateway,
                gateway.stored.settings.copy(amount = 12000.0),
                changeMs,
                F.zone,
            )
            gateway.stored
        }
        val rates = ScheduleCalculator.rates(after.settings, after.schedule, day)

        val wholeDayLive = ScheduleHomeFormat.dayBilling(
            F.wallMs(day, 18),
            after.schedule,
            rates.hourlyRate,
            day,
            false,
            true,
            F.zone,
        ).amount

        assertEquals("整天按新薪资重算会多出 9.50", 9.493670886075949, wholeDayLive - displayAt(after, 18), 1e-9)
    }

    // ---------- S-2 保存排期：样例一与样例二 ----------

    private suspend fun changeSchedule(gateway: FakeLedgerGateway, windows: List<ScheduleWindow>) {
        val actions = LedgerScheduleActions(
            gateway = gateway,
            zoneId = F.zone,
            wallClock = { changeMs },
            todayProvider = { day },
        )
        assertEquals(
            ScheduleSaveResult.Saved,
            actions.save(ScheduleDraft(windows = windows, enabledFromDayKey = dec1.toString())),
        )
    }

    @Test
    fun `样例一 改排期后当日显示金额等于已结算部分加新配置下的实时部分`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        changeSchedule(gateway, listOf(window(10, 12, 1.0), window(13, 19, 1.5)))

        assertEquals(settled, ScheduleMaterializer.settledAmount(gateway.stored.scheduleDays, day), 1e-9)
        // 12:00：47.46835443037975 + 2.0 × 63.29113924050633 = 174.05063291139241。
        assertEquals(settled + 126.58227848101266, displayAt(gateway.stored, 12), 1e-9)
        // 19:00：再加 6.0 × 63.29113924050633 × 1.5，等于文档的当日合计 743.6708860759494。
        assertEquals(743.6708860759494, displayAt(gateway.stored, 19), 1e-9)
    }

    @Test
    fun `样例二 改排期使 W 变化时边界之后按新的排期时薪计算`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        changeSchedule(gateway, listOf(window(10, 12, 1.0), window(13, 20, 1.5)))

        val rates = ScheduleCalculator.rates(gateway.stored.settings, gateway.stored.schedule, day)
        assertEquals(9.0, rates.windowHours, 0.0)
        assertEquals(56.258790436005626, rates.hourlyRate, 0.0)
        // 12:00：47.46835443037975 + 2.0 × 56.258790436005626 = 159.985935302391。
        assertEquals(settled + 112.51758087201125, displayAt(gateway.stored, 12), 1e-9)
        // 20:00：再加 7.0 × 56.258790436005626 × 1.5，等于文档的当日合计 750.70323488045。
        assertEquals(750.70323488045, displayAt(gateway.stored, 20), 1e-9)
    }

    // ---------- 边界与异常 ----------

    @Test
    fun `墙钟拨回边界之前时只显示已结算金额`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(amount = 12000.0),
            changeMs,
            F.zone,
        )

        assertEquals(settled, displayAt(gateway.stored, 9, 30), 1e-9)
    }

    @Test
    fun `没有已结算部分时显示口径不变`() {
        val ledger = F.ledger(schedule = WorkSchedule(oldWindows, enabled = true, enabledFromDayKey = dec1.toString()))
        val rates = ScheduleCalculator.rates(ledger.settings, ledger.schedule, day)
        val plain = ScheduleCalculator.dayBilling(F.wallMs(day, 12), ledger.schedule, rates.hourlyRate, F.zone, true)

        assertSame(plain, ScheduleCalculator.lockSettledPart(plain, null, 0.0))
        assertNull(ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day))
        assertEquals(0.0, ScheduleMaterializer.settledAmount(ledger.scheduleDays, day), 0.0)
        assertEquals(
            plain.amount,
            ScheduleHomeFormat.dayBilling(
                F.wallMs(day, 12),
                ledger.schedule,
                rates.hourlyRate,
                day,
                false,
                true,
                F.zone,
            ).amount,
            0.0,
        )
    }

    @Test
    fun `清除后的当日没有结算边界`() {
        val voided = com.realtimesalary.data.ScheduleDayRecord(
            dayKey = day.toString(),
            wires = emptyList(),
            voided = true,
        )

        assertNull(ScheduleMaterializer.settledUntilWallMs(listOf(voided), day))
        assertEquals(0.0, ScheduleMaterializer.settledAmount(listOf(voided), day), 0.0)
    }

    // ---------- S-3 的其余分支 ----------

    @Test
    fun `只改小数位或开关时不结算直接写入`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(decimals = 3, keepScreenOn = false),
            changeMs,
            F.zone,
        )

        assertEquals(SaveOutcome(true), outcome)
        assertEquals(3, gateway.stored.settings.decimals)
        assertTrue("不影响金额折算的设置不触发结算", gateway.stored.scheduleDays.isEmpty())
    }

    @Test
    fun `排期未启用时保存薪资只写设置`() = kotlinx.coroutines.runBlocking {
        val gateway = FakeLedgerGateway(F.ledger())

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(amount = 12000.0),
            changeMs,
            F.zone,
        )

        assertEquals(SaveOutcome(true), outcome)
        assertEquals(12000.0, gateway.stored.settings.amount, 0.0)
        assertTrue(gateway.stored.scheduleDays.isEmpty())
    }

    @Test
    fun `S-3 写盘失败时账本原样并返回原因`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        gateway.failSaves = true

        val outcome = ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(amount = 12000.0),
            changeMs,
            F.zone,
        )

        assertEquals(SaveOutcome(false, "磁盘写入失败"), outcome)
        assertEquals(10000.0, gateway.stored.settings.amount, 0.0)
        assertTrue(gateway.stored.scheduleDays.isEmpty())
    }

    // ---------- 统计页与通知同口径 ----------

    @Test
    fun `统计页今日实时金额与通知标题同首页一个口径`() = kotlinx.coroutines.runBlocking {
        val gateway = freshGateway()
        ScheduleMaterializer.saveSettingsAndSettle(
            gateway,
            gateway.stored.settings.copy(amount = 12000.0),
            changeMs,
            F.zone,
        )
        val ledger = gateway.stored
        val rates = ScheduleCalculator.rates(ledger.settings, ledger.schedule, day)
        val settledUntil = ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day)
        val settledAmount = ScheduleMaterializer.settledAmount(ledger.scheduleDays, day)
        val noon = F.wallMs(day, 12)

        val live = StatsFormat.liveScheduleAmount(
            noon,
            day,
            ledger.schedule,
            rates.hourlyRate,
            false,
            F.zone,
            settledUntil,
            settledAmount,
        )
        assertEquals(settled + 170.8860759493671, live!!, 1e-9)
        assertEquals("今日行 = 基准聚合 − 已落盘排期 + 实时", live, StatsFormat.todayDisplayAmount(settledAmount, settledAmount, live), 0.0)

        val fields = NotificationContent.scheduleFields(ledger, noon, F.zone)
        assertEquals("¥218.35", fields!!.todayAmountText)
    }

    @Test
    fun `影响金额折算的字段才需要先结算`() {
        val base = F.settings

        assertTrue(RateCalculator.affectsRates(base, base.copy(amount = 1.0)))
        assertTrue(RateCalculator.affectsRates(base, base.copy(mode = com.realtimesalary.data.PayMode.HOURLY)))
        assertTrue(RateCalculator.affectsRates(base, base.copy(holidayDays = 1)))
        assertTrue(!RateCalculator.affectsRates(base, base.copy(decimals = 3, keepScreenOn = false)))
        assertTrue(!RateCalculator.affectsRates(base, base.copy(backgroundNotification = false)))
    }
}
