package com.realtimesalary.verify.v4

import com.realtimesalary.core.ClockReading
import com.realtimesalary.core.TimeSource
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.SessionEngine
import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.log10

/**
 * v0.4 独立验收的共用夹具与独立复算表。
 *
 * 本文件由独立验收方编写，不复用实现方测试夹具（EngineLedgerTestSupport、V3Support、
 * ScheduleVerifySupport 等）；[V4Calc] 只按项目计划书第 3 章、排期设计文档 2.3 与 4.5
 * 的公式重写，不调用被测实现推导期望值。
 */

/** 固定时区，避免断言依赖机器时区。 */
internal val V4_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 一小时的毫秒数。 */
internal const val V4_HOUR_MS: Long = 3_600_000L

/** 一天的毫秒数。 */
internal const val V4_DAY_MS: Long = 86_400_000L

internal fun v4Day(year: Int, month: Int, day: Int): LocalDate = LocalDate.of(year, month, day)

/** 固定 [V4_ZONE] 下的本地墙钟毫秒。 */
internal fun v4Wall(
    day: LocalDate,
    hour: Int,
    minute: Int = 0,
    second: Int = 0,
): Long = LocalDateTime.of(day.year, day.monthValue, day.dayOfMonth, hour, minute, second)
    .atZone(V4_ZONE)
    .toInstant()
    .toEpochMilli()

internal fun v4Wall(
    year: Int,
    month: Int,
    day: Int,
    hour: Int,
    minute: Int = 0,
    second: Int = 0,
): Long = v4Wall(v4Day(year, month, day), hour, minute, second)

/** 墙钟毫秒在 [V4_ZONE] 下的本地日期。 */
internal fun v4DateOf(wallMs: Long): LocalDate =
    Instant.ofEpochMilli(wallMs).atZone(V4_ZONE).toLocalDate()

internal fun v4Settings(
    mode: PayMode = PayMode.MONTHLY,
    amount: Double = 10_000.0,
    dailyHours: Double = 8.0,
    holidayDays: Int = 0,
    payDaysPerMonth: Double = 21.75,
    decimals: Int = 0,
    keepScreenOn: Boolean = false,
    backgroundNotification: Boolean = true,
): SalarySettings = SalarySettings(
    mode = mode,
    amount = amount,
    dailyHours = dailyHours,
    holidayDays = holidayDays,
    payDaysPerMonth = payDaysPerMonth,
    decimals = decimals,
    keepScreenOn = keepScreenOn,
    backgroundNotification = backgroundNotification,
)

