package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.presentation.KeySwitchState
import com.aicode.feature.agent.presentation.LlmCallEvent
import com.aicode.feature.agent.presentation.RequestQueueState
import com.aicode.feature.agent.presentation.RetryState
import com.aicode.feature.agent.presentation.RunningToolOutput
import com.aicode.feature.agent.presentation.StreamingAssistantMessage
import com.aicode.feature.agent.presentation.hasVisibleContent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/** 一轮思考耗时：UI 内存态，由聊天页收到后写入自己的 map。 */
data class ReasoningDurationEvent(val messageId: String, val durationMs: Long)

/**
 * 运行中的 UI 内存态：顶层 agent 状态、运行中/准备中的工具、压缩、重试、切 Key、排队提示、上下文用量、
 * 流式助手消息与思考耗时事件。只做状态转移，不落库；落库由各轮次的事件收集器与 [AgentRunManager] 负责。
 */
internal class RunStreamState(private val context: Context) {
    private val streamingAssistantStore = StreamingAssistantStore()

    val streamingAssistants: StateFlow<Map<String, StreamingAssistantMessage>> = streamingAssistantStore.messages

    private val _agentStates = MutableStateFlow<Map<String, AgentUIState>>(emptyMap())
    val agentStates: StateFlow<Map<String, AgentUIState>> = _agentStates.asStateFlow()

    private val _completedSessions = MutableStateFlow<Set<String>>(emptySet())
    val completedSessions: StateFlow<Set<String>> = _completedSessions.asStateFlow()

    private val _runningTools = MutableStateFlow<Map<String, Map<String, RunningToolOutput>>>(emptyMap())
    val runningTools: StateFlow<Map<String, Map<String, RunningToolOutput>>> = _runningTools.asStateFlow()

    private val _preparingTools = MutableStateFlow<Map<String, String>>(emptyMap())
    val preparingTools: StateFlow<Map<String, String>> = _preparingTools.asStateFlow()

    private val _compactingSessions = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    val compactingSessions: StateFlow<Map<String, Boolean>> = _compactingSessions.asStateFlow()

    private val _compactionFailedSessions = MutableStateFlow<Set<String>>(emptySet())

    private val _contextUsages = MutableStateFlow<Map<String, AgentEvent.ContextUsage>>(emptyMap())
    val contextUsages: StateFlow<Map<String, AgentEvent.ContextUsage>> = _contextUsages.asStateFlow()

    private val _llmCallEvents = MutableSharedFlow<LlmCallEvent>(extraBufferCapacity = 16)
    val llmCallEvents: SharedFlow<LlmCallEvent> = _llmCallEvents.asSharedFlow()

    private val _reasoningDurationEvents = MutableSharedFlow<ReasoningDurationEvent>(extraBufferCapacity = 32)
    val reasoningDurationEvents: SharedFlow<ReasoningDurationEvent> = _reasoningDurationEvents.asSharedFlow()

    private val _retryStates = MutableStateFlow<Map<String, RetryState?>>(emptyMap())
    val retryStates: StateFlow<Map<String, RetryState?>> = _retryStates.asStateFlow()

    private val _requestQueueStates = MutableStateFlow<Map<String, RequestQueueState>>(emptyMap())
    val requestQueueStates: StateFlow<Map<String, RequestQueueState>> = _requestQueueStates.asStateFlow()

    private val _keySwitchStates = MutableStateFlow<Map<String, KeySwitchState?>>(emptyMap())
    val keySwitchStates: StateFlow<Map<String, KeySwitchState?>> = _keySwitchStates.asStateFlow()

    /** 工具调用传入参数（argsPreview）按落库消息 id 暂存。 */
    private val toolArgsByMsgId = ConcurrentHashMap<String, String>()

    fun acknowledgeRenderedAssistant(sessionId: String, messageId: String) {
        streamingAssistantStore.acknowledgeRenderedAssistant(sessionId, messageId)
    }

    fun setSelectedLocalSession(ownerToken: Any, sessionId: String?) {
        streamingAssistantStore.setSelectedSession(ownerToken, sessionId)
    }

    fun startRun(sessionId: String, token: Any) {
        streamingAssistantStore.startRun(sessionId, token)
    }

