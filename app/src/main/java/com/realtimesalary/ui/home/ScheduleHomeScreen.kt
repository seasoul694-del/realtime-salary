package com.realtimesalary.ui.home

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.realtimesalary.R
import com.realtimesalary.data.SalarySettings
import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.data.WorkSchedule
import com.realtimesalary.domain.RateCalculator
import com.realtimesalary.domain.ScheduleCalculator
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.ui.AppState
import com.realtimesalary.ui.HomeStructure
import com.realtimesalary.ui.components.Hairline
import com.realtimesalary.ui.components.MetricColumn
import com.realtimesalary.ui.components.MultiplierChip
import com.realtimesalary.ui.components.MultiplierTag
import com.realtimesalary.ui.components.PrimaryActionButton
import com.realtimesalary.ui.components.SectionCard
import com.realtimesalary.ui.theme.AppColors
import com.realtimesalary.ui.theme.AppType
import java.time.LocalDate
import java.time.ZoneId

/**
 * 排期首页，对应排期计划书 6.3 表的十项与设计文档 6.1 表的十项。
 *
 * 与实时页的三个关键区别：
 * 1. 数据来源。实时页读「已跑多久」，排期页只读「当前墙钟 + 排期配置」，两者都是已知量，
 *    因此进程重启后能算出完全相同的值，不需要心跳，见设计文档 4.1。
 * 2. 操作按钮行。排期页没有开始、暂停、结束三个操作，第 8 项是纯状态行，
 *    也不提供「结束今日」出口，依据裁决 E-3、E-8 与设计文档 5.5 第 3、4 条。
 * 3. 金额逐秒重算。每秒由墙钟一次算出，不逐秒累加，依据设计文档 6.2 第 2 条。
 *
 * 订阅粒度按 E-7 与设计文档 6.3：本函数只订阅每秒不变的结构状态 [HomeStructure]、
 * 薪资设置与排期配置。逐秒变化的金额、计时器、进度与各段列表分别由各自的叶子可组合项读取
 * [ScheduleTick]，重组范围限制在这些叶子内，不把逐秒读数提升到本层，
 * 否则日期行、模式胶囊与今日各段的静态文字都会跟着每秒重组。
 *
 * 窗口判定一律调用 [ScheduleCalculator.position]，本页不另写一套，依据排期计划书 6.2 末段。
 *
 * @param onOpenSetup 进入薪资设置页，薪资设置未通过校验时的引导按钮使用。
 *   2026-12-19 起顶部不再有模式胶囊，入口在设置页「排期设置」上方。
 * @param onOpenScheduleSetup 进入排期设置页，第 6 项倍率胶囊与配置缺失时的引导按钮使用。
 */
