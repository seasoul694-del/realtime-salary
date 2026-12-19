package com.realtimesalary.ui.home

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleDayRecord
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.time.LocalDate
import java.util.Locale

/**
 * 排期首页的纯格式化与读数函数，不依赖 Android 与 Compose，可被 JVM 单元测试直接覆盖。
 *
 * 覆盖排期计划书 6.3 表第 2 至 9 项，取整口径逐条对应设计文档 6.1 表：
 * - 第 2 项主金额：今日已赚，按 R-1 对未取整金额直接显示，不先取整到分，理由见设计文档 2.4 末段。
 * - 第 3 项累计行：左侧当日窗口全额恒取 D，右侧排期时薪 H_eff。
 * - 第 4 项计时器：按 R-6 显示 HH:MM:SS，向下取整。
 * - 第 5 项进度：F-12 的已过窗口秒数 ÷ (W × 3600)，百分比按 R-5 向下取整。
 * - 第 7 项概览卡：当日窗口目标恒取 D，还差按 F-13 取 max(目标 − 今日已赚, 0)。
 * - 第 9 项今日各段：段金额按 R-1，段状态有「已结束 / 进行中 / 未开始」三种。
 *
 * 本文件不自行实现 D、H_eff、W 任何一个公式：全部取自 [ScheduleCalculator.ratesOrNull]，
 * 当日金额取自 [ScheduleCalculator.dayBilling]，两者都是 t3 已交付并被单测覆盖的入口。
 *
 * 当日窗口全额与当日窗口目标一律取 D，即 W × H_eff，与倍率无关，依据设计文档 2.8 与
 * F-11、F-13。含倍率满额只在排期设置页的预览卡里作参考值展示，本文件不出现该量。
 */
object ScheduleHomeFormat {

    /** 计时器与状态行的 HH:MM:SS，秒与分一律向下取整，与 R-6 的 `HomeFormat.clock` 同口径。 */
    fun clock(seconds: Long): String {
        val total = seconds.coerceAtLeast(0L)
        return String.format(Locale.ROOT, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60, total % 60)
    }

    /** 时长文案 H:MM，分钟向下取整，用于概览卡的「已工作」与进度条分母。 */
    fun hoursMinutes(totalMinutes: Int): String {
        val minutes = totalMinutes.coerceAtLeast(0)
        return "${minutes / 60}:${String.format(Locale.ROOT, "%02d", minutes % 60)}"
    }

    /** 金额文案，前缀货币符号，小数位为 d，走 R-1 的 HALF_UP。 */
    fun money(amount: Double, decimals: Int): String = "¥" + MoneyFormat.format(amount, decimals)

    /**
     * 金额显示小数位。
     *
     * 优先取 [ScheduleCalculator.Rates.decimals]，即 F-7 按 H_eff 自适应推出的值；
     * 用户在薪资设置页把小数位固定为 2、3、4 时以固定值为准，与实时页口径一致。
     */
    fun displayDecimals(rates: ScheduleCalculator.Rates, settings: SalarySettings): Int = when {
        settings.decimals == MoneyFormat.AUTO_DECIMALS -> rates.decimals
        settings.decimals in MoneyFormat.OVERRIDE_DECIMALS -> settings.decimals
        else -> rates.decimals
    }

    /**
     * 第 2 项主金额：今日已赚，按 R-1 对未取整金额直接显示。
     *
     * 不得先按 R-2 取整到分再显示，否则 W 为 24 小时时会退化成每 1.7 秒跳一格，
     * 违反定稿第 1 条的每秒跳动，依据设计文档 2.4 末段。
     *
     * @param showCurrentWindow 长按切换后的显示优先级，true 表示显示当前段金额，
     *   false 表示显示今日累计。与实时页「本次已赚 / 今日累计」的切换同一套交互。
     */
    fun mainAmountText(
        billing: ScheduleCalculator.DayBilling,
        showCurrentWindow: Boolean,
        decimals: Int,
    ): String {
        val amount = if (showCurrentWindow) currentWindowAmount(billing) else billing.amount
        return MoneyFormat.format(amount, decimals)
    }

    /** 第 2 项的说明文字，随长按切换变化。 */
    fun mainAmountLabel(showCurrentWindow: Boolean): String =
        if (showCurrentWindow) "当前段已赚" else "今日已赚"

