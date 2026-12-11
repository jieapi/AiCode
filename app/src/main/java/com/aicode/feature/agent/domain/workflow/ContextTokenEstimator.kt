package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.settings.domain.model.ModelContextPolicy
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
     * 有上游实测用量时以它为锚点，只把锚点之后新增内容的估算增量叠上去；
     * 不能再和整体估算取大——固定开销（系统提示词与工具定义）的估算偏高时，
     * 取大会让真实 10k 的上下文被判成超预算。
     */
    fun calibrated(estimated: Int, baselineEstimate: Int, baselineUsage: Int): Int =
        if (baselineUsage > 0) {
            (baselineUsage.toLong() + (estimated.toLong() - baselineEstimate).coerceAtLeast(0))
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else estimated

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
