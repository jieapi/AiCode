package com.aicode.feature.agent.domain.session

/** 插件可见的待执行聊天请求快照；不暴露内部运行器实现。 */
data class QueuedChatRequestInfo(
    val id: String,
    val text: String,
    val createdAt: Long,
    val position: Int
)

/**
 * 会话请求队列端口。插件侧通过它取消/编辑排队消息，agent 侧负责保证请求仍走统一运行链路。
 */
interface ChatQueuePort {
    fun list(sessionId: String): List<QueuedChatRequestInfo>

    /** 取消指定排队请求；返回 false 表示它不在队列中。 */
    fun cancel(sessionId: String, messageId: String): Boolean

    /** 取消该会话全部排队请求，返回实际取消数量。 */
    fun cancelAll(sessionId: String): Int

    /** 编辑排队请求文本；返回 false 表示它不在队列中。 */
    fun edit(sessionId: String, messageId: String, text: String): Boolean
}
