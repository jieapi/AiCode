package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.tool.AgentTool
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 运行期的上下文压缩触发点：手动 /compress、每次模型请求发出前按阈值压缩、上游报上下文超限后的强制恢复。
 * 摘要生成本身由 [ContextCompactor] 完成，这里负责选压缩模型、传窗口预算与落库端口，并在压缩实际发生时派发 hook。
 */
@Singleton
class RunCompactor @Inject constructor(
    private val contextCompactor: ContextCompactor,
    private val modelResolver: WorkflowModelResolver,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val pluginHookDispatcher: AgentHookDispatcher
) {
    /**
     * 手动压缩指定会话（供 /compress 命令调用）。压缩结果由 [ContextCompactor] 内部持久化，
     * 进度事件经 [onEvent] 推送。
     * @return 是否实际触发了压缩（历史过短时返回 false，不改动）。
     */
    suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean {
        val provider = modelResolver.effectiveProvider(sessionId)
        val history = messagePersistenceUseCase.buildHistory(sessionId, "__manual_compress__")
        if (history.size <= 2) return false
        val compactionProvider = modelResolver.compactionProvider(sessionId) ?: provider
        // 摘要仍用专用压缩模型（尊重用户选择），但保留最近消息的窗口预算按主聊天模型算，
        // 与自动压缩一致——否则小窗口的压缩模型会让手动压缩保留的最近上下文偏少。
        val result = contextCompactor.compactIfNeeded(history, compactionProvider, sessionId, force = true, windowProvider = provider, onEvent = onEvent)
        return result.compacted
    }

    /** 模型请求发出前的阈值压缩；真正压缩时派发 compaction hook。压缩进度与失败事件原样透传给调用方。 */
    suspend fun compactBeforeRequest(
        messages: List<AgentMessage>,
        context: AgentContext,
        compactionProvider: AIProvider,
        windowProvider: AIProvider,
        systemPrompt: String,
        tools: List<AgentTool>,
        predictedInput: Int,
        roomSessionId: String?,
        hook: RunHookContext,
        onEvent: suspend (AgentEvent) -> Unit
    ): CompactionResult {
        val compaction = contextCompactor.compactIfNeeded(
            messages,
            compactionProvider,
            roomSessionId,
            windowProvider = windowProvider,
            systemPrompt = systemPrompt,
            tools = tools,
            currentInputTokens = predictedInput,
            persistence = context.turn?.persistence,
            onEvent = onEvent
        )
        if (compaction.compacted) {
            hook.sessionId?.let { sessionId ->
                pluginHookDispatcher.dispatch(
                    AgentObserveEvent.Compaction(
                        runId = hook.runId,
                        sessionId = sessionId,
                        mode = context.mode.name,
                        scope = hook.scope,
                        agentName = hook.agentName,
                        estimatedInputTokens = predictedInput
                    )
                )
            }
        }
        return compaction
    }

    /** 上游报上下文超限后的强制压缩；每次请求内只尝试一次，由调用方控制。 */
    suspend fun recoverFromOverflow(
        messages: List<AgentMessage>,
        context: AgentContext,
        compactionProvider: AIProvider,
        windowProvider: AIProvider,
        systemPrompt: String,
        tools: List<AgentTool>,
        predictedInput: Int,
        roomSessionId: String?,
        onEvent: suspend (AgentEvent) -> Unit
    ): CompactionResult = contextCompactor.compactIfNeeded(
        messages,
        compactionProvider,
        roomSessionId,
        force = true,
        windowProvider = windowProvider,
        systemPrompt = systemPrompt,
        tools = tools,
        currentInputTokens = predictedInput,
        onEvent = onEvent,
        persistence = context.turn?.persistence
    )
}
