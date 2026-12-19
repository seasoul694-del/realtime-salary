package com.realtimesalary.ui.schedule

import com.realtimesalary.data.ScheduleRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 时间滚轮的候选项与折算规则测试（纯 JVM，不依赖 Compose）。
 *
 * 覆盖上班与下班的可选小时、分钟候选项、24:00 的特殊处理、初始时刻的拆分，
 * 以及合成时的非法输入拒绝。
 */
class TimeWheelRulesTest {

    @Test
    fun `上班小时只有 0 到 23，没有 24`() {
        val hours = TimeWheelRules.hourOptions(isEnd = false)
        assertEquals(24, hours.size)
        assertEquals(0, hours.first())
        assertEquals(23, hours.last())
        assertFalse(hours.contains(24))
    }

    @Test
    fun `下班小时为 0 到 24，24 表示当日 24 时`() {
        val hours = TimeWheelRules.hourOptions(isEnd = true)
        assertEquals(25, hours.size)
        assertEquals(0, hours.first())
        assertEquals(24, hours.last())
    }

    @Test
    fun `分钟候选项为 0 到 55 共 12 项，间隔 5 分钟`() {
        val minutes = TimeWheelRules.MINUTE_OPTIONS
        assertEquals(12, minutes.size)
        assertEquals(0, minutes.first())
        assertEquals(55, minutes.last())
        assertTrue(minutes.all { it % 5 == 0 })
    }

    @Test
    fun `小时为 24 时分钟候选项只有 0`() {
        assertEquals(listOf(0), TimeWheelRules.minuteOptions(24))
    }

    @Test
    fun `小时不是 24 时分钟候选项为完整 12 项`() {
        assertEquals(TimeWheelRules.MINUTE_OPTIONS, TimeWheelRules.minuteOptions(0))
        assertEquals(TimeWheelRules.MINUTE_OPTIONS, TimeWheelRules.minuteOptions(23))
    }

    @Test
    fun `初始时刻拆成小时与分钟读数`() {
        assertEquals(9, TimeWheelRules.initialHour(9 * 60 + 30))
        assertEquals(30, TimeWheelRules.initialMinute(9 * 60 + 30))
        assertEquals(24, TimeWheelRules.initialHour(ScheduleRules.MINUTES_PER_DAY))
        assertEquals(0, TimeWheelRules.initialMinute(ScheduleRules.MINUTES_PER_DAY))
        assertEquals(23, TimeWheelRules.initialHour(ScheduleRules.MINUTES_PER_DAY - 5))
        assertEquals(55, TimeWheelRules.initialMinute(ScheduleRules.MINUTES_PER_DAY - 5))
    }

    @Test
    fun `合并上班与下班时刻为当日分钟数`() {
        assertEquals(9 * 60 + 30, TimeWheelRules.combine(9, 30, isEnd = false))
        assertEquals(23 * 60 + 55, TimeWheelRules.combine(23, 55, isEnd = false))
        assertEquals(0, TimeWheelRules.combine(0, 0, isEnd = false))
    }

    @Test
    fun `下班选 24 时一律得到 1440，分钟读数被忽略`() {
        assertEquals(ScheduleRules.MINUTES_PER_DAY, TimeWheelRules.combine(24, 0, isEnd = true))
        assertEquals(ScheduleRules.MINUTES_PER_DAY, TimeWheelRules.combine(24, 55, isEnd = true))
    }

    @Test
    fun `上班不允许选 24 时`() {
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(24, 0, isEnd = false)
        }
    }

    @Test
    fun `小数或非 5 倍数的分钟被拒绝`() {
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(9, 33, isEnd = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(9, 60, isEnd = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(9, -5, isEnd = true)
        }
    }

    @Test
    fun `小时越界被拒绝`() {
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(25, 0, isEnd = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TimeWheelRules.combine(-1, 0, isEnd = false)
        }
    }

    @Test
    fun `合成再拆分可还原任意合法读数`() {
        val end = TimeWheelRules.hourOptions(isEnd = true)
        for (hour in end) {
            val minutes = TimeWheelRules.minuteOptions(hour)
            for (minute in minutes) {
                val combined = TimeWheelRules.combine(hour, minute, isEnd = true)
                assertEquals(hour, TimeWheelRules.initialHour(combined))
                assertEquals(minute, TimeWheelRules.initialMinute(combined))
            }
        }
    }

    @Test
    fun `初始时刻落在合法候选项内`() {
        val start = TimeWheelRules.hourOptions(isEnd = false)
        val end = TimeWheelRules.hourOptions(isEnd = true)
        for (minute in 0 until ScheduleRules.MINUTES_PER_DAY step 5) {
            val startHour = TimeWheelRules.initialHour(minute)
            assertTrue("上班小时 $startHour 应该可选", startHour in start)
            assertTrue(
                "上班分钟 ${minute % 60} 应该可选",
                TimeWheelRules.initialMinute(minute) in TimeWheelRules.minuteOptions(startHour),
            )
            val endHour = TimeWheelRules.initialHour(minute)
            assertTrue("下班小时 $endHour 应该可选", endHour in end)
        }
    }
}
