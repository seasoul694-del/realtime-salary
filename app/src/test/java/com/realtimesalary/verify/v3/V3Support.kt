package com.realtimesalary.verify.v3

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.log10

/**
 * v0.3.0 独立验收的共用夹具与独立复算表。
 *
 * 本文件由独立验收编写，不复用实现者测试的任何夹具，也不复用 verify/schedule 的旧夹具；
 * [Calc] 里的公式只按交接文档与排期计划书原文重写，不调用被验收的 ScheduleCalculator、
 * RateCalculator 与 ScheduleMaterializer 的推导结果作为期望值。
 */

/** 固定时区，避免断言依赖机器时区。 */
internal val V3_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 验收统一薪资设置：月薪 10000、每日工时 8、月计薪天数 21.75、假期 2、小数位自适应。 */
internal fun v3Settings(
    amount: Double = 10_000.0,
    dailyHours: Double = 8.0,
    holidayDays: Int = 2,
): SalarySettings = SalarySettings(
    mode = PayMode.MONTHLY,
    amount = amount,
    dailyHours = dailyHours,
    holidayDays = holidayDays,
    payDaysPerMonth = 21.75,
    decimals = 0,
    keepScreenOn = false,
    backgroundNotification = false,
)

/**
 * 独立复算表。
 *
 * 公式来源：排期计划书 3.1–3.6 与设计文档 2.3 的 F-1 至 F-11，与实现无调用关系。
 */
internal object Calc {

    const val MONTHLY: Double = 10_000.0
    const val PAY_DAYS: Double = 21.75
    const val HOLIDAY_DAYS: Int = 2
    const val DAILY_HOURS: Double = 8.0

    /** p′ = max(p − x, 1)。 */
    val effectivePayDays: Double = (PAY_DAYS - HOLIDAY_DAYS).coerceAtLeast(1.0)

    /** D = M ÷ p′，实测 506.32911392405066。 */
    val dailyWage: Double = MONTHLY / effectivePayDays

    /** H = D ÷ h。 */
    val standardHourlyRate: Double = dailyWage / DAILY_HOURS

    /** H_eff = D ÷ (W ÷ 60)，W 是当日生效那一套的窗口总分钟数。 */
    fun hourlyRate(windowMinutes: Int): Double = dailyWage / (windowMinutes.toDouble() / 60.0)

    /** 每秒跳动 = H_eff ÷ 3600，不取整。 */
    fun perSecond(hourlyRate: Double): Double = hourlyRate / 3600.0

    /** d = clamp(ceil(log10(3600 ÷ H_eff)), 2, 6)。 */
    fun decimals(hourlyRate: Double): Int =
        ceil(log10(3600.0 / hourlyRate)).toInt().coerceIn(2, 6)

    /** 段金额 = (已过毫秒 ÷ 3600000) × H_eff × m。 */
    fun segmentAmount(durationMs: Long, hourlyRate: Double, multiplier: Double): Double =
        (durationMs.toDouble() / 3_600_000.0) * hourlyRate * multiplier

    /** 金额先按 R-2 四舍五入到分再换算成整数分。 */
    fun centsOf(amount: Double): Long =
        if (!amount.isFinite()) 0L else BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).unscaledValue().toLong()

    /** 四舍五入到分后的两位小数字符串，与界面同样的 HALF_UP。 */
    fun money2(amount: Double): String =
        BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).toPlainString()
}

/** 本地墙钟毫秒，固定使用 [V3_ZONE]。 */
internal fun v3Wall(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
    second: Int = 0,
): Long = LocalDateTime.of(year, month, day, hour, minute, second)
    .atZone(V3_ZONE)
    .toInstant()
    .toEpochMilli()

/** 本地时间。 */
internal fun v3At(year: Int, month: Int, day: Int, hour: Int, minute: Int): LocalDateTime =
    LocalDateTime.of(year, month, day, hour, minute)

/** 本地日期。 */
internal fun v3Day(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

/** 一天的毫秒数。 */
internal const val DAY_MS: Long = 86_400_000L

/** 2026 年 12 月关键日期：7 日周一、11 日周五、12 日周六、13 日周日、14 日周一。 */
internal val MON: LocalDate = v3Day(2026, 12, 7)
internal val FRI: LocalDate = v3Day(2026, 12, 11)
internal val SAT: LocalDate = v3Day(2026, 12, 12)
internal val SUN: LocalDate = v3Day(2026, 12, 13)
internal val NEXT_MON: LocalDate = v3Day(2026, 12, 14)

/**
 * 源码定位器：从 user.dir 起向上最多找五层，命中 `src/main/java/com/realtimesalary/ui/RealTimeSalaryApp.kt`
 * 即认为找到模块目录 `app/`。
 */
internal object V3Sources {

    val moduleDir: File by lazy {
        val start = File(System.getProperty("user.dir")).absoluteFile
        var candidate: File? = start
        val found = generateSequence {
            val current = candidate
            candidate = current?.parentFile
            current
        }.take(6).firstOrNull { dir ->
            File(dir, "src/main/java/com/realtimesalary/ui/RealTimeSalaryApp.kt").isFile
        }
        found ?: error("找不到模块目录：user.dir=${start.path}")
    }

    val mainJava: File get() = File(moduleDir, "src/main/java")
    val mainRes: File get() = File(moduleDir, "src/main/res")

    /** 读取主源码里的 Kotlin 文件，路径相对 `src/main/java`。 */
    fun kotlin(relativePath: String): String {
        val file = File(mainJava, relativePath)
        check(file.isFile) { "缺少源码文件：${file.path}" }
        return file.readText(Charsets.UTF_8)
    }

    /** 读取主资源文件，路径相对 `src/main/res`。 */
    fun res(relativePath: String): String {
        val file = File(mainRes, relativePath)
        check(file.isFile) { "缺少资源文件：${file.path}" }
        return file.readText(Charsets.UTF_8)
    }

    /** 主源码里的全部 Kotlin 文件。 */
    fun allKotlinFiles(): List<File> =
        mainJava.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    /** 主资源里的全部 XML 文件。 */
    fun allXmlFiles(): List<File> =
        mainRes.walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()

    /** 精确统计子串出现次数，允许重叠。 */
    fun count(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var index = haystack.indexOf(needle)
        var total = 0
        while (index >= 0) {
            total += 1
            index = haystack.indexOf(needle, index + 1)
        }
        return total
    }

    /** 文件相对路径的稳定短名，用于断言里的定位信息。 */
    fun shortPath(file: File, root: File): String =
        file.relativeTo(root).path.replace('\\', '/')

    /** 对文件列表按固定格式做源码核对。 */
    fun format(count: Int, unit: String = "处"): String = String.format(Locale.ROOT, "%d %s", count, unit)
}
