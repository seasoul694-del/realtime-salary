package com.realtimesalary.verify

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.Segment
import com.realtimesalary.domain.RateCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 独立验收用例：计划书 3.5 金额计算与精度、3.6 小数位自适应、3.5 月度汇总口径。
 *
 * 3.5 的两个实现约束在本文件用两种办法核对：
 * 1. 公式位精确比较，金额等于“时长毫秒 ÷ 3600000 × H × m”一次算出的双精度值；
 * 2. 源码静态检查（见验收报告）：全工程无按秒循环，金额只在分段粒度上一次算出。
 */
class Chapter35PrecisionAnd36DecimalsTest {

    @Test
    fun section35_segmentAmountMatchesFormulaExactly() {
        // 3 小时 17 分 41 秒 123 毫秒。
        val durationMs = ((3L * 60L + 17L) * 60L + 41L) * 1000L + 123L
        val hourlyRate = 63.29113924050633
        val multiplier = 1.5
        val expected = (durationMs.toDouble() / 3_600_000.0) * hourlyRate * multiplier
        // 位精确相等：任何按秒累加的实现都无法得到与公式完全相同的双精度值。
        assertEquals(expected, RateCalculator.segmentAmount(durationMs, hourlyRate, multiplier), 0.0)
    }

    @Test
    fun section35_eightHoursIsBitExactProductNotAccumulated() {
        val hourlyRate = 63.29113924050633
        val amount = RateCalculator.segmentAmount(28_800_000L, hourlyRate, 1.0)
        assertTrue(
            "8 小时的金额必须等于 8 × H 的位精确结果，逐秒累加会引入与公式不同的尾数",
            amount == 8.0 * hourlyRate,
        )
    }

    @Test
    fun section35_sessionAmountIsSumOfSegmentAmounts() {
        val h = 63.29113924050633
        val segments = listOf(
            Segment(0L, 3_600_000L, h, 1.0),
            Segment(3_600_000L, 7_200_000L, h, 1.5),
            Segment(10_800_000L, 1_234_567L, h, 2.0),
            Segment(12_034_567L, 28_800_000L, h, 3.0),
        )
        val expected = segments.sumOf { it.durationMs.toDouble() / 3_600_000.0 * it.hourlyRate * it.multiplier }
        assertEquals(expected, RateCalculator.sessionAmount(segments), 1e-9)
    }

    @Test
    fun section35_roundingIsHalfUp() {
        // 3.5：显示时四舍五入，采用 HALF_UP。2.675 在二进制里略小于 2.675，直接乘 100 取整会得到 2.67。
        assertEquals(2.68, MoneyFormat.roundToCents(2.675), 0.0)
        assertEquals(0.01, MoneyFormat.roundToCents(0.005), 0.0)
        assertEquals(1.01, MoneyFormat.roundToCents(1.005), 0.0)
        assertEquals("2.68", MoneyFormat.formatPlain(2.675, 2))
        assertEquals("0.01", MoneyFormat.formatPlain(0.005, 2))
    }

    @Test
    fun section35_monthlyTotalRoundsEachDayFirstThenSums() {
        // 3.5：月度汇总先按单日金额四舍五入到分，再把各日相加。
        // 三天各 0.005 元，逐日进位后应为 0.03 元；若先求和再取整只会得到 0.02 元。
        val total = RateCalculator.monthTotal(listOf(0.005, 0.005, 0.005))
        assertEquals(0.03, total, 1e-12)
        assertEquals("0.03", MoneyFormat.formatPlain(total, 2))

        // 19 个 506.3291139… 加 1 个 100.005 元：19 × 506.33 + 100.01 = 9720.28。
        val days = List(19) { 506.3291139240506 } + 100.005
        assertEquals(9720.28, RateCalculator.monthTotal(days), 1e-9)
    }

    @Test
    fun section36_sevenRowsOfTable() {
        // 计划书 3.6 表格逐行：时薪、每秒增量（保留 4 位）、推荐小数位。
        data class Row(val hourlyRate: Double, val perSecond: String, val decimals: Int)

        val rows = listOf(
            Row(200.0, "0.0556", 2),
            Row(63.29, "0.0176", 2),
            Row(36.0, "0.0100", 2),
            Row(30.0, "0.0083", 3),
            Row(20.0, "0.0056", 3),
            Row(3.6, "0.0010", 3),
            Row(3.0, "0.0008", 4),
        )
        for (row in rows) {
            assertEquals(
                "H=${row.hourlyRate} 的每秒增量",
                row.perSecond,
                MoneyFormat.formatPlain(row.hourlyRate / 3600.0, 4),
            )
            assertEquals(
                "H=${row.hourlyRate} 的推荐小数位",
                row.decimals,
                MoneyFormat.adaptiveDecimals(row.hourlyRate),
            )
        }
    }

    @Test
    fun section36_resultIsClampedToTwoThroughSix() {
        // H 很大时下取整到 2，H 极小时上取整到 6，中间不越界。
        assertEquals(2, MoneyFormat.adaptiveDecimals(7_200.0))
        assertEquals(2, MoneyFormat.adaptiveDecimals(200.0))
        assertEquals(6, MoneyFormat.adaptiveDecimals(0.000_1))
        assertEquals(6, MoneyFormat.adaptiveDecimals(1e-9))
        val samples = listOf(1e-6, 0.000_1, 0.01, 0.36, 3.0, 20.0, 36.0, 63.29, 200.0, 3600.0, 7_200.0)
        for (hourlyRate in samples) {
            val decimals = MoneyFormat.adaptiveDecimals(hourlyRate)
            assertTrue("H=$hourlyRate 的小数位 $decimals 必须落在 2 至 6", decimals in 2..6)
        }
    }

    @Test
    fun section36_boundaryAt36AndThreePointSix() {
        // 3.6：H = 36 时 3600 ÷ 36 = 100，log10 = 2.00，ceil = 2。
        assertEquals(2, MoneyFormat.adaptiveDecimals(36.0))
        // H = 3.6 时 3600 ÷ 3.6 = 1000，log10 = 3.00，ceil = 3。
        assertEquals(3, MoneyFormat.adaptiveDecimals(3.6))
        // 边界两侧按公式各进一位：H 略大于 36 仍为 2；H 略小于 36 变为 3。
        assertEquals(2, MoneyFormat.adaptiveDecimals(36.000_1))
        assertEquals(3, MoneyFormat.adaptiveDecimals(35.999_9))
        // H 略大于 3.6 仍为 3；H 略小于 3.6 变为 4。
        assertEquals(3, MoneyFormat.adaptiveDecimals(3.600_01))
        assertEquals(4, MoneyFormat.adaptiveDecimals(3.599_99))
    }

    @Test
    fun section36_manualOverrideAcceptsTwoThreeFour() {
        // 3.6：用户可把小数位固定为 2、3 或 4，覆盖自动规则。
        assertEquals(2, MoneyFormat.resolveDecimals(200.0, 2))
        assertEquals(3, MoneyFormat.resolveDecimals(200.0, 3))
        assertEquals(4, MoneyFormat.resolveDecimals(200.0, 4))
        assertEquals(2, MoneyFormat.resolveDecimals(200.0, MoneyFormat.AUTO_DECIMALS))
    }
}
