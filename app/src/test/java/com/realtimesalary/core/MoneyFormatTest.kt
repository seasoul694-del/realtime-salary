package com.realtimesalary.core

import kotlin.math.ceil
import kotlin.math.log10
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 覆盖计划书 3.6 的小数位表与 3.5 的四项精度口径。
 */
class MoneyFormatTest {

    /**
     * UT-08：3.6 节表格逐行核对，含每秒增量、推荐小数位与计算式的上取整结论。
     *
     * 表中 63.29 那一行的“计算式”列写的是 ceil(1.76)=2；按 3600 ÷ 63.29 复算，
     * log10 = 1.7549674，两位小数是 1.75，1.76 是书写时把 1.75496 当作 1.7550 进位造成的。
     * 上取整结论仍为 2，不影响 d 的取值，差异记录在 [section36LogColumnDiscrepancy]。
     */
    @Test
    fun ut08_decimalTableMatchesSection36RowByRow() {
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
                "3.6 表 H=${row.hourlyRate} 的每秒增量",
                row.perSecond,
                MoneyFormat.formatPlain(row.hourlyRate / 3600.0, 4),
            )
            assertEquals(
                "3.6 表 H=${row.hourlyRate} 的推荐小数位",
                row.decimals,
                MoneyFormat.adaptiveDecimals(row.hourlyRate),
            )
            assertEquals(
                "3.6 表 H=${row.hourlyRate} 的 ceil(log10(3600 ÷ H))",
                row.decimals,
                ceil(log10(3600.0 / row.hourlyRate)).toInt(),
            )
        }
    }

    /**
     * 3.6 表 63.29 行的中间值差异单独留证：精确值两位小数是 1.75，不是表中写的 1.76；
     * 用 3.7 的 H = 63.2911 复算同样是 1.75。两处的 ceil 都是 2。
     */
    @Test
    fun section36LogColumnDiscrepancy() {
        assertEquals("1.75", MoneyFormat.formatPlain(log10(3600.0 / 63.29), 2))
        assertEquals("1.75", MoneyFormat.formatPlain(log10(3600.0 / 63.2911), 2))
        assertEquals(2, MoneyFormat.adaptiveDecimals(63.2911))
    }

    /** H = 36 是公式在 10 的整数次幂上的边界，log10(100) = 2，不得多进一位。 */
    @Test
    fun decimalsAtH36BoundaryIsTwo() {
        assertEquals(2, MoneyFormat.adaptiveDecimals(36.0))
        assertEquals(2.0, log10(3600.0 / 36.0), 1e-12)
        assertEquals("0.0100", MoneyFormat.formatPlain(36.0 / 3600.0, 4))
    }

    /** H = 3.6 是第二个 10 的整数次幂边界，log10(1000) = 3，不得多进一位。 */
    @Test
    fun decimalsAtH3Point6BoundaryIsThree() {
        assertEquals(3, MoneyFormat.adaptiveDecimals(3.6))
        assertEquals(3.0, log10(3600.0 / 3.6), 1e-12)
        assertEquals("0.0010", MoneyFormat.formatPlain(3.6 / 3600.0, 4))
    }

    /** 3.6 公式下限：ceil 结果小于 2 时取 2。 */
    @Test
    fun decimalsClampLowerBoundIsTwo() {
        assertEquals(2, MoneyFormat.adaptiveDecimals(3600.0))
        assertEquals(2, MoneyFormat.adaptiveDecimals(7200.0))
        assertEquals(2, MoneyFormat.adaptiveDecimals(200_000.0))
        assertEquals(2, MoneyFormat.adaptiveDecimals(36.0))
    }

    /** 3.6 公式上限与 3.8 最后一行：ceil 结果超过 6 时取 6。 */
    @Test
    fun decimalsClampUpperBoundIsSix() {
        assertEquals(6, MoneyFormat.adaptiveDecimals(0.0036))
        assertEquals(6, MoneyFormat.adaptiveDecimals(0.001))
        assertEquals(6, MoneyFormat.adaptiveDecimals(0.000001))
    }

    /** 3.6 与 3.8：时薪非正或非有限数值时必须先拒绝，不做任何 clamp 兜底。 */
    @Test
    fun hourlyRateMustBePositiveAndFinite() {
        val invalidRates = listOf(
            0.0,
            -0.0,
            -1.0,
            -0.0001,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY,
        )
        for (rate in invalidRates) {
            assertThrows(
                "H=$rate 应当被拒绝",
                IllegalArgumentException::class.java,
            ) {
                MoneyFormat.adaptiveDecimals(rate)
            }
        }
    }

    /** 3.6 与 3.8：手动覆盖只允许 2、3、4，0 表示回到自适应。 */
    @Test
    fun decimalsOverrideAcceptsTwoThreeFour() {
        assertEquals(0, MoneyFormat.AUTO_DECIMALS)
        assertEquals(2, MoneyFormat.resolveDecimals(63.29, MoneyFormat.AUTO_DECIMALS))
        assertEquals(2, MoneyFormat.resolveDecimals(3.0, 2))
        assertEquals(3, MoneyFormat.resolveDecimals(3.0, 3))
        assertEquals(4, MoneyFormat.resolveDecimals(3.0, 4))
        assertEquals(3, MoneyFormat.resolveDecimals(200.0, 3))
    }

    /** 3.6：2、3、4 以外的覆盖值一律拒绝。 */
    @Test
    fun decimalsOverrideRejectsOtherValues() {
        for (invalid in listOf(-1, 1, 5, 6, 7, 100)) {
            assertThrows(
                "decimals=$invalid 应当被拒绝",
                IllegalArgumentException::class.java,
            ) {
                MoneyFormat.resolveDecimals(63.29, invalid)
            }
        }
    }

    /** 3.5：显示舍入用 HALF_UP，.5 一律进位，不退到偶数。 */
    @Test
    fun halfUpRoundsMidpointAwayFromZero() {
        assertEquals("0.13", MoneyFormat.formatPlain(0.125, 2))
        assertEquals("2.68", MoneyFormat.formatPlain(2.675, 2))
        assertEquals("1.01", MoneyFormat.formatPlain(1.005, 2))
        assertEquals("10.01", MoneyFormat.formatPlain(10.005, 2))
        assertEquals("0.01", MoneyFormat.formatPlain(0.005, 2))
        assertEquals("0.00", MoneyFormat.formatPlain(0.004, 2))
        assertEquals("0.0001", MoneyFormat.formatPlain(0.00005, 4))
        assertEquals("0.0000", MoneyFormat.formatPlain(0.00004, 4))
        assertEquals(0.13, MoneyFormat.roundTo(0.125, 2), 0.0)
        assertEquals(2.68, MoneyFormat.roundTo(2.675, 2), 0.0)
        assertEquals(0.01, MoneyFormat.roundToCents(0.005), 0.0)
    }

    /** 3.5：不带千分位与带千分位两种输出，位数固定，数值一致。 */
    @Test
    fun plainAndGroupedOutputs() {
        assertEquals("506.33", MoneyFormat.formatPlain(506.32911392405066, 2))
        assertEquals("1234567.89", MoneyFormat.formatPlain(1234567.891, 2))
        assertEquals("1,234,567.89", MoneyFormat.formatGrouped(1234567.891, 2))
        assertEquals("506.33", MoneyFormat.format(506.32911392405066, 2))
        assertEquals("506.33", MoneyFormat.format(506.32911392405066, 2, grouped = false))
        assertEquals("1,234,567.89", MoneyFormat.format(1234567.891, 2, grouped = true))
        assertEquals("0.00", MoneyFormat.formatPlain(0.0, 2))
        assertEquals("0.0000", MoneyFormat.formatPlain(0.0, 4))
        assertEquals("0.000000", MoneyFormat.formatPlain(0.0, 6))
        assertEquals("1.0000", MoneyFormat.formatPlain(1.0, 4))
        assertEquals("1,000.00", MoneyFormat.formatGrouped(1_000.0, 2))
        assertEquals("999.99", MoneyFormat.formatGrouped(999.99, 2))
        assertEquals("12,345,678.90", MoneyFormat.formatGrouped(12_345_678.9, 2))
        assertEquals("0.01758", MoneyFormat.formatPlain(63.29113924050633 / 3600.0, 5))
        assertEquals("506.3291", MoneyFormat.formatPlain(506.32911392405066, 4))
    }

    /** 3.5：小数位越界或金额非有限时拒绝，避免静默产生错误文本。 */
    @Test
    fun formatRejectsOutOfRangeArguments() {
        assertThrows(IllegalArgumentException::class.java) {
            MoneyFormat.formatPlain(1.0, 7)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MoneyFormat.formatPlain(1.0, -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MoneyFormat.formatPlain(Double.NaN, 2)
        }
        assertThrows(IllegalArgumentException::class.java) {
            MoneyFormat.roundTo(Double.POSITIVE_INFINITY, 2)
        }
    }
}