@Composable
fun ScheduleHomeScreen(
    app: AppState,
    onOpenSetup: () -> Unit,
    onOpenScheduleSetup: () -> Unit,
) {
    val structure by app.structure.collectAsState()
    val settings by app.settings.collectAsState()
    val ledger by app.ledger.collectAsState()
    val schedule = ledger?.schedule ?: WorkSchedule()
    val records = ledger?.scheduleDays ?: emptyList()
    val today = structure.today
    val zoneId = remember { ZoneId.systemDefault() }
    var showCurrentWindow by rememberSaveable { mutableStateOf(false) }

    // 按当日取时间段（T6）：工作日与周末的 W 可能不同，H_eff 也不同。
    val rates = remember(settings, schedule, today) { ScheduleCalculator.ratesOrNull(settings, schedule, today) }
    val noWorkToday = remember(schedule, today) { ScheduleHomeFormat.isNoWorkDay(schedule, today) }
    val voided = remember(records, today) { ScheduleHomeFormat.isVoided(records, today) }
    // 当日已有结算记录时（保存过排期或薪资），显示金额 = 已结算部分锁定 + 结算边界之后实时计算，
    // 见设计文档 4.5 与 ScheduleCalculator.lockSettledPart。
    val settledUntilWallMs = remember(records, today, voided) {
        if (voided) null else ScheduleMaterializer.settledUntilWallMs(records, today)
    }
    val settledAmount = remember(records, today, voided) {
        if (voided) 0.0 else ScheduleMaterializer.settledAmount(records, today)
    }
    val includeTail = remember(schedule.enabledFromDayKey, today) {
        ScheduleHomeFormat.includesPreviousDayTail(today, schedule.enabledFromDayKey)
    }
    val tick = rememberScheduleTick(
        app = app,
        schedule = schedule,
        hourlyRate = rates?.hourlyRate,
        today = today,
        voided = voided,
        includeTail = includeTail,
        zoneId = zoneId,
        settledUntilWallMs = settledUntilWallMs,
        settledAmount = settledAmount,
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(modifier = Modifier.height(6.dp))
        // 第 1 项：日期星期。2026-12-19 起右侧的薪资模式胶囊去掉，入口移到设置页。
        TopInfoRow(structure = structure)
        Spacer(modifier = Modifier.height(14.dp))

        if (rates == null) {
            if (noWorkToday && validatedRates(settings) != null) {
                // 周末启用但周末套为 0 段：当日不工作，金额恒为 0.00，计时器显示「—」，
                // 状态行显示「今日不工作」，依据交接文档 3.9 节与手工验收 M-02。
                val zeroDecimals = remember(settings) { ScheduleHomeFormat.decimalsForZeroDay(settings) }
                MainAmountBlock(
                    billingState = tick.billing,
                    showCurrentWindow = showCurrentWindow,
                    decimals = zeroDecimals,
                    onToggle = { showCurrentWindow = !showCurrentWindow },
                )
                Spacer(modifier = Modifier.height(14.dp))
                TimerText(tick = tick, schedule = schedule, today = today)
                Spacer(modifier = Modifier.height(12.dp))
                StatusRow(tick = tick, schedule = schedule, today = today)
                Spacer(modifier = Modifier.height(20.dp))
                return@Column
            }
            // 薪资设置或排期配置算不出 H_eff 时的引导。此时没有任何金额可显示，
            // 因此不渲染主金额与其余读数，避免出现一排 0 让人误以为今天没有工资。
            ScheduleConfigGuide(
                settingsValid = validatedRates(settings) != null,
                onOpenSetup = onOpenSetup,
                onOpenScheduleSetup = onOpenScheduleSetup,
            )
            Spacer(modifier = Modifier.height(20.dp))
            return@Column
        }

        val decimals = remember(rates, settings) { ScheduleHomeFormat.displayDecimals(rates, settings) }
        val currentMultiplier = remember(tick) {
            derivedStateOf { tick.billing.value.slices.firstOrNull { !it.isDone && !it.isPending }?.window?.multiplier }
        }

        // 第 2 项：今日已赚，48sp，长按在当前段金额与今日累计之间切换。
        MainAmountBlock(
            billingState = tick.billing,
            showCurrentWindow = showCurrentWindow,
            decimals = decimals,
            onToggle = { showCurrentWindow = !showCurrentWindow },
        )
        Spacer(modifier = Modifier.height(6.dp))

        // 第 3 项：左侧当日窗口全额（等于 D），右侧排期时薪 H_eff。
        CumulativeRow(rates = rates, decimals = decimals)
        Spacer(modifier = Modifier.height(14.dp))

        // 第 4 项：计时器 32sp，四态文案见设计文档 6.4。
        TimerText(tick = tick, schedule = schedule, today = today)
        Spacer(modifier = Modifier.height(12.dp))

        // 第 5 项：当日窗口进度，已过窗口秒数 ÷ W。
        ProgressBlock(tick = tick)
        Spacer(modifier = Modifier.height(20.dp))

        // 第 6 项：只读展示当前段倍率，点按进入排期设置页修改。
        MultiplierBlock(
            currentMultiplier = currentMultiplier,
            onOpenScheduleSetup = onOpenScheduleSetup,
        )
        Spacer(modifier = Modifier.height(16.dp))

        // 第 7 项：今日概览卡，目标值取 D。
        OverviewCard(tick = tick, rates = rates, decimals = decimals)
        Spacer(modifier = Modifier.height(16.dp))

        // 第 8 项：纯状态行，没有开始、暂停、结束，也没有「结束今日」。
        StatusRow(tick = tick, schedule = schedule, today = today)
        Spacer(modifier = Modifier.height(16.dp))

        // 第 9 项：今日各段。
        TodayWindowsBlock(tick = tick, decimals = decimals, voided = voided, settledAmount = settledAmount)
        Spacer(modifier = Modifier.height(20.dp))
    }
}

