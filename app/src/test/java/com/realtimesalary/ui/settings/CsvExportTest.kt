package com.realtimesalary.ui.settings

import com.realtimesalary.data.Ledger
import com.realtimesalary.data.LedgerCodec
import com.realtimesalary.data.PayMode
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.Segment
import com.realtimesalary.data.WorkSession
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 7.4 导出格式的自动化检查：列名、列顺序、行粒度、格式与转义。
 */
class CsvExportTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun ms(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun settings(): SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 10000.0,
        dailyHours = 8.0,
        holidayDays = 0,
        payDaysPerMonth = 21.75,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    private fun ledger(): Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings(),
        sessions = listOf(
            WorkSession(
                id = "s1",
                dayKey = "2026-12-08",
                startWallMs = ms(2026, 12, 8, 9, 0),
                endWallMs = ms(2026, 12, 8, 12, 0),
                segments = listOf(
                    Segment(ms(2026, 12, 8, 9, 0), 60L * 60_000L, 60.0, 1.0),
                    Segment(ms(2026, 12, 8, 10, 0), 120L * 60_000L, 60.0, 1.5),
                ),
            ),
            WorkSession(
                id = "active",
                dayKey = "2026-12-08",
                startWallMs = ms(2026, 12, 8, 13, 0),
                endWallMs = null,
                segments = listOf(Segment(ms(2026, 12, 8, 13, 0), 0L, 60.0, 1.0)),
            ),
        ),
        activeSessionId = "active",
        lastHeartbeatWallMs = ms(2026, 12, 8, 13, 0),
    )

    private fun rows(csv: String): List<String> =
        csv.removePrefix(CsvExport.BOM).split(CsvExport.EOL).dropLastWhile { it.isEmpty() }

    @Test
    fun headersMatchPlanSection74() {
        assertEquals(
            listOf(
                "日期", "会话开始时间", "会话结束时间", "分段序号",
                "分段开始时间", "分段时长（分钟）", "时薪", "倍率", "分段金额", "会话金额",
            ),
            CsvExport.LEDGER_HEADERS,
        )
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        assertEquals(
            "日期,会话开始时间,会话结束时间,分段序号,分段开始时间,分段时长（分钟）,时薪,倍率,分段金额,会话金额",
            rows(csv).first(),
        )
    }

    @Test
    fun beginsWithBomAndUsesCrLf() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        assertTrue(csv.startsWith("\uFEFF"))
        assertTrue(csv.contains("\r\n"))
    }

    @Test
    fun oneRowPerSegmentWithTenColumns() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        val data = rows(csv).drop(1)
        assertEquals(3, data.size)
        data.forEach { row -> assertEquals(10, row.split(",").size) }
    }

    @Test
    fun segmentRowCarriesAllSevenFourFields() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        val data = rows(csv).drop(1)
        assertEquals("2026-12-08,09:00:00,12:00:00,1,09:00:00,60.00,60.00,1.0,60.00,240.00", data[0])
        assertEquals("2026-12-08,09:00:00,12:00:00,2,10:00:00,120.00,60.00,1.5,180.00,240.00", data[1])
    }

    @Test
    fun unfinishedSessionEndsWithPlaceholder() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        val activeRow = rows(csv).drop(1).first { it.startsWith("2026-12-08,13:00:00") }
        assertTrue(activeRow.contains(",进行中,"))
        assertEquals("0.00", activeRow.split(",")[8])
    }

    @Test
    fun crossMidnightSegmentKeepsItsOwnDate() {
        val cross = Ledger(
            version = LedgerCodec.CURRENT_VERSION,
            settings = settings(),
            sessions = listOf(
                WorkSession(
                    id = "cross",
                    dayKey = "2026-12-07",
                    startWallMs = ms(2026, 12, 7, 23, 0),
                    endWallMs = ms(2026, 12, 8, 1, 0),
                    segments = listOf(Segment(ms(2026, 12, 7, 23, 0), 120L * 60_000L, 60.0, 1.0)),
                ),
            ),
            activeSessionId = null,
            lastHeartbeatWallMs = 0L,
        )
        val row = rows(CsvExport.buildLedgerCsv(cross, zone, decimals = 2)).drop(1).single()
        assertEquals("2026-12-07", row.split(",")[0])
        assertEquals("23:00:00", row.split(",")[4])
        assertEquals("120.00", row.split(",")[5])
    }

    @Test
    fun amountColumnUsesRequestedDecimals() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 4)
        val data = rows(csv).drop(1)
        assertEquals("60.0000", data[0].split(",")[8])
        assertEquals("240.0000", data[0].split(",")[9])
    }

    @Test
    fun fieldEscapingFollowsRfc4180() {
        assertEquals("abc", CsvExport.field("abc"))
        assertEquals("\"a,b\"", CsvExport.field("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", CsvExport.field("say \"hi\""))
        assertEquals("\"line\nbreak\"", CsvExport.field("line\nbreak"))
        assertEquals("a,b,c", CsvExport.line(listOf("a", "b", "c")))
    }

    @Test
    fun writesSampleFileForMilestoneReport() {
        val csv = CsvExport.buildLedgerCsv(ledger(), zone, decimals = 2)
        val directory = File("build/reports/m3")
        directory.mkdirs()
        val file = File(directory, "ledger-export-sample.csv")
        file.writeText(csv, Charsets.UTF_8)
        assertTrue(file.isFile)
        assertTrue(file.length() > 0L)
    }
}
