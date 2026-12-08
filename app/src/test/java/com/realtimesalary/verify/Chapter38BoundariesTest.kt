package com.realtimesalary.verify

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.domain.RateCalculator
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 独立验收用例：计划书 3.8 边界与异常。
 *
 * 覆盖验收标准点名的五类：每日工时小于等于 0 或大于 24、薪资金额小于等于 0、
 * 假期天数小于 0、假期天数大于等于计薪天数、时薪过小取 6 位；另加 3.8 的跨零点拆分。
 * 3.8 的时间回拨与设备重启属 SessionEngine（M2、M6），不在 M1 验收范围。
 */
class Chapter38BoundariesTest {

    private fun settings(
        mode: PayMode = PayMode.MONTHLY,
        amount: Double = 10_000.0,
        dailyHours: Double = 8.0,
        holidayDays: Int = 0,
        payDaysPerMonth: Double = 21.75,
        decimals: Int = 0,
    ): SalarySettings = SalarySettings(
        mode = mode,
        amount = amount,
        dailyHours = dailyHours,
        holidayDays = holidayDays,
        payDaysPerMonth = payDaysPerMonth,
        decimals = decimals,
        keepScreenOn = false,
        backgroundNotification = true,
    )

    private fun accepted(settings: SalarySettings): RateCalculator.SettingsValidation.Accepted =
        when (val result = RateCalculator.validate(settings)) {
            is RateCalculator.SettingsValidation.Accepted -> result
            is RateCalculator.SettingsValidation.Rejected ->
                throw AssertionError("期望接受，实际拒绝：${result.reason}")
        }

    private fun rejectedReason(settings: SalarySettings): RateCalculator.RejectReason =
        when (val result = RateCalculator.validate(settings)) {
            is RateCalculator.SettingsValidation.Rejected -> result.reason
            is RateCalculator.SettingsValidation.Accepted ->
                throw AssertionError("期望拒绝，实际接受：$result")
        }

    @Test
    fun section38_dailyHoursNotPositiveIsRejected() {
        assertEquals(
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
            rejectedReason(settings(dailyHours = 0.0)),
        )
        assertEquals(
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
            rejectedReason(settings(dailyHours = -0.5)),
        )
        assertEquals(
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
            rejectedReason(settings(dailyHours = -8.0)),
        )
        // computeRates 是同一校验的抛异常版本，必须同样拒绝。
        assertThrows(IllegalArgumentException::class.java) {
            RateCalculator.computeRates(settings(dailyHours = 0.0))
        }
    }

    @Test
    fun section38_dailyHoursAbove24IsRejected() {
        assertEquals(
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
            rejectedReason(settings(dailyHours = 24.000_1)),
        )
        assertEquals(
            RateCalculator.RejectReason.DAILY_HOURS_OUT_OF_RANGE,
            rejectedReason(settings(dailyHours = 25.0)),
        )
        // 3.8 的写法是“大于 24”才拒绝，24 本身应可保存。
        val atLimit = accepted(settings(dailyHours = 24.0))
        assertEquals(10_000.0 / (21.75 * 24.0), atLimit.rates.hourlyRate, 1e-12)
    }

    @Test
    fun section38_amountNotPositiveIsRejected() {
        assertEquals(
            RateCalculator.RejectReason.AMOUNT_NOT_POSITIVE,
            rejectedReason(settings(mode = PayMode.MONTHLY, amount = 0.0)),
        )
        assertEquals(
            RateCalculator.RejectReason.AMOUNT_NOT_POSITIVE,
            rejectedReason(settings(mode = PayMode.HOURLY, amount = -3.0)),
        )
        assertThrows(IllegalArgumentException::class.java) {
            RateCalculator.computeRates(settings(amount = 0.0))
        }
    }

    @Test
    fun section38_negativeHolidayIsClampedToZero() {
        val result = accepted(settings(holidayDays = -3))
        assertTrue("假期天数为负必须标记为已归零", result.holidayClampedToZero)
        assertEquals("假期天数为负时 p′ 必须仍是 21.75", 21.75, result.rates.payDaysPerMonth, 0.0)
        assertEquals(10_000.0 / 174.0, result.rates.hourlyRate, 1e-12)
        // 归零不拒绝保存。
        val rates = RateCalculator.computeRates(settings(holidayDays = -3))
        assertEquals(21.75, rates.payDaysPerMonth, 0.0)
    }

