package com.realtimesalary.ui.settings

import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.Ledger
import com.realtimesalary.data.WorkSession
import com.realtimesalary.domain.RateCalculator
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * CSV 导出，列定义严格按计划书 7.4：
 * 日期、会话开始时间、会话结束时间、分段序号、分段开始时间、分段时长（分钟）、时薪、倍率、分段金额、会话金额。
 *
 * 本对象只做纯文本生成，不接触文件与 Android，便于单元测试固定列顺序与格式；
 * 写文件与调用系统分享见 [CsvShare]。
 *
 * 格式约定，计划书未写明处在此固定：
 * - 编码 UTF-8 带 BOM，行尾 CRLF，保证 Excel 直接打开中文表头不乱码；
 * - 日期为 yyyy-MM-dd，取分段开始时刻的本地日期，与 8.1“按设备本地时区切分日期”一致；
 * - 时间为 HH:mm:ss，未结束会话的结束时间写“进行中”；
 * - 分段时长（分钟）保留 2 位小数，即精确到 0.6 秒；
 * - 金额小数位取当前显示的 d 位，与界面读数一致，不做额外取整；
 * - 含逗号、双引号或换行的字段按 RFC 4180 加引号转义。
 */
object CsvExport {

    /** 7.4 规定的十个列名，顺序不得调整。 */
    val LEDGER_HEADERS: List<String> = listOf(
        "日期",
        "会话开始时间",
        "会话结束时间",
        "分段序号",
        "分段开始时间",
        "分段时长（分钟）",
        "时薪",
        "倍率",
        "分段金额",
        "会话金额",
    )

    /** UTF-8 BOM，Excel 识别中文表头用。 */
    const val BOM: String = "\uFEFF"

    /** RFC 4180 行尾。 */
    const val EOL: String = "\r\n"

    private val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    /**
     * 生成账本 CSV，每个分段一行。
     *
     * @param decimals 金额显示小数位 d，来自 3.6 的自适应或手动覆盖。
     */
    fun buildLedgerCsv(
        ledger: Ledger,
        zoneId: ZoneId,
        decimals: Int,
    ): String {
        val builder = StringBuilder()
        builder.append(BOM)
        builder.append(line(LEDGER_HEADERS))
        builder.append(EOL)
        val sessions = ledger.sessions.sortedBy { it.startWallMs }
        for (workSession in sessions) {
            appendSession(builder, workSession, zoneId, decimals)
        }
        return builder.toString()
    }

    private fun appendSession(
        builder: StringBuilder,
        session: WorkSession,
        zoneId: ZoneId,
        decimals: Int,
    ) {
        val sessionAmount = RateCalculator.sessionAmount(session.segments)
        val sessionStartText = timeText(session.startWallMs, zoneId)
        val sessionEndText = session.endWallMs?.let { timeText(it, zoneId) } ?: IN_PROGRESS
        session.segments.forEachIndexed { index, segment ->
            val segmentStart = Instant.ofEpochMilli(segment.startWallMs).atZone(zoneId)
            val durationMinutes = segment.durationMs / 60_000.0
            builder.append(
                line(
                    listOf(
                        segmentStart.toLocalDate().format(DATE_FORMAT),
                        sessionStartText,
                        sessionEndText,
                        (index + 1).toString(),
                        segmentStart.toLocalTime().format(TIME_FORMAT),
                        String.format(Locale.ROOT, "%.2f", durationMinutes),
                        MoneyFormat.format(segment.hourlyRate, decimals),
                        String.format(Locale.ROOT, "%.1f", segment.multiplier),
                        MoneyFormat.format(RateCalculator.segmentAmount(segment), decimals),
                        MoneyFormat.format(sessionAmount, decimals),
                    ),
                ),
            )
            builder.append(EOL)
        }
    }

    /** 把一行字段拼成 CSV 行，字段依次转义并用逗号连接。 */
    fun line(values: List<String>): String = values.joinToString(",") { field(it) }

    /** RFC 4180 字段转义：含逗号、双引号、回车或换行时加引号，内部双引号翻倍。 */
    fun field(value: String): String {
        val needsQuoting = value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }
        if (!needsQuoting) return value
        return "\"" + value.replace("\"", "\"\"") + "\""
    }

    private fun timeText(wallMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalTime().format(TIME_FORMAT)

    /** 未结束会话在 CSV 中的结束时间占位文案。 */
    const val IN_PROGRESS: String = "进行中"
}
