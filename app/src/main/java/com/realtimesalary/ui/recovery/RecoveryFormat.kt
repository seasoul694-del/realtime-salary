package com.realtimesalary.ui.recovery

import com.realtimesalary.data.LedgerLoad
import com.realtimesalary.data.LedgerSource
import com.realtimesalary.domain.HeartbeatStatus
import com.realtimesalary.domain.RecoveryDecision
import com.realtimesalary.domain.RecoveryInfo
import com.realtimesalary.domain.RecoveryOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 6.2 恢复对话框与 6.3 存储回退提示的文案，纯 JVM 可测。
 *
 * 所有时间都按设备本地时区格式化，时长一律 HH:MM:SS，金额不在这里处理。
 * 文案口径与 6.2、6.3 的原文对应，不在界面层另造规则。
 */
object RecoveryFormat {

    private val CLOCK_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss", Locale.ROOT)

    /** 6.2 对话框标题。 */
    const val RECOVERY_TITLE: String = "发现未结束的计时"

    /** 6.3 主账本损坏、从备份恢复时的标题。 */
    const val STORAGE_BACKUP_TITLE: String = "账本已从备份恢复"

    /** 6.3 主账本与备份都损坏、按默认设置重建时的标题。 */
    const val STORAGE_REBUILT_TITLE: String = "账本损坏，已按默认设置重建"

    /** 存储提示的确认按钮文案。6.3 的“回退并提示”只做告知，不需要用户二选一。 */
    const val STORAGE_ACKNOWLEDGE: String = "知道了"

    /** 按设备本地时区输出 MM-dd HH:mm:ss。 */
    fun clock(wallMs: Long, zoneId: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).format(CLOCK_FORMATTER)

    /** 毫秒转 HH:MM:SS，向下取整到秒，负数按 0 处理。 */
    fun duration(durationMs: Long): String {
        val totalSeconds = durationMs.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    /**
     * 6.2 的正文：按 [HeartbeatStatus] 分四种说法。
     *
     * 有效心跳给出已保存时长与最后心跳时间，并说明两种结算口径；
     * 三种异常只说明无法确认时长，并提示只能“改为现在”或“丢弃”。
     */
    fun recoveryMessage(
        recovery: RecoveryInfo,
        decision: RecoveryDecision,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val recorded = duration(recovery.recordedElapsedMs)
        // 2026-12-20：暂停态被关闭时暂停前的工作已完整落盘，不按心跳状态分四种说法。
        if (recovery.paused) {
            return buildString {
                append("上次计时在暂停状态下被关闭，暂停前已记录 $recorded 的工时，暂停期间不计入。\n")
                append("继续计时会从现在开始新的分段；结束本次则保留已记录的工时。")
            }
        }
        return when (decision.status) {
            HeartbeatStatus.VALID -> buildString {
                append("上次计时没有正常结束，已按最后一次心跳保存 $recorded 的工时。\n")
                append("最后心跳：${clock(recovery.lastHeartbeatWallMs, zoneId)}。\n")
                append("按建议时间结算即结束时间取最后心跳时间；改为现在则按当前时间结算。")
            }

            HeartbeatStatus.IN_FUTURE -> buildString {
                append("最后心跳时间（${clock(recovery.lastHeartbeatWallMs, zoneId)}）晚于当前时间，")
                append("无法确认实际时长。\n只能改为现在，或丢弃本次记录。")
            }

            HeartbeatStatus.EXPIRED -> buildString {
                append("最后心跳时间（${clock(recovery.lastHeartbeatWallMs, zoneId)}）距今超过 24 小时，")
                append("无法确认实际时长。\n只能改为现在，或丢弃本次记录。")
            }

            HeartbeatStatus.MISSING -> buildString {
                append("没有可用的心跳记录，无法确认实际时长。\n")
                append("只能改为现在，或丢弃本次记录。")
            }
        }
    }

    /** 6.2 的选项文案；2026-12-20 新增暂停态的「继续计时」与「结束本次」。 */
    fun optionLabel(option: RecoveryOption): String = when (option) {
        RecoveryOption.SETTLE_AT_SUGGESTED -> "按建议时间结算"
        RecoveryOption.SETTLE_AT_NOW -> "改为现在"
        RecoveryOption.RESUME -> "继续计时"
        RecoveryOption.END_PAUSED -> "结束本次"
        RecoveryOption.DISCARD -> "丢弃本次"
    }

    /** 选项下方的说明文案，写清该选项会做什么。 */
    fun optionDescription(
        decision: RecoveryDecision,
        option: RecoveryOption,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String = when (option) {
        RecoveryOption.SETTLE_AT_SUGGESTED -> {
            val end = decision.suggestedEndWallMs
            if (end == null) "结束时间取最后心跳时间" else "结束时间 ${clock(end, zoneId)}"
        }

        // 2026-12-19 修复：心跳异常时引擎只改结束时间、不补时长（SessionEngine.finishRecovery 的
        // extendToEnd），说明文字要与实际行为一致，此前统一写成「最后心跳到当前时间计入本次」。
        RecoveryOption.SETTLE_AT_NOW ->
            if (decision.suggestedEndWallMs == null) {
                "按当前时间结束，只保留已记录的工时，最后心跳之后的时间不计入"
            } else {
                "按当前时间结束，最后心跳到当前时间计入本次"
            }

        RecoveryOption.RESUME -> "从现在开始新的分段，暂停期间不计入工时"
        RecoveryOption.END_PAUSED -> "结束时间取暂停时刻，保留已记录的工时"
        RecoveryOption.DISCARD -> "删除这次会话，不计入统计"
    }

    /**
     * 6.3 与任务书第 4 条：什么时候需要提示存储回退。
     *
     * 首次启动没有数据可损坏，不提示；来源是主账本时不提示（结构修复的提示只写日志）；
     * 来源是备份或默认重建时提示用户。
     */
    fun shouldPrompt(load: LedgerLoad): Boolean =
        !load.firstLaunch && load.source != LedgerSource.PRIMARY

    /** 存储回退提示的标题。 */
    fun storageTitle(source: LedgerSource): String = when (source) {
        LedgerSource.BACKUP -> STORAGE_BACKUP_TITLE
        LedgerSource.DEFAULT -> STORAGE_REBUILT_TITLE
        LedgerSource.PRIMARY -> STORAGE_BACKUP_TITLE
    }

    /**
     * 存储回退提示的正文：先说明结论，再列最多 3 条引擎给出的回退原因，
     * 避免异常原文过长把对话框撑出屏幕。
     */
    fun storageMessage(source: LedgerSource, warnings: List<String>): String {
        val head = when (source) {
            LedgerSource.BACKUP -> "主账本无法读取，已回退到上一次完整写入的备份账本（6.3）。"
            LedgerSource.DEFAULT -> "主账本与备份账本都无法读取，已按默认设置重建账本（6.3）。"
            LedgerSource.PRIMARY -> "账本读取正常。"
        }
        val details = warnings.filter { it.isNotBlank() }.take(3)
        return (listOf(head) + details).joinToString("\n")
    }
}