    /** 当前段金额，取当日计费结果里正在进行的那一段，没有进行中的段时为 0。 */
    fun currentWindowAmount(billing: ScheduleCalculator.DayBilling): Double =
        billing.slices.firstOrNull { !it.isDone && !it.isPending }?.amount ?: 0.0

    /**
     * 第 3 项累计行左侧：当日窗口全额，恒取 D，与倍率无关。
     *
     * 依据设计文档 2.8 与 F-11：当日窗口全额等于 W × H_eff，等于日工资 D。
     * 不得取含倍率满额，主人 2026-12-11 已裁定，见排期计划书 9 节末段。
     */
    fun windowFullAmount(rates: ScheduleCalculator.Rates): Double = rates.fullAmount

    /** 第 7 项当日窗口目标，与 [windowFullAmount] 同值，都是 D。 */
    fun windowTargetAmount(rates: ScheduleCalculator.Rates): Double = rates.fullAmount

    /**
     * 第 7 项「还差」，按 F-13 取 max(当日窗口目标 − 今日已赚, 0)，下限 0。
     *
     * 目标取 D 不取含倍率满额，理由见设计文档 2.8：含倍率满额会随倍率变化，
     * 用它作目标会让「还差」的参照值跟着倍率跳，不是用户视角的日目标。
     */
    fun remainingAmount(rates: ScheduleCalculator.Rates, todayAmount: Double): Double =
        (windowTargetAmount(rates) - todayAmount).coerceAtLeast(0.0)

    /**
     * 第 5 项进度，按 F-12 等于已过窗口秒数 ÷ (W × 3600)，封顶 1.0。
     *
     * 分母恒为 W × 3600，即 [ScheduleCalculator.DayBilling.totalWindowSeconds]，
     * 不随「本日实际可计部分」变化，跨午夜段因此每天都以整段时长作分母。
     */
    fun progressFraction(billing: ScheduleCalculator.DayBilling): Float {
        if (billing.totalWindowSeconds <= 0L) return 0f
        val ratio = billing.elapsedWindowSeconds.toDouble() / billing.totalWindowSeconds
        return ratio.coerceIn(0.0, 1.0).toFloat()
    }

    /** 第 5 项的百分比文案，按 R-5 乘 100 后向下取整，超出 100% 时照实显示。 */
    fun percentText(billing: ScheduleCalculator.DayBilling): String {
        if (billing.totalWindowSeconds <= 0L) return "0%"
        val percent = (billing.elapsedWindowSeconds.toDouble() / billing.totalWindowSeconds * 100.0).toInt()
        return "$percent%"
    }

    /** 第 5 项进度条两侧的时长文案，左侧已过、右侧窗口总长，都是 H:MM。 */
    fun progressCaption(billing: ScheduleCalculator.DayBilling): String =
        "当日窗口进度 ${hoursMinutes((billing.elapsedWindowSeconds / 60L).toInt())} / " +
            hoursMinutes((billing.totalWindowSeconds / 60L).toInt())

    /**
     * 第 4 项计时器与第 8 项状态行的一行读数，对应设计文档 6.4 的四态表。
     *
     * @property clockText 计时器文本：段内为当前段已过，未上班为距上班，休息中为「休息中」，
     *   已下班为「今日已结束」。
     * @property statusTitle 状态行标题，例如「第 2 段 上班中」。
     * @property statusDetail 状态行说明，例如「13:00 - 18:00，距下班还有 04:15:00」。
     * @property windowIndex 段内时的段号，1 起；其余三态为 null。
     * @property multiplier 当前段倍率，非段内为 null。
     * @property basisText 状态行下方的小字，说明今日按哪一套排期计算，
     *   例如「今日按周末排期计算」，依据交接文档 3.9 节。
     * @property noWork 今日是否属于「周末不工作」：周末启用独立排期但周末套为空。
     *   为 true 时界面使用资源文件里的对应文案，与 [statusTitle] 的纯 JVM 文案逐字一致。
     */
    data class StatusReadout(
        val clockText: String,
        val statusTitle: String,
        val statusDetail: String,
        val windowIndex: Int?,
        val multiplier: Double?,
        val basisText: String = "",
        val noWork: Boolean = false,
    )

