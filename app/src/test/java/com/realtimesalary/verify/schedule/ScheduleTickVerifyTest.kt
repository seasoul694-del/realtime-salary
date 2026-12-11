package com.realtimesalary.verify.schedule

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.stats.StatsFormat
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：排期页每秒跳动与统计页每秒同步的数值口径。
 *
 * 关键约束来自排期计划书 3.5 末段与设计文档 6.2 第 2 条：金额必须由「当前墙钟」一次算出，
 * 不做任何逐秒累加。本文件用三类证据固定它：调用顺序无关、每秒增量恒等于 H_eff ÷ 3600、
 * 六十次逐秒调用的结果与一次算出逐位相同。
 *
 * 「非今日行不重组」属于 Compose 重组范围问题，本机没有设备也没有 Compose 测试框架，
 * 因此由 ScheduleUiConstraintVerifyTest 对源码结构做静态核对，不在此处冒充运行时证据。
 */
class ScheduleTickVerifyTest {

    private val schedule = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-08")
    private val hourly = Ref.hourlyRate(480)

    private fun billingAt(hour: Int, minute: Int, second: Int = 0) = ScheduleCalculator.dayBilling(
        nowWallMs = wallOf(2026, 12, 11, hour, minute, second),
        schedule = schedule,
        hourlyRate = hourly,
        zoneId = VZONE,
        includePreviousDayTail = false,
    )

    @Test
    fun `金额由墙钟一次算出且与调用顺序无关`() {
        val first = billingAt(13, 45)
        val earlier = billingAt(9, 30)
        val again = billingAt(13, 45)

        assertEquals(261.0759493670886, first.amount, 0.0)
        assertEquals(31.645569620253166, earlier.amount, 0.0)
        assertEquals("同一时刻两次调用必须逐位相同", first.amount, again.amount, 0.0)
        assertEquals(first.slices.size, again.slices.size)
    }

    @Test
    fun `每秒增量恒等于 H_eff 除以 3600`() {
        val perSecond = Ref.perSecond(hourly)
        var previous = billingAt(10, 0, 0).amount
        for (offset in 1..5) {
            val current = billingAt(10, 0, offset).amount
            assertEquals(
                "第 $offset 秒的增量必须等于 H_eff ÷ 3600",
                perSecond,
                current - previous,
                1e-12,
            )
            previous = current
        }
    }

    @Test
    fun `逐秒调用六十次不产生累加误差`() {
        val base = wallOf(2026, 12, 11, 10, 0)
        fun billingAtSecond(offset: Int) = ScheduleCalculator.dayBilling(
            nowWallMs = base + offset * 1_000L,
            schedule = schedule,
            hourlyRate = hourly,
            zoneId = VZONE,
            includePreviousDayTail = false,
        ).amount

        var sum = 0.0
        val start = billingAtSecond(0)
        var previous = start
        for (offset in 1..60) {
            val current = billingAtSecond(offset)
            sum += current - previous
            previous = current
        }
        val singleShot = billingAtSecond(60)
        assertEquals("60 秒后的金额等于一次算出", singleShot, previous, 0.0)
        assertEquals("增量之和等于首尾之差", singleShot - start, sum, 1e-9)
        // 60 次逐秒变化之和恰好等于 60 × 每秒跳动，说明没有跨帧累加误差。
        val perSecondAmount = Ref.segmentAmount(1_000L, hourly, 1.0)
        assertEquals("60 秒金额等于 60 × 每秒跳动", 60.0 * perSecondAmount, singleShot - start, 1e-9)
        assertTrue(kotlin.math.abs(sum - (singleShot - start)) < 1e-9)
    }

    @Test
    fun `墙钟回拨后按回拨后的墙钟重算`() {
        val later = billingAt(14, 0).amount
        val earlier = billingAt(13, 0).amount
        assertTrue("回拨后金额应变小", earlier < later)
        // 14:00 已过第 1 段 3 小时（1.0）与第 2 段 1 小时（1.5），合计 284.8101265822785。
        assertEquals(284.8101265822785, later, 0.0)
        // 回拨到 13:00 只剩第 1 段满额 189.873417721519。
        assertEquals(189.873417721519, earlier, 0.0)
    }

