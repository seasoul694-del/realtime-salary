package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import com.realtimesalary.ui.settings.CsvExport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 日结算物化、今日作废、统计合并与 CSV 的纯 JVM 测试，
 * 对应排期计划书 11.1 的 ST-08d、ST-11、ST-12、ST-15、ST-16
 * 与设计文档 4.2 至 4.7、8.1、9.2、9.3、13.1。
 *
 * 统一设定 M = 10000、p = 21.75、x = 2、h = 8，两段为 09:00-12:00（1.0）与 13:00-18:00（1.5），
 * 因此 D = 506.32911392405066、H_eff = 63.29113924050633，与设计文档第 2 节一致。
 */
class ScheduleMaterializerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun settings(amount: Double = 10_000.0): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = amount,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute, endMinute, multiplier)

    private fun schedule(
        windows: List<ScheduleWindow> = listOf(window(540, 720, 1.0), window(780, 1080, 1.5)),
        enabled: Boolean = true,
        enabledFrom: String = "2026-12-01",
    ): WorkSchedule = WorkSchedule(windows = windows, enabled = enabled, enabledFromDayKey = enabledFrom)

    private fun baseLedger(
        sched: WorkSchedule = schedule(),
        scheduleDays: List<ScheduleDayRecord> = emptyList(),
        sessions: List<WorkSession> = emptyList(),
    ): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings(),
        sessions = sessions,
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
        schedule = sched,
        scheduleDays = scheduleDays,
    )

    private fun atMs(hour: Int, minute: Int, day: Int = 11, second: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun day(dayOfMonth: Int): LocalDate = LocalDate.of(2026, 12, dayOfMonth)

    /** 记录写盘次数的内存网关，用于验证「写盘成功才切换状态」。 */
    private class FakeGateway(
        private var current: Ledger,
        var failSave: Boolean = false,
    ) : LedgerGateway {

        var saveCount: Int = 0
            private set

        override suspend fun loadLedger(): LedgerLoad = LedgerLoad(current, LedgerSource.PRIMARY)

        override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
            if (failSave) return SaveOutcome(false, "模拟写入失败")
            current = ledger
            saveCount += 1
            return SaveOutcome(true)
        }
    }

    // ---------- ST-11 结算幂等 ----------

    @Test
    fun `ST-11 同一日重复结算记录不重复且金额不变`() {
        val ledger = baseLedger()
        val endOfDay = atMs(0, 0, day = 12)

        val first = ScheduleMaterializer.settle(ledger, day(10), endOfDay, settings(), zone)
        val second = ScheduleMaterializer.settle(first.ledger, day(10), endOfDay, settings(), zone)
        val third = ScheduleMaterializer.settle(second.ledger, day(10), endOfDay, settings(), zone)

        assertEquals(1, first.ledger.scheduleDays.size)
        assertEquals(1, second.ledger.scheduleDays.size)
        assertEquals(1, third.ledger.scheduleDays.size)
        // 满额 3 小时 × 1.0 加 5 小时 × 1.5 = 664.5569620253165
        assertTrue(first.amount == 664.5569620253165)
        assertTrue(second.amount == 664.5569620253165)
        assertTrue(third.amount == 664.5569620253165)
        assertEquals(2, third.ledger.scheduleDays.single().wires.size)
        assertEquals(
            first.ledger.scheduleDays.single().wires,
            third.ledger.scheduleDays.single().wires,
        )
    }

    @Test
    fun `ST-11 结算写入的每条分段都是 Segment 形态且时薪为 H_eff`() {
        val result = ScheduleMaterializer.settle(
            baseLedger(),
            day(10),
            atMs(0, 0, day = 12),
            settings(),
            zone,
        )

        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(2, wires.size)
        assertTrue(wires[0].hourlyRate == 63.29113924050633)
        assertEquals(10_800_000L, wires[0].durationMs)
        assertEquals(1.0, wires[0].multiplier, 0.0)
        assertTrue(wires[1].hourlyRate == 63.29113924050633)
        assertEquals(18_000_000L, wires[1].durationMs)
        assertEquals(1.5, wires[1].multiplier, 0.0)
        // 复用既有公式后，各段之和等于结算出的当日金额。
        assertTrue(RateCalculator.sessionAmount(wires) == 664.5569620253165)
    }

    @Test
    fun `同日增量结算只补上次之后的部分不重复计费`() {
        val ledger = baseLedger()
        // 先结算到 10:00，第一段已过 1 小时。
        val first = ScheduleMaterializer.settle(ledger, day(10), atMs(10, 0, day = 10), settings(), zone)
        assertTrue(first.amount == 63.29113924050633)

        // 再结算到 13:45，应补 10:00 至 13:45 之间的部分：第 1 段剩 2 小时，第 2 段 45 分钟。
        val second = ScheduleMaterializer.settle(
            first.ledger,
            day(10),
            atMs(13, 45, day = 10),
            settings(),
            zone,
        )
        // 3 小时 × 1.0 加 0.75 小时 × 1.5 = 189.873417721519 + 71.20253164556962
        assertTrue(second.amount == 261.0759493670886)
        // 两次结算各自追加分段，不合并相邻段：第一次留下第 1 段 1 小时，第二次补第 1 段剩下 2 小时
        // 与第 2 段 45 分钟，共 3 条。不合并是有意的，每条分段的 hourlyRate 是它自己那个时刻的快照，
        // 改配置或改薪资后各段仍能按各自口径折算，见 ST-12。
        assertEquals(3, second.ledger.scheduleDays.single().wires.size)
        assertTrue(
            RateCalculator.sessionAmount(second.ledger.scheduleDays.single().wires)
                == 261.0759493670886,
        )
    }

    @Test
    fun `结算早于上次结算时刻时账本不变`() {
        val first = ScheduleMaterializer.settle(
            baseLedger(),
            day(10),
            atMs(13, 45, day = 10),
            settings(),
            zone,
        )
        val rewound = ScheduleMaterializer.settle(
            first.ledger,
            day(10),
            atMs(10, 0, day = 10),
            settings(),
            zone,
        )

        // 已落盘的分段原样保留，金额不回退，符合「已结算的历史日不受墙钟修改影响」。
        assertEquals(first.ledger.scheduleDays, rewound.ledger.scheduleDays)
        assertTrue(rewound.amount == 261.0759493670886)
    }

    // ---------- ST-12 配置与薪资变更结算 ----------

    @Test
    fun `ST-12 配置变更后修改时刻之前的记录不变`() {
        // 旧配置 09:00-12:00（1.0）与 13:00-18:00（1.5），09:45 修改为新配置。
        val oldSchedule = schedule()
        val ledger = baseLedger(sched = oldSchedule)
        val changeAt = atMs(9, 45, day = 11)

        // S-2：用旧设置与旧配置先结算到修改时刻，得 47.46835443037975。
        val settled = ScheduleMaterializer.settleToday(ledger, changeAt, settings(), zone)
        assertTrue(settled.amount == 47.46835443037975)
        val beforeChange = settled.ledger.scheduleDays.single().wires
        assertTrue(RateCalculator.sessionAmount(beforeChange) == 47.46835443037975)

        // 写入新配置 10:00-12:00（1.0）与 13:00-19:00（1.5），再结算到当日 24:00。
        val newSchedule = schedule(
            windows = listOf(window(600, 720, 1.0), window(780, 1140, 1.5)),
        )
        val afterConfig = settled.ledger.copy(schedule = newSchedule)
        val endOfDay = ScheduleMaterializer.settleFullDay(afterConfig, day(11), settings(), zone)

        // 三段未取整值之和 743.6708860759494，与设计文档 4.5 样例一逐位一致。
        assertTrue(endOfDay.amount == 743.6708860759494)
        // 修改时刻之前那一分段的时长与金额不因改配置而变化。
        assertTrue(RateCalculator.sessionAmount(beforeChange) == 47.46835443037975)
        assertTrue(endOfDay.ledger.scheduleDays.single().wires.size == 3)
    }

    @Test
    fun `ST-12 配置变更使 W 变化时旧部分仍用旧 H_eff`() {
        val ledger = baseLedger(sched = schedule())
        val settled = ScheduleMaterializer.settleToday(ledger, atMs(9, 45, day = 11), settings(), zone)

        // 新配置 W = 9 小时，H_eff = 56.258790436005626。
        val newSchedule = schedule(
            windows = listOf(window(600, 720, 1.0), window(780, 1200, 1.5)),
        )
        val afterConfig = settled.ledger.copy(schedule = newSchedule)
        val endOfDay = ScheduleMaterializer.settleFullDay(afterConfig, day(11), settings(), zone)

        // 750.70323488045，与设计文档 4.5 样例二逐位一致；若误按新 H_eff 重算会得 750.71 之外的值。
        assertTrue(endOfDay.amount == 750.70323488045)
        val wires = endOfDay.ledger.scheduleDays.single().wires
        // 第一段仍带旧 H_eff，后两段带新 H_eff。
        assertTrue(wires[0].hourlyRate == 63.29113924050633)
        assertTrue(wires[1].hourlyRate == 56.258790436005626)
        assertTrue(wires[2].hourlyRate == 56.258790436005626)
    }

    @Test
    fun `ST-12 薪资变更后修改时刻之前的部分仍用旧时薪`() {
        val ledger = baseLedger()
        val settled = ScheduleMaterializer.settleToday(ledger, atMs(9, 45, day = 11), settings(), zone)

        // S-3：把月薪改为 12000，再用新设置结算到当日 24:00。
        val afterRaise = settled.ledger.copy(settings = settings(amount = 12_000.0))
        val endOfDay = ScheduleMaterializer.settleFullDay(afterRaise, day(11), settings(12_000.0), zone)

        // 787.9746835443038，与设计文档 4.5 样例三逐位一致。
        assertTrue(endOfDay.amount == 787.9746835443038)
        val wires = endOfDay.ledger.scheduleDays.single().wires
        assertTrue("09:45 之前那段用旧时薪", wires[0].hourlyRate == 63.29113924050633)
        assertTrue("之后用新时薪 75.9493670886076", wires[1].hourlyRate == 75.9493670886076)
    }

    // ---------- ST-08d 今日作废 ----------

    @Test
    fun `ST-08d 作废后当日记录保留为零元且有 voided 标记`() {
        val settled = ScheduleMaterializer.settleToday(
            baseLedger(),
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )
        assertTrue(settled.amount == 261.0759493670886)

        val voided = ScheduleMaterializer.voidDay(settled.ledger, day(11))

        val record = voided.scheduleDays.single()
        assertEquals("2026-12-11", record.dayKey)
        assertTrue("作废标记必须置 true", record.voided)
        assertTrue("wires 必须清空", record.wires.isEmpty())
        assertEquals(0L, record.frozenUntilWallMs)
        // 记录仍在列表中，不是被移除。
        assertEquals(1, voided.scheduleDays.size)
    }

    @Test
    fun `ST-08d 作废后再次触发行配置变更结算，当日金额仍为 0`() {
        val settled = ScheduleMaterializer.settleToday(
            baseLedger(),
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )
        val voided = ScheduleMaterializer.voidDay(settled.ledger, day(11))

        // S-2：作废后再保存配置并结算到修改时刻。
        val newSchedule = schedule(windows = listOf(window(600, 720, 1.0), window(780, 1140, 1.5)))
        val afterConfig = voided.copy(schedule = newSchedule)
        val result = ScheduleMaterializer.settleToday(afterConfig, atMs(14, 0, day = 11), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_VOIDED, result.status)
        assertEquals(0.0, result.amount, 0.0)
        val record = result.ledger.scheduleDays.single()
        assertTrue("不得重建金额", record.wires.isEmpty())
        assertTrue("作废标记必须保持", record.voided)
    }

    @Test
    fun `ST-08d 作废后再次触发跨日整日结算，当日金额仍为 0`() {
        val settled = ScheduleMaterializer.settleToday(
            baseLedger(),
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )
        val voided = ScheduleMaterializer.voidDay(settled.ledger, day(11))

        // S-1：跨日时对 12-11 做整日结算。
        val result = ScheduleMaterializer.settleFullDay(voided, day(11), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_VOIDED, result.status)
        assertEquals(0.0, result.amount, 0.0)
        assertTrue(result.ledger.scheduleDays.single().wires.isEmpty())
        assertTrue(result.ledger.scheduleDays.single().voided)
    }

    @Test
    fun `ST-08d 作废后补结算跳过该日且不影响其他日`() {
        // 12-09 与 12-10 已结算，12-11 作废，12-12 是新的一天。
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-09"),
                ScheduleDayRecord("2026-12-10"),
                ScheduleDayRecord("2026-12-11", voided = true),
            ),
        )

        // 补结算到 12-12 的前一日，即补齐 12-09 至 12-11；其中 12-11 被跳过。
        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, day(12), settings(), zone)

        assertTrue("作废日不进补结算列表", days.none { it == day(11) })
        val voidedRecord = backfilled.scheduleDays.first { it.dayKey == "2026-12-11" }
        assertTrue(voidedRecord.voided)
        assertTrue("作废日的 wires 必须仍为空", voidedRecord.wires.isEmpty())
    }

    @Test
    fun `ST-08d 次日零点按配置恢复正常结算`() {
        val settled = ScheduleMaterializer.settleToday(
            baseLedger(),
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )
        val voided = ScheduleMaterializer.voidDay(settled.ledger, day(11))

        // 12-12 09:30 结算新的一天，作废只作用于 12-11。
        val nextDay = ScheduleMaterializer.settleToday(
            voided,
            atMs(9, 30, day = 12),
            settings(),
            zone,
        )

        assertEquals(ScheduleMaterializer.Status.SETTLED, nextDay.status)
        // 0.5 小时 × 63.29113924050633 = 31.645569620253166，与设计文档 9.4 表最后一行一致。
        assertTrue(nextDay.amount == 31.645569620253166)
        // 作废的 12-11 仍为 0，12-12 为 31.65。
        val voidedRecord = nextDay.ledger.scheduleDays.first { it.dayKey == "2026-12-11" }
        assertTrue(voidedRecord.voided)
        assertTrue(voidedRecord.wires.isEmpty())
        assertEquals(2, nextDay.ledger.scheduleDays.size)
    }

    @Test
    fun `今日作废幂等，重复执行不报错且只留一条记录`() {
        val first = ScheduleMaterializer.voidDay(baseLedger(), day(11))
        val second = ScheduleMaterializer.voidDay(first, day(11))

        assertEquals(1, second.scheduleDays.size)
        assertTrue(second.scheduleDays.single().voided)
        assertTrue(second.scheduleDays.single().wires.isEmpty())
    }

    @Test
    fun `今日作废不动实时会话与其他日期与配置`() {
        val session = WorkSession(
            id = "s1",
            dayKey = "2026-12-10",
            startWallMs = atMs(9, 0, day = 10),
            endWallMs = atMs(10, 0, day = 10),
            segments = listOf(Segment(atMs(9, 0, day = 10), 3_600_000L, 60.0, 1.0)),
        )
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = listOf(Segment(atMs(9, 0, day = 10), 10_800_000L, 63.29113924050633, 1.0))),
                ScheduleDayRecord("2026-12-11", wires = listOf(Segment(atMs(9, 0, day = 11), 10_800_000L, 63.29113924050633, 1.0))),
            ),
            sessions = listOf(session),
        )

        val voided = ScheduleMaterializer.voidDay(ledger, day(11))

        assertEquals(listOf(session), voided.sessions)
        assertEquals(ledger.schedule, voided.schedule)
        assertEquals(ledger.settings, voided.settings)
        // 12-10 不受影响。
        val other = voided.scheduleDays.first { it.dayKey == "2026-12-10" }
        assertFalse(other.voided)
        assertEquals(1, other.wires.size)
    }

    // ---------- ST-15 统计合并 ----------

    @Test
    fun `ST-15 实时会话与排期记录同日并存时月合计等于两者之和`() {
        // 12-08、12-09 排期满额，12-10 排期含倍率满额，12-11 排期 13:45 加实时 2 小时。
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-08", wires = fullDayWires(day = 8, rate)),
                ScheduleDayRecord("2026-12-09", wires = fullDayWires(day = 9, rate)),
                ScheduleDayRecord("2026-12-10", wires = fullDayWiresWithMultiplier(day = 10, rate)),
                ScheduleDayRecord(
                    "2026-12-11",
                    // 13:45 结算：第 1 段 3 小时满额，加第 2 段 45 分钟，
                    // 合计 189.873417721519 + 71.20253164556962 = 261.0759493670886，即设计文档 8.4 的 261.08。
                    wires = listOf(
                        Segment(atMs(9, 0, day = 11), 10_800_000L, rate, 1.0),
                        Segment(atMs(13, 0, day = 11), 2_700_000L, rate, 1.5),
                    ),
                ),
            ),
            sessions = listOf(
                WorkSession(
                    id = "realtime-1211",
                    dayKey = "2026-12-11",
                    startWallMs = atMs(15, 0, day = 11),
                    endWallMs = atMs(17, 0, day = 11),
                    segments = listOf(Segment(atMs(15, 0, day = 11), 7_200_000L, rate, 1.0)),
                ),
            ),
        )

        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, zone)

        // 506.33 + 506.33 + 664.56 + (261.08 + 126.58) = 2064.88，与设计文档第 14 节第 25 行一致。
        assertEquals(2064.88, stats.totalAmount, 0.0)
        // 出勤天数为 4，因为 12-11 合并后金额大于 0。
        assertEquals(4, stats.attendanceDays)
        // 12-11 同日两部分相加：排期 261.0759493670886 加实时 126.58227848101266 等于 387.65822784810126，
        // 按 R-2 取整到分得 387.66，与设计文档 8.4 表第 4 行一致。
        val day11 = stats.days.first { it.dayKey == "2026-12-11" }
        assertEquals(387.66, day11.roundedAmount, 0.0)
        // 最高单日仍是 12-10 的 664.56。
        assertEquals("2026-12-10", stats.highestDay?.dayKey)
    }

    @Test
    fun `ST-15 只有排期记录时月合计按 R-3 逐日取整后相加`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-08", wires = fullDayWires(day = 8, rate)),
                ScheduleDayRecord("2026-12-09", wires = fullDayWires(day = 9, rate)),
                ScheduleDayRecord("2026-12-10", wires = fullDayWiresWithMultiplier(day = 10, rate)),
            ),
        )

        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, zone)

        // 506.33 + 506.33 + 664.56 = 1677.22
        assertEquals(1677.22, stats.totalAmount, 0.0)
        assertEquals(3, stats.attendanceDays)
    }

    @Test
    fun `ST-15 作废日不进统计且不画出勤`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-08", wires = fullDayWires(day = 8, rate)),
                ScheduleDayRecord("2026-12-09", wires = fullDayWires(day = 9, rate)),
                ScheduleDayRecord("2026-12-10", wires = fullDayWiresWithMultiplier(day = 10, rate)),
                ScheduleDayRecord(
                    "2026-12-11",
                    wires = listOf(Segment(atMs(9, 0, day = 11), 10_800_000L, rate, 1.0)),
                ),
            ),
            sessions = listOf(
                WorkSession(
                    id = "realtime-1211",
                    dayKey = "2026-12-11",
                    startWallMs = atMs(15, 0, day = 11),
                    endWallMs = atMs(17, 0, day = 11),
                    segments = listOf(Segment(atMs(15, 0, day = 11), 7_200_000L, rate, 1.0)),
                ),
            ),
        )
        // 12-11 作废后只剩实时那 2 小时，即 126.58。
        val voided = ScheduleMaterializer.voidDay(ledger, day(11))

        val stats = StatsAggregator.aggregateWithSchedule(voided, 2026, 12, zone)

        // 1938.30 − 261.08 + 126.58 = 1803.80；作废清的是排期那一侧，实时那一侧保留。
        assertEquals(1803.80, stats.totalAmount, 0.0)
        assertEquals(4, stats.attendanceDays)
        val day11 = stats.days.first { it.dayKey == "2026-12-11" }
        assertEquals(126.58, day11.roundedAmount, 0.0)
    }

    @Test
    fun `ST-15 既有 aggregate 重载不受排期记录影响`() {
        val rate = 63.29113924050633
        val session = WorkSession(
            id = "s1",
            dayKey = "2026-12-10",
            startWallMs = atMs(9, 0, day = 10),
            endWallMs = atMs(10, 0, day = 10),
            segments = listOf(Segment(atMs(9, 0, day = 10), 3_600_000L, rate, 1.0)),
        )
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = fullDayWires(day = 10, rate)),
            ),
            sessions = listOf(session),
        )

        // await aggregate 只看 sessions，保持原有语义。
        val legacy = StatsAggregator.aggregate(ledger, 2026, 12, zone)
        val merged = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, zone)

        assertEquals(63.29, legacy.totalAmount, 0.0)
        assertEquals(1, legacy.attendanceDays)
        assertTrue("合并后必须更大", merged.totalAmount > legacy.totalAmount)
    }

    @Test
    fun `虚拟会话按 dayKey 展开且被作废的不产生会话`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = fullDayWires(day = 10, rate)),
                ScheduleDayRecord("2026-12-11", voided = true),
                ScheduleDayRecord("2026-12-12"),
            ),
        )

        val virtual = ScheduleMaterializer.virtualSessions(ledger)

        assertEquals(1, virtual.size)
        val only = virtual.single()
        assertTrue(only.id.startsWith(ScheduleMaterializer.VIRTUAL_SESSION_PREFIX))
        assertEquals("2026-12-10", only.dayKey)
        assertEquals(atMs(9, 0, day = 10), only.startWallMs)
        assertEquals(atMs(18, 0, day = 10), only.endWallMs)
        assertEquals(2, only.segments.size)
    }

    // ---------- ST-16 CSV ----------

    @Test
    fun `ST-16 排期记录按十列导出且不新增列`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = fullDayWiresWithMultiplier(day = 10, rate)),
            ),
        )

        val csv = CsvExport.buildLedgerCsv(ledger, zone, decimals = 2)
        val rows = csv.removePrefix(CsvExport.BOM).split(CsvExport.EOL).dropLastWhile { it.isEmpty() }

        // 表头仍是十列，列名与顺序不变。
        assertEquals(
            "日期,会话开始时间,会话结束时间,分段序号,分段开始时间,分段时长（分钟）,时薪,倍率,分段金额,会话金额",
            rows.first(),
        )
        assertEquals(10, CsvExport.LEDGER_HEADERS.size)
        val data = rows.drop(1)
        assertEquals(2, data.size)
        data.forEach { row -> assertEquals(10, row.split(",").size) }
        // 与设计文档 13.2 的样例行逐字一致。
        assertEquals("2026-12-10,09:00:00,18:00:00,1,09:00:00,180.00,63.29,1.0,189.87,664.56", data[0])
        assertEquals("2026-12-10,09:00:00,18:00:00,2,13:00:00,300.00,63.29,1.5,474.68,664.56", data[1])
    }

    @Test
    fun `ST-16 作废日期在 CSV 中不输出数据行`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = fullDayWires(day = 10, rate)),
                ScheduleDayRecord("2026-12-11", voided = true),
            ),
        )

        val csv = CsvExport.buildLedgerCsv(ledger, zone, decimals = 2)
        val rows = csv.removePrefix(CsvExport.BOM).split(CsvExport.EOL).dropLastWhile { it.isEmpty() }

        assertEquals(2, rows.drop(1).size)
        assertTrue("作废日不得出现在导出里", rows.none { it.startsWith("2026-12-11") })
    }

    @Test
    fun `ST-16 实时会话与排期记录同时导出且行序稳定`() {
        val rate = 63.29113924050633
        val ledger = baseLedger(
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-10", wires = fullDayWires(day = 10, rate)),
            ),
            sessions = listOf(
                WorkSession(
                    id = "s1",
                    dayKey = "2026-12-11",
                    startWallMs = atMs(15, 0, day = 11),
                    endWallMs = atMs(16, 0, day = 11),
                    segments = listOf(Segment(atMs(15, 0, day = 11), 3_600_000L, rate, 1.0)),
                ),
            ),
        )

        val csv = CsvExport.buildLedgerCsv(ledger, zone, decimals = 2)
        val rows = csv.removePrefix(CsvExport.BOM).split(CsvExport.EOL).dropLastWhile { it.isEmpty() }

        val data = rows.drop(1)
        assertEquals(3, data.size)
        // 实时会话在前，排期记录在后。
        assertTrue(data[0].startsWith("2026-12-11"))
        assertTrue(data[1].startsWith("2026-12-10"))
        assertTrue(data[2].startsWith("2026-12-10"))
    }

    // ---------- S-5 写盘失败不切换状态 ----------

    @Test
    fun `S-5 结算写盘失败时返回 FAILED 且账本原样`() = runBlocking {
        val ledger = baseLedger()
        val gateway = FakeGateway(ledger, failSave = true)

        val result = ScheduleMaterializer.settleTodayAndSave(
            gateway,
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )

        assertEquals(ScheduleMaterializer.Status.FAILED, result.status)
        assertFalse(result.settled)
        assertEquals("模拟写入失败", result.message)
        assertEquals("账本必须原样", ledger, result.ledger)
        assertTrue("不得有记录写入", result.ledger.scheduleDays.isEmpty())
        assertEquals(0, gateway.saveCount)
    }

    @Test
    fun `S-5 结算写盘成功时返回 SETTLED 且账本已更新`() = runBlocking {
        val gateway = FakeGateway(baseLedger())

        val result = ScheduleMaterializer.settleTodayAndSave(
            gateway,
            atMs(13, 45, day = 11),
            settings(),
            zone,
        )

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        assertEquals(1, gateway.saveCount)
        assertTrue(result.amount == 261.0759493670886)
        assertEquals(1, result.ledger.scheduleDays.size)
    }

    @Test
    fun `S-5 补结算中途写盘失败时停止并保留已成功部分`() = runBlocking {
        // 12-04 启用，今日 12-11，需补 12-04 至 12-10 共 7 天。
        val ledger = baseLedger(sched = schedule(enabledFrom = "2026-12-04"))
        val gateway = FakeGateway(ledger)

        // 第 3 次保存失败。
        var saves = 0
        val realGateway = object : LedgerGateway {
            var current = ledger
            val saved = mutableListOf<String>()
            override suspend fun loadLedger(): LedgerLoad = LedgerLoad(current, LedgerSource.PRIMARY)
            override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
                saves += 1
                if (saves == 3) return SaveOutcome(false, "第三次写入失败")
                current = ledger
                saved += ledger.scheduleDays.last().dayKey
                return SaveOutcome(true)
            }
        }

        val result = ScheduleMaterializer.backfillAndSave(realGateway, day(11), settings(), zone)

        assertFalse(result.allSaved)
        assertEquals("2026-12-06", result.failedDayKey)
        assertEquals(listOf("2026-12-04", "2026-12-05"), result.settledDayKeys)
        assertEquals("第三次写入失败", result.message)
        // 失败后不再继续补后面的日期。
        assertEquals(3, saves)
    }

    // ---------- 启用日与跳过条件 ----------

    @Test
    fun `排期未启用时结算跳过`() {
        val ledger = baseLedger(sched = schedule(enabled = false))

        val result = ScheduleMaterializer.settleToday(ledger, atMs(13, 45, day = 11), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_DISABLED, result.status)
        assertTrue(result.ledger.scheduleDays.isEmpty())
    }

    @Test
    fun `早于排期启用日的日期结算跳过`() {
        val ledger = baseLedger(sched = schedule(enabledFrom = "2026-12-05"))

        val result = ScheduleMaterializer.settleFullDay(ledger, day(4), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_BEFORE_ENABLED, result.status)
        assertTrue(result.ledger.scheduleDays.isEmpty())
    }

    @Test
    fun `没有工作段时结算跳过且不写记录`() {
        val ledger = baseLedger(sched = schedule(windows = emptyList()))

        val result = ScheduleMaterializer.settleToday(ledger, atMs(13, 45, day = 11), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SKIPPED_DISABLED, result.status)
        assertTrue(result.ledger.scheduleDays.isEmpty())
    }

    // ---------- S-4 补结算 ----------

    @Test
    fun `S-4 补结算缺失三日按配置结算合计 2500_01`() {
        // 启用日 12-08，账本里只有 12-09 一条记录，今日 12-12。
        // 2026-12-20 起补结算从启用日逐日检查缺失日：12-08、12-10、12-11 三天没有记录，全部补齐。
        val ledger = baseLedger(
            sched = schedule(enabledFrom = "2026-12-08"),
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-09", wires = fullDayWires(day = 9, 63.29113924050633)),
            ),
        )

        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, day(12), settings(), zone)

        assertEquals(listOf(day(8), day(10), day(11)), days)
        assertEquals(4, backfilled.scheduleDays.size)
        // 12-09 已有 506.33，补的 12-08、12-10 与 12-11 各按配置满额结算；配置第二段为 1.5 倍，
        // 因此三日各 664.56，逐日取整后相加 664.56 × 3 + 506.33 = 2500.01。
        val total = StatsAggregator.aggregateWithSchedule(backfilled, 2026, 12, zone).totalAmount
        assertEquals(2500.01, total, 0.0)
    }

    @Test
    fun `S-4 全 1_0 倍配置补结算三日得 1518_99`() {
        // 与上一条同一场景，但两段都用 1.0 倍，使每日金额等于 D，对应设计文档 4.6 的样例表。
        val flatSchedule = schedule(
            windows = listOf(window(540, 720, 1.0), window(780, 1080, 1.0)),
            enabledFrom = "2026-12-08",
        )
        val ledger = baseLedger(
            sched = flatSchedule,
            scheduleDays = listOf(ScheduleDayRecord("2026-12-09")),
        )

        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, day(12), settings(), zone)

        // 12-08、12-10、12-11 没有记录，按每日 506.33 各补一天。
        assertEquals(listOf(day(8), day(10), day(11)), days)
        // 12-09 是一条空记录，金额为 0。
        val totals = backfilled.scheduleDays.associate { record ->
            record.dayKey to RateCalculator.sessionAmount(record.wires)
        }
        assertTrue(totals["2026-12-08"] == 506.32911392405066)
        assertTrue(totals["2026-12-10"] == 506.32911392405066)
        assertTrue(totals["2026-12-11"] == 506.32911392405066)
        // 四日合计按 R-2 逐日取整后相加：506.33 × 3 + 0.00 = 1518.99。
        val total = StatsAggregator.aggregateWithSchedule(backfilled, 2026, 12, zone).totalAmount
        assertEquals(1518.99, total, 0.0)
    }

    @Test
    fun `S-4 补结算不含今日`() {
        val ledger = baseLedger(sched = schedule(enabledFrom = "2026-12-08"))

        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, day(11), settings(), zone)

        assertTrue("不得补结算今日", days.none { it == day(11) })
        assertTrue(backfilled.scheduleDays.none { it.dayKey == "2026-12-11" })
        assertEquals(day(10), days.last())
    }

    @Test
    fun `S-4 无缺失日时不产生任何记录`() {
        // 启用日 12-08 到昨日 12-10 每天都有记录，补结算无事可做。
        val ledger = baseLedger(
            sched = schedule(enabledFrom = "2026-12-08"),
            scheduleDays = listOf(
                ScheduleDayRecord("2026-12-08", wires = fullDayWires(day = 8, 63.29113924050633)),
                ScheduleDayRecord("2026-12-09", wires = fullDayWires(day = 9, 63.29113924050633)),
                ScheduleDayRecord("2026-12-10", wires = fullDayWires(day = 10, 63.29113924050633)),
            ),
        )

        val (backfilled, days) = ScheduleMaterializer.planBackfill(ledger, day(11), settings(), zone)

        assertTrue(days.isEmpty())
        assertEquals(3, backfilled.scheduleDays.size)
    }

    // ---------- 跨午夜 ----------

    @Test
    fun `启用排期第一日不计昨日尾巴`() {
        // 单一跨午夜段 22:00-02:00，启用日 12-10。
        val ledger = baseLedger(
            sched = schedule(windows = listOf(window(1320, 120, 1.0)), enabledFrom = "2026-12-10"),
        )
        val rate = ScheduleCalculator.rates(settings(), ledger.schedule).hourlyRate
        assertTrue(rate == 126.58227848101266)

        // 启用日整日结算：只有本日 22:00-24:00 的 2 小时，不得包含 00:00-02:00。
        val firstDay = ScheduleMaterializer.settleFullDay(ledger, day(10), settings(), zone)
        assertTrue("第一日只算晚间 2 小时", firstDay.amount == 253.16455696202533)
        assertEquals(1, firstDay.ledger.scheduleDays.single().wires.size)
        assertEquals(atMs(22, 0, day = 10), firstDay.ledger.scheduleDays.single().wires.single().startWallMs)

        // 次日整日结算：含昨日尾巴 2 小时加本日晚间 2 小时，合计等于 D。
        val secondDay = ScheduleMaterializer.settleFullDay(firstDay.ledger, day(11), settings(), zone)
        assertTrue("稳定状态下每自然日等于 D", secondDay.amount == 506.32911392405066)
        assertEquals(2, secondDay.ledger.scheduleDays.first { it.dayKey == "2026-12-11" }.wires.size)
    }

    @Test
    fun `跨午夜段次日凌晨的结算计入当日记录`() {
        val ledger = baseLedger(
            sched = schedule(windows = listOf(window(1320, 120, 1.0)), enabledFrom = "2026-12-10"),
        )

        // 12-11 01:00 结算今日：昨日尾巴已经过去 1 小时。
        val result = ScheduleMaterializer.settleToday(ledger, atMs(1, 0, day = 11), settings(), zone)

        assertEquals(ScheduleMaterializer.Status.SETTLED, result.status)
        assertTrue(result.amount == 126.58227848101266)
        val wires = result.ledger.scheduleDays.single().wires
        assertEquals(1, wires.size)
        // 该段从 12-11 零点起算，因为它是昨日窗口溢出到本日的部分。
        assertEquals(atMs(0, 0, day = 11), wires.single().startWallMs)
        assertEquals(3_600_000L, wires.single().durationMs)
    }

    // ---------- 辅助 ----------

    /**
     * 整日的 wires。
     *
     * 默认两段都取 1.0 倍，此时当日金额等于 D = 506.32911392405066，对应设计文档 8.4 的 12-08 与 12-09。
     * 第二段传 1.5 时当日金额为 664.5569620253165，对应同表的 12-10。
     */
    private fun fullDayWires(
        day: Int,
        rate: Double,
        secondMultiplier: Double = 1.0,
    ): List<Segment> = listOf(
        Segment(atMs(9, 0, day = day), 10_800_000L, rate, 1.0),
        Segment(atMs(13, 0, day = day), 18_000_000L, rate, secondMultiplier),
    )

    /** 第二段带 1.5 倍率的整日 wires，当日金额 664.56。 */
    private fun fullDayWiresWithMultiplier(day: Int, rate: Double): List<Segment> =
        fullDayWires(day, rate, secondMultiplier = 1.5)
}
