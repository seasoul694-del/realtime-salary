package com.realtimesalary.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * debug 自检页的数据口径检查：冷启动耗时、内存峰值取最大值、跨进程保留上次峰值、CSV 列。
 */
class DebugMetricsTest {

    @Test
    fun peakOnlyGrowsAndCountsSamples() {
        var record = DebugMetricsRecord()
        record = record.withSample(120_000, 1_000L)
        record = record.withSample(99_000, 2_000L)
        record = record.withSample(150_000, 3_000L)
        assertEquals(150_000, record.runPeakPssKb)
        assertEquals(3, record.sampleCount)
        assertEquals(3_000L, record.updatedAtWallMs)
    }

    @Test
    fun coldStartIsRecordedOnce() {
        var record = DebugMetricsRecord()
        record = record.withColdStart(812L)
        record = record.withColdStart(999L)
        assertEquals(812L, record.coldStartMillis)
    }

    @Test
    fun coldStartComesFromUptimeDifference() {
        assertEquals(812L, DebugMetricsFile.coldStartMillis(firstResumeUptimeMs = 10_812L, processStartUptimeMs = 10_000L))
        assertEquals(0L, DebugMetricsFile.coldStartMillis(firstResumeUptimeMs = 9_000L, processStartUptimeMs = 10_000L))
    }

    @Test
    fun processStartMovesPeakToPreviousRun() {
        val stored = DebugMetricsRecord(
            coldStartMillis = 700L,
            runPeakPssKb = 180_000,
            lastRunPeakPssKb = 160_000,
            sampleCount = 5,
            updatedAtWallMs = 5_000L,
        )
        val restarted = DebugMetricsFile.onProcessStart(stored)
        assertNull(restarted.coldStartMillis)
        assertEquals(0, restarted.runPeakPssKb)
        assertEquals(180_000, restarted.lastRunPeakPssKb)
        assertEquals(0, restarted.sampleCount)
        assertEquals(5_000L, restarted.updatedAtWallMs)
        assertEquals(DebugMetricsRecord.SAMPLE_INTERVAL_MS, restarted.sampleIntervalMs)
    }

    @Test
    fun sampleIntervalIsThirtySeconds() {
        assertEquals(30_000L, DebugMetricsRecord.SAMPLE_INTERVAL_MS)
    }

    @Test
    fun recordRoundTripsThroughJson() {
        val record = DebugMetricsRecord(
            coldStartMillis = 812L,
            runPeakPssKb = 153_600,
            lastRunPeakPssKb = 148_000,
            sampleCount = 7,
            updatedAtWallMs = 1_700_000_000_000L,
        )
        val text = DebugMetricsFile.encode(record)
        assertEquals(record, DebugMetricsFile.decode(text))
    }

    @Test
    fun corruptOrMissingFileFallsBackToDefaults() {
        assertEquals(DebugMetricsRecord(), DebugMetricsFile.decode(null))
        assertEquals(DebugMetricsRecord(), DebugMetricsFile.decode(""))
        assertEquals(DebugMetricsRecord(), DebugMetricsFile.decode("not json"))
        assertEquals(DebugMetricsRecord(), DebugMetricsFile.decode("{\"runPeakPssKb\":\"x\"}"))
    }

    @Test
    fun csvContainsColdStartAndMemoryPeaks() {
        val record = DebugMetricsRecord(
            coldStartMillis = 812L,
            runPeakPssKb = 153_600,
            lastRunPeakPssKb = 148_000,
            sampleCount = 7,
            updatedAtWallMs = 1_700_000_000_000L,
        )
        val csv = DebugMetricsCsv.build(record, buildType = "debug")
        assertTrue(csv.startsWith("\uFEFF"))
        val lines = csv.removePrefix("\uFEFF").split("\r\n").dropLastWhile { it.isEmpty() }
        assertEquals("指标,数值,单位,说明", lines.first())
        assertTrue(lines.any { it == "冷启动耗时,812,毫秒,进程启动到 MainActivity 首次 onResume" })
        assertTrue(lines.any { it.startsWith("本次运行内存峰值 PSS,153600,KB") })
        assertTrue(lines.any { it.startsWith("上一次运行内存峰值 PSS,148000,KB") })
        assertTrue(lines.any { it.startsWith("历史最大内存峰值 PSS,153600,KB") })
        assertTrue(lines.any { it.startsWith("采样次数,7,次") })
        assertTrue(lines.any { it == "采样间隔,30000,毫秒,固定 30 秒" })
        assertTrue(lines.any { it.startsWith("构建类型,debug,") })
    }

    @Test
    fun csvLeavesColdStartEmptyBeforeFirstResume() {
        val csv = DebugMetricsCsv.build(DebugMetricsRecord(), buildType = "debug")
        assertTrue(csv.contains("冷启动耗时,未测到,毫秒"))
    }

    @Test
    fun csvFieldEscapesCommasAndQuotes() {
        assertEquals("abc", DebugMetricsCsv.csvField("abc"))
        assertEquals("\"a,b\"", DebugMetricsCsv.csvField("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", DebugMetricsCsv.csvField("say \"hi\""))
        val csv = DebugMetricsCsv.build(DebugMetricsRecord(), buildType = "debug")
        assertFalse(csv.contains(",,\r\n"))
    }

    @Test
    fun writesSampleCsvForMilestoneReport() {
        val record = DebugMetricsRecord(
            coldStartMillis = 812L,
            runPeakPssKb = 153_600,
            lastRunPeakPssKb = 148_000,
            sampleCount = 7,
            updatedAtWallMs = 1_700_000_000_000L,
        )
        val csv = DebugMetricsCsv.build(record, buildType = "debug")
        val directory = File("build/reports/m3")
        directory.mkdirs()
        val file = File(directory, "debug-metrics-sample.csv")
        file.writeText(csv, Charsets.UTF_8)
        assertTrue(file.isFile)
        assertTrue(file.length() > 0L)
    }
}