/** 以分钟构造一段窗口。 */
internal fun v4WinMin(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
    ScheduleWindow(startMinute, endMinute, multiplier)

/** 以小时构造一段整点起止窗口。 */
internal fun v4Win(startHour: Int, endHour: Int, multiplier: Double = 1.0): ScheduleWindow =
    ScheduleWindow(startHour * 60, endHour * 60, multiplier)

internal fun v4Schedule(
    windows: List<ScheduleWindow>,
    enabled: Boolean = true,
    enabledFrom: LocalDate? = null,
    weekendWindows: List<ScheduleWindow> = emptyList(),
    weekendEnabled: Boolean = false,
): WorkSchedule = WorkSchedule(
    windows = windows,
    enabled = enabled,
    enabledFromDayKey = enabledFrom?.toString().orEmpty(),
    weekendWindows = weekendWindows,
    weekendEnabled = weekendEnabled,
)

internal fun v4DayRecord(
    day: LocalDate,
    wires: List<Segment>,
    voided: Boolean = false,
): ScheduleDayRecord = ScheduleDayRecord(
    dayKey = day.toString(),
    wires = wires,
    frozenUntilWallMs = 0L,
    voided = voided,
)

internal fun v4Segment(
    startWallMs: Long,
    durationMs: Long,
    hourlyRate: Double = 57.47126436781609,
    multiplier: Double = 1.0,
): Segment = Segment(startWallMs, durationMs, hourlyRate, multiplier)

internal fun v4Session(
    id: String,
    startWallMs: Long,
    durationMs: Long,
    endWallMs: Long? = startWallMs + durationMs,
    hourlyRate: Double = 57.47126436781609,
    multiplier: Double = 1.0,
): WorkSession = WorkSession(
    id = id,
    dayKey = v4DateOf(startWallMs).toString(),
    startWallMs = startWallMs,
    endWallMs = endWallMs,
    segments = listOf(v4Segment(startWallMs, durationMs, hourlyRate, multiplier)),
)

internal fun v4Ledger(
    settings: SalarySettings = v4Settings(),
    schedule: WorkSchedule = WorkSchedule(),
    sessions: List<WorkSession> = emptyList(),
    activeSessionId: String? = null,
    lastHeartbeatWallMs: Long = 0L,
    homeMode: com.realtimesalary.data.HomeMode = com.realtimesalary.data.HomeMode.REALTIME,
    scheduleDays: List<ScheduleDayRecord> = emptyList(),
    multiplier: Double = 1.0,
    activeSessionPaused: Boolean = false,
): Ledger = Ledger(
    version = LedgerCodec.CURRENT_VERSION,
    settings = settings,
    sessions = sessions,
    activeSessionId = activeSessionId,
    lastHeartbeatWallMs = lastHeartbeatWallMs,
    homeMode = homeMode,
    schedule = schedule,
    scheduleDays = scheduleDays,
    multiplier = multiplier,
    activeSessionPaused = activeSessionPaused,
)

/**
 * 独立复算表，只按文档公式重写。
 *
 * 公式来源：计划书 3.2、3.3、3.5、3.6；排期设计文档 2.3 的 F-4 至 F-7；
 * 2026-12-19 计划书第 16 节第 3 条（每日工时跟随排期、时薪模式排期日工资 = 时薪 × W）。
 */
internal object V4Calc {

    const val PAY_DAYS: Double = 21.75

    /** p′ = max(p − x, 1)。 */
    fun payDays(p: Double = PAY_DAYS, holidayDays: Int = 0): Double =
        maxOf(p - maxOf(holidayDays, 0), 1.0)

    /** 3.2 的日工资 D；[hours] 为该模式下用于折算的每日工时。 */
    fun dailyWage(
        mode: PayMode,
        amount: Double,
        hours: Double,
        p: Double = PAY_DAYS,
        holidayDays: Int = 0,
    ): Double = when (mode) {
        PayMode.HOURLY -> amount * hours
        PayMode.DAILY -> amount
        PayMode.MONTHLY -> amount / payDays(p, holidayDays)
        PayMode.YEARLY -> (amount / 12.0) / payDays(p, holidayDays)
    }

    /** 3.2 的标准时薪 H（或排期时薪 H_eff，把 hours 换成 W 即可）。 */
    fun hourlyRate(
        mode: PayMode,
        amount: Double,
        hours: Double,
        p: Double = PAY_DAYS,
        holidayDays: Int = 0,
    ): Double = when (mode) {
        PayMode.HOURLY -> amount
        PayMode.DAILY -> amount / hours
        PayMode.MONTHLY -> amount / (payDays(p, holidayDays) * hours)
        PayMode.YEARLY -> (amount / 12.0) / (payDays(p, holidayDays) * hours)
    }

    /**
     * 排期时薪 H_eff = D(每日工时取当日窗口总时长 W 小时) ÷ W。
     *
     * 对应 2026-12-19 计划书第 16 节：时薪模式的排期日工资改为 时薪 × W，
     * 其余三种模式的 D 与 W 无关；W × H_eff = D 对四种模式都成立。
     */
    fun scheduleHourlyRate(
        mode: PayMode,
        amount: Double,
        windowHours: Double,
        p: Double = PAY_DAYS,
        holidayDays: Int = 0,
    ): Double = dailyWage(mode, amount, windowHours, p, holidayDays) / windowHours

    /** d = clamp(ceil(log10(3600 ÷ H)), 2, 6)。 */
    fun decimalsOf(hourlyRate: Double): Int =
        ceil(log10(3600.0 / hourlyRate)).toInt().coerceIn(2, 6)

    /** 3.5 分段金额 =（分段时长毫秒 ÷ 3600000）× 时薪 × 倍率。 */
    fun segmentAmount(durationMs: Long, hourlyRate: Double, multiplier: Double): Double =
        (durationMs.toDouble() / 3_600_000.0) * hourlyRate * multiplier

    /** 按分 HALF_UP 取整后的整数分。 */
    fun centsOf(amount: Double): Long =
        BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP).unscaledValue().toLong()

    /** 按指定小数位 HALF_UP 四舍五入后的文本，不含货币符号。 */
    fun money(amount: Double, decimals: Int = 2): String =
        BigDecimal.valueOf(amount).setScale(decimals, RoundingMode.HALF_UP).toPlainString()

    /** 带货币符号的金额文本。 */
    fun yuan(amount: Double, decimals: Int = 2): String = "¥" + money(amount, decimals)
}

