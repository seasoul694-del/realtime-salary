package com.realtimesalary.verify.v4

import com.realtimesalary.ui.setup.SetupDraft
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.4 独立验收专项 1、专项 9 的源码级核对，以及界面接线检查。
 *
 * 本机没有 Compose UI 测试框架与真机，界面观感与实际重组不在纯 JVM 可验证范围内；
 * 这里只核对源码中的入口顺序、接线、保存恢复与文案，行为部分由其他验收用例覆盖。
 */
class V4UiSourceVerifyTest {

    private val homeScreen = V4Sources.kotlin("com/realtimesalary/ui/home/HomeScreen.kt")
    private val scheduleHomeScreen = V4Sources.kotlin("com/realtimesalary/ui/home/ScheduleHomeScreen.kt")
    private val settingsScreen = V4Sources.kotlin("com/realtimesalary/ui/settings/SettingsScreen.kt")
    private val setupScreen = V4Sources.kotlin("com/realtimesalary/ui/setup/SetupScreen.kt")
    private val setupDraft = V4Sources.kotlin("com/realtimesalary/ui/setup/SetupDraft.kt")
    private val scheduleScreen = V4Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleScreen.kt")
    private val scheduleDraft = V4Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleDraft.kt")
    private val statsScreen = V4Sources.kotlin("com/realtimesalary/ui/stats/StatsScreen.kt")
    private val clearDaysScreen = V4Sources.kotlin("com/realtimesalary/ui/settings/ClearDaysScreen.kt")
    private val appState = V4Sources.kotlin("com/realtimesalary/ui/AppState.kt")
    private val realTimeApp = V4Sources.kotlin("com/realtimesalary/ui/RealTimeSalaryApp.kt")
    private val engineSource = V4Sources.kotlin("com/realtimesalary/domain/SessionEngine.kt")
    private val recoveryHost = V4Sources.kotlin("com/realtimesalary/ui/recovery/RecoveryHost.kt")
    private val notification = V4Sources.kotlin("com/realtimesalary/service/NotificationContent.kt")
    private val scheduleCalc = V4Sources.kotlin("com/realtimesalary/domain/ScheduleCalculator.kt")
    private val earningsService = V4Sources.kotlin("com/realtimesalary/service/EarningsService.kt")
    private val foregroundHooks = V4Sources.kotlin("com/realtimesalary/service/ForegroundHooks.kt")

    // ---------- 专项 1：入口与页面调整 ----------

    @Test
    fun `首页两个页面去掉薪资模式胶囊 顶部只保留日期与星期`() {
        val chips = V4Sources.kotlin("com/realtimesalary/ui/components/Chips.kt")
        assertFalse("Chips.kt 不应再有 ModeChip 组件", chips.contains("fun ModeChip"))
        assertFalse(homeScreen.contains("ModeChip"))
        assertFalse(scheduleHomeScreen.contains("ModeChip"))
        assertTrue(homeScreen.contains("private fun TopInfoRow(structure: HomeStructure)"))
        assertTrue(scheduleHomeScreen.contains("private fun TopInfoRow(structure: HomeStructure)"))
        assertTrue(homeScreen.contains("HomeFormat.dateLabel(structure.today)"))
        assertTrue(scheduleHomeScreen.contains("HomeFormat.dateLabel(structure.today)"))
        assertFalse("首页顶部不再有 Spacer(weight(1f)) 放胶囊", homeScreen.indexOf("TopInfoRow").let { idx ->
            homeScreen.substring(idx, minOf(homeScreen.length, idx + 500)).contains("ModeChip")
        })
    }

    @Test
    fun `薪资未通过校验时两个首页保留引导按钮`() {
        assertTrue(homeScreen.contains("\"设置薪资\""))
        assertTrue(scheduleHomeScreen.contains("\"去薪资设置\""))
        assertTrue(scheduleHomeScreen.contains("\"去排期设置\""))
    }

    @Test
    fun `设置页八项自上而下顺序正确 清除全部数据说明如实写明`() {
        val markers = listOf(
            "Text(text = \"小数位\"",
            "title = \"保持屏幕常亮\"",
            "title = \"后台通知\"",
            "title = \"薪资设置\"",
            "title = \"排期设置\"",
            "title = \"数据导出\"",
            "title = \"清除指定日期数据\"",
            "title = \"清除全部数据\"",
            "title = \"开发者自检\"",
        )
        val positions = markers.map { marker ->
            val idx = settingsScreen.indexOf(marker)
            assertTrue("设置页缺少入口：$marker", idx >= 0)
            idx
        }
        for (i in 0 until positions.size - 1) {
            assertTrue(
                "「${markers[i]}」应排在「${markers[i + 1]}」之前",
                positions[i] < positions[i + 1],
            )
        }
        assertTrue(settingsScreen.contains("排期日记录"))
        assertTrue(settingsScreen.contains("删除排期配置"))
        assertTrue(settingsScreen.contains("并把薪资设置重置为默认值"))
        assertTrue(realTimeApp.contains("onOpenSetup = { showSetup = true }"))
        assertTrue(realTimeApp.contains("onOpenClearDays = { showClearDays = true }"))
        assertTrue(realTimeApp.contains("showClearDays -> ClearDaysScreen"))
        assertTrue(realTimeApp.contains("onOpenScheduleSetup = { showScheduleSetup = true }"))
    }

