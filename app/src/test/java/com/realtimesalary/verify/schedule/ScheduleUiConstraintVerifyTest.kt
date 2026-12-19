package com.realtimesalary.verify.schedule

import com.realtimesalary.ui.schedule.ScheduleDraft
import com.realtimesalary.data.ScheduleWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T10 独立验收：界面硬约束与「不允许出现的东西」的静态核对。
 *
 * 本机没有设备、没有模拟器，也没有 Compose 测试框架，因此以下项目只能做源码级核对，
 * 结论在验收报告里标注为「静态核对」，不冒充运行时证据：
 * - 底栏三个入口与「首页」右侧的逆转符号；
 * - 排期首页与排期设置页不出现蒂芙尼绿，颜色与字号只引用既有色板与既有样式；
 * - 不存在「结束今日」按钮，锁定提示只有一个「知道了」；
 * - 每秒循环全工程只有一处；
 * - 统计页每秒重组范围只限今日金额文本与月汇总卡两个数字。
 *
 * 另有两条可纯 JVM 断言的规则放在文件末尾：5 分钟粒度与段数 1 至 6 的编辑规则。
 */
class ScheduleUiConstraintVerifyTest {

    private val appSource: String get() = Sources.kotlin("com/realtimesalary/ui/RealTimeSalaryApp.kt")
    private val scheduleHomeSource: String get() = Sources.kotlin("com/realtimesalary/ui/home/ScheduleHomeScreen.kt")
    private val scheduleScreenSource: String get() = Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleScreen.kt")
    private val statsScreenSource: String get() = Sources.kotlin("com/realtimesalary/ui/stats/StatsScreen.kt")
    private val stringsSchedule: String get() = Sources.res("values/strings_schedule.xml")

    // ---------- 底栏与逆转符号 ----------

    @Test
    fun `底栏仍为三个入口且首页带逆转符号`() {
        assertTrue(
            "底栏入口必须仍是首页、统计、设置三个",
            appSource.contains("""private val TABS: List<String> = listOf("首页", "统计", "设置")"""),
        )
        assertEquals("底栏不应出现第四个入口字符串", 1, Sources.count(appSource, "private val TABS"))
        // 逆转符号只挂在「首页」这一格，颜色跟选中态走。
        assertTrue(appSource.contains("if (index == 0 && homeHasTwoPages)"))
        assertTrue(appSource.contains("ReverseSymbol("))
        assertTrue(appSource.contains("tint = contentColor"))

        val reverseSymbol = Sources.kotlin("com/realtimesalary/ui/components/ReverseSymbol.kt")
        // 符号用绘制实现，不引入图标库。
        assertTrue(reverseSymbol.contains("Canvas("))
        assertTrue(reverseSymbol.contains("drawLine("))
        assertEquals("符号本身不得含色值常量", 0, Sources.count(reverseSymbol, "Color(0x"))
        assertEquals("符号不得使用蒂芙尼绿", 0, Sources.count(reverseSymbol, "Tiffany"))
    }

    // ---------- 色板与字号 ----------

    @Test
    fun `排期首页与排期设置页不出现蒂芙尼绿`() {
        val scheduleSideFiles = listOf(
            "com/realtimesalary/ui/schedule/ScheduleScreen.kt",
            "com/realtimesalary/ui/schedule/ScheduleFormat.kt",
            "com/realtimesalary/ui/schedule/ScheduleDraft.kt",
            "com/realtimesalary/ui/home/ScheduleHomeScreen.kt",
            "com/realtimesalary/ui/home/ScheduleHomeFormat.kt",
            "com/realtimesalary/ui/home/ScheduleLock.kt",
            "com/realtimesalary/ui/components/ReverseSymbol.kt",
        )
        for (path in scheduleSideFiles) {
            assertEquals("$path 不得出现蒂芙尼绿", 0, Sources.count(Sources.kotlin(path), "Tiffany"))
        }
    }

