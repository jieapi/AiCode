package com.aicode.feature.agent.domain.provider

import com.aicode.feature.agent.data.remote.openai.OpenAIChatMessage
import com.aicode.feature.agent.data.remote.openai.OpenAIImagePart
import com.aicode.feature.agent.data.remote.openai.OpenAIToolCall
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.modelToolResultText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal fun convertToOpenAIMessages(model: String, messages: List<AgentMessage>): MutableList<OpenAIChatMessage> {
    val raw = messages.map { message ->
        when (message) {
            is AgentMessage.UserMessage -> OpenAIChatMessage(
                role = "user",
                content = message.toOpenAIUserContent()
            )
            is AgentMessage.AssistantMessage -> {
                val toolCalls = if (message.toolCalls.isNotEmpty()) {
                    message.toolCalls.map { convertToOpenAIToolCall(it) }
                } else null
                // DeepSeek 思考模式要求 assistant 消息的 reasoning_content 字段必须存在
                // （即使是空串也要带上），否则工具调用轮回传时 API 报 400。
                val reasoningContent = if (model.contains("deepseek", ignoreCase = true)) {
                    message.reasoning
                } else {
                    message.reasoning.ifEmpty { null }
                }
                OpenAIChatMessage(
                    role = "assistant",
                    content = message.content,
                    tool_calls = toolCalls,
                    reasoning_content = reasoningContent
                )
            }
            is AgentMessage.ToolResultMessage -> {
                // 文件类工具喂模型用精简投影文本（减少完整 diff 回传的 token），UI/持久化仍走完整 result。
                val modelText = message.modelResult
                    ?: modelToolResultText(message.toolName, message.result)
                    ?: message.result
                val content: Any = if (message.images.isNotEmpty()) {
                    val parts = mutableListOf<Map<String, Any>>()
                    if (modelText.isNotBlank()) {
                        parts.add(mapOf("type" to "text", "text" to modelText))
                    }
                    message.images.forEach { image ->
                        parts.add(image.toOpenAIImagePart())
                    }
                    parts
                } else {
                    modelText
                }
                OpenAIChatMessage(
                    role = "tool",
                    content = content,
                    tool_call_id = message.id
                )
            }
        }
    }

    // 防御性清理：保证 assistant(tool_calls) 与其 tool 响应消息按 tool_call_id 一一配对并紧跟，
    // 避免上游 400。可能破坏配对的场景：
    // 1) 并发/异步工具结果乱序落位（如 askUserQuestion 阻塞等待期间其他工具结果插队），
    //    assistant(tool_calls) 与其响应被其他消息隔开 → 将匹配的 tool 响应吸附回紧跟其后；
    // 2) 孤立 tool 消息（前驱 assistant 无 tool_calls，如上下文压缩导致配对断裂）→ 跳过，
    //    否则 OpenAI 报 "Messages with role 'tool' must be a response to a preceding
    //    message with 'tool_calls'"；
    // 3) assistant 声明的 tool_calls 无对应响应（如用户拒绝导致部分调用未执行）→ 裁剪，
    //    否则 OpenAI 报 "insufficient tool messages following tool_calls message"。
    val cleaned = mutableListOf<OpenAIChatMessage>()
    val consumed = BooleanArray(raw.size)
    for (i in raw.indices) {
        if (consumed[i]) continue
        val msg = raw[i]
        if (msg.role == "assistant" && msg.tool_calls?.isNotEmpty() == true) {
            val remaining = msg.tool_calls!!.map { it.id }.toMutableSet()
            val matchedTools = mutableListOf<OpenAIChatMessage>()
            for (j in i + 1 until raw.size) {
                if (consumed[j]) continue
                val m = raw[j]
                if (m.role == "tool" && m.tool_call_id != null && m.tool_call_id in remaining) {
                    matchedTools.add(m)
                    consumed[j] = true
                    remaining.remove(m.tool_call_id)
                    if (remaining.isEmpty()) break
                }
            }
            val keptCalls = if (remaining.isEmpty()) msg.tool_calls
            else msg.tool_calls!!.filter { it.id !in remaining }
            cleaned.add(if (keptCalls === msg.tool_calls) msg else msg.copy(tool_calls = keptCalls.ifEmpty { null }))
            cleaned.addAll(matchedTools)
        } else if (msg.role == "tool") {
            consumed[i] = true // 孤立 tool 消息，跳过
        } else {
            cleaned.add(msg)
        }
    }
    return cleaned
}

