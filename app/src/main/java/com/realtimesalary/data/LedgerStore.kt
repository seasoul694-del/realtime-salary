package com.realtimesalary.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 首次启动与损坏回退时使用的默认值，对应计划书 7.3“首次启动初始化默认设置”。
 *
 * 两处默认值在计划书里没有写死，这里按界面规格取值并说明理由：
 * [settings] 的 amount 为 0，表示用户还没有输入薪资，此时 3.8 的校验会拒绝开始计时，
 * 界面应引导用户进入薪资设置页；keepScreenOn 默认开启，对应 FR-09；
 * backgroundNotification 默认开启，对应 FR-10。
 */
object SalaryDefaults {

    const val DAILY_HOURS: Double = 8.0
    const val PAY_DAYS_PER_MONTH: Double = 21.75
    const val HOLIDAY_DAYS: Int = 0

    /** 3.1 节的默认符号取值：h = 8，p = 21.75，x = 0，d = 自适应。 */
    val settings: SalarySettings = SalarySettings(
        mode = PayMode.MONTHLY,
        amount = 0.0,
        dailyHours = DAILY_HOURS,
        holidayDays = HOLIDAY_DAYS,
        payDaysPerMonth = PAY_DAYS_PER_MONTH,
        decimals = 0,
        keepScreenOn = true,
        backgroundNotification = true,
    )

    /** 默认账本，version 取当前版本，没有会话，没有进行中的会话。 */
    val ledger: Ledger = Ledger(
        version = LedgerCodec.CURRENT_VERSION,
        settings = settings,
        sessions = emptyList(),
        activeSessionId = null,
        lastHeartbeatWallMs = 0L,
    )
}

/** 账本解析失败。[reason] 是可直接展示给用户的中文说明。 */
class LedgerDecodeException(
    val reason: String,
    cause: Throwable? = null,
) : Exception(reason, cause)

/** 账本数据来源，用于区分正常读取、备份回退与默认重建，对应计划书 6.3 与 R-07。 */
enum class LedgerSource {
    /** 主账本 `ledger.json` 读取成功。 */
    PRIMARY,

    /** 主账本损坏，回退到 `ledger.bak.json`，即计划书 6.3 的“上一次完整写入”。 */
    BACKUP,

    /** 主账本与备份都不可用，按默认设置重建。 */
    DEFAULT,
}

/**
 * 一次账本读取的结果。
 *
 * @property ledger 可用的账本数据。
 * @property source 数据来源。
 * @property firstLaunch 是否是首次启动，此时 data 为默认设置。
 * @property warnings 回退与修复过程中产生的提示文案，按发生顺序排列，可直接展示。
 */
data class LedgerLoad(
    val ledger: Ledger,
    val source: LedgerSource,
    val firstLaunch: Boolean = false,
    val warnings: List<String> = emptyList(),
)

/** 账本落盘结果。[saved] 为 true 表示主账本已整文件写入成功。 */
data class SaveOutcome(
    val saved: Boolean,
    val message: String? = null,
)

/**
 * 账本编解码与结构修复，纯 JVM 实现，对应计划书 7.1、7.2、6.3。
 *
 * 解析失败的回退判断全部放在这里，[LedgerStore] 只负责把文本读出来、写回去，
 * 因此这一层可以完全脱离 Android 运行环境做单元测试。
 */
object LedgerCodec {

    /**
     * 账本结构版本，7.1 的 [Ledger.version]。
     *
     * 2026-12-11 新增排期模式时本常量保持 1，理由有三条：
     * 1. 三个新字段 `homeMode`、`schedule`、`scheduleDays` 全部带默认值，`ignoreUnknownKeys` 已开启，
     *    旧账本不加新键也能直接解析，解析结果与 v0.1.0 行为完全一致，不需要版本分支。
     * 2. 新字段不改变任何既有字段的含义，`salarySettings` 与 `sessions` 的语义一字未动。
     * 3. 排期计划书第 9 节 E-6 已裁决：两个页面归总在同一份账本里计算，不新增独立排期账本。
     * 若把版本提到 2，[decode] 的版本校验会拒绝 1 版账本，反而需要额外写迁移分支，
     * 与 E-6「version 保持 1」的裁决冲突。详见设计文档 10.2。
     */
    const val CURRENT_VERSION: Int = 1

