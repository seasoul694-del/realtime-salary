package com.realtimesalary.verify.m6

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.data.LedgerStore
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.SalaryRepository
import com.realtimesalary.domain.SessionEngine
import com.realtimesalary.domain.TimerState
import com.realtimesalary.ui.recovery.RecoveryFormat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 独立验收计划书 6.3 最后一行“存储文件损坏”与 12.1 的 UT-14。
 *
 * 使用真实临时文件与生产 LedgerStore，覆盖：主账本损坏回退备份、主备都损坏按默认重建、
 * 首次启动不提示、备份里的未结束会话仍能进入 6.2 恢复流程。
 */
class M6StorageFallbackTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var primaryFile: File
    private lateinit var backupFile: File
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        dir = temp.newFolder("storage")
        primaryFile = File(dir, LedgerCodec.PRIMARY_FILE_NAME)
        backupFile = File(dir, LedgerCodec.BACKUP_FILE_NAME)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun store(): LedgerStore =
        LedgerStore.createForFiles(primaryFile, backupFile, TEST_ZONE, scope)

    private fun sampleLedger(): Ledger {
        val startWall = wallAt(9)
        val session = completedSession("done-1", startWall, 3_600_000L)
        return baseLedger().copy(
            sessions = listOf(session),
            activeSessionId = null,
            lastHeartbeatWallMs = startWall + 3_600_000L,
        )
    }

    @Test
    fun `UT-14 主账本损坏回退上一次完整写入并提示`() = runBlocking {
        val backupLedger = sampleLedger()
        // 备份代表上一次完整写入；主账本在此之后又多了一条会话，但整个文件损坏。
        val newerSession = completedSession("done-2", wallAt(13), 1_800_000L)
        val brokenPrimary = backupLedger.copy(sessions = backupLedger.sessions + newerSession)
        backupFile.writeText(LedgerCodec.encode(backupLedger), Charsets.UTF_8)
        primaryFile.writeText("{ 主账本已损坏", Charsets.UTF_8)

        val load = store().load()

        assertEquals(LedgerSource.BACKUP, load.source)
        assertEquals("应回退到上一次完整写入的内容，之后的记录丢失", backupLedger.sessions, load.ledger.sessions)
        assertTrue(
            "回退原因应写入提示：${load.warnings}",
            load.warnings.any { it.contains("已回退到上一次完整写入的备份账本") },
        )
        assertTrue(load.warnings.any { it.contains("主账本不可用") })
        // 6.3“回退并提示”：需要弹存储提示框。
        assertTrue(RecoveryFormat.shouldPrompt(load))
        assertEquals("账本已从备份恢复", RecoveryFormat.storageTitle(load.source))
        assertTrue(
            RecoveryFormat.storageMessage(load.source, load.warnings).contains("已回退到上一次完整写入的备份账本"),
        )
        // 主账本已被重写为备份内容；下一次启动读到完好主账本，不再回退、不再提示。
        assertEquals(
            backupLedger,
            LedgerCodec.decode(primaryFile.readText(Charsets.UTF_8), TEST_ZONE).ledger,
        )
        assertFalse(
            RecoveryFormat.shouldPrompt(
                com.realtimesalary.data.LedgerLoad(
                    ledger = backupLedger,
                    source = LedgerSource.PRIMARY,
                    firstLaunch = false,
                ),
            ),
        )
    }

    @Test
    fun `主账本与备份都损坏时按默认设置重建并提示`() = runBlocking {
        primaryFile.writeText("{ 坏", Charsets.UTF_8)
        backupFile.writeText("也坏", Charsets.UTF_8)

        val load = store().load()

        assertEquals(LedgerSource.DEFAULT, load.source)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertTrue(
            load.warnings.any { it.contains("主账本与备份账本均不可用，已按默认设置重建账本") },
        )
        assertTrue(RecoveryFormat.shouldPrompt(load))
        assertEquals("账本损坏，已按默认设置重建", RecoveryFormat.storageTitle(load.source))
    }

    @Test
    fun `首次启动没有账本时不提示回退`() = runBlocking {
        val load = store().load()

        assertTrue(load.firstLaunch)
        assertEquals(LedgerSource.DEFAULT, load.source)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertTrue("首次启动不是回退，不应提示", !RecoveryFormat.shouldPrompt(load))
        assertTrue(primaryFile.isFile)
        assertTrue(backupFile.isFile)
    }

    @Test
    fun `备份里的未结束会话在启动时仍进入恢复流程`() = runBlocking {
        val startWall = wallAt(9)
        val heartbeat = startWall + 600_000L
        val activeLedger = ledgerWithActiveSession(
            activeSession(startWallMs = startWall, durationMs = 600_000L),
            heartbeat,
        )
        backupFile.writeText(LedgerCodec.encode(activeLedger), Charsets.UTF_8)
        primaryFile.writeText("{ 无法解析", Charsets.UTF_8)

        val repository = SalaryRepository.createForStore(store())
        val engine = SessionEngine(
            gateway = repository,
            timeSource = FakeClock(heartbeat + 29_000L, 5_000_000L),
            zoneId = TEST_ZONE,
            idGenerator = { "unused" },
        )

        val init = engine.initialize()

        assertEquals(LedgerSource.BACKUP, init.load.source)
        assertNotNull("备份里的未结束会话必须进入恢复流程", init.recovery)
        assertEquals(heartbeat, init.recovery!!.suggestedEndWallMs)
        assertEquals(heartbeat, init.recovery.lastHeartbeatWallMs)
        assertEquals(TimerState.PAUSED, engine.uiState.value.timerState)
        assertEquals(init.recovery, engine.uiState.value.recovery)
        assertEquals(LedgerSource.BACKUP, repository.loadResult.value?.source)
    }
}
