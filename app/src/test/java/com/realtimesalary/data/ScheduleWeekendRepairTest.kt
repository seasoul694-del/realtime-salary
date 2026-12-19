package com.realtimesalary.data

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T2：账本修复对周末排期的处理测试。
 *
 * 覆盖扩大范围后要求的 6 条单测：
 * 1. weekendEnabled 为 true 且 weekendWindows 非空时，经过 repair 后两者都保留；
 * 2. 走 encode → decode 完整路径后两者都保留；
 * 3. 周末套段数大于 6 时截断到前 6 段，且警告文案含「周末排期配置」；
 * 4. 周末套两段重叠时保留开始早的段，警告文案含「周末排期配置」；
 * 5. weekendEnabled 为 false 且 weekendWindows 有内容时，repair 后行为与 v0.2.0 一致；
 * 6. 既有 ScheduleLedgerTest 的 37 例全部继续通过（由全量回归覆盖，本文件不重复）。
 *
 * 额外覆盖：周末套的其余非法数据逐条修复、两套各自修复互不影响、周末套修复幂等。
 */
class ScheduleWeekendRepairTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 12, 11)

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute = startMinute, endMinute = endMinute, multiplier = multiplier)

    private fun settings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun baseLedger(): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings(),
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
    )

    private fun ledgerWith(schedule: WorkSchedule): Ledger = baseLedger().copy(schedule = schedule)

    private fun cleanRepair(ledger: Ledger): LedgerCodec.DecodedLedger =
        LedgerCodec.repair(ledger, zone, today)

    private fun weekdayWindows(): List<ScheduleWindow> = listOf(window(540, 720), window(780, 1080))

    private fun weekendWindows(): List<ScheduleWindow> = listOf(window(600, 840))

    private fun sampleSchedule(
        weekendEnabled: Boolean = true,
        weekend: List<ScheduleWindow> = weekendWindows(),
    ): WorkSchedule = WorkSchedule(
        windows = weekdayWindows(),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
        weekendWindows = weekend,
        weekendEnabled = weekendEnabled,
    )

    // ---------- 用例 1：启用周末时 repair 后两字段保留 ----------

    @Test
    fun `周末启用且有段时经过 repair 后两字段都保留`() {
        val decoded = cleanRepair(ledgerWith(sampleSchedule()))

        val schedule = decoded.ledger.schedule
        assertTrue("weekendEnabled 应保留为 true", schedule.weekendEnabled)
        assertEquals("weekendWindows 应保留", weekendWindows(), schedule.weekendWindows)
        assertEquals("工作日套不受影响", weekdayWindows(), schedule.windows)
        assertTrue("合法配置不应产生警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    @Test
    fun `周末启用但周末套为空时 repair 后仍为空且开关保留`() {
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = emptyList())))

        val schedule = decoded.ledger.schedule
        assertTrue("weekendEnabled 应保留", schedule.weekendEnabled)
        assertTrue("weekendWindows 应保持为空", schedule.weekendWindows.isEmpty())
        assertTrue(decoded.warnings.isEmpty())
    }

    // ---------- 用例 2：完整路径 ----------

    @Test
    fun `周末字段经 encode 与 decode 完整路径后都保留`() {
        val original = sampleSchedule()
        val encoded = LedgerCodec.encode(ledgerWith(original))

        val decoded = LedgerCodec.decode(encoded, zone)

        val schedule = decoded.ledger.schedule
        assertEquals(original, schedule)
        assertTrue(schedule.weekendEnabled)
        assertEquals(weekendWindows(), schedule.weekendWindows)
        assertTrue("合法配置不应产生警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    @Test
    fun `周末字段经 decodeOrFallback 主账本路径后保留`() {
        val original = sampleSchedule()
        val loaded = LedgerCodec.decodeOrFallback(
            primaryText = LedgerCodec.encode(ledgerWith(original)),
            backupText = null,
            fallback = SalaryDefaults.ledger,
            zoneId = zone,
        )

        assertEquals(LedgerSource.PRIMARY, loaded.source)
        assertTrue(loaded.ledger.schedule.weekendEnabled)
        assertEquals(weekendWindows(), loaded.ledger.schedule.weekendWindows)
    }

    // ---------- 用例 3：周末套超过 6 段 ----------

    @Test
    fun `周末套段数大于 6 时截断到前 6 段且警告含周末排期配置`() {
        val eight = (0 until 8).map { window(it * 60, it * 60 + 60) }
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = eight)))

        val schedule = decoded.ledger.schedule
        assertEquals(6, schedule.weekendWindows.size)
        assertEquals(eight.take(6), schedule.weekendWindows)
        assertTrue(
            "警告应含「周末排期配置」：${decoded.warnings}",
            decoded.warnings.any { it.contains("周末排期配置") && it.contains("超过上限 6 段") },
        )
        // 工作日套不受牵连
        assertEquals(weekdayWindows(), schedule.windows)
        assertTrue(schedule.weekendEnabled)
    }

    // ---------- 用例 4：周末套重叠 ----------

    @Test
    fun `周末套两段重叠时保留开始早的段且警告含周末排期配置`() {
        val weekend = listOf(window(600, 840), window(780, 900))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        val schedule = decoded.ledger.schedule
        assertEquals(listOf(window(600, 840)), schedule.weekendWindows)
        assertTrue(
            "警告应含「周末排期配置」：${decoded.warnings}",
            decoded.warnings.any {
                it.contains("周末排期配置") && it.contains("时间重叠") && it.contains("第 2 段与第 1 段")
            },
        )
        assertEquals(weekdayWindows(), schedule.windows)
    }

    // ---------- 用例 5：weekendEnabled 为 false 时行为与 v0.2.0 一致 ----------

    @Test
    fun `weekendEnabled 为 false 且周末套有内容时 repair 后周末套保留但行为与 v0_2_0 一致`() {
        val schedule = sampleSchedule(weekendEnabled = false, weekend = weekendWindows())
        val decoded = cleanRepair(ledgerWith(schedule))

        val repaired = decoded.ledger.schedule
        assertFalse("开关应保持 false", repaired.weekendEnabled)
        assertEquals("周末套内容应保留，供用户下次打开开关时看到", weekendWindows(), repaired.weekendWindows)
        assertTrue("合法配置不应产生警告", decoded.warnings.isEmpty())

        // 行为与 v0.2.0 一致：周末与工作日用同一套时间段
        val saturday = LocalDate.of(2026, 12, 12)
        assertEquals(weekdayWindows(), ScheduleRules.windowsFor(repaired, saturday))
    }

    @Test
    fun `weekendEnabled 为 false 时周末套里的非法数据同样被修复`() {
        val schedule = sampleSchedule(
            weekendEnabled = false,
            weekend = listOf(window(600, 840), window(780, 900), window(540, 543)),
        )
        val decoded = cleanRepair(ledgerWith(schedule))

        val repaired = decoded.ledger.schedule
        assertFalse(repaired.weekendEnabled)
        // 重叠的第 2 段被丢弃，3 分钟的段被丢弃
        assertEquals(listOf(window(600, 840)), repaired.weekendWindows)
        assertTrue(decoded.warnings.any { it.contains("周末排期配置") && it.contains("时间重叠") })
        assertTrue(decoded.warnings.any { it.contains("周末排期配置") && it.contains("时长 3 分钟") })
    }

    // ---------- 周末套的其余逐条修复规则 ----------

    @Test
    fun `周末套上班时间越界时丢弃该段且警告含周末排期配置`() {
        val weekend = listOf(window(540, 720), window(1440, 1080))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        assertEquals(listOf(window(540, 720)), decoded.ledger.schedule.weekendWindows)
        assertTrue(
            decoded.warnings.any {
                it.contains("周末排期配置第 2 段") && it.contains("上班时间 1440 分钟不在 0 至 1439")
            },
        )
    }

    @Test
    fun `周末套时长不足 5 分钟时丢弃该段且警告含周末排期配置`() {
        val weekend = listOf(window(540, 543), window(780, 1080))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        assertEquals(listOf(window(780, 1080)), decoded.ledger.schedule.weekendWindows)
        assertTrue(
            decoded.warnings.any { it.contains("周末排期配置") && it.contains("时长 3 分钟") },
        )
    }

    @Test
    fun `周末套倍率非法时按 1_0 处理且段保留`() {
        val weekend = listOf(window(600, 840, 2.5))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        assertEquals(listOf(window(600, 840, 1.0)), decoded.ledger.schedule.weekendWindows)
        assertTrue(
            decoded.warnings.any { it.contains("周末排期配置") && it.contains("倍率 2.5") },
        )
    }

    @Test
    fun `周末套的下班时间越界时丢弃该段`() {
        val weekend = listOf(window(600, 1500))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        assertTrue(decoded.ledger.schedule.weekendWindows.isEmpty())
        assertTrue(
            decoded.warnings.any { it.contains("周末排期配置") && it.contains("下班时间 1500 分钟") },
        )
    }

    // ---------- 两套互不影响与幂等 ----------

    @Test
    fun `工作日套与周末套各自的非法数据互不影响`() {
        val schedule = WorkSchedule(
            windows = listOf(window(540, 543), window(780, 1080)),
            enabled = true,
            enabledFromDayKey = "2026-12-01",
            weekendWindows = listOf(window(600, 840), window(780, 900)),
            weekendEnabled = true,
        )
        val decoded = cleanRepair(ledgerWith(schedule))

        assertEquals("工作日套只保留合法段", listOf(window(780, 1080)), decoded.ledger.schedule.windows)
        assertEquals("周末套只保留开始早的段", listOf(window(600, 840)), decoded.ledger.schedule.weekendWindows)
        // 两套的警告各自带各自的段号与前缀
        assertTrue(decoded.warnings.any { it.contains("排期配置第 1 段") && it.contains("时长 3 分钟") })
        assertTrue(decoded.warnings.any { it.contains("周末排期配置第 2 段与第 1 段") })
        assertTrue("不应有工作日套的重叠警告", decoded.warnings.none { it.contains("排期配置第 1 段与") })
    }

    @Test
    fun `周末套的修复是幂等的`() {
        val dirty = ledgerWith(
            sampleSchedule(
                weekend = listOf(window(540, 543), window(720, 780, 9.0), window(740, 800, 1.0)),
            ),
        )

        val once = cleanRepair(dirty)
        val twice = LedgerCodec.repair(once.ledger, zone, today)

        assertEquals(once.ledger, twice.ledger)
        assertTrue("二次修复不应再产生警告：${twice.warnings}", twice.warnings.isEmpty())
    }

    @Test
    fun `修复后周末套的段顺序按原始顺序输出`() {
        // 周末套故意按上班时刻乱序，修复后应保持账本里的原始顺序
        val weekend = listOf(window(780, 900), window(540, 720))
        val decoded = cleanRepair(ledgerWith(sampleSchedule(weekend = weekend)))

        assertEquals(listOf(window(780, 900), window(540, 720)), decoded.ledger.schedule.weekendWindows)
    }

    @Test
    fun `旧账本没有周末字段时 repair 后仍为默认值`() {
        val legacy = baseLedger().copy(schedule = sampleSchedule(weekend = emptyList(), weekendEnabled = false))
        val decoded = cleanRepair(legacy)

        assertFalse(decoded.ledger.schedule.weekendEnabled)
        assertTrue(decoded.ledger.schedule.weekendWindows.isEmpty())
        assertEquals(weekdayWindows(), decoded.ledger.schedule.windows)
    }
}