    @Test
    fun `墙钟前跳越过下班时间后保持满额`() {
        val justBefore = billingAt(17, 59, 59).amount
        val atEnd = billingAt(18, 0).amount
        val afterEnd = billingAt(19, 0).amount
        assertEquals(664.5569620253165, atEnd, 0.0)
        assertEquals("下班后金额不再增长", atEnd, afterEnd, 0.0)
        assertTrue(justBefore < atEnd)
        assertEquals("18:00 显示 664.56", "664.56", MoneyFormat.format(afterEnd, 2))
    }

    @Test
    fun `跨零日后当日金额从零起算`() {
        val beforeMidnight = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 10, 23, 59, 59),
            schedule = schedule,
            hourlyRate = hourly,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        val afterMidnight = ScheduleCalculator.dayBilling(
            nowWallMs = wallOf(2026, 12, 11, 0, 0, 0),
            schedule = schedule,
            hourlyRate = hourly,
            zoneId = VZONE,
            includePreviousDayTail = false,
        )
        assertEquals("2026-12-10", beforeMidnight.dayKey)
        assertEquals("2026-12-11", afterMidnight.dayKey)
        assertTrue(beforeMidnight.amount > 600.0)
        assertEquals(0.0, afterMidnight.amount, 0.0)
    }

    // ---------- 统计页每秒同步 ----------

    /** 设计文档 8.4 的四天账本：12-08 与 12-09 全段 1.0，12-10 3 小时 1.0 加 5 小时 1.5，12-11 另有 2 小时实时会话。 */
    private fun monthLedger(): Ledger {
        fun fullDay(dayKey: String, secondMultiplier: Double, startWall: Long): ScheduleDayRecord =
            ScheduleDayRecord(
                dayKey = dayKey,
                wires = listOf(
                    Segment(
                        startWallMs = startWall,
                        durationMs = 10_800_000L,
                        hourlyRate = 63.29113924050633,
                        multiplier = 1.0,
                    ),
                    Segment(
                        startWallMs = startWall + 14_400_000L,
                        durationMs = 18_000_000L,
                        hourlyRate = 63.29113924050633,
                        multiplier = secondMultiplier,
                    ),
                ),
            )

        val todayRecord = ScheduleDayRecord(
            dayKey = "2026-12-11",
            wires = listOf(
                Segment(
                    startWallMs = wallOf(2026, 12, 11, 9, 0),
                    durationMs = 10_800_000L,
                    hourlyRate = 63.29113924050633,
                    multiplier = 1.0,
                ),
                Segment(
                    startWallMs = wallOf(2026, 12, 11, 13, 0),
                    durationMs = 2_700_000L,
                    hourlyRate = 63.29113924050633,
                    multiplier = 1.5,
                ),
            ),
        )
        val realtime = WorkSession(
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
        return verifyLedger(
            schedule = schedule,
            scheduleDays = listOf(
                fullDay("2026-12-08", 1.0, wallOf(2026, 12, 8, 9, 0)),
                fullDay("2026-12-09", 1.0, wallOf(2026, 12, 9, 9, 0)),
                fullDay("2026-12-10", 1.5, wallOf(2026, 12, 10, 9, 0)),
                todayRecord,
            ),
            sessions = listOf(realtime),
        )
    }

    @Test
    fun `统计页今日金额每秒更新且月合计为 2064_88`() {
        val ledger = monthLedger()
        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 12, VZONE)
        assertEquals(4, stats.attendanceDays)

        val today = day(2026, 12, 11)
        val todayStat = stats.days.first { it.dayKey == "2026-12-11" }
        // 基准聚合里今日已含排期 261.08 与实时 126.58，合计 387.65822784810126。
        assertEquals(387.65822784810126, todayStat.amount, 1e-9)

        val otherCents = StatsFormat.centsExcept(stats.days, "2026-12-11")
        assertEquals(167722L, otherCents)

        val settled = StatsFormat.settledScheduleAmount(ledger.scheduleDays, today)
        assertEquals(261.0759493670886, settled, 1e-9)

        val live1345 = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            today = today,
            schedule = schedule,
            hourlyRate = hourly,
            voided = false,
            zoneId = VZONE,
        )!!
        val display1345 = StatsFormat.todayDisplayAmount(todayStat.amount, settled, live1345)
        assertEquals(387.65822784810126, display1345, 1e-9)
        val cents1345 = StatsFormat.centsOf(display1345)
        assertEquals(38766L, cents1345)
        // 设计文档 14 节第 25 行：月合计合并实时后 2064.88。
        assertEquals(206488L, StatsFormat.totalCents(otherCents, cents1345))
        assertEquals("2064.88", MoneyFormat.format(StatsFormat.amountOfCents(206488L), 2))

        // 一秒之后：只有今日在变，其余日期的整数分逐位相同。
        val live1346 = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 11, 13, 45, 1),
            today = today,
            schedule = schedule,
            hourlyRate = hourly,
            voided = false,
            zoneId = VZONE,
        )!!
        assertTrue("今日金额必须每秒前进", live1346 > live1345)
        // 13:45 落在第 2 段，倍率 1.5，因此每秒增量是 H_eff ÷ 3600 再乘 1.5。
        assertEquals(
            "每秒增量等于 H_eff ÷ 3600 × 1.5",
            1.5,
            (live1346 - live1345) / Ref.perSecond(hourly),
            1e-9,
        )
        val display1346 = StatsFormat.todayDisplayAmount(todayStat.amount, settled, live1346)
        assertNotEquals(display1345, display1346, 0.0)
        assertEquals(
            "其余日期整数分每秒不变",
            otherCents,
            StatsFormat.centsExcept(stats.days, "2026-12-11"),
        )
        val totalCents = StatsFormat.totalCents(otherCents, StatsFormat.centsOf(display1346))
        assertEquals("月合计等于其余日整数分加今日整数分", otherCents + StatsFormat.centsOf(display1346), totalCents)
        assertEquals(
            "日均等于月合计除以出勤天数",
            StatsFormat.amountOfCents(totalCents) / 4,
            StatsFormat.dailyAverageOf(totalCents, 4),
            1e-9,
        )
    }

    @Test
    fun `今日不在查看月份时退回基准聚合值`() {
        val ledger = monthLedger()
        // 查 11 月：今日不在本月，今日行不存在，实时金额不参与。
        val stats = StatsAggregator.aggregateWithSchedule(ledger, 2026, 11, VZONE)
        assertEquals(0, stats.attendanceDays)
        assertEquals("0.00", MoneyFormat.format(stats.totalAmount, 2))
        assertNull(stats.days.firstOrNull { it.dayKey == "2026-12-11" })
    }

    @Test
    fun `排期未启用时统计页不引入实时排期值`() {
        val disabled = twoWindowSchedule(1.5, enabled = false)
        val value = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            today = day(2026, 12, 11),
            schedule = disabled,
            hourlyRate = hourly,
            voided = false,
            zoneId = VZONE,
        )
        assertNull(value)
        assertEquals(100.0, StatsFormat.todayDisplayAmount(100.0, 0.0, null), 0.0)
    }

    @Test
    fun `跨日后统计页冻结在已落盘口径`() {
        // 墙钟本地日期已经不是 today 时返回 null，统计页退回基准聚合值。
        val value = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 12, 0, 30),
            today = LocalDate.of(2026, 12, 11),
            schedule = schedule,
            hourlyRate = hourly,
            voided = false,
            zoneId = VZONE,
        )
        assertNull(value)
    }

    @Test
    fun `今日早于启用日时统计页不引入实时排期值`() {
        val value = StatsFormat.liveScheduleAmount(
            nowWallMs = wallOf(2026, 12, 11, 13, 45),
            today = day(2026, 12, 11),
            schedule = twoWindowSchedule(1.5, enabledFromDayKey = "2026-12-12"),
            hourlyRate = hourly,
            voided = false,
            zoneId = VZONE,
        )
        assertNull(value)
    }

    @Test
    fun `整数分换算在三类浮点上都不少一分`() {
        // 继承代码的缺陷样例：1.15 × 100 的双精度结果是 114.99999999999999。
        assertEquals(115L, StatsFormat.centsOf(1.15))
        assertEquals(29L, StatsFormat.centsOf(0.29))
        assertEquals(101L, StatsFormat.centsOf(1.005))
        assertEquals(50633L, StatsFormat.centsOf(506.32911392405066))
        assertEquals(66456L, StatsFormat.centsOf(664.5569620253165))
    }
}
