package com.realtimesalary.verify.schedule

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.ui.home.ScheduleLock
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：首页双页切换锁定，逐行对照设计文档 5.4 的两张时刻表与 5.5 的四条禁止项。
 *
 * 判定入口只有 `ScheduleLock.decide` 一个，所有用例都直接调它，
 * 与界面无关，因此结论可以脱离真机复现。
 */
class ScheduleLockVerifyTest {

    private val schedule = twoWindowSchedule(1.5)

    /** 取某一时刻的排期位置，时区固定 [VZONE]。 */
    private fun positionAt(hour: Int, minute: Int, second: Int = 0) =
        ScheduleCalculator.position(wallOf(2026, 12, 11, hour, minute, second), schedule, VZONE)

    private fun decideToRealtime(
        hour: Int,
        minute: Int,
        realtimeSessionActive: Boolean = false,
    ): ScheduleLock.Decision = ScheduleLock.decide(
        target = HomeMode.REALTIME,
        position = positionAt(hour, minute),
        realtimeSessionActive = realtimeSessionActive,
        schedule = schedule,
    )

    @Test
    fun `设计文档 5_4 第一张表逐行判定`() {
        // 表格式：时刻（时, 分）到期望结果；期望为 null 表示允许切换且不弹提示。
        val cases: List<Triple<Int, Int, Int?>> = listOf(
            Triple(8, 59, null),
            Triple(9, 0, 1),
            Triple(11, 59, 1),
            Triple(12, 0, null),
            Triple(12, 30, null),
            Triple(13, 0, 2),
            Triple(17, 59, 2),
            Triple(18, 0, null),
            Triple(22, 0, null),
        )
        for ((hour, minute, expectedIndex) in cases) {
            val decision = decideToRealtime(hour, minute)
            if (expectedIndex == null) {
                assertSame(
                    "第 $hour:$minute 应允许切换且不弹提示",
                    ScheduleLock.Decision.Allow,
                    decision,
                )
            } else {
                assertTrue("第 $hour:$minute 应被拒绝，实际 $decision", decision is ScheduleLock.Decision.BlockedByWorkWindow)
                assertEquals(
                    "第 $hour:$minute 的段号",
                    expectedIndex,
                    (decision as ScheduleLock.Decision.BlockedByWorkWindow).windowIndex,
                )
            }
        }
    }

    @Test
    fun `实时页存在进行中的会话时切排期被拒绝`() {
        // 排期计划书 6.2 表第 1 行：实时会话 RUNNING 或 PAUSED 时拒绝，与当前时刻无关。
        val atBreak = ScheduleLock.decide(
            target = HomeMode.SCHEDULE,
            position = positionAt(12, 30),
            realtimeSessionActive = true,
            schedule = schedule,
        )
        assertSame(ScheduleLock.Decision.BlockedByRealtimeSession, atBreak)

        val insideWindow = ScheduleLock.decide(
            target = HomeMode.SCHEDULE,
            position = positionAt(13, 45),
            realtimeSessionActive = true,
            schedule = schedule,
        )
        assertSame(ScheduleLock.Decision.BlockedByRealtimeSession, insideWindow)

        // 没有进行中的会话时一律允许，不看窗口。
        val idle = ScheduleLock.decide(
            target = HomeMode.SCHEDULE,
            position = positionAt(13, 45),
            realtimeSessionActive = false,
            schedule = schedule,
        )
        assertSame(ScheduleLock.Decision.Allow, idle)
    }

    @Test
    fun `排期页工作段内切实时被拒绝并给出段号与起止`() {
        val decision = decideToRealtime(13, 0) as ScheduleLock.Decision.BlockedByWorkWindow
        assertEquals(2, decision.windowIndex)
        assertEquals(13 * 60, decision.startMinute)
        assertEquals(18 * 60, decision.endMinute)
        assertFalse(ScheduleLock.endsNextDay(decision))
        assertTrue(ScheduleLock.isValidWindowIndex(decision.windowIndex))
    }

    @Test
    fun `午休与下班后与上班前都能直接切换`() {
        for ((hour, minute) in listOf(8 to 0, 8 to 59, 12 to 0, 12 to 30, 18 to 0, 19 to 30, 23 to 59)) {
            assertSame(
                "第 $hour:$minute 不在任何工作段内，应允许切换",
                ScheduleLock.Decision.Allow,
                decideToRealtime(hour, minute),
            )
        }
    }

    @Test
    fun `跨午夜窗口判定表逐行成立`() {
        val crossSchedule = scheduleOf(listOf(com.realtimesalary.data.ScheduleWindow(1320, 120, 1.0)))
        fun decide(hour: Int, minute: Int, second: Int = 0): ScheduleLock.Decision =
            ScheduleLock.decide(
                target = HomeMode.REALTIME,
                position = ScheduleCalculator.position(
                    wallOf(2026, 12, 11, hour, minute, second),
                    crossSchedule,
                    VZONE,
                ),
                realtimeSessionActive = false,
                schedule = crossSchedule,
            )

        assertSame("21:59 尚未上班", ScheduleLock.Decision.Allow, decide(21, 59))
        assertTrue(
            "22:00 是第 1 段起点，应被拒绝",
            decide(22, 0) is ScheduleLock.Decision.BlockedByWorkWindow,
        )
        val at2300 = decide(23, 59) as ScheduleLock.Decision.BlockedByWorkWindow
        assertEquals(1, at2300.windowIndex)
        // 跨午夜段的提示要标注次日。
        assertTrue(ScheduleLock.endsNextDay(at2300))
        assertTrue("00:00 已进入次日但仍在该窗口内", decide(0, 0) is ScheduleLock.Decision.BlockedByWorkWindow)
        assertTrue("01:59 仍是次日部分", decide(1, 59) is ScheduleLock.Decision.BlockedByWorkWindow)
        assertSame("02:00 是半开区间终点，不含终点", ScheduleLock.Decision.Allow, decide(2, 0))
    }