    /** 7.2 节：主账本文件名。 */
    const val PRIMARY_FILE_NAME: String = "ledger.json"

    /** 6.3 节与 R-07 的备份文件名，保存上一次完整写入的内容。 */
    const val BACKUP_FILE_NAME: String = "ledger.bak.json"

    /**
     * 序列化配置。
     *
     * `encodeDefaults = true`：7.1 的字段全部写出，包括 endWallMs、activeSessionId 的 null，
     * 保证文件自描述。
     * `ignoreUnknownKeys = true`：读取将来版本多出来的字段时不报错。
     * 不允许宽容模式与 NaN、Infinity，避免把损坏文本解析成看似合法的账本。
     */
    val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = false
        allowSpecialFloatingPointValues = false
    }

    /** 把账本编码成 JSON 文本。 */
    fun encode(ledger: Ledger): String = json.encodeToString(Ledger.serializer(), ledger)

    /**
     * 解析账本文本并做结构修复。
     *
     * 解析层面的问题（空文本、非法 JSON、缺字段、版本不支持）抛出 [LedgerDecodeException]；
     * 语义层面的异常（重复会话标识、悬空的进行中会话、负时长、非法倍率或时薪）就地修复，
     * 修复项写入 [DecodedLedger.warnings]。
     *
     * @param zoneId 重算 dayKey 时使用的时区。
     */
    fun decode(text: String?, zoneId: ZoneId = ZoneId.systemDefault()): DecodedLedger {
        if (text.isNullOrBlank()) {
            throw LedgerDecodeException("账本内容为空")
        }
        val parsed = try {
            json.decodeFromString(Ledger.serializer(), text)
        } catch (e: SerializationException) {
            throw LedgerDecodeException("账本 JSON 解析失败：${e.message}", e)
        } catch (e: IllegalArgumentException) {
            throw LedgerDecodeException("账本 JSON 解析失败：${e.message}", e)
        }
        if (parsed.version <= 0 || parsed.version > CURRENT_VERSION) {
            throw LedgerDecodeException(
                "账本版本 ${parsed.version} 不受支持，当前支持 1 至 $CURRENT_VERSION",
            )
        }
        return repair(parsed, zoneId)
    }

    /**
     * 6.3 节与 R-07 的回退链：主账本 → 备份账本 → 默认账本。
     *
     * @param primaryText 主账本文本，null 表示读取失败。
     * @param backupText 备份账本文本，null 表示不存在或读取失败。
     * @param fallback 两者都不可用时使用的默认账本。
     * @param firstLaunch 首次启动，此时主账本与备份都不存在属于正常情况，不产生警告。
     */
    fun decodeOrFallback(
        primaryText: String?,
        backupText: String?,
        fallback: Ledger,
        zoneId: ZoneId = ZoneId.systemDefault(),
        firstLaunch: Boolean = false,
    ): LedgerLoad {
        if (firstLaunch && primaryText.isNullOrBlank() && backupText.isNullOrBlank()) {
            return LedgerLoad(fallback, LedgerSource.DEFAULT, firstLaunch = true)
        }
        val warnings = mutableListOf<String>()
        val primary = decodeOrRecord(primaryText, "主账本", zoneId, warnings)
        if (primary != null) {
            return LedgerLoad(primary, LedgerSource.PRIMARY, warnings = warnings.toList())
        }
        val backup = decodeOrRecord(backupText, "备份账本", zoneId, warnings)
        if (backup != null) {
            warnings += "已回退到上一次完整写入的备份账本"
            return LedgerLoad(backup, LedgerSource.BACKUP, warnings = warnings.toList())
        }
        warnings += "主账本与备份账本均不可用，已按默认设置重建账本"
        return LedgerLoad(fallback, LedgerSource.DEFAULT, warnings = warnings.toList())
    }

    /**
     * 结构修复。返回值里的 [DecodedLedger.ledger] 保证满足这些条件：
     * 会话标识非空且唯一、开始时间可用、结束时间不早于开始时间、dayKey 可解析、
     * 分段时薪与倍率为正的有限数、分段时长非负、activeSessionId 指向一个未结束的会话。
     *
     * 排期模式新增的两处数据同样就地修复，规则见 [repairSchedule] 与 [repairScheduleDays]：
     * 段数不超过 [ScheduleRules.MAX_WINDOWS]、每段起止分钟数与时长在合法区间、段间不重叠、
     * 倍率取四个合法值之一、`enabledFromDayKey` 可解析、`scheduleDays` 的 `dayKey` 合法且唯一。
     *
     * @param zoneId 重算日期键与校验 `enabledFromDayKey` 时使用的时区。
     * @param today 校验 `enabledFromDayKey` 用的「当日」，默认取 [zoneId] 下的今天；
     *   单测传入固定日期，保证「改为当日」这一条可断言。
     */
    fun repair(
        ledger: Ledger,
        zoneId: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zoneId),
    ): DecodedLedger {
        val warnings = mutableListOf<String>()
        val sessions = mutableListOf<WorkSession>()
        val seenIds = HashSet<String>()

        for (session in ledger.sessions) {
            if (session.id.isBlank()) {
                warnings += "丢弃缺少会话标识的记录"
                continue
            }
            if (!seenIds.add(session.id)) {
                warnings += "丢弃重复标识的会话 ${session.id}"
                continue
            }
            val segmentStart = session.segments.firstOrNull()?.startWallMs?.takeIf { it > 0L }
            val startWallMs = when {
                session.startWallMs > 0L -> session.startWallMs
                segmentStart != null -> {
                    warnings += "会话 ${session.id} 的开始时间非法，已改用首个分段的开始时间"
                    segmentStart
                }
                else -> {
                    warnings += "会话 ${session.id} 缺少可用的开始时间，已丢弃"
                    continue
                }
            }
            val endWallMs = session.endWallMs?.let { end ->
                if (end < startWallMs) {
                    warnings += "会话 ${session.id} 的结束时间早于开始时间，已按开始时间处理"
                    startWallMs
                } else {
                    end
                }
            }
            val dayKey = if (isValidDayKey(session.dayKey)) {
                session.dayKey
            } else {
                val recomputed = dayKeyOf(startWallMs, zoneId)
                warnings += "会话 ${session.id} 的日期键 ${session.dayKey} 非法，已按开始时间改为 $recomputed"
                recomputed
            }
            val segments = session.segments.mapIndexed { index, segment ->
                repairSegment(session.id, index, segment, startWallMs, warnings)
            }
            if (segments.isEmpty()) {
                warnings += "会话 ${session.id} 没有分段，金额按 0 计算"
            }
            sessions += WorkSession(
                id = session.id,
                dayKey = dayKey,
                startWallMs = startWallMs,
                endWallMs = endWallMs,
                segments = segments,
            )
        }

        val activeSessionId = ledger.activeSessionId?.let { activeId ->
            val active = sessions.firstOrNull { it.id == activeId }
            when {
                active == null -> {
                    warnings += "进行中的会话 $activeId 不在会话列表中，已清除该标记"
                    null
                }
                active.endWallMs != null -> {
                    warnings += "会话 $activeId 已经结束但仍标记为进行中，已清除该标记"
                    null
                }
                else -> activeId
            }
        }

        // 2026-12-20：没有进行中的会话时，暂停标记没有意义，清掉；有进行中会话时标记照常保留。
        val activeSessionPaused = if (activeSessionId == null) {
            if (ledger.activeSessionPaused) {
                warnings += "没有进行中的会话但仍标记为暂停，已清除该标记"
            }
            false
        } else {
            ledger.activeSessionPaused
        }

        val heartbeat = if (ledger.lastHeartbeatWallMs < 0L) {
            warnings += "最后心跳时间为负值，已归零"
            0L
        } else {
            ledger.lastHeartbeatWallMs
        }

        val schedule = repairSchedule(ledger.schedule, today, warnings)
        val scheduleDays = repairScheduleDays(ledger.scheduleDays, warnings)

        // 2026-12-19：账本记住的倍率必须是四个合法值之一，否则回到 1.0。
        val multiplier = if (ScheduleRules.isAllowedMultiplier(ledger.multiplier)) {
            ledger.multiplier
        } else {
            warnings += "记住的倍率 ${ledger.multiplier} 非法，已按 1.0 处理"
            1.0
        }

        return DecodedLedger(
            ledger = ledger.copy(
                version = CURRENT_VERSION,
                sessions = sessions,
                activeSessionId = activeSessionId,
                lastHeartbeatWallMs = heartbeat,
                schedule = schedule,
                scheduleDays = scheduleDays,
                multiplier = multiplier,
                activeSessionPaused = activeSessionPaused,
            ),
            warnings = warnings,
        )
    }

    /** 修复后的账本与修复说明。 */
    data class DecodedLedger(
        val ledger: Ledger,
        val warnings: List<String>,
    )

    private fun decodeOrRecord(
        text: String?,
        label: String,
        zoneId: ZoneId,
        warnings: MutableList<String>,
    ): Ledger? {
        if (text == null) {
            warnings += "${label}不可用：读取失败"
            return null
        }
        return try {
            val decoded = decode(text, zoneId)
            decoded.warnings.forEach { warnings += "$label：$it" }
            decoded.ledger
        } catch (e: LedgerDecodeException) {
            warnings += "${label}不可用：${e.reason}"
            null
        }
    }

    private fun repairSegment(
        sessionId: String,
        index: Int,
        segment: Segment,
        sessionStartWallMs: Long,
        warnings: MutableList<String>,
    ): Segment {
        val position = "会话 $sessionId 第 ${index + 1} 段"
        var hourlyRate = segment.hourlyRate
        if (!hourlyRate.isFinite() || hourlyRate < 0.0) {
            warnings += "$position 的时薪非法，已按 0 处理"
            hourlyRate = 0.0
        }
        var multiplier = segment.multiplier
        if (!multiplier.isFinite() || multiplier <= 0.0) {
            warnings += "$position 的倍率非法，已按 1.0 处理"
            multiplier = 1.0
        }
        var durationMs = segment.durationMs
        if (durationMs < 0L) {
            warnings += "$position 的时长为负值，已按 0 处理"
            durationMs = 0L
        }
        var startWallMs = segment.startWallMs
        if (startWallMs <= 0L) {
            warnings += "$position 的开始时间非法，已按会话开始时间处理"
            startWallMs = sessionStartWallMs
        }
        return Segment(
            startWallMs = startWallMs,
            durationMs = durationMs,
            hourlyRate = hourlyRate,
            multiplier = multiplier,
        )
    }

    private fun isValidDayKey(dayKey: String): Boolean {
        if (dayKey.length != 10) return false
        return try {
            LocalDate.parse(dayKey)
            true
        } catch (e: java.time.format.DateTimeParseException) {
            false
        }
    }

    /**
     * 排期配置的语义修复，对应排期计划书 8.1 的七行表与设计文档 10.3、10.4。
     *
     * 工作日套 [WorkSchedule.windows] 与周末套 [WorkSchedule.weekendWindows] 各修复一次，
     * 两套互不比较，规则完全相同，见 [repairWindowList]。工作日套的警告文案保持 v0.2.0 原样，
     * 周末套的文案把前缀换成「周末排期配置」以便区分。
     *
     * 周末套在 [WorkSchedule.weekendEnabled] 为 false 时同样修复并保留：该内容此时不参与计算，
     * 但保留它能让用户下次打开开关时看到上次配置的时间，而不是被静默清空。
     *
     * 单套 [repairWindowList] 逐条处理，每条修复都写一条 [warnings]，顺序与账本里的段顺序一致，便于对账。
     * 1. 段数超过 [ScheduleRules.MAX_WINDOWS] 时保留前 [ScheduleRules.MAX_WINDOWS] 段。
     * 2. `startMinute` 不在 0 至 1439 时丢弃该段。
     * 3. `endMinute` 不在 0 至 1440 时丢弃该段。排期计划书 8.1 未写该范围，
     *    设计文档 10.4 推定允许 1440 表示当日 24:00，故上界取 1440。
     * 4. 段时长不在 [ScheduleRules.MIN_WINDOW_MINUTES] 至 [ScheduleRules.MAX_WINDOW_MINUTES] 时丢弃该段。
     *    排期计划书 8.1 写的是「时长为 0 或超过 1440」，任务书 T2 写「5 至 1440」，本实现取后者，
     *    理由是修复结果必须能通过 8.2 的保存校验（每段至少 5 分钟），否则修复完仍留着一个
     *    保存校验不通过的段；两种取值只在 1 至 4 分钟的段上产生差别，该差异已记入 T2 的任务报告。
     * 5. 两段时间重叠时保留开始早的段，丢弃另外的段。判定用半开区间 `[上班, 下班)`，端点相接不算重叠。
     *    跨午夜段在同一条时间轴上记为 `[startMinute, startMinute + 段时长)`，可以越过 1440；
     *    这样它只会与「同一天里开始得更晚」的段比较，不会与次日 00:00 起算的段比较，
     *    因为那段属于次日的配置日，其重叠由 4.4 的跨日拆分负责，不在本条修复的范围内。
     * 6. `multiplier` 不是 1.0、1.5、2.0、3.0 时按 1.0 处理，段本身保留。
     * 7. `enabledFromDayKey` 非空且不可解析时改为 [today]。
     *    空串是 [WorkSchedule] 的默认值，表示用户尚未设置启用日，属于合法值，不改写也不警告。
     */
    private fun repairSchedule(
        schedule: WorkSchedule,
        today: LocalDate,
        warnings: MutableList<String>,
    ): WorkSchedule {
        val repairedWindows = repairWindowList(schedule.windows, LABEL_SCHEDULE, warnings)
        val repairedWeekendWindows = repairWindowList(schedule.weekendWindows, LABEL_WEEKEND, warnings)

        val enabledFromDayKey = if (schedule.enabledFromDayKey.isBlank() ||
            isValidDayKey(schedule.enabledFromDayKey)
        ) {
            schedule.enabledFromDayKey
        } else {
            val replacement = today.toString()
            warnings += "排期启用日 ${schedule.enabledFromDayKey} 非法，已改为当日 $replacement"
            replacement
        }

        return WorkSchedule(
            windows = repairedWindows,
            enabled = schedule.enabled,
            enabledFromDayKey = enabledFromDayKey,
            weekendWindows = repairedWeekendWindows,
            weekendEnabled = schedule.weekendEnabled,
        )
    }

    /**
     * 单套时间段的语义修复，规则见 [repairSchedule] 的 1 至 6 条。
     *
     * @param windows 待修复的时间段列表，工作日套或周末套。
     * @param label 警告文案的前缀，工作日套取 [LABEL_SCHEDULE]，周末套取 [LABEL_WEEKEND]。
     *   工作日套的文案保持 v0.2.0 原样，周末套通过前缀区分，避免两套的警告混在一起无法分辨。
     */
    private fun repairWindowList(
        windows: List<ScheduleWindow>,
        label: String,
        warnings: MutableList<String>,
    ): List<ScheduleWindow> {
        val candidates = if (windows.size > ScheduleRules.MAX_WINDOWS) {
            warnings += "${label}共 ${windows.size} 段，超过上限 ${ScheduleRules.MAX_WINDOWS} 段，" +
                "已保留前 ${ScheduleRules.MAX_WINDOWS} 段"
            windows.take(ScheduleRules.MAX_WINDOWS)
        } else {
            windows
        }

        // 第一遍：逐段校验起止分钟数、时长与倍率，得到结构合法的候选段。
        val structurallyValid = mutableListOf<Pair<Int, ScheduleWindow>>()
        for ((index, window) in candidates.withIndex()) {
            val position = "${label}第 ${index + 1} 段"
            if (window.startMinute !in 0..ScheduleRules.LAST_START_MINUTE) {
                warnings += "$position 的上班时间 ${window.startMinute} 分钟不在 0 至 " +
                    "${ScheduleRules.LAST_START_MINUTE} 之内，已丢弃该段"
                continue
            }
            if (window.endMinute !in 0..ScheduleRules.MINUTES_PER_DAY) {
                warnings += "$position 的下班时间 ${window.endMinute} 分钟不在 0 至 " +
                    "${ScheduleRules.MINUTES_PER_DAY} 之内，已丢弃该段"
                continue
            }
            val duration = window.durationMinutes
            if (duration < ScheduleRules.MIN_WINDOW_MINUTES ||
                duration > ScheduleRules.MAX_WINDOW_MINUTES
            ) {
                warnings += "$position 的时长 $duration 分钟不在 " +
                    "${ScheduleRules.MIN_WINDOW_MINUTES} 至 ${ScheduleRules.MAX_WINDOW_MINUTES} 分钟之内，" +
                    "已丢弃该段"
                continue
            }
            val multiplier = if (ScheduleRules.isAllowedMultiplier(window.multiplier)) {
                window.multiplier
            } else {
                warnings += "$position 的倍率 ${window.multiplier} 不是 1.0、1.5、2.0、3.0，已按 1.0 处理"
                1.0
            }
            structurallyValid += index to ScheduleWindow(
                startMinute = window.startMinute,
                endMinute = window.endMinute,
                multiplier = multiplier,
            )
        }

        // 第二遍：按上班时刻从早到晚判定重叠，保留开始早的段。
        val keptIndices = LinkedHashSet<Int>()
        val keptRanges = mutableListOf<Triple<Int, Int, Int>>() // 原始序号、开始、结束（半开区间）
        for ((index, window) in structurallyValid.sortedBy { it.second.startMinute }) {
            val start = window.startMinute
            val end = window.endMinuteFromDayStart
            val blocker = keptRanges.firstOrNull { (_, keptStart, keptEnd) ->
                start < keptEnd && keptStart < end
            }
            if (blocker != null) {
                warnings += "${label}第 ${index + 1} 段与第 ${blocker.first + 1} 段时间重叠，" +
                    "已丢弃第 ${index + 1} 段"
                continue
            }
            keptIndices += index
            keptRanges += Triple(index, start, end)
        }

        // 重叠判定会打乱顺序，这里按账本里的原始顺序输出，保证界面上的段号稳定。
        return structurallyValid
            .filter { it.first in keptIndices }
            .sortedBy { it.first }
            .map { it.second }
    }

    /**
     * 排期日记录的语义修复，对应排期计划书 8.1 末行与设计文档 10.3 末行。
     *
     * `dayKey` 非法时丢弃该条记录；`dayKey` 重复时保留第一条，丢弃其余。
     * `wires` 内的分段不在这里改写：它的字段口径与 [Segment] 完全一致，由写入方（T4 的结算）保证，
     * 读取时的分段修复已在 [repairSegment] 覆盖实时会话，排期日记录的分段若损坏由后续任务按需补。
     */
    private fun repairScheduleDays(
        records: List<ScheduleDayRecord>,
        warnings: MutableList<String>,
    ): List<ScheduleDayRecord> {
        val kept = mutableListOf<ScheduleDayRecord>()
        val seenDayKeys = HashSet<String>()
        for (record in records) {
            if (!isValidDayKey(record.dayKey)) {
                warnings += "丢弃日期键 ${record.dayKey} 非法的排期日记录"
                continue
            }
            if (!seenDayKeys.add(record.dayKey)) {
                warnings += "丢弃重复日期键的排期日记录 ${record.dayKey}"
                continue
            }
            kept += record
        }
        return kept
    }

    private fun dayKeyOf(wallMs: Long, zoneId: ZoneId): String =
        Instant.ofEpochMilli(wallMs).atZone(zoneId).toLocalDate().toString()

    /**
     * 两组时间段在警告文案里的前缀。
     *
     * [LABEL_SCHEDULE] 必须保持「排期配置」原样，v0.2.0 的既有测试逐条断言这些文案；
     * [LABEL_WEEKEND] 取「周末排期配置」，让两套的警告能够分辨。
     */
    private const val LABEL_SCHEDULE: String = "排期配置"
    private const val LABEL_WEEKEND: String = "周末排期配置"
}

