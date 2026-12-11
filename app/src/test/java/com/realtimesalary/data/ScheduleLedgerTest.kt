package com.realtimesalary.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 排期模式的账本模型与迁移测试，对应排期计划书 8.1 的七行修复表与设计文档 10.1 至 10.4。
 *
 * 全部是纯 JVM 测试，不依赖 Android 与文件系统，因此可以在 `:app:testDebugUnitTest` 里直接跑。
 */
class ScheduleLedgerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 修复用例统一用的「当日」，保证「改为当日」这条断言与运行机器的时间无关。 */
    private val today: LocalDate = LocalDate.of(2026, 12, 11)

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

    private fun window(startMinute: Int, endMinute: Int, multiplier: Double = 1.0): ScheduleWindow =
        ScheduleWindow(startMinute = startMinute, endMinute = endMinute, multiplier = multiplier)

    /** 与设计文档 2.3 的样例一致：09:00–12:00 倍率 1.0，13:00–18:00 倍率 1.5。 */
    private fun sampleSchedule(): WorkSchedule = WorkSchedule(
        windows = listOf(
            window(540, 720, 1.0),
            window(780, 1080, 1.5),
        ),
        enabled = true,
        enabledFromDayKey = "2026-12-01",
    )

    private fun baseLedger(): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings,
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
    )

    private fun ledgerWith(schedule: WorkSchedule): Ledger = baseLedger().copy(schedule = schedule)

    private fun repaired(ledger: Ledger): LedgerCodec.DecodedLedger =
        LedgerCodec.repair(ledger, zone, today)

    // ---------- 10.1 新增字段与默认值 ----------

    @Test
    fun `新账本的三个新字段默认值符合 10_1`() {
        val ledger = baseLedger()

        assertEquals(HomeMode.REALTIME, ledger.homeMode)
        assertEquals(emptyList<ScheduleWindow>(), ledger.schedule.windows)
        assertFalse(ledger.schedule.enabled)
        assertEquals("", ledger.schedule.enabledFromDayKey)
        assertEquals(emptyList<ScheduleDayRecord>(), ledger.scheduleDays)
    }

    @Test
    fun `encoding writes the three new keys plus their defaults`() {
        val encoded = LedgerCodec.encode(baseLedger())

        assertTrue(encoded.contains("\"homeMode\":\"REALTIME\""))
        assertTrue(encoded.contains("\"schedule\":{"))
        assertTrue(encoded.contains("\"scheduleDays\":[]"))
        assertTrue(encoded.contains("\"enabled\":false"))
        assertTrue(encoded.contains("\"enabledFromDayKey\":\"\""))
    }

    @Test
    fun `排期数据能完整往返`() {
        val ledger = baseLedger().copy(
            homeMode = HomeMode.SCHEDULE,
            schedule = sampleSchedule(),
            scheduleDays = listOf(
                ScheduleDayRecord(
                    dayKey = "2026-12-10",
                    wires = listOf(
                        Segment(1_796_528_400_000L, 10_800_000L, 63.29113924050633, 1.0),
                        Segment(1_796_539_200_000L, 18_000_000L, 63.29113924050633, 1.5),
                    ),
                ),
            ),
        )

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(HomeMode.SCHEDULE, decoded.ledger.homeMode)
        assertEquals(sampleSchedule(), decoded.ledger.schedule)
        assertEquals(1, decoded.ledger.scheduleDays.size)
        assertEquals("2026-12-10", decoded.ledger.scheduleDays.single().dayKey)
        assertEquals(2, decoded.ledger.scheduleDays.single().wires.size)
        assertFalse(decoded.ledger.scheduleDays.single().voided)
        assertTrue(decoded.warnings.isEmpty())
    }

    // ---------- 8_1 第 1 段：旧账本兼容 ----------

    @Test
    fun `旧账本没有三个新键时按默认值解析且不产生警告`() {
        // 手工构造 v0.1.0 的账本 JSON，即 7.1 的五个字段，没有任何排期键。
        val legacy = """
            {"version":1,
             "settings":{"mode":"MONTHLY","amount":10000.0,"dailyHours":8.0,"holidayDays":2,
               "payDaysPerMonth":21.75,"decimals":0,"keepScreenOn":true,"backgroundNotification":true},
             "sessions":[],
             "activeSessionId":null,
             "lastHeartbeatWallMs":0}
        """.trimIndent()

        val decoded = LedgerCodec.decode(legacy, zone)

        assertEquals(HomeMode.REALTIME, decoded.ledger.homeMode)
        assertEquals(WorkSchedule(), decoded.ledger.schedule)
        assertEquals(emptyList<ScheduleDayRecord>(), decoded.ledger.scheduleDays)
        assertEquals(settings, decoded.ledger.settings)
        assertEquals(LedgerCodec.CURRENT_VERSION, decoded.ledger.version)
        assertTrue("旧账本不应产生修复警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    @Test
    fun `旧账本兼容后与 v0_1_0 账本相等`() {
        val legacy = """
            {"version":1,
             "settings":{"mode":"MONTHLY","amount":10000.0,"dailyHours":8.0,"holidayDays":2,
               "payDaysPerMonth":21.75,"decimals":0,"keepScreenOn":true,"backgroundNotification":true},
             "sessions":[],
             "activeSessionId":null,
             "lastHeartbeatWallMs":0}
        """.trimIndent()

        val decoded = LedgerCodec.decode(legacy, zone)

        assertEquals(baseLedger(), decoded.ledger)
    }

    @Test
    fun `账本版本仍为 1`() {
        assertEquals(1, LedgerCodec.CURRENT_VERSION)
        assertEquals(1, SalaryDefaults.ledger.version)
    }

    // ---------- 8_1 七行修复表 ----------

    @Test
    fun `第 1 行 段数大于 6 时截断到前 6 段`() {
        val windows = (0 until 8).map { window(it * 60, it * 60 + 60) } // 8 段，每段 1 小时
        val decoded = repaired(ledgerWith(WorkSchedule(windows = windows)))

        assertEquals(6, decoded.ledger.schedule.windows.size)
        assertEquals(windows.take(6), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("超过上限 6 段") })
    }

    @Test
    fun `第 2 行 上班时间不在 0 至 1439 时丢弃该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, 720), window(1440, 1080)))),
        )

        assertEquals(listOf(window(540, 720)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("上班时间 1440 分钟不在 0 至 1439") })
    }

    @Test
    fun `第 2 行 上班时间为负时丢弃该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(-60, 1080)))),
        )

        assertEquals(emptyList<ScheduleWindow>(), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("上班时间 -60 分钟") })
    }

    @Test
    fun `第 3 行 段时长为 0 时丢弃该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, 540), window(780, 1080)))),
        )

        assertEquals(listOf(window(780, 1080)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("时长 0 分钟不在 5 至 1440") })
    }

    @Test
    fun `第 3 行 段时长小于 5 分钟时丢弃该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, 543), window(780, 1080)))),
        )

        assertEquals(listOf(window(780, 1080)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("时长 3 分钟") })
    }

    @Test
    fun `第 3 行 时长上限 1440 分钟恰好合法且不可被突破`() {
        // 上限分析：startMinute 限定 0 至 1439、endMinute 限定 0 至 1440 之后，
        // 不跨午夜的时长最大为 1440 − 0 = 1440，跨午夜的最大为 1440 − 1 + 1440 = 1439，
        // 因此「超过 1440 分钟」在通过第 2 行与 endMinute 检查后无法出现，
        // 该分支只在 startMinute 或 endMinute 先被拦下的情形下才会被跳过。
        // 这里固定断言边界值 1440 分钟合法保留，并断言 1439 分钟的相邻段因重叠被丢弃。
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(0, 1440), window(1, 1440)))),
        )

        assertEquals(listOf(window(0, 1440)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("时间重叠") })
    }

    @Test
    fun `第 3 行 下班时间为负时丢弃该段而不是按跨午夜算成正时长`() {
        // 若只校验时长不校验 endMinute 范围，540 到 -30 会被算成 1440 − 540 + (−30) = 870 分钟，
        // 从而通过时长检查留下一个语义为「次日 23:30 下班」的段。这条用例锁定该分支不会被绕过。
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, -30), window(780, 1080)))),
        )

        assertEquals(listOf(window(780, 1080)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("下班时间 -30 分钟不在 0 至 1440") })
    }

    @Test
    fun `第 3 行 下班时间超过 1440 时丢弃该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, 1500), window(780, 1080)))),
        )

        assertEquals(listOf(window(780, 1080)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("下班时间 1500 分钟不在 0 至 1440") })
    }

    @Test
    fun `第 4 行 两段时间重叠时保留开始早的段`() {
        val decoded = repaired(
            ledgerWith(
                WorkSchedule(
                    windows = listOf(
                        window(780, 1080, 1.5), // 13:00–18:00，开始较早、排列在后
                        window(540, 900, 1.0), // 09:00–15:00，与前者重叠
                    ),
                ),
            ),
        )

        assertEquals(listOf(window(540, 900, 1.0)), decoded.ledger.schedule.windows)
        // 排序按上班时刻，09:00 的段排在前面成为第 1 段，被丢弃的是账本里原本排第 2、开始于 13:00 的段。
        assertTrue(decoded.warnings.any { it.contains("第 1 段与第 2 段时间重叠") })
    }

    @Test
    fun `第 4 行 端点相接不算重叠`() {
        val decoded = repaired(
            ledgerWith(
                WorkSchedule(windows = listOf(window(540, 720), window(720, 1080, 1.5))),
            ),
        )

        assertEquals(2, decoded.ledger.schedule.windows.size)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `第 4 行 跨午夜段与同日更晚的段不判重叠`() {
        // 22:00–02:00 记为 [1320, 1560)，与 09:00–12:00 的 [540, 720) 不重叠。
        val decoded = repaired(
            ledgerWith(
                WorkSchedule(windows = listOf(window(540, 720), window(1320, 120))),
            ),
        )

        assertEquals(2, decoded.ledger.schedule.windows.size)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `第 5 行 非法倍率按 1_0 处理且保留该段`() {
        val decoded = repaired(
            ledgerWith(WorkSchedule(windows = listOf(window(540, 720, 2.5)))),
        )

        assertEquals(listOf(window(540, 720, 1.0)), decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.any { it.contains("倍率 2.5 不是 1.0、1.5、2.0、3.0") })
    }

    @Test
    fun `第 5 行 负倍率与零倍率同样按 1_0 处理`() {
        val decoded = repaired(
            ledgerWith(
                WorkSchedule(windows = listOf(window(540, 720, -1.5), window(780, 1080, 0.0))),
            ),
        )

        assertEquals(
            listOf(window(540, 720, 1.0), window(780, 1080, 1.0)),
            decoded.ledger.schedule.windows,
        )
        assertEquals(2, decoded.warnings.size)
    }

    @Test
    fun `第 5 行 四个合法倍率原样保留`() {
        val windows = listOf(
            window(0, 60, 1.0),
            window(60, 120, 1.5),
            window(120, 180, 2.0),
            window(180, 240, 3.0),
        )
        val decoded = repaired(ledgerWith(WorkSchedule(windows = windows)))

        assertEquals(windows, decoded.ledger.schedule.windows)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `第 6 行 非法启用日改为当日并警告`() {
        val decoded = repaired(
            ledgerWith(sampleSchedule().copy(enabledFromDayKey = "2026-13-45")),
        )

        assertEquals("2026-12-11", decoded.ledger.schedule.enabledFromDayKey)
        assertTrue(decoded.warnings.any { it.contains("排期启用日 2026-13-45 非法，已改为当日 2026-12-11") })
    }

    @Test
    fun `第 6 行 空启用日不改写也不警告`() {
        val decoded = repaired(ledgerWith(sampleSchedule().copy(enabledFromDayKey = "")))

        assertEquals("", decoded.ledger.schedule.enabledFromDayKey)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `第 7 行 非法日期键的排期日记录被丢弃`() {
        val decoded = repaired(
            baseLedger().copy(
                scheduleDays = listOf(
                    ScheduleDayRecord(dayKey = "2026-02-30"),
                    ScheduleDayRecord(dayKey = "2026-12-10"),
                ),
            ),
        )

        assertEquals(listOf("2026-12-10"), decoded.ledger.scheduleDays.map { it.dayKey })
        assertTrue(decoded.warnings.any { it.contains("日期键 2026-02-30 非法") })
    }

    @Test
    fun `第 7 行 重复日期键保留第一条`() {
        val first = ScheduleDayRecord(
            dayKey = "2026-12-10",
            wires = listOf(Segment(1_796_528_400_000L, 10_800_000L, 63.29113924050633, 1.0)),
        )
        val second = ScheduleDayRecord(dayKey = "2026-12-10", voided = true)

        val decoded = repaired(baseLedger().copy(scheduleDays = listOf(first, second)))

        assertEquals(1, decoded.ledger.scheduleDays.size)
        assertEquals(first, decoded.ledger.scheduleDays.single())
        assertTrue(decoded.warnings.any { it.contains("重复日期键的排期日记录 2026-12-10") })
    }

    @Test
    fun `七种非法数据同时出现时逐条修复并逐条警告`() {
        val decoded = repaired(
            baseLedger().copy(
                schedule = WorkSchedule(
                    windows = listOf(
                        window(540, 543), // 时长 3 分钟，非法
                        window(1600, 1700), // 上班时间越界
                        window(720, 780, 9.0), // 倍率非法，段保留
                        window(740, 800, 1.0), // 与上一段重叠
                        window(900, 960), // 合法
                    ),
                    enabledFromDayKey = "not-a-date",
                ),
                scheduleDays = listOf(
                    ScheduleDayRecord(dayKey = "2026-99-99"),
                    ScheduleDayRecord(dayKey = "2026-12-09"),
                    ScheduleDayRecord(dayKey = "2026-12-09"),
                ),
            ),
        )

        assertEquals(
            listOf(window(720, 780, 1.0), window(900, 960, 1.0)),
            decoded.ledger.schedule.windows,
        )
        assertEquals("2026-12-11", decoded.ledger.schedule.enabledFromDayKey)
        assertEquals(listOf("2026-12-09"), decoded.ledger.scheduleDays.map { it.dayKey })
        assertTrue(decoded.warnings.size >= 6)
        assertTrue(decoded.warnings.any { it.contains("时长 3 分钟") })
        assertTrue(decoded.warnings.any { it.contains("上班时间 1600 分钟") })
        assertTrue(decoded.warnings.any { it.contains("倍率 9.0") })
        assertTrue(decoded.warnings.any { it.contains("时间重叠") })
        assertTrue(decoded.warnings.any { it.contains("排期启用日 not-a-date 非法") })
        assertTrue(decoded.warnings.any { it.contains("日期键 2026-99-99 非法") })
        assertTrue(decoded.warnings.any { it.contains("重复日期键") })
    }

    @Test
    fun `合法排期配置不产生任何警告`() {
        val decoded = repaired(ledgerWith(sampleSchedule()))

        assertEquals(sampleSchedule(), decoded.ledger.schedule)
        assertTrue("合法配置不应产生警告：${decoded.warnings}", decoded.warnings.isEmpty())
    }

    @Test
    fun `修复是幂等的`() {
        val dirty = baseLedger().copy(
            schedule = WorkSchedule(
                windows = listOf(window(540, 543), window(720, 780, 9.0)),
                enabledFromDayKey = "not-a-date",
            ),
            scheduleDays = listOf(ScheduleDayRecord(dayKey = "2026-99-99")),
        )

        val once = repaired(dirty)
        val twice = LedgerCodec.repair(once.ledger, zone, today)

        assertEquals(once.ledger, twice.ledger)
        assertTrue("二次修复不应再产生警告：${twice.warnings}", twice.warnings.isEmpty())
    }

    // ---------- ScheduleWindow 的跨午夜口径，设计文档 10_4 ----------

    @Test
    fun `段时长按跨午夜口径计算`() {
        assertEquals(180, window(540, 720).durationMinutes)
        assertEquals(240, window(1320, 120).durationMinutes) // 22:00 至次日 02:00
        assertEquals(1440, window(0, 1440).durationMinutes) // 00:00–24:00
        assertEquals(0, window(540, 540).durationMinutes) // 非法，校验拒绝
    }

    @Test
    fun `跨午夜标记与结束时刻`() {
        assertFalse(window(540, 720).crossesMidnight)
        assertTrue(window(1320, 120).crossesMidnight)
        assertEquals(720, window(540, 720).endMinuteFromDayStart)
        assertEquals(1560, window(1320, 120).endMinuteFromDayStart)
        assertEquals(1440, window(0, 1440).endMinuteFromDayStart)
    }

    @Test
    fun `当日窗口总时长等于各段时长之和`() {
        assertEquals(480, sampleSchedule().totalWindowMinutes) // 3 小时 + 5 小时
        assertEquals(240, WorkSchedule(windows = listOf(window(1320, 120))).totalWindowMinutes)
    }

    @Test
    fun `倍率合法值判定`() {
        assertTrue(ScheduleRules.isAllowedMultiplier(1.0))
        assertTrue(ScheduleRules.isAllowedMultiplier(1.5))
        assertTrue(ScheduleRules.isAllowedMultiplier(2.0))
        assertTrue(ScheduleRules.isAllowedMultiplier(3.0))
        assertFalse(ScheduleRules.isAllowedMultiplier(2.5))
        assertFalse(ScheduleRules.isAllowedMultiplier(0.0))
        assertFalse(ScheduleRules.isAllowedMultiplier(-1.0))
        assertFalse(ScheduleRules.isAllowedMultiplier(Double.NaN))
        assertFalse(ScheduleRules.isAllowedMultiplier(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `排期日记录的默认值`() {
        val record = ScheduleDayRecord(dayKey = "2026-12-10")

        assertEquals(emptyList<Segment>(), record.wires)
        assertEquals(0L, record.frozenUntilWallMs)
        assertFalse(record.voided)
    }

    // ---------- 与既有实时字段共存 ----------

    @Test
    fun `排期修复不影响实时会话与设置`() {
        val session = WorkSession(
            id = "s1",
            dayKey = "2026-12-10",
            startWallMs = 1_796_528_400_000L,
            endWallMs = 1_796_539_200_000L,
            segments = listOf(Segment(1_796_528_400_000L, 10_800_000L, 63.29113924050633, 1.0)),
        )
        val ledger = baseLedger().copy(
            sessions = listOf(session),
            schedule = WorkSchedule(windows = listOf(window(540, 543))),
        )

        val decoded = repaired(ledger)

        assertEquals(listOf(session), decoded.ledger.sessions)
        assertEquals(settings, decoded.ledger.settings)
        assertEquals(HomeMode.REALTIME, decoded.ledger.homeMode)
        assertEquals(emptyList<ScheduleWindow>(), decoded.ledger.schedule.windows)
    }

    @Test
    fun `编码后的账本可再次解析并保持 homeMode`() {
        for (mode in HomeMode.entries) {
            val ledger = baseLedger().copy(homeMode = mode)
            val encoded = LedgerCodec.encode(ledger)

            assertTrue(encoded.contains("\"homeMode\":\"${mode.name}\""))
            assertEquals(mode, LedgerCodec.decode(encoded, zone).ledger.homeMode)
        }
    }

    @Test
    fun `作废标记能往返且不影响其他字段`() {
        val record = ScheduleDayRecord(dayKey = "2026-12-11", voided = true)
        val ledger = baseLedger().copy(scheduleDays = listOf(record))

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        val restored = decoded.ledger.scheduleDays.single()
        assertTrue(restored.voided)
        assertEquals("2026-12-11", restored.dayKey)
        assertEquals(emptyList<Segment>(), restored.wires)
        assertTrue(decoded.warnings.isEmpty())
    }

    @Test
    fun `decode 完整路径也会修复排期数据`() {
        // repair 单测直接调用修复函数；这条用例走 encode → decode 的完整路径，
        // 证明 LedgerStore.load 里实际经过的入口同样会修复并写警告。
        val windows = (0 until 8).map { window(it * 60, it * 60 + 60) }
        val ledger = baseLedger().copy(
            schedule = WorkSchedule(
                windows = windows + listOf(window(1000, 1003, 2.5)),
                enabledFromDayKey = "2026-13-01",
            ),
            scheduleDays = listOf(ScheduleDayRecord(dayKey = "2026-1-1")),
        )

        val decoded = LedgerCodec.decode(LedgerCodec.encode(ledger), zone)

        assertEquals(6, decoded.ledger.schedule.windows.size)
        assertEquals(windows.take(6), decoded.ledger.schedule.windows)
        // 加载器把「当日」取为运行时本地日期，因此这里只断言语义，不写死日期。
        assertTrue(isValidDayKeyText(decoded.ledger.schedule.enabledFromDayKey))
        assertTrue(decoded.ledger.scheduleDays.isEmpty())
        assertTrue(decoded.warnings.any { it.contains("超过上限 6 段") })
        assertTrue(decoded.warnings.any { it.contains("排期启用日 2026-13-01 非法") })
        assertTrue(decoded.warnings.any { it.contains("日期键 2026-1-1 非法") })
    }

    private fun isValidDayKeyText(dayKey: String): Boolean =
        try {
            LocalDate.parse(dayKey)
            true
        } catch (e: java.time.format.DateTimeParseException) {
            false
        }

    @Test
    fun `encodeDefaults 生效时三个新字段即便取默认值也写出`() {
        val encoded = LedgerCodec.json.encodeToString(Ledger.serializer(), baseLedger())

        assertTrue(encoded.contains("\"homeMode\""))
        assertTrue(encoded.contains("\"schedule\""))
        assertTrue(encoded.contains("\"scheduleDays\""))
    }
}