    @Test
    fun `蒂芙尼绿全工程只出现在允许的三处位置`() {
        val allowedFiles = setOf("Color.kt", "Common.kt", "StatsScreen.kt")
        val offenders = Sources.allKotlinFiles()
            .filter { it.readText(Charsets.UTF_8).contains("Tiffany") }
            .map { it.name }
            .filterNot { it in allowedFiles }
        assertTrue("蒂芙尼绿出现在未允许的文件：$offenders", offenders.isEmpty())

        // 统计页的两处：月汇总合计金额与当月最高日条纹与金额。
        assertTrue(statsScreenSource.contains("style = AppType.MonthTotal"))
        assertTrue(statsScreenSource.contains("highest -> AppColors.Tiffany"))
        assertTrue(statsScreenSource.contains(".background(if (highest) AppColors.Tiffany else AppColors.PurplePrimary)"))
        // 第三处是既有的结束按钮，排期模式下没有这个按钮。
        val common = Sources.kotlin("com/realtimesalary/ui/components/Common.kt")
        assertTrue(common.contains("fun EndActionButton("))
        assertFalse(scheduleHomeSource.contains("EndActionButton("))
        assertFalse(scheduleScreenSource.contains("EndActionButton("))
    }

    @Test
    fun `排期侧文件无颜色字面量与字号字面量`() {
        val files = listOf(
            "com/realtimesalary/ui/schedule/ScheduleScreen.kt",
            "com/realtimesalary/ui/schedule/ScheduleFormat.kt",
            "com/realtimesalary/ui/schedule/ScheduleDraft.kt",
            "com/realtimesalary/ui/home/ScheduleHomeScreen.kt",
            "com/realtimesalary/ui/home/ScheduleHomeFormat.kt",
            "com/realtimesalary/ui/home/ScheduleLock.kt",
            "com/realtimesalary/ui/components/ReverseSymbol.kt",
        )
        val colorLiteral = Regex("""Color\(0x|Color\(0b|Color\.(Red|Black|White|Green|Blue|Yellow|Gray|Magenta|Cyan)""")
        val spLiteral = Regex("""\b\d+(\.\d+)?\.sp\b""")
        val dpFree = Regex("""fontSize\s*=""")
        for (path in files) {
            val text = Sources.kotlin(path)
            assertFalse("$path 出现颜色字面量", colorLiteral.containsMatchIn(text))
            assertFalse("$path 出现 sp 字面量", spLiteral.containsMatchIn(text))
            assertFalse("$path 直接用 fontSize 设置字号", dpFree.containsMatchIn(text))
        }
    }

    @Test
    fun `字号只引用既有 AppType 样式`() {
        val allowed = setOf(
            "MainAmount", "Timer", "MonthTotal", "Title", "Body",
            "Caption", "Number", "CaptionTnum", "ButtonLabel",
        )
        val files = listOf(
            "com/realtimesalary/ui/schedule/ScheduleScreen.kt",
            "com/realtimesalary/ui/home/ScheduleHomeScreen.kt",
            "com/realtimesalary/ui/RealTimeSalaryApp.kt",
        )
        val matcher = Regex("""AppType\.(\w+)""")
        for (path in files) {
            val text = Sources.kotlin(path)
            for (match in matcher.findAll(text)) {
                val style = match.groupValues[1]
                assertTrue("$path 引用了未定义的样式 AppType.$style", style in allowed)
            }
        }
        // 排期首页主金额 48sp、计时器 32sp 都用既有样式，不新造字号。
        assertTrue(scheduleHomeSource.contains("style = AppType.MainAmount"))
        assertTrue(scheduleHomeSource.contains("style = AppType.Timer"))
    }

    // ---------- 结束今日与撤销 ----------

