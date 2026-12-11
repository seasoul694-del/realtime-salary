package com.realtimesalary.ui.home

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 排期首页每秒跳动所依赖的快照跟踪，验证 t12 修复的那处缺陷。
 *
 * 缺陷形态：`ui/home/ScheduleHomeScreen.kt` 的 `rememberScheduleTick` 原先写
 * `val wallClock = app.wallClock`，而 `AppState.wallClock` 的类型是 `StateFlow<Long>`。
 * `derivedStateOf` 的 lambda 里读 `StateFlow.value` 是普通 getter 读取，快照系统观察不到，
 * 派生状态算一次之后永不失效，主金额、计时器与进度条因此不会每秒跳动。
 *
 * 修复形态：改成 `val wallClock: State<Long> = app.wallClock.collectAsState()`，读的是 Compose
 * 的 `State`，快照系统跟踪它。两个形态的差异在下面四例里逐条固定：前两例证明跟踪与不跟踪的
 * 行为差异，后两例证明同一个派生态在墙钟变化后给出的当日金额确实变了。
 */
class ScheduleTickSnapshotTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 与设计文档 2.3、6.1、6.4 的样例同一日。 */
    private val today: LocalDate = LocalDate.of(2026, 12, 11)

    /** 设计文档 2.3 的基准设定：M = 10000、p = 21.75、x = 2、h = 8。 */
    private val settings: SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    /** 设计文档 2.3 的基准排期：09:00-12:00 倍率 1.0 与 13:00-18:00 倍率 1.5，W = 8 小时。 */
    private val schedule: WorkSchedule = WorkSchedule(
        windows = listOf(
            ScheduleWindow(540, 720, 1.0),
            ScheduleWindow(780, 1080, 1.5),
        ),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private val hourlyRate: Double = ScheduleCalculator.rates(settings, schedule).hourlyRate

    private fun atMs(hour: Int, minute: Int): Long =
        LocalDateTime.of(2026, 12, 11, hour, minute).atZone(zone).toInstant().toEpochMilli()

    /** 修复前的形态：派生状态读 StateFlow，墙钟变化后仍是旧值。 */
    @Test
    fun `直接读 StateFlow 的派生状态不会随墙钟失效`() {
        val wallClockFlow = MutableStateFlow(atMs(9, 30))
        val derived = derivedStateOf { wallClockFlow.value }

        assertEquals(atMs(9, 30), derived.value)
        wallClockFlow.value = atMs(10, 30)
        assertEquals(
            "StateFlow.value 不是快照状态，派生状态算一次后不会失效，这正是 t12 修复的缺陷",
            atMs(9, 30),
            derived.value,
        )
    }

    /** 修复后的形态：派生状态读 State，墙钟变化后立即给出新值。 */
    @Test
    fun `读 State 的派生状态随墙钟失效`() {
        val wallClock = mutableStateOf(atMs(9, 30))
        val derived = derivedStateOf { wallClock.value }

        assertEquals(atMs(9, 30), derived.value)
        wallClock.value = atMs(10, 30)
        assertEquals(atMs(10, 30), derived.value)
    }

    /** 两个墙钟时刻的当日金额本身不同，缺的只是界面层对墙钟的跟踪。 */
    @Test
    fun `同一配置下两个墙钟时刻的当日金额不同`() {
        val nineThirty = amountAt(atMs(9, 30))
        val tenThirty = amountAt(atMs(10, 30))

        assertEquals(31.645569620253166, nineThirty, 1e-9)
        assertEquals(94.9367088607595, tenThirty, 1e-9)
        assertNotEquals(nineThirty, tenThirty, 0.0)
    }

    /** 与 rememberScheduleTick 的 billing 同一写法，换成两个时刻后金额跟着变。 */
    @Test
    fun `派生状态在同一份配置下随墙钟给出两个不同的当日金额`() {
        val wallClock = mutableStateOf(atMs(9, 30))
        val billing = derivedStateOf {
            ScheduleHomeFormat.dayBilling(
                nowWallMs = wallClock.value,
                schedule = schedule,
                hourlyRate = hourlyRate,
                today = today,
                voided = false,
                includePreviousDayTail = true,
                zoneId = zone,
            )
        }

        assertEquals(31.645569620253166, billing.value.amount, 1e-9)
        wallClock.value = atMs(10, 30)
        assertEquals(94.9367088607595, billing.value.amount, 1e-9)
    }

    private fun amountAt(nowWallMs: Long): Double = ScheduleHomeFormat.dayBilling(
        nowWallMs = nowWallMs,
        schedule = schedule,
        hourlyRate = hourlyRate,
        today = today,
        voided = false,
        includePreviousDayTail = true,
        zoneId = zone,
    ).amount
}
