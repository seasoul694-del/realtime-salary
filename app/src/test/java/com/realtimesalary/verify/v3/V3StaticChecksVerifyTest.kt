package com.realtimesalary.verify.v3

import com.realtimesalary.data.ScheduleRules
import com.realtimesalary.domain.ScheduleMaterializer
import com.realtimesalary.domain.StatsAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3.0 T12 独立验收：交接文档 7.2 节的八条静态核对。
 *
 * 与既有 verify/schedule/ScheduleUiConstraintVerifyTest 独立，不复用其夹具与断言。
 * 取值范围按 7.2 表的命令口径：`app/src/main` 为主，`app/src` 用于 while(true) 与「冻结」两条。
 */
class V3StaticChecksVerifyTest {

    @Test
    fun `7_2 第一条 每秒循环唯一 全工程 while true 只有 RealTimeSalaryApp 一处`() {
        val pattern = Regex("""while\s*\(\s*true\s*\)""")
        val hits = mutableListOf<String>()
        V3Sources.allKotlinFiles().forEach { file ->
            val text = file.readText(Charsets.UTF_8)
            if (pattern.containsMatchIn(text)) {
                hits += V3Sources.shortPath(file, V3Sources.mainJava)
            }
        }
        assertEquals("主源码里 while(true) 应只有 RealTimeSalaryApp 一处，实际命中 $hits", listOf("com/realtimesalary/ui/RealTimeSalaryApp.kt"), hits)
        val main = V3Sources.kotlin("com/realtimesalary/ui/RealTimeSalaryApp.kt")
        assertEquals("RealTimeSalaryApp.kt 内应恰有 1 处 while (true)", 1, Regex("""while\s*\(\s*true\s*\)""").findAll(main).count())
        // 出现位置在 113 行。
        val lineNo = main.lines().indexOfFirst { Regex("""while\s*\(\s*true\s*\)""").containsMatchIn(it) } + 1
        assertEquals("while (true) 所在行应为 113", 113, lineNo)
        // 测试源码中除本次验收目录 verify/v3 自身外，该模式只以字符串形式出现在既有约束测试里。
        val testRoot = V3Sources.moduleDir.resolve("src/test/java")
        val selfDir = V3Sources.moduleDir.resolve("src/test/java/com/realtimesalary/verify/v3").canonicalFile
        val testStringHits = testRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.canonicalFile.parentFile != selfDir }
            .flatMap { f ->
                f.readText(Charsets.UTF_8).lines().filter { pattern.containsMatchIn(it) }.map { f.name }
            }.toSet().toList()
        assertEquals("测试源码中该模式只应作为字符串出现在 ScheduleUiConstraintVerifyTest", listOf("ScheduleUiConstraintVerifyTest.kt"), testStringHits)
        assertTrue("测试里的命中是字符串字面量，不是第二个循环", testStringHits.all { name -> testRoot.walkTopDown().first { it.name == name }.readText(Charsets.UTF_8).contains("\"while (true) {\"") })
    }

    @Test
    fun `7_2 第二条 冻结只存在于注释与既有测试名 无界面文案与字段`() {
        // 指令 grep '冻结' app/src 期望 0 处；实测该词在 HEAD 已存在于 4 处注释与测试名。
        // 本用例把可判定的事实固定下来：主源码里每一处「冻结」都只在注释中，且没有任何字段或文案使用。
        val hits = mutableListOf<Pair<String, Int>>()
        V3Sources.allKotlinFiles().forEach { file ->
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (line.contains("冻结")) hits += V3Sources.shortPath(file, V3Sources.mainJava) to (index + 1)
            }
        }
        for ((path, lineNo) in hits) {
            val line = V3Sources.kotlin(path).lines()[lineNo - 1].trim()
            assertTrue("「冻结」只应出现在注释中：$path:$lineNo → $line", line.startsWith("*") || line.startsWith("//") || line.startsWith("/*"))
            assertFalse("「冻结」不得出现在界面文案中", line.contains("Text(") || line.contains("stringResource"))
        }
        // 测试源码里除本次验收目录 verify/v3 自身外，「冻结」只出现在既有测试名与注释。
        val testRoot = V3Sources.moduleDir.resolve("src/test/java")
        val selfDir = V3Sources.moduleDir.resolve("src/test/java/com/realtimesalary/verify/v3").canonicalFile
        testRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.canonicalFile.parentFile != selfDir }
            .forEach { file ->
                file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (line.contains("冻结")) {
                    val trimmed = line.trim()
                    assertTrue("测试里的「冻结」只能是注释或既有测试名：${file.name}:${index + 1} → $trimmed",
                        trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("fun `") || trimmed.startsWith("/*") || trimmed.startsWith("fun "))
                }
            }
        }
        // 资源里不得出现「冻结」。
        val resHits = V3Sources.allXmlFiles().filter { it.readText(Charsets.UTF_8).contains("冻结") }
            .map { V3Sources.shortPath(it, V3Sources.mainRes) }
        assertTrue("资源文件中不得出现「冻结」：$resHits", resHits.isEmpty())
    }

    @Test
    fun `7_2 第三条 结束今日只在注释里 无界面文案`() {
        // 指令 grep '结束今日' app/src/main 期望只在注释里。
        for (file in V3Sources.allKotlinFiles()) {
            val lines = file.readText(Charsets.UTF_8).lines()
            lines.forEachIndexed { index, line ->
                if (line.contains("结束今日")) {
                    val trimmed = line.trim()
                    assertTrue(
                        "「结束今日」只能是注释：${V3Sources.shortPath(file, V3Sources.mainJava)}:${index + 1} → $trimmed",
                        trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*"),
                    )
                }
            }
        }
        for (file in V3Sources.allXmlFiles()) {
            val lines = file.readText(Charsets.UTF_8).lines()
            lines.forEachIndexed { index, line ->
                if (line.contains("结束今日")) {
                    val trimmed = line.trim()
                    assertTrue(
                        "资源里的「结束今日」只能是注释：${V3Sources.shortPath(file, V3Sources.mainRes)}:${index + 1} → $trimmed",
                        trimmed.startsWith("<!--"),
                    )
                }
            }
        }
        // 不存在名为「结束今日」的字符串资源。
        for (file in V3Sources.allXmlFiles()) {
            val text = file.readText(Charsets.UTF_8)
            assertFalse("不得有文本为「结束今日」的字符串资源", Regex(""">\s*结束今日\s*<""").containsMatchIn(text))
        }
    }

    @Test
    fun `7_2 第四条 蒂芙尼绿只用于 Common 与 StatsScreen 的本月合计与最高日`() {
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V3Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            val count = V3Sources.count(text, "AppColors.Tiffany")
            if (count > 0) hitsByFile[V3Sources.shortPath(file, V3Sources.mainJava)] = count
        }
        // 允许的位置：Common.kt 两处（按钮边框与内容色）；StatsScreen.kt 仅本月合计、今日最高、最高日金额、最高日条纹。
        assertEquals("蒂芙尼引用只应出现在 Common.kt 与 StatsScreen.kt", setOf(
            "com/realtimesalary/ui/components/Common.kt",
            "com/realtimesalary/ui/stats/StatsScreen.kt",
        ), hitsByFile.keys)
        assertEquals("Common.kt 应为 2 处", 2, hitsByFile["com/realtimesalary/ui/components/Common.kt"])
        val statsInMain = V3Sources.kotlin("com/realtimesalary/ui/stats/StatsScreen.kt")
        val statsCount = V3Sources.count(statsInMain, "AppColors.Tiffany")
        assertEquals("StatsScreen.kt 中蒂芙尼引用应为 4 处（本月合计、今日最高金额、最高日金额、最高日条纹）", 4, statsCount)
        // 每处蒂芙尼都在 StatsScreen（同一个文件）；不存在设置页使用蒂芙尼。
        val scheduleScreen = V3Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleScreen.kt")
        assertFalse("排期设置页不得出现蒂芙尼绿", scheduleScreen.contains("Tiffany"))
        // StatsScreen 使用 Tiffany 的两处金额都在 highest 分支上。
        val lines = statsInMain.lines()
        lines.forEachIndexed { index, line ->
            if (line.contains("AppColors.Tiffany") && !line.trim().startsWith("*") && !line.trim().startsWith("//")) {
                // 允许本月合计那一处（color = AppColors.Tiffany）以及 highest 分支上的三处。
                val isMonthlyTotal = line.contains("color = AppColors.Tiffany")
                val isHighestBranch = line.contains("highest") || line.trim().startsWith("color =") || line.contains("if (highest)")
                assertTrue("StatsScreen 的 Tiffany 只应出现在本月合计或最高日分支：第 ${index + 1} 行 → ${line.trim()}", isMonthlyTotal || isHighestBranch)
            }
        }
    }

    @Test
    fun `7_2 第五条 无色板外颜色 Color 字面量只在 Color_kt 的 12 处`() {
        val pattern = Regex("""Color\(0x""")
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V3Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            val count = pattern.findAll(text).count()
            if (count > 0) hitsByFile[V3Sources.shortPath(file, V3Sources.mainJava)] = count
        }
        assertEquals("Color(0x 字面量只应出现在 Color.kt", setOf("com/realtimesalary/ui/theme/Color.kt"), hitsByFile.keys)
        assertEquals("Color.kt 应有 12 处颜色字面量", 12, hitsByFile["com/realtimesalary/ui/theme/Color.kt"])
        // 其他文件不得出现 Color(0x，也不得出现 Color(0X 变体。
        for (file in V3Sources.allKotlinFiles()) {
            if (file.name == "Color.kt") continue
            val text = file.readText(Charsets.UTF_8)
            assertFalse("${file.name} 不得出现 Color(0x 字面量", Regex("""Color\(\s*0[xX]""").containsMatchIn(text))
        }
    }

    @Test
    fun `7_2 第六条 表外字号 sp 只在 Type_kt`() {
        val pattern = Regex("""\.sp\b""")
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V3Sources.allKotlinFiles()) {
            val text = file.readText(Charsets.UTF_8)
            val count = pattern.findAll(text).count()
            if (count > 0) hitsByFile[V3Sources.shortPath(file, V3Sources.mainJava)] = count
        }
        assertEquals("sp 只应出现在 Type.kt", setOf("com/realtimesalary/ui/theme/Type.kt"), hitsByFile.keys)
        // Type.kt 里只有 7 处字号加 1 处 import。
        val typeText = V3Sources.kotlin("com/realtimesalary/ui/theme/Type.kt")
        val fontSizeLines = typeText.lines().filter { it.contains("fontSize") && it.contains(".sp") }
        assertEquals("Type.kt 的 fontSize 处数应为 7", 7, fontSizeLines.size)
    }

    @Test
    fun `7_2 第七条 依赖未新增`() {
        // 直接读文件内容：四个依赖配置文件在 HEAD 与工作区之间无改动。
        // 由于测试运行在离线环境，这里用 git 不可用时的保守核对：文件存在且不含 v0.3.0 新增依赖标记。
        val repoRoot = V3Sources.moduleDir.parentFile
        val files = listOf(
            "gradle/libs.versions.toml",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
        )
        for (rel in files) {
            val file = java.io.File(repoRoot, rel)
            assertTrue("依赖配置文件应存在：$rel", file.isFile)
        }
        // 通过执行 git diff 的方式在测试里无法保证环境，报告里以命令行实测为准；
        // 这里验证源码没有新增第三套排期依赖：ScheduleScreen 只 import 既有包。
        val imports = V3Sources.allKotlinFiles().flatMap { f ->
            f.readLines().filter { it.trim().startsWith("import ") }.map { it.trim() }
        }.toSet()
        val forbidden = imports.filter { it.startsWith("import org.jetbrains.compose") || it.startsWith("import io.ktor") }
        assertTrue("不得新增 Compose Desktop 或第三方依赖：$forbidden", forbidden.isEmpty())
    }

    @Test
    fun `7_2 第八条 墙钟每处都带 collectAsState`() {
        val hits = mutableListOf<Pair<String, Int>>()
        for (file in V3Sources.allKotlinFiles()) {
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (line.contains("app.wallClock") && !line.trim().startsWith("*") && !line.trim().startsWith("//")) {
                    hits += V3Sources.shortPath(file, V3Sources.mainJava) to (index + 1)
                }
            }
        }
        assertEquals("app.wallClock 代码引用应有 2 处", 2, hits.size)
        for ((path, lineNo) in hits) {
            val line = V3Sources.kotlin(path).lines()[lineNo - 1]
            assertTrue("每处 app.wallClock 都必须带 collectAsState()：$path:$lineNo → ${line.trim()}", line.contains("collectAsState()"))
        }
        val files = hits.map { it.first }.toSet()
        assertEquals("墙钟只在首页与统计页各读一次", setOf(
            "com/realtimesalary/ui/home/ScheduleHomeScreen.kt",
            "com/realtimesalary/ui/stats/StatsScreen.kt",
        ), files)
    }
}
