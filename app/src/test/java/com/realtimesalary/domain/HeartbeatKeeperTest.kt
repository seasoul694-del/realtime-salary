package com.realtimesalary.domain

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 6.1 第 2 条与 NFR-04 的心跳协程测试。
 *
 * 用可注入的等待函数替代真实 30 秒延时，循环行为可以确定性验证；
 * 生产环境的间隔由 [HeartbeatKeeper.HEARTBEAT_INTERVAL_MS] 固定为 30000 毫秒。
 */
class HeartbeatKeeperTest {

    @Test
    fun `心跳间隔为 30 秒`() {
        assertEquals(30_000L, HeartbeatKeeper.HEARTBEAT_INTERVAL_MS)
    }

    @Test
    fun `计时中执行一次心跳并计数`() = runBlocking {
        var calls = 0
        val keeper = HeartbeatKeeper(
            heartbeat = { calls += 1; OperationResult.Success },
            isTimingRunning = { true },
        )
        try {
            assertEquals(HeartbeatOutcome.WRITTEN, keeper.beatOnce())
            assertEquals(1, calls)
            assertEquals(1L, keeper.beatsWritten)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `非计时状态跳过心跳不写盘`() = runBlocking {
        var calls = 0
        val keeper = HeartbeatKeeper(
            heartbeat = { calls += 1; OperationResult.Success },
            isTimingRunning = { false },
        )
        try {
            assertEquals(HeartbeatOutcome.SKIPPED, keeper.beatOnce())
            assertEquals(0, calls)
            assertEquals(0L, keeper.beatsWritten)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `写盘失败返回 FAILED 且后续周期继续重试`() = runBlocking {
        var calls = 0
        val keeper = HeartbeatKeeper(
            heartbeat = { calls += 1; OperationResult.Failed("磁盘写入失败") },
            isTimingRunning = { true },
        )
        try {
            assertEquals(HeartbeatOutcome.FAILED, keeper.beatOnce())
            assertEquals(HeartbeatOutcome.FAILED, keeper.beatOnce())
            assertEquals(2, calls)
            assertEquals(0L, keeper.beatsWritten)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `回调按结果顺序上报`() = runBlocking {
        var running = true
        var fail = false
        val outcomes = mutableListOf<HeartbeatOutcome>()
        val keeper = HeartbeatKeeper(
            heartbeat = {
                if (fail) OperationResult.Failed("磁盘写入失败") else OperationResult.Success
            },
            isTimingRunning = { running },
            onBeat = { outcomes += it },
        )
        try {
            keeper.beatOnce()
            running = false
            keeper.beatOnce()
            running = true
            fail = true
            keeper.beatOnce()
            assertEquals(
                listOf(
                    HeartbeatOutcome.WRITTEN,
                    HeartbeatOutcome.SKIPPED,
                    HeartbeatOutcome.FAILED,
                ),
                outcomes,
            )
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `start 幂等，stop 后可以重新启动`() {
        val keeper = HeartbeatKeeper(
            heartbeat = { OperationResult.Success },
            isTimingRunning = { true },
            intervalMs = 60_000L,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            pause = { delay(it) },
        )
        try {
            assertTrue(keeper.start())
            assertTrue(keeper.isRunning)
            assertFalse(keeper.start())
            keeper.stop()
            assertFalse(keeper.isRunning)
            assertTrue(keeper.start())
            assertTrue(keeper.isRunning)
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `循环每经过一个间隔写一次心跳`() = runBlocking {
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val beats = Channel<Unit>(Channel.UNLIMITED)
        val calls = AtomicInteger(0)
        val keeper = HeartbeatKeeper(
            heartbeat = {
                calls.incrementAndGet()
                beats.send(Unit)
                OperationResult.Success
            },
            isTimingRunning = { true },
            intervalMs = 1L,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            pause = { gate.receive() },
        )
        try {
            keeper.start()
            repeat(3) {
                gate.send(Unit)
                withTimeout(5_000L) { beats.receive() }
            }
            assertEquals(3, calls.get())
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `循环把配置的间隔传给等待函数`() = runBlocking {
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val intervals = Channel<Long>(Channel.UNLIMITED)
        val keeper = HeartbeatKeeper(
            heartbeat = { OperationResult.Success },
            isTimingRunning = { false },
            intervalMs = 1_234L,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            pause = { millis ->
                gate.receive()
                intervals.send(millis)
            },
        )
        try {
            keeper.start()
            gate.send(Unit)
            assertEquals(1_234L, withTimeout(5_000L) { intervals.receive() })
        } finally {
            keeper.shutdown()
        }
    }

    @Test
    fun `停止后不再产生心跳`() = runBlocking {
        val gate = Channel<Unit>(Channel.UNLIMITED)
        val beats = Channel<Unit>(Channel.UNLIMITED)
        val calls = AtomicInteger(0)
        val keeper = HeartbeatKeeper(
            heartbeat = {
                calls.incrementAndGet()
                beats.send(Unit)
                OperationResult.Success
            },
            isTimingRunning = { true },
            intervalMs = 1L,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            pause = { gate.receive() },
        )
        try {
            keeper.start()
            gate.send(Unit)
            withTimeout(5_000L) { beats.receive() }
            keeper.stop()
            gate.send(Unit)
            delay(100L)
            assertEquals(1, calls.get())
        } finally {
            keeper.shutdown()
        }
    }
}
