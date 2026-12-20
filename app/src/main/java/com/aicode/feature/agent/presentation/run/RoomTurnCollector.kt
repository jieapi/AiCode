package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.subagent.SubAgentEventType
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.domain.model.COMPACTION_FAILURE_TOOL_NAME
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.RequestQueueState
import com.aicode.feature.agent.presentation.RunningToolOutput

/**
 * Room 会话一轮运行的事件收集：把工作流事件翻译为运行态更新与消息落库（助手/工具行、token 计数）。
 *
 * 子代理完成/失败通知与后台完成提醒经构造时注入的回调发出；准入、取消与收尾由 [AgentRunManager] 掌握。
 */
internal class RoomTurnCollector(
    private val sessionId: String,
    private val isSubSession: Boolean,
    private val context: Context,
    private val stream: RunStreamState,
    private val tracker: TurnReasoningTracker,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val chatSessionRepository: ChatSessionRepository,
    private val startPendingTitle: () -> Unit,
    private val onSubAgentEvent: suspend (SubAgentEventType, String?, String?) -> Unit,
    private val onCompleted: suspend () -> Unit
) {
    /** 本轮是否收到 Failed 事件；收尾时据此决定不切到成功态。 */
    var failed = false
        private set

    /** 本轮是否有正文或工具产出；目标续跑据此判断是否空转。 */
    var turnHadActivity = false
        private set

    suspend fun onEvent(event: AgentEvent) {
        when (event) {
            is AgentEvent.RequestQueued -> stream.setRequestQueueState(sessionId, RequestQueueState(event.requestsAhead))
            AgentEvent.RequestStarted -> stream.setRequestQueueState(sessionId, null)
            is AgentEvent.AssistantDelta -> {
                startPendingTitle()
                if (tracker.onAssistantDelta(event)) turnHadActivity = true
            }
            is AgentEvent.ReasoningDelta -> tracker.onReasoningDelta(event)
            is AgentEvent.ToolCallPreparing -> tracker.onToolCallPreparing(event)
            is AgentEvent.Retrying -> tracker.onRetrying(event)
            is AgentEvent.KeySwitched -> tracker.onKeySwitched(event)
            is AgentEvent.CompactionStarted -> tracker.onCompactionStarted()
            AgentEvent.CompactionFinished -> stream.onCompactionFinished(sessionId)
            is AgentEvent.ContextUsage -> stream.onContextUsage(sessionId, event)
            is AgentEvent.CompactionFailed -> {
                stream.onCompactionFailed(sessionId)
                messagePersistenceUseCase.persist(
                    sessionId,
                    MessageRole.TOOL,
                    event.reason,
                    toolName = COMPACTION_FAILURE_TOOL_NAME,
                    isError = true
                )
            }
            is AgentEvent.AssistantText -> onAssistantText(event)
            is AgentEvent.ToolCallStarted -> onToolCallStarted(event)
            is AgentEvent.ToolCallProgress -> {
                val msgId = "tool_${event.id}"
                stream.setRunningTool(
                    sessionId,
                    msgId,
                    RunningToolOutput(
                        msgId,
                        event.accumulated,
                        event.toolName,
                        stream.toolArgsFor(msgId) ?: ""
                    )
                )
            }
            is AgentEvent.ToolCallFinished -> onToolCallFinished(event)
            is AgentEvent.Failed -> {
                stream.setRequestQueueState(sessionId, null)
                failed = true
                stream.setCompacting(sessionId, false)
                stream.setState(sessionId, AgentUIState.Error(stream.describeFailure(event)))
                if (isSubSession) onSubAgentEvent(SubAgentEventType.FAILED, event.error, event.reasonCode)
            }
            AgentEvent.Completed -> {
                stream.setRequestQueueState(sessionId, null)
                stream.setRetryState(sessionId, null)
                stream.setKeySwitchState(sessionId, null)
                stream.setCompacting(sessionId, false)
                if (isSubSession) onSubAgentEvent(SubAgentEventType.COMPLETED, null, null)
                onCompleted()
            }
            is AgentEvent.ModeChanged -> {
            }
            is AgentEvent.TransientInstruction -> {
                // 外部工作流或插件发来的临时指令不写入本地消息表。
            }
            is AgentEvent.WorkflowStateChanged -> {
                // workflowState 由当前 workflow 的 persistence sink 提交。
            }
        }
    }

    private suspend fun onAssistantText(event: AgentEvent.AssistantText) {
        val settled = tracker.settleAssistant(event)
        messagePersistenceUseCase.persist(
            sessionId,
            MessageRole.ASSISTANT,
            settled.content,
            id = settled.messageId,
            toolCalls = event.toolCalls,
            reasoning = settled.reasoning,
            signature = event.signature.ifEmpty { null },
            thinkingBlocksJson = event.thinkingBlocksJson.ifEmpty { null },
            attachments = event.attachments,
            inputTokens = event.inputTokens,
            outputTokens = event.outputTokens,
            cachedInputTokens = event.cachedInputTokens,
            ttfbMillis = event.ttfbMillis,
            generationWindowMillis = event.generationWindowMillis
        )
        stream.markAssistantPersisted(sessionId, settled.messageId, settled.content, settled.reasoning.orEmpty())
        if (event.inputTokens > 0 || event.outputTokens > 0) {
            stream.emitLlmCall(sessionId, event.inputTokens, event.outputTokens, event.cachedInputTokens)
            runCatching {
                chatSessionRepository.addTokenUsage(sessionId, event.inputTokens, event.outputTokens)
                if (event.inputTokens > 0) {
                    chatSessionRepository.updateLastInputTokens(sessionId, event.inputTokens)
                }
            }
        } else {
            stream.emitLlmCall(sessionId, 0, 0, 0)
        }
        event.persisted?.complete(Unit)
    }

    private suspend fun onToolCallStarted(event: AgentEvent.ToolCallStarted) {
        turnHadActivity = true
        val msgId = "tool_${event.id}"
        stream.setPreparingTool(sessionId, null)
        stream.rememberToolArgs(msgId, event.argsPreview)
        messagePersistenceUseCase.persist(
            sessionId,
            MessageRole.TOOL,
            "${SessionUseCase.PENDING_TOOL_MARKER} ${context.getString(R.string.agent_tool_executing, event.toolName)}",
            id = msgId,
            toolCallId = event.id,
            toolName = event.toolName,
            toolArgs = event.argsPreview,
            isError = false
        )
        stream.setRunningTool(
            sessionId,
            msgId,
            RunningToolOutput(msgId, "", event.toolName, event.argsPreview)
        )
    }

    private suspend fun onToolCallFinished(event: AgentEvent.ToolCallFinished) {
        val msgId = "tool_${event.id}"
        messagePersistenceUseCase.persist(
            sessionId,
            MessageRole.TOOL,
            event.result,
            id = msgId,
            toolCallId = event.id,
            toolName = event.toolName,
            toolArgs = event.argsPreview ?: stream.toolArgsFor(msgId),
            isError = event.isError,
            attachments = event.attachments
        )
        stream.forgetToolArgs(msgId)
        stream.removeRunningTool(sessionId, msgId)
        event.persisted?.complete(Unit)
    }
}
