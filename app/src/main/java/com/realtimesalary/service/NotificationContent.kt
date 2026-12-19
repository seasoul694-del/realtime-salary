package com.realtimesalary.service

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.ScheduleWindow
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.EarningUiState
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.TimerState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * 通知文案里的数值部分，对应计划书 5.3 的标题与正文。
 *
 * 本类只做格式化，不持有 Android 对象、不读系统状态，因此可以在 JVM 单元测试里直接覆盖
 * 5.3 的数值口径：金额按 3.6 的显示小数位 d 输出、计时器 HH:MM:SS、倍率一位小数。
 * 标题与正文的文案模板放在 `res/values/strings.xml`，由 [EarningsService] 用 `getString` 组装。
 *
 * 时薪与小数位的取值顺序（队长 2026-12-08 补充口径第 2 条）：
 * 1. 优先用调用方传入的仓储当前设置 [SalarySettings] 重新折算，
 *    因为引擎缓存的设置在设置页保存后可能滞后到下一次写账本；
 * 2. 仓储设置缺失或未通过 3.8 校验时，退回引擎状态 [EarningUiState.hourlyRate] 与
 *    [EarningUiState.decimals]。
 *
 * @property todayAmountText 今日累计金额，带货币符号，按 d 位小数输出。
 * @property clockText 本次计时，格式 HH:MM:SS，小时位不封顶。
 * @property hourlyText 标准时薪，带货币符号，按 d 位小数输出。
 * @property multiplierText 当前倍率，保留一位小数，例如 1.5。
 * @property paused 是否处于暂停状态，true 时通知标题改为「已暂停」。
 */
data class NotificationFields(
    val todayAmountText: String,
    val clockText: String,
    val hourlyText: String,
    val multiplierText: String,
    val paused: Boolean,
)

/**
 * 排期模式通知的数值部分，对应设计文档 12.2 的两行表与排期计划书 7 节表第 4、5 行。
 *
 * 与实时模式的 [NotificationFields] 分开成两个类型，因为两者的正文成分不同：实时模式的正文是
 * 「本次时长、时薪、倍率」，排期模式的正文是「当前段、今日已计、排期时薪」，没有「本次」这个量。
 * 正文不出现折合金额，因此 [elapsedText] 不与 [todayAmountText] 做任何除法校验，依据设计文档 12.2 第 955 行。
 *
 * @property todayAmountText 今日已赚金额，带货币符号，按 d 位小数输出，对应标题。
 * @property state 当前时刻的页面状态，四态取自 [ScheduleCalculator.position]，本类不另立一套判定。
 * @property windowIndex 段号，1 起。段内时为当前段，未上班或休息中时为下一段的段号，已下班时为 0。
 * @property segmentClockText 段内时为该段起止 `13:00–18:00`；未上班或休息中时为下一段的上班时刻
 *   `13:00`；已下班时为空串。三个文案的措辞由 `strings_schedule.xml` 与调用方决定。
 * @property elapsedText 今日已计，格式 HH:MM:SS。按当日全部窗口的已过时长求和，见设计文档 12.2。
 * @property hourlyText 排期时薪 H_eff，带货币符号，按 d 位小数输出。
 */
data class ScheduleNotificationFields(
    val todayAmountText: String,
    val state: ScheduleCalculator.State,
    val windowIndex: Int,
    val segmentClockText: String,
    val elapsedText: String,
    val hourlyText: String,
)

/**
 * 5.3 的通知刷新策略与通知数值口径。
 *
 * 刷新频率的四条口径见 [refreshIntervalMs]：前台与后台亮屏每秒一次，熄屏每 10 秒一次。
 * 通知被用户关闭时不刷新，由 [EarningsService] 停止刷新循环，计时本身继续，回前台补算。
 */
object NotificationContent {

    /** 5.3：应用在前台或后台亮屏时，通知每秒刷新一次。 */
    const val SCREEN_ON_INTERVAL_MS: Long = 1_000L

    /** 5.3：熄屏后每 10 秒刷新一次，降低唤醒频率。 */
    const val SCREEN_OFF_INTERVAL_MS: Long = 10_000L

    /** 5.3：按屏幕状态选择刷新间隔，屏幕亮着 1 秒，熄屏 10 秒。 */
    fun refreshIntervalMs(screenOn: Boolean): Long =
        if (screenOn) SCREEN_ON_INTERVAL_MS else SCREEN_OFF_INTERVAL_MS

