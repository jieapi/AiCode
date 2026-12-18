package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.token.TokenModelFamily
import com.aicode.feature.agent.domain.token.TokenTextEstimator
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.google.gson.Gson
import java.io.Writer

object ContextTokenEstimator {
    private val gson = Gson()
    private const val TOOL_CALL_SEPARATOR = ", "

    fun estimate(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        charsPerToken: Int = ModelContextPolicy.CHARS_PER_TOKEN
    ): Int {
        val total = ModelContextPolicy.estimateTextTokens(systemPrompt, charsPerToken).toLong() +
            tools.sumOf { tool ->
                val counter = CharCountingWriter()
                counter.appendText(tool.name)
                counter.appendText(tool.description)
                gson.toJson(tool.toJsonSchema(), counter)
                counter.tokenCount(charsPerToken).toLong() + 16
            } + messages.sumOf { estimate(it, charsPerToken).toLong() }
        return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun estimate(message: AgentMessage, charsPerToken: Int = ModelContextPolicy.CHARS_PER_TOKEN): Int {
        val counter = CharCountingWriter()
        val images: Int
        when (message) {
            is AgentMessage.UserMessage -> {
                counter.appendText(message.content)
                images = message.images.size
            }
            is AgentMessage.AssistantMessage -> {
                counter.appendText(message.content)
                counter.appendText(message.reasoning)
                message.toolCalls.forEachIndexed { index, call ->
                    if (index > 0) counter.appendText(TOOL_CALL_SEPARATOR)
                    counter.appendText(call.name)
                    gson.toJson(call.arguments, counter)
                }
                images = message.images.size
            }
            is AgentMessage.ToolResultMessage -> {
                counter.appendText(message.toolName)
                counter.appendText(message.modelResult ?: modelToolResultText(message.toolName, message.result) ?: message.result)
                images = message.images.size
            }
        }
        return (counter.tokenCount(charsPerToken).toLong() + images * 4_096L + 12)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * 请求级估算：按 New API tokenkit 口径合并 systemPrompt、消息文本与工具定义后
     * 一次加权估算；仅 OpenAI 家族叠加固定开销（工具 8 / 消息 3 / 请求 3），图片每张 4096。
     * 只用于上游未返回 usage 时的统计兜底；请求前预算仍走保守的 [estimate]。
     */
    fun estimateRequest(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        model: String?
    ): Int {
        val family = TokenTextEstimator.familyOf(model)
        val text = buildList {
            if (systemPrompt.isNotEmpty()) add(systemPrompt)
            messages.forEach { message -> add(messageText(message)) }
            tools.forEach { tool ->
                add(tool.name)
                if (tool.description.isNotEmpty()) add(tool.description)
                add(gson.toJson(tool.toJsonSchema()))
            }
        }.joinToString("\n")
        val messageCount = messages.size + if (systemPrompt.isNotEmpty()) 1 else 0
        val overhead = if (family == TokenModelFamily.OPENAI) {
            tools.size.toLong() * 8 + messageCount.toLong() * 3 + 3
        } else {
            0L
        }
        val imageTokens = messages.sumOf { imageCount(it).toLong() } * 4_096L
        return (TokenTextEstimator.estimate(text, family).toLong() + overhead + imageTokens)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()
    }

    /** 单条消息的模型家族加权估算；图片仍按每张 4096 计。 */
    fun estimate(message: AgentMessage, model: String?): Int =
        (TokenTextEstimator.estimate(messageText(message), model).toLong() + imageCount(message).toLong() * 4_096L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    private fun imageCount(message: AgentMessage): Int = when (message) {
        is AgentMessage.UserMessage -> message.images.size
        is AgentMessage.AssistantMessage -> message.images.size
        is AgentMessage.ToolResultMessage -> message.images.size
    }

    private fun messageText(message: AgentMessage): String = when (message) {
        is AgentMessage.UserMessage -> "user\n${message.content}"
        is AgentMessage.AssistantMessage -> buildString {
            append("assistant\n").append(message.content)
            if (message.reasoning.isNotEmpty()) append('\n').append(message.reasoning)
            message.toolCalls.forEach { call ->
                append('\n').append(call.name).append(' ').append(gson.toJson(call.arguments))
            }
        }
        is AgentMessage.ToolResultMessage -> buildString {
            append("tool\n").append(message.toolName).append('\n')
            append(message.modelResult ?: modelToolResultText(message.toolName, message.result) ?: message.result)
        }
    }

    /**
     * 有上游实测用量时以它为锚点，只把锚点之后新增内容的估算增量叠上去；
     * 不能再和整体估算取大——固定开销（系统提示词与工具定义）的估算偏高时，
     * 取大会让真实 10k 的上下文被判成超预算。
     */
    fun calibrated(estimated: Int, baselineEstimate: Int, baselineUsage: Int): Int =
        if (baselineUsage > 0) {
            (baselineUsage.toLong() + (estimated.toLong() - baselineEstimate).coerceAtLeast(0))
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else estimated

    /** 一次调用的 token 用量解析结果；[estimated] 表示输入/输出至少一项来自本地估算。 */
    data class TokenUsageResolution(
        val inputTokens: Int,
        val outputTokens: Int,
        val estimated: Boolean
    )

    /** 按助手消息的正文、思考与工具调用参数做模型家族加权估算。 */
    fun estimateAssistantOutput(
        content: String,
        reasoning: String,
        toolCalls: List<ToolCall>,
        model: String? = null
    ): Int {
        val text = buildString {
            append(content)
            if (reasoning.isNotEmpty()) append('\n').append(reasoning)
            toolCalls.forEach { call -> append('\n').append(call.name).append(' ').append(gson.toJson(call.arguments)) }
        }
        return TokenTextEstimator.estimate(text, model)
    }

    /**
     * 解析本次调用的输入/输出用量：上游给出完整实测时直接采用；失败且无输出内容时
     * 返回 reported（保留非零实测、不做估算）；其余情况只对缺失项调用估算。
     */
    fun resolveUsage(
        reported: AIResponse?,
        status: String,
        hasOutputContent: Boolean,
        estimateInput: () -> Int,
        estimateOutput: () -> Int
    ): TokenUsageResolution {
        val reportedInput = reported?.inputTokens ?: 0
        val reportedOutput = reported?.outputTokens ?: 0
        if (reportedInput > 0 && reportedOutput > 0) {
            return TokenUsageResolution(reportedInput, reportedOutput, estimated = false)
        }
        if (status == "error" && !hasOutputContent) {
            return TokenUsageResolution(reportedInput, reportedOutput, estimated = false)
        }
        val inputMissing = reportedInput <= 0
        val outputMissing = reportedOutput <= 0
        return TokenUsageResolution(
            inputTokens = if (inputMissing) estimateInput() else reportedInput,
            outputTokens = if (outputMissing && hasOutputContent) estimateOutput() else reportedOutput,
            estimated = inputMissing || (outputMissing && hasOutputContent)
        )
    }

    /**
     * 只累计字符类别、不保存正文，供 Gson 流式写入 schema / 工具参数，避免先拼出超大 JSON 字符串。
     * 必须覆写 String 区间、CharArray 与单字符写入：Writer 的默认 String 实现会先复制成 CharArray，
     * 面对大结果仍会多一份完整拷贝。
     */
    private class CharCountingWriter : Writer() {
        private var ascii = 0
        private var nonAscii = 0

        fun appendText(text: String) {
            write(text)
        }

        fun tokenCount(charsPerToken: Int): Int =
            ModelContextPolicy.estimateTokens(ascii, charsPerToken) + nonAscii

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            for (i in off until off + len) count(cbuf[i])
        }

        override fun write(str: String) {
            write(str, 0, str.length)
        }

        override fun write(str: String, off: Int, len: Int) {
            for (i in off until off + len) count(str[i])
        }

        override fun write(c: Int) {
            count(c.toChar())
        }

        override fun flush() = Unit

        override fun close() = Unit

        private fun count(c: Char) {
            if (c.code < 128) ascii++ else nonAscii++
        }
    }
}
