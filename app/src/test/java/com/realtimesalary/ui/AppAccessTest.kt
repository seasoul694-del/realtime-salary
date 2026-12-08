package com.realtimesalary.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * self-check 入口的构建类型判定，对应 M3 任务书第 7 条：
 * 用 ApplicationInfo.FLAG_DEBUGGABLE 判断，不使用 BuildConfig；release 构建判定为 false。
 */
class AppAccessTest {

    @Test
    fun flagValueMatchesAndroidConstant() {
        assertEquals(0x2, AppAccess.FLAG_DEBUGGABLE)
    }

    @Test
    fun releaseFlagsAreNotDebuggable() {
        assertFalse(AppAccess.isDebuggable(0))
        assertFalse(AppAccess.isDebuggable(0x4))
        assertFalse(AppAccess.isDebuggable(0x100))
    }

    @Test
    fun debuggableFlagIsDetected() {
        assertTrue(AppAccess.isDebuggable(AppAccess.FLAG_DEBUGGABLE))
        assertTrue(AppAccess.isDebuggable(0x102))
        assertTrue(AppAccess.isDebuggable(0xFFFF))
    }
}