    /**
     * 从引擎状态与仓储设置取通知要显示的数值，不修改引擎状态、不读写存储。
     *
     * @param settings 仓储里的当前设置，用于重新折算时薪与小数位；为 null 或校验未通过时
     *   退回引擎状态里的折算值。
     * @param schedule 仓储里的当前排期配置。2026-12-19 起实时页的每日工时跟随排期，
     *   折算走 [RateCalculator.validateForDate]，见计划书第 16 节。
     * @param date 折算使用的自然日，默认取设备本地今天。
     */
    fun fields(
        state: EarningUiState,
        settings: SalarySettings? = null,
        schedule: WorkSchedule = WorkSchedule(),
        date: LocalDate = LocalDate.now(),
    ): NotificationFields {
        val rates = settings?.let { candidate ->
            (RateCalculator.validateForDate(candidate, schedule, date) as? RateCalculator.SettingsValidation.Accepted)?.rates
        }
        val decimals = rates?.decimals ?: state.decimals
        val hourlyRate = rates?.hourlyRate ?: state.hourlyRate
        return NotificationFields(
            todayAmountText = "¥" + MoneyFormat.formatPlain(state.sample.todayAmount, decimals),
            clockText = clockText(state.sample.sessionElapsedMs),
            hourlyText = "¥" + MoneyFormat.formatPlain(hourlyRate, decimals),
            multiplierText = multiplierText(state.multiplier),
            paused = state.timerState == TimerState.PAUSED,
        )
    }

    // ---------- 排期模式（设计文档 12.1 至 12.3） ----------

    /**
     * 排期模式是否应当运行前台服务，对应设计文档 12.1 表第 2 行与排期计划书 7 节表第 2 行。
     *
     * 三个条件必须同时成立：`homeMode = SCHEDULE`、`schedule.enabled`、当日在启用日之后。
     * 启用日为空串表示用户尚未设置，按「不算非法值」处理为不限，依据设计文档 10.1 与
     * `data/Models.kt:134`。
     *
     * 本函数只回答「现在该不该跑」，不回答「跑起来之后什么条件下该停」，后者由
     * [scheduleServiceAction] 一次给出。跨日时今日仍在新的一天，三个条件照旧成立，因此服务不会在
     * 零点停掉，通知内容自动切换到次日统计，依据设计文档 12.1 与排期计划书 7 节表第 2 行。
     */
    fun shouldRunScheduleService(
        ledger: Ledger?,
        nowWallMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        if (ledger == null) return false
        if (ledger.homeMode != HomeMode.SCHEDULE) return false
        if (!ledger.schedule.enabled) return false
        // 2026-12-19：「后台通知」开关关闭时排期服务不运行，与实时模式同一口径。
        if (!ledger.settings.backgroundNotification) return false
        // 按当日取时间段（T5）：工作日取 windows，周末按 weekendEnabled 取周末套或沿用工作日套。
        // 周末启用但周末套为空表示周末不工作，当日没有生效窗口，服务不启动或按停止处理。
        val day = localDateOf(nowWallMs, zoneId)
        if (ScheduleRules.windowsFor(ledger.schedule, day).isEmpty()) return false
        val enabledFrom = parseDayKey(ledger.schedule.enabledFromDayKey) ?: return true
        return !day.isBefore(enabledFrom)
    }

    /** 排期前台服务在这一刻应当执行的动作，取值含义见 [scheduleServiceAction]。 */
    enum class ScheduleServiceAction { START, STOP, NONE }

    /**
     * 排期前台服务应当执行的动作：启动、停止或不动。
     *
     * 启动与停止的判定只写在这里，桥接层与服务都不另写一套，对应设计文档 12.1 表第 2、3 行与
     * 排期计划书 7 节表第 2、3 行。三条规则：
     * 1. 条件成立且服务未运行 → [ScheduleServiceAction.START]，覆盖「进入应用时启动」与
     *    「从实时切到排期时启动」两处触发；
     * 2. 条件不再成立、服务正在运行、且这次运行是排期模式拉起的 → [ScheduleServiceAction.STOP]，
     *    覆盖「从排期切回实时」与「排期被停用」。`startedForSchedule` 这一条不能省：实时会话运行
     *    期间 `homeMode` 同样是 `REALTIME`，只看 [shouldRunScheduleService] 会把实时会话的前台
     *    服务误停，破坏既有行为；
     * 3. 其余情形 → [ScheduleServiceAction.NONE]，其中「条件成立但服务已在运行」由服务自己的
     *    1 秒循环刷新通知，桥接层不重复启动，也不额外开循环。
     *
     * @param serviceRunning 前台服务此刻是否在运行，由 [ForegroundHooks] 的生命周期回调维护。
     * @param startedForSchedule 当前这次运行是否由排期模式拉起，实时模式拉起时为 false。
     */
    fun scheduleServiceAction(
        ledger: Ledger?,
        nowWallMs: Long,
        serviceRunning: Boolean,
        startedForSchedule: Boolean,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): ScheduleServiceAction {
        val shouldRun = shouldRunScheduleService(ledger, nowWallMs, zoneId)
        return when {
            shouldRun && !serviceRunning -> ScheduleServiceAction.START
            !shouldRun && serviceRunning && startedForSchedule -> ScheduleServiceAction.STOP
            else -> ScheduleServiceAction.NONE
        }
    }

