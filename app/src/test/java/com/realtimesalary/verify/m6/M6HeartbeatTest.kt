package com.realtimesalary.verify.m6

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.domain.HeartbeatKeeper
import com.realtimesalary.domain.HeartbeatOutcome
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 独立验收计划书 6.1 第 2 条：计时中每 30 秒把当前分段累计时长与最后心跳时间写回存储。
 *
 * 覆盖五个角度：
 * 1. 生产间隔常量为 30000 毫秒；
 * 2. 心跳循环每个周期确实请求 30000 毫秒等待（使用默认间隔，不传覆盖值）；
 * 3. 写回内容包含当前分段累计时长与最后心跳时间，且不闭合分段；
 * 4. 只在计时中写盘，失败后下一个周期继续重试；
 * 5. 真实文件实测：开始写盘之后满 30 秒才出现第一次心跳写盘，文件修改时间间隔约 30 秒。
 */
class M6HeartbeatTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `生产心跳间隔为 30 秒`() {
        assertEquals(30_000L, HeartbeatKeeper.HEARTBEAT_INTERVAL_MS)
    }

    @Test
    fun `心跳循环每个周期请求 30 秒等待`() = runBlocking {
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val intervals = Channel<Long>(Channel.UNLIMITED)
        val beats = Channel<Unit>(Channel.UNLIMITED)
        val keeper = HeartbeatKeeper(
            heartbeat = {
                beats.send(Unit)
                OperationResult.Success
            },
            isTimingRunning = { true },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            pause = { millis ->
                intervals.send(millis)
                gate.receive()
            },
        )
        try {
            keeper.start()
            repeat(3) {
                gate.send(Unit)
                assertEquals(30_000L, withTimeout(5_000L) { intervals.receive() })
                withTimeout(5_000L) { beats.receive() }
            }
            assertEquals(3L, keeper.beatsWritten)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `心跳写回当前分段累计时长与最后心跳时间且不闭合分段`() = runBlocking {
        val startWall = wallAt(9)
        val clock = FakeClock(startWall, 5_000_000L)
        val gateway = RecordingGateway(baseLedger())
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "sess-1" },
        )

        assertEquals(OperationResult.Success, engine.start())
        clock.advance(12_000L)
        assertEquals(OperationResult.Success, engine.writeHeartbeat())

        val firstBeat = gateway.savedLedgers.last()
        assertEquals("最后心跳时间应为写盘时刻", startWall + 12_000L, firstBeat.lastHeartbeatWallMs)
        val firstActive = firstBeat.sessions.single { it.id == "sess-1" }
        assertEquals("当前分段累计时长应写回 12 秒", 12_000L, firstActive.segments.last().durationMs)
        assertNull("心跳不闭合分段", firstActive.endWallMs)
        assertEquals("sess-1", firstBeat.activeSessionId)

        clock.advance(30_000L)
        assertEquals(OperationResult.Success, engine.writeHeartbeat())

        val secondBeat = gateway.savedLedgers.last()
        assertEquals(startWall + 42_000L, secondBeat.lastHeartbeatWallMs)
        assertEquals(42_000L, secondBeat.sessions.single { it.id == "sess-1" }.segments.last().durationMs)
        assertEquals("心跳不应新增分段", 1, secondBeat.sessions.single { it.id == "sess-1" }.segments.size)
    }

    @Test
    fun `暂停后不再写入心跳`() = runBlocking {
        val startWall = wallAt(9)
        val clock = FakeClock(startWall, 5_000_000L)
        val gateway = RecordingGateway(baseLedger())
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "sess-1" },
        )
        assertEquals(OperationResult.Success, engine.start())
        clock.advance(10_000L)
        assertEquals(OperationResult.Success, engine.pause())
        val writesAfterPause = gateway.savedLedgers.size

        val result = engine.writeHeartbeat()

        assertTrue("暂停后写心跳必须失败", result is OperationResult.Failed)
        assertEquals("暂停后不应产生新的写盘", writesAfterPause, gateway.savedLedgers.size)

        val keeper = HeartbeatKeeper(
            heartbeat = { engine.writeHeartbeat() },
            isTimingRunning = { engine.uiState.value.timerState == TimerState.RUNNING },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        try {
            assertEquals(HeartbeatOutcome.SKIPPED, keeper.beatOnce())
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `心跳写盘失败后下一个周期继续重试`() = runBlocking {
        var attempts = 0
        val keeper = HeartbeatKeeper(
            heartbeat = {
                attempts += 1
                if (attempts == 1) OperationResult.Failed("模拟写入失败") else OperationResult.Success
            },
            isTimingRunning = { true },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        try {
            assertEquals(HeartbeatOutcome.FAILED, keeper.beatOnce())
            assertEquals(HeartbeatOutcome.WRITTEN, keeper.beatOnce())
            assertEquals(2, attempts)
            assertEquals(1L, keeper.beatsWritten)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `真实文件实测开始写盘后满 30 秒出现第一次心跳写盘`() = runBlocking {
        val dir = temp.newFolder("heartbeat-file")
        val file = File(dir, "ledger.json")
        val startWall = wallAt(9)
        val clock = FakeClock(startWall, 5_000_000L)
        val fileGateway = object : LedgerGateway {
            private var current: Ledger = baseLedger()

            override suspend fun loadLedger(): LedgerLoad = LedgerLoad(current, LedgerSource.PRIMARY)

            override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
                val tempFile = File(dir, "ledger.json.tmp")
                tempFile.writeText(LedgerCodec.encode(ledger), Charsets.UTF_8)
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                current = ledger
                return SaveOutcome(true)
            }
        }
        val engine = SessionEngine(
            gateway = fileGateway,
            timeSource = clock,
            zoneId = TEST_ZONE,
            idGenerator = { "sess-1" },
        )

        assertEquals(OperationResult.Success, engine.start())
        val startMtime = file.lastModified()
        // 心跳到期时引擎读到的是开始后 30 秒的时刻，写回的累计时长应为 30 秒。
        clock.advance(30_000L)

        val keeper = HeartbeatKeeper(
            heartbeat = { engine.writeHeartbeat() },
            isTimingRunning = { engine.uiState.value.timerState == TimerState.RUNNING },
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        try {
            keeper.start()
            var persisted: Ledger? = null
            val deadline = System.currentTimeMillis() + 45_000L
            while (System.currentTimeMillis() < deadline) {
                persisted = runCatching {
                    LedgerCodec.decode(file.readText(Charsets.UTF_8), TEST_ZONE).ledger
                }.getOrNull()
                if (persisted?.lastHeartbeatWallMs == startWall + 30_000L) break
                delay(100L)
            }
            val heartbeatLedger = persisted
            assertEquals(
                "第一次心跳应把最后心跳时间写成开始后 30 秒",
                startWall + 30_000L,
                heartbeatLedger?.lastHeartbeatWallMs,
            )
            assertEquals(
                30_000L,
                heartbeatLedger?.sessions?.single()?.segments?.last()?.durationMs,
            )
            val mtimeGap = file.lastModified() - startMtime
            assertTrue(
                "真实文件两次写入的修改时间间隔应约为 30 秒，实测 $mtimeGap 毫秒",
                mtimeGap in 27_000L..40_000L,
            )
        } finally {
            keeper.shutdown()
        }
    }
}
