package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.notification.NotificationOutcome
import com.aicode.feature.agent.domain.notification.PendingNotification
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.subagent.SubAgentDigest
import com.aicode.feature.agent.domain.subagent.SubAgentDigester
import com.aicode.feature.agent.domain.subagent.SubAgentEvent
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.feature.agent.domain.subagent.SubAgentEventType
import com.aicode.feature.agent.presentation.SubAgentCardState
import com.aicode.feature.agent.presentation.SubAgentCardStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 子代理事件协调器：维护子代理卡片状态，并把事件总线上的子代理事件翻译为运行请求与父会话通知。
 *
 * 运行准入、取消真空期与通知投递顺序仍由 [AgentRunManager] 掌握，这里只经构造时注入的回调进入。
 */
internal class SubAgentEventCoordinator(
    private val scope: CoroutineScope,
    private val sessionUseCase: SessionUseCase,
    private val subAgentEventBus: SubAgentEventBus,
    private val messageRepository: MessageRepository,
    private val context: Context,
    private val startRun: suspend (parentSessionId: String, subSessionId: String, detail: String) -> Unit,
    private val deliverEvent: (sessionId: String, item: PendingNotification) -> Unit,
    private val isSessionActive: (sessionId: String) -> Boolean
) {

    private val _subAgentCards = MutableStateFlow<Map<String, SubAgentCardState>>(emptyMap())
    val subAgentCards: StateFlow<Map<String, SubAgentCardState>> = _subAgentCards.asStateFlow()

    /** 子会话 id -> 已发出的终态通知数，即该子代理第几次运行；被 send 唤醒续跑后递增。 */
    private val runCounters = ConcurrentHashMap<String, Int>()

    fun markSubAgentRunning(subSessionId: String) {
        scope.launch {
            val session = runCatching { sessionUseCase.getSessionById(subSessionId) }.getOrNull()
            val card = SubAgentCardState(
                subSessionId = subSessionId,
                agentName = session?.subagentType?.takeIf { it.isNotBlank() && it != "subagent" },
                title = session?.title.orEmpty(),
                status = SubAgentCardStatus.RUNNING,
                startedAt = System.currentTimeMillis()
            )
            _subAgentCards.update { it + (subSessionId to card) }
        }
    }

    fun markSubAgentFinished(
        subSessionId: String,
        status: SubAgentCardStatus,
        digest: SubAgentDigest? = null
    ) {
        _subAgentCards.update { cards ->
            val previous = cards[subSessionId]
            val startedAt = previous?.startedAt ?: System.currentTimeMillis()
            val updated = cards + (
                subSessionId to SubAgentCardState(
                    subSessionId = subSessionId,
                    agentName = previous?.agentName,
                    title = previous?.title.orEmpty(),
                    status = status,
                    excerpt = digest?.excerpt ?: previous?.excerpt,
                    changedFiles = digest?.changedFiles?.takeIf { it.isNotEmpty() } ?: previous?.changedFiles.orEmpty(),
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    startedAt = startedAt
                )
                )
            if (updated.size > MAX_SUBAGENT_CARDS) {
                updated.entries.sortedByDescending { it.value.startedAt }
                    .take(MAX_SUBAGENT_CARDS).associate { it.key to it.value }
            } else {
                updated
            }
        }
    }

    suspend fun spawnSubAgentWorkflow(event: SubAgentEvent) {
        val parentSession = sessionUseCase.getSessionById(event.parentSessionId)
        if (parentSession == null) {
            FileLogger.w(TAG, "子代理父会话不存在: ${event.parentSessionId}")
            subAgentEventBus.release(event.subSessionId)
            return
        }
        if (sessionUseCase.getSessionById(event.subSessionId) == null) {
            FileLogger.w(TAG, "子代理会话已被删除，跳过启动: ${event.subSessionId}")
            subAgentEventBus.release(event.subSessionId)
            return
        }
        if (isSessionActive(event.subSessionId)) return

        startRun(event.parentSessionId, event.subSessionId, event.detail)
    }

    fun enqueueSubAgentNotification(event: SubAgentEvent) {
        scope.launch {
            val title = sessionUseCase.getSessionById(event.subSessionId)?.title ?: context.getString(R.string.subagent_card_default_agent)
            val digest = if (event.type == SubAgentEventType.COMPLETED) {
                withContext(Dispatchers.IO) {
                    runCatching {
                        SubAgentDigester.digest(messageRepository.getMessagesBySessionOnce(event.subSessionId))
                    }
                        .onFailure { FileLogger.w(TAG, "子代理结果摘要提取失败: ${event.subSessionId}", it) }
                        .getOrNull()
                }
            } else {
                null
            }
            markSubAgentFinished(
                subSessionId = event.subSessionId,
                status = if (event.type == SubAgentEventType.FAILED) {
                    SubAgentCardStatus.FAILED
                } else {
                    SubAgentCardStatus.COMPLETED
                },
                digest = digest
            )
            notifyParentSubAgentFinished(
                parentSessionId = event.parentSessionId,
                subSessionId = event.subSessionId,
                title = title,
                outcome = if (event.type == SubAgentEventType.FAILED) {
                    NotificationOutcome.FAILED
                } else {
                    NotificationOutcome.COMPLETED
                },
                detail = event.detail.takeIf { it.isNotBlank() && event.type == SubAgentEventType.FAILED },
                resultExcerpt = digest?.excerpt,
                changedFiles = digest?.changedFiles.orEmpty(),
                changedFileCount = digest?.changedFileCount,
                errorCode = event.errorCode,
                runIndex = nextRun(event.subSessionId)
            )
        }
    }

    /** 同一子代理每次终态通知分配一个递增的运行序号；父代理据此把 error 与唤醒后的 completed 对上账。 */
    private fun nextRun(subSessionId: String): Int = runCounters.merge(subSessionId, 1) { a, b -> a + b } ?: 1

    /** 子会话已删除或全部停止时清掉运行序号，避免按 id 累计到不存在的会话上。 */
    fun forgetSubAgent(subSessionId: String) {
        runCounters.remove(subSessionId)
    }

    suspend fun deliverMessageToSubAgent(event: SubAgentEvent) {
        val senderTitle = sessionUseCase.getSessionById(event.parentSessionId)?.title ?: context.getString(R.string.chat_main_session_title)
        deliverAgentMessage(
            recipientSessionId = event.subSessionId,
            senderSessionId = event.parentSessionId,
            senderTitle = senderTitle,
            message = event.detail,
            fromParent = true
        )
    }

    suspend fun deliverMessageToParent(event: SubAgentEvent) {
        val senderTitle = sessionUseCase.getSessionById(event.subSessionId)?.title ?: context.getString(R.string.subagent_card_default_agent)
        deliverAgentMessage(
            recipientSessionId = event.parentSessionId,
            senderSessionId = event.subSessionId,
            senderTitle = senderTitle,
            message = event.detail,
            fromParent = false
        )
    }

    private suspend fun deliverAgentMessage(
        recipientSessionId: String,
        senderSessionId: String,
        senderTitle: String,
        message: String,
        fromParent: Boolean
    ) {
        if (message.isBlank()) return
        if (sessionUseCase.getSessionById(recipientSessionId) == null) return
        val item = PendingNotification(
            kind = AgentNotificationKind.AGENT_MESSAGE,
            sourceId = senderSessionId,
            title = senderTitle,
            outcome = NotificationOutcome.COMPLETED,
            message = message,
            fromParent = fromParent
        )
        deliverEvent(recipientSessionId, item)
    }

    suspend fun notifyParentSubAgentStopped(
        parentSessionId: String,
        subSessionId: String,
        title: String,
        detail: String
    ) {
        notifyParentSubAgentFinished(
            parentSessionId = parentSessionId,
            subSessionId = subSessionId,
            title = title,
            outcome = NotificationOutcome.STOPPED,
            detail = detail,
            runIndex = nextRun(subSessionId)
        )
    }

    suspend fun notifyParentSubAgentFinished(
        parentSessionId: String,
        subSessionId: String,
        title: String,
        outcome: NotificationOutcome,
        detail: String?,
        resultExcerpt: String? = null,
        changedFiles: List<String> = emptyList(),
        changedFileCount: Int? = null,
        errorCode: String? = null,
        runIndex: Int? = null
    ) {
        val item = PendingNotification(
            kind = AgentNotificationKind.SUBAGENT,
            sourceId = subSessionId,
            title = title,
            outcome = outcome,
            detail = detail,
            resultExcerpt = resultExcerpt,
            changedFiles = changedFiles,
            changedFileCount = changedFileCount,
            errorCode = errorCode,
            runIndex = runIndex
        )
        deliverEvent(parentSessionId, item)
    }

    private companion object {
        // 日志标签沿用拆分前的名字，既有日志过滤仍能命中。
        const val TAG = "AgentRunManager"
        const val MAX_SUBAGENT_CARDS = 50
    }
}
