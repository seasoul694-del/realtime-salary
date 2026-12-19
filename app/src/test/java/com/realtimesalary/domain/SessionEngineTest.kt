package com.realtimesalary.domain

import com.realtimesalary.core.ClockGuard
import com.realtimesalary.core.ClockReading
import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.core.TimeSource
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerGateway
import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.SaveOutcome
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.data.WorkSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 计时引擎的纯 JVM 测试，不触碰 Android 与文件系统。
 *
 * 覆盖 11 节 M2 验收要求的三类场景（暂停恢复、进程重建、跨天），
 * 以及 3.4 倍率分段、3.8 时钟回拨（UT-13）与设备重启、6.1 先落盘后计时、6.2 恢复流程。
 */
class SessionEngineTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 3.7 节的算例参数：月薪 10000，h = 8，假期 2，p = 21.75。 */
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

    private val hourlyRate: Double = 10000.0 / (19.75 * 8.0)

    private val elapsedBase = 5_000_000L

    private fun wall(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun defaultLedger(): Ledger = SalaryDefaults.ledger.copy(settings = settings)

    private fun fixture(
        ledger: Ledger = defaultLedger(),
        time: FakeTimeSource = FakeTimeSource(wall(8, 9), elapsedBase),
        gateway: FakeGateway = FakeGateway(ledger),
    ): Fixture {
        val engine = SessionEngine(
            gateway = gateway,
            timeSource = time,
            zoneId = zone,
            idGenerator = { "session-test" },
        )
        return Fixture(engine, gateway, time)
    }

    private fun ledgerWithActiveSession(
        startWall: Long = wall(8, 9),
        firstDurationMs: Long = 3_600_000L,
        openDurationMs: Long = 1_800_000L,
        heartbeatWallMs: Long = startWall + firstDurationMs + openDurationMs,
    ): Ledger {
        val session = WorkSession(
            id = "active-1",
            dayKey = "2026-12-08",
            startWallMs = startWall,
            endWallMs = null,
            segments = listOf(
                Segment(startWall, firstDurationMs, hourlyRate, 1.0),
                Segment(startWall + firstDurationMs, openDurationMs, hourlyRate, 1.0),
            ),
        )
        return defaultLedger().copy(
            sessions = listOf(session),
            activeSessionId = "active-1",
            lastHeartbeatWallMs = heartbeatWallMs,
        )
    }

    // ---------- 6.1 先落盘后计时 ----------

    @Test
    fun `开始前先落盘，落盘成功才进入计时态`() = runBlocking {
        val order = mutableListOf<String>()
        val fixture = fixture()
        fixture.gateway.onSave = { order += "save" }
        fixture.engine.bindForegroundService(object : SessionEngine.ForegroundServiceHooks {
            override fun onTimingStarted() {
                order += "hook:started"
            }
        })

        val result = fixture.engine.start()

        assertEquals(OperationResult.Success, result)
        assertEquals(listOf("save", "hook:started"), order)
        assertEquals(TimerState.RUNNING, fixture.engine.uiState.value.timerState)
        val stored = fixture.gateway.stored
        assertEquals("session-test", stored.activeSessionId)
        assertEquals("2026-12-08", stored.sessions.single().dayKey)
        assertEquals(1, stored.sessions.single().segments.size)
        assertEquals(0L, stored.sessions.single().segments.single().durationMs)
        assertEquals(hourlyRate, stored.sessions.single().segments.single().hourlyRate, 1e-9)
        assertNull(stored.sessions.single().endWallMs)
    }

    @Test
    fun `落盘失败时保持空闲，不写入也不切换状态`() = runBlocking {
        val fixture = fixture()
        fixture.gateway.failSaves = true

        val result = fixture.engine.start()

        assertTrue(result is OperationResult.Failed)
        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
        assertTrue(fixture.gateway.savedSnapshots.isEmpty())
        assertNull(fixture.gateway.stored.activeSessionId)
        assertTrue(fixture.gateway.stored.sessions.isEmpty())
    }

    @Test
    fun `重复开始被拒绝`() = runBlocking {
        val fixture = fixture()
        assertEquals(OperationResult.Success, fixture.engine.start())

        assertEquals(
            OperationResult.Failed("已有进行中的会话，不能重复开始"),
            fixture.engine.start(),
        )
    }

    // ---------- 场景一：暂停恢复 ----------

    @Test
    fun `暂停恢复后时长与金额正确`() = runBlocking {
        val fixture = fixture()
        fixture.engine.initialize()
        assertEquals(OperationResult.Success, fixture.engine.start())

        fixture.time.advance(3_600_000L)
        assertEquals(OperationResult.Success, fixture.engine.pause())
        assertEquals(TimerState.PAUSED, fixture.engine.uiState.value.timerState)
        assertEquals(3_600_000L, fixture.engine.uiState.value.sample.sessionElapsedMs)
        assertEquals(hourlyRate, fixture.engine.uiState.value.sample.sessionAmount, 1e-9)

        // 暂停期间推进 30 分钟，时长不得增加。
        fixture.time.advance(1_800_000L)
        fixture.engine.tick()
        assertEquals(3_600_000L, fixture.engine.uiState.value.sample.sessionElapsedMs)
        assertEquals(hourlyRate, fixture.engine.uiState.value.sample.sessionAmount, 1e-9)

        assertEquals(OperationResult.Success, fixture.engine.resume())
        fixture.time.advance(7_200_000L)
        assertEquals(OperationResult.Success, fixture.engine.stop())

        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
        val stored = fixture.gateway.stored
        assertNull(stored.activeSessionId)
        val ended = stored.sessions.single()
        assertEquals(2, ended.segments.size)
        assertEquals(3_600_000L, ended.segments[0].durationMs)
        assertEquals(7_200_000L, ended.segments[1].durationMs)
        assertEquals(10_800_000L, ended.segments.sumOf { it.durationMs })
        assertEquals(3 * hourlyRate, RateCalculator.sessionAmount(ended.segments), 1e-9)
        assertEquals(
            wall(8, 9) + 3_600_000L + 1_800_000L + 7_200_000L,
            ended.endWallMs,
        )
    }

    // ---------- 场景二：倍率分段（3.7 加班算例） ----------

    @Test
    fun `倍率分段金额与 3_7 加班算例一致`() = runBlocking {
        val fixture = fixture()
        val startWall = fixture.time.wallMs
        assertEquals(OperationResult.Success, fixture.engine.start())

        fixture.time.advance(28_800_000L)
        assertEquals(OperationResult.Success, fixture.engine.setMultiplier(1.5))
        assertEquals("已切换为 1.5 倍", fixture.engine.uiState.value.notice)
        assertEquals(1.5, fixture.engine.uiState.value.multiplier, 0.0)

        // 3.4：切换时刻闭合旧分段并开启新分段，旧时段按旧倍率。
        val afterSwitch = fixture.gateway.stored.sessions.single()
        assertEquals(2, afterSwitch.segments.size)
        assertEquals(28_800_000L, afterSwitch.segments[0].durationMs)
        assertEquals(1.0, afterSwitch.segments[0].multiplier, 0.0)
        assertEquals(startWall + 28_800_000L, afterSwitch.segments[1].startWallMs)
        assertEquals(0L, afterSwitch.segments[1].durationMs)
        assertEquals(1.5, afterSwitch.segments[1].multiplier, 0.0)

        fixture.time.advance(7_200_000L)
        assertEquals(OperationResult.Success, fixture.engine.stop())

        val ended = fixture.gateway.stored.sessions.single()
        assertEquals(36_000_000L, ended.segments.sumOf { it.durationMs })
        assertEquals(
            506.33,
            MoneyFormat.roundTo(RateCalculator.segmentAmount(ended.segments[0]), 2),
            1e-9,
        )
        assertEquals(
            189.87,
            MoneyFormat.roundTo(RateCalculator.segmentAmount(ended.segments[1]), 2),
            1e-9,
        )
        assertEquals(
            696.20,
            MoneyFormat.roundTo(RateCalculator.sessionAmount(ended.segments), 2),
            1e-9,
        )
    }

    @Test
    fun `非法倍率被拒绝且不改变状态`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()

        assertEquals(
            OperationResult.Failed("倍率只允许 1.0、1.5、2.0、3.0"),
            fixture.engine.setMultiplier(1.25),
        )
        assertEquals(1.0, fixture.engine.uiState.value.multiplier, 0.0)
        assertEquals(1, fixture.gateway.stored.sessions.single().segments.size)
    }

    @Test
    fun `暂停中切换倍率不闭合分段，继续后新分段使用新倍率`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        fixture.time.advance(3_600_000L)
        fixture.engine.pause()

        assertEquals(OperationResult.Success, fixture.engine.setMultiplier(2.0))
        assertEquals(1, fixture.gateway.stored.sessions.single().segments.size)
        assertEquals(2.0, fixture.engine.uiState.value.multiplier, 0.0)

        fixture.engine.resume()
        val resumed = fixture.gateway.stored.sessions.single()
        assertEquals(2, resumed.segments.size)
        assertEquals(2.0, resumed.segments.last().multiplier, 0.0)
    }

    // ---------- 场景三：跨天拆分 ----------

    @Test
    fun `跨零点的会话按本地时区拆分，两日金额之和等于会话金额`() = runBlocking {
        val startWall = wall(8, 23)
        val fixture = fixture(time = FakeTimeSource(startWall, elapsedBase))
        fixture.engine.initialize()
        fixture.engine.start()

        fixture.time.advance(1_800_000L)
        val at2330 = fixture.engine.tick()
        assertEquals("2026-12-08", at2330.sample.dayKey)
        assertEquals(1_800_000L, at2330.sample.todayElapsedMs)

        fixture.time.advance(3_600_000L)
        val at0030 = fixture.engine.tick()
        assertEquals("2026-12-09", at0030.sample.dayKey)
        assertEquals(1_800_000L, at0030.sample.todayElapsedMs)
        assertEquals(5_400_000L, at0030.sample.sessionElapsedMs)
        assertEquals(
            RateCalculator.segmentAmount(1_800_000L, hourlyRate, 1.0),
            at0030.sample.todayAmount,
            1e-9,
        )

        fixture.engine.stop()
        val ended = fixture.gateway.stored.sessions.single()
        val days = RateCalculator.splitByDay(ended.segments, zone)
        assertEquals(listOf("2026-12-08", "2026-12-09"), days.map { it.dayKey })
        assertEquals(3_600_000L, days[0].durationMs)
        assertEquals(1_800_000L, days[1].durationMs)
        // 3.8 与 8.1：拆分取整前两日金额之和应等于会话金额。
        assertEquals(
            RateCalculator.sessionAmount(ended.segments),
            days.sumOf { it.amount },
            1e-9,
        )
    }

    // ---------- 3.8 时钟异常 ----------

    @Test
    fun `系统时间被回拨时时长仍按单调时钟且给出提示`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        fixture.time.advance(3_600_000L)
        fixture.time.wallMs -= 3_600_000L
        fixture.time.advance(3_600_000L)

        val ui = fixture.engine.tick()

        assertEquals(7_200_000L, ui.sample.sessionElapsedMs)
        assertEquals(2 * hourlyRate, ui.sample.sessionAmount, 1e-9)
        assertEquals(ClockGuard.DRIFT_WARNING, ui.clockWarning)
    }

    @Test
    fun `设备重启后改用墙钟差值计算时长`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        val startWall = fixture.time.wallMs
        fixture.time.advance(1_800_000L)
        // 模拟重启：单调时钟从 10 分钟处重新计数，墙钟累计到 40 分钟。
        fixture.time.elapsedMs = 600_000L
        fixture.time.wallMs = startWall + 2_400_000L

        val ui = fixture.engine.tick()

        assertEquals(ClockGuard.REBOOT_WARNING, ui.clockWarning)
        assertEquals(2_400_000L, ui.sample.sessionElapsedMs)
        assertEquals(
            RateCalculator.segmentAmount(2_400_000L, hourlyRate, 1.0),
            ui.sample.sessionAmount,
            1e-9,
        )
    }

    @Test
    fun `结束时间不早于会话开始时间`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        val startWall = fixture.time.wallMs
        fixture.time.advance(3_600_000L)
        // 结束前把墙钟回拨两小时，结束时间不得早于开始时间。
        fixture.time.wallMs -= 7_200_000L

        fixture.engine.stop()

        val ended = fixture.gateway.stored.sessions.single()
        assertEquals(startWall, ended.endWallMs)
        assertEquals(3_600_000L, ended.segments.sumOf { it.durationMs })
    }

    // ---------- 6.1 心跳 ----------

    @Test
    fun `心跳写入后继续计时不重复计算已落盘时长`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        fixture.time.advance(600_000L)

        assertEquals(OperationResult.Success, fixture.engine.writeHeartbeat())
        val atHeartbeat = fixture.gateway.stored
        assertEquals(600_000L, atHeartbeat.sessions.single().segments.single().durationMs)
        assertEquals(fixture.time.wallMs, atHeartbeat.lastHeartbeatWallMs)

        fixture.time.advance(600_000L)
        val ui = fixture.engine.tick()
        assertEquals(1_200_000L, ui.sample.sessionElapsedMs)
        assertEquals(1_200_000L, ui.sample.todayElapsedMs)

        fixture.engine.stop()
        assertEquals(
            1_200_000L,
            fixture.gateway.stored.sessions.single().segments.sumOf { it.durationMs },
        )
    }

    // ---------- 6.2 进程重建与恢复 ----------

    @Test
    fun `进程被杀死后重新初始化进入暂停并给出恢复建议`() = runBlocking {
        val startWall = wall(8, 9)
        val heartbeat = startWall + 5_400_000L
        val ledger = ledgerWithActiveSession(
            startWall = startWall,
            heartbeatWallMs = heartbeat,
        )
        val fixture = fixture(
            ledger = ledger,
            time = FakeTimeSource(heartbeat + 600_000L, elapsedBase),
        )

        val init = fixture.engine.initialize()

        assertEquals(TimerState.PAUSED, fixture.engine.uiState.value.timerState)
        assertNotNull(init.recovery)
        val recovery = checkNotNull(init.recovery)
        assertEquals(heartbeat, recovery.suggestedEndWallMs)
        assertEquals(5_400_000L, recovery.recordedElapsedMs)
        assertEquals(5_400_000L, fixture.engine.uiState.value.sample.sessionElapsedMs)
        assertEquals(1.5 * hourlyRate, fixture.engine.uiState.value.sample.sessionAmount, 1e-9)

        assertEquals(OperationResult.Success, fixture.engine.resolveRecoveryAtSuggested())

        val stored = fixture.gateway.stored
        val ended = stored.sessions.single()
        assertNull(stored.activeSessionId)
        assertEquals(heartbeat, ended.endWallMs)
        assertEquals(5_400_000L, ended.segments.sumOf { it.durationMs })
        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
        assertNull(fixture.engine.uiState.value.recovery)
    }

    @Test
    fun `恢复时改为现在，最后心跳到当前的时间计入会话`() = runBlocking {
        val startWall = wall(8, 9)
        val heartbeat = startWall + 5_400_000L
        val ledger = ledgerWithActiveSession(
            startWall = startWall,
            heartbeatWallMs = heartbeat,
        )
        val fixture = fixture(
            ledger = ledger,
            time = FakeTimeSource(heartbeat + 600_000L, elapsedBase),
        )
        fixture.engine.initialize()

        assertEquals(OperationResult.Success, fixture.engine.resolveRecoveryAtNow())

        val ended = fixture.gateway.stored.sessions.single()
        assertEquals(heartbeat + 600_000L, ended.endWallMs)
        assertEquals(1_800_000L + 600_000L, ended.segments.last().durationMs)
        assertEquals(6_000_000L, ended.segments.sumOf { it.durationMs })
        assertEquals(6.0 / 3.6 * hourlyRate, RateCalculator.sessionAmount(ended.segments), 1e-9)
    }

    @Test
    fun `最后心跳在未来时只允许改为现在或丢弃`() = runBlocking {
        val startWall = wall(8, 9)
        val ledger = ledgerWithActiveSession(
            startWall = startWall,
            heartbeatWallMs = startWall + 9_000_000L,
        )
        val fixture = fixture(
            ledger = ledger,
            time = FakeTimeSource(startWall + 6_000_000L, elapsedBase),
        )

        val init = fixture.engine.initialize()

        assertNotNull(init.recovery)
        assertNull(init.recovery?.suggestedEndWallMs)
        assertTrue(fixture.engine.resolveRecoveryAtSuggested() is OperationResult.Failed)

        assertEquals(OperationResult.Success, fixture.engine.resolveRecoveryAtNow())

        val ended = fixture.gateway.stored.sessions.single()
        assertEquals(startWall + 6_000_000L, ended.endWallMs)
        // 心跳异常时不把无法确认的时间段计入时长。
        assertEquals(5_400_000L, ended.segments.sumOf { it.durationMs })
    }

    @Test
    fun `最后心跳超过二十四小时视为异常`() = runBlocking {
        val startWall = wall(8, 9)
        val heartbeat = startWall + 5_400_000L
        val ledger = ledgerWithActiveSession(
            startWall = startWall,
            heartbeatWallMs = heartbeat,
        )
        val fixture = fixture(
            ledger = ledger,
            time = FakeTimeSource(heartbeat + 25L * 60L * 60L * 1000L, elapsedBase),
        )

        val init = fixture.engine.initialize()

        assertNotNull(init.recovery)
        assertNull(init.recovery?.suggestedEndWallMs)
    }

    @Test
    fun `丢弃恢复会话后账本不再包含该会话`() = runBlocking {
        val fixture = fixture(
            ledger = ledgerWithActiveSession(),
            time = FakeTimeSource(wall(8, 9) + 5_400_000L + 600_000L, elapsedBase),
        )
        fixture.engine.initialize()

        assertEquals(OperationResult.Success, fixture.engine.discardRecoveredSession())

        assertTrue(fixture.gateway.stored.sessions.isEmpty())
        assertNull(fixture.gateway.stored.activeSessionId)
        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
    }

    // ---------- 今日累计 ----------

    @Test
    fun `今日累计包含已完成会话的今日部分与本次会话`() = runBlocking {
        val done = WorkSession(
            id = "done-1",
            dayKey = "2026-12-08",
            startWallMs = wall(8, 8),
            endWallMs = wall(8, 9),
            segments = listOf(Segment(wall(8, 8), 3_600_000L, hourlyRate, 1.0)),
        )
        val ledger = defaultLedger().copy(sessions = listOf(done))
        val fixture = fixture(
            ledger = ledger,
            time = FakeTimeSource(wall(8, 11), elapsedBase),
        )
        fixture.engine.initialize()
        fixture.engine.start()
        fixture.time.advance(1_800_000L)

        val ui = fixture.engine.tick()

        assertEquals(3_600_000L + 1_800_000L, ui.sample.todayElapsedMs)
        assertEquals(hourlyRate + 0.5 * hourlyRate, ui.sample.todayAmount, 1e-9)
        assertEquals(0.5 * hourlyRate, ui.sample.sessionAmount, 1e-9)
    }

    // ---------- 设置校验与写入失败 ----------

    @Test
    fun `设置未通过校验时拒绝开始并给出 3_8 的提示`() = runBlocking {
        val fixture = fixture(ledger = SalaryDefaults.ledger)

        val result = fixture.engine.start()

        assertEquals(OperationResult.Failed("薪资金额必须大于 0"), result)
        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
        assertEquals("薪资金额必须大于 0", fixture.engine.uiState.value.settingsError)
        assertTrue(fixture.gateway.savedSnapshots.isEmpty())
    }

    @Test
    fun `暂停落盘失败时保持计时态且时继续累计`() = runBlocking {
        val fixture = fixture()
        fixture.engine.start()
        fixture.time.advance(3_600_000L)
        fixture.gateway.failSaves = true

        assertTrue(fixture.engine.pause() is OperationResult.Failed)
        assertEquals(TimerState.RUNNING, fixture.engine.uiState.value.timerState)

        fixture.time.advance(3_600_000L)
        assertEquals(7_200_000L, fixture.engine.tick().sample.sessionElapsedMs)

        fixture.gateway.failSaves = false
        assertEquals(OperationResult.Success, fixture.engine.pause())
        assertEquals(
            7_200_000L,
            fixture.gateway.stored.sessions.single().segments.single().durationMs,
        )
    }

    @Test
    fun `账本里有未结束会话时拒绝直接开始`() = runBlocking {
        val fixture = fixture(
            ledger = ledgerWithActiveSession(),
            time = FakeTimeSource(wall(8, 9) + 6_000_000L, elapsedBase),
        )

        val result = fixture.engine.start()

        assertEquals(
            OperationResult.Failed("账本里存在未结束的会话，请先重新载入并处理恢复"),
            result,
        )
        assertEquals(TimerState.IDLE, fixture.engine.uiState.value.timerState)
        assertEquals("active-1", fixture.gateway.stored.activeSessionId)
    }

    @Test
    fun `引擎写账本时保留仓储里的最新设置`() = runBlocking {
        val fixture = fixture()
        fixture.engine.initialize()
        // 模拟设置页通过仓储保存了新设置，只改 settings 字段。
        val updated = settings.copy(amount = 20000.0)
        fixture.gateway.stored = fixture.gateway.stored.copy(settings = updated)

        fixture.engine.start()
        fixture.time.advance(600_000L)
        fixture.engine.pause()

        val stored = fixture.gateway.stored
        assertEquals(updated, stored.settings)
        val expectedRate = 20000.0 / (19.75 * 8.0)
        assertEquals(expectedRate, stored.sessions.single().segments.single().hourlyRate, 1e-9)
    }

    // ---------- M4 注入点 ----------

    @Test
    fun `前台服务回调在开始暂停继续结束时各触发一次`() = runBlocking {
        val fixture = fixture()
        val recorder = HooksRecorder()
        fixture.engine.bindForegroundService(recorder)

        fixture.engine.start()
        fixture.time.advance(600_000L)
        fixture.engine.pause()
        fixture.engine.resume()
        fixture.engine.stop()

        assertEquals(
            listOf("started", "paused", "resumed", "stopped"),
            recorder.calls,
        )
    }

    // ---------- 每日工时跟随排期（2026-12-19 主人裁决，计划书第 16 节） ----------

    /** 已启用的排期，工作日 09:00-13:00，共 4 小时；周末沿用工作日。 */
    private fun fourHourSchedule(): WorkSchedule = WorkSchedule(
        windows = listOf(ScheduleWindow(540, 780, 1.0)),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    @Test
    fun `排期启用后新分段的时薪快照按当日窗口折算`() = runBlocking {
        // 夹具的采样时刻是 2026-12-08 09:00，周二，走工作日那套，W = 4。
        val fixture = fixture(ledger = defaultLedger().copy(schedule = fourHourSchedule()))

        assertEquals(OperationResult.Success, fixture.engine.start())

        val segment = fixture.gateway.stored.sessions.single().segments.single()
        // D ÷ W = 10000 ÷ 19.75 ÷ 4，不再是按账本工时 8 折算的 hourlyRate。
        assertEquals((10000.0 / 19.75) / 4.0, segment.hourlyRate, 1e-12)
        assertEquals(4.0, fixture.engine.uiState.value.dailyHours, 0.0)
        assertEquals(10000.0 / 19.75, fixture.engine.uiState.value.dailyTargetAmount, 1e-9)
    }

    @Test
    fun `排期未启用时时薪快照与每日目标沿用账本工时`() = runBlocking {
        val fixture = fixture()

        assertEquals(OperationResult.Success, fixture.engine.start())

        assertEquals(hourlyRate, fixture.gateway.stored.sessions.single().segments.single().hourlyRate, 1e-9)
        assertEquals(8.0, fixture.engine.uiState.value.dailyHours, 0.0)
        assertEquals(10000.0 / 19.75, fixture.engine.uiState.value.dailyTargetAmount, 1e-9)
    }

    private class Fixture(
        val engine: SessionEngine,
        val gateway: FakeGateway,
        val time: FakeTimeSource,
    )

    private class FakeTimeSource(
        @Volatile var wallMs: Long,
        @Volatile var elapsedMs: Long,
    ) : TimeSource {
        override fun read(): ClockReading = ClockReading(wallMs, elapsedMs)

        fun advance(deltaMs: Long) {
            wallMs += deltaMs
            elapsedMs += deltaMs
        }
    }

    private class FakeGateway(
        @Volatile var stored: Ledger,
        @Volatile var loadWarnings: List<String> = emptyList(),
    ) : LedgerGateway {

        @Volatile
        var failSaves: Boolean = false

        var onSave: ((Ledger) -> Unit)? = null

        val savedSnapshots = mutableListOf<Ledger>()

        override suspend fun loadLedger(): LedgerLoad =
            LedgerLoad(stored, LedgerSource.PRIMARY, warnings = loadWarnings)

        override suspend fun saveLedger(ledger: Ledger): SaveOutcome {
            if (failSaves) {
                return SaveOutcome(false, "磁盘写入失败")
            }
            stored = ledger
            savedSnapshots += ledger
            onSave?.invoke(ledger)
            return SaveOutcome(true)
        }
    }

    private class HooksRecorder : SessionEngine.ForegroundServiceHooks {
        val calls = mutableListOf<String>()

        override fun onTimingStarted() {
            calls += "started"
        }

        override fun onTimingPaused() {
            calls += "paused"
        }

        override fun onTimingResumed() {
            calls += "resumed"
        }

        override fun onTimingStopped() {
            calls += "stopped"
        }
    }
}
