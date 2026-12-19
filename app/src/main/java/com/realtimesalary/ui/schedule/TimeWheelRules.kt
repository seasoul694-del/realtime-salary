package com.realtimesalary.ui.schedule

import com.realtimesalary.data.ScheduleRules

/**
 * 排期设置页时间滚轮的候选项与折算规则。
 *
 * 上班时刻的小时取 0 至 23，下班时刻的小时取 0 至 24，其中 24 表示当日 24:00；
 * 分钟统一按 [MINUTE_STEP] 取 0、5、...、55。小时为 24 时分钟固定为 0。
 * 本对象不依赖 Compose，可被纯 JVM 单元测试直接覆盖，界面只负责展示与滚动。
 */
object TimeWheelRules {

    /** 分钟滚轮的候选项：0、5、...、55，共 12 项。 */
    val MINUTE_OPTIONS: List<Int> = (0 until 60 step MINUTE_STEP).toList()

    /** 小时滚轮的候选项：上班 0 至 23；下班额外包含 24，表示当日 24:00。 */
    fun hourOptions(isEnd: Boolean): List<Int> =
        if (isEnd) (0..24).toList() else (0..23).toList()

    /** 分钟滚轮的候选项：小时为 24 时只剩 0，其余情况为 [MINUTE_OPTIONS]。 */
    fun minuteOptions(hour: Int): List<Int> =
        if (hour == 24) listOf(0) else MINUTE_OPTIONS

    /** 把已有时刻拆成小时读数，1440 拆为 24。 */
    fun initialHour(minute: Int): Int = minute / 60

    /** 把已有时刻拆成分钟读数。 */
    fun initialMinute(minute: Int): Int = minute % 60

    /**
     * 把两个滚轮的读数合成当日分钟数。
     *
     * 上班时刻只接受 0 至 23 时；下班时刻额外接受 24 时，且 24 时一律返回 1440，
     * 此时分钟读数按 0 处理。[minute] 必须是 5 的倍数且在 0 至 55 之间，否则抛出异常。
     */
    fun combine(hour: Int, minute: Int, isEnd: Boolean): Int {
        require(hour in 0..23 || (isEnd && hour == 24)) { "非法的小时：$hour" }
        if (hour == 24) return ScheduleRules.MINUTES_PER_DAY
        require(minute in MINUTE_OPTIONS) { "非法的分钟：$minute" }
        return hour * 60 + minute
    }
}
