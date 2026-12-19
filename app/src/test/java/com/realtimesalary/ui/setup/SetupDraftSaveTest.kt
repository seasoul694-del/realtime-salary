package com.realtimesalary.ui.setup

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 薪资设置页草稿的保存与恢复（旋转屏幕后不丢输入），2026-12-19 新增。 */
class SetupDraftSaveTest {

    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 0,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    @Test
    fun `没有草稿时保存为空列表，空列表恢复为空`() {
        assertTrue(SetupDraft.toSaved(null).isEmpty())
        assertNull(SetupDraft.fromSaved(emptyList()))
    }

    @Test
    fun `草稿保存后能原样恢复，包括正在输入的金额文本`() {
        val draft = SetupDraft.fromSettings(settings).copy(
            mode = PayMode.YEARLY,
            amountText = "1234.5",
            decimals = 3,
            keepScreenOn = false,
            backgroundNotification = false,
        )

        assertEquals(draft, SetupDraft.fromSaved(SetupDraft.toSaved(draft)))
    }

    @Test
    fun `长度不对时返回 null`() {
        assertNull(SetupDraft.fromSaved(listOf("MONTHLY")))
        assertNull(SetupDraft.fromSaved(listOf("MONTHLY", "10000", "8.0")))
    }
}
