package com.realtimesalary.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 7.1 数据模型的序列化往返，同时证明 kotlinx.serialization 的编译器插件已生效。
 */
class ModelsSerializationTest {

    private val json = Json

    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10_000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    @Test
    fun salarySettingsRoundTripKeepsEverySection71Field() {
        val encoded = json.encodeToString(SalarySettings.serializer(), settings)
        val fields = listOf(
            "mode",
            "amount",
            "dailyHours",
            "holidayDays",
            "payDaysPerMonth",
            "decimals",
            "keepScreenOn",
            "backgroundNotification",
        )
        for (field in fields) {
            assertTrue("JSON 缺少 7.1 字段 $field：$encoded", encoded.contains("\"$field\""))
        }
        assertTrue(encoded.contains("\"mode\":\"MONTHLY\""))
        assertEquals(settings, json.decodeFromString(SalarySettings.serializer(), encoded))
    }

    @Test
    fun workSessionKeepsSegmentsAndNullableEnd() {
        val session = WorkSession(
            id = "s-1",
            dayKey = "2026-12-07",
            startWallMs = 1_796_652_000_000L,
            endWallMs = null,
            segments = listOf(
                Segment(
                    startWallMs = 1_796_652_000_000L,
                    durationMs = 28_800_000L,
                    hourlyRate = 63.29113924050633,
                    multiplier = 1.0,
                ),
                Segment(
                    startWallMs = 1_796_680_800_000L,
                    durationMs = 7_200_000L,
                    hourlyRate = 63.29113924050633,
                    multiplier = 1.5,
                ),
            ),
        )
        val encoded = json.encodeToString(WorkSession.serializer(), session)
        assertTrue(encoded.contains("\"multiplier\":1.5"))
        assertEquals(session, json.decodeFromString(WorkSession.serializer(), encoded))
    }

    @Test
    fun ledgerRoundTripKeepsSettingsSessionsAndHeartbeat() {
        val session = WorkSession(
            id = "s-1",
            dayKey = "2026-12-07",
            startWallMs = 1_796_652_000_000L,
            endWallMs = 1_796_700_000_000L,
            segments = emptyList(),
        )
        val ledger = Ledger(
            version = 1,
            settings = settings,
            sessions = listOf(session),
            activeSessionId = null,
            lastHeartbeatWallMs = 1_796_700_000_000L,
        )
        val encoded = json.encodeToString(Ledger.serializer(), ledger)
        assertEquals(ledger, json.decodeFromString(Ledger.serializer(), encoded))
        assertTrue(encoded.contains("\"lastHeartbeatWallMs\":1796700000000"))
    }
}