    /**
     * 今日是否属于「周末不工作」：周末且周末启用独立排期但周末套为空，当日没有生效窗口。
     *
     * 这是 [ScheduleRules.windowsFor] 返回空列表的第四种情形中特定的一类，
     * 供首页在算不出时薪且有有效薪资设置时显示「今日不工作」而非配置引导。
     */
    fun isNoWorkDay(schedule: WorkSchedule, today: LocalDate): Boolean =
        ScheduleRules.isWeekend(today) && schedule.weekendEnabled &&
            ScheduleRules.windowsFor(schedule, today).isEmpty()

    /**
     * 周末不工作日没有时薪可折算小数位，退回薪资设置的固定小数位或默认两位。
     */
    fun decimalsForZeroDay(settings: SalarySettings): Int =
        if (settings.decimals in MoneyFormat.OVERRIDE_DECIMALS) settings.decimals else 2

    /**
     * 今日按哪一套排期计算，供排期首页状态行下方的小字使用。
     *
     * 判据与计费内核同一个入口：周末且 [WorkSchedule.weekendEnabled] 为 true 时按周末套计算，
     * 其余情形（工作日，或周末未启用独立排期沿用工作日套）按工作日套计算。
     * 周末启用但周末套为空表示周末不工作，仍显示按周末排期计算，与状态「今日不工作」并列。
     */
    fun basisText(schedule: WorkSchedule, today: LocalDate): String = when {
        !ScheduleRules.isWeekend(today) -> "今日按工作日排期计算"
        schedule.weekendEnabled -> "今日按周末排期计算"
        else -> "今日按工作日排期计算"
    }

    /**
     * 按当前时刻的位置生成第 4 项与第 8 项的读数，四态文案与设计文档 6.4 表逐行一致。
     *
     * @param schedule 当前排期配置，用于取段号与时刻文案。
     * @param today 判定当日用哪一套时间段，默认取设备本地今天。
     *
     * 按日期取时间段（T6）：未上班时的第一段与休息中时的下一段，都从 [today] 当日生效的那一套
     * （[ScheduleRules.windowsFor]）里取，与 [ScheduleCalculator.position] 使用同一个入口。
     *
     * 周末不工作的特殊状态：周末启用且 [WorkSchedule.weekendEnabled] 为 true 而周末套为空时，
     * 当日没有生效窗口，四态之外的文案是「今日不工作」，计时器显示「—」，
     * 依据交接文档 3.9 节与手工验收 M-02。其余三态的文案与 v0.2.0 逐字相同。
     */
    fun statusReadout(
        position: ScheduleCalculator.Position,
        schedule: WorkSchedule,
        today: LocalDate = LocalDate.now(),
    ): StatusReadout {
        val hit = position.hit
        val windows = ScheduleRules.windowsFor(schedule, today)
        val basis = basisText(schedule, today)
        // 周末启用独立排期但周末套为空：周末不工作，当日没有生效窗口。
        if (windows.isEmpty() && ScheduleRules.isWeekend(today) && schedule.weekendEnabled) {
            return StatusReadout(
                clockText = "—",
                statusTitle = "今日不工作",
                statusDetail = "周末未设置工作时间，当日不计算金额",
                windowIndex = null,
                multiplier = null,
                basisText = basis,
                noWork = true,
            )
        }
        return when {
            position.state == ScheduleCalculator.State.IN_WINDOW && hit != null -> {
                val span = "${ScheduleHomeText.timeOfDay(hit.window.startMinute)} - " +
                    ScheduleHomeText.timeOfDay(hit.window.endMinute)
                StatusReadout(
                    clockText = clock(hit.elapsedSeconds),
                    statusTitle = "第 ${hit.index} 段 上班中",
                    statusDetail = "$span，距下班还有 ${clock(hit.remainingSeconds)}",
                    windowIndex = hit.index,
                    multiplier = hit.window.multiplier,
                    basisText = basis,
                )
            }

            position.state == ScheduleCalculator.State.NOT_STARTED -> {
                // 未上班时的第一段取当日生效的那一套：工作日取工作日套，周末取周末套或沿用工作日套。
                val first = windows.minByOrNull { it.startMinute }
                val startText = first?.let { ScheduleHomeText.timeOfDay(it.startMinute) } ?: "--:--"
                val index = position.nextWindowIndex ?: 1
                StatusReadout(
                    clockText = "距上班 ${clock(position.secondsUntilNextStart ?: 0L)}",
                    statusTitle = "未上班，第 $index 段 $startText 开始",
                    statusDetail = "到上班时间后自动按排期计算",
                    windowIndex = null,
                    multiplier = null,
                    basisText = basis,
                )
            }

            position.state == ScheduleCalculator.State.ON_BREAK -> {
                val index = position.nextWindowIndex
                val nextStart = index?.let { idx ->
                    // 休息中时的下一段同样取当日生效的那一套。
                    windows.getOrNull(idx - 1)?.let { ScheduleHomeText.timeOfDay(it.startMinute) }
                } ?: "--:--"
                StatusReadout(
                    clockText = "休息中",
                    statusTitle = if (index != null) "休息中，下一段 $nextStart 开始" else "休息中",
                    statusDetail = "段与段之间不计费，下一段开始后恢复",
                    windowIndex = null,
                    multiplier = null,
                    basisText = basis,
                )
            }

            else -> StatusReadout(
                clockText = "今日已结束",
                statusTitle = "今日已结束，次日恢复",
                statusDetail = "次日零点按排期配置自动恢复计算",
                windowIndex = null,
                multiplier = null,
                basisText = basis,
            )
        }
    }