/** 验收专用内存网关：记录每次写盘快照，可指定第几次写盘失败。 */
internal class V4Gateway(@Volatile var stored: Ledger) : LedgerGateway {

    var loads: Int = 0

    var saves: Int = 0

    val savedSnapshots: MutableList<Ledger> = mutableListOf()

    var failOnSave: Int? = null

    var failMessage: String = "模拟写入失败"

    override suspend fun loadLedger(): LedgerLoad {
        loads += 1
        return LedgerLoad(stored, LedgerSource.PRIMARY)
    }

    override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
        saves += 1
        if (failOnSave == saves) return SaveOutcome(false, failMessage)
        stored = ledger
        savedSnapshots += ledger
        return SaveOutcome(true)
    }

    fun failNextSave() {
        failOnSave = saves + 1
    }
}

/** 验收专用可推进时钟：墙钟与单调钟默认同步推进。 */
internal class V4Clock(
    @Volatile var wallMs: Long,
    @Volatile var elapsedMs: Long = 5_000_000L,
) : TimeSource {

    override fun read(): ClockReading = ClockReading(wallMs, elapsedMs)

    fun advance(ms: Long) {
        wallMs += ms
        elapsedMs += ms
    }

    fun advanceWallOnly(ms: Long) {
        wallMs += ms
    }
}

/** 引擎级测试的夹具。 */
internal class V4Rig(
    val engine: SessionEngine,
    val gateway: V4Gateway,
    val clock: V4Clock,
)

internal fun v4Rig(
    ledger: Ledger,
    wallMs: Long,
    elapsedMs: Long = 5_000_000L,
    idPrefix: String = "v4-session",
): V4Rig {
    val gateway = V4Gateway(ledger)
    val clock = V4Clock(wallMs, elapsedMs)
    val ids = AtomicInteger(0)
    val engine = SessionEngine(
        gateway = gateway,
        timeSource = clock,
        zoneId = V4_ZONE,
        idGenerator = { "$idPrefix-${ids.incrementAndGet()}" },
    )
    return V4Rig(engine, gateway, clock)
}

/**
 * 源码定位器：从 user.dir 向上最多五层，找到 `app/` 模块目录。
 * 不依赖实现方任何测试夹具，只读源码文本做结构性核对。
 */
internal object V4Sources {

    val moduleDir: File by lazy {
        val start = File(System.getProperty("user.dir")).absoluteFile
        var current: File? = start
        var found: File? = null
        var hops = 0
        while (hops < 6 && current != null) {
            if (File(current, "src/main/java/com/realtimesalary/ui/RealTimeSalaryApp.kt").isFile) {
                found = current
                break
            }
            current = current.parentFile
            hops += 1
        }
        found ?: error("找不到 app 模块目录：user.dir=${start.path}")
    }

    val mainJava: File get() = File(moduleDir, "src/main/java")
    val mainRes: File get() = File(moduleDir, "src/main/res")
    val repoRoot: File get() = moduleDir.parentFile

    fun kotlin(relativePath: String): String {
        val file = File(mainJava, relativePath)
        check(file.isFile) { "缺少源码文件：${file.path}" }
        return file.readText(Charsets.UTF_8)
    }

    fun res(relativePath: String): String {
        val file = File(mainRes, relativePath)
        check(file.isFile) { "缺少资源文件：${file.path}" }
        return file.readText(Charsets.UTF_8)
    }

    fun allKotlinFiles(): List<File> =
        mainJava.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    fun allXmlFiles(): List<File> =
        mainRes.walkTopDown().filter { it.isFile && it.extension == "xml" }.toList()

    fun shortPath(file: File, root: File): String =
        file.relativeTo(root).path.replace('\\', '/')

    /** 精确统计不重叠的子串出现次数。 */
    fun count(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var from = 0
        var total = 0
        var hit = haystack.indexOf(needle, from)
        while (hit >= 0) {
            total += 1
            from = hit + needle.length
            hit = haystack.indexOf(needle, from)
        }
        return total
    }
}
