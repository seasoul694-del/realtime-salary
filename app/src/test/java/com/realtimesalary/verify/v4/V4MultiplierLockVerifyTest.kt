package com.realtimesalary.verify.v4

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.OperationResult
import com.realtimesalary.domain.RecoveryInfo
import com.realtimesalary.domain.RecoveryOption
import com.realtimesalary.domain.RecoveryPlanner
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.TimerState
import com.realtimesalary.service.NotificationContent
import com.realtimesalary.ui.home.ScheduleLock
import com.realtimesalary.ui.home.ScheduleLock.scheduleCounting
import com.realtimesalary.ui.recovery.RecoveryFormat
import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.ui.setup.SetupDraft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收：专项 6（倍率记住上次选择）、专项 7（当天已清除时允许切到实时页）
 * 与专项 9 的可纯 JVM 验证部分（后台通知开关、心跳异常说明、草稿往返、心跳不清提示）。
 */
class V4MultiplierLockVerifyTest {

    private val dec1 = v4Day(2026, 12, 1)
    private val dec8 = v4Day(2026, 12, 8)
    private val dec14 = v4Day(2026, 12, 14) // 周一
    private val dec15 = v4Day(2026, 12, 15)

    private val workSchedule = v4Schedule(
        windows = listOf(v4Win(9, 12, 1.0), v4Win(13, 18, 1.5)),
        enabled = true,
        enabledFrom = dec1,
    )

    // ---------- 专项 6：倍率记住上次选择 ----------

    @Test
    fun `账本编解码保留倍率 旧账本缺键取默认 非法值修复为 1_0`() {
        val ledger = v4Ledger(multiplier = 3.0)
        val encoded = LedgerCodec.encode(ledger)
        assertTrue("编码结果包含 multiplier 字段", encoded.contains("\"multiplier\":3.0"))

        val decoded = LedgerCodec.decode(encoded, V4_ZONE)
        assertEquals(3.0, decoded.ledger.multiplier, 0.0)

        val legacy = encoded.replace(",\"multiplier\":3.0", "")
        val legacyDecoded = LedgerCodec.decode(legacy, V4_ZONE)
        assertEquals("旧账本缺这个键时取默认 1.0", 1.0, legacyDecoded.ledger.multiplier, 0.0)
        assertTrue("缺默认键不产生警告", legacyDecoded.warnings.none { it.contains("倍率") })

        for (bad in listOf("9.0", "2.5", "0.0", "-1.0")) {
            val broken = LedgerCodec.decode(encoded.replace("\"multiplier\":3.0", "\"multiplier\":$bad"), V4_ZONE)
            assertEquals("非法倍率 $bad 修复为 1.0", 1.0, broken.ledger.multiplier, 0.0)
            assertTrue(broken.warnings.any { it.contains("记住的倍率") })
        }
    }