    @Test
    fun `锁定判定不修改任何计数数据`() {
        // 判定函数既不接收账本，也无从写入。这里再从两个角度固定该事实：
        // 一是入参里没有账本类型，二是判定前后账本快照完全相等。
        // 2026-12-19 主人裁决：新增第五个入参 todayVoided（布尔值，当天是否已清除），入参里仍然没有账本。
        val decideMethod = ScheduleLock::class.java.methods.first { it.name == "decide" }
        assertEquals(
            "decide 只应有五个入参：目标页、位置、实时会话是否存在、排期配置、当天是否已清除",
            5,
            decideMethod.parameterTypes.size,
        )
        for (type in decideMethod.parameterTypes) {
            assertFalse("decide 的入参不得包含账本类型：${type.name}", type == Ledger::class.java)
        }

        val session = WorkSession(
            id = "sess-verify",
            dayKey = "2026-12-10",
            startWallMs = wallOf(2026, 12, 10, 9, 0),
            endWallMs = wallOf(2026, 12, 10, 10, 0),
            segments = listOf(
                Segment(
                    startWallMs = wallOf(2026, 12, 10, 9, 0),
                    durationMs = 3_600_000L,
                    hourlyRate = Ref.standardHourlyRate,
                    multiplier = 1.0,
                ),
            ),
        )
        val record = ScheduleDayRecord(
            dayKey = "2026-12-11",
            wires = listOf(
                Segment(
                    startWallMs = wallOf(2026, 12, 11, 9, 0),
                    durationMs = 2_700_000L,
                    hourlyRate = Ref.standardHourlyRate,
                    multiplier = 1.0,
                ),
            ),
        )
        val ledger: Ledger = verifyLedger(
            schedule = schedule,
            scheduleDays = listOf(record),
            sessions = listOf(session),
            activeSessionId = null,
        )
        val snapshot = ledger.copy()

        repeat(30) { round ->
            decideToRealtime(9, round % 60)
            decideToRealtime(13, round % 60, realtimeSessionActive = round % 2 == 0)
        }

        assertEquals("锁定判定期间账本必须逐字段不变", snapshot, ledger)
        assertEquals(1, ledger.sessions.size)
        assertEquals(1, ledger.scheduleDays.size)
        assertEquals(3_600_000L, ledger.sessions[0].segments[0].durationMs)
    }

    @Test
    fun `未启用排期时不锁以避免死路`() {
        // 当前实现口径：scheduleCounting 要求 enabled 且 windows 非空。
        // 未启用时排期不产生金额，若仍锁死在排期页会构成死路，与设计文档 6.2 第 3 行一致。
        val disabled = twoWindowSchedule(1.5, enabled = false)
        assertFalse(ScheduleLock.scheduleCounting(disabled))
        assertSame(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(
                target = HomeMode.REALTIME,
                position = ScheduleCalculator.position(wallOf(2026, 12, 11, 13, 45), disabled, VZONE),
                realtimeSessionActive = false,
                schedule = disabled,
            ),
        )
        // 启用后同一时刻必须被拒绝，说明差别只来自 enabled。
        assertTrue(ScheduleLock.scheduleCounting(schedule))
        assertTrue(decideToRealtime(13, 45) is ScheduleLock.Decision.BlockedByWorkWindow)
    }

    @Test
    fun `段号边界在 1 至 6 之间`() {
        assertEquals(1, ScheduleLock.MIN_WINDOW_INDEX)
        assertEquals(6, ScheduleLock.MAX_WINDOW_INDEX)
        assertTrue(ScheduleLock.isValidWindowIndex(1))
        assertTrue(ScheduleLock.isValidWindowIndex(6))
        assertFalse(ScheduleLock.isValidWindowIndex(0))
        assertFalse(ScheduleLock.isValidWindowIndex(7))
    }

    @Test
    fun `位置四态与设计文档 6_4 一致`() {
        assertEquals(ScheduleCalculator.State.NOT_STARTED, positionAt(8, 0).state)
        assertEquals(1, positionAt(8, 0).nextWindowIndex)
        assertEquals(ScheduleCalculator.State.IN_WINDOW, positionAt(9, 30).state)
        assertEquals(ScheduleCalculator.State.ON_BREAK, positionAt(12, 30).state)
        assertEquals(2, positionAt(12, 30).nextWindowIndex)
        assertEquals(ScheduleCalculator.State.FINISHED, positionAt(19, 0).state)
        assertTrue(positionAt(13, 45).isInsideWindow)
        assertFalse(positionAt(18, 0).isInsideWindow)
        assertEquals(LocalDate.of(2026, 12, 11), positionAt(13, 45).hit!!.startDate)
    }
}