    @Test
    fun `全工程不存在结束今日按钮`() {
        for (file in Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            text.lineSequence().forEachIndexed { index, line ->
                if (!line.contains("结束今日")) return@forEachIndexed
                val trimmed = line.trim()
                assertTrue(
                    "${file.name}:${index + 1} 出现「结束今日」但不在注释里：$trimmed",
                    trimmed.startsWith("//") || trimmed.startsWith("*") ||
                        trimmed.startsWith("/*") || trimmed.startsWith("*/"),
                )
            }
        }
        // 资源文件里的出现只允许在 XML 注释中，且不得作为字符串值。
        for (file in Sources.allXmlFiles()) {
            val text = file.readText(Charsets.UTF_8)
            text.lineSequence().forEachIndexed { index, line ->
                if (!line.contains("结束今日")) return@forEachIndexed
                val trimmed = line.trim()
                assertTrue(
                    "${file.name}:${index + 1} 出现「结束今日」但不在 XML 注释里：$trimmed",
                    trimmed.startsWith("<!--") || trimmed.startsWith("*"),
                )
            }
        }
    }

    @Test
    fun `排期设置页不再提供今日作废入口，按日期清除改在设置页并保留二次确认`() {
        // 2026-12-19 主人裁决（计划书第 16 节 2026-12-19 第 5 条）：排期设置页底部的今日作废入口移除，
        // 清除指定日期统一放在设置页，入口在「清除全部数据」上方。
        assertFalse("排期设置页不得再出现今日作废入口", scheduleScreenSource.contains("schedule_void_entry"))
        assertFalse("今日作废的文案随入口一并移除", stringsSchedule.contains("schedule_void_"))
        val clearDaysSource = Sources.kotlin("com/realtimesalary/ui/settings/ClearDaysScreen.kt")
        // 清除入口用 ConfirmDialog 弹出二次确认，而不是点一下直接删。
        assertTrue(clearDaysSource.contains("ConfirmDialog"))
        assertTrue(clearDaysSource.contains("此操作不可撤销"))
        val settingsSource = Sources.kotlin("com/realtimesalary/ui/settings/SettingsScreen.kt")
        assertTrue(settingsSource.contains("清除指定日期数据"))
    }

    @Test
    fun `排期侧不提供撤销入口`() {
        val actions = Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleDraft.kt")
        val interfaceBody = actions.substringAfter("interface ScheduleActions {").substringBefore("\n}")
        assertEquals(
            "ScheduleActions 只允许 save 与 voidToday 两个写操作",
            2,
            interfaceBody.lines().count { it.trim().startsWith("suspend fun ") },
        )
        val forbidden = listOf("unvoid", "unVoid", "restoreDay", "undoVoid", "revoke")
        for (file in Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            for (name in forbidden) {
                assertFalse("${file.name} 出现撤销入口 $name", text.contains("fun $name"))
            }
        }
        // 页面上没有「撤销」按钮文案。
        for (file in Sources.allXmlFiles()) {
            val text = file.readText(Charsets.UTF_8)
            assertFalse("${file.name} 出现撤销按钮文案", text.contains(">撤销<"))
        }
    }

    @Test
    fun `排期页第 8 项是纯状态行不含按钮`() {
        val statusRow = functionSlice(scheduleHomeSource, "private fun StatusRow(")
        assertFalse("状态行不得出现按钮", statusRow.contains("Button("))
        assertFalse("状态行不得有点击回调", statusRow.contains("onClick"))
        // 锁定提示只有一个「知道了」，没有跳转出口。
        val lockDialog = functionSlice(appSource, "private fun SwitchLockDialog(")
        assertEquals("锁定提示只允许一个按钮", 1, Sources.count(lockDialog, "TextButton("))
        assertTrue(lockDialog.contains("R.string.schedule_lock_acknowledge"))
        assertEquals(
            "锁定提示不得提供第二个出口",
            1,
            Sources.count(lockDialog, "onClick = onDismiss"),
        )
    }

    // ---------- 每秒循环与重组范围 ----------

    @Test
    fun `全工程只有一个每秒循环且同时推进实时与墙钟`() {
        val hits = mutableListOf<String>()
        for (file in Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            if (Regex("""while\s*\(\s*true\s*\)""").containsMatchIn(text)) hits += file.name
        }
        assertEquals("每秒循环只允许一处，实际出现在 $hits", listOf("RealTimeSalaryApp.kt"), hits)

        val loop = appSource.substringAfter("while (true) {").substringBefore("delay(1_000L)")
        assertTrue("循环必须推进实时模式", loop.contains("app.controller.tick()"))
        assertTrue("循环必须推进排期页墙钟", loop.contains("app.tickWallClock()"))
        // 实时页不得订阅墙钟流。
        val homeScreen = Sources.kotlin("com/realtimesalary/ui/home/HomeScreen.kt")
        assertFalse("实时页不得订阅 wallClock", homeScreen.contains("wallClock"))
    }

