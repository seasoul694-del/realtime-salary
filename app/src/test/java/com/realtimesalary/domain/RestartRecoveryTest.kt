package com.realtimesalary.domain

import com.realtimesalary.core.ClockReading
import com.realtimesalary.core.TimeSource
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.LedgerStore
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 6.3 场景矩阵里“进程被杀 / 省电杀进程 / 崩溃 / 强行停止 / 设备重启”的共同兜底路径：
 * 用真实文件模拟一次进程重启，验证未结束会话与最后心跳都能从账本恢复。
 *
 * 第一阶段盘上数据的来源由 `LedgerCodec.encode` 直接写出（代表上一个进程最后一次心跳的
 * 落盘结果）；第二阶段用新的 [SalaryRepository] 与 [SessionEngine] 读取同一组文件，
 * 这正是进程重建后 `initialize` 走的路径。
 */
class RestartRecoveryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private val elapsedBase = 5_000_000L

    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private val startWall: Long =
        LocalDateTime.of(2026, 12, 8, 9, 0).atZone(zone).toInstant().toEpochMilli()

    /** 心跳落盘时刻：开始后 10 分钟。 */
    private val heartbeatWall: Long = startWall + 600_000L

    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    /** 上一个进程在被杀前留下的账本：一个未结束会话，最后心跳在开始后 10 分钟。 */
    private fun persistedLedger(): Ledger {
        val session = WorkSession(
            id = "killed-session",
            dayKey = "2026-12-08",
            startWallMs = startWall,
            endWallMs = null,
            segments = listOf(
                Segment(
                    startWallMs = startWall,
                    durationMs = 600_000L,
                    hourlyRate = 10000.0 / (19.75 * 8.0),
                    multiplier = 1.0,
                ),
            ),
        )
        return SalaryDefaults.ledger.copy(
            settings = settings,
            sessions = listOf(session),
            activeSessionId = session.id,
            lastHeartbeatWallMs = heartbeatWall,
        )
    }

    @Test
    fun `重启后从账本恢复未结束会话并给出最后心跳`() = runBlocking {
        val dir = tempFolder.newFolder("restart")
        File(dir, LedgerCodec.PRIMARY_FILE_NAME).writeText(
            LedgerCodec.encode(persistedLedger()),
            Charsets.UTF_8,
        )
        // 被杀之后又过了 29 秒才重新打开应用，这段时间没有落盘。
        val clock = FakeTimeSource(heartbeatWall + 29_000L, elapsedBase)
        val repository = repositoryAt(dir)
        val engine = SessionEngine(
            gateway = repository,
            timeSource = clock,
            zoneId = zone,
            idGenerator = { "unused" },
        )

        val init = engine.initialize()

        assertEquals(LedgerSource.PRIMARY, init.load.source)
        assertTrue(init.load.warnings.isEmpty())
        assertFalse(init.load.firstLaunch)
        val recovery = init.recovery
        assertNotNull("账本里有未结束会话时 initialize 必须给出恢复信息", recovery)
        assertEquals(TimerState.PAUSED, engine.uiState.value.timerState)
        assertEquals(heartbeatWall, recovery!!.suggestedEndWallMs)
        assertEquals(heartbeatWall, recovery.lastHeartbeatWallMs)
        assertEquals(600_000L, recovery.recordedElapsedMs)
        // 最后心跳之后 29 秒没有落盘，恢复后的时长仍停在最后一次心跳。
        assertEquals(600_000L, engine.uiState.value.sample.sessionElapsedMs)
        assertTrue(
            "丢失的工时必须不超过 NFR-04 的 30 秒",
            clock.wallMs - heartbeatWall <= HeartbeatKeeper.HEARTBEAT_INTERVAL_MS,
        )
        // 6.2 的三分支在恢复信息上成立。
        val decision = RecoveryPlanner.decide(recovery)
        assertEquals(HeartbeatStatus.VALID, decision.status)
        assertEquals(3, decision.options.size)
    }

    @Test
    fun `主账本损坏时重启回退备份并仍能恢复会话`() = runBlocking {
        val dir = tempFolder.newFolder("restart-corrupt")
        val ledger = persistedLedger()
        File(dir, LedgerCodec.BACKUP_FILE_NAME).writeText(
            LedgerCodec.encode(ledger),
            Charsets.UTF_8,
        )
        File(dir, LedgerCodec.PRIMARY_FILE_NAME).writeText("{ 损坏的主账本", Charsets.UTF_8)
        val clock = FakeTimeSource(heartbeatWall + 29_000L, elapsedBase)
        val repository = repositoryAt(dir)
        val engine = SessionEngine(
            gateway = repository,
            timeSource = clock,
            zoneId = zone,
            idGenerator = { "unused" },
        )

        val init = engine.initialize()

        assertEquals(LedgerSource.BACKUP, init.load.source)
        assertTrue(init.load.warnings.any { it.contains("已回退到上一次完整写入的备份账本") })
        val recovery = init.recovery
        assertNotNull(recovery)
        assertEquals(heartbeatWall, recovery!!.suggestedEndWallMs)
        assertEquals(600_000L, recovery.recordedElapsedMs)
        assertEquals(600_000L, engine.uiState.value.sample.sessionElapsedMs)
        // 回退后主账本应已被写回为备份内容，下一次启动不再需要回退。
        val repaired = LedgerCodec.decode(
            File(dir, LedgerCodec.PRIMARY_FILE_NAME).readText(Charsets.UTF_8),
            zone,
        ).ledger
        assertEquals(ledger.sessions, repaired.sessions)
    }

    private fun repositoryAt(directory: File): SalaryRepository =
        SalaryRepository.createForStore(
            LedgerStore.createForFiles(
                primaryFile = File(directory, LedgerCodec.PRIMARY_FILE_NAME),
                backupFile = File(directory, LedgerCodec.BACKUP_FILE_NAME),
                zoneId = zone,
                scope = scope,
            ),
        )

    private class FakeTimeSource(
        @Volatile var wallMs: Long,
        @Volatile var elapsedMs: Long,
    ) : TimeSource {
        override fun read(): ClockReading = ClockReading(wallMs, elapsedMs)
    }
}
