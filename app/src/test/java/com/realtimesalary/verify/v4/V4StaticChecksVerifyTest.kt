package com.realtimesalary.verify.v4

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v0.4 独立验收专项 10：交接文档 7.2 的八条静态核对。
 *
 * 与 verify/v3 的静态核对独立编写，不复用其夹具；禁用词与循环模式用转义串和运行时拼接，
 * 避免本文件自身被扫描命中。实际行号由命令行另行实测并写入报告，本文件不钉行号。
 */
class V4StaticChecksVerifyTest {

    private val loopPattern = Regex("while" + "\\s*\\(\\s*true\\s*\\)")
    private val forbiddenFreeze = "\u51bb\u7ed3"
    private val forbiddenEndToday = "\u7ed3\u675f\u4eca\u65e5"

    @Test
    fun `7_2 第一条 每秒循环唯一且只在 RealTimeSalaryApp`() {
        val mainHits = mutableListOf<Pair<String, Int>>()
        for (file in V4Sources.allKotlinFiles()) {
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (loopPattern.containsMatchIn(line)) {
                    mainHits += V4Sources.shortPath(file, V4Sources.mainJava) to (index + 1)
                }
            }
        }
        assertEquals(
            "主源码里的循环只应出现在 RealTimeSalaryApp.kt",
            listOf("com/realtimesalary/ui/RealTimeSalaryApp.kt"),
            mainHits.map { it.first }.distinct(),
        )
        assertEquals("RealTimeSalaryApp.kt 内只能有一处该循环", 1, mainHits.size)
        val appLines = V4Sources.kotlin("com/realtimesalary/ui/RealTimeSalaryApp.kt").lines()
        val line = appLines[mainHits.single().second - 1]
        assertTrue("命中行应为循环本身：$line", line.trim().startsWith("while"))

