package com.realtimesalary.domain

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「倍率记住上次选择」的引擎级测试，对应 2026-12-19 主人裁决。
 *
 * 此前倍率只在引擎内存里：结束计时回到 1.0，进程重启回到 1.0，界面重建触发 initialize 也回到 1.0。
 * 现在选择值写进账本 `multiplier`，启动时读回。
 */
class SessionEngineMultiplierMemoryTest {

    private class Rig(val engine: SessionEngine, val gateway: FakeLedgerGateway, val clock: FakeClock)

    private fun rig(ledger: Ledger): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(F.wallMs(F.day(2026, 12, 8), 20), 5_000_000L)
        val ids = AtomicInteger(0)
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = F.zone,
            idGenerator = { "live-${ids.incrementAndGet()}" },
        )
        return Rig(engine, gateway, clock)
    }

    @Test
    fun `空闲时选倍率会写进账本`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()

        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))

        assertEquals(1.5, rig.gateway.stored.multiplier, 0.0)
        assertEquals(1.5, rig.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `空闲切倍率写盘失败时返回失败且选择不变`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        rig.gateway.failSaves = true

        val result = rig.engine.setMultiplier(2.0)

        assertEquals(OperationResult.Failed("切换倍率失败，账本未写入：磁盘写入失败"), result)
        assertEquals(1.0, rig.engine.uiState.value.multiplier, 0.0)
        assertEquals(1.0, rig.gateway.stored.multiplier, 0.0)
    }

    @Test
    fun `结束计时后倍率保留并用于下一次开始`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))

        assertEquals(OperationResult.Success, rig.engine.start())
        assertEquals(1.5, rig.gateway.stored.sessions.last().segments.first().multiplier, 0.0)
        assertEquals(OperationResult.Success, rig.engine.stop())
        assertEquals("结束计时不再把倍率重置为 1.0", 1.5, rig.engine.uiState.value.multiplier, 0.0)

        assertEquals(OperationResult.Success, rig.engine.start())

        assertEquals(1.5, rig.gateway.stored.sessions.last().segments.first().multiplier, 0.0)
        assertEquals(1.5, rig.gateway.stored.multiplier, 0.0)
    }

    @Test
    fun `计时中切倍率随写盘一并记入账本`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())

        assertEquals(OperationResult.Success, rig.engine.setMultiplier(2.0))

        assertEquals(2.0, rig.gateway.stored.multiplier, 0.0)
        assertEquals(2.0, rig.gateway.stored.sessions.last().segments.last().multiplier, 0.0)
    }

    @Test
    fun `进程重启后从账本读回倍率`() = runBlocking {
        val first = rig(F.ledger())
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.setMultiplier(3.0))

        val restarted = rig(first.gateway.stored)
        restarted.engine.initialize()

        assertEquals(3.0, restarted.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `界面重建再次 initialize 不重置倍率`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))

        rig.engine.initialize()

        assertEquals(1.5, rig.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `暂停中改选倍率后进程重启仍保留所选值`() = runBlocking {
        // 独立验收发现：暂停中 setMultiplier 只写账本、不产生新分段；此前 initialize 的活动会话分支
        // 取最后一个分段的倍率，重启会回到旧值。现在统一取账本记住的倍率。
        val first = rig(F.ledger())
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        assertEquals(OperationResult.Success, first.engine.pause())
        assertEquals(OperationResult.Success, first.engine.setMultiplier(2.0))
        assertEquals(2.0, first.gateway.stored.multiplier, 0.0)

        val restarted = rig(first.gateway.stored)
        restarted.engine.initialize()
        assertEquals(2.0, restarted.engine.uiState.value.multiplier, 0.0)

        // 暂停态恢复选「继续计时」，新分段沿用 2.0。
        assertEquals(OperationResult.Success, restarted.engine.resumeRecoveredPausedSession())
        assertEquals(2.0, restarted.gateway.stored.sessions.single().segments.last().multiplier, 0.0)
    }

    @Test
    fun `账本里的倍率非法时回到 1_0`() = runBlocking {
        val rig = rig(F.ledger().copy(multiplier = 7.0))

        rig.engine.initialize()

        assertEquals(1.0, rig.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `账本编解码保留倍率并修复非法值，旧账本缺这个键时取默认`() {
        val text = LedgerCodec.encode(F.ledger().copy(multiplier = 3.0))
        assertEquals(3.0, LedgerCodec.decode(text, F.zone).ledger.multiplier, 0.0)

        val broken = LedgerCodec.decode(text.replace("\"multiplier\":3.0", "\"multiplier\":9.0"), F.zone)
        assertEquals(1.0, broken.ledger.multiplier, 0.0)
        assertTrue(broken.warnings.any { it.contains("记住的倍率") })

        val legacy = LedgerCodec.decode(text.replace(",\"multiplier\":3.0", ""), F.zone)
        assertEquals(1.0, legacy.ledger.multiplier, 0.0)
    }
}
