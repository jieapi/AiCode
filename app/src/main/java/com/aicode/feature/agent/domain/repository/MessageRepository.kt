package com.aicode.feature.agent.domain.repository

import com.aicode.feature.agent.domain.model.AgentMessageRecord
import com.aicode.feature.agent.domain.model.AgentMessageUiRow
import com.aicode.feature.agent.domain.model.ChatSearchMatch
import com.aicode.feature.agent.domain.model.ScopedChatSearchMatch
import com.aicode.feature.agent.domain.model.SessionMessageCount
import com.aicode.feature.agent.domain.model.SessionStorageUsage
import com.aicode.feature.agent.domain.model.UserMessageAnchor
import kotlinx.coroutines.flow.Flow

/**
 * 消息记录的 domain 端口：读取返回 [AgentMessageRecord] / 投影类，写入接收 [AgentMessageRecord]。
 * 上下文回放与分叉复制走完整记录，聊天页分页与导航条走轻量投影。
 */
interface MessageRepository {
    /** agent_messages 表的变更通知（含 rewind 删除、压缩标记、冷启动清理），供上下文历史缓存失效。 */
    val messageTableInvalidations: Flow<Unit>

    suspend fun insert(record: AgentMessageRecord)

    suspend fun insertAll(records: List<AgentMessageRecord>)

    /** 分页读取当前会话消息（仅 UI 渲染所需列，见 [AgentMessageUiRow]），按时间正序。 */
    fun getMessagesBySessionPaged(sessionId: String, limit: Int): Flow<List<AgentMessageUiRow>>

    /** 一次性读取（非 Flow），用于跨请求重建上下文历史。 */
    suspend fun getMessagesBySessionOnce(sessionId: String): List<AgentMessageRecord>

    suspend fun getMessageById(id: String): AgentMessageRecord?

    /** 会话是否已有任何消息（LIMIT 1 快速判断，避免全量读取）。 */
    suspend fun hasMessages(sessionId: String): Boolean

    /** 尚未参与压缩且未排除在上下文外的消息，供压缩前校验历史未变。 */
    suspend fun getCompactionCandidates(sessionId: String): List<AgentMessageRecord>

    /** 在同一事务内校验 [expectedHistory] 未变、把 [headIds] 标为已压缩并写入 [messages]。 */
    suspend fun commitCompaction(
        sessionId: String,
        headIds: List<String>,
        messages: List<AgentMessageRecord>,
        summaryId: String,
        expectedHistory: List<AgentMessageRecord>
    )

    /** 回滚会话到 [cutoff] 之前：删除其后消息并逐层恢复被撤销压缩覆盖的历史（事务）。 */
    suspend fun rewindConversation(sessionId: String, cutoff: Long)

    suspend fun updateMessageContent(id: String, content: String)

    /** 清掉指定消息的 thinking 快照：签名校验失败后降级恢复，避免下一轮继续原样回传。 */
    suspend fun clearThinkingSnapshots(ids: List<String>)

    suspend fun deleteBySession(sessionId: String)

    suspend fun deleteMessageById(id: String)

    suspend fun deleteMessagesAfterTimestamp(sessionId: String, cutoffTimestamp: Long)

    /** 时间戳晚于 [cutoffTimestamp] 的消息 id，按时间正序；供删除消息通知收集连带删除的 id。 */
    suspend fun getMessageIdsAfterTimestamp(sessionId: String, cutoffTimestamp: Long): List<String>

    /** 把残留的「执行中」工具行批量收尾为「已中断」，返回受影响的行数。 */
    suspend fun markPendingToolsInterrupted(
        toolRole: String,
        pendingPrefix: String,
        interruptedContent: String
    ): Int

    /**
     * 当前后端可见工作区范围搜索：ref 精确匹配 + 同路径无歧义 legacy。
     * [escapedQuery] 已由调用方转义 LIKE 通配符（`!` `%` `_`）。
     */
    suspend fun searchInBackendWorkspaces(
        backendInstanceId: String,
        workspaceIds: List<String>,
        legacyPaths: List<String>,
        escapedQuery: String,
        limit: Int
    ): List<ScopedChatSearchMatch>

    /** 会话内全部用户消息的定位信息（按时间正序），供聊天区右侧导航条使用。 */
    fun getUserMessageAnchors(sessionId: String): Flow<List<UserMessageAnchor>>

    /** 指定会话中时间戳不早于 [timestamp] 的消息条数（含并列时间戳），供定位时确定所需分页上限。 */
    suspend fun countMessagesFromTimestamp(sessionId: String, timestamp: Long): Int

    /**
     * 按时间倒序读取一页消息，供插件只读会话内容。
     * [before] / [after] 为空表示不设该边界；返回按 timestamp 倒序，调用方需要时可再反转。
     */
    suspend fun getMessagesPageDescending(sessionId: String, before: Long?, after: Long?, limit: Int): List<AgentMessageRecord>

    /** 各会话消息正文占用的估算字节数（降序取前 [limit] 个），供存储空间页拆解「聊天记录」构成。 */
    suspend fun sessionStorageUsage(limit: Int): List<SessionStorageUsage>

    /** 各会话的消息条数，随消息表变化。 */
    fun getSessionMessageCountsFlow(): Flow<List<SessionMessageCount>>

    /** 跨全部工作区搜索消息（供会话管理页），[escapedQuery] 为已转义的 LIKE 模式。 */
    suspend fun searchAllWorkspaces(escapedQuery: String, limit: Int): List<ChatSearchMatch>

    /** 某会话的全部消息记录，随消息表变化（供会话详情页）。 */
    fun getMessagesBySession(sessionId: String): Flow<List<AgentMessageRecord>>
}