    /**
     * 第 9 项今日各段的一行。
     *
     * @property index 段号，1 起。
     * @property spanText 起止时刻，形如「09:00 - 12:00」，跨午夜时下班时刻带「次日」标记。
     * @property multiplierText 倍率文案，形如 1.5×。
     * @property amountText 该段已结算金额，未开始的段为 null。
     * @property stateText 段状态：已结束、进行中、未开始。
     * @property inProgress 是否进行中，界面据此高亮。
     */
    data class WindowRow(
        val index: Int,
        val spanText: String,
        val multiplierText: String,
        val amountText: String?,
        val stateText: String,
        val inProgress: Boolean,
    )

    /**
     * 第 9 项今日各段列表，顺序与用户配置一致。
     *
     * 金额取各段落在当日的已结算金额，按 R-1 显示。设计文档 2.6 已说明逐段显示值之和与当日合计
     * 可能差 1 分，这是各自取整的结果，不是错误。
     */
    fun windowRows(
        billing: ScheduleCalculator.DayBilling,
        decimals: Int,
    ): List<WindowRow> = billing.slices.map { slice ->
        val stateText = when {
            slice.isDone -> "已结束"
            slice.isPending -> "未开始"
            else -> "进行中"
        }
        WindowRow(
            index = slice.index,
            spanText = ScheduleHomeText.windowSpan(slice.window.startMinute, slice.window.endMinute),
            multiplierText = ScheduleHomeText.multiplierLabel(slice.window.multiplier),
            amountText = if (slice.isPending) null else MoneyFormat.format(slice.amount, decimals),
            stateText = stateText,
            inProgress = !slice.isDone && !slice.isPending,
        )
    }

    /**
     * 该日是否被今日作废。
     *
     * 作废后当日金额为 0 且不再累加，界面据此显示 0.00 与空段列表，
     * 依据设计文档 9.2 的「境内表现」与 9.4 的次日恢复样例。
     */
    fun isVoided(records: List<ScheduleDayRecord>, day: LocalDate): Boolean =
        records.firstOrNull { it.dayKey == day.toString() }?.voided == true

