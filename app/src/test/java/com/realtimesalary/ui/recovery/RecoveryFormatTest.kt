package com.realtimesalary.ui.recovery

import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.domain.HeartbeatStatus
import com.realtimesalary.domain.RecoveryInfo
import com.realtimesalary.domain.RecoveryOption
import com.realtimesalary.domain.RecoveryPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 6.2 恢复对话框与 6.3 存储回退提示的文案测试，纯 JVM。
 *
 * 断言关注三类事实：时间与时长格式、四种心跳状态的说法、什么时候需要提示存储回退。
 */
class RecoveryFormatTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private val heartbeatWall: Long =
        LocalDateTime.of(2026, 12, 8, 10, 31, 5).atZone(zone).toInstant().toEpochMilli()

    private val startWall: Long = heartbeatWall - 5_400_000L

    private val observedWall: Long = heartbeatWall + 600_000L

    private fun recovery(
        lastHeartbeatWallMs: Long = heartbeatWall,
        recordedElapsedMs: Long = 5_400_000L,
        observedAtWallMs: Long = observedWall,
        suggestedEndWallMs: Long? = heartbeatWall,
        paused: Boolean = false,
    ): RecoveryInfo = RecoveryInfo(
        sessionId = "session-1",
        dayKey = "2026-12-08",
        sessionStartWallMs = startWall,
        recordedElapsedMs = recordedElapsedMs,
        lastHeartbeatWallMs = lastHeartbeatWallMs,
        suggestedEndWallMs = suggestedEndWallMs,
        observedAtWallMs = observedAtWallMs,
        paused = paused,
    )

    @Test
    fun `时钟格式为月日时分秒`() {
        assertEquals("12-08 10:31:05", RecoveryFormat.clock(heartbeatWall, zone))
    }

    @Test
    fun `时长格式为时分秒并向下取整`() {
        assertEquals("00:00:00", RecoveryFormat.duration(0L))
        assertEquals("01:30:00", RecoveryFormat.duration(5_400_000L))
        assertEquals("01:02:05", RecoveryFormat.duration(3_725_999L))
        assertEquals("00:00:00", RecoveryFormat.duration(-5_000L))
        assertEquals("100:00:00", RecoveryFormat.duration(360_000_000L))
    }

    @Test
    fun `心跳有效时正文给出已保存时长与最后心跳时间`() {
        val info = recovery()
        val decision = RecoveryPlanner.decide(info)

        assertEquals(HeartbeatStatus.VALID, decision.status)
        val message = RecoveryFormat.recoveryMessage(info, decision, zone)

        assertTrue(message.contains("已按最后一次心跳保存 01:30:00 的工时"))
        assertTrue(message.contains("最后心跳：12-08 10:31:05"))
        assertTrue(message.contains("按建议时间结算"))
    }

    @Test
    fun `心跳在未来时正文说明无法确认时长`() {
        val future = observedWall + 3_600_000L
        val info = recovery(lastHeartbeatWallMs = future, suggestedEndWallMs = null)
        val decision = RecoveryPlanner.decide(info)

        assertEquals(HeartbeatStatus.IN_FUTURE, decision.status)
        val message = RecoveryFormat.recoveryMessage(info, decision, zone)

        assertTrue(message.contains("晚于当前时间"))
        assertTrue(message.contains("只能改为现在"))
    }

    @Test
    fun `心跳超过二十四小时时正文说明超过窗口`() {
        val expired = observedWall - RecoveryPlanner.WINDOW_MS - 1L
        val info = recovery(lastHeartbeatWallMs = expired, suggestedEndWallMs = null)
        val decision = RecoveryPlanner.decide(info)

        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertTrue(RecoveryFormat.recoveryMessage(info, decision, zone).contains("超过 24 小时"))
    }

    @Test
    fun `没有心跳记录时正文说明缺失`() {
        val info = recovery(lastHeartbeatWallMs = 0L, suggestedEndWallMs = null)
        val decision = RecoveryPlanner.decide(info)

        assertEquals(HeartbeatStatus.MISSING, decision.status)
        assertTrue(
            RecoveryFormat.recoveryMessage(info, decision, zone).contains("没有可用的心跳记录"),
        )
    }

    @Test
    fun `心跳异常时改为现在的说明只保留已记录的工时`() {
        // 引擎在心跳异常时只改结束时间、不补时长，说明文字要与之一致（2026-12-19 修复）。
        val info = recovery(
            lastHeartbeatWallMs = observedWall - RecoveryPlanner.WINDOW_MS - 1L,
            suggestedEndWallMs = null,
        )
        val decision = RecoveryPlanner.decide(info)

        assertEquals(HeartbeatStatus.EXPIRED, decision.status)
        assertEquals(
            "按当前时间结束，只保留已记录的工时，最后心跳之后的时间不计入",
            RecoveryFormat.optionDescription(decision, RecoveryOption.SETTLE_AT_NOW, zone),
        )
    }

    @Test
    fun `选项文案与说明符合 6_2`() {
        val info = recovery()
        val decision = RecoveryPlanner.decide(info)

        assertEquals("按建议时间结算", RecoveryFormat.optionLabel(RecoveryOption.SETTLE_AT_SUGGESTED))
        assertEquals("改为现在", RecoveryFormat.optionLabel(RecoveryOption.SETTLE_AT_NOW))
        assertEquals("丢弃本次", RecoveryFormat.optionLabel(RecoveryOption.DISCARD))
        assertEquals(
            "结束时间 12-08 10:31:05",
            RecoveryFormat.optionDescription(decision, RecoveryOption.SETTLE_AT_SUGGESTED, zone),
        )
        assertTrue(
            RecoveryFormat.optionDescription(decision, RecoveryOption.SETTLE_AT_NOW, zone)
                .contains("按当前时间结束"),
        )
        assertTrue(
            RecoveryFormat.optionDescription(decision, RecoveryOption.DISCARD, zone)
                .contains("不计入统计"),
        )
    }

    @Test
    fun `暂停态被关闭时的正文与选项文案`() {
        // 2026-12-20：暂停态恢复给「继续计时」「结束本次」「丢弃本次」，正文说明暂停期间不计入。
        val info = recovery(paused = true)
        val decision = RecoveryPlanner.decide(info)

        val message = RecoveryFormat.recoveryMessage(info, decision, zone)
        assertTrue(message.contains("暂停状态下被关闭"))
        assertTrue(message.contains("已记录 01:30:00 的工时"))
        assertTrue(message.contains("暂停期间不计入"))
        assertEquals("继续计时", RecoveryFormat.optionLabel(RecoveryOption.RESUME))
        assertEquals("结束本次", RecoveryFormat.optionLabel(RecoveryOption.END_PAUSED))
        assertEquals("丢弃本次", RecoveryFormat.optionLabel(RecoveryOption.DISCARD))
        assertEquals(
            "从现在开始新的分段，暂停期间不计入工时",
            RecoveryFormat.optionDescription(decision, RecoveryOption.RESUME, zone),
        )
        assertEquals(
            "结束时间取暂停时刻，保留已记录的工时",
            RecoveryFormat.optionDescription(decision, RecoveryOption.END_PAUSED, zone),
        )
    }

    @Test
    fun `只有回退到备份或重建时才提示存储损坏`() {
        assertFalse(
            RecoveryFormat.shouldPrompt(
                LedgerLoad(SalaryDefaults.ledger, LedgerSource.PRIMARY, firstLaunch = true),
            ),
        )
        assertFalse(
            RecoveryFormat.shouldPrompt(
                LedgerLoad(SalaryDefaults.ledger, LedgerSource.PRIMARY, firstLaunch = false),
            ),
        )
        assertTrue(
            RecoveryFormat.shouldPrompt(
                LedgerLoad(SalaryDefaults.ledger, LedgerSource.BACKUP, firstLaunch = false),
            ),
        )
        assertTrue(
            RecoveryFormat.shouldPrompt(
                LedgerLoad(SalaryDefaults.ledger, LedgerSource.DEFAULT, firstLaunch = false),
            ),
        )
    }

    @Test
    fun `存储回退提示的标题与正文对应 6_3`() {
        assertEquals("账本已从备份恢复", RecoveryFormat.storageTitle(LedgerSource.BACKUP))
        assertEquals("账本损坏，已按默认设置重建", RecoveryFormat.storageTitle(LedgerSource.DEFAULT))

        val backupMessage = RecoveryFormat.storageMessage(
            LedgerSource.BACKUP,
            listOf("主账本不可用：账本 JSON 解析失败", "已回退到上一次完整写入的备份账本"),
        )
        assertTrue(backupMessage.contains("回退到上一次完整写入的备份账本"))
        assertTrue(backupMessage.contains("主账本不可用"))

        val rebuiltMessage = RecoveryFormat.storageMessage(
            LedgerSource.DEFAULT,
            listOf("主账本不可用：账本内容为空", "备份账本不可用：账本内容为空"),
        )
        assertTrue(rebuiltMessage.contains("按默认设置重建账本"))
    }

    @Test
    fun `存储回退提示最多列出三条原因`() {
        val warnings = (1..5).map { "第 $it 条原因" }

        val message = RecoveryFormat.storageMessage(LedgerSource.DEFAULT, warnings)

        assertTrue(message.contains("第 1 条原因"))
        assertTrue(message.contains("第 3 条原因"))
        assertFalse(message.contains("第 4 条原因"))
    }
}
