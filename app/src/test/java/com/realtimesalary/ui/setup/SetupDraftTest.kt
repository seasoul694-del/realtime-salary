package com.realtimesalary.ui.setup

import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.3 六项的可测试部分：金额解析、步进范围、假期可见性、折算预览与保存校验。
 *
 * 其中 [previewMatchesManualCaseMt02] 对应计划书 12.2 的 MT-02：
 * 月薪 10000、工时 8、假期 2 时，预览卡显示日工资 506.33、时薪 63.29。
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
    fun hoursStepByHalfAndClampToRange() {
        val draft = SetupDraft.fromSettings(settings(10000.0))
        assertEquals(8.5, draft.stepHours(0.5).dailyHours, 0.0)
        assertEquals(7.5, draft.stepHours(-0.5).dailyHours, 0.0)
        assertEquals(24.0, draft.copy(dailyHours = 24.0).stepHours(0.5).dailyHours, 0.0)
        assertEquals(0.5, draft.copy(dailyHours = 0.5).stepHours(-0.5).dailyHours, 0.0)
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
    fun holidayStepsByOneAndClamps() {
        val draft = SetupDraft.fromSettings(settings(10000.0, holidayDays = 0))
        assertEquals(0, draft.stepHoliday(-1).holidayDays)
        assertEquals(1, draft.stepHoliday(1).holidayDays)
        assertEquals(21, draft.copy(holidayDays = 21).stepHoliday(1).holidayDays)
        assertEquals(21, SetupDraft.MAX_HOLIDAY_DAYS)
        assertEquals(0, SetupDraft.MIN_HOLIDAY_DAYS)
    }

    @Test
    fun holidayRowOnlyVisibleForMonthlyAndYearly() {
        assertTrue(SetupDraft.fromSettings(settings(10000.0, PayMode.MONTHLY)).holidayVisible)
        assertTrue(SetupDraft.fromSettings(settings(10000.0, PayMode.YEARLY)).holidayVisible)
        assertFalse(SetupDraft.fromSettings(settings(10000.0, PayMode.HOURLY)).holidayVisible)
        assertFalse(SetupDraft.fromSettings(settings(10000.0, PayMode.DAILY)).holidayVisible)
    }

    @Test
    fun previewMatchesManualCaseMt02() {
        val preview = SetupDraft.fromSettings(settings(10000.0, holidayDays = 2)).preview()
        assertTrue(preview.canSave)
        assertNull(preview.errorText)
        assertNull(preview.holidayHint)
        assertEquals("¥506.33", preview.dailyWageText)
        assertEquals("¥63.29", preview.hourlyText)
        assertEquals("¥0.0176", preview.perSecondText)
        assertEquals("2 位（自适应）", preview.decimalsText)
    }

    @Test
    fun previewWithoutHolidayUsesRawPayDays() {
        val preview = SetupDraft.fromSettings(settings(10000.0)).preview()
        assertEquals("¥459.77", preview.dailyWageText)
        assertEquals("¥57.47", preview.hourlyText)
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
        val preview = SetupDraft.fromSettings(settings(10000.0, holidayDays = 2, decimals = 3)).preview()
        assertEquals("3 位（固定）", preview.decimalsText)
        assertEquals("¥63.291", preview.hourlyText)
        assertEquals("¥0.0176", preview.perSecondText)
    }

    @Test
    fun switchingAwayFromMonthlyClearsHiddenHolidayDays() {
        val monthly = SetupDraft.fromSettings(settings(10000.0, holidayDays = 21))
        assertEquals(21, monthly.holidayDays)
        val hourly = monthly.withMode(PayMode.HOURLY)
        assertEquals(0, hourly.holidayDays)
        assertFalse(hourly.holidayVisible)
        assertNull(hourly.preview().holidayHint)
    }

    @Test
    fun previewShowsHolidayLimitHint() {
        val atLimit = SetupDraft.fromSettings(settings(10000.0, holidayDays = 21)).preview()
        assertEquals("假期天数已达上限", atLimit.holidayHint)
        assertTrue(atLimit.canSave)

        val belowLimit = SetupDraft.fromSettings(settings(10000.0, holidayDays = 20)).preview()
        assertNull(belowLimit.holidayHint)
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
                holidayDays = 2,
                decimals = 4,
                keepScreenOn = false,
                backgroundNotification = false,
            ),
        )
        val result = draft.toSettings()
        assertEquals(PayMode.MONTHLY, result.mode)
        assertEquals(10000.0, result.amount, 0.0)
        assertEquals(8.0, result.dailyHours, 0.0)
        assertEquals(2, result.holidayDays)
        assertEquals(21.75, result.payDaysPerMonth, 0.0)
        assertEquals(4, result.decimals)
        assertFalse(result.keepScreenOn)
        assertFalse(result.backgroundNotification)
    }
}
