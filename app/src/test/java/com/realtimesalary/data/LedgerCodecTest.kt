package com.realtimesalary.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 账本编解码、结构修复与 6.3 回退链的纯 JVM 测试，不依赖 Android 与文件系统。
 */
class LedgerCodecTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private val settings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 2,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun wall(day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun sampleSession(id: String = "s1"): WorkSession = WorkSession(
        id = id,
        dayKey = "2026-12-08",
        startWallMs = wall(8, 9),
        endWallMs = wall(8, 10),
        segments = listOf(
            Segment(wall(8, 9), 3_600_000L, 63.29113924050633, 1.0),
            Segment(wall(8, 9) + 3_600_000L, 1_800_000L, 63.29113924050633, 1.5),
        ),
    )

    private fun sampleLedger(): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings,
        sessions = listOf(sampleSession()),
        activeSessionId = null,
        lastHeartbeatWallMs = wall(8, 10),
    )

    @Test
    fun `编解码往返保持 7_1 的全部字段`() {
        val ledger = sampleLedger()

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(ledger, decoded.ledger)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `未结束会话的 null 字段能往返`() {
        val ledger = sampleLedger().let {
            it.copy(
                sessions = listOf(
                    it.sessions.single().copy(endWallMs = null),
                ),
                activeSessionId = "s1",
            )
        }

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertNull(decoded.ledger.sessions.single().endWallMs)
        assertEquals("s1", decoded.ledger.activeSessionId)
    }

    @Test
    fun `未知字段被忽略，便于以后升级版本`() {
        val text = LedgerCodec.encode(sampleLedger())
            .replaceFirst("{", "{\"futureTopLevel\":72,")
            .replaceFirst("\"settings\":{", "\"settings\":{\"futureSetting\":\"x\",")

        val decoded = LedgerCodec.decode(text, zone)

        assertEquals(sampleLedger(), decoded.ledger)
    }

    @Test
    fun `空文本解析失败`() {
        val error = assertThrows(LedgerDecodeException::class.java) {
            LedgerCodec.decode("   ", zone)
        }
        assertTrue(error.reason.contains("账本内容为空"))
    }

    @Test
    fun `非法 JSON 解析失败`() {
        val error = assertThrows(LedgerDecodeException::class.java) {
            LedgerCodec.decode("{ 这不是 JSON", zone)
        }
        assertTrue(error.reason.contains("解析失败"))
    }

    @Test
    fun `缺少必填字段解析失败`() {
        val error = assertThrows(LedgerDecodeException::class.java) {
            LedgerCodec.decode("{\"version\":1}", zone)
        }
        assertTrue(error.reason.contains("解析失败"))
    }

    @Test
    fun `版本号超出支持范围时解析失败`() {
        val text = LedgerCodec.encode(sampleLedger())
            .replaceFirst("\"version\":1", "\"version\":2")

        val error = assertThrows(LedgerDecodeException::class.java) {
            LedgerCodec.decode(text, zone)
        }
        assertTrue(error.reason.contains("不受支持"))
    }

    @Test
    fun `悬空的进行中会话标记被清除并提示`() {
        val ledger = sampleLedger().copy(activeSessionId = "missing")

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertNull(decoded.ledger.activeSessionId)
        assertTrue(decoded.warnings.any { it.contains("不在会话列表中") })
    }

    @Test
    fun `已结束会话仍标记进行中时清除标记`() {
        val ledger = sampleLedger().copy(activeSessionId = "s1")

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertNull(decoded.ledger.activeSessionId)
        assertTrue(decoded.warnings.any { it.contains("仍标记为进行中") })
    }

    @Test
    fun `重复会话标识只保留第一条`() {
        val ledger = sampleLedger().let {
            it.copy(sessions = listOf(sampleSession("dup"), sampleSession("dup")))
        }

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(1, decoded.ledger.sessions.size)
        assertTrue(decoded.warnings.any { it.contains("重复标识") })
    }

    @Test
    fun `负分段时长被归零并提示`() {
        val session = sampleSession().let {
            it.copy(segments = listOf(it.segments[0].copy(durationMs = -5_000L)))
        }
        val ledger = sampleLedger().copy(sessions = listOf(session))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(0L, decoded.ledger.sessions.single().segments.single().durationMs)
        assertTrue(decoded.warnings.any { it.contains("时长为负值") })
    }

    @Test
    fun `非法倍率被修正为 1_0`() {
        val session = sampleSession().let {
            it.copy(segments = listOf(it.segments[0].copy(multiplier = 0.0)))
        }
        val ledger = sampleLedger().copy(sessions = listOf(session))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(1.0, decoded.ledger.sessions.single().segments.single().multiplier, 0.0)
        assertTrue(decoded.warnings.any { it.contains("倍率非法") })
    }

    @Test
    fun `负时薪被修正为 0`() {
        val session = sampleSession().let {
            it.copy(segments = listOf(it.segments[0].copy(hourlyRate = -1.0)))
        }
        val ledger = sampleLedger().copy(sessions = listOf(session))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(0.0, decoded.ledger.sessions.single().segments.single().hourlyRate, 0.0)
        assertTrue(decoded.warnings.any { it.contains("时薪非法") })
    }

    @Test
    fun `非法日期键按开始时间重算`() {
        val session = sampleSession().copy(dayKey = "2026-13-45")
        val ledger = sampleLedger().copy(sessions = listOf(session))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals("2026-12-08", decoded.ledger.sessions.single().dayKey)
        assertTrue(decoded.warnings.any { it.contains("日期键") })
    }

    @Test
    fun `结束时间早于开始时间时按开始时间处理`() {
        val session = sampleSession().let {
            it.copy(endWallMs = it.startWallMs - 1_000L)
        }
        val ledger = sampleLedger().copy(sessions = listOf(session))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(
            decoded.ledger.sessions.single().startWallMs,
            decoded.ledger.sessions.single().endWallMs,
        )
        assertTrue(decoded.warnings.any { it.contains("结束时间早于开始时间") })
    }

    @Test
    fun `负心跳时间被归零`() {
        val ledger = sampleLedger().copy(lastHeartbeatWallMs = -1L)

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(0L, decoded.ledger.lastHeartbeatWallMs)
        assertTrue(decoded.warnings.any { it.contains("最后心跳时间为负值") })
    }

    @Test
    fun `主账本损坏时回退到备份账本`() {
        val backupLedger = sampleLedger()

        val load = LedgerCodec.decodeOrFallback(
            primaryText = "{ 损坏的主账本",
            backupText = LedgerCodec.encode(backupLedger),
            fallback = SalaryDefaults.ledger,
            zoneId = zone,
        )

        assertEquals(LedgerSource.BACKUP, load.source)
        assertEquals(backupLedger, load.ledger)
        assertFalse(load.firstLaunch)
        assertTrue(load.warnings.any { it.contains("主账本不可用") })
        assertTrue(load.warnings.any { it.contains("已回退到上一次完整写入的备份账本") })
    }

    @Test
    fun `主账本与备份都不可用时按默认设置重建`() {
        val load = LedgerCodec.decodeOrFallback(
            primaryText = "{ 损坏",
            backupText = "也不是 JSON",
            fallback = SalaryDefaults.ledger,
            zoneId = zone,
        )

        assertEquals(LedgerSource.DEFAULT, load.source)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertTrue(load.warnings.any { it.contains("按默认设置重建账本") })
    }

    @Test
    fun `首次启动没有文件时使用默认设置且不产生警告`() {
        val load = LedgerCodec.decodeOrFallback(
            primaryText = null,
            backupText = null,
            fallback = SalaryDefaults.ledger,
            zoneId = zone,
            firstLaunch = true,
        )

        assertEquals(LedgerSource.DEFAULT, load.source)
        assertTrue(load.firstLaunch)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertTrue(load.warnings.isEmpty())
    }

    @Test
    fun `主账本完好时即使备份损坏也使用主账本`() {
        val ledger = sampleLedger()

        val load = LedgerCodec.decodeOrFallback(
            primaryText = LedgerCodec.encode(ledger),
            backupText = "备份也坏了",
            fallback = SalaryDefaults.ledger,
            zoneId = zone,
        )

        assertEquals(LedgerSource.PRIMARY, load.source)
        assertEquals(ledger, load.ledger)
        assertTrue(load.warnings.isEmpty())
    }
}
