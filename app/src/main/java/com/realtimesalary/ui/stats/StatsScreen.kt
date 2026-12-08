package com.realtimesalary.ui.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.SessionController
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.MetricColumn
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.LocalDate
import java.time.ZoneId

/**
 * 统计页，对应计划书 4.4 的八项与 8.1、8.2、8.3。
 *
 * 数据来源：本页只读取账本快照 [SessionController.ledger]，聚合交给
 * [StatsAggregator]，本页不写存储、不启动计时。
 *
 * 动画：每行条纹用 [Animatable] 从 0 缩放到 1，配合 `graphicsLayer` 的横向缩放与左锚点，
 * 只触发绘制不触发布局；缩放值只在 `graphicsLayer` 的绘制块里读取，文本不参与重组。
 */
@Composable
fun StatsScreen() {
    val context = LocalContext.current
    val controller = remember(context) { SessionController.getInstance(context) }
    val ledger by controller.ledger.collectAsState()
    val settings = ledger?.settings ?: SalaryDefaults.settings
    val decimals = remember(settings) {
        val rates = (RateCalculator.validate(settings) as? RateCalculator.SettingsValidation.Accepted)?.rates
        rates?.decimals ?: MoneyFormat.MIN_DECIMALS
    }
    val zoneId = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now() }
    var year by rememberSaveable { mutableIntStateOf(today.year) }
    var month by rememberSaveable { mutableIntStateOf(today.monthValue) }
    var expandedDayKey by rememberSaveable { mutableStateOf<String?>(null) }
    val playbackMemory = remember { sharedPlaybackMemory }
    val period = StatsFormat.MonthPeriod(year, month)
    val stats = remember(ledger, year, month, zoneId) {
        StatsAggregator.aggregate(
            ledger = ledger ?: SalaryDefaults.ledger,
            year = year,
            month = month,
            zoneId = zoneId,
        )
    }
    // 4.4 第 3 项：当月只列到今天，今天在最上方；过去的月份列满整月。
    val visibleDays = remember(stats, period, today) {
        StatsFormat.visibleDays(stats.days, period, today)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
    ) {
        item(key = "month-switcher") {
            MonthSwitcher(
                period = period,
                onPrevious = {
                    val previous = period.previous()
                    year = previous.year
                    month = previous.month
                    expandedDayKey = null
                },
                onNext = {
                    val next = period.next()
                    year = next.year
                    month = next.month
                    expandedDayKey = null
                },
            )
        }
        item(key = "summary") {
            SummaryCard(stats = stats, decimals = decimals)
        }
        item(key = "gap") { Spacer(modifier = Modifier.height(12.dp)) }
        if (!stats.hasRecords) {
            item(key = "empty") {
                Text(
                    text = "本月还没有记录",
                    style = AppType.Body,
                    color = AppColors.TextWeak,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        } else {
            itemsIndexed(
                items = visibleDays,
                key = { _, day -> day.dayKey },
            ) { index, day ->
                DayRow(
                    day = day,
                    index = index,
                    decimals = decimals,
                    expanded = expandedDayKey == day.dayKey,
                    onToggle = {
                        expandedDayKey = if (expandedDayKey == day.dayKey) null else day.dayKey
                    },
                    memory = playbackMemory,
                )
            }
        }
    }
}

/**
 * 4.4 第 1 项：月份切换，左箭头、年月、右箭头。
 */
@Composable
private fun MonthSwitcher(
    period: StatsFormat.MonthPeriod,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArrowButton(glyph = "◀", onClick = onPrevious)
        Text(
            text = StatsFormat.monthLabel(period),
            style = AppType.Title,
            color = AppColors.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        ArrowButton(glyph = "▶", onClick = onNext)
    }
}

/** 月份切换的箭头按钮，40dp 触摸区域，箭头字形用 15sp 正文样式。 */
@Composable
private fun ArrowButton(glyph: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(percent = 50))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = glyph, style = AppType.Body, color = AppColors.TextSecondary)
    }
}

/**
 * 4.4 第 2 项：月汇总卡五项。
 *
 * 本月合计使用 4.6.4 的 40sp Bold tnum，颜色为 4.6.3 允许的蒂芙尼绿第一处；
 * 总工时、出勤天数、日均金额三列，分隔线下是最高单日。
 */
@Composable
private fun SummaryCard(stats: StatsAggregator.MonthStats, decimals: Int) {
    SectionCard(modifier = Modifier.padding(top = 8.dp)) {
        Text(text = "本月合计", style = AppType.Caption, color = AppColors.TextSecondary)
        Text(
            text = StatsFormat.money(stats.totalAmount, decimals),
            style = AppType.MonthTotal,
            color = AppColors.Tiffany,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            MetricColumn(
                label = "总工时",
                value = StatsFormat.hoursMinutes(stats.totalDurationMs),
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "出勤天数",
                value = "${stats.attendanceDays} 天",
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "日均金额",
                value = StatsFormat.money(stats.dailyAverageAmount, decimals),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Hairline()
        Spacer(modifier = Modifier.height(10.dp))
        val highest = stats.highestDay
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(text = "最高单日", style = AppType.Caption, color = AppColors.TextSecondary)
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = if (highest == null) {
                    "—"
                } else {
                    "${StatsFormat.dateShort(highest.date)}  ${StatsFormat.money(highest.roundedAmount, decimals)}"
                },
                style = AppType.CaptionTnum,
                color = if (highest == null) AppColors.TextSecondary else AppColors.TextPrimary,
            )
        }
    }
}

