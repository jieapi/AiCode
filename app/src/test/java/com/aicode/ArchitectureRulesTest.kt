package com.aicode

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * 架构守护：纯 JVM 源码文本扫描 `app/src/main/java/com/aicode` 下全部 .kt，逐行匹配子串，
 * 统计跨层 / 跨 feature 引用并按棘轮基线只拦新增。
 *
 * Gradle 单测的工作目录是模块根 app/，IDE 从仓库根运行时退回 app/src/main/java。
 */
class ArchitectureRulesTest {

    // 零容忍：core 不得引用任何 feature
    private val CORE_MUST_NOT_DEPEND_ON_FEATURE_BASELINE = 0

    // 棘轮：只拦新增，存量随修复逐步下调
    private val PRESENTATION_TO_DATA_BASELINE = mapOf(
        "agent" to 40,
        "agreement" to 1,
        "backup" to 1,
        "credentials" to 7,
        "editor" to 13,
        "git" to 2,
        "plugin" to 39,
        "settings" to 131,
        "terminal" to 6,
        "workspace" to 4,
    )

    // 棘轮：只拦新增，存量随修复逐步下调
    private val DOMAIN_TO_DATA_BASELINE = mapOf(
        "agent" to 95,
        "backup" to 1,
        "editor" to 12,
        "execution" to 11,
        "git" to 3,
        "onboarding" to 2,
        "plugin" to 16,
        "settings" to 6,
        "starprompt" to 4,
        "terminal" to 6,
        "workspace" to 11,
    )

    // 棘轮：只拦新增，存量随修复逐步下调
    private val FEATURE_TO_OTHER_PRESENTATION_BASELINE = mapOf(
        "agent" to 12,
        "credentials" to 3,
        "editor" to 4,
        "plugin" to 6,
        "settings" to 37,
        "starprompt" to 2,
        "workspace" to 1,
    )

    // 零容忍：agent 不得引用 plugin（hooks / 外部会话 / 聊天显示 / 贡献源均经 agent 侧端口）
    private val AGENT_TO_PLUGIN_BASELINE = 0

    // 零容忍：execution 作为共享内核不得引用任何其他 feature（自身 execution.* 除外）
    private val EXECUTION_TO_OTHER_FEATURE_BASELINE = 0

    private val FEATURE_FILE = Regex("^feature/([a-z]+)/")
    private val PRESENTATION_FILE = Regex("^feature/([a-z]+)/presentation/")
    private val DOMAIN_FILE = Regex("^feature/([a-z]+)/domain/")
    private val ANY_FEATURE_DATA = Regex("com\\.aicode\\.feature\\.[a-z]+\\.data\\.")
    private val ANY_FEATURE_PRESENTATION = Regex("com\\.aicode\\.feature\\.([a-z]+)\\.presentation\\.")
    private val CORE_FORBIDDEN_REFERENCE = "com.aicode.feature."
    private val AGENT_FORBIDDEN_REFERENCE = "com.aicode.feature.plugin."
    private val OTHER_FEATURE_FROM_EXECUTION = Regex("com\\.aicode\\.feature\\.(?!execution\\.)")

    @Test
    fun architectureRulesDoNotRegress() {
        val scan = scanSources()
        val ratchet = Ratchet()
        ratchet.check("R1 coreMustNotDependOnFeature", "core", scan.coreToFeature, CORE_MUST_NOT_DEPEND_ON_FEATURE_BASELINE)
        ratchet.check("R2 presentationMustNotReachData", scan.presentationToData, PRESENTATION_TO_DATA_BASELINE)
        ratchet.check("R3 domainMustNotReachData", scan.domainToData, DOMAIN_TO_DATA_BASELINE)
        ratchet.check("R4 featureMustNotReachOtherPresentation", scan.featureToOtherPresentation, FEATURE_TO_OTHER_PRESENTATION_BASELINE)
        ratchet.check("R5 agentMustNotReachPlugin", "feature/agent", scan.agentToPlugin, AGENT_TO_PLUGIN_BASELINE)
        ratchet.check("R6 executionMustNotReachOtherFeatures", "feature/execution", scan.executionToOtherFeature, EXECUTION_TO_OTHER_FEATURE_BASELINE)
        val message = (ratchet.failures + ratchet.hints).joinToString("\n")
        assertTrue(message, ratchet.failures.isEmpty())
    }

    @Test
    fun printCurrentCounts() {
        val scan = scanSources()
        println(
            listOf(
                countLine("R1 coreMustNotDependOnFeature", "core", scan.coreToFeature.size, CORE_MUST_NOT_DEPEND_ON_FEATURE_BASELINE),
                countTable("R2 presentationMustNotReachData", scan.presentationToData, PRESENTATION_TO_DATA_BASELINE),
                countTable("R3 domainMustNotReachData", scan.domainToData, DOMAIN_TO_DATA_BASELINE),
                countTable("R4 featureMustNotReachOtherPresentation", scan.featureToOtherPresentation, FEATURE_TO_OTHER_PRESENTATION_BASELINE),
                countLine("R5 agentMustNotReachPlugin", "agent", scan.agentToPlugin.size, AGENT_TO_PLUGIN_BASELINE),
                countLine("R6 executionMustNotReachOtherFeatures", "execution", scan.executionToOtherFeature.size, EXECUTION_TO_OTHER_FEATURE_BASELINE),
            ).joinToString("\n")
        )
    }

