package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.presentation.RequestQueueState
import com.aicode.feature.agent.presentation.RunningToolOutput

/**
 * 外部会话一轮运行的事件收集：与 Room 会话共用同一套运行态转移，但不写 Room，
 * 已提交的助手正文与工具结果经构造时注入的回调转交插件。
 */
internal class ExternalTurnCollector(
    private val sessionId: String,
    private val stream: RunStreamState,
    private val tracker: TurnReasoningTracker,
    private val onCommittedEvent: suspend (AgentEvent) -> Unit
) {
    /** 本轮是否收到 Failed 事件；收尾时据此决定不切到成功态。 */
    var failed = false
        private set

    private val toolArgs = mutableMapOf<String, String>()

    suspend fun onEvent(event: AgentEvent) {
        when (event) {
            is AgentEvent.RequestQueued -> stream.setRequestQueueState(sessionId, RequestQueueState(event.requestsAhead))
            AgentEvent.RequestStarted -> stream.setRequestQueueState(sessionId, null)
            is AgentEvent.AssistantDelta -> tracker.onAssistantDelta(event)
            is AgentEvent.ReasoningDelta -> tracker.onReasoningDelta(event)
            is AgentEvent.ToolCallPreparing -> tracker.onToolCallPreparing(event)
            is AgentEvent.Retrying -> tracker.onRetrying(event)
            is AgentEvent.KeySwitched -> tracker.onKeySwitched(event)
            is AgentEvent.CompactionStarted -> tracker.onCompactionStarted()
            AgentEvent.CompactionFinished -> stream.onCompactionFinished(sessionId)
            is AgentEvent.ContextUsage -> stream.onContextUsage(sessionId, event)
            is AgentEvent.CompactionFailed -> stream.onCompactionFailed(sessionId)
            is AgentEvent.AssistantText -> onAssistantText(event)
            is AgentEvent.ToolCallStarted -> {
                val msgId = "tool_${event.id}"
                stream.setPreparingTool(sessionId, null)
                toolArgs[msgId] = event.argsPreview
                stream.setRunningTool(
                    sessionId,
                    msgId,
                    RunningToolOutput(msgId, "", event.toolName, event.argsPreview)
                )
            }
            is AgentEvent.ToolCallProgress -> {
                val msgId = "tool_${event.id}"
                stream.setRunningTool(
                    sessionId,
                    msgId,
                    RunningToolOutput(
                        msgId,
                        event.accumulated,
                        event.toolName,
                        toolArgs[msgId] ?: ""
                    )
                )
            }
            is AgentEvent.ToolCallFinished -> {
                val msgId = "tool_${event.id}"
                toolArgs.remove(msgId)
                stream.removeRunningTool(sessionId, msgId)
                event.persisted?.complete(Unit)
                onCommittedEvent(event)
            }
            is AgentEvent.Failed -> {
                stream.setRequestQueueState(sessionId, null)
                failed = true
                stream.setCompacting(sessionId, false)
                stream.setState(sessionId, AgentUIState.Error(stream.describeFailure(event)))
            }
            AgentEvent.Completed -> {
                stream.setRequestQueueState(sessionId, null)
                stream.setRetryState(sessionId, null)
                stream.setKeySwitchState(sessionId, null)
                stream.setCompacting(sessionId, false)
            }
            is AgentEvent.ModeChanged -> {
            }
            is AgentEvent.TransientInstruction -> {
            }
            is AgentEvent.WorkflowStateChanged -> {
            }
        }
    }

    private suspend fun onAssistantText(event: AgentEvent.AssistantText) {
        val settled = tracker.settleAssistant(event)
        if (event.inputTokens > 0 || event.outputTokens > 0) {
            stream.emitLlmCall(
                sessionId,
                event.inputTokens,
                event.outputTokens,
                event.cachedInputTokens
            )
        } else {
            stream.emitLlmCall(sessionId, 0, 0, 0)
        }
        stream.markAssistantPersisted(
            sessionId,
            settled.messageId,
            settled.content,
            settled.reasoning.orEmpty()
        )
        event.persisted?.complete(Unit)
        onCommittedEvent(event)
    }
}
