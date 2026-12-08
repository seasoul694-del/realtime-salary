package com.realtimesalary.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId

/**
 * 仓储层的 M6 相关测试：首次启动、落盘审计与存储回退提示（UT-14）。
 *
 * 写入用例按“文件首次创建”的顺序组织，与 [LedgerStoreTest] 相同：
 * Windows 的 JVM 上 okio 的 renameTo 不能覆盖已存在文件，覆盖写只能在 Android 上验证。
 */
class SalaryRepositoryTest {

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

    private fun repository(): SalaryRepository =
        SalaryRepository.createForStore(
            LedgerStore.createForFiles(primaryFile, backupFile, zone, scope),
        )

    @Test
    fun `首次读取返回默认设置并标记首次启动`() = runBlocking {
        val repository = repository()

        val load = repository.loadLedger()

        assertTrue(load.firstLaunch)
        assertEquals(SalaryDefaults.ledger, load.ledger)
        assertEquals(LedgerSource.DEFAULT, load.source)
        assertEquals(load, repository.loadResult.value)
        assertEquals(load.ledger, repository.ledger.value)
    }

    @Test
    fun `账本落盘成功后审计回调一次`() = runBlocking {
        val repository = repository()
        val auditedAmounts = mutableListOf<Double>()
        repository.saveAudit = LedgerSaveAudit { ledger ->
            auditedAmounts += ledger.settings.amount
        }
        val ledger = SalaryDefaults.ledger.copy(
            settings = SalaryDefaults.settings.copy(amount = 10000.0),
        )

        val outcome = repository.saveLedger(ledger)

        assertTrue(outcome.saved)
        assertEquals(listOf(10000.0), auditedAmounts)
        assertEquals(ledger, repository.ledger.value)
    }

    @Test
    fun `主账本损坏时仓储回退备份并保留提示`() = runBlocking {
        val good = SalaryDefaults.ledger.copy(
            settings = SalaryDefaults.settings.copy(amount = 8888.0),
        )
        backupFile.writeText(LedgerCodec.encode(good), Charsets.UTF_8)
        primaryFile.writeText("{ 这不是账本", Charsets.UTF_8)
        val repository = repository()

        val load = repository.loadLedger()

        assertEquals(LedgerSource.BACKUP, load.source)
        assertEquals(good, load.ledger)
        assertFalse(load.firstLaunch)
        assertTrue(load.warnings.any { it.contains("已回退到上一次完整写入的备份账本") })
        assertEquals(load, repository.loadResult.value)
        assertEquals(good, repository.ledger.value)
    }
}