    @Test
    fun `空闲时选择倍率写盘 结束计时后保留并用于下一次开始`() = runBlocking {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 20))
        rig.engine.initialize()

        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))
        assertEquals(1.5, rig.gateway.stored.multiplier, 0.0)
        assertEquals(1.5, rig.engine.uiState.value.multiplier, 0.0)

        assertEquals(OperationResult.Success, rig.engine.start())
        assertEquals(1.5, rig.gateway.stored.sessions.single().segments.single().multiplier, 0.0)
        rig.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, rig.engine.stop())

        assertEquals("结束计时不回到 1.0", 1.5, rig.engine.uiState.value.multiplier, 0.0)
        assertEquals(1.5, rig.gateway.stored.multiplier, 0.0)
        assertEquals(OperationResult.Success, rig.engine.start())
        assertEquals(1.5, rig.gateway.stored.sessions.last().segments.single().multiplier, 0.0)
    }

    @Test
    fun `计时中切换倍率闭合旧分段并随写盘记住`() = runBlocking {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        rig.clock.advance(10 * 60_000L)

        assertEquals(OperationResult.Success, rig.engine.setMultiplier(2.0))

        val segments = rig.gateway.stored.sessions.single().segments
        assertEquals(2, segments.size)
        assertEquals(1.0, segments[0].multiplier, 0.0)
        assertEquals(10 * 60_000L, segments[0].durationMs)
        assertEquals(2.0, segments[1].multiplier, 0.0)
        assertEquals(0L, segments[1].durationMs)
        assertEquals(2.0, rig.gateway.stored.multiplier, 0.0)
        assertEquals(2.0, rig.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `进程重启空闲时读回倍率 再次 initialize 不重置`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 20))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.setMultiplier(3.0))

        first.engine.initialize()
        assertEquals("同一引擎再次 initialize 不重置", 3.0, first.engine.uiState.value.multiplier, 0.0)

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 21))
        restarted.engine.initialize()
        assertEquals("新引擎进程重启读回", 3.0, restarted.engine.uiState.value.multiplier, 0.0)
        assertEquals(OperationResult.Success, restarted.engine.start())
        assertEquals(3.0, restarted.gateway.stored.sessions.single().segments.single().multiplier, 0.0)
    }

    @Test
    fun `运行中被关闭后重启仍保留倍率`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        assertEquals(OperationResult.Success, first.engine.setMultiplier(1.5))
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.writeHeartbeat())

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 12))
        restarted.engine.initialize()

        assertEquals(1.5, restarted.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `丢弃恢复会话后倍率仍保留`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.setMultiplier(1.5))
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.writeHeartbeat())

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 12))
        restarted.engine.initialize()
        assertNotNull(restarted.engine.uiState.value.recovery)
        assertEquals(OperationResult.Success, restarted.engine.discardRecoveredSession())

        assertEquals(TimerState.IDLE, restarted.engine.uiState.value.timerState)
        assertEquals(1.5, restarted.gateway.stored.multiplier, 0.0)
        assertEquals(1.5, restarted.engine.uiState.value.multiplier, 0.0)

        val third = v4Rig(restarted.gateway.stored, v4Wall(dec8, 13))
        third.engine.initialize()
        assertEquals(1.5, third.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `暂停中改选倍率后进程重启应保留所选值`() = runBlocking {
        // 计划书第 16 节第 9 条：选择倍率时写进账本，进程重启后都保留；暂停中同样可以选择倍率。
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.pause())
        assertEquals(OperationResult.Success, first.engine.setMultiplier(2.0))
        assertEquals("暂停中改选已写入账本", 2.0, first.gateway.stored.multiplier, 0.0)
        assertEquals(2.0, first.engine.uiState.value.multiplier, 0.0)

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 13))
        restarted.engine.initialize()

        assertEquals("暂停态被杀重开后应从账本读回 2.0", 2.0, restarted.engine.uiState.value.multiplier, 0.0)
    }

    @Test
    fun `暂停中改选倍率后重启继续计时的新分段应沿用所选倍率`() = runBlocking {
        val first = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        first.engine.initialize()
        assertEquals(OperationResult.Success, first.engine.start())
        first.clock.advance(V4_HOUR_MS)
        assertEquals(OperationResult.Success, first.engine.pause())
        assertEquals(OperationResult.Success, first.engine.setMultiplier(2.0))

        val restarted = v4Rig(first.gateway.stored, v4Wall(dec8, 13))
        restarted.engine.initialize()
        assertEquals(OperationResult.Success, restarted.engine.resumeRecoveredPausedSession())

        assertEquals(2.0, restarted.gateway.stored.sessions.single().segments.last().multiplier, 0.0)
    }

    @Test
    fun `账本里非法倍率启动时回到默认 1_0`() = runBlocking {
        val rig = v4Rig(v4Ledger(multiplier = 7.0), v4Wall(dec8, 20))
        rig.engine.initialize()
        assertEquals(1.0, rig.engine.uiState.value.multiplier, 0.0)
        assertEquals(OperationResult.Success, rig.engine.start())
        assertEquals(1.0, rig.gateway.stored.sessions.single().segments.single().multiplier, 0.0)
    }

    // ---------- 专项 7：当天已清除时允许切到实时页 ----------

    @Test
    fun `未清除时工作段内拒绝切到实时页 段外允许`() {
        fun decision(day: java.time.LocalDate, hour: Int, minute: Int = 0): ScheduleLock.Decision {
            val nowWall = v4Wall(day, hour, minute)
            val position = ScheduleCalculator.position(nowWall, workSchedule, V4_ZONE)
            return ScheduleLock.decide(
                target = HomeMode.REALTIME,
                position = position,
                realtimeSessionActive = false,
                schedule = workSchedule,
                todayVoided = false,
            )
        }

        assertEquals(
            ScheduleLock.Decision.BlockedByWorkWindow(1, 9 * 60, 12 * 60),
            decision(dec14, 9),
        )
        assertEquals(
            ScheduleLock.Decision.BlockedByWorkWindow(1, 9 * 60, 12 * 60),
            decision(dec14, 11, 59),
        )
        assertEquals(ScheduleLock.Decision.Allow, decision(dec14, 8, 59))
        assertEquals(ScheduleLock.Decision.Allow, decision(dec14, 12))
        assertEquals(ScheduleLock.Decision.Allow, decision(dec14, 12, 30))
        assertEquals(
            ScheduleLock.Decision.BlockedByWorkWindow(2, 13 * 60, 18 * 60),
            decision(dec14, 13),
        )
        assertEquals(ScheduleLock.Decision.Allow, decision(dec14, 18))
        assertEquals(ScheduleLock.Decision.Allow, decision(dec14, 22))
    }

    @Test
    fun `跨午夜窗口内当天已清除时允许切到实时页`() {
        val nightSchedule = v4Schedule(
            windows = listOf(v4Win(22, 2, 1.5)),
            enabled = true,
            enabledFrom = dec1,
        )
        val nowWall = v4Wall(dec15, 0, 30)
        val position = ScheduleCalculator.position(nowWall, nightSchedule, V4_ZONE)
        assertTrue(position.isInsideWindow)

        assertEquals(
            ScheduleLock.Decision.BlockedByWorkWindow(1, 22 * 60, 2 * 60),
            ScheduleLock.decide(HomeMode.REALTIME, position, false, nightSchedule, false),
        )
        assertEquals(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(HomeMode.REALTIME, position, false, nightSchedule, true),
        )
    }

    @Test
    fun `当天已清除时工作段内允许切到实时页`() {
        val nowWall = v4Wall(dec14, 10)
        val position = ScheduleCalculator.position(nowWall, workSchedule, V4_ZONE)
        assertTrue(position.isInsideWindow)

        assertEquals(
            ScheduleLock.Decision.Allow,
            ScheduleLock.decide(HomeMode.REALTIME, position, realtimeSessionActive = false, schedule = workSchedule, todayVoided = true),
        )
    }

    @Test
    fun `已清除不影响切往排期页的判定`() {
        val nowWall = v4Wall(dec14, 10)
        val position = ScheduleCalculator.position(nowWall, workSchedule, V4_ZONE)

        for (voided in listOf(false, true)) {
            assertEquals(
                "实时会话存在时无论是否清除都拒绝切往排期页",
                ScheduleLock.Decision.BlockedByRealtimeSession,
                ScheduleLock.decide(HomeMode.SCHEDULE, position, true, workSchedule, voided),
            )
            assertEquals(
                "没有实时会话时切往排期页允许",
                ScheduleLock.Decision.Allow,
                ScheduleLock.decide(HomeMode.SCHEDULE, position, false, workSchedule, voided),
            )
        }
        // 不在工作段内也照常允许。
        val outside = ScheduleCalculator.position(v4Wall(dec14, 20), workSchedule, V4_ZONE)
        assertEquals(ScheduleLock.Decision.Allow, ScheduleLock.decide(HomeMode.SCHEDULE, outside, false, workSchedule, false))
    }

    @Test
    fun `ScheduleLock 判定入参为五个布尔输入且不含账本`() {
        val decideMethod = ScheduleLock::class.java.methods.first { it.name == "decide" }
        assertEquals(5, decideMethod.parameterTypes.size)
        assertTrue(decideMethod.parameterTypes.none { it == Ledger::class.java })
        assertEquals(Boolean::class.javaPrimitiveType, decideMethod.parameterTypes.last())
    }

    @Test
    fun `scheduleCounting 按当日生效的那一套判定`() {
        assertTrue(scheduleCounting(workSchedule, dec14))
        assertFalse(scheduleCounting(workSchedule.copy(enabled = false), dec14))

        val weekendEmpty = workSchedule.copy(weekendEnabled = true, weekendWindows = emptyList())
        assertFalse(scheduleCounting(weekendEmpty, v4Day(2026, 12, 19)))
        assertFalse(scheduleCounting(weekendEmpty, v4Day(2026, 12, 20)))
        assertTrue(scheduleCounting(weekendEmpty, dec14))

        val weekendSet = workSchedule.copy(weekendEnabled = true, weekendWindows = listOf(v4Win(10, 14)))
        assertTrue(scheduleCounting(weekendSet, v4Day(2026, 12, 19)))
        // 周末未启用沿用工作日那套。
        assertTrue(scheduleCounting(workSchedule, v4Day(2026, 12, 19)))
    }

    // ---------- 专项 9：后台通知开关、心跳异常说明、草稿往返、提示保持 ----------

    @Test
    fun `排期前台服务在后台通知关闭时不运行`() {
        val base = v4Ledger(settings = v4Settings(), schedule = workSchedule, homeMode = HomeMode.SCHEDULE)
        val dayWall = v4Wall(dec14, 10)

        assertTrue(NotificationContent.shouldRunScheduleService(base, dayWall, V4_ZONE))
        assertFalse(
            "后台通知关闭时排期服务不运行",
            NotificationContent.shouldRunScheduleService(
                base.copy(settings = base.settings.copy(backgroundNotification = false)),
                dayWall,
                V4_ZONE,
            ),
        )
        assertFalse(
            "首页在实时页时不运行排期服务",
            NotificationContent.shouldRunScheduleService(base.copy(homeMode = HomeMode.REALTIME), dayWall, V4_ZONE),
        )
        assertFalse(
            "排期未启用时不运行",
            NotificationContent.shouldRunScheduleService(base.copy(schedule = workSchedule.copy(enabled = false)), dayWall, V4_ZONE),
        )
        assertFalse(
            "周末不工作的日子不运行",
            NotificationContent.shouldRunScheduleService(
                base.copy(schedule = workSchedule.copy(weekendEnabled = true, weekendWindows = emptyList())),
                v4Wall(2026, 12, 19, 10),
                V4_ZONE,
            ),
        )
        assertFalse(
            "早于启用日不运行",
            NotificationContent.shouldRunScheduleService(
                base.copy(schedule = workSchedule.copy(enabledFromDayKey = "2026-12-15")),
                dayWall,
                V4_ZONE,
            ),
        )
        assertTrue(
            "启用日为空视为没有起始限制",
            NotificationContent.shouldRunScheduleService(
                base.copy(schedule = workSchedule.copy(enabledFromDayKey = "")),
                dayWall,
                V4_ZONE,
            ),
        )

        val off = base.copy(settings = base.settings.copy(backgroundNotification = false))
        assertEquals(
            NotificationContent.ScheduleServiceAction.STOP,
            NotificationContent.scheduleServiceAction(off, dayWall, serviceRunning = true, startedForSchedule = true, zoneId = V4_ZONE),
        )
        assertEquals(
            NotificationContent.ScheduleServiceAction.NONE,
            NotificationContent.scheduleServiceAction(off, dayWall, serviceRunning = true, startedForSchedule = false, zoneId = V4_ZONE),
        )
    }

    @Test
    fun `心跳异常时改为现在的说明只保留已记录工时 有效心跳说明计入本次`() {
        val observed = v4Wall(dec8, 12)
        val validInfo = RecoveryInfo(
            sessionId = "s",
            dayKey = "2026-12-08",
            sessionStartWallMs = v4Wall(dec8, 9),
            recordedElapsedMs = V4_HOUR_MS,
            lastHeartbeatWallMs = v4Wall(dec8, 10),
            suggestedEndWallMs = v4Wall(dec8, 10),
            observedAtWallMs = observed,
            paused = false,
        )
        val abnormalCases = listOf(
            "未来" to validInfo.copy(lastHeartbeatWallMs = observed + 60_000L, suggestedEndWallMs = null),
            "超过 24 小时" to validInfo.copy(lastHeartbeatWallMs = observed - 25 * V4_HOUR_MS, suggestedEndWallMs = null),
            "缺失" to validInfo.copy(lastHeartbeatWallMs = 0L, suggestedEndWallMs = null),
        )
        val validDecision = RecoveryPlanner.decide(validInfo)
        assertEquals(
            "按当前时间结束，最后心跳到当前时间计入本次",
            RecoveryFormat.optionDescription(validDecision, RecoveryOption.SETTLE_AT_NOW, V4_ZONE),
        )

        for ((label, info) in abnormalCases) {
            val decision = RecoveryPlanner.decide(info)
            assertEquals(label, listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD), decision.options)
            val text = RecoveryFormat.optionDescription(decision, RecoveryOption.SETTLE_AT_NOW, V4_ZONE)
            assertEquals(label, "按当前时间结束，只保留已记录的工时，最后心跳之后的时间不计入", text)
            assertTrue("$label 应包含只保留已记录的工时", text.contains("只保留已记录的工时"))
            assertFalse("$label 不得声称计入最后心跳之后的时间", text.contains("最后心跳到当前时间计入本次"))
            assertEquals(label, "改为现在", RecoveryFormat.optionLabel(RecoveryOption.SETTLE_AT_NOW))
        }
    }

    @Test
    fun `薪资设置草稿保存恢复往返并保持未编辑字段`() {
        val settings = v4Settings(
            mode = PayMode.YEARLY,
            amount = 123_456.78,
            dailyHours = 6.5,
            holidayDays = 5,
            payDaysPerMonth = 22.0,
            decimals = 3,
            keepScreenOn = true,
            backgroundNotification = false,
        )
        val draft = SetupDraft.fromSettings(settings).withAmountText("1234.")
        val restored = SetupDraft.fromSaved(SetupDraft.toSaved(draft))

        assertEquals(draft, restored)
        assertEquals("金额文本原样保留", "1234.", restored!!.amountText)
        assertEquals("旧账本的假期天数不进入草稿", 6.5, SetupDraft.fromSettings(settings).dailyHours, 0.0)
        assertEquals("保存时假期天数归零", 0, draft.toSettings().holidayDays)
        assertEquals("账本保存的工时原样保留", 6.5, draft.toSettings().dailyHours, 0.0)
        assertEquals(PayMode.YEARLY, restored.mode)
        assertEquals(3, restored.decimals)
        assertEquals(22.0, restored.payDaysPerMonth, 0.0)
        assertTrue(restored.keepScreenOn)
        assertFalse(restored.backgroundNotification)

        assertNull(SetupDraft.fromSaved(emptyList()))
        assertNull(SetupDraft.fromSaved(listOf("MONTHLY", "100", "8", "0", "21.75", "true")))
        val fallback = SetupDraft.fromSaved(listOf("UNKNOWN", "12", "bad", "x", "y", "z", "w"))!!
        assertEquals(PayMode.MONTHLY, fallback.mode)
        assertEquals("12", fallback.amountText)
        assertEquals(0.5, fallback.dailyHours, 0.0)
        assertEquals(0, fallback.decimals)
        assertEquals(21.75, fallback.payDaysPerMonth, 0.0)
        assertTrue(fallback.keepScreenOn)
        assertTrue(fallback.backgroundNotification)
    }

    @Test
    fun `排期设置草稿保存恢复往返含周末与跨午夜段，损坏返回 null`() {
        val draft = ScheduleDraft(
            windows = listOf(v4Win(9, 12, 1.0), v4Win(22, 2, 1.5)),
            weekendWindows = listOf(v4WinMin(10 * 60, 14 * 60, 1.0)),
            weekendEnabled = true,
            enabledFromDayKey = "2026-12-01",
        )
        assertEquals(draft, ScheduleDraft.fromSaved(ScheduleDraft.toSaved(draft)))

        val zeroWeekend = ScheduleDraft(
            windows = listOf(v4Win(9, 12)),
            weekendWindows = emptyList(),
            weekendEnabled = true,
            enabledFromDayKey = "",
        )
        assertEquals(zeroWeekend, ScheduleDraft.fromSaved(ScheduleDraft.toSaved(zeroWeekend)))
        assertEquals(ScheduleDraft.default, ScheduleDraft.fromSaved(ScheduleDraft.toSaved(ScheduleDraft.default)))

        assertNull(ScheduleDraft.fromSaved(emptyList()))
        assertNull(ScheduleDraft.fromSaved(listOf("2026-12-01", "not-bool", "1", "540", "720", "1.0", "0")))
        assertNull(ScheduleDraft.fromSaved(listOf("2026-12-01", "true", "1", "540", "720")))
        assertNull(ScheduleDraft.fromSaved(listOf("2026-12-01", "true", "-1")))
        assertNull(ScheduleDraft.fromSaved(listOf("2026-12-01", "true", "1", "x", "720", "1.0", "0")))
    }

    @Test
    fun `心跳写盘成功不抹掉尚未显示的提示`() = runBlocking {
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        rig.engine.initialize()
        assertEquals(OperationResult.Success, rig.engine.start())
        assertEquals(OperationResult.Success, rig.engine.setMultiplier(1.5))
        assertEquals("已切换为 1.5 倍", rig.engine.uiState.value.notice)

        rig.clock.advance(30_000L)
        assertEquals(OperationResult.Success, rig.engine.writeHeartbeat())

        assertEquals("心跳成功不应把未显示的提示清空", "已切换为 1.5 倍", rig.engine.uiState.value.notice)
        assertEquals("已切换为 1.5 倍", rig.engine.consumeNotice())
        assertNull(rig.engine.consumeNotice())
    }
}