    @Test
    fun section38_holidayAtOrAbovePayDaysTakesFloorOne() {
        // p = 21.75，假期 22 天时 p − x = −0.25，p′ 取下限 1，并提示已达上限。
        val above = accepted(settings(holidayDays = 22))
        assertEquals(1.0, above.rates.payDaysPerMonth, 0.0)
        assertTrue("假期天数大于等于 p 必须提示已达上限", above.holidayAtLimit)
        assertEquals("假期天数已达上限", RateCalculator.holidayLimitPrompt(above))
        assertEquals(10_000.0 / 8.0, above.rates.hourlyRate, 1e-12)

        // 假期天数等于 21.75 在 Int 模型下不可表示，用相邻的 21 与 22 覆盖边界：两者 p′ 均为 1。
        val adjacent = accepted(settings(holidayDays = 21))
        assertEquals(1.0, adjacent.rates.payDaysPerMonth, 0.0)

        // 假期 20 天时 p − x = 1.75 大于 1，不触发下限，也不应提示已达上限。
        val below = accepted(settings(holidayDays = 20))
        assertEquals(1.75, below.rates.payDaysPerMonth, 0.0)
        assertNull(RateCalculator.holidayLimitPrompt(below))
    }

    @Test
    fun section38_tinyHourlyRateUsesSixDecimals() {
        // 3.8 最后一行：时薪过小导致 d 超过 6 时取 6 位。
        val rates = RateCalculator.computeRates(settings(mode = PayMode.HOURLY, amount = 0.01))
        assertEquals(0.01, rates.hourlyRate, 0.0)
        assertEquals(6, rates.decimals)
        // 显示同样保留 6 位。
        assertEquals("0.000003", MoneyFormat.formatPlain(rates.hourlyRate / 3600.0, rates.decimals))
        // 更小的时薪仍然是 6 位，不会溢出到 7 位。
        val tinier = RateCalculator.computeRates(settings(mode = PayMode.HOURLY, amount = 1e-6))
        assertEquals(6, tinier.decimals)
    }

    @Test
    fun section38_crossMidnightSplitKeepsTwoDays() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDateTime.of(2026, 12, 7, 23, 0).atZone(zone).toInstant().toEpochMilli()
        val hourlyRate = 63.29113924050633
        val segment = Segment(
            startWallMs = start,
            durationMs = 2L * 3_600_000L,
            hourlyRate = hourlyRate,
            multiplier = 1.0,
        )
        val days = RateCalculator.splitByDay(listOf(segment), zone)
        assertEquals("必须拆成两天", 2, days.size)
        assertEquals("2026-12-07", days[0].dayKey)
        assertEquals("2026-12-08", days[1].dayKey)
        assertEquals(3_600_000L, days[0].durationMs)
        assertEquals(3_600_000L, days[1].durationMs)
        // 两日金额之和（取整前）必须等于会话金额。
        assertEquals(RateCalculator.sessionAmount(listOf(segment)), days.sumOf { it.amount }, 1e-9)
        assertEquals(hourlyRate, days[0].amount, 1e-9)
    }

    @Test
    fun section38_crossMidnightSplitAcrossThreeDays() {
        val zone = ZoneId.of("Asia/Shanghai")
        val start = LocalDateTime.of(2026, 12, 7, 23, 0).atZone(zone).toInstant().toEpochMilli()
        val segment = Segment(start, 26L * 3_600_000L, 50.0, 1.0)
        val days = RateCalculator.splitByDay(listOf(segment), zone)

        assertEquals(3, days.size)
        assertEquals(listOf("2026-12-07", "2026-12-08", "2026-12-09"), days.map { it.dayKey })
        assertEquals(1L * 3_600_000L, days[0].durationMs)
        assertEquals(24L * 3_600_000L, days[1].durationMs)
        assertEquals(1L * 3_600_000L, days[2].durationMs)
        assertEquals(26L * 3_600_000L, days.sumOf { it.durationMs })
        assertEquals(26.0 * 50.0, days.sumOf { it.amount }, 1e-9)
    }

    @Test
    fun section38_splitUsesZoneBoundaryAtLocalMidnight() {
        // 同一绝对时刻在 Asia/Shanghai 与 UTC 下属于不同日期，拆分必须按传入时区取零点。
        val start = Instant.parse("2026-12-07T15:30:00Z").toEpochMilli() // 上海 2026-12-07 23:30
        val segment = Segment(start, 2L * 3_600_000L, 10.0, 1.0)
        val shanghai = RateCalculator.splitByDay(listOf(segment), ZoneId.of("Asia/Shanghai"))
        val utc = RateCalculator.splitByDay(listOf(segment), ZoneId.of("UTC"))

        assertEquals(listOf("2026-12-07", "2026-12-08"), shanghai.map { it.dayKey })
        assertEquals(listOf("2026-12-07"), utc.map { it.dayKey })
        assertNotNull(utc.first())
        assertEquals(7_200_000L, utc.first().durationMs)
        // 两种时区下金额总和都与会话金额一致。
        assertEquals(RateCalculator.sessionAmount(listOf(segment)), shanghai.sumOf { it.amount }, 1e-9)
        assertEquals(RateCalculator.sessionAmount(listOf(segment)), utc.sumOf { it.amount }, 1e-9)
    }
}
