package com.realtimesalary.domain

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.domain.EngineLedgerFixtures as F
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 引擎写盘与外部写入的一致性，对应计划书第 16 节 2026-12-19 第 6 条（主人批准修复的缺陷）。
 *
 * 切换首页、保存排期、排期结算都是绕过引擎直接写账本的。修复前引擎写账本时以内存里的整份旧账本为底，
 * 只合并薪资设置，下一次开始或心跳就会把旧的首页模式、旧排期配置与旧的日记录写回去。
 * 前两例在修复前失败，是缺陷存在的证据；第三例钉住修复后仍保留的原则：进行中会话以内存为准。
 */
class SessionEngineLedgerSyncTest {

    private val dec1 = F.day(2026, 12, 1)
    private val dec7 = F.day(2026, 12, 7)
    private val dec8 = F.day(2026, 12, 8)

    private class Rig(val engine: SessionEngine, val gateway: FakeLedgerGateway, val clock: FakeClock)

    /** 夹具时刻是 12 月 8 日 20:00，在排期窗口之外，引擎空闲。 */
    private fun rig(ledger: Ledger): Rig {
        val gateway = FakeLedgerGateway(ledger)
        val clock = FakeClock(F.wallMs(dec8, 20), 5_000_000L)
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = clock,
            zoneId = F.zone,
            idGenerator = { "live" },
        )
        return Rig(engine, gateway, clock)
    }

    @Test
    fun `外部改过首页模式与排期配置后引擎写盘不会写回旧值`() = runBlocking {
        val rig = rig(F.ledger().copy(homeMode = HomeMode.SCHEDULE))
        rig.engine.initialize()
        // 绕过引擎的直接写入：底栏切回实时页，并保存了一份新排期。
        val newSchedule = F.eightHourSchedule(dec1)
        rig.gateway.writeExternally { it.copy(homeMode = HomeMode.REALTIME, schedule = newSchedule) }

        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        assertEquals("引擎写盘不得把首页模式写回旧值", HomeMode.REALTIME, rig.gateway.stored.homeMode)
        assertEquals("引擎写盘不得把排期配置写回旧值", newSchedule, rig.gateway.stored.schedule)
        assertEquals("live", rig.gateway.stored.activeSessionId)
    }

    @Test
    fun `外部结算写入的日记录不会被引擎的心跳写回覆盖`() = runBlocking {
        val rig = rig(F.ledger(schedule = F.eightHourSchedule(dec1)))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        // 绕过引擎的直接写入：排期结算写入了 12 月 7 日的日记录。
        val settled = F.dayRecord(dec7, 8)
        rig.gateway.writeExternally { it.copy(scheduleDays = it.scheduleDays + settled) }

        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        assertTrue(
            "外部写入的日记录必须保留",
            rig.gateway.stored.scheduleDays.any { it.dayKey == settled.dayKey && it.wires == settled.wires },
        )
    }

    @Test
    fun `进行中会话仍以引擎内存为准`() = runBlocking {
        val rig = rig(F.ledger())
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(F.hourMs(1))
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())
        val live = rig.gateway.stored.sessions.single()
        // 外部把账本里这条进行中会话删掉，引擎写盘时仍用自己的内存副本。
        rig.gateway.writeExternally { it.copy(sessions = emptyList()) }

        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        val stored = rig.gateway.stored.sessions.single()
        assertEquals(live.id, stored.id)
        assertEquals("时长按引擎内存推进到 1 小时 30 秒", F.hourMs(1) + 30_000L, stored.segments.single().durationMs)
    }
}
