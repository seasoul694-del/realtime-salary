package com.realtimesalary.verify.schedule

import com.realtimesalary.data.HomeMode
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
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.log10

/**
 * T10 独立验收的共用夹具与独立复算表。
 *
 * 本文件由验收员自行编写，不复用实现者测试里的任何夹具，也不复用被验收实现的任何公式：
 * [Ref] 里的 D、H_eff、分段金额、每秒跳动、小数位全部按排期计划书第 3 章与设计文档 2.3 的
 * 原文式子重写一遍，用来与实现输出逐位对照。若实现写错公式，两边会分歧。
 *
 * 统一设定取排期计划书 3.7 与设计文档 2.3 的同一组：M = 10000、p = 21.75、x = 2、h = 8。
 */

/** 固定时区，避免断言依赖机器时区；与设计文档 2.7 的样例同一时区。 */
internal val VZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 验收统一薪资设置：月薪 10000、每日工时 8、月计薪天数 21.75、假期 2、小数位自适应。 */
internal fun settings(
    amount: Double = 10_000.0,
    dailyHours: Double = 8.0,
    holidayDays: Int = 2,
    decimals: Int = 0,
): SalarySettings = SalarySettings(
    mode = PayMode.MONTHLY,
    amount = amount,
    dailyHours = dailyHours,
    holidayDays = holidayDays,
    payDaysPerMonth = 21.75,
    decimals = decimals,
    keepScreenOn = false,
    backgroundNotification = false,
)

/**
 * 独立复算表：只按文档原文写公式，不调用被验收的 ScheduleCalculator 与 RateCalculator。
 *
 * 与实现的分工：实现负责「算出这些量」，本对象负责「按文档自己算一遍这些量应该是多少」。
 */
internal object Ref {

    /** 排期计划书 3.1：月薪 M。 */
    const val MONTHLY: Double = 10_000.0

    /** 排期计划书 3.1：月计薪天数 p。 */
    const val PAY_DAYS: Double = 21.75

    /** 排期计划书 3.1：假期天数 x。 */
    const val HOLIDAY_DAYS: Int = 2

    /** 排期计划书 3.1：每日工时 h。 */
    const val DAILY_HOURS: Double = 8.0

    /** 计划书 3.3 与设计文档 F-1：p′ = max(p − x, 1)。 */
    val effectivePayDays: Double = (PAY_DAYS - HOLIDAY_DAYS).coerceAtLeast(1.0)

    /** 计划书 3.2 与设计文档 F-2：D = M ÷ p′。 */
    val dailyWage: Double = MONTHLY / effectivePayDays

    /** 计划书 3.2 与设计文档 F-3：H = D ÷ h。 */
    val standardHourlyRate: Double = dailyWage / DAILY_HOURS

    /** 设计文档 F-5：H_eff = D ÷ W，W 由分钟换小时。 */
    fun hourlyRate(windowMinutes: Int): Double = dailyWage / (windowMinutes.toDouble() / 60.0)

    /** 设计文档 F-6：每秒跳动 = H_eff ÷ 3600，不取整。 */
    fun perSecond(hourlyRate: Double): Double = hourlyRate / 3600.0

    /** 设计文档 F-7：d = clamp(ceil(log10(3600 ÷ H_eff)), 2, 6)。 */
    fun decimals(hourlyRate: Double): Int =
        ceil(log10(3600.0 / hourlyRate)).toInt().coerceIn(2, 6)

    /** 设计文档 F-9：段金额 = (已过毫秒 ÷ 3600000) × H_eff × m。 */
    fun segmentAmount(durationMs: Long, hourlyRate: Double, multiplier: Double): Double =
        (durationMs.toDouble() / 3_600_000.0) * hourlyRate * multiplier
}

/** 一段窗口，参数一律写成分与时。 */
internal fun window(
    startHour: Int,
    startMinute: Int,
    endHour: Int,
    endMinute: Int,
    multiplier: Double,
): ScheduleWindow = ScheduleWindow(
    startMinute = startHour * 60 + startMinute,
    endMinute = endHour * 60 + endMinute,
    multiplier = multiplier,
)

/** 设计文档 2.3 与 3.7 的两段样例：09:00–12:00（1.0）与 13:00–18:00（第二段倍率可调）。 */
internal fun twoWindowSchedule(
    secondMultiplier: Double = 1.5,
    enabled: Boolean = true,
    enabledFromDayKey: String = "2026-12-08",
): WorkSchedule = WorkSchedule(
    windows = listOf(
        window(9, 0, 12, 0, 1.0),
        window(13, 0, 18, 0, secondMultiplier),
    ),
    enabled = enabled,
    enabledFromDayKey = enabledFromDayKey,
)

