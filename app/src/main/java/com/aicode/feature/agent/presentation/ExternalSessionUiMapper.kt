package com.aicode.feature.agent.presentation

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.session.external.ExternalAttachmentContext
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * 外部会话领域模型 ↔ 聊天 UI / 工作流上下文模型的无状态映射。
 */
object ExternalSessionUiMapper {

    private val json = Json { ignoreUnknownKeys = true }

    private fun defaultAttachmentFallback(name: String): String =
        if (name.isBlank()) "[附件]" else "[附件：$name]"

    /** 本地化版附件占位文案，供持有 [Context] 的调用方使用。 */
    fun attachmentFallback(context: Context): (String) -> String = { name ->
        if (name.isBlank()) context.getString(R.string.chat_external_attachment)
        else context.getString(R.string.chat_external_attachment_named, name)
    }

    /**
     * @param attachmentFallback 附件无法映射为可打开的附件时写进正文的占位文案；入参为附件名（可能为空）。
     * UI 调用方传 [attachmentFallback]（按当前语言取资源），默认值保持旧的中文占位。
     */
    fun toUiMessages(
        message: ExternalSessionMessage,
        attachmentContext: ExternalAttachmentContext? = null,
        attachmentFallback: (String) -> String = ::defaultAttachmentFallback
    ): List<AgentUIMessage> {
        val mappedAttachments = mutableListOf<AgentAttachment>()
        val text = buildString {
            for (block in message.blocks) {
                when (block) {
                    is ExternalMessageBlock.Text -> append(block.text)
                    is ExternalMessageBlock.Notice -> {
                        if (isNotEmpty()) append('\n')
                        append(block.text)
                    }
                    is ExternalMessageBlock.Attachment -> {
                        val attachment = block.toAgentAttachment(message.id, attachmentContext)
                        if (attachment != null) {
                            mappedAttachments += attachment
                        } else {
                            if (isNotEmpty()) append('\n')
                            append(attachmentFallback(block.name))
                        }
                    }
                    is ExternalMessageBlock.Reasoning, is ExternalMessageBlock.Tool -> Unit
                }
            }
        }.trim()

        val reasoning = message.blocks
            .filterIsInstance<ExternalMessageBlock.Reasoning>()
            .joinToString("\n") { it.text }
            .trim()
            .ifBlank { null }

        val role = when (message.role.lowercase()) {
            "user" -> MessageRole.USER
            "tool" -> MessageRole.TOOL
            else -> MessageRole.ASSISTANT
        }
        val timestamp = message.timestamp.takeIf { it > 0L } ?: System.currentTimeMillis()
        val result = mutableListOf<AgentUIMessage>()
        if (text.isNotEmpty() || reasoning != null || mappedAttachments.isNotEmpty() || message.blocks.isEmpty()) {
            result += AgentUIMessage(
                id = message.id,
                role = role,
                content = text,
                timestamp = timestamp,
                reasoning = reasoning,
                attachments = mappedAttachments,
                inputTokens = message.usage?.inputTokens ?: 0,
                outputTokens = message.usage?.outputTokens ?: 0,
                cachedInputTokens = message.usage?.cachedInputTokens ?: 0
            )
        }
        message.blocks.filterIsInstance<ExternalMessageBlock.Tool>().forEachIndexed { index, tool ->
            result += AgentUIMessage(
                id = tool.id.takeIf { it.isNotBlank() }?.let { "ext-tool-$it" } ?: "${message.id}-tool-$index",
                role = MessageRole.TOOL,
                content = tool.result.orEmpty(),
                timestamp = timestamp,
                toolName = tool.name,
                toolArgs = tool.arguments,
                isError = tool.isError || tool.status.equals("error", ignoreCase = true)
            )
        }
        return result
    }

    fun toUiMessages(
        messages: List<ExternalSessionMessage>,
        attachmentContext: ExternalAttachmentContext? = null,
        attachmentFallback: (String) -> String = ::defaultAttachmentFallback
    ): List<AgentUIMessage> = messages.flatMap { toUiMessages(it, attachmentContext, attachmentFallback) }

    private fun ExternalMessageBlock.Attachment.toAgentAttachment(
        messageId: String,
        context: ExternalAttachmentContext?
    ): AgentAttachment? {
        if (context == null || !context.readSupported) return null
        val attachmentId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AgentAttachment(
            fileName = name.ifBlank { "attachment" },
            containerPath = "",
            localPath = "",
            mimeType = mimeType,
            sizeBytes = size ?: 0L,
            isImage = isImage,
            externalSourceKey = context.sourceKey,
            externalPluginId = context.pluginId,
            externalSessionId = context.sessionId,
            externalMessageId = messageId,
            externalAttachmentId = attachmentId,
            externalSelectionToken = context.selectionToken
        )
    }

    fun toAgentHistory(messages: List<ExternalSessionMessage>): List<AgentMessage> {
        val out = mutableListOf<AgentMessage>()
        for (msg in messages) {
            val text = msg.blocks.filterIsInstance<ExternalMessageBlock.Text>()
                .joinToString("\n") { it.text }
                .trim()
            val reasoning = msg.blocks.filterIsInstance<ExternalMessageBlock.Reasoning>()
                .joinToString("\n") { it.text }
                .trim()
            val tools = msg.blocks.filterIsInstance<ExternalMessageBlock.Tool>()
            when (msg.role.lowercase()) {
                "user" -> out += AgentMessage.UserMessage(id = msg.id, content = text)
                "tool" -> {
                    val tool = tools.firstOrNull()
                    out += AgentMessage.ToolResultMessage(
                        id = tool?.id?.ifBlank { msg.id } ?: msg.id,
                        toolName = tool?.name ?: "tool",
                        result = tool?.result ?: text
                    )
                }
                else -> {
                    val toolCalls = tools.mapIndexed { idx, t ->
                        ToolCall(
                            id = t.id.ifBlank { "${msg.id}-tc-$idx" },
                            name = t.name,
                            arguments = parseJsonObjectOrEmpty(t.arguments)
                        )
                    }
                    out += AgentMessage.AssistantMessage(
                        id = msg.id,
                        content = text,
                        reasoning = reasoning,
                        toolCalls = toolCalls
                    )
                    tools.forEachIndexed { idx, t ->
                        if (t.result != null) {
                            out += AgentMessage.ToolResultMessage(
                                id = t.id.ifBlank { "${msg.id}-tc-$idx" },
                                toolName = t.name,
                                result = t.result
                            )
                        }
                    }
                }
            }
        }
        return out
    }

    fun toChatSession(session: ExternalSessionSummary, untitledTitle: String): ChatSession = ChatSession(
        id = session.id,
        title = session.title.ifBlank { untitledTitle },
        createdAt = session.updatedAt,
        updatedAt = session.updatedAt,
        workspacePath = session.workspaceId.orEmpty(),
        providerId = session.providerId,
        model = session.model,
        isPinned = session.isPinned,
        workflowId = session.workflowId,
        reasoningEffort = session.reasoningEffort
            ?.takeIf { it.isNotBlank() }
            ?.let { value -> ReasoningEffort.entries.firstOrNull { it.name.equals(value, ignoreCase = true) } }
            ?: ReasoningEffort.MEDIUM
    )

    private fun parseJsonObjectOrEmpty(raw: String): JsonObject {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return JsonObject(emptyMap())
        return runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())
    }
}
