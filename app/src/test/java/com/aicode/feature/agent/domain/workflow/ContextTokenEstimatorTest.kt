package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.token.TokenModelFamily
import com.aicode.feature.agent.domain.token.TokenTextEstimator
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.google.gson.Gson
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextTokenEstimatorTest {
    private val emptyTool = object : AgentTool() {
        override val name = ""
        override val description = ""
        override val parameters: Map<String, ToolParameter> = emptyMap()
        override suspend fun execute(args: Map<String, JsonElement>): ToolResult = ToolResult.Success(JsonPrimitive(""))
        override fun toJsonSchema(): Map<String, Any> = emptyMap()
    }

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

    @Test
    fun completeUsageSkipsEstimationAndLambdas() {
        var estimateCalls = 0
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi", inputTokens = 120, outputTokens = 30),
            status = "success",
            hasOutputContent = true,
            estimateInput = { estimateCalls++; 999 },
            estimateOutput = { estimateCalls++; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(120, 30, false), result)
        assertEquals(0, estimateCalls)
    }

    @Test
    fun missingUsageOnSuccessEstimatesBoth() {
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi"),
            status = "success",
            hasOutputContent = true,
            estimateInput = { 100 },
            estimateOutput = { 20 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(100, 20, true), result)
    }

    @Test
    fun missingInputOnlyIsEstimated() {
        var outputEstimated = false
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi", outputTokens = 40),
            status = "success",
            hasOutputContent = true,
            estimateInput = { 70 },
            estimateOutput = { outputEstimated = true; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(70, 40, true), result)
        assertFalse(outputEstimated)
    }

    @Test
    fun missingOutputWithContentIsEstimated() {
        var inputEstimated = false
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "hi", inputTokens = 80),
            status = "success",
            hasOutputContent = true,
            estimateInput = { inputEstimated = true; 999 },
            estimateOutput = { 25 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(80, 25, true), result)
        assertFalse(inputEstimated)
    }

    @Test
    fun missingOutputWithoutContentStaysZero() {
        var estimateCalls = 0
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "", inputTokens = 80),
            status = "success",
            hasOutputContent = false,
            estimateInput = { estimateCalls++; 999 },
            estimateOutput = { estimateCalls++; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(80, 0, false), result)
        assertEquals(0, estimateCalls)
    }

    @Test
    fun errorWithoutOutputKeepsReportedUsage() {
        var estimateCalls = 0
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "", inputTokens = 150),
            status = "error",
            hasOutputContent = false,
            estimateInput = { estimateCalls++; 999 },
            estimateOutput = { estimateCalls++; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(150, 0, false), result)
        assertEquals(0, estimateCalls)
    }

    @Test
    fun errorWithOutputEstimatesBoth() {
        val result = ContextTokenEstimator.resolveUsage(
            reported = null,
            status = "error",
            hasOutputContent = true,
            estimateInput = { 60 },
            estimateOutput = { 15 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(60, 15, true), result)
    }

    @Test
    fun cancelledWithoutOutputEstimatesInput() {
        var outputEstimated = false
        val result = ContextTokenEstimator.resolveUsage(
            reported = null,
            status = "cancelled",
            hasOutputContent = false,
            estimateInput = { 90 },
            estimateOutput = { outputEstimated = true; 999 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(90, 0, true), result)
        assertFalse(outputEstimated)
    }

    @Test
    fun reportedNonzeroTokensAreNotOverwritten() {
        var inputEstimated = false
        val result = ContextTokenEstimator.resolveUsage(
            reported = AIResponse(content = "partial", inputTokens = 200),
            status = "error",
            hasOutputContent = true,
            estimateInput = { inputEstimated = true; 999 },
            estimateOutput = { 30 }
        )
        assertEquals(ContextTokenEstimator.TokenUsageResolution(200, 30, true), result)
        assertFalse(inputEstimated)
    }

    @Test
    fun modelFamilyRecognizesVersionsAndVendors() {
        assertEquals(TokenModelFamily.GEMINI, TokenTextEstimator.familyOf("gemini-3.7-flash"))
        assertEquals(TokenModelFamily.CLAUDE, TokenTextEstimator.familyOf("claude-3-5-sonnet"))
        assertEquals(TokenModelFamily.CLAUDE, TokenTextEstimator.familyOf("claude-opus-4-6"))
        assertEquals(TokenModelFamily.CLAUDE_47, TokenTextEstimator.familyOf("claude-opus-4-7"))
        assertEquals(TokenModelFamily.CLAUDE_47, TokenTextEstimator.familyOf("claude-opus-5-5"))
        assertEquals(TokenModelFamily.CLAUDE_47, TokenTextEstimator.familyOf("claude-opus"))
        assertEquals(TokenModelFamily.OPENAI, TokenTextEstimator.familyOf("gpt-4o"))
        assertEquals(TokenModelFamily.OPENAI, TokenTextEstimator.familyOf("o3-mini"))
        assertEquals(TokenModelFamily.OPENAI, TokenTextEstimator.familyOf("chatgpt-4o-latest"))
        assertEquals(TokenModelFamily.UNKNOWN, TokenTextEstimator.familyOf("deepseek-chat"))
        assertEquals(TokenModelFamily.UNKNOWN, TokenTextEstimator.familyOf(null))
    }

    @Test
    fun textWeightsDifferByFamilyAndCharacterClass() {
        // 字母 run 只计一次
        assertEquals(1, TokenTextEstimator.estimate("hello", "gpt-4o"))
        assertEquals(2, TokenTextEstimator.estimate("hello", "claude-3-5-sonnet"))
        assertEquals(2, TokenTextEstimator.estimate("hello world", "gpt-4o"))
        assertEquals(3, TokenTextEstimator.estimate("hello world", "claude-3-5-sonnet"))
        // 数字 run 只计一次，字母↔数字切换开新 run
        assertEquals(2, TokenTextEstimator.estimate("123", "gpt-4o"))
        assertEquals(3, TokenTextEstimator.estimate("123", "gemini-2.5-pro"))
        assertEquals(3, TokenTextEstimator.estimate("abc123", "gpt-4o"))
        // CJK
        assertEquals(2, TokenTextEstimator.estimate("你好", "gpt-4o"))
        assertEquals(3, TokenTextEstimator.estimate("你好", "claude-3-5-sonnet"))
        // 普通空白与换行权重不同，Gemini 普通空白为 0
        assertEquals(1, TokenTextEstimator.estimate(" ", "gpt-4o"))
        assertEquals(0, TokenTextEstimator.estimate(" ", "gemini-2.5-pro"))
        assertEquals(1, TokenTextEstimator.estimate("\n", "gpt-4o"))
        assertEquals(2, TokenTextEstimator.estimate("\n", "gemini-2.5-pro"))
        // 标点、URL 分隔符、@、数学符号与 emoji
        assertEquals(2, TokenTextEstimator.estimate("..", "gpt-4o"))
        assertEquals(1, TokenTextEstimator.estimate("..", "deepseek-chat"))
        assertEquals(1, TokenTextEstimator.estimate("/", "gpt-4o"))
        assertEquals(2, TokenTextEstimator.estimate("/", "gemini-2.5-pro"))
        assertEquals(3, TokenTextEstimator.estimate("@", "gemini-2.5-pro"))
        assertEquals(5, TokenTextEstimator.estimate("∑", "claude-3-5-sonnet"))
        assertEquals(3, TokenTextEstimator.estimate("😀", "gpt-4o"))
        assertEquals(2, TokenTextEstimator.estimate("😀", "gemini-2.5-pro"))
    }

    @Test
    fun estimateRequestAddsFixedOverheadOnlyForOpenAi() {
        val messages = listOf(AgentMessage.UserMessage(content = "hello"))
        // 合并文本为 "user\nhello"：OpenAI 文本 3 + 消息 3 + 请求 3；Claude/Gemini 无固定开销
        assertEquals(9, ContextTokenEstimator.estimateRequest("", messages, emptyList(), "gpt-4o"))
        assertEquals(4, ContextTokenEstimator.estimateRequest("", messages, emptyList(), "claude-3-5-sonnet"))
        assertEquals(4, ContextTokenEstimator.estimateRequest("", messages, emptyList(), "gemini-2.5-pro"))
        // 空工具定义会多出换行与 "{}" 的文本，再叠加 OpenAI 每个工具 8
        assertEquals(20, ContextTokenEstimator.estimateRequest("", messages, listOf(emptyTool), "gpt-5"))
        assertEquals(8, ContextTokenEstimator.estimateRequest("", messages, listOf(emptyTool), "claude-3-5-sonnet"))
    }

    @Test
    fun estimateCountsEachImageAsFixedTokens() {
        val image = AgentImage(mimeType = "image/png", base64Data = "")
        val message = AgentMessage.UserMessage(content = "hello", images = listOf(image))
        assertEquals(4_099, ContextTokenEstimator.estimate(message, "gpt-4o"))
        assertEquals(8_195, ContextTokenEstimator.estimate(message.copy(images = listOf(image, image)), "gpt-4o"))
    }

    @Test
    fun estimateAssistantOutputUsesModelWeights() {
        assertEquals(1, ContextTokenEstimator.estimateAssistantOutput("hello", "", emptyList(), "gpt-4o"))
        assertEquals(2, ContextTokenEstimator.estimateAssistantOutput("hello", "", emptyList(), "claude-3-5-sonnet"))
        assertEquals(3, ContextTokenEstimator.estimateAssistantOutput("你好", "", emptyList(), "claude-3-5-sonnet"))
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
