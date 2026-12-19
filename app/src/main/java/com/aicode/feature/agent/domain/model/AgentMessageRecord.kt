package com.aicode.feature.agent.domain.model

import com.aicode.feature.agent.domain.tool.ToolCall
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * 持久化消息的 domain 记录：上下文回放、压缩提交与分叉复制需要的全部列。
 * UI 展示用轻量的 [AgentMessageUiRow] / [AgentUIMessage]。
 *
 * 回放专用的 toolCalls / attachments / thinkingBlocks 以落库的 JSON 快照原样携带（写入方负责限长），
 * 读取方用 [toolCalls] / [attachments] 取解码结果；原样携带是为了压缩提交时能与库里的行做相等比较、
 * 分叉复制时不改写快照内容。
 */
data class AgentMessageRecord(
    val id: String,
    val sessionId: String,
    val role: MessageRole,
    val content: String,
    val timestamp: Long,
    // 仅 ASSISTANT 行：结构化的 tool_calls（Json 编码的 List<ToolCall>），无工具调用时为 null。
    val toolCallsJson: String? = null,
    // 仅 TOOL 行：对应 assistant tool_use 的 id，用于回放时重建合法配对。
    val toolCallId: String? = null,
    // 仅 TOOL 行：工具名，用于 UI 渲染。
    val toolName: String? = null,
    // 仅 TOOL 行：本次调用传入的参数（argsPreview，JSON 文本），用于 UI 显示「执行的指令」。
    val toolArgs: String? = null,
    // 仅 TOOL 行：工具是否执行失败，用于 UI 渲染状态圆点（绿/红）。
    val isError: Boolean = false,
    // 仅 ASSISTANT 行：本轮模型的思考过程（reasoning）。供 UI 持久化展示；Anthropic 开启 thinking 时随 signature 一起原样回传。无则为 null。
    val reasoning: String? = null,
    // 仅 ASSISTANT 行：Anthropic extended thinking 的加密签名。与 reasoning 一起回传（工具循环必须），否则 400。其他 provider 为 null。
    val signature: String? = null,
    // 仅 USER 行：用户上传附件的展示元数据。内部模型提示仍不落入 content。
    val attachmentsJson: String? = null,
    /** 该消息已被上下文压缩归入摘要，不应再参与上下文回放或 UI 展示。默认 false。 */
    val isCompacted: Boolean = false,
    /** 上下文压缩生成的内部摘要：参与模型回放，但不作为普通聊天气泡展示。 */
    val isContextSummary: Boolean = false,
    /** 上下文压缩生成的内部用户锚点：参与模型回放，UI 渲染为压缩分隔线。 */
    val isCompactionMarker: Boolean = false,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    // 仅 ASSISTANT 行：Anthropic thinking / redacted_thinking 内容块的原样快照（JSON 数组文本）。
    // 文档要求这些块回传时不得修改且保持原序，故存原块而不拆字段（redacted 的 data 不可重建）。
    val thinkingBlocksJson: String? = null,
    // 仅 ASSISTANT 行：本轮输入中命中服务端缓存的 token 数，UI 据此显示缓存命中率。
    val cachedInputTokens: Int = 0,
    val isContextExcluded: Boolean = false,
    val compactedBySummaryId: String? = null,
    val ttfbMillis: Int? = null,
    val generationWindowMillis: Int? = null
) {
    /** 落库的 tool_calls 快照解码结果；快照缺失或损坏（被截断）时为空列表。 */
    val toolCalls: List<ToolCall>
        get() = toolCallsJson?.let { runCatching { json.decodeFromString<List<ToolCall>>(it) }.getOrNull() }.orEmpty()

    /** 落库的附件元数据解码结果；缺失或损坏时为空列表。 */
    val attachments: List<AgentAttachment>
        get() = attachmentsJson?.let { runCatching { json.decodeFromString<List<AgentAttachment>>(it) }.getOrNull() }.orEmpty()

    /** 投影到 UI 行（不含持久化专属字段），再由行转成 [AgentUIMessage]。 */
    fun toUiRow(): AgentMessageUiRow = AgentMessageUiRow(
        id = id,
        role = role.name,
        content = content,
        timestamp = timestamp,
        toolName = toolName,
        toolArgs = toolArgs,
        isError = isError,
        reasoning = reasoning,
        attachmentsJson = attachmentsJson,
        isCompactionMarker = isCompactionMarker,
        isContextSummary = isContextSummary,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cachedInputTokens = cachedInputTokens,
        ttfbMillis = ttfbMillis,
        generationWindowMillis = generationWindowMillis
    )

    fun toUiMessage(): AgentUIMessage = toUiRow().toUIMessage()

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}