        // 测试源码里除旧约束测试的字符串与 verify/v3 自身外不得再出现该模式。
        val testRoot = File(V4Sources.moduleDir, "src/test/java")
        val excluded = listOf("verify/v4", "verify/v3")
        val testHits = testRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f -> excluded.none { f.invariantSeparatorsPath.contains("/$it/") } }
            .filter { file -> file.readText(Charsets.UTF_8).lines().any { loopPattern.containsMatchIn(it) } }
            .map { it.name }
            .toList()
        assertEquals(listOf("ScheduleUiConstraintVerifyTest.kt"), testHits)
    }

    @Test
    fun `7_2 第二条 禁用词只存在于主源码注释 无界面文案与字段`() {
        var hits = 0
        for (file in V4Sources.allKotlinFiles()) {
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (line.contains(forbiddenFreeze)) {
                    hits += 1
                    val trimmed = line.trim()
                    assertTrue(
                        "该词只能出现在注释：${V4Sources.shortPath(file, V4Sources.mainJava)}:${index + 1} → $trimmed",
                        trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*"),
                    )
                    assertFalse(trimmed.contains("Text(") || trimmed.contains("stringResource"))
                }
            }
        }
        assertTrue("主源码应仍有既有注释命中（如实记录）", hits >= 1)
        for (file in V4Sources.allXmlFiles()) {
            assertFalse("资源文件中不得出现该词：${file.name}", file.readText(Charsets.UTF_8).contains(forbiddenFreeze))
        }
    }

    @Test
    fun `7_2 第三条 结束今日只存在于注释 无界面文案与按钮`() {
        for (file in V4Sources.allKotlinFiles()) {
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                if (line.contains(forbiddenEndToday)) {
                    val trimmed = line.trim()
                    assertTrue(
                        "该词只能出现在注释：${V4Sources.shortPath(file, V4Sources.mainJava)}:${index + 1} → $trimmed",
                        trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*"),
                    )
                }
            }
        }
        for (file in V4Sources.allXmlFiles()) {
            val lines = file.readText(Charsets.UTF_8).lines()
            lines.forEachIndexed { index, line ->
                if (line.contains(forbiddenEndToday)) {
                    assertTrue(
                        "资源里的该词只能是 XML 注释：${file.name}:${index + 1}",
                        line.trim().startsWith("<!--"),
                    )
                }
            }
            assertFalse(
                "不得存在同名的字符串资源值：${file.name}",
                Regex(">\\s*" + forbiddenEndToday + "\\s*<").containsMatchIn(file.readText(Charsets.UTF_8)),
            )
        }
    }

    @Test
    fun `7_2 第四条 蒂芙尼绿只用于结束按钮与统计页本月合计和最高日`() {
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V4Sources.allKotlinFiles()) {
            val count = V4Sources.count(file.readText(Charsets.UTF_8), "AppColors.Tiffany")
            if (count > 0) hitsByFile[V4Sources.shortPath(file, V4Sources.mainJava)] = count
        }
        assertEquals(
            "蒂芙尼绿引用只应出现在 Common.kt 与 StatsScreen.kt",
            setOf(
                "com/realtimesalary/ui/components/Common.kt",
                "com/realtimesalary/ui/stats/StatsScreen.kt",
            ),
            hitsByFile.keys,
        )
        assertEquals("Common.kt 应为 2 处", 2, hitsByFile["com/realtimesalary/ui/components/Common.kt"])
        assertEquals("StatsScreen.kt 应为 4 处", 4, hitsByFile["com/realtimesalary/ui/stats/StatsScreen.kt"])

        val common = V4Sources.kotlin("com/realtimesalary/ui/components/Common.kt")
        val endStart = common.indexOf("fun EndActionButton(")
        val nextStart = common.indexOf("fun DangerActionButton(")
        assertTrue(endStart >= 0 && nextStart > endStart)
        assertEquals(
            "Common.kt 的两处蒂芙尼绿都在结束按钮内",
            2,
            V4Sources.count(common.substring(endStart, nextStart), "AppColors.Tiffany"),
        )

        val statsLines = V4Sources.kotlin("com/realtimesalary/ui/stats/StatsScreen.kt").lines()
        val codeHits = statsLines.filter { line ->
            val trimmed = line.trim()
            line.contains("AppColors.Tiffany") && !trimmed.startsWith("*") && !trimmed.startsWith("//")
        }
        assertEquals(4, codeHits.size)
        for (line in codeHits) {
            assertTrue(
                "StatsScreen 的蒂芙尼绿只服务本月合计与最高日分支：$line",
                line.contains("color = AppColors.Tiffany") || line.contains("highest"),
            )
        }
        val statsText = statsLines.joinToString("\n")
        assertTrue(statsText.contains("本月合计"))
        assertFalse("排期页不得出现蒂芙尼绿", V4Sources.kotlin("com/realtimesalary/ui/schedule/ScheduleScreen.kt").contains("Tiffany"))
        assertFalse(
            "清除指定日期页不得出现蒂芙尼绿",
            V4Sources.kotlin("com/realtimesalary/ui/settings/ClearDaysScreen.kt").contains("Tiffany"),
        )
        assertFalse(
            "排期首页不得出现蒂芙尼绿",
            V4Sources.kotlin("com/realtimesalary/ui/home/ScheduleHomeScreen.kt").contains("Tiffany"),
        )
    }

    @Test
    fun `7_2 第五条 无色板外颜色 Color 字面量只在 Color_kt 的 12 处`() {
        val pattern = Regex("""Color\(\s*0[xX]""")
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V4Sources.allKotlinFiles()) {
            val count = pattern.findAll(file.readText(Charsets.UTF_8)).count()
            if (count > 0) hitsByFile[V4Sources.shortPath(file, V4Sources.mainJava)] = count
        }
        assertEquals(
            "颜色字面量只应出现在 Color.kt",
            setOf("com/realtimesalary/ui/theme/Color.kt"),
            hitsByFile.keys,
        )
        assertEquals(12, hitsByFile["com/realtimesalary/ui/theme/Color.kt"])
        val colorText = V4Sources.kotlin("com/realtimesalary/ui/theme/Color.kt")
        assertEquals(12, V4Sources.count(colorText, "Color(0x"))
    }

    @Test
    fun `7_2 第六条 表外字号 sp 只在 Type_kt 的七处 fontSize`() {
        val pattern = Regex("""\.sp\b""")
        val hitsByFile = linkedMapOf<String, Int>()
        for (file in V4Sources.allKotlinFiles()) {
            val count = pattern.findAll(file.readText(Charsets.UTF_8)).count()
            if (count > 0) hitsByFile[V4Sources.shortPath(file, V4Sources.mainJava)] = count
        }
        assertEquals("sp 只应出现在 Type.kt", setOf("com/realtimesalary/ui/theme/Type.kt"), hitsByFile.keys)
        val typeText = V4Sources.kotlin("com/realtimesalary/ui/theme/Type.kt")
        val lines = typeText.lines()
        val fontSizeLines = lines.filter { it.contains("fontSize") && it.contains(".sp") }
        assertEquals("Type.kt 的 fontSize 处数应为 7", 7, fontSizeLines.size)
        assertEquals("Type.kt 的 .sp 命中应为 import 加 7 处 fontSize 共 8", 8, hitsByFile["com/realtimesalary/ui/theme/Type.kt"])
    }

    @Test
    fun `7_2 第七条 构建配置与依赖清单未改动`() {
        val files = listOf(
            "gradle/libs.versions.toml",
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
        )
        for (rel in files) {
            assertTrue("依赖配置文件应存在：$rel", File(V4Sources.repoRoot, rel).isFile)
        }
        val diff: String? = try {
            val process = ProcessBuilder(
                "git",
                "diff",
                "--stat",
                "--",
                "gradle/libs.versions.toml",
                "build.gradle.kts",
                "settings.gradle.kts",
                "gradle.properties",
            ).directory(V4Sources.repoRoot).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            val exit = process.waitFor()
            check(exit == 0) { "git diff 退出码 $exit：$output" }
            output
        } catch (error: Exception) {
            null
        }
        if (diff != null) {
            assertEquals("四个构建配置文件相对 HEAD 应无改动", "", diff.trim())
        } else {
            // git 不可用时退化为检查源码未引入新第三方依赖。
            val imports = V4Sources.allKotlinFiles().flatMap { file ->
                file.readLines().filter { it.trim().startsWith("import ") }.map { it.trim() }
            }
            val forbidden = imports.filter { it.startsWith("import io.ktor") || it.startsWith("import org.jetbrains.compose") }
            assertTrue("不得新增第三方依赖导入：$forbidden", forbidden.isEmpty())
        }
    }

    @Test
    fun `7_2 第八条 墙钟代码引用只有两处且都带 collectAsState`() {
        val hits = mutableListOf<Triple<String, Int, String>>()
        for (file in V4Sources.allKotlinFiles()) {
            file.readText(Charsets.UTF_8).lines().forEachIndexed { index, line ->
                val trimmed = line.trim()
                if (line.contains("app.wallClock") && !trimmed.startsWith("*") && !trimmed.startsWith("//")) {
                    hits += Triple(V4Sources.shortPath(file, V4Sources.mainJava), index + 1, line)
                }
            }
        }
        assertEquals("app.wallClock 代码引用只有两处", 2, hits.size)
        assertEquals(
            setOf(
                "com/realtimesalary/ui/home/ScheduleHomeScreen.kt",
                "com/realtimesalary/ui/stats/StatsScreen.kt",
            ),
            hits.map { it.first }.toSet(),
        )
        for ((path, lineNo, line) in hits) {
            assertTrue("每处都必须带 collectAsState()：$path:$lineNo → ${line.trim()}", line.contains("collectAsState()"))
            assertTrue(
                "必须声明为 State<Long> 的 collectAsState 结果：$path:$lineNo",
                line.contains("val wallClock: State<Long> = app.wallClock.collectAsState()"),
            )
            assertFalse("不得直接读取 StateFlow.value", line.contains(".value"))
        }
    }
}
