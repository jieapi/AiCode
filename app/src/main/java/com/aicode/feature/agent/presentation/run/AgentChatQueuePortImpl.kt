package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.domain.session.ChatQueuePort
import com.aicode.feature.agent.domain.session.QueuedChatRequestInfo
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton

/** 把进程级运行器的请求队列适配成 agent domain 端口，避免插件依赖 presentation 实现。 */
@Singleton
class AgentChatQueuePortImpl @Inject constructor(
    private val runManager: Lazy<AgentRunManager>
) : ChatQueuePort {

    override fun list(sessionId: String): List<QueuedChatRequestInfo> =
        runManager.get().queuedRequests.value[sessionId].orEmpty().mapIndexed { index, request ->
            QueuedChatRequestInfo(
                id = request.id,
                text = request.request,
                createdAt = request.createdAt,
                position = index
            )
        }

    override fun cancel(sessionId: String, messageId: String): Boolean {
        if (runManager.get().queuedRequests.value[sessionId].orEmpty().none { it.id == messageId }) return false
        runManager.get().removeQueuedRequest(sessionId, messageId)
        return true
    }

    override fun cancelAll(sessionId: String): Int {
        val count = runManager.get().queuedRequests.value[sessionId].orEmpty().size
        if (count == 0) return 0
        runManager.get().clearQueuedRequests(sessionId)
        return count
    }

    override fun edit(sessionId: String, messageId: String, text: String): Boolean {
        val normalized = text.trim()
        if (normalized.isEmpty()) return false
        if (runManager.get().queuedRequests.value[sessionId].orEmpty().none { it.id == messageId }) return false
        runManager.get().updateQueuedRequest(sessionId, messageId, normalized)
        return true
    }
}
