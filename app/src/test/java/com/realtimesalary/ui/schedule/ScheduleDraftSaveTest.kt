package com.realtimesalary.ui.schedule

import com.realtimesalary.data.ScheduleWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 排期设置页草稿的保存与恢复（旋转屏幕后不丢编辑），2026-12-19 新增。 */
class ScheduleDraftSaveTest {

    @Test
    fun `草稿保存后能原样恢复，含周末套与跨午夜段`() {
        val draft = ScheduleDraft(
            windows = listOf(ScheduleWindow(540, 720, 1.0), ScheduleWindow(1320, 120, 1.5)),
            weekendWindows = listOf(ScheduleWindow(600, 840, 2.0)),
            weekendEnabled = true,
            enabledFromDayKey = "2026-12-01",
        )

        assertEquals(draft, ScheduleDraft.fromSaved(ScheduleDraft.toSaved(draft)))
    }

    @Test
    fun `默认草稿与零段的周末套也能往返`() {
        val draft = ScheduleDraft.default.copy(weekendEnabled = true, enabledFromDayKey = "2026-12-08")

        assertEquals(draft, ScheduleDraft.fromSaved(ScheduleDraft.toSaved(draft)))
    }

    @Test
    fun `内容损坏时返回 null，由界面按已保存的配置重建草稿`() {
        assertNull(ScheduleDraft.fromSaved(emptyList()))
        assertNull(ScheduleDraft.fromSaved(listOf("2026-12-01", "true", "x")))
        assertNull("段数与后面的数据不匹配", ScheduleDraft.fromSaved(listOf("2026-12-01", "true", "2", "540")))
    }
}