    @Test
    fun `薪资设置页没有每日工时与当月假期天数编辑入口`() {
        assertFalse(setupScreen.contains("stepHours"))
        assertFalse(setupScreen.contains("Holiday"))
        assertFalse(setupScreen.contains("Text(text = \"每日工时\""))
        assertFalse(setupScreen.contains("Text(text = \"当月假期天数\""))
        assertFalse(setupDraft.contains("fun stepHours"))
        assertFalse(setupDraft.contains("fun stepHoliday"))
        assertFalse(setupDraft.contains("fun stepHours"))
        assertFalse(setupDraft.contains("val holidayDays"))
        assertTrue("保存时假期天数固定写 0", setupDraft.contains("holidayDays = 0"))
        assertTrue(SetupDraft::class.java.methods.none { it.name == "getHolidayDays" })
        assertTrue(SetupDraft::class.java.methods.none { it.name == "stepHours" })
        assertTrue(SetupDraft::class.java.methods.none { it.name == "stepHoliday" })
        assertTrue(SetupDraft::class.java.methods.none { it.name == "getHolidayVisible" })
        // 页面用跟随排期后的当日工时做预览，而不是编辑工时。
        assertTrue(setupScreen.contains("RateCalculator.effectiveDailyHours"))
        assertTrue(setupScreen.contains("current.preview(hours)"))
        assertTrue(setupScreen.contains("SetupDraft.toSaved"))
        assertTrue(setupScreen.contains("SetupDraft.fromSaved"))
        assertTrue(setupScreen.contains("rememberSaveable(stateSaver = SetupDraftSaver)"))
    }

    // ---------- 专项 9 与接线：每日工时、显示口径、外部写锁 ----------

    @Test
    fun `实时页与通知与薪资预览都走当日生效工时折算`() {
        assertTrue(homeScreen.contains("RateCalculator.effectiveDailyHours"))
        assertTrue(homeScreen.contains("RateCalculator.validateForDate"))
        assertTrue(homeScreen.contains("scheduleTodayElapsedMs"))
        assertTrue(homeScreen.contains("scheduleTodayAmount"))
        assertTrue(homeScreen.contains("排期今日已记"))
        assertTrue(notification.contains("RateCalculator.validateForDate"))
        assertTrue(scheduleHomeScreen.contains("settledUntilWallMs"))
        assertTrue(scheduleHomeScreen.contains("settledAmount"))
        assertTrue(scheduleHomeScreen.contains("含已结算"))
        assertTrue(scheduleCalc.contains("RateCalculator.computeRates(settings.copy(dailyHours = windowHours)).dailyWage"))
        assertTrue("引擎的四处新分段与状态刷新都走 validateForDate", V4Sources.count(engineSource, "validateForDate") >= 5)
    }

    @Test
    fun `工程内所有外部写账本入口都经过引擎写锁`() {
        assertTrue(appState.contains("suspend fun saveHomeMode(mode: HomeMode): SaveOutcome = writeLedger"))
        assertTrue(appState.contains("suspend fun saveSettings(settings: SalarySettings): SaveOutcome = writeLedger"))
        assertTrue(appState.contains("ScheduleMaterializer.saveSettingsAndSettle"))
        assertTrue(scheduleScreen.contains("app.writeLedger { actions.save(current) }"))
        assertTrue(appState.contains("suspend fun clearDays(days: Set<LocalDate>): DayClearOutcome = controller.clearDays(days)"))
        assertTrue(appState.contains("controller.settleScheduleDays()"))
        assertTrue(realTimeApp.contains("LaunchedEffect(structureDayKey)"))
        assertTrue(realTimeApp.contains("app.settleScheduleDays()"))
        val latestStart = engineSource.indexOf("private suspend fun latestLedger(): Ledger")
        assertTrue(latestStart >= 0)
        val latestBlock = engineSource.substring(latestStart, latestStart + 1200)
        assertTrue(latestBlock.contains("gateway.loadLedger()"))
        assertTrue("以存储账本为底，只把进行中会话覆盖回去", latestBlock.contains("load.ledger.copy(sessions = sessions)"))
        assertTrue(engineSource.contains("load.ledger.sessions"))
    }