    fun finishRun(sessionId: String, token: Any, finishedAt: Long? = null) {
        streamingAssistantStore.finishRun(sessionId, token, finishedAt)
    }

    fun setCommandRunning(sessionId: String, running: Boolean) {
        streamingAssistantStore.setCommandRunning(sessionId, running)
    }

    fun clearStreamingAssistant(sessionId: String) {
        streamingAssistantStore.clear(sessionId)
    }

    fun clearStreamingSession(sessionId: String) {
        streamingAssistantStore.clearSession(sessionId)
    }

    fun clearAllStreaming() {
        streamingAssistantStore.clearAll()
    }

    fun settlePartialAssistant(
        sessionId: String,
        stoppedText: String,
        stoppedAt: Long,
        hasRunningTools: Boolean
    ): StreamingAssistantMessage? =
        streamingAssistantStore.settlePartial(sessionId, stoppedText, stoppedAt, hasRunningTools)

    fun markAssistantPersisted(sessionId: String, messageId: String, content: String, reasoning: String) {
        streamingAssistantStore.markPersisted(sessionId, messageId, content, reasoning)
    }

    fun updateStreamingAssistant(
        sessionId: String,
        messageId: String,
        transform: (StreamingAssistantMessage) -> StreamingAssistantMessage
    ) {
        streamingAssistantStore.update(sessionId, messageId, transform)
    }

    /** 仅当该消息仍是当前流式消息时更新，不会凭空创建。 */
    fun updateStreamingAssistantIfPresent(
        sessionId: String,
        messageId: String?,
        transform: (StreamingAssistantMessage) -> StreamingAssistantMessage
    ) {
        streamingAssistantStore.updateIfPresent(sessionId, messageId, transform)
    }

    fun setState(sessionId: String, state: AgentUIState) {
        _agentStates.update { it + (sessionId to state) }
    }

    fun stateOf(sessionId: String): AgentUIState? = _agentStates.value[sessionId]

    fun markCompleted(sessionId: String) {
        _completedSessions.update { it + sessionId }
    }

    fun unmarkCompleted(sessionId: String) {
        _completedSessions.update { it - sessionId }
    }

    fun describeFailure(event: AgentEvent.Failed): String {
        val localized = when (event.reasonCode) {
            "refusal", "SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII" ->
                context.getString(R.string.agent_stop_refusal)
            "model_context_window_exceeded" -> context.getString(R.string.agent_stop_context_exceeded)
            "input_budget_exceeded" -> context.getString(R.string.agent_input_budget_exceeded)
            "PLUGIN_ATTACHMENTS_UNSUPPORTED" -> context.getString(R.string.chat_attachment_workflow_unsupported)
            "ATTACHMENT_TOO_LARGE", "ATTACHMENT_TOO_MANY", "ATTACHMENT_EMPTY",
            "ATTACHMENT_UNAVAILABLE", "ATTACHMENT_INVALID", "ATTACHMENT_BUSY", "ATTACHMENT_IO_ERROR" ->
                context.getString(R.string.chat_attachment_plugin_failed)
            else -> null
        }
        return localized ?: event.error
    }

    fun setRunningTool(sessionId: String, msgId: String, tool: RunningToolOutput) {
        _runningTools.update { all ->
            all + (sessionId to ((all[sessionId] ?: emptyMap()) + (msgId to tool)))
        }
    }

    fun removeRunningTool(sessionId: String, msgId: String) {
        _runningTools.update { all ->
            val sessionTools = all[sessionId] ?: return@update all
            val updated = sessionTools - msgId
            if (updated.isEmpty()) all - sessionId else all + (sessionId to updated)
        }
    }

    fun setPreparingTool(sessionId: String, toolName: String?) {
        _preparingTools.update { current ->
            when {
                toolName == null -> if (current.containsKey(sessionId)) current - sessionId else current
                current[sessionId] != toolName -> current + (sessionId to toolName)
                else -> current
            }
        }
    }

    fun setCompacting(sessionId: String, compacting: Boolean) {
        _compactingSessions.update { if (compacting) it + (sessionId to true) else it - sessionId }
    }

    fun setRetryState(sessionId: String, state: RetryState?) {
        _retryStates.update { if (state == null) it - sessionId else it + (sessionId to state) }
    }

