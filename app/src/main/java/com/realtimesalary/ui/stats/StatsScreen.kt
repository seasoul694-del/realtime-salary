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
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.realtimesalary.core.MoneyFormat
import com.realtimesalary.data.SalaryDefaults
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.StatsAggregator
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.MetricColumn
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.home.ScheduleHomeFormat
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.LocalDate
import java.time.ZoneId

/**
 * 统计页，对应计划书 4.4 的八项与 8.1、8.2、8.3。
 *
 * 数据来源：本页只读取账本快照 [AppState.ledger]，聚合交给
 * [StatsAggregator.aggregateWithSchedule]（实时会话与排期日记录相加，见设计文档 8.1），
 * 本页不写存储、不启动计时。
 *
 * 动画：每行条纹用 [Animatable] 从 0 缩放到 1，配合 `graphicsLayer` 的横向缩放与左锚点，
 * 只触发绘制不触发布局；缩放值只在 `graphicsLayer` 的绘制块里读取，文本不参与重组。
 *
 * 排期模式的每秒同步（设计文档 8.2）：墙钟来自 [AppState.wallClock]，由
 * `ui/RealTimeSalaryApp.kt` 里既有的 RESUMED 循环每秒推进一次，本页不新增第二个循环。
 * 本页只把墙钟的 [State] 对象往下传，不读它的值，读出值的只有三个叶子可组合项：
 * 今日行金额、月汇总卡的月合计与日均金额。其余内容（日期、星期、条纹槽、展开明细、其余行）
 * 都不读逐秒状态，内容与条纹动画一律不变，条纹仍由 [StatsPlaybackMemory] 按 `dayKey` 记忆
 * 保证不重播。
 */