/**
 * DataStore 里保存的原始文本。
 *
 * 这里刻意不用 `Ledger` 作为 DataStore 的类型参数：如果让 DataStore 直接反序列化，
 * 解析失败会变成 DataStore 自己的 CorruptionException，回退逻辑就被迫依赖 DataStore 的
 * 内部行为。改成保存文本后，DataStore 只负责整文件原子替换，解析与回退全部由
 * [LedgerCodec] 决定，既符合 7.2 的“整文件替换”，也让回退逻辑可以在纯 JVM 上测试。
 */
data class LedgerPayload(val json: String)

/** 把 [LedgerPayload] 原样读写到 DataStore 的文件里，不做任何 JSON 解析。 */
class LedgerPayloadSerializer(
    private val defaultJson: String,
) : Serializer<LedgerPayload> {

    override val defaultValue: LedgerPayload = LedgerPayload(defaultJson)

    override suspend fun readFrom(input: InputStream): LedgerPayload =
        LedgerPayload(input.readBytes().decodeToString())

    override suspend fun writeTo(t: LedgerPayload, output: OutputStream) {
        output.write(t.json.encodeToByteArray())
        output.flush()
    }
}

/**
 * 账本的薄封装，对应计划书 7.2 与 6.3。
 *
 * 职责只有三件事：
 * 1. 用 DataStore 整文件原子写入 `ledger.json`（7.2）。
 * 2. 每次主账本写入成功后，把同一份 JSON 复制到 `ledger.bak.json`，
 *    这份备份就是 6.3 表“存储文件损坏 → 回退到上一次完整写入”的来源。
 * 3. 读取时把主账本文本与备份文本一起交给 [LedgerCodec] 决定回退，并把修复结果写回文件。
 *
 * 与 7.2 的字面偏差：7.2 只提到单个 JSON 文件，这里为实现 6.3 与 R-07 增加了
 * `ledger.bak.json` 备份文件。该偏差已在任务报告里注明。
 *
 * 测试环境说明：单元测试在 Windows 的 JVM 上运行时，okio 的 `File.renameTo` 不能覆盖
 * 已存在的文件，DataStore 对已有账本的覆盖写会失败；Android（Linux）上 rename 覆盖是
 * 原子的，生产路径不受影响。因此 [LedgerStoreTest] 里的写入用例按“文件首次创建”的顺序组织，
 * 回退重写路径由 [writePrimary] 的删除后重试分支覆盖。
 */
