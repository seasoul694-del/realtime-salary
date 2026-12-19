package com.realtimesalary.ui.home

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.TimerState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * 首页的纯格式化与聚合函数，不依赖 Android 与 Compose，可被 JVM 单元测试直接覆盖。
 *
 * 覆盖 4.2 的以下展示口径：
 * - 第 1 项日期与星期、模式胶囊文案；
 * - 第 2、3、7 项金额文案，统一走 [money] 与 [MoneyFormat]，不在界面里做二次四舍五入；
 * - 第 4 项计时器 HH:MM:SS；
 * - 第 5 项进度条比例与完成百分比；
 * - 第 9 项今日记录的三行数据；
 * - 第 10 项倍率胶囊与轻提示文案。
 */
object HomeFormat {

    /** 4.2 第 9 项：今日记录最多显示三条。 */
    const val TODAY_RECORD_LIMIT: Int = 3

    private val WEEK_LABELS: List<String> = listOf(
        "星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日",
    )

    /** 4.2 第 1 项：日期与星期，例如“12月8日 星期一”。 */
    fun dateLabel(date: LocalDate): String {
        val week = WEEK_LABELS[date.dayOfWeek.value - 1]
        return "${date.monthValue}月${date.dayOfMonth}日 $week"
    }

    /**
     * 薪资模式名称，例如“月薪制”。
     *
     * 2026-12-19 主人裁决：首页右上角的模式胶囊去掉，本文案改供设置页「薪资设置」行的说明文字使用。
     */
    fun modeLabel(mode: PayMode): String = when (mode) {
        PayMode.HOURLY -> "时薪制"
        PayMode.DAILY -> "日薪制"
        PayMode.MONTHLY -> "月薪制"
        PayMode.YEARLY -> "年薪制"
    }

    /** 4.3 第 1 项四段按钮的短文案。 */
    fun modeShortLabel(mode: PayMode): String = when (mode) {
        PayMode.HOURLY -> "时薪"
        PayMode.DAILY -> "日薪"
        PayMode.MONTHLY -> "月薪"
        PayMode.YEARLY -> "年薪"
    }

    /** 4.2 第 6 项胶囊文案，例如“1.5×”。 */
    fun multiplierLabel(value: Double): String =
        String.format(Locale.CHINA, "%.1f×", value)

    /**
     * 金额文案，前缀货币符号，小数位由 3.6 的自适应或手动覆盖决定。
     * 千分位按 3.5 只影响输出文本，本函数保持不带千分位的原始形态，避免与导出格式产生差异。
     */
    fun money(amount: Double, decimals: Int): String = "¥" + MoneyFormat.format(amount, decimals)

    /** 货币符号，主金额由符号与数字两个 Text 组成，符号单独排版。 */
    const val YUAN: String = "¥"

    /**
     * 4.2 交互约定：未开始且金额为零时主金额固定显示 0.00。
     *
     * 返回值不含货币符号，符号由界面单独绘制，见 [YUAN]。
     *
     * @param primaryIsToday 长按主金额切换后的显示优先级，true 表示主金额显示今日累计。
     */
    fun mainAmount(
        timerState: TimerState,
        primaryIsToday: Boolean,
        sessionAmount: Double,
        todayAmount: Double,
        decimals: Int,
    ): String {
        val zero = timerState == TimerState.IDLE && sessionAmount == 0.0 && todayAmount == 0.0
        if (zero) return "0.00"
        val amount = if (primaryIsToday) todayAmount else sessionAmount
        return MoneyFormat.format(amount, decimals)
    }

    /** 4.2 第 2 项：主金额上方说明文字，随显示优先级切换。 */
    fun mainAmountLabel(primaryIsToday: Boolean): String =
        if (primaryIsToday) "今日累计" else "本次已赚"

