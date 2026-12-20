package com.aicode.feature.agent.domain.session.external

import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonElement

/**
 * agent 侧依赖的外部会话端口：来源列表与思考状态、分页读消息、附件回读、会话管理与结构化问答。
 * 具体实现由插件侧适配器提供并通过 DI 绑定；JSON-RPC、handler 名与协议帧不透出。
 */
interface ExternalSessionPort {
    val groups: StateFlow<List<ExternalSessionGroup>>
    val thinking: StateFlow<Map<String, String>>
    val pendingQuestions: StateFlow<List<PendingExternalQuestion>>

    fun syncDeclaredSources()

    suspend fun requestRefresh(sourceKey: String? = null)

    suspend fun readMessages(
        sourceKey: String,
        sessionId: String,
        cursor: JsonElement? = null,
        maxMessages: Int
    ): ExternalSessionPage

    /** 该来源是否提供历史附件读取；未声明时 UI 保持文本降级。 */
    fun supportsAttachmentRead(sourceKey: String): Boolean

    /** 按块读取已加载历史消息中的附件；失败抛 [ExternalSessionException]，由调用方决定是否提示。 */
    suspend fun readAttachment(
        sourceKey: String,
        sessionId: String,
        messageId: String,
        attachmentId: String,
        offset: Long,
        maxBytes: Int
    ): ExternalAttachmentChunk

    suspend fun deleteSession(sourceKey: String, sessionId: String): Boolean

    /**
     * 在插件注册的工作区里新建外部会话：目标后端所属插件有来源声明 `createSession` 时调用。
     * 返回 null 表示插件不接管（非插件后端、未声明或明确拒绝），调用方走本地新建；插件报错原样抛出。
     */
    suspend fun createSessionInWorkspace(backendInstanceId: String, workspaceId: String): ExternalSessionSummary?

    suspend fun renameSession(sourceKey: String, sessionId: String, title: String): ExternalSessionSummary?

    suspend fun pinSession(sourceKey: String, sessionId: String, pinned: Boolean): ExternalSessionSummary?

    fun findSession(compositeId: String): ExternalSessionSummary?

    fun findSource(sourceKey: String): ExternalSessionSourceInfo?

    fun updateSummary(
        sourceKey: String,
        sessionId: String,
        transform: (ExternalSessionSummary) -> ExternalSessionSummary
    )

    fun clearThinking(sessionId: String)

    /** 提交外部会话的结构化问题答案；[selectedSessionId] 必须是当前选中的外部会话 composite id。 */
    fun resolveQuestion(pendingId: String, selectedSessionId: String, answer: UserQuestionAnswer): Boolean
}

/** 外部会话来源对宿主可见的身份与能力；handler 名等协议细节不透出。 */
data class ExternalSessionSourceInfo(
    val pluginId: String,
    val readAttachmentSupported: Boolean,
    val watchMessagesSupported: Boolean
)
