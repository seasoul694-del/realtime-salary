package com.realtimesalary.core

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * debug 自检页的采集记录，对应 2026-12-08 变更记录第 3 条与 M3 任务书第 7 条。
 *
 * @property coldStartMillis 本次进程从 Process.getStartUptimeMillis() 到 MainActivity 首次 onResume 的毫秒数，
 * 未完成首次 onResume 前为 null。
 * @property runPeakPssKb 本次进程运行期间 Debug.MemoryInfo.totalPss 的最大值，单位 KB。
 * @property lastRunPeakPssKb 上一次进程记录的峰值，从 debug 专用文件读回，进程被杀后仍可读到。
 * @property sampleCount 本次进程已完成的采样次数。
 * @property sampleIntervalMs 采样间隔，固定 30 秒。
 * @property updatedAtWallMs 最近一次更新的墙钟时间。
 */
@Serializable
data class DebugMetricsRecord(
    val coldStartMillis: Long? = null,
    val runPeakPssKb: Int = 0,
    val lastRunPeakPssKb: Int = 0,
    val sampleCount: Int = 0,
    val sampleIntervalMs: Long = SAMPLE_INTERVAL_MS,
    val updatedAtWallMs: Long = 0L,
) {

    /** 记录一次 PSS 采样，峰值只增不减。 */
    fun withSample(pssKb: Int, wallMs: Long): DebugMetricsRecord = copy(
        runPeakPssKb = maxOf(runPeakPssKb, pssKb),
        sampleCount = sampleCount + 1,
        updatedAtWallMs = wallMs,
    )

    /** 记录冷启动耗时，只接受第一次的结果。 */
    fun withColdStart(millis: Long): DebugMetricsRecord =
        if (coldStartMillis != null) this else copy(coldStartMillis = millis)

    /** 两次运行之间的历史峰值，用于报告中“上一次进程峰值”一行。 */
    fun allTimePeakPssKb(): Int = maxOf(runPeakPssKb, lastRunPeakPssKb)

    companion object {

        /** 30 秒采样一次，任务书第 7 条要求。 */
        const val SAMPLE_INTERVAL_MS: Long = 30_000L
    }
}

/**
 * 自检记录的持久化与跨进程重启处理，纯 JVM 实现，可被单元测试直接覆盖。
 *
 * 文件为 debug 专用文件 `files/debug/metrics.json`，只在 debuggable 构建写入。
 */
object DebugMetricsFile {

    /** 文件名，放在应用私有 files 目录的 debug 子目录下。 */
    const val FILE_NAME: String = "metrics.json"

    /** 子目录名。 */
    const val DIRECTORY_NAME: String = "debug"

    /** 序列化配置：字段全量写出，读取时忽略将来新增字段。 */
    val json: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(record: DebugMetricsRecord): String =
        json.encodeToString(DebugMetricsRecord.serializer(), record)

    /** 解析历史文件，文本为空或损坏时返回全新记录，不抛异常。 */
    fun decode(text: String?): DebugMetricsRecord {
        if (text.isNullOrBlank()) return DebugMetricsRecord()
        return runCatching { json.decodeFromString(DebugMetricsRecord.serializer(), text) }
            .getOrElse { DebugMetricsRecord() }
    }

    /**
     * 新进程启动时的记录迁移：把上一进程写在文件里的峰值转成“上一次运行峰值”，
     * 本次运行峰值清零重新累计，冷启动耗时重新测量。
     */
    fun onProcessStart(stored: DebugMetricsRecord): DebugMetricsRecord = DebugMetricsRecord(
        coldStartMillis = null,
        runPeakPssKb = 0,
        lastRunPeakPssKb = maxOf(stored.runPeakPssKb, stored.lastRunPeakPssKb),
        sampleCount = 0,
        sampleIntervalMs = DebugMetricsRecord.SAMPLE_INTERVAL_MS,
        updatedAtWallMs = stored.updatedAtWallMs,
    )

    /** 冷启动耗时 = 首次 onResume 的 uptime − 进程启动 uptime，负值归零。 */
    fun coldStartMillis(firstResumeUptimeMs: Long, processStartUptimeMs: Long): Long =
        (firstResumeUptimeMs - processStartUptimeMs).coerceAtLeast(0L)
}

/** 自检 CSV 的列名，计划书未规定具体列，这里固定为指标、数值、单位、说明。 */
object DebugMetricsCsv {

    val HEADERS: List<String> = listOf("指标", "数值", "单位", "说明")

    /**
     * 生成自检 CSV，包含冷启动耗时与内存峰值两类数据，并标注构建类型。
     *
     * 数值列一律不带千分位，单位列独立，便于表格软件二次计算。
     */
    fun build(record: DebugMetricsRecord, buildType: String): String {
        val rows = mutableListOf<List<String>>()
        rows += HEADERS
        rows += listOf("构建类型", buildType, "", "release 不写自检数据，报告需注明构建类型")
        rows += listOf(
            "冷启动耗时",
            record.coldStartMillis?.toString() ?: "未测到",
            "毫秒",
            "进程启动到 MainActivity 首次 onResume",
        )
        rows += listOf(
            "本次运行内存峰值 PSS",
            record.runPeakPssKb.toString(),
            "KB",
            "Debug.MemoryInfo.totalPss 每 30 秒采样取最大值",
        )
        rows += listOf(
            "上一次运行内存峰值 PSS",
            record.lastRunPeakPssKb.toString(),
            "KB",
            "从 debug 专用文件读取，进程被杀后仍可读到",
        )
        rows += listOf(
            "历史最大内存峰值 PSS",
            record.allTimePeakPssKb().toString(),
            "KB",
            "本次运行与上一次运行的较大值",
        )
        rows += listOf("采样次数", record.sampleCount.toString(), "次", "本次进程")
        rows += listOf("采样间隔", record.sampleIntervalMs.toString(), "毫秒", "固定 30 秒")
        rows += listOf("记录更新时间", formatWallTime(record.updatedAtWallMs), "", "本地时间")
        val builder = StringBuilder()
        builder.append(CSV_BOM)
        for (row in rows) {
            builder.append(row.joinToString(",") { csvField(it) })
            builder.append(CSV_EOL)
        }
        return builder.toString()
    }