    @Test
    fun `引擎写盘以存储最新账本为底 保留外部改的首页模式 排期配置与日记录`() = runBlocking {
        val dec1 = v4Day(2026, 12, 1)
        val dec8 = v4Day(2026, 12, 8)
        val schedule = v4Schedule(listOf(v4Win(9, 12)), enabled = true, enabledFrom = dec1)
        val rig = v4Rig(v4Ledger(), v4Wall(dec8, 9))
        rig.engine.initialize()
        assertEquals(com.realtimesalary.domain.OperationResult.Success, rig.engine.start())
        rig.clock.advance(30_000L)

        val externalRecord = v4DayRecord(dec8, listOf(v4Segment(v4Wall(dec8, 8), V4_HOUR_MS, 50.0, 1.0)))
        rig.gateway.stored = rig.gateway.stored.copy(
            homeMode = com.realtimesalary.data.HomeMode.SCHEDULE,
            schedule = schedule,
            scheduleDays = listOf(externalRecord),
        )
        assertEquals(com.realtimesalary.domain.OperationResult.Success, rig.engine.writeHeartbeat())

        assertEquals(com.realtimesalary.data.HomeMode.SCHEDULE, rig.gateway.stored.homeMode)
        assertEquals(schedule, rig.gateway.stored.schedule)
        assertEquals(listOf(externalRecord), rig.gateway.stored.scheduleDays)
        assertNotNull(rig.gateway.stored.activeSessionId)
        assertEquals("v4-session-1", rig.gateway.stored.activeSessionId)
    }

    // ---------- 专项 9：审查后修复项的源码核对 ----------

    @Test
    fun `前台服务账本未载入时先初始化再判定模式`() {
        val start = earningsService.indexOf("private fun refreshNow()")
        val end = earningsService.indexOf("private fun refreshSchedule(")
        assertTrue(start >= 0 && end > start)
        val block = earningsService.substring(start, end)
        val nullCheck = block.indexOf("if (ledger == null)")
        val initCall = block.indexOf("controller.initialize()")
        val decision = block.indexOf("NotificationContent.shouldRunScheduleService")
        assertTrue("refreshNow 含账本为空的初始化分支", nullCheck >= 0 && initCall > nullCheck)
        assertTrue("初始化必须发生在模式判定之前", initCall < decision)
        val scheduleStart = earningsService.indexOf("private fun refreshSchedule(")
        val scheduleBlock = earningsService.substring(scheduleStart, scheduleStart + 900)
        assertTrue(scheduleBlock.contains("settleScheduleIfDayChanged(ledger, nowWallMs)"))
        assertTrue(earningsService.contains("controller.settleScheduleDays()"))
    }

    @Test
    fun `后台通知开关对运行中服务生效`() {
        val start = foregroundHooks.indexOf("private fun reconcileScheduleService()")
        val end = foregroundHooks.indexOf("fun onScheduleModeEntered()")
        assertTrue(start >= 0 && end > start)
        val block = foregroundHooks.substring(start, end)
        assertTrue(block.contains("backgroundNotification == false"))
        assertTrue(block.contains("EarningsService.ACTION_SERVICE_STOP"))
        assertTrue("计时中才打开开关时补启动", block.contains("TimerState.IDLE"))
        assertTrue(block.contains("startForegroundService(context)"))
    }

    @Test
    fun `首页提示区计时只跟 visibleText 走 不放在 notice 效果里`() {
        val start = homeScreen.indexOf("private fun HintArea(")
        val end = homeScreen.indexOf("private data class HomeRates")
        assertTrue(start >= 0 && end > start)
        val block = homeScreen.substring(start, end)
        val noticeIdx = block.indexOf("LaunchedEffect(structure.notice)")
        val localIdx = block.indexOf("LaunchedEffect(localHint)")
        val visibleIdx = block.indexOf("LaunchedEffect(visibleText)")
        assertTrue(noticeIdx >= 0 && localIdx > noticeIdx && visibleIdx > localIdx)
        val noticeBlock = block.substring(noticeIdx, localIdx)
        val localBlock = block.substring(localIdx, visibleIdx)
        val visibleBlock = block.substring(visibleIdx)
        assertFalse("notice 效果里不得有 2 秒计时", noticeBlock.contains("delay("))
        assertFalse("localHint 效果里不得有 2 秒计时", localBlock.contains("delay("))
        assertTrue(noticeBlock.contains("app.consumeNotice()"))
        assertTrue(visibleBlock.contains("delay(2_000L)"))
        assertTrue(visibleBlock.contains("visibleText = null"))
    }

