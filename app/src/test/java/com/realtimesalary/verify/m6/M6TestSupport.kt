package com.realtimesalary.verify.m6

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
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * M6 独立验收的共用测试夹具。
 *
 * 这些替身由验收员自行编写，不复用实现者测试文件里的夹具；被替换的只有存储端口与时钟，
 * 被验证的仍然是 SessionEngine、HeartbeatKeeper、RecoveryPlanner、RecoveryFormat 与 LedgerStore 本身。
 */

internal val TEST_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")

/** 计划书 3.7 的设定：月薪 10000、工时 8、假期 2，折算时薪 63.29113924050633。 */
internal val TEST_SETTINGS: SalarySettings = SalarySettings(
    mode = PayMode.MONTHLY,
    amount = 10_000.0,
    dailyHours = 8.0,
    holidayDays = 2,
    payDaysPerMonth = 21.75,
    decimals = 0,
    keepScreenOn = true,
    backgroundNotification = true,
)

internal const val TEST_HOURLY_RATE: Double = 63.29113924050633

/** 2026-12-08 当天的某个本地时刻。 */
internal fun wallAt(hour: Int, minute: Int = 0): Long =
    LocalDateTime.of(2026, 12, 8, hour, minute).atZone(TEST_ZONE).toInstant().toEpochMilli()

internal fun baseLedger(): Ledger = SalaryDefaults.ledger.copy(
    settings = TEST_SETTINGS,
    sessions = emptyList(),
    activeSessionId = null,
    lastHeartbeatWallMs = 0L,
)

/** 未结束的会话，[durationMs] 是最后一次心跳落盘的已记录时长。 */
internal fun activeSession(
    id: String = "sess-active",
    startWallMs: Long,
    durationMs: Long,
    hourlyRate: Double = TEST_HOURLY_RATE,
    multiplier: Double = 1.0,
): WorkSession = WorkSession(
    id = id,
    dayKey = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(startWallMs), TEST_ZONE)
        .toLocalDate().toString(),
    startWallMs = startWallMs,
    endWallMs = null,
    segments = listOf(
        Segment(
            startWallMs = startWallMs,
            durationMs = durationMs,
            hourlyRate = hourlyRate,
            multiplier = multiplier,
        ),
    ),
)

internal fun completedSession(
    id: String,
    startWallMs: Long,
    durationMs: Long,
): WorkSession = activeSession(id = id, startWallMs = startWallMs, durationMs = durationMs)
    .copy(endWallMs = startWallMs + durationMs)

/** 带未结束会话的账本，[heartbeatWallMs] 是最后一次心跳的墙钟时间。 */
internal fun ledgerWithActiveSession(
    session: WorkSession,
    heartbeatWallMs: Long,
): Ledger = baseLedger().copy(
    sessions = listOf(session),
    activeSessionId = session.id,
    lastHeartbeatWallMs = heartbeatWallMs,
)

/** 手动推进的双钟，代替真机的 System.currentTimeMillis 与 SystemClock.elapsedRealtime。 */
internal class FakeClock(
    @Volatile var wallMs: Long,
    @Volatile var elapsedMs: Long,
) : TimeSource {
    override fun read(): ClockReading = ClockReading(wallMs, elapsedMs)

    fun advance(millis: Long) {
        wallMs += millis
        elapsedMs += millis
    }
}

/**
 * 记录型存储端口。
 *
 * [onSaveStarted] 在写入动作开始时回调，用于在“写盘进行中”读取引擎状态；
 * [events] 记录成功写盘与前台服务回调的先后顺序。
 */
internal class RecordingGateway(
    private var current: Ledger,
) : LedgerGateway {

    val savedLedgers: MutableList<Ledger> = mutableListOf()

    val events: MutableList<String> = mutableListOf()

    var loadCount: Int = 0
        private set

    var failNextSave: Boolean = false

    var onSaveStarted: ((Ledger) -> Unit)? = null

    override suspend fun loadLedger(): LedgerLoad {
        loadCount += 1
        return LedgerLoad(current, LedgerSource.PRIMARY)
    }

    override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
        onSaveStarted?.invoke(ledger)
        if (failNextSave) {
            failNextSave = false
            events += "save-failed"
            return SaveOutcome(false, "模拟写入失败")
        }
        current = ledger
        savedLedgers += ledger
        events += "save"
        return SaveOutcome(true)
    }
}