/**
 * 一帧排期读数：当前墙钟、当日计费结果与四态位置。
 *
 * 每次墙钟变化时，[billing] 与 [position] 都由 [ScheduleCalculator] 一次算出，
 * 不做任何跨帧累加，依据排期计划书 3.5 末段与设计文档 6.2 第 2 条。
 *
 * 两个字段各自是独立的 [State]，因此只有真正读了 [billing] 的金额文本会每秒重组，
 * 只读 [position] 的计时器与状态行重组范围也限制在自身，符合 E-7 与设计文档 6.3。
 */
private class ScheduleTick(
    val billing: State<ScheduleCalculator.DayBilling>,
    val position: State<ScheduleCalculator.Position>,
)

/**
 * 建立逐秒读数。
 *
 * 墙钟来自 [AppState.wallClock]，它由 `RealTimeSalaryApp` 里既有的 RESUMED 每秒循环推动，
 * 本页不新增第二个循环，依据设计文档 6.2 第 3 条。
 *
 * 关键写法：`derivedStateOf` 的 lambda 内部读取 [AppState.wallClock] 这个 `State` 对象本身，
 * 而不是读它的当前值再当作 remember 的键。`derivedStateOf` 会跟踪 lambda 里读到的 State，
 * 因此墙钟每秒变化时只会让这两个派生状态失效，不会重建它们，也不会让本函数或
 * [ScheduleHomeScreen] 重组。真正读取数值的叶子可组合项才被标记，依据设计文档 6.3。
 *
 * 金额由 [ScheduleCalculator.dayBilling] 按当前墙钟一次算出，不做任何跨帧累加，
 * 依据排期计划书 3.5 末段与设计文档 6.2 第 2 条。
 */
@Composable
private fun rememberScheduleTick(
    app: AppState,
    schedule: WorkSchedule,
    hourlyRate: Double?,
    today: java.time.LocalDate,
    voided: Boolean,
    includeTail: Boolean,
    zoneId: ZoneId,
    settledUntilWallMs: Long?,
    settledAmount: Double,
): ScheduleTick {
    // 必须转成 Compose 的 State 再读：app.wallClock 的类型是 StateFlow<Long>，它的 value 是普通
    // getter，快照系统观察不到；若直接写 val wallClock = app.wallClock，下面两个 derivedStateOf
    // 算一次之后永不失效，主金额、计时器与进度条就不会每秒跳动。
    // collectAsState 返回的 State<Long> 会被快照跟踪，墙钟每秒变化时只让这两个派生状态失效，
    // 不重建、也不让整个 ScheduleHomeScreen 重组。与 ui/stats/StatsScreen.kt 的写法一致。
    val wallClock: State<Long> = app.wallClock.collectAsState()
    // 这些参数任一变化都要重建两路派生状态，因此一并作为 remember 的键；
    // 墙钟刻意不在这里当键，它由 lambda 内部读取，见上面的说明。
    val billing = remember(schedule, hourlyRate, today, voided, includeTail, zoneId, settledUntilWallMs, settledAmount) {
        derivedStateOf {
            ScheduleHomeFormat.dayBilling(
                nowWallMs = wallClock.value,
                schedule = schedule,
                hourlyRate = hourlyRate ?: 0.0,
                today = today,
                voided = voided,
                includePreviousDayTail = includeTail,
                zoneId = zoneId,
                settledUntilWallMs = settledUntilWallMs,
                settledAmount = settledAmount,
            )
        }
    }
    val position = remember(schedule, today, voided, zoneId) {
        derivedStateOf { ScheduleCalculator.position(wallClock.value, schedule, zoneId) }
    }
    return remember(billing, position) { ScheduleTick(billing, position) }
}

/**
 * 4.2 第 1 项与排期 6.3 第 1 项：左侧日期星期。
 *
 * 2026-12-19 主人裁决：右侧的薪资模式胶囊去掉，薪资设置入口移到设置页「排期设置」上方，
 * 见 `docs/项目计划书.md` 第 16 节 2026-12-19 第 1 条。
 */