    fun setRequestQueueState(sessionId: String, state: RequestQueueState?) {
        _requestQueueStates.update { if (state == null) it - sessionId else it + (sessionId to state) }
    }

    fun setKeySwitchState(sessionId: String, state: KeySwitchState?) {
        _keySwitchStates.update { if (state == null) it - sessionId else it + (sessionId to state) }
    }

    fun onContextUsage(sessionId: String, usage: AgentEvent.ContextUsage) {
        _contextUsages.update { it + (sessionId to usage) }
    }

    fun clearUsage(sessionId: String) {
        _contextUsages.update { it - sessionId }
    }

    fun clearCompactionFailure(sessionId: String) {
        _compactionFailedSessions.update { it - sessionId }
    }

    /** 压缩结束：未失败的会话清掉旧用量；失败标记无论成败都只保留到本次结束。 */
    fun onCompactionFinished(sessionId: String) {
        setCompacting(sessionId, false)
        if (sessionId !in _compactionFailedSessions.value) _contextUsages.update { it - sessionId }
        _compactionFailedSessions.update { it - sessionId }
    }

    fun onCompactionFailed(sessionId: String) {
        setCompacting(sessionId, false)
        _compactionFailedSessions.update { it + sessionId }
    }

    fun rememberToolArgs(messageId: String, args: String) {
        toolArgsByMsgId[messageId] = args
    }

    fun toolArgsFor(messageId: String): String? = toolArgsByMsgId[messageId]

    fun forgetToolArgs(messageId: String) {
        toolArgsByMsgId.remove(messageId)
    }

    fun emitLlmCall(sessionId: String, inputTokens: Int, outputTokens: Int, cachedInputTokens: Int) {
        _llmCallEvents.tryEmit(LlmCallEvent(sessionId, inputTokens, outputTokens, cachedInputTokens))
    }

    fun emitReasoningDuration(messageId: String, durationMs: Long) {
        _reasoningDurationEvents.tryEmit(ReasoningDurationEvent(messageId, durationMs))
    }

    /** 一轮结束：清掉只在本轮内有意义的瞬时提示与工具占位。 */
    fun resetTurnState(sessionId: String) {
        _runningTools.update { it - sessionId }
        setPreparingTool(sessionId, null)
        setCompacting(sessionId, false)
        setRetryState(sessionId, null)
        setRequestQueueState(sessionId, null)
        setKeySwitchState(sessionId, null)
    }

    /** 用户点停：与 [resetTurnState] 相同，但排队提示留到 job 真正退出时再清。 */
    fun resetStoppedTurn(sessionId: String) {
        _runningTools.update { it - sessionId }
        setPreparingTool(sessionId, null)
        setCompacting(sessionId, false)
        setRetryState(sessionId, null)
        setKeySwitchState(sessionId, null)
    }

    /** 回滚代码前清空该会话的运行态展示。 */
    fun resetForRewind(sessionId: String) {
        clearStreamingSession(sessionId)
        setState(sessionId, AgentUIState.Idle)
        _runningTools.update { it - sessionId }
        setCompacting(sessionId, false)
        clearUsage(sessionId)
        clearCompactionFailure(sessionId)
        setRetryState(sessionId, null)
    }

    fun clearSession(sessionId: String) {
        clearUsage(sessionId)
        clearStreamingSession(sessionId)
        _agentStates.update { it - sessionId }
        _runningTools.update { it - sessionId }
        _retryStates.update { it - sessionId }
    }

    /** 停止全部会话：状态归 Idle、流式内容与工具占位清空。 */
    fun resetAll() {
        _agentStates.update { states -> states.mapValues { AgentUIState.Idle } }
        clearAllStreaming()
        _runningTools.value = emptyMap()
        _retryStates.value = emptyMap()
    }
}

/** 定稿的助手消息：归一化后的正文、思考与本次思考耗时（供调用方落库）。 */
internal data class SettledAssistant(
    val messageId: String,
    val content: String,
    val reasoning: String?,
    val reasoningDurationMs: Long?
)

/**
 * 一轮运行内的思考计时：跟踪当前流式助手消息与思考起止时间，换消息或思考结束时把耗时写回流式消息；
 * 重试、切 Key、压缩开始会重置本轮的流式消息与计时。
 */