@Composable
fun StatsScreen(app: AppState) {
    val ledger by app.ledger.collectAsState()
    // 每秒一帧的墙钟。这里只取 State 对象，不读它的值，所以本层不随每秒读数重组。
    val wallClock: State<Long> = app.wallClock.collectAsState()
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
        StatsAggregator.aggregateWithSchedule(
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
    // 行集合由基准聚合决定，不随每秒读数变化：排期启用当日保存配置会触发 S-2 结算并落一条
    // 当日记录，之后今日行才出现。在这之前若整月没有任何落盘记录，列表仍显示「本月还没有记录」，
    // 而月合计已按实时值增长。这是设计文档 8.2「不允许变化」一列的必然结果，
    // 不为了这一行再增加每秒变化的行集合判定。

    // ---------- 今日金额的每秒读数，设计文档 8.2 ----------
    val todayKey = today.toString()
    val todayDay = remember(stats, todayKey) { stats.days.firstOrNull { it.dayKey == todayKey } }
    val schedule = ledger?.schedule ?: WorkSchedule()
    val scheduleDays = ledger?.scheduleDays ?: emptyList()
    val rates = remember(settings, schedule) { ScheduleCalculator.ratesOrNull(settings, schedule) }
    val voided = remember(scheduleDays, today) { ScheduleHomeFormat.isVoided(scheduleDays, today) }
    val settledTodayAmount = remember(scheduleDays, today) {
        StatsFormat.settledScheduleAmount(scheduleDays, today)
    }
    // 今日不在当前查看的月份里时 todayDay 为 null，既不给实时金额也不替换已落盘金额，
    // 于是本月合计退化为基准聚合的合计，行为与 v0.1.0 一致。
    val baseTodayAmount = todayDay?.amount ?: 0.0
    val liveHourlyRate = if (todayDay == null) null else rates?.hourlyRate
    // 派生状态每秒只重算一次，今日行金额与月汇总卡的三个读数共用这一份结果。
    // lambda 内部读的是 wallClock 这个 State 的值，因此墙钟变化只会让它失效，不会重建它，
    // 依据设计文档 6.3 的 E-7 口径。
    val todayAmount: State<Double> = remember(
        schedule,
        liveHourlyRate,
        today,
        voided,
        baseTodayAmount,
        settledTodayAmount,
        zoneId,
        wallClock,
    ) {
        derivedStateOf {
            val live = StatsFormat.liveScheduleAmount(
                nowWallMs = wallClock.value,
                today = today,
                schedule = schedule,
                hourlyRate = liveHourlyRate,
                voided = voided,
                zoneId = zoneId,
            )
            StatsFormat.todayDisplayAmount(baseTodayAmount, settledTodayAmount, live)
        }
    }
    val otherDaysCents = remember(stats, todayKey) { StatsFormat.centsExcept(stats.days, todayKey) }
    // 月合计按 R-3 逐日取整后相加：除今日外各日的整数分加上今日按实时值取整的整数分。
    val monthTotalCents: State<Long> = remember(otherDaysCents, todayAmount) {
        derivedStateOf { StatsFormat.totalCents(otherDaysCents, StatsFormat.centsOf(todayAmount.value)) }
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
            SummaryCard(
                stats = stats,
                decimals = decimals,
                monthTotalCents = monthTotalCents,
            )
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
                    todayKey = todayKey,
                    todayAmount = todayAmount,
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
 *
 * 每秒变化的只有两个金额，依据排期计划书 5.5 第 2 点「重算只改变今日那一行的金额文本与
 * 月汇总卡的两个数字」：本月合计与日均金额。两者都由 [monthTotalCents] 算出，分别挂在
 * [MonthTotalText] 与 [DailyAverageColumn] 两个叶子可组合项里，本函数本身不读逐秒状态，
 * 因此每秒不会重组整张卡。
 *
 * 两者必须一起每秒更新，因为它们在 [StatsAggregator] 里是同一个除法关系：日均等于月合计
 * 除以出勤天数。只让合计变化而日均冻结，卡片上会出现「合计 2100、日均 500」这类自相矛盾的
 * 读数，依据设计文档 8.2 第 2 段（2026-12-11 由主人裁定）。
 *
 * 总工时、出勤天数与最高单日保持基准聚合值不动。这三项按设计文档 8.2 表不在每秒变化之列，
 * 只有在当日成为当月最高日这类数据驱动的一次性变化时才随账本更新。
 */
@Composable
private fun SummaryCard(
    stats: StatsAggregator.MonthStats,
    decimals: Int,
    monthTotalCents: State<Long>,
) {
    SectionCard(modifier = Modifier.padding(top = 8.dp)) {
        Text(text = "本月合计", style = AppType.Caption, color = AppColors.TextSecondary)
        MonthTotalText(monthTotalCents = monthTotalCents, decimals = decimals)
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
            DailyAverageColumn(
                monthTotalCents = monthTotalCents,
                attendanceDays = stats.attendanceDays,
                decimals = decimals,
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
 * 月汇总卡的「本月合计」金额，统计页第二个每秒重组的文本。
 *
 * 金额按 R-3 逐日取整后相加，本次读数是「除今日外各日的整数分 + 今日实时金额的整数分」。
 * 今日没有排期实时值时月合计等于基准聚合的合计，与 v0.1.0 逐位一致。
 */
@Composable
private fun MonthTotalText(monthTotalCents: State<Long>, decimals: Int) {
    Text(
        text = StatsFormat.money(StatsFormat.amountOfCents(monthTotalCents.value), decimals),
        style = AppType.MonthTotal,
        color = AppColors.Tiffany,
        modifier = Modifier.padding(top = 2.dp),
    )
}

/**
 * 月汇总卡的「日均金额」一列，统计页第三个每秒重组的读数。
 *
 * 分母是出勤天数，按设计文档 8.2 表不在每秒变化之列，因此本列只随分子（月合计）变化，
 * 与 [StatsAggregator.MonthStats.dailyAverageAmount] 同一口径。分子与分母的这个关系必须
 * 一起更新，否则同一张卡上会出现合计与日均互相矛盾的读数，理由见 [SummaryCard]。
 */
@Composable
private fun DailyAverageColumn(
    monthTotalCents: State<Long>,
    attendanceDays: Int,
    decimals: Int,
    modifier: Modifier,
) {
    val average = StatsFormat.dailyAverageOf(monthTotalCents.value, attendanceDays)
    MetricColumn(
        label = "日均金额",
        value = StatsFormat.money(average, decimals),
        modifier = modifier,
    )
}

/**
 * 4.4 第 3、4、5 项：单日一行，左侧日期星期，中间条纹槽，右侧金额。
 *
 * 槽高 10dp、圆角 4dp、槽色 #160D22；最高日条纹与金额用蒂芙尼绿，其余用主紫；
 * 金额为零只画空槽。
 *
 * 今日行与非今日行的区别只在右侧金额文本：今日行挂 [TodayAmountText]，它单独订阅逐秒读数；
 * 其余行是进入组合后就不再变化的普通 [Text]。本函数刻意不读 [todayAmount] 的值，也不把
 * 逐秒状态提升到本层，否则日期、星期、条纹槽与展开明细会跟着每秒重组，
 * 依据设计文档 6.3 的 E-7 口径。
 */
@Composable
private fun DayRow(
    day: StatsAggregator.DayStat,
    index: Int,
    decimals: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    memory: StatsPlaybackMemory,
    todayKey: String,
    todayAmount: State<Double>,
) {
    val isToday = day.dayKey == todayKey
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
            if (isToday) {
                TodayAmountText(
                    todayAmount = todayAmount,
                    highest = day.isHighest,
                    decimals = decimals,
                )
            } else {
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
        }
        if (expanded) {
            DayDetail(day = day, decimals = decimals)
        }
    }
}

/**
 * 今日行右侧的金额文本，统计页唯一每秒重组的金额文本，对应设计文档 8.2 与 E-7 口径。
 *
 * 只有本可组合项读 [todayAmount] 的值，因此每秒重组的范围就是这一个 [Text]。
 * 今日行金额按 R-2 先取整到分再格式化，与其他行的金额口径相同；金额为零时用弱文字色，
 * 不新增第四种颜色。蒂芙尼绿仍只用于本月合计与当月最高日两处，依据计划书 4.6.3。
 *
 * 本可组合项只读金额，不碰条纹：条纹的运行与缩放读取在 [AnimatedBar] 里，
 * 缩放值只在 `graphicsLayer` 的绘制块中读取，两者互不牵连。
 */
@Composable
private fun TodayAmountText(
    todayAmount: State<Double>,
    highest: Boolean,
    decimals: Int,
) {
    val cents = StatsFormat.centsOf(todayAmount.value)
    Text(
        text = StatsFormat.money(StatsFormat.amountOfCents(cents), decimals),
        style = AppType.CaptionTnum,
        color = when {
            highest -> AppColors.Tiffany
            cents > 0L -> AppColors.TextPrimary
            else -> AppColors.TextWeak
        },
        textAlign = TextAlign.End,
        modifier = Modifier.width(84.dp),
    )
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