/**
 * 4.4 第 3、4、5 项：单日一行，左侧日期星期，中间条纹槽，右侧金额。
 *
 * 槽高 10dp、圆角 4dp、槽色 #160D22；最高日条纹与金额用蒂芙尼绿，其余用主紫；
 * 金额为零只画空槽。
 */
@Composable
private fun DayRow(
    day: StatsAggregator.DayStat,
    index: Int,
    decimals: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    memory: StatsPlaybackMemory,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = StatsFormat.dateShort(day.date),
                style = AppType.Caption,
                color = AppColors.TextSecondary,
                modifier = Modifier.width(84.dp),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(StatsSpec.BAR_HEIGHT_DP.dp)
                    .clip(RoundedCornerShape(StatsSpec.BAR_CORNER_DP.dp))
                    .background(AppColors.CardHighlight),
            ) {
                if (day.hasAmount) {
                    AnimatedBar(
                        dayKey = day.dayKey,
                        fraction = day.barFraction,
                        highest = day.isHighest,
                        index = index,
                        memory = memory,
                    )
                }
            }
            Text(
                text = StatsFormat.money(day.roundedAmount, decimals),
                style = AppType.CaptionTnum,
                color = when {
                    day.isHighest -> AppColors.Tiffany
                    day.hasAmount -> AppColors.TextPrimary
                    else -> AppColors.TextWeak
                },
                textAlign = TextAlign.End,
                modifier = Modifier.width(84.dp),
            )
        }
        if (expanded) {
            DayDetail(day = day, decimals = decimals)
        }
    }
}

/**
 * 8.3 的条纹生长动画。
 *
 * 宽度比例在布局阶段固定为 [fraction]，动画只改 `graphicsLayer` 的横向缩放，
 * 因此每帧只重绘这一层，不触发重新测量与文本重组。
 *
 * 触发时机由 [StatsPlaybackMemory] 决定：第一次进入组合时从 0 开始播放，
 * 滚出视口再回来或切回看过的月份时直接以最终比例显示。
 */
@Composable
private fun AnimatedBar(
    dayKey: String,
    fraction: Float,
    highest: Boolean,
    index: Int,
    memory: StatsPlaybackMemory,
) {
    val animate = remember(dayKey) { memory.begin(dayKey) }
    val scale = remember(dayKey) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(dayKey) {
        if (animate) {
            scale.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = StatsSpec.ROW_DURATION_MS,
                    delayMillis = index * StatsSpec.STAGGER_DELAY_MS,
                    easing = StatsSpec.EASING,
                ),
            )
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth(fraction)
            .height(StatsSpec.BAR_HEIGHT_DP.dp)
            .graphicsLayer {
                scaleX = scale.value
                transformOrigin = StatsSpec.LEFT_ANCHOR
            }
            .clip(RoundedCornerShape(StatsSpec.BAR_CORNER_DP.dp))
            .background(if (highest) AppColors.Tiffany else AppColors.PurplePrimary),
    )
}

/**
 * 4.4 第 7 项：展开当天的分段明细，显示每段的起止时间、倍率与金额。
 *
 * 跨零点的分段在 [StatsAggregator] 里已按当天裁剪，这里直接显示裁剪后的起止时间。
 */
@Composable
private fun DayDetail(day: StatsAggregator.DayStat, decimals: Int) {
    val zoneId = remember { ZoneId.systemDefault() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Card)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (day.segments.isEmpty()) {
            Text(text = "当天没有会话明细", style = AppType.Caption, color = AppColors.TextWeak)
            return@Column
        }
        day.segments.forEachIndexed { index, segment ->
            if (index > 0) {
                Spacer(modifier = Modifier.height(6.dp))
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                Text(
                    text = StatsFormat.timeRange(segment.startWallMs, segment.endWallMs, zoneId),
                    style = AppType.CaptionTnum,
                    color = AppColors.TextSecondary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = StatsFormat.multiplierText(segment.multiplier),
                    style = AppType.Caption,
                    color = AppColors.PurpleLight,
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = StatsFormat.money(segment.amount, decimals),
                    style = AppType.CaptionTnum,
                    color = AppColors.TextPrimary,
                )
            }
        }
    }
}

/**
 * 进程内共享的播放记忆：同一天在本次进程里只播放一次条纹动画。
 *
 * 放在文件级而不用 `remember`，是为了让切到首页再回统计页时不重播；
 * 只有首次进入统计页时可见的行会播放，后续滚动进入的行各自播放一次。
 */
private val sharedPlaybackMemory = StatsPlaybackMemory()