    /**
     * 排期模式通知的数值，对应设计文档 12.2 的两行表。
     *
     * 四处口径固定，不得各写一套：
     * 1. 标题金额取当日金额的未取整值按 d 位小数输出，即设计文档 2.2 的 R-1。
     *    13:45 时为 261.0759493670886，输出 261.08。
     * 2. 今日已计取 [ScheduleCalculator.DayBilling.elapsedWindowSeconds]，即当日全部窗口的已过时长
     *    之和，13:45 时为 3 小时加 45 分钟共 13500 秒，输出 03:45:00。不取 8100 秒，
     *    那是早期文本把 3 小时 45 分误算成 2 小时 15 分的算术错误，已由 12.2 第 953 行修正。
     * 3. 正文不出现折合金额，因此今日已计不与标题金额做除法校验，依据 12.2 第 955 行。
     * 4. 今日作废后金额与今日已计都按 0 输出，与首页主金额一致，依据 9.2 表第 3 行与 12.2 第 946 行。
     *
     * @return 配置算不出时薪时返回 null，界面与服务据此不显示排期通知。
     */
    fun scheduleFields(
        ledger: Ledger,
        nowWallMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): ScheduleNotificationFields? {
        val settings = ledger.settings
        val schedule = ledger.schedule
        val day = localDateOf(nowWallMs, zoneId)
        // 时薪 H_eff 按当日生效那一套折算（T5）：工作日与周末的 W 不同，H_eff 也不同。
        val rates = ScheduleCalculator.ratesOrNull(settings, schedule, day) ?: return null
        val decimals = when (settings.decimals) {
            MoneyFormat.AUTO_DECIMALS -> rates.decimals
            in MoneyFormat.OVERRIDE_DECIMALS -> settings.decimals
            else -> rates.decimals
        }
        // 启用排期的第一日没有昨日窗口，不能凭空多计一段，口径与 ScheduleMaterializer 同名判据一致。
        val includeTail = includesPreviousDayTail(day, schedule.enabledFromDayKey)
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = nowWallMs,
            schedule = schedule,
            hourlyRate = rates.hourlyRate,
            zoneId = zoneId,
            includePreviousDayTail = includeTail,
        )
        // 今日作废后当日金额为 0 且不再累加，通知标题必须与首页主金额一致，
        // 依据设计文档 9.2 表第 3 行、9.4 表第 3 行与 12.2 第 946 行「数值口径与首页一致」。
        // 首页的同一判定在 ui/home/ScheduleHomeFormat.dayBilling，两处读的是同一条数据规则：
        // scheduleDays 中存在 dayKey 等于当日且 voided 为真的记录。
        val voided = isVoidedOn(ledger, day)
        // 当日已有结算记录时（保存过排期或薪资），金额 = 已结算部分锁定 + 结算边界之后的实时部分，
        // 与首页主金额、统计页今日行同一口径，见设计文档 4.5。
        val settledUntilWallMs = if (voided) null else ScheduleMaterializer.settledUntilWallMs(ledger.scheduleDays, day)
        val amount = if (voided) {
            0.0
        } else if (settledUntilWallMs == null) {
            billing.amount
        } else {
            val atBoundary = ScheduleCalculator.dayBilling(
                nowWallMs = settledUntilWallMs,
                schedule = schedule,
                hourlyRate = rates.hourlyRate,
                zoneId = zoneId,
                includePreviousDayTail = includeTail,
            )
            ScheduleCalculator.lockSettledPart(
                billing,
                atBoundary,
                ScheduleMaterializer.settledAmount(ledger.scheduleDays, day),
            ).amount
        }
        val elapsedSeconds = if (voided) 0L else billing.elapsedWindowSeconds
        val position = ScheduleCalculator.position(nowWallMs, schedule, zoneId)
        // 下一段与段号来自当日生效的那一套窗口；当前段直接取 position.hit.window，不另查表。
        val windows = ScheduleRules.windowsFor(schedule, day)
        val currentWindow = position.hit?.window
        val nextWindow = position.nextWindowIndex
            ?.let { index -> windows.getOrNull(index - 1) }