/** 用给定窗口列表造排期配置。 */
internal fun scheduleOf(
    windows: List<ScheduleWindow>,
    enabled: Boolean = true,
    enabledFromDayKey: String = "2026-12-08",
): WorkSchedule = WorkSchedule(windows = windows, enabled = enabled, enabledFromDayKey = enabledFromDayKey)

/** 本地墙钟毫秒，固定使用 [VZONE]。 */
internal fun wallOf(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int,
    second: Int = 0,
    millisecond: Int = 0,
): Long = LocalDateTime.of(year, month, day, hour, minute, second, millisecond * 1_000_000)
    .atZone(VZONE)
    .toInstant()
    .toEpochMilli()

/** 本地日期，写成短式便于断言。 */
internal fun day(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

/** 验收用账本，未给出的部分一律为空，避免夹具里混进与用例无关的数据。 */
internal fun verifyLedger(
    settings: SalarySettings = settings(),
    schedule: WorkSchedule = WorkSchedule(),
    scheduleDays: List<ScheduleDayRecord> = emptyList(),
    sessions: List<WorkSession> = emptyList(),
    activeSessionId: String? = null,
    homeMode: HomeMode = HomeMode.REALTIME,
): Ledger = Ledger(
    version = LedgerCodec.CURRENT_VERSION,
    settings = settings,
    sessions = sessions,
    activeSessionId = activeSessionId,
    lastHeartbeatWallMs = 0L,
    homeMode = homeMode,
    schedule = schedule,
    scheduleDays = scheduleDays,
)

/**
 * 记录型存储端口，验收自带，不复用实现者测试的替身。
 *
 * @property savedLedgers 每次成功写盘收到的账本，用于断言「写了几次」「写了什么」。
 * @property failAfterSuccess 已成功写盘 [failAfterSuccess] 次之后开始失败，用于补结算中途失败。
 */
internal class MemoryGateway(
    private var current: Ledger,
    var failNextSave: Boolean = false,
    var failAfterSuccess: Int? = null,
) : LedgerGateway {

    val savedLedgers: MutableList<Ledger> = mutableListOf()

    /** 当前落盘内容，写盘失败时不会变化。 */
    val currentLedger: Ledger get() = current

    override suspend fun loadLedger(): LedgerLoad = LedgerLoad(current, LedgerSource.PRIMARY)

    override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
        val budget = failAfterSuccess
        if (failNextSave || (budget != null && savedLedgers.size >= budget)) {
            failNextSave = false
            return SaveOutcome(false, "验收替身：模拟写盘失败")
        }
        current = ledger
        savedLedgers += ledger
        return SaveOutcome(true)
    }
}

/**
 * 源码静态核对用的定位器。
 *
 * 单元测试的工作目录是模块目录 `app/`，但为避免不同调用方式下路径不同，
 * 这里从 user.dir 起向上最多找四层，命中 `src/main/java/com/realtimesalary` 即认为找到模块目录。
 */
internal object Sources {

    /** 模块目录，含 `src/main/java/com/realtimesalary` 的那一层。 */
    val moduleDir: File by lazy {
        val start = File(System.getProperty("user.dir")).absoluteFile
        var candidate: File? = start
        val found = generateSequence {
            val current = candidate
            candidate = current?.parentFile
            current
        }.take(5).firstOrNull { dir ->
            File(dir, "src/main/java/com/realtimesalary/ui/RealTimeSalaryApp.kt").isFile
        }
        found ?: error(
            "找不到模块目录：user.dir=${start.path}，" +
                "期望在其上四层内存在 src/main/java/com/realtimesalary/ui/RealTimeSalaryApp.kt",
        )
    }

    /** 主源码根目录 `src/main/java`。 */
    val mainJava: File get() = File(moduleDir, "src/main/java")

    /** 资源目录 `src/main/res`。 */
    val mainRes: File get() = File(moduleDir, "src/main/res")

    /** 读取主源码里的 Kotlin 文件。 */
    fun kotlin(relativePath: String): String {
        val file = File(mainJava, relativePath)
        check(file.isFile) { "缺少源码文件：${file.path}" }
        return file.readText(Charsets.UTF_8)
    }

    /** 读取资源文件。 */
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

    /** 精确统计子串出现次数。 */
    fun count(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var index = haystack.indexOf(needle)
        var total = 0
        while (index >= 0) {
            total += 1
            index = haystack.indexOf(needle, index + needle.length)
        }
        return total
    }
}