    @Test
    fun `统计页每秒重组范围只限今日金额与月汇总卡两个数字`() {
        // 墙钟只作为 State 往下传，顶层不读它的值。
        assertEquals("StatsScreen 顶层只能读一次 wallClock.value", 1, Sources.count(statsScreenSource, "wallClock.value"))
        // 今日金额有三个读取点：月合计派生状态、今日整数分派生状态与今日行金额叶子。
        assertEquals(3, Sources.count(statsScreenSource, "todayAmount.value"))
        val leafIndex = statsScreenSource.indexOf("private fun TodayAmountText(")
        assertTrue("今日金额叶子必须存在", leafIndex > 0)
        assertTrue(
            "三处读取必须在派生状态与今日金额叶子内",
            statsScreenSource.indexOf("todayAmount.value") < leafIndex &&
                statsScreenSource.lastIndexOf("todayAmount.value") > leafIndex,
        )
        assertTrue(statsScreenSource.contains("derivedStateOf"))
        // 0.3.0 T10：非今日行金额随生长动画增长，读同一个 Animatable，不读逐秒状态。
        assertTrue(statsScreenSource.contains("private fun GrowingAmountText("))
        val growingStart = statsScreenSource.indexOf("private fun GrowingAmountText(")
        val growingSlice = statsScreenSource.substring(growingStart)
        assertFalse("非今日行金额不得读逐秒状态", growingSlice.substringBefore("\n@Composable").contains("todayAmount"))
        // 日行本体不读逐秒状态：DayRow 函数体内不得出现 todayAmount.value。
        val dayRow = functionSlice(statsScreenSource, "private fun DayRow(")
        assertFalse("日行本体不得读逐秒金额", dayRow.contains("todayAmount.value"))
        // 条纹动画参数不受排期影响；0.3.0 T10 改用弹簧参数，不再用固定时长与缓动曲线。
        assertTrue(statsScreenSource.contains("StatsSpec.SPRING_DAMPING_RATIO"))
        assertTrue(statsScreenSource.contains("StatsSpec.SPRING_STIFFNESS"))
    }

    @Test
    fun `排期首页墙钟不作为 remember 的键`() {
        assertEquals(2, Sources.count(scheduleHomeSource, "wallClock.value"))
        scheduleHomeSource.lineSequence().forEachIndexed { index, line ->
            if (line.contains("remember(")) {
                assertFalse(
                    "ScheduleHomeScreen.kt:${index + 1} 不得把墙钟当 remember 的键：${line.trim()}",
                    line.contains("wallClock"),
                )
            }
        }
        // 两处读取墙钟都在 derivedStateOf 的 lambda 内：本行或前后两行出现 derivedStateOf。
        val lines = scheduleHomeSource.lines()
        lines.forEachIndexed { index, line ->
            if (line.contains("wallClock.value")) {
                val context = lines.subList(maxOf(0, index - 2), minOf(lines.size, index + 2)).joinToString("\n")
                assertTrue(
                    "ScheduleHomeScreen.kt:${index + 1} 的墙钟读取必须在 derivedStateOf 内",
                    context.contains("derivedStateOf"),
                )
            }
        }
    }

    // ---------- 依赖与文案集中 ----------