    private class Violation(val path: String, val line: Int, val text: String) {
        override fun toString() = "$path:$line: ${text.trim()}"
    }

    private class Scan(
        val coreToFeature: List<Violation>,
        val presentationToData: Map<String, List<Violation>>,
        val domainToData: Map<String, List<Violation>>,
        val featureToOtherPresentation: Map<String, List<Violation>>,
        val agentToPlugin: List<Violation>,
        val executionToOtherFeature: List<Violation>,
    )

    private class Ratchet {
        val failures = mutableListOf<String>()
        val hints = mutableListOf<String>()

        fun check(rule: String, source: String, violations: List<Violation>, baseline: Int) {
            when {
                violations.size > baseline -> failures += buildString {
                    append("[$rule] 来源 $source 当前 ${violations.size} 处，超出基线 $baseline 处：")
                    violations.forEach { append("\n  $it") }
                }
                violations.size < baseline -> hints +=
                    "[$rule] 来源 $source 当前 ${violations.size} 处，低于基线 $baseline 处，可把基线下调到 ${violations.size}"
            }
        }

        fun check(rule: String, violations: Map<String, List<Violation>>, baseline: Map<String, Int>) {
            (violations.keys + baseline.keys).sorted().forEach { feature ->
                check(rule, "feature/$feature", violations[feature].orEmpty(), baseline[feature] ?: 0)
            }
        }
    }

    private fun scanSources(): Scan {
        val packageRoot = File(sourceRoot(), "com/aicode")
        val coreToFeature = mutableListOf<Violation>()
        val presentationToData = mutableMapOf<String, MutableList<Violation>>()
        val domainToData = mutableMapOf<String, MutableList<Violation>>()
        val featureToOtherPresentation = mutableMapOf<String, MutableList<Violation>>()
        val agentToPlugin = mutableListOf<Violation>()
        val executionToOtherFeature = mutableListOf<Violation>()

        packageRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(packageRoot).invariantSeparatorsPath to it }
            .sortedBy { it.first }
            .forEach { (path, file) ->
                val feature = FEATURE_FILE.find(path)?.groupValues?.get(1)
                val presentation = PRESENTATION_FILE.find(path)?.groupValues?.get(1)
                val domain = DOMAIN_FILE.find(path)?.groupValues?.get(1)
                file.readLines().forEachIndexed { index, text ->
                    val violation = Violation(path, index + 1, text)
                    if (path.startsWith("core/") && text.contains(CORE_FORBIDDEN_REFERENCE)) {
                        coreToFeature += violation
                    }
                    if (presentation != null && ANY_FEATURE_DATA.containsMatchIn(text)) {
                        presentationToData.getOrPut(presentation) { mutableListOf() }.add(violation)
                    }
                    if (domain != null && ANY_FEATURE_DATA.containsMatchIn(text)) {
                        domainToData.getOrPut(domain) { mutableListOf() }.add(violation)
                    }
                    if (feature != null && ANY_FEATURE_PRESENTATION.findAll(text).any { it.groupValues[1] != feature }) {
                        featureToOtherPresentation.getOrPut(feature) { mutableListOf() }.add(violation)
                    }
                    if (path.startsWith("feature/agent/") && text.contains(AGENT_FORBIDDEN_REFERENCE)) {
                        agentToPlugin += violation
                    }
                    if (path.startsWith("feature/execution/") && OTHER_FEATURE_FROM_EXECUTION.containsMatchIn(text)) {
                        executionToOtherFeature += violation
                    }
                }
            }
        return Scan(coreToFeature, presentationToData, domainToData, featureToOtherPresentation, agentToPlugin, executionToOtherFeature)
    }

    private fun sourceRoot(): File {
        val candidates = listOf(File("src/main/java"), File("app/src/main/java"))
        val root = candidates.firstOrNull { it.isDirectory }
        if (root == null) {
            fail("找不到源码根目录（Gradle 单测工作目录应为 app/，IDE 应为仓库根），已尝试：${candidates.joinToString("、") { it.absolutePath }}")
        }
        return root!!
    }

    private fun countLine(rule: String, key: String, count: Int, baseline: Int) = "$rule:\n  $key = $count (baseline $baseline)"

    private fun countTable(rule: String, violations: Map<String, List<Violation>>, baseline: Map<String, Int>): String =
        (violations.keys + baseline.keys).sorted().joinToString(prefix = "$rule:\n", separator = "\n") { feature ->
            "  $feature = ${violations[feature].orEmpty().size} (baseline ${baseline[feature] ?: 0})"
        }
}