class LedgerStore internal constructor(
    private val dataStore: DataStore<LedgerPayload>,
    private val primaryFile: File,
    private val backupFile: File,
    private val zoneId: ZoneId,
    private val defaultLedger: Ledger,
    private val firstLaunch: Boolean,
    private val corruptionDetected: AtomicBoolean,
) {

    private val writeMutex = Mutex()

    @Volatile
    private var cached: Ledger? = null

    @Volatile
    private var initialized: Boolean = false

    /** 最近一次读取或写入后的账本，未载入时为 null。 */
    val cachedLedger: Ledger?
        get() = cached

    /**
     * 读取账本。顺序是主账本 → 备份账本 → 默认账本，回退与修复都会写回文件，
     * 保证下一次读取能直接拿到完整数据。
     */
    suspend fun load(): LedgerLoad {
        val primaryText = try {
            dataStore.data.first().json
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            null
        }
        val corrupted = corruptionDetected.getAndSet(false)
        val backupText = readBackupText()
        val firstLaunchNow = firstLaunch && !initialized

        val loaded = LedgerCodec.decodeOrFallback(
            primaryText = if (corrupted) null else primaryText,
            backupText = backupText,
            fallback = defaultLedger,
            zoneId = zoneId,
            firstLaunch = firstLaunchNow,
        )
        val warnings = loaded.warnings.toMutableList()
        if (corrupted) {
            warnings += "存储文件损坏，DataStore 已替换为默认账本，正在尝试用备份账本恢复"
        }

        val needPrimaryRewrite = loaded.source != LedgerSource.PRIMARY || corrupted || firstLaunchNow
        if (needPrimaryRewrite) {
            writePrimary(loaded.ledger, warnings)
            writeBackup(loaded.ledger, warnings)
        } else if (backupText == null) {
            // 主账本完好但备份缺失（例如刚升级到带备份的版本），补一份备份。
            writeBackup(loaded.ledger, warnings)
        }

        cached = loaded.ledger
        initialized = true
        return loaded.copy(
            firstLaunch = firstLaunchNow,
            warnings = warnings.toList(),
        )
    }

    /**
     * 整文件写入主账本，成功后复制一份到备份文件。
     *
     * 返回 [SaveOutcome.saved] 为 false 时，主账本保持写入前的内容，
     * 调用方（会话引擎）必须据此拒绝切换计时状态，对应 6.1 第 1 条“写入完成才切换”。
     */
    suspend fun save(ledger: Ledger): SaveOutcome = writeMutex.withLock {
        val json = try {
            LedgerCodec.encode(ledger)
        } catch (t: Throwable) {
            return@withLock SaveOutcome(false, "账本序列化失败：${t.message ?: t::class.java.simpleName}")
        }
        try {
            dataStore.updateData { LedgerPayload(json) }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            return@withLock SaveOutcome(
                false,
                "账本写入失败：${t.message ?: t::class.java.simpleName}",
            )
        }
        // 主账本已整文件替换成功。备份是尽力而为：备份失败不影响本次记录，
        // 只是下次损坏时少一层保护，因此只提示不阻断。
        val backupWarning = try {
            writeTextAtomically(backupFile, json)
            null
        } catch (t: Throwable) {
            "备份账本写入失败：${t.message ?: t::class.java.simpleName}"
        }
        cached = ledger
        initialized = true
        SaveOutcome(true, backupWarning)
    }

    private suspend fun writePrimary(ledger: Ledger, warnings: MutableList<String>) {
        val json = LedgerCodec.encode(ledger)
        try {
            dataStore.updateData { LedgerPayload(json) }
            return
        } catch (c: CancellationException) {
            throw c
        } catch (first: Throwable) {
            // 主账本在这个分支里一定是缺失、损坏或已被 DataStore 判定为损坏，
            // 先删除再重试是安全的；备份账本仍然完整，删除与重试之间崩溃也能回退。
            // 生产环境（Android 的 rename 覆盖是原子的）不会走到这里；该分支主要是为了
            // 让 Windows 上运行的 JVM 单元测试也能验证回退与重写。
            val removed = primaryFile.delete()
            if (!removed && primaryFile.exists()) {
                warnings += "回写主账本失败：${first.message ?: first::class.java.simpleName}"
                return
            }
            try {
                dataStore.updateData { LedgerPayload(json) }
            } catch (c: CancellationException) {
                throw c
            } catch (second: Throwable) {
                warnings += "回写主账本失败：${second.message ?: second::class.java.simpleName}"
            }
        }
    }

    private fun writeBackup(ledger: Ledger, warnings: MutableList<String>) {
        try {
            writeTextAtomically(backupFile, LedgerCodec.encode(ledger))
        } catch (t: Throwable) {
            warnings += "写备份账本失败：${t.message ?: t::class.java.simpleName}"
        }
    }

    private fun readBackupText(): String? {
        val file = backupFile
        if (!file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (t: Throwable) {
            null
        }
    }

    companion object {

        /** DataStore 默认的目录名，7.2 的 ledger.json 放在应用私有目录的 datastore 子目录下。 */
        private const val DATASTORE_DIR = "datastore"

        /** 生产环境入口。整个进程只应创建一个实例，由 [SalaryRepository.getInstance] 保证。 */
        fun create(context: Context): LedgerStore {
            val dir = File(context.filesDir, DATASTORE_DIR)
            return createForFiles(
                primaryFile = File(dir, LedgerCodec.PRIMARY_FILE_NAME),
                backupFile = File(dir, LedgerCodec.BACKUP_FILE_NAME),
            )
        }

        /**
         * 直接基于文件路径创建，供纯 JVM 测试与自检页使用。
         *
         * [scope] 是 DataStore 的协程作用域，测试结束时应取消，避免残留协程。
         */
        fun createForFiles(
            primaryFile: File,
            backupFile: File,
            zoneId: ZoneId = ZoneId.systemDefault(),
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ): LedgerStore {
            val firstLaunch = !primaryFile.isFile
            primaryFile.parentFile?.mkdirs()
            val corruptionDetected = AtomicBoolean(false)
            // 默认值留空：DataStore 对“文件不存在”返回默认值但不会立刻落盘，
            // 而首次启动必须真正写出默认设置（7.3），因此由 [LedgerStore.load] 显式写入。
            val dataStore = DataStoreFactory.create(
                serializer = LedgerPayloadSerializer(""),
                corruptionHandler = ReplaceFileCorruptionHandler { _ ->
                    corruptionDetected.set(true)
                    LedgerPayload("")
                },
                migrations = emptyList(),
                scope = scope,
                produceFile = { primaryFile },
            )
            return LedgerStore(
                dataStore = dataStore,
                primaryFile = primaryFile,
                backupFile = backupFile,
                zoneId = zoneId,
                defaultLedger = SalaryDefaults.ledger,
                firstLaunch = firstLaunch,
                corruptionDetected = corruptionDetected,
            )
        }

        /**
         * 原子的整文件写入：先写同目录的临时文件，再重命名覆盖目标文件。
         *
         * 与 7.2 的 DataStore 写入互补，备份文件由这里写入，避免备份只写了一半。
         */
        internal fun writeTextAtomically(file: File, text: String) {
            val dir = file.parentFile ?: throw IOException("文件缺少父目录：${file.absolutePath}")
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("无法创建目录：${dir.absolutePath}")
            }
            val temp = File(dir, "${file.name}.tmp")
            temp.writeText(text, Charsets.UTF_8)
            try {
                Files.move(
                    temp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                if (temp.exists()) {
                    temp.delete()
                }
            }
        }
    }
}