private fun AgentMessage.UserMessage.toOpenAIUserContent(): Any {
    if (images.isEmpty()) return content

    val parts = mutableListOf<Map<String, Any>>()
    if (content.isNotBlank()) {
        parts.add(mapOf("type" to "text", "text" to content))
    }
    images.forEach { image ->
        parts.add(image.toOpenAIImagePart())
    }
    return parts
}

private fun AgentImage.toOpenAIImagePart(): Map<String, Any> = mapOf(
    "type" to "image_url",
    "image_url" to mapOf(
        "url" to "data:$mimeType;base64,$base64Data",
        "detail" to "auto"
    )
)

/** `data:` URL（base64 内嵌）→ AgentImage；远程 URL / 非 base64 / 非法一律返回 null。 */
private fun dataUrlToAgentImage(url: String): AgentImage? {
    if (!url.startsWith("data:", ignoreCase = true)) return null
    val comma = url.indexOf(',')
    if (comma < 0) return null
    val header = url.substring(5, comma)
    if (!header.contains(";base64", ignoreCase = true)) return null
    val mime = header.substringBefore(';').ifBlank { "image/png" }
    val data = url.substring(comma + 1)
    if (data.isBlank()) return null
    return AgentImage(mimeType = mime, base64Data = data)
}

/** 流式 delta.images 里的单个元素 → AgentImage。 */
internal fun com.google.gson.JsonObject.toOpenAIAgentImage(): AgentImage? {
    val url = when (val img = get("image_url")) {
        is com.google.gson.JsonPrimitive -> img.asString
        is com.google.gson.JsonObject -> img.get("url")?.takeIf { it.isJsonPrimitive }?.asString
        else -> null
    } ?: return null
    return dataUrlToAgentImage(url)
}

/** 非流式 message.images 的单个图片项 → AgentImage。 */
internal fun OpenAIImagePart.toAgentImage(): AgentImage? {
    val url = image_url?.url ?: return null
    return dataUrlToAgentImage(url)
}

/**
 * OpenAI chat completion 返回的 content 可能是字符串或数组（多模态/生图模型）。
 * 数组元素里可能含 image_url 的 base64 data URL（几 MB），直接 toString() 会把整段 base64
 * 当成 assistant 文本落库，撑爆 SQLite CursorWindow 导致启动崩溃。这里只提取文本部分，
 * 图片只保留说明/远程 URL 引用，绝不把 base64 写进 content。
 */
internal fun Any?.asTextContent(): String = when (this) {
    null -> ""
    is String -> this
    is List<*> -> extractTextFromContentParts(this)
    else -> toString()
}

private fun extractTextFromContentParts(parts: List<*>): String {
    val text = StringBuilder()
    for (part in parts) {
        when (part) {
            is Map<*, *> -> {
                when (val type = part["type"] as? String) {
                    "text", "input_text", "output_text" -> {
                        (part["text"] as? String)?.let { text.append(it) }
                    }
                    "image_url" -> {
                        val url = when (val img = part["image_url"]) {
                            is String -> img
                            is Map<*, *> -> img["url"] as? String
                            else -> null
                        }
                        if (url != null && url.startsWith("data:image", ignoreCase = true)) {
                            text.append("\n[图片已省略：内嵌图片数据过大]")
                        } else if (!url.isNullOrBlank()) {
                            text.append("\n[图片：").append(url).append("]")
                        }
                    }
                    "input_image" -> {
                        text.append("\n[图片已省略：内嵌图片数据过大]")
                    }
                    else -> {}
                }
            }
            is String -> text.append(part)
            else -> {}
        }
    }
    return text.toString()
}

internal fun convertToToolCall(openAIToolCall: OpenAIToolCall): ToolCall {
    val argumentsJson = runCatching {
        Json.parseToJsonElement(openAIToolCall.function.arguments).jsonObject
    }.getOrElse { JsonObject(emptyMap()) }
    return ToolCall(
        id = openAIToolCall.id,
        name = openAIToolCall.function.name,
        arguments = argumentsJson
    )
}

private fun convertToOpenAIToolCall(toolCall: ToolCall): OpenAIToolCall {
    return OpenAIToolCall(
        id = toolCall.id,
        type = "function",
        function = com.aicode.feature.agent.data.remote.openai.OpenAIFunctionCall(
            name = toolCall.name,
            arguments = JsonObject(toolCall.arguments).toString()
        )
    )
}
