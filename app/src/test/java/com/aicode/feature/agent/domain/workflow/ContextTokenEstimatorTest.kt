package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.settings.domain.model.ModelContextPolicy
import com.aicode.feature.settings.domain.model.ModelMetadata
import com.google.gson.Gson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTokenEstimatorTest {
    private val legacyGson = Gson()

    @Test
    fun newlyAppendedToolOutputCountsAgainstPreviousUsage() {
        val before = listOf(AgentMessage.UserMessage(content = "request"))
        val after = before + AgentMessage.ToolResultMessage(id = "call", toolName = "readFile", result = "汉".repeat(25_000))
        val baseline = ContextTokenEstimator.estimate("system", before, emptyList())
        val current = ContextTokenEstimator.estimate("system", after, emptyList())
        assertTrue(ContextTokenEstimator.calibrated(current, baseline, 110_000) >= 135_000)
    }

    @Test
    fun realUsageAnchorsPredictionEvenWhenEstimateIsHigher() {
        assertEquals(12_000, ContextTokenEstimator.calibrated(22_000, 20_000, 10_000))
        assertEquals(22_000, ContextTokenEstimator.calibrated(22_000, 20_000, 0))
    }

    @Test
    fun mixedAsciiCjkAndEscapesMatchLegacyConcatenation() {
        val tool = TestTool(
            name = "edit_file",
            description = "编辑文件 \"quoted\" \\ slash\n第二行",
            parameters = mapOf(
                "path" to ToolParameter(
                    name = "path",
                    type = ParameterType.STRING,
                    description = "文件路径 \"x\"\\y\n汉"
                )
            )
        )
        val systemPrompt = "系统 \"prompt\" \\ slash\n" + "a".repeat(53)
        val messages = listOf(
            AgentMessage.UserMessage(content = "你好 \"quoted\" \\ slash\n" + "x".repeat(37)),
            AgentMessage.AssistantMessage(
                content = "assistant 文本",
                reasoning = "reasoning \"...\"\n" + "汉".repeat(19),
                toolCalls = listOf(
                    ToolCall("call1", "readFile", mapOf("path" to JsonPrimitive("/tmp/a \"b\"\\c\n中"))),
                    ToolCall("call2", "writeFile", mapOf("content" to JsonPrimitive("内容 \"x\"\n" + "y".repeat(31))))
                ),
                images = listOf(AgentImage("image/png", "aGVsbG8="))
            ),
            AgentMessage.ToolResultMessage(
                toolName = "readFile",
                result = "raw result \"x\"\\y\n" + "汉".repeat(23)
            ),
            AgentMessage.ToolResultMessage(
                toolName = "editFile",
                result = """{"status":"success","data":{"status":"edited","path":"/repo/a.kt","replacements":1,"added_lines":2,"removed_lines":1,"hunks":[{"diff":"+a\n-b"}]}}"""
            ),
            AgentMessage.ToolResultMessage(
                toolName = "writeFile",
                result = "ignored",
                modelResult = "投影结果 \"x\"\n" + "z".repeat(17)
            )
        )

        assertEquals(
            legacyEstimate(systemPrompt, messages, listOf(tool)),
            ContextTokenEstimator.estimate(systemPrompt, messages, listOf(tool))
        )
    }

    @Test
    fun asciiRoundingHappensOncePerMessageAtConservativeCharsPerToken() {
        val messages = listOf(
            AgentMessage.UserMessage(content = "a".repeat(5)),
            AgentMessage.AssistantMessage(content = "b".repeat(4), reasoning = "汉".repeat(2)),
            AgentMessage.ToolResultMessage(toolName = "readFile", result = "c".repeat(7))
        )

        assertEquals(
            legacyEstimate("system", messages, emptyList(), ModelContextPolicy.COMPACTION_CHARS_PER_TOKEN),
            ContextTokenEstimator.estimate("system", messages, emptyList(), ModelContextPolicy.COMPACTION_CHARS_PER_TOKEN)
        )
    }

    @Test
    fun manyToolCallsAndLargeResultAreCountedWithoutTruncation() {
        val argument = JsonPrimitive("a\"b\\c\n" + "汉".repeat(500) + "x".repeat(1_500))
        val toolCalls = (1..80).map { index ->
            ToolCall("call$index", "tool_$index", mapOf("payload" to argument))
        }
        val largeResult = "结果 \"quoted\" \\ slash\n" + "汉".repeat(200_000) + "z".repeat(200_000)
        val messages = listOf(
            AgentMessage.AssistantMessage(content = "start", reasoning = "think", toolCalls = toolCalls),
            AgentMessage.ToolResultMessage(toolName = "readFile", result = largeResult)
        )
        val tools = listOf(
            TestTool(
                name = "tool_1",
                description = "large schema description",
                parameters = mapOf(
                    "payload" to ToolParameter(
                        name = "payload",
                        type = ParameterType.STRING,
                        description = "大参数 \"x\"\\y\n" + "汉".repeat(20)
                    )
                )
            )
        )

        val estimated = ContextTokenEstimator.estimate("system", messages, tools)

        assertEquals(legacyEstimate("system", messages, tools), estimated)
        assertTrue("大结果不能被截断", estimated > 200_000)
    }

    @Test
    fun inputLimitOverridesLargerSharedContext() {
        assertEquals(272_000, ModelContextPolicy.effectiveInputBudget(
            ModelMetadata(id = "model", contextTokens = 400_000, inputTokens = 272_000, outputTokens = 128_000)))
    }

    @Test
    fun contextReservesOutputSpace() {
        val metadata = ModelMetadata(id = "model", contextTokens = 128_000)
        assertEquals(8_192, ModelContextPolicy.outputReserveTokens(metadata))
        assertEquals(119_808, ModelContextPolicy.effectiveInputBudget(metadata))
    }

    @Test
    fun chineseIsNotCountedAsFourCharactersPerToken() {
        assertEquals(100, ModelContextPolicy.estimateTextTokens("汉".repeat(100)))
        assertEquals(25, ModelContextPolicy.estimateTextTokens("a".repeat(100)))
        assertEquals(536_870_912, ModelContextPolicy.estimateTokens(Int.MAX_VALUE))
    }

    private fun legacyEstimate(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        charsPerToken: Int = ModelContextPolicy.CHARS_PER_TOKEN
    ): Int {
        val total = ModelContextPolicy.estimateTextTokens(systemPrompt, charsPerToken).toLong() +
            tools.sumOf { tool ->
                ModelContextPolicy.estimateTextTokens(
                    tool.name + tool.description + legacyGson.toJson(tool.toJsonSchema()),
                    charsPerToken
                ).toLong() + 16
            } + messages.sumOf { legacyEstimate(it, charsPerToken).toLong() }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun legacyEstimate(message: AgentMessage, charsPerToken: Int): Int {
        val text = when (message) {
            is AgentMessage.UserMessage -> message.content
            is AgentMessage.AssistantMessage ->
                message.content + message.reasoning + message.toolCalls.joinToString { it.name + legacyGson.toJson(it.arguments) }
            is AgentMessage.ToolResultMessage ->
                message.toolName + (message.modelResult ?: modelToolResultText(message.toolName, message.result) ?: message.result)
        }
        val images = when (message) {
            is AgentMessage.UserMessage -> message.images.size
            is AgentMessage.AssistantMessage -> message.images.size
            is AgentMessage.ToolResultMessage -> message.images.size
        }
        return (ModelContextPolicy.estimateTextTokens(text, charsPerToken).toLong() + images * 4_096L + 12)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private class TestTool(
        override val name: String,
        override val description: String,
        override val parameters: Map<String, ToolParameter>
    ) : AgentTool() {
        override suspend fun execute(args: Map<String, JsonElement>): ToolResult = error("not used")
    }
}