internal class TurnReasoningTracker(
    private val stream: RunStreamState,
    private val sessionId: String
) {
    private var currentAssistantMessageId: String? = null
    private var reasoningStart: Long? = null
    private var reasoningEnd: Long? = null

    /** 助手正文增量；返回增量是否含可见内容，调用方据此判定本轮有产出。 */
    fun onAssistantDelta(event: AgentEvent.AssistantDelta): Boolean {
        stream.setRequestQueueState(sessionId, null)
        startAssistantMessage(event.messageId)
        val visible = event.accumulated.hasVisibleContent()
        if (visible) finishReasoning()
        stream.setRetryState(sessionId, null)
        stream.setKeySwitchState(sessionId, null)
        stream.updateStreamingAssistant(sessionId, event.messageId) {
            it.copy(content = event.accumulated)
        }
        return visible
    }

    fun onReasoningDelta(event: AgentEvent.ReasoningDelta) {
        stream.setRequestQueueState(sessionId, null)
        startAssistantMessage(event.messageId)
        stream.setRetryState(sessionId, null)
        stream.setKeySwitchState(sessionId, null)
        if (reasoningStart == null) {
            reasoningStart = System.currentTimeMillis()
            reasoningEnd = null
        }
        stream.updateStreamingAssistant(sessionId, event.messageId) {
            it.copy(
                reasoning = event.accumulated,
                reasoningStartMs = reasoningStart,
                reasoningEndMs = reasoningEnd
            )
        }
    }

    fun onToolCallPreparing(event: AgentEvent.ToolCallPreparing) {
        finishReasoning()
        stream.setPreparingTool(sessionId, event.toolName)
    }

    fun onRetrying(event: AgentEvent.Retrying) {
        resetCurrentMessage()
        stream.setRetryState(sessionId, RetryState(event.attempt, event.maxRetries, event.error))
        stream.setKeySwitchState(sessionId, null)
    }

    fun onKeySwitched(event: AgentEvent.KeySwitched) {
        resetCurrentMessage()
        stream.setKeySwitchState(sessionId, KeySwitchState(event.newIndex, event.total))
    }

    fun onCompactionStarted() {
        resetCurrentMessage()
        stream.setRetryState(sessionId, null)
        stream.setKeySwitchState(sessionId, null)
        stream.setCompacting(sessionId, true)
        stream.clearCompactionFailure(sessionId)
    }

    /** 助手正文定稿：归一化空内容、结算思考耗时并把流式消息置为已定稿。 */
    fun settleAssistant(event: AgentEvent.AssistantText): SettledAssistant {
        startAssistantMessage(event.messageId)
        finishReasoning()
        val normalized = if (event.content.hasVisibleContent()) event.content else ""
        val reasoning = event.reasoning.takeIf { it.hasVisibleContent() }
        val reasoningDuration = reasoningStart?.let { start -> reasoningEnd?.minus(start) }
        stream.updateStreamingAssistant(sessionId, event.messageId) {
            it.copy(
                content = normalized,
                reasoning = reasoning.orEmpty(),
                settled = true,
                persisted = false,
                reasoningStartMs = reasoningStart,
                reasoningEndMs = reasoningEnd
            )
        }
        reasoningStart = null
        reasoningEnd = null

        if (event.toolCalls.isEmpty()) {
            stream.setPreparingTool(sessionId, null)
        }

        if (reasoningDuration != null && reasoningDuration > 0) {
            stream.emitReasoningDuration(event.messageId, reasoningDuration)
        }
        return SettledAssistant(event.messageId, normalized, reasoning, reasoningDuration)
    }

    private fun startAssistantMessage(messageId: String) {
        if (currentAssistantMessageId == messageId) return
        currentAssistantMessageId = messageId
        reasoningStart = null
        reasoningEnd = null
    }

    private fun finishReasoning() {
        val start = reasoningStart ?: return
        if (reasoningEnd == null) {
            val end = System.currentTimeMillis()
            reasoningEnd = end
            stream.updateStreamingAssistantIfPresent(sessionId, currentAssistantMessageId) {
                it.copy(reasoningStartMs = start, reasoningEndMs = end)
            }
        }
    }

    private fun resetCurrentMessage() {
        stream.clearStreamingAssistant(sessionId)
        currentAssistantMessageId = null
        reasoningStart = null
        reasoningEnd = null
    }
}
