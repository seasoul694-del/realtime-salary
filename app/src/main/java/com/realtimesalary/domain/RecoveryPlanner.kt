package com.realtimesalary.domain

/**
 * 6.2 节恢复对话框提供的处理方式。
 *
 * 2026-12-20 新增暂停态被关闭时的两个选项 [RESUME] 与 [END_PAUSED]：
 * 暂停时的工作已完整落盘，既不补时长，也允许直接接着计时。
 */
enum class RecoveryOption {
    /** 按建议时间结算：结束时间取最后心跳时间。 */
    SETTLE_AT_SUGGESTED,

    /** 改为现在：按当前时间结算，心跳有效时把最后心跳到当前时间计入会话。 */
    SETTLE_AT_NOW,

    /** 暂停态专用：继续计时，从现在开启新分段，暂停期间不计入。 */
    RESUME,

    /** 暂停态专用：结束本次，结束时间取暂停时刻，保留已记录的工时。 */
    END_PAUSED,

    /** 丢弃本次：删除该会话。 */
    DISCARD,
}

/**
 * 6.2 节对最后心跳时间的四类判定。
 *
 * 判定口径（6.2 原文）：最后心跳时间“在当前时间之前且不超过 24 小时”为有效；
 * “在未来或超过 24 小时”为异常。这里把“没有心跳记录”单列为 [MISSING]，
 * 它同样属于异常，只提供“改为现在”与“丢弃”。
 */
enum class HeartbeatStatus {
    /** 早于当前时间且不超过 24 小时，建议结束时间可用。 */
    VALID,

    /** 晚于当前时间，属异常。 */
    IN_FUTURE,

    /** 距今超过 24 小时，属异常。 */
    EXPIRED,

    /** 没有心跳记录（lastHeartbeatWallMs 小于等于 0），属异常。 */
    MISSING,
}

/**
 * 一次恢复的决策结果，供对话框与结算动作共用。
 *
 * @property options 应显示的选项，顺序即界面顺序：运行态心跳有效时三项（按建议时间结算、改为现在、丢弃），
 *   异常时两项（改为现在、丢弃）；暂停态被关闭时固定三项（继续计时、结束本次、丢弃）。
 * @property suggestedEndWallMs 建议结束时间，异常时为 null。
 * @property nowWallMs 判定所用的“当前时间”，即引擎检测到恢复的时刻。
 * @property paused 会话被关闭时是否处于暂停态；为 true 时 [options] 使用暂停态的三项。
 */
data class RecoveryDecision(
    val status: HeartbeatStatus,
    val options: List<RecoveryOption>,
    val suggestedEndWallMs: Long?,
    val lastHeartbeatWallMs: Long,
    val nowWallMs: Long,
    val paused: Boolean = false,
) {
    /** 是否提供“按建议时间结算”。 */
    val allowsSuggested: Boolean
        get() = RecoveryOption.SETTLE_AT_SUGGESTED in options
}

/**
 * 6.2 节启动恢复的决策逻辑，纯函数，不读写存储、不取系统时间。
 *
 * 引擎在 [SessionEngine.initialize] 检测到未结束会话时已经算过一次建议结束时间；
 * 本对象用同一口径把“应显示哪几个选项、每个选项的结束时间是什么”重新表述一遍，
 * 让对话框与纯 JVM 测试共用一组判断，不在界面层复制 24 小时常量。
 */
object RecoveryPlanner {

    /** 24 小时窗口，直接引用引擎里的常量，避免两处常量漂移。 */
    const val WINDOW_MS: Long = SessionEngine.RECOVERY_WINDOW_MS

    /**
     * 6.2 节的心跳有效性判定。
     *
     * 边界按原文取“不超过 24 小时”与“早于当前时间”：恰好 24 小时算有效，
     * 恰好等于当前时间也算有效（实际采集里两者相等说明心跳就在此刻写入）。
     */
    fun heartbeatStatus(lastHeartbeatWallMs: Long, nowWallMs: Long): HeartbeatStatus = when {
        lastHeartbeatWallMs <= 0L -> HeartbeatStatus.MISSING
        lastHeartbeatWallMs > nowWallMs -> HeartbeatStatus.IN_FUTURE
        nowWallMs - lastHeartbeatWallMs > WINDOW_MS -> HeartbeatStatus.EXPIRED
        else -> HeartbeatStatus.VALID
    }

    /**
     * 生成恢复决策。
     *
     * 默认取 [RecoveryInfo.observedAtWallMs] 作为“当前时间”，即引擎检测到恢复的时刻，
     * 与引擎已经算出的建议结束时间保持同一参照，避免对话框久开后判定漂移。
     */
    fun decide(
        recovery: RecoveryInfo,
        nowWallMs: Long = recovery.observedAtWallMs,
    ): RecoveryDecision {
        val status = heartbeatStatus(recovery.lastHeartbeatWallMs, nowWallMs)
        val suggested = if (status == HeartbeatStatus.VALID) {
            recovery.lastHeartbeatWallMs
        } else {
            null
        }
        // 2026-12-20：暂停态被关闭时，暂停前的工作已完整落盘，心跳状态不再决定选项：
        // 提供「继续计时」「结束本次」「丢弃本次」，不提供会把暂停时长计成工时的「改为现在」。
        val options = when {
            recovery.paused -> listOf(
                RecoveryOption.RESUME,
                RecoveryOption.END_PAUSED,
                RecoveryOption.DISCARD,
            )

            status == HeartbeatStatus.VALID -> listOf(
                RecoveryOption.SETTLE_AT_SUGGESTED,
                RecoveryOption.SETTLE_AT_NOW,
                RecoveryOption.DISCARD,
            )

            else -> listOf(RecoveryOption.SETTLE_AT_NOW, RecoveryOption.DISCARD)
        }
        return RecoveryDecision(
            status = status,
            options = options,
            suggestedEndWallMs = suggested,
            lastHeartbeatWallMs = recovery.lastHeartbeatWallMs,
            nowWallMs = nowWallMs,
            paused = recovery.paused,
        )
    }

    /**
     * 某个选项对应的结束时间，用于界面文案与测试断言；[RecoveryOption.DISCARD] 与
     * [RecoveryOption.RESUME] 没有结束时间，返回 null。
     *
     * 注意这里只描述“结束时间”，丢弃时不写结束时间，删除整个会话。
     * [RecoveryOption.END_PAUSED] 的结束时间是暂停时刻，即停时写入的最后心跳时间。
     */
    fun endWallMsFor(decision: RecoveryDecision, option: RecoveryOption): Long? = when (option) {
        RecoveryOption.SETTLE_AT_SUGGESTED -> decision.suggestedEndWallMs
        RecoveryOption.SETTLE_AT_NOW -> decision.nowWallMs
        RecoveryOption.RESUME -> null
        RecoveryOption.END_PAUSED -> decision.lastHeartbeatWallMs.takeIf { it > 0L }
        RecoveryOption.DISCARD -> null
    }
}