        val state = position.state
        val windowIndex = when (state) {
            ScheduleCalculator.State.IN_WINDOW -> position.windowIndex ?: 0
            ScheduleCalculator.State.NOT_STARTED,
            ScheduleCalculator.State.ON_BREAK,
            -> position.nextWindowIndex ?: 0

            ScheduleCalculator.State.FINISHED -> 0
        }
        val segmentClockText = when (state) {
            ScheduleCalculator.State.IN_WINDOW -> currentWindow?.let(::clockRangeText).orEmpty()
            ScheduleCalculator.State.NOT_STARTED,
            ScheduleCalculator.State.ON_BREAK,
            -> nextWindow?.let(::startClockText).orEmpty()

            ScheduleCalculator.State.FINISHED -> ""
        }
        return ScheduleNotificationFields(
            todayAmountText = "¥" + MoneyFormat.formatPlain(amount, decimals),
            state = state,
            windowIndex = windowIndex,
            segmentClockText = segmentClockText,
            elapsedText = clockText(elapsedSeconds * 1_000L),
            hourlyText = "¥" + MoneyFormat.formatPlain(rates.hourlyRate, decimals),
        )
    }

    /**
     * 一段窗口的起止文案 `13:00–18:00`，与设计文档 12.2 表第 2 行的样例逐字一致。
     *
     * 分隔符取 U+2013，与文档样例相同，不取 ASCII 连字符。`endMinute` 为 1440 时输出 `24:00`，
     * 跨午夜段的下班时刻输出次日时刻，例如 `22:00–02:00`，与排期设置页同一口径。
     */
    fun clockRangeText(window: ScheduleWindow): String =
        "${startClockText(window)}–${minuteText(window.endMinute)}"

    /** 一段的上班时刻文案 `09:00`。 */
    fun startClockText(window: ScheduleWindow): String = minuteText(window.startMinute)

    /** 自当日零点起的分钟数转 `HH:mm`，1440 输出 `24:00`。与 `ScheduleFormat.timeLabel` 同口径。 */
    fun minuteText(minute: Int): String {
        val clamped = minute.coerceIn(0, ScheduleRules.MINUTES_PER_DAY)
        return String.format(Locale.ROOT, "%02d:%02d", clamped / 60, clamped % 60)
    }

    /**
     * 计时器文本 HH:MM:SS，与 4.2 第 4 项首页计时器同一口径。
     *
     * 负数按 0 处理，避免时钟回拨在通知里出现负时长。
     */
    fun clockText(elapsedMs: Long): String {
        val totalSeconds = elapsedMs.coerceAtLeast(0L) / 1_000L
        val hours = totalSeconds / 3_600L
        val minutes = (totalSeconds % 3_600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /** 倍率文本，保留一位小数，与 3.4 的四个合法取值 1.0、1.5、2.0、3.0 一致。 */
    fun multiplierText(value: Double): String = String.format(Locale.CHINA, "%.1f", value)

    /** 墙钟毫秒换成本地日期，排期模式的时间轴一律取墙钟，见设计文档 3.1。 */
    private fun localDateOf(wallMs: Long, zoneId: ZoneId): LocalDate =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalDate()

    /** 解析 `yyyy-MM-dd`，空串与非法值都返回 null，交由调用方按「未设置」处理。 */
    private fun parseDayKey(dayKey: String): LocalDate? =
        if (dayKey.isBlank()) null else runCatching { LocalDate.parse(dayKey) }.getOrNull()

    /**
     * 该日的读数是否计入昨日跨午夜段溢出到本日凌晨的部分。
     *
     * 判据是「前一日不早于排期启用日」，与 `domain/ScheduleMaterializer.kt` 的同名判据一致：
     * 启用排期的第一日之前没有排期，计入就会在 00:00 至 02:00 之间凭空多出一段金额。
     */
    private fun includesPreviousDayTail(day: LocalDate, enabledFromDayKey: String): Boolean {
        val enabledFrom = parseDayKey(enabledFromDayKey) ?: return true
        return !day.minusDays(1).isBefore(enabledFrom)
    }

    /**
     * 该日是否已被「今日作废」。
     *
     * 数据规则只有一条：`scheduleDays` 中存在 `dayKey` 等于该日且 `voided` 为真的记录。
     * 与 `ui/home/ScheduleHomeFormat.isVoided` 读的是同一条记录、同一个标记，不新增账本字段，
     * 依据设计文档 9.2 表第 2 行与 8.4 的作废数据操作。
     */
    private fun isVoidedOn(ledger: Ledger, day: LocalDate): Boolean {
        val dayKey = day.toString()
        return ledger.scheduleDays.firstOrNull { it.dayKey == dayKey }?.voided == true
    }
}
