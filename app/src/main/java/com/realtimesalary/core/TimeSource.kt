package com.realtimesalary.core

import android.os.SystemClock
import kotlin.math.abs

/**
 * 一次双钟读数，对应计划书 3.8 的“单调时钟与墙钟双源”。
 *
 * [wallMs] 取自 `System.currentTimeMillis`，用户可以修改系统时间，因此它会前跳或回退。
 * [elapsedMs] 取自 `SystemClock.elapsedRealtime`，从设备开机起单调递增，不受改时间影响，
 * 但设备重启后归零。
 *
 * 两个字段必须在同一次读数内一起采集，漂移判断只用同一对读数内部的两个差值，
 * 不跨读数比较，避免把“采样间隔”误算成“时钟漂移”。
 */
data class ClockReading(
    val wallMs: Long,
    val elapsedMs: Long,
)

/**
 * 双钟来源。生产实现是 [AndroidTimeSource]，纯 JVM 测试用手动推进的实现。
 */
fun interface TimeSource {
    fun read(): ClockReading
}

/**
 * 生产实现：墙钟取 `System.currentTimeMillis`，单调时钟取 `SystemClock.elapsedRealtime`。
 */
class AndroidTimeSource : TimeSource {
    override fun read(): ClockReading = ClockReading(
        wallMs = System.currentTimeMillis(),
        elapsedMs = SystemClock.elapsedRealtime(),
    )
}

/**
 * 时长结算与时钟异常判定，对应计划书 3.8 的三条规则：
 *
 * 1. 时长以单调时钟为准。墙钟回拨或前跳都不改变 [Duration.durationMs]。
 * 2. 单调时钟与墙钟的差值漂移超过 5 分钟时给出提示，但时长仍按单调时钟。
 * 3. 设备重启后单调时钟归零或小于上次读数，改用墙钟差值计算时长。
 *
 * 本对象只做纯计算，不持有状态，因此可以整个跑在纯 JVM 单元测试里。
 */
object ClockGuard {

    /** 3.8 节：漂移阈值，5 分钟。 */
    const val DRIFT_THRESHOLD_MS: Long = 5L * 60L * 1000L

    /** 3.8 节：系统时间被回拨或前拨超过阈值时的提示原文。 */
    const val DRIFT_WARNING: String = "系统时间与单调时钟相差超过 5 分钟，时长以单调时钟为准"

    /** 3.8 节：检测到设备重启时的提示原文。 */
    const val REBOOT_WARNING: String = "检测到设备重启，时长改用墙钟差值估算"

    /** 时长基准。 */
    enum class Basis {
        /** 单调时钟差值，正常情况。 */
        MONOTONIC,

        /** 墙钟差值，仅在检测到设备重启时使用。 */
        WALL_CLOCK,
    }

    /**
     * 从锚点到当前时刻的时长结算结果。
     *
     * @property durationMs 结算出的时长，永不为负。
     * @property basis 实际使用的时长基准。
     * @property driftMs 单调时钟差值与墙钟差值之差的绝对值；重启时无法比较，记为 0。
     * @property rebootDetected 是否检测到设备重启。
     */
    data class Duration(
        val durationMs: Long,
        val basis: Basis,
        val driftMs: Long,
        val rebootDetected: Boolean,
    ) {
        /** 需要提示用户的文案，null 表示无需提示。 */
        val warning: String?
            get() = when {
                rebootDetected -> REBOOT_WARNING
                driftMs > DRIFT_THRESHOLD_MS -> DRIFT_WARNING
                else -> null
            }
    }

    /**
     * 3.8 节：单调时钟读数比锚点小，或归零，都视为设备重启。
     *
     * `elapsedRealtime` 只在设备重启后归零，正常使用期间不会减小，
     * 所以“当前读数小于锚点”是重启的充分判据。
     */
    fun isRebooted(anchor: ClockReading, now: ClockReading): Boolean =
        now.elapsedMs < anchor.elapsedMs || (anchor.elapsedMs > 0L && now.elapsedMs == 0L)

    /**
     * 结算锚点到当前时刻的时长。
     *
     * 重启时改用墙钟差值；墙钟若同时被回拨，差值可能为负，此时按 0 处理，
     * 不产生负时长。未重启时一律用单调时钟差值，墙钟只参与漂移判断。
     */
    fun durationSince(anchor: ClockReading, now: ClockReading): Duration {
        val wallDelta = now.wallMs - anchor.wallMs
        val elapsedDelta = now.elapsedMs - anchor.elapsedMs
        if (isRebooted(anchor, now)) {
            return Duration(
                durationMs = wallDelta.coerceAtLeast(0L),
                basis = Basis.WALL_CLOCK,
                driftMs = 0L,
                rebootDetected = true,
            )
        }
        return Duration(
            durationMs = elapsedDelta.coerceAtLeast(0L),
            basis = Basis.MONOTONIC,
            driftMs = abs(wallDelta - elapsedDelta),
            rebootDetected = false,
        )
    }
}