@Composable
private fun TopInfoRow(structure: HomeStructure) {
    Text(
        text = HomeFormat.dateLabel(structure.today),
        style = AppType.Caption,
        color = AppColors.TextSecondary,
    )
}

/**
 * 第 2 项：主金额 48sp 等宽数字，数值为今日已赚。
 *
 * 金额 `Text` 是本页唯一逐秒重组的金额文本，读取逐秒 [State] 的只有本可组合项，
 * 依据设计文档 6.3 末段「排期首页的主金额采用同一做法：金额 Text 单独订阅」。
 *
 * 显示按 R-1 对未取整金额直接取位，不先按 R-2 取整到分，否则 W 为 24 小时时会退化到
 * 每 1.7 秒跳一格，违反定稿第 1 条，依据设计文档 2.4 末段。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MainAmountBlock(
    billingState: State<ScheduleCalculator.DayBilling>,
    showCurrentWindow: Boolean,
    decimals: Int,
    onToggle: () -> Unit,
) {
    val billing by billingState
    val amountText = ScheduleHomeFormat.mainAmountText(billing, showCurrentWindow, decimals)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = {}, onLongClick = onToggle)
            .padding(vertical = 4.dp),
    ) {
        Text(
            text = ScheduleHomeFormat.mainAmountLabel(showCurrentWindow),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = HomeFormat.YUAN,
                style = AppType.Title,
                color = AppColors.TextPrimary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = amountText,
                style = AppType.MainAmount,
                color = AppColors.TextPrimary,
                maxLines = 1,
            )
        }
        Text(
            text = "长按切换今日累计与当前段金额",
            style = AppType.Caption,
            color = AppColors.TextWeak,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 第 3 项累计行：左侧当日窗口全额，右侧排期时薪 H_eff。
 *
 * 两个值都只随薪资设置与排期配置变化，不随每秒墙钟变化，因此本可组合项不订阅逐秒读数。
 * 当日窗口全额取 D，即 W × H_eff，与倍率无关，依据设计文档 2.8、F-11 与主人 2026-12-11 的裁定。
 */
@Composable
private fun CumulativeRow(rates: ScheduleCalculator.Rates, decimals: Int) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = "当日窗口全额 ", style = AppType.Caption, color = AppColors.TextSecondary)
        Text(
            text = ScheduleHomeFormat.money(ScheduleHomeFormat.windowFullAmount(rates), decimals),
            style = AppType.CaptionTnum,
            color = AppColors.TextPrimary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(text = "排期时薪 ", style = AppType.Caption, color = AppColors.TextSecondary)
        Text(
            text = ScheduleHomeFormat.money(rates.hourlyRate, decimals),
            style = AppType.CaptionTnum,
            color = AppColors.TextSecondary,
        )
    }
}

/**
 * 第 4 项：计时器 32sp，使用主紫色。
 *
 * 四态文案由 [ScheduleHomeFormat.statusReadout] 给出，与设计文档 6.4 表逐行一致：
 * 段内显示当前段已过，未上班显示距上班，休息中显示「休息中」，已下班显示「今日已结束」。
 */
@Composable
private fun TimerText(tick: ScheduleTick, schedule: WorkSchedule, today: LocalDate) {
    val position by tick.position
    val readout = remember(position, schedule, today) {
        ScheduleHomeFormat.statusReadout(position, schedule, today)
    }
    Text(
        text = readout.clockText,
        style = AppType.Timer,
        color = AppColors.PurplePrimary,
    )
}

/**
 * 第 5 项：当日窗口进度条与百分比。
 *
 * 进度取 F-12 的已过窗口秒数 ÷ (W × 3600)，百分比按 R-5 向下取整。
 * 进度条只用主紫与卡片高亮两色，本页不出现蒂芙尼绿，依据排期计划书 6.5 第 3 条。
 */
@Composable
private fun ProgressBlock(tick: ScheduleTick) {
    val billing by tick.billing
    val fraction = ScheduleHomeFormat.progressFraction(billing)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(AppColors.CardHighlight),
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(AppColors.PurplePrimary),
            )
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = ScheduleHomeFormat.progressCaption(billing),
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = ScheduleHomeFormat.percentText(billing),
            style = AppType.CaptionTnum,
            color = AppColors.PurpleLight,
        )
    }
}

