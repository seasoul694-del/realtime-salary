package com.realtimesalary.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * [LedgerStore] 的落盘、备份与 6.3 回退链测试。
 *
 * 这些用例直接操作临时目录里的 ledger.json 与 ledger.bak.json，
 * 走的是与真机相同的 DataStore + 文件代码路径，不使用替身。
 */
class LedgerStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private lateinit var dir: File
    private lateinit var primaryFile: File
    private lateinit var backupFile: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        dir = tempFolder.newFolder("datastore")
        primaryFile = File(dir, LedgerCodec.PRIMARY_FILE_NAME)
        backupFile = File(dir, LedgerCodec.BACKUP_FILE_NAME)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun createStore(): LedgerStore =
        LedgerStore.createForFiles(primaryFile, backupFile, zone, scope)

    private fun wall(day: Int, hour: Int): Long =
        LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun sampleLedger(): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = SalaryDefaults.settings.copy(amount = 10000.0, holidayDays = 2),
        sessions = listOf(
            WorkSession(
                id = "done-1",
                dayKey = "2026-12-08",
                startWallMs = wall(8, 9),
                endWallMs = wall(8, 10),
                segments = listOf(
                    Segment(wall(8, 9), 3_600_000L, 63.29113924050633, 1.0),
                ),
            ),
        ),
        activeSessionId = null,
        lastHeartbeatWallMs = wall(8, 10),
    )

    private fun readLedger(file: File): Ledger =
        LedgerCodec.decode(file.readText(Charsets.UTF_8), zone).ledger

    @Test
    fun `首次启动读取默认账本并写出主账本与备份`() = runBlocking {
        val store = createStore()

        val load = store.load()

        assertTrue(load.firstLaunch)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertEquals(LedgerSource.DEFAULT, load.source)
        assertTrue("主账本应已写出，warnings=${load.warnings}", primaryFile.isFile)
        assertTrue("备份账本应已写出，warnings=${load.warnings}", backupFile.isFile)
        assertEquals(SalaryDefaults.ledger, readLedger(primaryFile))
        assertEquals(SalaryDefaults.ledger, readLedger(backupFile))
    }

    @Test
    fun `保存后主账本与备份内容一致且能读回`() = runBlocking {
        val store = createStore()
        val ledger = sampleLedger()

        // 先写后读：okio 在 Windows 上用 File.renameTo 覆盖已存在的文件会失败，
        // 因此这些用例按“新文件首次写入”的顺序组织；Android 上 rename 覆盖是原子的，
        // 生产环境每次保存都是覆盖写。
        val outcome = store.save(ledger)

        assertTrue(outcome.saved)
        assertNull(outcome.message)
        assertEquals(ledger, store.cachedLedger)
        assertEquals(ledger, readLedger(primaryFile))
        assertEquals(ledger, readLedger(backupFile))
        assertEquals(
            primaryFile.readText(Charsets.UTF_8),
            backupFile.readText(Charsets.UTF_8),
        )

        val reloaded = store.load()

        assertEquals(LedgerSource.PRIMARY, reloaded.source)
        assertEquals(ledger, reloaded.ledger)
        assertTrue(reloaded.warnings.isEmpty())
    }

    @Test
    fun `主账本损坏时用备份恢复并重写主账本`() = runBlocking {
        val ledger = sampleLedger()
        backupFile.writeText(LedgerCodec.encode(ledger), Charsets.UTF_8)
        primaryFile.writeText("{ 这不是合法 JSON", Charsets.UTF_8)

        val store = createStore()
        val load = store.load()

        assertEquals(LedgerSource.BACKUP, load.source)
        assertEquals(ledger, load.ledger)
        assertTrue(load.warnings.any { it.contains("主账本不可用") })
        assertTrue(load.warnings.any { it.contains("已回退到上一次完整写入的备份账本") })
        // 主账本已被写回为备份内容，下次启动不再需要回退。
        assertEquals(ledger, readLedger(primaryFile))
        assertEquals(ledger, readLedger(backupFile))
    }

    @Test
    fun `主账本与备份都损坏时按默认设置重建并覆盖文件`() = runBlocking {
        primaryFile.writeText("{ 坏", Charsets.UTF_8)
        backupFile.writeText("也坏", Charsets.UTF_8)

        val store = createStore()
        val load = store.load()

        assertEquals(LedgerSource.DEFAULT, load.source)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertTrue(load.warnings.any { it.contains("按默认设置重建账本") })
        assertEquals(SalaryDefaults.ledger, readLedger(primaryFile))
        assertEquals(SalaryDefaults.ledger, readLedger(backupFile))
    }

    @Test
    fun `备份损坏但主账本完好时仍用主账本`() = runBlocking {
        val ledger = sampleLedger()
        primaryFile.writeText(LedgerCodec.encode(ledger), Charsets.UTF_8)
        backupFile.writeText("备份坏了", Charsets.UTF_8)

        val store = createStore()
        val load = store.load()

        assertEquals(LedgerSource.PRIMARY, load.source)
        assertEquals(ledger, load.ledger)
        assertNotNull(load.ledger.sessions.single())
    }

    @Test
    fun `心跳写入把当前分段时长落到主账本`() = runBlocking {
        val store = createStore()
        val active = WorkSession(
            id = "active-1",
            dayKey = "2026-12-08",
            startWallMs = wall(8, 9),
            endWallMs = null,
            segments = listOf(Segment(wall(8, 9), 1_500_000L, 63.29113924050633, 1.5)),
        )
        val ledger = SalaryDefaults.ledger.copy(
            settings = SalaryDefaults.settings.copy(amount = 10000.0),
            sessions = listOf(active),
            activeSessionId = "active-1",
            lastHeartbeatWallMs = wall(8, 9) + 1_500_000L,
        )

        val outcome = store.save(ledger)

        assertTrue(outcome.saved)
        val reloaded = store.load().ledger
        assertEquals("active-1", reloaded.activeSessionId)
        assertEquals(1_500_000L, reloaded.sessions.single().segments.single().durationMs)
        assertEquals(wall(8, 9) + 1_500_000L, reloaded.lastHeartbeatWallMs)
    }
}