    @Test
    fun `统计页今天跟随引擎采样日 墙钟带 collectAsState`() {
        assertTrue(statsScreen.contains("val wallClock: State<Long> = app.wallClock.collectAsState()"))
        assertTrue(statsScreen.contains("collectAsState(initial = app.structure.value.dayKey)"))
        assertTrue(statsScreen.contains("val today = remember(dayKey) { app.structure.value.today }"))
        assertTrue(scheduleHomeScreen.contains("val wallClock: State<Long> = app.wallClock.collectAsState()"))
    }

    @Test
    fun `排期设置页去掉今日作废入口 草稿与日期类型可保存恢复`() {
        assertFalse(scheduleScreen.contains("confirmVoid"))
        assertFalse(scheduleScreen.contains("schedule_void_"))
        assertFalse(scheduleScreen.contains("actions.voidToday"))
        val strings = V4Sources.res("values/strings_schedule.xml")
        assertFalse(strings.contains("schedule_void_"))
        assertTrue(scheduleScreen.contains("rememberSaveable(stateSaver = ScheduleDraftSaver)"))
        assertTrue(scheduleScreen.contains("ScheduleDraft.toSaved"))
        assertTrue(scheduleScreen.contains("ScheduleDraft.fromSaved"))
        assertTrue(scheduleScreen.contains("var editingWeekend by rememberSaveable"))
        assertTrue(scheduleDraft.contains("fun toSaved(draft: ScheduleDraft)"))
        assertTrue(scheduleDraft.contains("fun fromSaved(values: List<String>): ScheduleDraft?"))
    }

    @Test
    fun `清除指定日期页二次确认与终止并清除警告接线`() {
        assertTrue(clearDaysScreen.contains("ClearDaysFormat.needsStopWarning"))
        assertTrue(clearDaysScreen.contains("\"今日数据仍在记录\""))
        assertTrue(clearDaysScreen.contains("\"终止并清除\""))
        assertTrue(clearDaysScreen.contains("\"知道了\""))
        assertTrue(clearDaysScreen.contains("ClearDaysFormat.confirmMessage"))
        assertTrue(clearDaysScreen.contains("System.currentTimeMillis()"))
        assertTrue(clearDaysScreen.contains("ConfirmDialog"))
        val runStart = clearDaysScreen.indexOf("fun runClear(stopFirst: Boolean)")
        val runEnd = clearDaysScreen.indexOf("fun requestClear()")
        val runBlock = clearDaysScreen.substring(runStart, runEnd)
        val stopIdx = runBlock.indexOf("app.stop()")
        val clearIdx = runBlock.indexOf("app.clearDays")
        assertTrue("终止并清除先结束计时再清除", stopIdx >= 0 && clearIdx > stopIdx)
        val warningStart = clearDaysScreen.indexOf("if (showWarning) {")
        assertTrue(warningStart >= 0)
        val warningBlock = clearDaysScreen.substring(warningStart, warningStart + 300)
        assertTrue(warningBlock.contains("runClear(stopFirst = true)"))
        assertTrue(clearDaysScreen.contains("runClear(stopFirst = false)"))
        assertTrue(clearDaysScreen.contains("showWarning = true"))
    }

    @Test
    fun `恢复对话框接上暂停态的两项新动作`() {
        assertTrue(recoveryHost.contains("RecoveryOption.RESUME -> controller.resumeRecoveredPausedSession()"))
        assertTrue(recoveryHost.contains("RecoveryOption.END_PAUSED -> controller.endRecoveredPausedSession()"))
        assertTrue(recoveryHost.contains("option == RecoveryOption.RESUME"))
        assertTrue(recoveryHost.contains("option == RecoveryOption.END_PAUSED"))
        assertTrue(recoveryHost.contains("RecoveryPlanner.decide(recovery)"))
    }

    @Test
    fun `首页切换锁定读取今天是否已清除`() {
        assertTrue(realTimeApp.contains("todayVoided = ScheduleHomeFormat.isVoided("))
        assertTrue(realTimeApp.contains("records = ledger?.scheduleDays ?: emptyList()"))
        val clickStart = realTimeApp.indexOf("fun onHomeTabClick()")
        val clickBlock = realTimeApp.substring(clickStart, clickStart + 1600)
        assertTrue(clickBlock.contains("ScheduleLock.decide("))
        assertTrue(clickBlock.contains("todayVoided"))
        assertTrue("先写盘成功才切页", clickBlock.contains("app.saveHomeMode(target)"))
    }

    @Test
    fun `设置页保存薪资与排期分别经写锁调用结算入口`() {
        assertTrue(appState.contains("ScheduleMaterializer.saveSettingsAndSettle("))
        assertTrue(appState.contains("gateway = repository"))
        assertTrue(appState.contains("nowWallMs = System.currentTimeMillis()"))
        assertTrue(appState.contains("private val scope"))
        assertTrue(scheduleDraft.contains("settleToday("))
    }
}