    @Test
    fun `不新增依赖`() {
        val gradle = Sources.moduleDir.resolve("build.gradle.kts").readText(Charsets.UTF_8)
        val expected = listOf(
            "implementation(libs.androidx.core.ktx)",
            "implementation(libs.androidx.activity.compose)",
            "implementation(platform(libs.androidx.compose.bom))",
            "implementation(libs.androidx.compose.ui)",
            "implementation(libs.androidx.compose.material3)",
            "implementation(libs.kotlinx.serialization.json)",
            "implementation(libs.androidx.datastore)",
            "testImplementation(libs.junit)",
        )
        for (line in expected) {
            assertTrue("依赖清单缺少 $line", gradle.contains(line))
        }
        assertEquals(
            "依赖行数必须与清单一致，不得新增",
            expected.size,
            gradle.lines().count { it.trim().matches(Regex("""(implementation|testImplementation)\(.+\)""")) },
        )
        assertFalse("不得引入图标库", gradle.contains("icons"))
        assertFalse("不得引入 Compose 测试框架以外的测试库", gradle.contains("robolectric"))
    }

    @Test
    fun `排期文案集中在 strings_schedule 且不含结束今日`() {
        val keyCount = Regex("""<string name="([^"]+)"""").findAll(stringsSchedule).count()
        assertTrue("排期文案键数应不少于 42，实际 $keyCount", keyCount >= 42)
        // 字符串值里不得出现「结束今日」；注释里提到该措辞属于说明，不算文案。
        for (line in stringsSchedule.lines()) {
            if (line.trim().startsWith("<string") && line.contains("结束今日")) {
                throw AssertionError("排期文案值出现「结束今日」：${line.trim()}")
            }
        }
        assertTrue(stringsSchedule.contains("schedule_home_toggle_description"))
        // 既有 strings.xml 不得加入排期键，避免与既有文案混放。
        val base = Sources.res("values/strings.xml")
        assertFalse(base.contains("schedule_"))
    }

    // ---------- 设置页编辑规则（纯 JVM 断言） ----------

    @Test
    fun `时间编辑按 5 分钟粒度且段数为 1 至 6`() {
        val draft = ScheduleDraft.default
        assertEquals(1, draft.count)
        assertEquals(540, draft.windows[0].startMinute)
        assertEquals(720, draft.windows[0].endMinute)
        assertEquals(1.0, draft.windows[0].multiplier, 0.0)

        val stepped = draft.stepStart(0, 1)
        assertEquals("上班时刻加一档为 5 分钟", 545, stepped.windows[0].startMinute)
        assertEquals("再退两档为 535", 535, stepped.stepStart(0, -2).windows[0].startMinute)

        // 下班时刻的环包含 1440，即当日 24:00：从 720 起走 144 档（每档 5 分钟）正好到 1440。
        var endDraft = draft
        repeat(144) { endDraft = endDraft.stepEnd(0, 1) }
        assertEquals(1440, endDraft.windows[0].endMinute)

        assertEquals("段数下限 1", 1, draft.withCount(0).count)
        assertEquals("段数上限 6", 6, draft.withCount(9).count)
        assertTrue("新增段接在上一段下班之后", draft.withCount(2).windows[1].startMinute >= 720)
    }

    @Test
    fun `跨午夜的下班时刻在界面标注次日`() {
        val cross = ScheduleWindow(1320, 120, 1.0)
        assertTrue(cross.crossesMidnight)
        assertEquals(240, cross.durationMinutes)
        // 首页第 9 项的起止文案带「次日」。
        assertEquals("22:00 - 次日 02:00", com.realtimesalary.ui.home.ScheduleHomeText.windowSpan(1320, 120))
        assertEquals("09:00 - 12:00", com.realtimesalary.ui.home.ScheduleHomeText.windowSpan(540, 720))
    }

    // ---------- 工具 ----------

    /** 从 [signature] 起截到下一个声明之前，用于只检查某一个函数的函数体。 */
    private fun functionSlice(text: String, signature: String): String {
        val start = text.indexOf(signature)
        check(start >= 0) { "找不到函数 $signature" }
        val endCandidates = listOf(
            text.indexOf("\n@Composable", start + signature.length),
            text.indexOf("\nprivate fun ", start + signature.length),
            text.indexOf("\nfun ", start + signature.length),
        ).filter { it > 0 }
        val end = endCandidates.minOrNull() ?: text.length
        return text.substring(start, end)
    }
}
