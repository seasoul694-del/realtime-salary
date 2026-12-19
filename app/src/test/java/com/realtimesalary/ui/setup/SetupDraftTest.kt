package com.realtimesalary.ui.setup

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.3 的可测试部分：金额解析、保存字段的保留、折算预览与保存校验。
 *
 * 2026-12-19 主人裁决（计划书第 16 节）：页面去掉「每日工时」与「假期天数」两项，
 * 因此不再有工时步进与假期可见性的用例。工时只原样保留账本里的值，假期天数保存时恒为 0。
 */
class SetupDraftTest {

    private fun settings(
        amount: Double,
        mode: PayMode = PayMode.MONTHLY,
        dailyHours: Double = 8.0,
        holidayDays: Int = 0,
        decimals: Int = 0,
        keepScreenOn: Boolean = true,
        backgroundNotification: Boolean = true,
    ): SalarySettings = SalarySettings(
        mode = mode,
        amount = amount,
        dailyHours = dailyHours,
        holidayDays = holidayDays,
        payDaysPerMonth = 21.75,
        decimals = decimals,
        keepScreenOn = keepScreenOn,
        backgroundNotification = backgroundNotification,
    )

    @Test
    fun amountInputKeepsIntegersClean() {
        assertEquals("10000", SetupDraft.fromSettings(settings(10000.0)).amountText)
        assertEquals("1234.56", SetupDraft.fromSettings(settings(1234.56)).amountText)
        assertEquals("", SetupDraft.fromSettings(settings(0.0)).amountText)
    }

    @Test
    fun parseAmountRejectsInvalidInput() {
        assertEquals(10000.0, SetupDraft.parseAmount(" 10000 ")!!, 0.0)
        assertEquals(1.5, SetupDraft.parseAmount("1.5")!!, 0.0)
        assertNull(SetupDraft.parseAmount(""))
        assertNull(SetupDraft.parseAmount("abc"))
        assertNull(SetupDraft.parseAmount("NaN"))
        assertNull(SetupDraft.parseAmount("Infinity"))
    }

    @Test
    fun clampHoursSnapsToHalfGrid() {
        assertEquals(0.5, SetupDraft.clampHours(0.0), 0.0)
        assertEquals(24.0, SetupDraft.clampHours(24.9), 0.0)
        assertEquals(7.5, SetupDraft.clampHours(7.7), 0.0)
        assertEquals(8.0, SetupDraft.clampHours(7.8), 0.0)
        assertEquals(0.5, SetupDraft.clampHours(0.1), 0.0)
    }

    @Test
    fun previewWithoutHolidayUsesRawPayDays() {
        val preview = SetupDraft.fromSettings(settings(10000.0)).preview()
        assertEquals("¥459.77", preview.dailyWageText)
        assertEquals("¥57.47", preview.hourlyText)
    }

    @Test
    fun legacyHolidayDaysNoLongerAffectPreviewOrSaving() {
        // 旧账本里存过假期天数 2：进入草稿后不再参与折算，保存时归 0。
        val draft = SetupDraft.fromSettings(settings(10000.0, holidayDays = 2))
        val preview = draft.preview()

        assertTrue(preview.canSave)
        assertNull(preview.errorText)
        assertEquals("¥459.77", preview.dailyWageText)
        assertEquals("¥57.47", preview.hourlyText)
        assertEquals("¥0.0160", preview.perSecondText)
        assertEquals("2 位（自适应）", preview.decimalsText)
        assertEquals(0, draft.toSettings().holidayDays)
        assertEquals(0, draft.withMode(PayMode.YEARLY).toSettings().holidayDays)
    }

    @Test
    fun previewUsesGivenDailyHours() {
        // 页面传跟随排期后的当日工时 4 小时：预览卡按 4 小时折算，时薪等于日工资 ÷ 4。
        val draft = SetupDraft.fromSettings(settings(10000.0))
        val preview = draft.preview(dailyHours = 4.0)

        assertEquals("¥459.77", preview.dailyWageText)
        assertEquals("¥114.94", preview.hourlyText)
        assertEquals("¥0.0319", preview.perSecondText)
        // 只影响预览，不写回草稿。
        assertEquals(8.0, draft.toSettings().dailyHours, 0.0)
    }

    @Test
    fun previewRejectsEmptyAndZeroAmount() {
        val empty = SetupDraft.fromSettings(settings(0.0)).preview()
        assertFalse(empty.canSave)
        assertEquals("请输入有效金额", empty.errorText)
        assertNull(empty.dailyWageText)

        val zero = SetupDraft.fromSettings(settings(0.0)).withAmountText("0").preview()
        assertFalse(zero.canSave)
        assertEquals("薪资金额必须大于 0", zero.errorText)
    }

    @Test
    fun previewShowsFixedDecimalsWhenOverridden() {
        val preview = SetupDraft.fromSettings(settings(10000.0, decimals = 3)).preview()
        assertEquals("3 位（固定）", preview.decimalsText)
        assertEquals("¥57.471", preview.hourlyText)
        assertEquals("¥0.0160", preview.perSecondText)
    }

    @Test
    fun hourlyModePreviewUsesAmountAsHourlyRate() {
        val preview = SetupDraft.fromSettings(settings(100.0, PayMode.HOURLY)).preview()
        assertEquals("¥800.00", preview.dailyWageText)
        assertEquals("¥100.00", preview.hourlyText)
    }

    @Test
    fun toSettingsKeepsFieldsNotShownOnPage() {
        val draft = SetupDraft.fromSettings(
            settings(
                10000.0,
                dailyHours = 6.0,
                decimals = 4,
                keepScreenOn = false,
                backgroundNotification = false,
            ),
        )
        val result = draft.toSettings()
        assertEquals(PayMode.MONTHLY, result.mode)
        assertEquals(10000.0, result.amount, 0.0)
        // 工时不再有编辑入口，账本里保存的值原样保留。
        assertEquals(6.0, result.dailyHours, 0.0)
        assertEquals(21.75, result.payDaysPerMonth, 0.0)
        assertEquals(4, result.decimals)
        assertFalse(result.keepScreenOn)
        assertFalse(result.backgroundNotification)
    }
}
