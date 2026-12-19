package com.realtimesalary.ui.home

import com.realtimesalary.data.HomeMode
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.ScheduleCalculator
import java.time.LocalDate

/**
 * 首页双页切换的锁定判定，对应排期计划书 6.2、8.3 与设计文档 5.3、5.4、5.5。
 *
 * 本对象只做判定，不产生任何字符串、不写存储、不碰计数数据，因此可以在纯 JVM 单元测试里
 * 逐行对设计文档 5.4 的两张时刻表。界面拿到 [Decision] 后自行组织提示文案。
 *
 * 两个方向的判定依据不同，不得合并成一个条件，依据设计文档 5.3：
 * - 实时页切往排期页：只看是否存在进行中的实时会话，与当前时刻无关。
 * - 排期页切往实时页：只看当前时刻是否落在工作段窗口内，与实时会话无关。
 *
 * 「当前时刻是否落在工作段窗口内」一律调用 [ScheduleCalculator.position]，界面不得各写一套，
 * 依据排期计划书 6.2 末段原文「锁定判定必须由 ScheduleCalculator 提供同一个纯函数」。
 */
object ScheduleLock {

    /** 一次切换请求的判定结果。 */
    sealed interface Decision {

        /** 允许切换，且不弹任何提示，依据设计文档 5.4 的「允许，不弹提示」。 */
        data object Allow : Decision

        /** 拒绝切换：实时页有进行中的会话，需先结束该会话。 */
        data object BlockedByRealtimeSession : Decision

        /**
         * 拒绝切换：当前时刻落在第 [windowIndex] 段的工作时间内。
         *
         * @property windowIndex 段号，1 起。
         * @property startMinute 该段上班时刻，自当日零点起的分钟数。
         * @property endMinute 该段下班时刻，自当日零点起的分钟数，可超过 1440 表示跨到次日。
         */
        data class BlockedByWorkWindow(
            val windowIndex: Int,
            val startMinute: Int,
            val endMinute: Int,
        ) : Decision
    }

    /**
     * 排期是否真的在计数。
     *
     * 只算「已启用且至少有一段」。未启用的排期不产生任何金额，此时把用户锁在排期页没有意义：
     * 排期页本身会提示先去设置页配置，若同时禁止切回实时页就形成了死路。
     * 该口径与设计文档 6.2 第 3、4 行「不在任何工作段窗口内则允许切换」一致，
     * 因为未启用的排期中不存在生效的工作段窗口。
     *
     * 按日期取时间段（T5）：[date] 当日生效的那一套非空才算在计数。
     * 周末启用但周末套为空表示周末不工作，当日没有工作段，不锁。
     * [date] 默认取设备本地今天，既有调用不改签名。
     */
    fun scheduleCounting(schedule: WorkSchedule, date: LocalDate = LocalDate.now()): Boolean =
        schedule.enabled && ScheduleRules.windowsFor(schedule, date).isNotEmpty()

    /**
     * 判定一次切换请求。
     *
     * @param target 要切换到的页面。
     * @param position 当前时刻的排期状态，由 [ScheduleCalculator.position] 算出。
     * @param realtimeSessionActive 实时页是否存在进行中的会话，即引擎状态为 RUNNING 或 PAUSED。
     * @param schedule 当前排期配置，用于判断排期是否真的在计数。
     * @param todayVoided 今天是否已被清除（日记录带 `voided` 标记）。2026-12-19 主人裁决：当天已清除时排期
     *   不再计数，即使此刻落在工作段内也允许切到实时页，用户可以改用实时页手动计费。
     */
    fun decide(
        target: HomeMode,
        position: ScheduleCalculator.Position,
        realtimeSessionActive: Boolean,
        schedule: WorkSchedule,
        todayVoided: Boolean = false,
    ): Decision = when (target) {
        // 实时页切往排期页：看实时会话，不看窗口。排期计划书 6.2 表第 1 行。
        HomeMode.SCHEDULE -> if (realtimeSessionActive) {
            Decision.BlockedByRealtimeSession
        } else {
            Decision.Allow
        }

        // 排期页切往实时页：看窗口，不看实时会话。排期计划书 6.2 第 2、3 行与裁决 E-3。
        HomeMode.REALTIME -> {
            val hit = position.hit
            // 按新的一天那套（2026-12-19 裁决）：凌晨尾巴取当日那套，是否计数也按当日判断。
            // 两套相同时 hit.startDate 为昨日（v0.2.0 单套口径），此时按 startDate 计数与旧行为一致。
            val hitDate = hit?.startDate ?: LocalDate.now()
            if (!todayVoided && scheduleCounting(schedule, hitDate) &&
                position.isInsideWindow &&
                hit != null
            ) {
                Decision.BlockedByWorkWindow(
                    windowIndex = hit.index,
                    startMinute = hit.window.startMinute,
                    endMinute = hit.window.endMinute,
                )
            } else {
                Decision.Allow
            }
        }
    }

    /**
     * 该段的下班时刻文案里要标注「次日」的判定。
     *
     * 跨午夜段的 `endMinute` 早于 `startMinute`，此时下班时刻属于次日，提示文案据此加标记，
     * 依据排期计划书 6.4 第 3 项与设计文档 6.1 第 4 项。
     */
    fun endsNextDay(decision: Decision.BlockedByWorkWindow): Boolean =
        decision.endMinute < decision.startMinute

    /** 段号的合法下限与上限，供界面做一次边界断言，避免提示里出现不存在的段号。 */
    const val MIN_WINDOW_INDEX: Int = 1

    /** 段号上限等于 [ScheduleRules.MAX_WINDOWS]。 */
    const val MAX_WINDOW_INDEX: Int = ScheduleRules.MAX_WINDOWS

    /** 判定 [index] 是否落在合法段号区间内。 */
    fun isValidWindowIndex(index: Int): Boolean = index in MIN_WINDOW_INDEX..MAX_WINDOW_INDEX
}
