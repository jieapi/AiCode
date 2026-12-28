package com.aicode

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 主题图标守卫：图标必须经 AppIcon 渲染，才能按位置键或 Feather 图形名命中主题。
 * 除 AppIcon 自身外不允许直接使用 Material3 Icon，避免新增图标漏接主题。
 */
class IconUsageGuardTest {
    private val forbidden = Regex("""\bandroidx\.compose\.material3\.Icon\b""")

    @Test
    fun iconsOnlyRenderThroughAppIcon() {
        val packageRoot = File(sourceRoot(), "com/aicode")
        val violations = mutableListOf<String>()
        packageRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val path = file.relativeTo(packageRoot).invariantSeparatorsPath
                if (path == "core/ui/AppIcon.kt") return@forEach
                file.readLines().forEachIndexed { index, line ->
                    val trimmed = line.trim()
                    if (forbidden.containsMatchIn(trimmed)) {
                        violations += "$path:${index + 1}: ${trimmed}"
                    }
                }
            }
        assertTrue(
            "图标请使用 com.aicode.core.ui.AppIcon 渲染，不要直接使用 Material3 Icon：\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    private fun sourceRoot(): File {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        val root = candidates.firstOrNull { it.isDirectory }
        if (root == null) {
            fail("找不到源码根目录（Gradle 单测工作目录应为 app/，IDE 应为仓库根），已尝试：${candidates.joinToString("、") { it.absolutePath }}")
        }
        return root!!
    }
}
