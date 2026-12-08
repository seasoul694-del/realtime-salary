package com.realtimesalary.core

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10
import kotlin.math.round

/**
 * 金额精度与显示格式，对应计划书 3.5、3.6、3.8 的最后一行。
 *
 * 三个统一口径：
 * - 显示小数位 d 由时薪自适应推出，也可被用户固定为 2、3 或 4 位；0 表示自适应。
 * - 所有舍入一律 HALF_UP。Kotlin 的 String.format、java.text.DecimalFormat 默认是
 *   HALF_EVEN，不能直接用于本项目，因此这里先转 BigDecimal 再 setScale。
 * - 金额在内存中以 Double 保存，只在舍入的瞬间转成 BigDecimal，
 *   避免 0.125、2.675 这类二进制浮点在 .5 边界上的表示误差。
 */
object MoneyFormat {

    /** 小数位取 0 表示按 3.6 节公式自适应。 */
    const val AUTO_DECIMALS: Int = 0

    /** 3.6 节公式的下限。 */
    const val MIN_DECIMALS: Int = 2

    /** 3.6 节公式的上限，也是 3.8 节“时薪过小导致 d 超过 6”时的取值。 */
    const val MAX_DECIMALS: Int = 6

    /** 用户手动覆盖小数位时允许的取值。 */
    val OVERRIDE_DECIMALS: Set<Int> = setOf(2, 3, 4)

    /**
     * 3.6 节公式：d = clamp(ceil(log10(3600 ÷ H)), 2, 6)。
     *
     * 3600 ÷ H 恰好是 10 的整数次幂时（H = 36 得 100，H = 3.6 得 1000），
     * log10 的浮点结果可能落在整数上方 1 ulp 处，直接 ceil 会多进一位。
     * 这里先在 1e-9 的对数容差内吸附到整数再上取整。该容差远小于 3.6 表格
     * 相邻两行在对数上的间距（最小的 1.7550 与 2.0792 相差 0.32），
     * 不会改变 3.6 表格任何一行的结论。
     *
     * @throws IllegalArgumentException 时薪非正或非有限数值时拒绝计算。
     */
    fun adaptiveDecimals(hourlyRate: Double): Int {
        require(hourlyRate.isFinite() && hourlyRate > 0.0) {
            "时薪必须为大于 0 的有限数值，实际为 $hourlyRate"
        }
        val rawExponent = log10(SECONDS_PER_HOUR / hourlyRate)
        val nearestInteger = round(rawExponent)
        val stabilized = if (abs(rawExponent - nearestInteger) < LOG10_SNAP_TOLERANCE) {
            nearestInteger
        } else {
            rawExponent
        }
        return ceil(stabilized).toInt().coerceIn(MIN_DECIMALS, MAX_DECIMALS)
    }

    /**
     * 解析最终显示小数位：[override] 为 0 时按 3.6 节自适应，为 2、3、4 时直接采用。
     *
     * @throws IllegalArgumentException [override] 不是 0、2、3、4 时拒绝。
     */
    fun resolveDecimals(hourlyRate: Double, override: Int): Int = when {
        override == AUTO_DECIMALS -> adaptiveDecimals(hourlyRate)
        override in OVERRIDE_DECIMALS -> override
        else -> throw IllegalArgumentException("小数位只允许自动（0）或 2、3、4，实际为 $override")
    }

    /**
     * 按 HALF_UP 四舍五入到指定小数位，返回 Double。
     *
     * 3.5 节的“单日金额四舍五入到分”调用 [roundToCents]。
     */
    fun roundTo(amount: Double, decimals: Int): Double {
        require(amount.isFinite()) { "金额必须为有限数值，实际为 $amount" }
        require(decimals in 0..MAX_DECIMALS) { "小数位必须在 0 到 $MAX_DECIMALS 之间，实际为 $decimals" }
        return BigDecimal.valueOf(amount).setScale(decimals, RoundingMode.HALF_UP).toDouble()
    }

    /** 四舍五入到分，即 2 位小数。 */
    fun roundToCents(amount: Double): Double = roundTo(amount, 2)

    /**
     * 输出不带千分位的金额文本，固定保留 [decimals] 位小数。
     *
     * 例：506.32911392405066 保留 2 位得到 "506.33"。
     */
    fun formatPlain(amount: Double, decimals: Int): String {
        require(amount.isFinite()) { "金额必须为有限数值，实际为 $amount" }
        require(decimals in 0..MAX_DECIMALS) { "小数位必须在 0 到 $MAX_DECIMALS 之间，实际为 $decimals" }
        return BigDecimal.valueOf(amount)
            .setScale(decimals, RoundingMode.HALF_UP)
            .toPlainString()
    }

    /**
     * 输出带千分位的金额文本，固定保留 [decimals] 位小数。
     *
     * 整数部分每三位插一个逗号，小数部分不动，例如 "1,234,567.89"。
     * 千分位只影响输出文本，不影响 [formatPlain] 与任何计算。
     */
    fun formatGrouped(amount: Double, decimals: Int): String {
        val plain = formatPlain(amount, decimals)
        val negative = plain.startsWith('-')
        val unsigned = if (negative) plain.substring(1) else plain
        val dotIndex = unsigned.indexOf('.')
        val integerPart = if (dotIndex >= 0) unsigned.substring(0, dotIndex) else unsigned
        val fractionPart = if (dotIndex >= 0) unsigned.substring(dotIndex) else ""
        val groupedInteger = buildString {
            integerPart.forEachIndexed { index, digit ->
                if (index > 0 && (integerPart.length - index) % 3 == 0) {
                    append(',')
                }
                append(digit)
            }
        }
        return buildString {
            if (negative) append('-')
            append(groupedInteger)
            append(fractionPart)
        }
    }

    /** 按 [grouped] 选择 [formatPlain] 或 [formatGrouped]。 */
    fun format(amount: Double, decimals: Int, grouped: Boolean = false): String =
        if (grouped) formatGrouped(amount, decimals) else formatPlain(amount, decimals)

    private const val SECONDS_PER_HOUR: Double = 3600.0

    private const val LOG10_SNAP_TOLERANCE: Double = 1e-9
}
