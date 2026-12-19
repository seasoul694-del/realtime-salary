package com.realtimesalary.domain

import com.realtimesalary.core.ClockReading
import com.realtimesalary.core.TimeSource
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 2026-12-19 新增的引擎级测试共用的夹具：固定时区的假时钟、内存账本网关与几条构造函数。
 *
 * 只在测试源码内使用，不复用 `SessionEngineTest` 的私有夹具，也不影响既有用例。
 */
internal object EngineLedgerFixtures {

    val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 月薪 10000，无假期，p = 21.75。每日工时 8 只在排期未启用时作为兜底。 */
    val settings: SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 0,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    fun day(year: Int, month: Int, dayOfMonth: Int): LocalDate = LocalDate.of(year, month, dayOfMonth)

    /** [day] 当天 [hour]:[minute] 的墙钟毫秒。 */
    fun wallMs(day: LocalDate, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(day, LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()

    fun hourMs(hours: Long): Long = hours * 3_600_000L

    /** 已启用的排期：工作日 09:00-12:00 与 13:00-18:00，共 8 小时，周末沿用工作日。 */
    fun eightHourSchedule(enabledFrom: LocalDate): WorkSchedule = WorkSchedule(
        windows = listOf(ScheduleWindow(540, 720, 1.0), ScheduleWindow(780, 1080, 1.0)),
        enabled = true,
        enabledFromDayKey = enabledFrom.toString(),
    )

    /** 一条已结束的实时会话，从 [start] 起连续计 [durationMs]，倍率 1.0。 */
    fun session(id: String, start: Long, durationMs: Long, hourlyRate: Double = 50.0): WorkSession = WorkSession(
        id = id,
        dayKey = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().toString(),
        startWallMs = start,
        endWallMs = start + durationMs,
        segments = listOf(Segment(start, durationMs, hourlyRate, 1.0)),
    )

    /** 一条排期日记录：[day] 09:00 起连续 [hours] 小时。 */
    fun dayRecord(day: LocalDate, hours: Int, hourlyRate: Double = 60.0): ScheduleDayRecord = ScheduleDayRecord(
        dayKey = day.toString(),
        wires = listOf(Segment(wallMs(day, 9), hourMs(hours.toLong()), hourlyRate, 1.0)),
    )

    fun ledger(
        schedule: WorkSchedule = WorkSchedule(),
        sessions: List<WorkSession> = emptyList(),
        scheduleDays: List<ScheduleDayRecord> = emptyList(),
    ): Ledger = SalaryDefaults.ledger.copy(
        settings = settings,
        schedule = schedule,
        sessions = sessions,
        scheduleDays = scheduleDays,
    )
}

/** 手动推进的假时钟，墙钟与单调时钟同步前进。 */
internal class FakeClock(@Volatile var wallMs: Long, @Volatile var elapsedMs: Long) : TimeSource {
    override fun read(): ClockReading = ClockReading(wallMs, elapsedMs)

    fun advance(deltaMs: Long) {
        wallMs += deltaMs
        elapsedMs += deltaMs
    }
}

/** 内存账本网关。 */
internal class FakeLedgerGateway(@Volatile var stored: Ledger) : LedgerGateway {

    @Volatile
    var failSaves: Boolean = false

    val savedSnapshots = mutableListOf<Ledger>()

    override suspend fun loadLedger(): LedgerLoad = LedgerLoad(stored, LedgerSource.PRIMARY)

    override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
        if (failSaves) return SaveOutcome(false, "磁盘写入失败")
        stored = ledger
        savedSnapshots += ledger
        return SaveOutcome(true)
    }

    /** 模拟绕过引擎的直接写账本：切换首页、保存排期、排期结算都走这条路径。 */
    fun writeExternally(edit: (Ledger) -> Ledger) {
        stored = edit(stored)
    }
}