    /** RFC 4180 字段转义，与账本 CSV 使用同一规则。 */
    fun csvField(value: String): String {
        val needsQuoting = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        if (!needsQuoting) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    private fun formatWallTime(wallMs: Long): String {
        if (wallMs <= 0L) return ""
        val formatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        return java.time.Instant.ofEpochMilli(wallMs)
            .atZone(java.time.ZoneId.systemDefault())
            .format(formatter)
    }

    private const val CSV_BOM = "\uFEFF"
    private const val CSV_EOL = "\r\n"
}

/**
 * 自检数据采集器，M3 任务书第 7 条的 Android 侧实现。
 *
 * 生命周期：
 * - [install] 在 SalaryApplication.onCreate 调用一次，读取历史文件、重置本次运行峰值、
 *   在 debuggable 构建启动 30 秒采样循环；
 * - [onFirstResume] 在 MainActivity 首次 onResume 调用，记下冷启动耗时；
 * - [requestSample] 供自检页“立即采样”与导出前刷新使用。
 *
 * release 构建不启动采样、不写文件，[record] 保持空记录；自检页入口也由
 * [com.realtimesalary.ui.AppAccess] 在 release 上隐藏。
 */
object DebugMetrics {

    private val lock = Any()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val fileMutex = Mutex()

    private val _record = MutableStateFlow(DebugMetricsRecord())

    /** 供自检页订阅的采集记录。 */
    val record: StateFlow<DebugMetricsRecord> = _record.asStateFlow()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var installed: Boolean = false

    /** 应用启动时调用一次。release 构建直接返回，不读文件、不写文件、不启动采样。 */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val application = context.applicationContext
        appContext = application
        if (!isDebuggable(application)) return
        val stored = readFile(application)
        update { if (stored == null) DebugMetricsRecord() else DebugMetricsFile.onProcessStart(stored) }
        scope.launch {
            persist()
            while (isActive) {
                sampleOnce()
                delay(DebugMetricsRecord.SAMPLE_INTERVAL_MS)
            }
        }
    }

    /** MainActivity 首次 onResume 调用，记录冷启动耗时。 */
    fun onFirstResume() {
        val context = appContext ?: return
        if (_record.value.coldStartMillis != null) return
        if (!isDebuggable(context)) return
        val millis = DebugMetricsFile.coldStartMillis(
            firstResumeUptimeMs = SystemClock.uptimeMillis(),
            processStartUptimeMs = Process.getStartUptimeMillis(),
        )
        update { it.withColdStart(millis) }
        scope.launch { persist() }
    }

    /** 立即采样一次，自检页打开或导出前调用，不等待 30 秒周期。 */
    fun requestSample() {
        val context = appContext ?: return
        if (!isDebuggable(context)) return
        scope.launch { sampleOnce() }
    }

    /** 生成与导出文件相同的 CSV 文本。 */
    fun csv(): String = DebugMetricsCsv.build(_record.value, buildTypeName())

    /** 自检数据文件，位于应用私有 files/debug/metrics.json。 */
    fun metricsFile(context: Context): File =
        File(File(context.filesDir, DebugMetricsFile.DIRECTORY_NAME), DebugMetricsFile.FILE_NAME)

    /** 是否支持采集，等价于 debuggable 判定。 */
    fun isEnabled(context: Context): Boolean = isDebuggable(context)

    private suspend fun sampleOnce() {
        val context = appContext ?: return
        val memoryInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memoryInfo)
        @Suppress("DEPRECATION")
        val pssKb = memoryInfo.totalPss
        if (pssKb <= 0) return
        update { it.withSample(pssKb, System.currentTimeMillis()) }
        persist()
    }

    private fun update(block: (DebugMetricsRecord) -> DebugMetricsRecord) {
        synchronized(lock) {
            _record.value = block(_record.value)
        }
    }

    private suspend fun persist() {
        val context = appContext ?: return
        val text = DebugMetricsFile.encode(_record.value)
        fileMutex.withLock {
            runCatching {
                val file = metricsFile(context)
                file.parentFile?.mkdirs()
                file.writeText(text)
            }
        }
    }

    private fun readFile(context: Context): DebugMetricsRecord? {
        val file = metricsFile(context)
        if (!file.isFile) return null
        return DebugMetricsFile.decode(runCatching { file.readText() }.getOrNull())
    }

    private fun isDebuggable(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun buildTypeName(): String {
        val context = appContext ?: return UNKNOWN_BUILD_TYPE
        return if (isDebuggable(context)) DEBUG_BUILD_TYPE else RELEASE_BUILD_TYPE
    }

    /** release 构建的自检页不存在，构建类型文本仅作兜底。 */
    const val UNKNOWN_BUILD_TYPE: String = "未知"

    /** debug 构建标识。 */
    const val DEBUG_BUILD_TYPE: String = "debug"

    /** release 构建标识。 */
    const val RELEASE_BUILD_TYPE: String = "release"
}