    /**
     * 排期当日金额。
     *
     * 作废日直接返回 0，不再调用结算，避免把 0 元记录重新算回金额，依据设计文档 9.3 的抑制范围。
     * 其余情形一律由 [ScheduleCalculator.dayBilling] 按当前墙钟一次算出，不做逐秒累加，
     * 依据排期计划书 3.5 末段与设计文档 6.2 第 2 条。
     *
     * @param includePreviousDayTail 见 [ScheduleCalculator.dayBilling] 的同名参数。
     *   启用排期的第一日必须传 false。
     * @param settledUntilWallMs 当日的结算边界，即已落盘分段的最晚结束时刻，取自
     *   [com.realtimesalary.domain.ScheduleMaterializer.settledUntilWallMs]；为 null 表示当日没有已结算部分。
     * @param settledAmount 当日已结算分段的金额之和，未取整。
     *   两者用于设计文档 4.5 的口径：保存排期或薪资后，修改时刻之前按旧口径落定，之后按新口径继续，
     *   见 [ScheduleCalculator.lockSettledPart]。
     */
    fun dayBilling(
        nowWallMs: Long,
        schedule: WorkSchedule,
        hourlyRate: Double,
        today: LocalDate,
        voided: Boolean,
        includePreviousDayTail: Boolean,
        zoneId: java.time.ZoneId,
        settledUntilWallMs: Long? = null,
        settledAmount: Double = 0.0,
    ): ScheduleCalculator.DayBilling {
        if (voided) {
            // 作废日只需要窗口总时长来画空进度条，金额与已过秒数都为 0。
            // 按当日生效的那一套取窗口（T6）：周末启用后 W、段数与段起止都可能与工作日不同。
            val windows = ScheduleRules.windowsFor(schedule, today)
            val totalSeconds = windows.sumOf { it.durationMinutes }.toLong() * 60L
            return ScheduleCalculator.DayBilling(
                dayKey = today.toString(),
                amount = 0.0,
                elapsedWindowSeconds = 0L,
                totalWindowSeconds = totalSeconds,
                slices = windows.mapIndexed { index, window ->
                    ScheduleCalculator.WindowSlice(
                        index = index + 1,
                        window = window,
                        elapsedSecondsInDay = 0L,
                        totalSecondsInDay = 0L,
                        amount = 0.0,
                        segment = null,
                    )
                },
            )
        }
        val billing = ScheduleCalculator.dayBilling(
            nowWallMs = nowWallMs,
            schedule = schedule,
            hourlyRate = hourlyRate,
            zoneId = zoneId,
            includePreviousDayTail = includePreviousDayTail,
        )
        if (settledUntilWallMs == null) return billing
        val atBoundary = ScheduleCalculator.dayBilling(
            nowWallMs = settledUntilWallMs,
            schedule = schedule,
            hourlyRate = hourlyRate,
            zoneId = zoneId,
            includePreviousDayTail = includePreviousDayTail,
        )
        return ScheduleCalculator.lockSettledPart(billing, atBoundary, settledAmount)
    }

    /**
     * 该日的结算是否要计入昨日跨午夜段溢出到本日凌晨的部分。
     *
     * 判据与 [com.realtimesalary.domain.ScheduleMaterializer] 一致：该日的前一日不早于排期启用日。
     * 启用排期的第一日之前没有排期，自然没有可溢出的昨日窗口，
     * 若照样计入就会在 00:00 至 02:00 之间凭空多出一段金额，见 t3 交付说明。
     */
    fun includesPreviousDayTail(today: LocalDate, enabledFromDayKey: String): Boolean {
        if (enabledFromDayKey.isBlank()) return true
        val enabledFrom = runCatching { LocalDate.parse(enabledFromDayKey) }.getOrNull() ?: return true
        return !today.minusDays(1).isBefore(enabledFrom)
    }
}

/** 排期首页的短文案工具，集中一处避免时间与倍率格式散落。 */
object ScheduleHomeText {

    /** 分钟数转 HH:mm，1440 输出 24:00，与 t5 的 `ScheduleFormat.timeLabel` 同一口径。 */
    fun timeOfDay(minute: Int): String {
        val clamped = minute.coerceIn(0, 24 * 60)
        return String.format(Locale.ROOT, "%02d:%02d", clamped / 60, clamped % 60)
    }

    /** 一段的起止文案，跨午夜时下班时刻标「次日」，例如「22:00 - 次日 02:00」。 */
    fun windowSpan(startMinute: Int, endMinute: Int): String {
        val end = if (endMinute < startMinute) {
            "次日 ${timeOfDay(endMinute)}"
        } else {
            timeOfDay(endMinute)
        }
        return "${timeOfDay(startMinute)} - $end"
    }

    /** 倍率文案，保留一位小数，形如 1.5×，与 R-9 一致。 */
    fun multiplierLabel(value: Double): String = String.format(Locale.CHINA, "%.1f×", value)
}