    /** 4.2 第 4 项：计时器 HH:MM:SS，小时位不封顶。 */
    fun clock(millis: Long): String {
        val totalSeconds = millis.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /** 4.2 第 5、7 项的工时文案 H:MM，分钟向下取整，与 8.1“工时显示到分钟”一致。 */
    fun hoursMinutes(millis: Long): String {
        val totalMinutes = millis.coerceAtLeast(0L) / 60_000L
        return "${totalMinutes / 60}:${String.format(Locale.ROOT, "%02d", totalMinutes % 60)}"
    }

    /** 每日工时的 H:MM 文案，例如 8:00。 */
    fun targetHours(dailyHours: Double): String {
        if (!dailyHours.isFinite() || dailyHours <= 0.0) return "0:00"
        val totalMinutes = (dailyHours * 60.0).toLong()
        return "${totalMinutes / 60}:${String.format(Locale.ROOT, "%02d", totalMinutes % 60)}"
    }

    /** 4.2 第 5 项：完成百分比，整数向下取整，超出 100% 时照实显示。 */
    fun percent(elapsedMs: Long, dailyHours: Double): Int {
        if (!dailyHours.isFinite() || dailyHours <= 0.0) return 0
        val targetMs = dailyHours * 3_600_000.0
        if (targetMs <= 0.0) return 0
        return ((elapsedMs.coerceAtLeast(0L) / targetMs) * 100.0).toInt()
    }

    /** 完成百分比文案，例如“17%”。 */
    fun percentText(elapsedMs: Long, dailyHours: Double): String = "${percent(elapsedMs, dailyHours)}%"

    /**
     * 4.2 第 5 项进度条填充比例，封顶 1.0。
     *
     * 加班段原要求用蒂芙尼绿，与 4.6.3 的绿色三处限定冲突，M3 未裁决前改为与常规段同为
     * [com.realtimesalary.ui.theme.AppColors.PurplePrimary]，加班信息由百分比数值表达。
     */
    fun progressFraction(elapsedMs: Long, dailyHours: Double): Float {
        if (!dailyHours.isFinite() || dailyHours <= 0.0) return 0f
        val targetMs = dailyHours * 3_600_000.0
        if (targetMs <= 0.0) return 0f
        val ratio = elapsedMs.coerceAtLeast(0L) / targetMs
        return ratio.coerceIn(0.0, 1.0).toFloat()
    }

    /** 4.2 第 7 项“还差”金额，已达成时返回 0。 */
    fun remainingAmount(targetAmount: Double, todayAmount: Double): Double =
        (targetAmount - todayAmount).coerceAtLeast(0.0)

    /** 今日记录的一行。 */
    data class TodayRecord(
        val sessionId: String,
        val startText: String,
        val endText: String,
        val multiplierText: String,
        val amountText: String,
        val inProgress: Boolean,
    )

    /**
     * 4.2 第 9 项：今日记录，按会话开始时间倒序取最近三条。
     *
     * 与 8.1 的跨零点口径一致：会话只要与当天有交集就计入；金额只统计落在当天的分段部分。
     * 进行中的会话显示“进行中”，与样稿一致，不显示未结算金额。
     */
    fun todayRecords(
        sessions: List<WorkSession>,
        today: LocalDate,
        zoneId: ZoneId,
        decimals: Int,
        limit: Int = TODAY_RECORD_LIMIT,
    ): List<TodayRecord> {
        val dayStart = today.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val dayEnd = today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli()
        return sessions
            .filter { session ->
                val end = session.endWallMs ?: Long.MAX_VALUE
                session.startWallMs < dayEnd && end >= dayStart
            }
            .sortedByDescending { it.startWallMs }
            .take(limit)
            .map { session ->
                val endWallMs = session.endWallMs
                val inProgress = endWallMs == null
                val multiplier = session.segments.lastOrNull()?.multiplier ?: 1.0
                TodayRecord(
                    sessionId = session.id,
                    startText = timeText(session.startWallMs, zoneId),
                    endText = if (endWallMs == null) "现在" else timeText(endWallMs, zoneId),
                    multiplierText = multiplierLabel(multiplier),
                    amountText = if (inProgress) "进行中" else money(todayAmountOf(session, today, zoneId), decimals),
                    inProgress = inProgress,
                )
            }
    }

    /** 会话落在指定日期的金额，未舍入，跨零点时只取当天部分。 */
    fun todayAmountOf(session: WorkSession, today: LocalDate, zoneId: ZoneId): Double =
        sessionAmountOfDay(session.segments, today, zoneId)

    /** 分段列表中落在指定日期的金额，未舍入。 */
    fun sessionAmountOfDay(segments: List<Segment>, day: LocalDate, zoneId: ZoneId): Double {
        val dayKey = day.toString()
        var total = 0.0
        for (entry in RateCalculator.splitByDay(segments, zoneId)) {
            if (entry.dayKey == dayKey) total += entry.amount
        }
        return total
    }

    /** HH:mm 时间文案。 */
    fun timeText(wallMs: Long, zoneId: ZoneId): String {
        val time = Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalTime()
        return String.format(Locale.ROOT, "%02d:%02d", time.hour, time.minute)
    }

    /** 4.2 第 10 项：切换倍率的轻提示原文，与引擎 notice 文案一致。 */
    fun multiplierNotice(value: Double): String =
        "已切换为 ${com.realtimesalary.domain.SessionEngine.multiplierLabel(value)} 倍"
}
