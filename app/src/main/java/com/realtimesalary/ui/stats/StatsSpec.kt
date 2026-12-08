package com.realtimesalary.ui.stats

import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.Easing
import androidx.compose.ui.graphics.TransformOrigin

/**
 * 统计页的规格常量，把 4.4 第 3 至 5 项与 8.3 的全部数值集中到一处，便于逐项核对与单元测试。
 *
 * 8.3 的五项参数：
 * - 单行生长时长 [ROW_DURATION_MS] 500 毫秒；
 * - 相邻行起始延迟 [STAGGER_DELAY_MS] 25 毫秒；
 * - 缓动曲线 [EASING] 为 EaseOutCubic；
 * - 生长方向从左向右，锚点 [LEFT_ANCHOR] 取左边中点；
 * - 触发时机由 [StatsPlaybackMemory] 保证只在行首次进入组合时播放。
 *
 * 4.4 的条纹几何：
 * - 槽高 [BAR_HEIGHT_DP] 10dp，圆角 [BAR_CORNER_DP] 4dp；
 * - 槽色与前景色在界面层取 4.6.2 的卡片高亮与主紫、蒂芙尼绿；
 * - 单月最多 [MAX_ROWS] 行。
 */
object StatsSpec {

    /** 8.3：单行生长时长，单位毫秒。 */
    const val ROW_DURATION_MS: Int = 500

    /** 8.3：相邻行起始延迟，单位毫秒。 */
    const val STAGGER_DELAY_MS: Int = 25

    /** 8.3：缓动曲线 EaseOutCubic。 */
    val EASING: Easing = EaseOutCubic

    /** 8.3：从左向右生长，锚点为行的左侧中点。 */
    val LEFT_ANCHOR: TransformOrigin = TransformOrigin(pivotFractionX = 0f, pivotFractionY = 0.5f)

    /** 4.4 第 4 项：槽高 10dp。 */
    const val BAR_HEIGHT_DP: Int = 10

    /** 4.4 第 4 项：圆角 4dp。 */
    const val BAR_CORNER_DP: Int = 4

    /** 4.4 第 3 项与 8.4：一个月最多 31 行。 */
    const val MAX_ROWS: Int = 31
}

/**
 * 条纹播放记忆，保证 8.3 的“行首次进入组合时触发；滚出视口再回来不重复播放”。
 *
 * 判定放在组合之外：LazyColumn 把滚出视口的行移出组合后，再次滚回来会重新执行组合，
 * 此时 [begin] 返回 false，条纹直接以最终比例显示，不再播放动画。
 *
 * 以日期字符串为键，因此切换月份后新行会播放，切回看过的月份不再重播。
 * 每个实例只应被同一个统计页持有；测试可以直接 new 一个新实例。
 */
class StatsPlaybackMemory {

    private val played = mutableSetOf<String>()

    /**
     * 声明某一行开始播放。
     *
     * @return true 表示这是该行第一次进入组合，需要播放动画；false 表示已经播放过。
     */
    @Synchronized
    fun begin(dayKey: String): Boolean = played.add(dayKey)

    /** 该行是否已经播放过，用于测试与诊断。 */
    @Synchronized
    fun hasPlayed(dayKey: String): Boolean = dayKey in played

    /** 已经播放过的行数。 */
    @Synchronized
    fun playedCount(): Int = played.size

    /** 清空记忆，仅供测试与调试使用。 */
    @Synchronized
    fun clear() {
        played.clear()
    }
}
