package com.realtimesalary.domain

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 排期计费内核与窗口判定的纯 JVM 测试，对应排期计划书 11.1 的 ST-01 至 ST-10
 * 与设计文档 2.3、5.4、6.4、7.2。
 *
 * 统一设定与设计文档 2.3 一致：M = 10000、p = 21.75、x = 2、h = 8，
 * 工作段为 09:00-12:00（倍率 1.0）与 13:00-18:00（倍率 1.5）。
 * 账本解析层的修复用例由 T2 的 ScheduleLedgerTest 覆盖，本文件不重复。
 */
class ScheduleCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun settings(
        amount: Double = 10_000.0,
        mode: PayMode = PayMode.MONTHLY,
        dailyHours: Double = 8.0,
        holidayDays: Int = 2,
        decimals: Int = 0,
    ): SalarySettings = SalarySettings(
        mode = mode,
        amount = amount,
        dailyHours = dailyHours,
        holidayDays = holidayDays,
        payDaysPerMonth = 21.75,
        decimals = decimals,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute, endMinute, multiplier)

    /** 设计文档 2.3 的基准配置，W = 8 小时。 */
    private fun baseSchedule(): WorkSchedule = WorkSchedule(
        windows = listOf(
            window(540, 720, 1.0), // 09:00-12:00
            window(780, 1080, 1.5), // 13:00-18:00
        ),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private fun at(hour: Int, minute: Int, day: Int = 11): LocalDateTime =
        LocalDateTime.of(2026, 12, day, hour, minute)

    private fun atMs(hour: Int, minute: Int, second: Int = 0, day: Int = 11): Long =
        LocalDateTime.of(2026, 12, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    /** 取出命中信息，不在窗内时直接失败并给出实际状态，避免各处重复写断言。 */
    private fun hitOf(position: ScheduleCalculator.Position): ScheduleCalculator.WindowHit =
        position.hit ?: throw AssertionError(
            "期望落在某段窗口内，实际状态为 ${position.state}，窗口索引为 ${position.windowIndex}",
        )

    // ---------- ST-01 等价性：W = h 时 H_eff 与 H 逐位相等 ----------

    @Test
    fun `ST-01 W 等于 h 时排期时薪与标准时薪逐位相等`() {
        val schedule = baseSchedule() // W = 3 + 5 = 8 小时，等于 h = 8
        val rates = ScheduleCalculator.rates(settings(), schedule)

        assertEquals(480, rates.windowMinutes)
        assertEquals(8.0, rates.windowHours, 0.0)
        // 逐位相等，不用容差，这是整个排期模式的计算基石。
        assertTrue(
            "H_eff 必须与 H 逐位相等，实际 H_eff=${rates.hourlyRate}，H=${rates.standardHourlyRate}",
            rates.hourlyRate == rates.standardHourlyRate,
        )
        assertTrue("H_eff 必须等于 63.29113924050633", rates.hourlyRate == 63.29113924050633)
        assertTrue("H 必须等于 63.29113924050633", rates.standardHourlyRate == 63.29113924050633)
    }

    @Test
    fun `ST-01 的日工资 D 与当日窗口全额等于 506_32911392405066`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())

        assertTrue(rates.dailyWage == 506.32911392405066)
        assertTrue("当日窗口全额按 F-11 等于 D", rates.fullAmount == 506.32911392405066)
    }

    @Test
    fun `ST-01 的每秒跳动与小数位与文档一致`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())

        assertTrue("每秒跳动按 F-6 不取整", rates.perSecondAmount == 0.017580872011251757)
        assertEquals(2, rates.decimals) // F-7，ceil(log10(56.88)) = 2
    }

    @Test
    fun `W 不等于 h 时时薪按 W 重新摊薄但当日全额仍等于 D`() {
        // 09:00-12:00 与 13:00-17:00，W = 7 小时，h 仍为 8。
        val schedule = WorkSchedule(
            windows = listOf(window(540, 720, 1.0), window(780, 1020, 1.0)),
        )
        val rates = ScheduleCalculator.rates(settings(), schedule)

        assertEquals(7.0, rates.windowHours, 0.0)
        assertTrue(rates.hourlyRate == 72.33273056057867)
        assertEquals(63.29113924050633, rates.standardHourlyRate, 0.0)
        assertTrue("全段 1.0 时当日全额仍等于 D", rates.fullAmount == 506.32911392405066)
    }

    @Test
    fun `24 小时窗口的时薪与小数位`() {
        // 00:00-24:00 用 endMinute = 1440 表达，不写成跨午夜形式。
        val schedule = WorkSchedule(windows = listOf(window(0, 1440, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)

        assertEquals(1440, rates.windowMinutes)
        assertEquals(24.0, rates.windowHours, 0.0)
        assertTrue(rates.hourlyRate == 21.09704641350211)
        assertEquals(3, rates.decimals)
    }

    @Test
    fun `跨午夜窗口的时薪按整段 4 小时摊薄`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0))) // 22:00-02:00
        val rates = ScheduleCalculator.rates(settings(), schedule)

        assertEquals(240, rates.windowMinutes)
        assertEquals(4.0, rates.windowHours, 0.0)
        assertTrue(rates.hourlyRate == 126.58227848101266)
        assertTrue(rates.perSecondAmount == 0.035161744022503515)
    }

    @Test
    fun `无工作段或薪资非法时 ratesOrNull 返回 null`() {
        assertNull(ScheduleCalculator.ratesOrNull(settings(), WorkSchedule()))
        // 薪资金额为 0 时 RateCalculator.validate 拒绝，排期也就算不出时薪。
        assertNull(ScheduleCalculator.ratesOrNull(settings(amount = 0.0), baseSchedule()))
        assertNotNull(ScheduleCalculator.ratesOrNull(settings(), baseSchedule()))
    }

    @Test
    fun `薪资模式不同时 D 按既有公式折算，排期不另立分支`() {
        val hourly = ScheduleCalculator.rates(
            settings(mode = PayMode.HOURLY, amount = 60.0),
            baseSchedule(),
        )
        // 时薪制：D = amount × h = 60 × 8 = 480，H = 60。
        assertTrue(hourly.dailyWage == 480.0)
        assertTrue(hourly.standardHourlyRate == 60.0)
        // W = 8 = h，因此 H_eff 也等于 60。
        assertTrue(hourly.hourlyRate == 60.0)
    }

    // ---------- ST-04 至 ST-07 四种时间位置 ----------

    @Test
    fun `ST-04 现在早于第一段时当日金额为 0 且状态为未上班`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val position = ScheduleCalculator.position(at(8, 30), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(8, 30), baseSchedule(), rates.hourlyRate)

        assertEquals(ScheduleCalculator.State.NOT_STARTED, position.state)
        assertNull(position.hit)
        assertNull(position.windowIndex)
        assertFalse(position.isInsideWindow)
        assertEquals(1, position.nextWindowIndex)
        assertEquals(30 * 60L, position.secondsUntilNextStart)
        assertTrue("未上班时当日金额必须为 0", billing.amount == 0.0)
        assertEquals(0L, billing.elapsedWindowSeconds)
        assertTrue(billing.segments.isEmpty())
    }

    @Test
    fun `ST-05 现在在第一段内时已过时长与金额与手算一致`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val position = ScheduleCalculator.position(at(9, 30), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(9, 30), baseSchedule(), rates.hourlyRate)

        assertEquals(ScheduleCalculator.State.IN_WINDOW, position.state)
        assertTrue(position.isInsideWindow)
        assertEquals(1, position.windowIndex)
        assertEquals(30, hitOf(position).elapsedMinutes)
        assertEquals(30 * 60L, hitOf(position).elapsedSeconds)
        assertEquals(3 * 3600L, hitOf(position).totalSeconds)
        assertEquals(9000L, hitOf(position).remainingSeconds)

        // 0.5 小时 × 63.29113924050633 × 1.0
        assertTrue(billing.amount == 31.645569620253166)
        assertEquals(1800L, billing.elapsedWindowSeconds)
        assertEquals(480 * 60L, billing.totalWindowSeconds)
        assertFalse(billing.slices[0].isPending) // 第 1 段已开始
        assertTrue(billing.slices[1].isPending) // 第 2 段尚未开始
    }

    @Test
    fun `ST-06 现在在两段之间时当日金额等于已完成段之和且状态为休息`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val position = ScheduleCalculator.position(at(12, 30), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(12, 30), baseSchedule(), rates.hourlyRate)

        assertEquals(ScheduleCalculator.State.ON_BREAK, position.state)
        assertNull(position.hit)
        assertFalse(position.isInsideWindow)
        assertEquals(2, position.nextWindowIndex)
        assertEquals(30 * 60L, position.secondsUntilNextStart)

        // 第一段已满 3 小时，第二段未开始。
        assertTrue(billing.amount == 189.873417721519)
        assertEquals(3 * 3600L, billing.elapsedWindowSeconds)
        assertTrue(billing.slices[0].isDone)
        assertTrue(billing.slices[1].isPending)
    }

    @Test
    fun `ST-07 现在晚于最后一段时当日金额等于全段满额之和且状态为已下班`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val position = ScheduleCalculator.position(at(18, 30), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(18, 30), baseSchedule(), rates.hourlyRate)

        assertEquals(ScheduleCalculator.State.FINISHED, position.state)
        assertFalse(position.isInsideWindow)
        assertNull(position.nextWindowIndex)

        // 3 小时 × 1.0 加 5 小时 × 1.5，设计文档 2.5 的满额 664.5569620253165。
        assertTrue(billing.amount == 664.5569620253165)
        assertEquals(8 * 3600L, billing.elapsedWindowSeconds)
        assertEquals(1.0, billing.progressFraction, 0.0)
        assertTrue(billing.slices.all { it.isDone })
    }

    @Test
    fun `13_45 的读数与设计文档 6_4 的表逐项一致`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val position = ScheduleCalculator.position(at(13, 45), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(13, 45), baseSchedule(), rates.hourlyRate)

        assertEquals(ScheduleCalculator.State.IN_WINDOW, position.state)
        assertEquals(2, position.windowIndex)
        assertEquals(45, hitOf(position).elapsedMinutes)
        assertEquals(45 * 60L, hitOf(position).elapsedSeconds)

        // 主金额 261.0759493670886，按 R-1 显示 261.08。
        assertTrue(billing.amount == 261.0759493670886)
        // 已过窗口秒数 13500 = 3 小时 + 45 分钟，W 秒数 28800。
        assertEquals(13_500L, billing.elapsedWindowSeconds)
        assertEquals(28_800L, billing.totalWindowSeconds)
        // 进度 13500 ÷ 28800 = 0.46875，按 R-5 得 46%。
        assertEquals(0.46875, billing.progressFraction, 0.0)
        assertEquals(46, (billing.progressFraction * 100).toInt())
        // 分段金额 189.873417721519 与 71.20253164556962，两段之和与当日差 1 分属 R-1 的必然结果。
        assertTrue(billing.slices[0].amount == 189.873417721519)
        assertTrue(billing.slices[1].amount == 71.20253164556962)
    }

    @Test
    fun `通知正文的今日已计按当日全部窗口的已过时长求和为 13500 秒`() {
        val billing = ScheduleCalculator.dayBilling(
            at(13, 45),
            baseSchedule(),
            ScheduleCalculator.rates(settings(), baseSchedule()).hourlyRate,
        )

        // 3 小时 + 45 分钟 = 13500 秒，即 03:45:00。设计文档 12.2 与其第 14 节第 32 行
        // 写的是 8100 秒（02:15:00），但同一节的文字把该值算作「第 1 段 3 小时加第 2 段 45 分钟」，
        // 3 小时 45 分就是 13500 秒。8100 秒对应的是 2 小时 15 分，与文字里的算式不符，
        // 属文档笔误。本实现按文字里的算式给出 13500 秒，并已记入 t3 的任务报告。
        assertEquals(13_500L, billing.elapsedWindowSeconds)
    }

    // ---------- ST-08 跨午夜 ----------

    @Test
    fun `ST-08 跨午夜段在 23_30 时已过 1_5 小时且当日金额按 1_5 小时计`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)
        val position = ScheduleCalculator.position(at(23, 30), schedule)
        // 排期首日没有昨日窗口，传 false 排除昨日尾巴，与排期计划书 3.7 的 ST-08 原例一致。
        val billing = ScheduleCalculator.dayBilling(
            at(23, 30),
            schedule,
            rates.hourlyRate,
            includePreviousDayTail = false,
        )

        assertTrue(rates.hourlyRate == 126.58227848101266)
        assertEquals(ScheduleCalculator.State.IN_WINDOW, position.state)
        assertEquals(1, position.windowIndex)
        assertEquals(90, hitOf(position).elapsedMinutes)
        assertEquals(240 * 60L, hitOf(position).totalSeconds)
        // 1.5 小时 × 126.58227848101266 = 189.873417721519，与文档一致。
        assertTrue(billing.amount == 189.873417721519)
    }

    @Test
    fun `跨午夜配置下计入昨日尾巴时 23_30 的当日金额含凌晨那 2 小时`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)
        // 排期已连续启用时，23:30 这个自然日里既有昨日溢出到 00:00-02:00 的 2 小时，
        // 也有本日 22:00-23:30 的 1.5 小时，合计 3.5 小时。
        val billing = ScheduleCalculator.dayBilling(at(23, 30), schedule, rates.hourlyRate)

        assertTrue(billing.amount == 3.5 * 126.58227848101266)
        assertTrue(billing.amount == 443.03797468354435)
        // 3.5 小时对应 12600 秒已过，进度分母按 F-12 固定为 W × 3600 = 14400 秒，进度 0.875。
        assertEquals(12_600L, billing.elapsedWindowSeconds)
        assertEquals(14_400L, billing.totalWindowSeconds)
        assertEquals(0.875, billing.progressFraction, 0.0)
    }

    @Test
    fun `ST-08 跨午夜段在次日 00_30 仍然命中且归属开始日`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val position = ScheduleCalculator.position(at(0, 30, day = 12), schedule)

        assertEquals(ScheduleCalculator.State.IN_WINDOW, position.state)
        assertEquals(1, position.windowIndex)
        // 22:00 起算，到次日 00:30 已过 2.5 小时。
        assertEquals(150, hitOf(position).elapsedMinutes)
        // 该窗口的配置日仍是 12-11。
        assertEquals(LocalDate.of(2026, 12, 11), hitOf(position).startDate)
    }

    @Test
    fun `ST-08 跨午夜段在次日 02_00 整点不再命中`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val position = ScheduleCalculator.position(at(2, 0, day = 12), schedule)

        assertFalse(position.isInsideWindow)
        assertNull(position.hit)
    }

    @Test
    fun `ST-08 跨午夜的两日金额之和等于 D`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)
        // 开始日整日结算到 24:00，本日窗口得整 2 小时。
        val startDay = ScheduleCalculator.fullDayBilling(
            LocalDate.of(2026, 12, 11),
            schedule,
            rates.hourlyRate,
            zone,
            includePreviousDayTail = false,
        )
        // 次日 02:00 结算：昨日跨午夜段溢出到本日的 2 小时，加本日自己那段尚未开始。
        val nextDay = ScheduleCalculator.dayBilling(at(2, 0, day = 12), schedule, rates.hourlyRate)

        assertTrue("开始日满额 2 小时", startDay.amount == 253.16455696202533)
        assertTrue("次日为昨日尾巴 2 小时", nextDay.amount == 253.16455696202533)
        assertTrue("两日之和逐位等于 D", startDay.amount + nextDay.amount == 506.32911392405066)
        // 进度分母按 F-12 固定为 W × 3600 = 14400 秒，与首页第 5 项口径一致。
        assertEquals(2 * 3600L, startDay.elapsedWindowSeconds)
        assertEquals(14_400L, startDay.totalWindowSeconds)
        // 次日已过昨日尾巴 2 小时，分母同样是 14400 秒。
        assertEquals(2 * 3600L, nextDay.elapsedWindowSeconds)
        assertEquals(14_400L, nextDay.totalWindowSeconds)
    }

    @Test
    fun `ST-08 结算每日只算本日窗口加昨日尾巴，稳定状态下每自然日等于 D`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)

        // 一个完整自然日 12-12 的整日结算：本日 22:00-24:00 的 2 小时，加昨日溢出到 12-12 零点的 2 小时。
        val fullDay = ScheduleCalculator.fullDayBilling(
            LocalDate.of(2026, 12, 12),
            schedule,
            rates.hourlyRate,
            zone,
        )

        assertTrue("稳定状态下每个自然日等于 D", fullDay.amount == 506.32911392405066)
    }

    @Test
    fun `跨午夜配置下开始日的今日金额最多到 D 的一半`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)
        // 开始日零点至 24:00 之间，只有本日窗口的晚间部分，没有昨日尾巴。
        val endOfDay = ScheduleCalculator.dayBilling(
            at(23, 59, day = 11),
            schedule,
            rates.hourlyRate,
            includePreviousDayTail = false,
        )
        val fullEnd = ScheduleCalculator.fullDayBilling(
            LocalDate.of(2026, 12, 11),
            schedule,
            rates.hourlyRate,
            zone,
            includePreviousDayTail = false,
        )

        // 设计文档 2.7 末段的界面口径：当日窗口全额仍取 D，今日已赚只到一半。
        assertTrue(rates.fullAmount == 506.32911392405066)
        assertTrue(endOfDay.amount <= rates.fullAmount / 2)
        assertTrue(fullEnd.amount == 253.16455696202533)
    }

    @Test
    fun `跨午夜段与其后早晨段同时命中时优先返回本日窗口`() {
        // 22:00-02:00 与 01:00-03:00 在同一配置日内不重叠（后者起点 60 分钟不大于前者的次日溢出），
        // 但在次日 01:30 时刻两者都成立：一个是昨日的跨午夜段，一个是本日自己的段。
        val schedule = WorkSchedule(
            windows = listOf(window(1320, 120, 1.0), window(60, 180, 2.0)),
        )
        val position = ScheduleCalculator.position(at(1, 30, day = 12), schedule)

        assertTrue(position.isInsideWindow)
        // 本日窗口优先，段号为 2，配置日为 12-12。
        assertEquals(2, position.windowIndex)
        assertEquals(LocalDate.of(2026, 12, 12), hitOf(position).startDate)
    }

    // ---------- ST-10 重叠校验 ----------

    @Test
    fun `ST-10 两段时间重叠时拒绝保存并给出含段号的文案`() {
        val schedule = WorkSchedule(
            windows = listOf(window(540, 720, 1.0), window(660, 1080, 1.5)),
        )

        val result = ScheduleCalculator.validate(schedule)

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        val message = (result as ScheduleCalculator.Validation.Invalid).message
        assertTrue("文案必须含段号，实际为 $message", message.contains("第 2 段与第 1 段"))
        assertTrue(message.contains("重叠"))
    }

    @Test
    fun `ST-10 端点相接不算重叠`() {
        // 设计文档 7.2 表第 1 行：09:00-12:00 与 12:00-18:00 允许保存。
        val adjacent = WorkSchedule(
            windows = listOf(window(540, 720, 1.0), window(720, 1080, 1.5)),
        )
        val result = ScheduleCalculator.validate(adjacent)

        assertTrue(result is ScheduleCalculator.Validation.Valid)
        assertEquals(540, (result as ScheduleCalculator.Validation.Valid).totalMinutes)
    }

    @Test
    fun `ST-10 跨午夜段与其后早晨段不算重叠`() {
        // 设计文档 7.2 表第 3 行：22:00-02:00 与 03:00-06:00 允许保存。
        val schedule = WorkSchedule(
            windows = listOf(window(1320, 120, 1.0), window(180, 360, 1.5)),
        )

        val result = ScheduleCalculator.validate(schedule)

        assertTrue(result is ScheduleCalculator.Validation.Valid)
        assertEquals(4 * 60 + 3 * 60, (result as ScheduleCalculator.Validation.Valid).totalMinutes)
    }

    @Test
    fun `ST-10 段数为 0 时拒绝保存`() {
        val result = ScheduleCalculator.validate(WorkSchedule())

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals(
            "至少需要一段工作时间",
            (result as ScheduleCalculator.Validation.Invalid).message,
        )
    }

    @Test
    fun `ST-10 下班时间等于上班时间时拒绝保存`() {
        val result = ScheduleCalculator.validate(WorkSchedule(windows = listOf(window(540, 540))))

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals(
            "上下班时间不能相同",
            (result as ScheduleCalculator.Validation.Invalid).message,
        )
    }

    @Test
    fun `ST-10 段时长小于 5 分钟时拒绝保存`() {
        // 设计文档 7.2 表第 3 行：09:00-09:05 允许，09:00-09:04 不允许。
        assertTrue(
            ScheduleCalculator.validate(WorkSchedule(windows = listOf(window(540, 545))))
                is ScheduleCalculator.Validation.Valid,
        )
        val rejected = ScheduleCalculator.validate(
            WorkSchedule(windows = listOf(window(540, 544))),
        )

        assertTrue(rejected is ScheduleCalculator.Validation.Invalid)
        assertEquals("每段至少 5 分钟", (rejected as ScheduleCalculator.Validation.Invalid).message)
    }

    @Test
    fun `ST-10 段总时长超过 24 小时时拒绝保存`() {
        // 6 段各 300 分钟从 0 起每段间隔 300，第 5 段起点 1200、终点 1500 超过 1440，
        // 会被起止范围先拦下，走不到总时长校验。这里用三段合法起止凑出 2000 分钟。
        val windows = listOf(
            window(0, 600, 1.0), // 00:00-10:00，600 分钟
            window(600, 1400, 1.0), // 10:00-23:20，800 分钟
            window(1400, 560, 1.0), // 23:20 至次日 09:20，跨午夜 600 分钟
        )
        val schedule = WorkSchedule(windows = windows)

        assertEquals(2000, schedule.totalWindowMinutes)
        val result = ScheduleCalculator.validate(schedule)

        assertTrue(result is ScheduleCalculator.Validation.Invalid)
        assertEquals(
            "当日工作时间不能超过 24 小时",
            (result as ScheduleCalculator.Validation.Invalid).message,
        )
    }

    @Test
    fun `ST-10 段总时长恰好 24 小时允许保存`() {
        // 6 段各 240 分钟得 1440 分钟，等于 24 小时，允许保存，依据设计文档 7.2 末段。
        val windows = (0 until 6).map { window(it * 240, it * 240 + 240, 1.0) }
        val result = ScheduleCalculator.validate(WorkSchedule(windows = windows))

        assertTrue(result is ScheduleCalculator.Validation.Valid)
        assertEquals(1440, (result as ScheduleCalculator.Validation.Valid).totalMinutes)
    }

    @Test
    fun `ST-10 起止时间越界与非法倍率也被拒绝`() {
        val badStart = ScheduleCalculator.validate(
            WorkSchedule(windows = listOf(window(ScheduleRules.LAST_START_MINUTE + 1, 1080))),
        )
        val badEnd = ScheduleCalculator.validate(
            WorkSchedule(windows = listOf(window(540, ScheduleRules.MINUTES_PER_DAY + 1))),
        )
        val badMultiplier = ScheduleCalculator.validate(
            WorkSchedule(windows = listOf(window(540, 720, 2.5))),
        )

        assertTrue(badStart is ScheduleCalculator.Validation.Invalid)
        assertTrue(badEnd is ScheduleCalculator.Validation.Invalid)
        assertTrue(badMultiplier is ScheduleCalculator.Validation.Invalid)
        assertTrue(
            (badMultiplier as ScheduleCalculator.Validation.Invalid).message.contains("倍率"),
        )
    }

    @Test
    fun `1440 只在收尾时为合法值`() {
        // 00:00-24:00 允许，表示一整天。
        assertTrue(
            ScheduleCalculator.validate(WorkSchedule(windows = listOf(window(0, 1440))))
                is ScheduleCalculator.Validation.Valid,
        )
        // 1440 不得作为起始值，因为 startMinute 上限是 1439。
        val asStart = ScheduleCalculator.validate(
            WorkSchedule(windows = listOf(window(1440, 60))),
        )
        assertTrue(asStart is ScheduleCalculator.Validation.Invalid)
    }

    // ---------- 设计文档 5.4 的锁定判定表 ----------

    @Test
    fun `5_4 的九行时刻表逐行一致`() {
        val schedule = baseSchedule()
        // 时刻、是否在窗内、落在第几段（null 表示不在窗内）。
        val cases = listOf(
            Triple(8 to 59, false, null),
            Triple(9 to 0, true, 1),
            Triple(11 to 59, true, 1),
            Triple(12 to 0, false, null),
            Triple(12 to 30, false, null),
            Triple(13 to 0, true, 2),
            Triple(17 to 59, true, 2),
            Triple(18 to 0, false, null),
            Triple(22 to 0, false, null),
        )
        for ((time, expectedInside, expectedIndex) in cases) {
            val (hour, minute) = time
            val position = ScheduleCalculator.position(at(hour, minute), schedule)
            assertEquals(
                "时刻 $hour:$minute 的窗内判定与 5.4 表不一致",
                expectedInside,
                position.isInsideWindow,
            )
            assertEquals(
                "时刻 $hour:$minute 的段号与 5.4 表不一致",
                expectedIndex,
                position.windowIndex,
            )
        }
    }

    @Test
    fun `5_4 的跨午夜六行时刻表逐行一致`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val cases = listOf(
            Triple(21 to 59, 11, false),
            Triple(22 to 0, 11, true),
            Triple(23 to 59, 11, true),
            Triple(0 to 0, 12, true),
            Triple(1 to 59, 12, true),
            Triple(2 to 0, 12, false),
        )
        for ((time, day, expectedInside) in cases) {
            val (hour, minute) = time
            val position = ScheduleCalculator.position(at(hour, minute, day = day), schedule)
            assertEquals(
                "时刻 $day 日 $hour:$minute 的窗内判定与 5.4 跨午夜表不一致",
                expectedInside,
                position.isInsideWindow,
            )
        }
    }

    // ---------- 墙钟毫秒入口与分段复用 ----------

    @Test
    fun `墙钟毫秒入口与 LocalDateTime 入口结果一致`() {
        val schedule = baseSchedule()
        val wallMs = atMs(13, 45)
        val byWall = ScheduleCalculator.position(wallMs, schedule, zone)
        val byLocal = ScheduleCalculator.position(at(13, 45), schedule)

        assertEquals(byLocal.state, byWall.state)
        assertEquals(byLocal.windowIndex, byWall.windowIndex)
        assertEquals(byLocal.hit?.elapsedSeconds, byWall.hit?.elapsedSeconds)
        assertEquals(byLocal.secondsUntilNextStart, byWall.secondsUntilNextStart)
    }

    @Test
    fun `跨午夜配置下开始日零点时金额为 0`() {
        val schedule = WorkSchedule(windows = listOf(window(1320, 120, 1.0)))
        val rates = ScheduleCalculator.rates(settings(), schedule)
        // 开始日零点时该段尚未开始，金额为 0。
        val startOfDay = ScheduleCalculator.dayBilling(at(0, 0, day = 11), schedule, rates.hourlyRate)

        assertTrue(startOfDay.amount == 0.0)
        assertTrue(startOfDay.segments.isEmpty())
    }

    @Test
    fun `已结算分段复用 Segment 且每小时薪填 H_eff`() {
        val rates = ScheduleCalculator.rates(settings(), baseSchedule())
        val billing = ScheduleCalculator.dayBilling(at(13, 45), baseSchedule(), rates.hourlyRate)

        assertEquals(2, billing.segments.size)
        val first = billing.segments[0]
        assertEquals(10_800_000L, first.durationMs)
        assertTrue(first.hourlyRate == 63.29113924050633)
        assertEquals(1.0, first.multiplier, 0.0)
        val second = billing.segments[1]
        assertEquals(2_700_000L, second.durationMs)
        assertEquals(1.5, second.multiplier, 0.0)
        // 复用既有公式后，两段之和就是当日金额。
        assertTrue(RateCalculator.sessionAmount(billing.segments) == 261.0759493670886)
        // 统计侧的按日拆分不改口径，当天金额与首页一致。
        val split = RateCalculator.splitByDay(billing.segments, zone)
        assertEquals(1, split.size)
        assertEquals("2026-12-11", split.single().dayKey)
        assertTrue(split.single().amount == 261.0759493670886)
    }
}