/**
 * 第 6 项：倍率胶囊，改为只读展示当前段的倍率。
 *
 * 点击任意胶囊进入排期设置页修改，四个胶囊本身不接受点选，依据排期计划书 6.3 第 6 项
 * 「保留，但改为只读展示当前段的倍率，点击进入排期设置页修改」。
 * 非段内时没有「当前段倍率」，四个胶囊全部按未选中渲染。
 */
@Composable
private fun MultiplierBlock(
    currentMultiplier: State<Double?>,
    onOpenScheduleSetup: () -> Unit,
) {
    val multiplier by currentMultiplier
    Text(
        text = "当前段倍率（只读，点按进设置页修改）",
        style = AppType.Caption,
        color = AppColors.TextSecondary,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (value in ScheduleRules.MULTIPLIERS) {
            MultiplierChip(
                text = ScheduleHomeText.multiplierLabel(value),
                selected = multiplier == value,
                onClick = onOpenScheduleSetup,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 第 7 项：今日概览卡，三列数值加「还差」与完成百分比。
 *
 * 「当日窗口目标」与「今日已赚」两列的目标值一律取 D，不取含倍率满额，
 * 依据设计文档 2.8、F-13 与主人 2026-12-11 的裁定。
 * 含倍率满额只在排期设置页的预览卡里作参考值展示，本卡不出现该量。
 */
@Composable
private fun OverviewCard(
    tick: ScheduleTick,
    rates: ScheduleCalculator.Rates,
    decimals: Int,
) {
    val billing by tick.billing
    val target = ScheduleHomeFormat.windowTargetAmount(rates)
    val remaining = ScheduleHomeFormat.remainingAmount(rates, billing.amount)
    SectionCard {
        Row(modifier = Modifier.fillMaxWidth()) {
            MetricColumn(
                label = "已工作",
                value = ScheduleHomeFormat.hoursMinutes((billing.elapsedWindowSeconds / 60L).toInt()),
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "当日窗口目标",
                value = ScheduleHomeFormat.money(target, decimals),
                modifier = Modifier.weight(1f),
            )
            MetricColumn(
                label = "今日已赚",
                value = ScheduleHomeFormat.money(billing.amount, decimals),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Hairline()
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "还差 ${ScheduleHomeFormat.money(remaining, decimals)}",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = "完成 ${ScheduleHomeFormat.percentText(billing)}",
                style = AppType.CaptionTnum,
                color = AppColors.PurpleLight,
            )
        }
    }
}

/**
 * 第 8 项：纯状态行。
 *
 * 排期计划书 6.3 第 8 项原文「替换为纯状态行：显示当前处于第几段、上班还是休息、距下班还有多久。
 * 不提供「结束今日」等手动截止按钮」。本可组合项因此只有文字，没有任何按钮，
 * 依据设计文档 5.5 第 3、4 条。
 */
@Composable
private fun StatusRow(tick: ScheduleTick, schedule: WorkSchedule, today: LocalDate) {
    val position by tick.position
    val readout = remember(position, schedule, today) {
        ScheduleHomeFormat.statusReadout(position, schedule, today)
    }
    // 周末不工作时使用资源文件里的文案，与 statusReadout 里的纯 JVM 文案逐字一致。
    val title = if (readout.noWork) stringResource(R.string.schedule_status_no_work) else readout.statusTitle
    val detail = if (readout.noWork) {
        stringResource(R.string.schedule_status_no_work_detail)
    } else {
        readout.statusDetail
    }
    SectionCard {
        Text(
            text = title,
            style = AppType.Body,
            color = AppColors.TextPrimary,
        )
        Text(
            text = detail,
            style = AppType.Caption,
            color = AppColors.TextSecondary,
            modifier = Modifier.padding(top = 4.dp),
        )
        // 说明今日按哪一套排期计算，浅紫小字，依据交接文档 3.9 节。
        Text(
            text = readout.basisText,
            style = AppType.Caption,
            color = AppColors.PurpleLight,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/**
 * 第 9 项：今日各段列表。
 *
 * 每行给出段号、起止时刻、倍率、该段已结算金额或「未开始」，依据排期计划书 6.3 第 9 项。
 * 当日被今日作废时，金额恒为 0 且各段显示为未开始，依据设计文档 9.2 的界面表现与 9.3 的抑制范围。
 *
 * @param settledAmount 当日已结算分段的金额之和。保存过排期或薪资后它大于 0，各段仍按当前配置
 *   实时计算，表头说明今日合计里另含的这部分，避免各段之和与合计对不上时让人误以为算错。
 */
@Composable
private fun TodayWindowsBlock(
    tick: ScheduleTick,
    decimals: Int,
    voided: Boolean,
    settledAmount: Double,
) {
    val billing by tick.billing
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text = "今日各段", style = AppType.Caption, color = AppColors.TextSecondary)
        Spacer(modifier = Modifier.weight(1f))
        if (voided) {
            // 只说明当日已被作废这一状态事实。计划书 4.6.3 限定危险红只用于清除数据等
            // 破坏性操作，本行是状态标签而非操作入口，因此用次文字色，不用危险红。
            Text(text = "今日已作废", style = AppType.Caption, color = AppColors.TextSecondary)
        } else if (settledAmount > 0.0) {
            Text(
                text = "含已结算 ${ScheduleHomeFormat.money(settledAmount, decimals)}",
                style = AppType.Caption,
                color = AppColors.TextSecondary,
            )
        }
    }
    val rows = remember(billing, decimals) { ScheduleHomeFormat.windowRows(billing, decimals) }
    if (rows.isEmpty()) {
        Text(
            text = "还没有排期配置",
            style = AppType.Body,
            color = AppColors.TextWeak,
            modifier = Modifier.padding(top = 10.dp),
        )
        return
    }
    Column(modifier = Modifier.padding(top = 4.dp)) {
        rows.forEach { row -> WindowRowItem(row = row) }
    }
}

/** 第 9 项的一行。进行中的那段用主紫高亮，与实时页「今日记录」的进行中样式一致。 */
@Composable
private fun WindowRowItem(row: ScheduleHomeFormat.WindowRow) {
    val amountColor = if (row.inProgress) AppColors.PurplePrimary else AppColors.TextPrimary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "第 ${row.index} 段",
            style = AppType.Caption,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = row.spanText,
            style = AppType.CaptionTnum,
            color = AppColors.TextSecondary,
        )
        Spacer(modifier = Modifier.width(8.dp))
        MultiplierTag(text = row.multiplierText)
        Spacer(modifier = Modifier.weight(1f))
        val amount = row.amountText
        if (amount != null) {
            Text(text = amount, style = AppType.CaptionTnum, color = amountColor)
        } else {
            Text(text = row.stateText, style = AppType.Caption, color = AppColors.TextWeak)
        }
    }
}

/**
 * 配置缺失时的引导。
 *
 * 两种原因分开说：薪资设置算不出 H_eff，或排期还没有工作段。两者都指向各自的设置页，
 * 不提供任何跳过锁定的出口，依据设计文档 5.5 第 3 条。
 */
@Composable
private fun ScheduleConfigGuide(
    settingsValid: Boolean,
    onOpenSetup: () -> Unit,
    onOpenScheduleSetup: () -> Unit,
) {
    SectionCard {
        Text(
            text = if (settingsValid) "排期还没有工作段" else "薪资设置尚未通过校验",
            style = AppType.Body,
            color = AppColors.TextPrimary,
        )
        Text(
            text = if (settingsValid) {
                "先在排期设置页配置至少一段上下班时间，排期页才能按墙钟计算今日金额。"
            } else {
                "请先到薪资设置页填写有效金额，排期页需要先算出排期时薪。"
            },
            style = AppType.Caption,
            color = AppColors.TextSecondary,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        PrimaryActionButton(
            text = if (settingsValid) "去排期设置" else "去薪资设置",
            onClick = if (settingsValid) onOpenScheduleSetup else onOpenSetup,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 读取设置并折算，设置变化时才重新计算。 */
private fun validatedRates(settings: SalarySettings): RateCalculator.DerivedRates? =
    (RateCalculator.validate(settings) as? RateCalculator.SettingsValidation.Accepted)?.rates
