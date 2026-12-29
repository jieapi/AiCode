package com.aicode.feature.agent.domain.workflow

import android.os.SystemClock
import com.aicode.core.util.FileLogger
import com.aicode.core.util.runCancellationSafeTail
import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.agent.domain.hook.AgentObserveEvent
import com.aicode.feature.agent.domain.hook.ToolDelegation
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.agent.domain.provider.toReasoningCapability
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.agent.domain.tool.toTransportString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

/**
 * 阶段三重构 (完全版)：基于不可变状态 (Immutable State) 与 MVI 架构的 Agent 工作流引擎。
 * 通过定义明确的 AgentSessionState, AgentAction 与 AgentSideEffect，
 * 采用 Reducer 来进行状态扭转，将纯函数的业务逻辑与带有副作用的外部环境操作完全解耦。
 *
 * 本类只做编排与状态持有：模型解析交给 [WorkflowModelResolver]，压缩触发交给 [RunCompactor]，
 * 单次模型请求交给 [LlmRequestPipeline]，工具调用交给 [ToolCallPipeline]，模式切换交给 [AgentModeTransitions]。
 */
class StatefulAgentWorkflow @Inject constructor(
    private val promptProvider: SystemPromptProvider,
    private val modelResolver: WorkflowModelResolver,
    private val runCompactor: RunCompactor,
    private val llmPipeline: LlmRequestPipeline,
    private val toolPipeline: ToolCallPipeline,
    private val modeTransitions: AgentModeTransitions,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val pluginHookDispatcher: AgentHookDispatcher,
    private val callRecorder: LlmCallRecorder
) : AgentWorkflow {

    private companion object {
        const val TAG = "StatefulAgentWorkflow"
        const val USER_REJECTED_CODE = "USER_REJECTED"
        const val TITLE_GENERATOR_FILE = "agent/title-generator.md"
        const val TITLE_MAX_CHARS = 50
        const val COMMIT_GENERATOR_FILE = "agent/commit-generator.md"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
    }

    override suspend fun estimateContextUsage(context: AgentContext, tools: List<AgentTool>): ContextUsageEstimate {
        val config = modelResolver.providerConfig(context)
        val metadata = modelResolver.metadataFor(config)
        val systemPrompt = runInterruptible(Dispatchers.IO) { promptProvider.build(context) }
        val tokens = withContext(Dispatchers.Default) { ContextTokenEstimator.estimate(systemPrompt, context.history, tools) }
        val usage = AgentEvent.ContextUsage(tokens, ModelContextPolicy.effectiveInputBudget(metadata), estimated = true)
        return ContextUsageEstimate(config.id, config.effectiveModel, usage)
    }

    override suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean =
        runCompactor.compactSession(sessionId, onEvent)

    /** 核心 Reducer，接收旧状态与 Action，返回新状态以及触发的副作用列表 (纯函数) */
    private fun reduce(
        state: AgentSessionState,
        action: AgentAction
    ): Pair<AgentSessionState, List<AgentSideEffect>> {
        var newState = state
        val effects = mutableListOf<AgentSideEffect>()

        when (action) {
            is AgentAction.InitRequest -> {
                newState = state.copy(messages = action.initialMessages)
                effects.add(AgentSideEffect.CallLlm)
            }
            is AgentAction.LlmResponse -> {
                val assistantMsg = AgentMessage.AssistantMessage(
                    id = action.messageId,
                    content = action.response.content,
                    toolCalls = action.response.toolCalls,
                    reasoning = action.response.reasoning ?: "",
                    signature = action.response.signature ?: "",
                    thinkingBlocksJson = action.response.thinkingBlocksJson ?: "",
                    images = action.response.images,
                    inputTokens = action.response.inputTokens
                )
                newState = state.copy(
                    messages = state.messages + assistantMsg,
                    iterations = state.iterations + 1
                )
                
                if (action.response.toolCalls.isEmpty()) {
                    if (action.response.isAborted) {
                        // 拒答/上下文超限：正文可能为空，静默结束会让用户看到空白气泡以为卡死。
                        newState = newState.copy(
                            isFinished = true,
                            error = action.response.stopDetail ?: "",
                            errorCode = action.response.stopReason
                        )
                    } else if (action.response.isTruncated) {
                        val continuation = AgentMessage.UserMessage(content = "Your response was truncated. Continue from where it stopped.")
                        newState = newState.copy(messages = newState.messages + continuation)
                        effects.add(AgentSideEffect.PersistUser(continuation))
                        effects.add(AgentSideEffect.CallLlm)
                    } else {
                        newState = newState.copy(isFinished = true)
                    }
                } else {
                    // 本批多个 tool_call：全部进入待权限队列，逐个弹窗收集批准；
                    // 全部批准后才进入并行执行阶段（见 PermissionEvaluated / ToolBatchFinished）。
                    val toolCalls = action.response.toolCalls.toList()
                    newState = newState.copy(
                        batchToolCalls = toolCalls,
                        pendingPermissionCalls = toolCalls,
                        approvedToolCalls = emptyList(),
                        rejectedToolResults = emptyMap()
                    )
                    effects.add(AgentSideEffect.RequestPermission(toolCalls.first()))
                }
            }
            is AgentAction.LlmError -> {
                newState = state.copy(isFinished = true, error = action.error, errorCode = action.reasonCode)
            }
            is AgentAction.PermissionEvaluated -> {
                if (action.approved) {
                    // 批准：当前 toolCall 移入已批准集合；若还有待请求权限的则继续弹窗，否则开始并行执行。
                    val remaining = newState.pendingPermissionCalls.filterNot { it.id == action.toolCall.id }
                    val approved = newState.approvedToolCalls + action.toolCall
                    newState = newState.copy(
                        pendingPermissionCalls = remaining,
                        approvedToolCalls = approved
                    )
                    if (remaining.isNotEmpty()) {
                        effects.add(AgentSideEffect.RequestPermission(remaining.first()))
                    } else {
                        effects.add(AgentSideEffect.ExecuteToolBatch(approved))
                    }
                } else {
                    val rawResult = ToolResult.Error(action.denyReason, action.errorCode).toTransportString()
                    if (action.errorCode == USER_REJECTED_CODE) {
                        // 模型一次可能返回多个 tool_calls。用户拒绝批次中任意一个 → 整批取消：
                        // 按 batchToolCalls 原始顺序为所有调用补上 tool 响应（不重复不遗漏），
                        // 否则 assistant(toolCalls=N) 后只有部分 tool 消息，OpenAI 会报 400
                        // "insufficient tool messages following tool_calls"。
                        val cancelled = newState.batchToolCalls.map { call ->
                            AgentMessage.ToolResultMessage(
                                id = call.id,
                                toolName = call.name,
                                result = ToolResult.Error(
                                    "用户拒绝了本轮工具调用，该调用未执行。",
                                    USER_REJECTED_CODE
                                ).toTransportString()
                            )
                        }
                        newState = state.copy(
                            messages = state.messages + cancelled,
                            batchToolCalls = emptyList(),
                            pendingPermissionCalls = emptyList(),
                            approvedToolCalls = emptyList(),
                            isFinished = true
                        )
                        // 已批准未执行（已收到 ToolCallStarted）的工具需补发完成事件，
                        // 否则 UI 与落库消息会一直停留在「执行中」。
                        if (state.approvedToolCalls.isNotEmpty()) {
                            effects.add(AgentSideEffect.CancelToolBatch(state.approvedToolCalls))
                        }
                        return newState to effects
                    }
                    // 策略/系统拒绝（如 PLAN 模式禁止执行）：记录拒绝结果，继续收集后续权限。
                    val remaining = newState.pendingPermissionCalls.filterNot { it.id == action.toolCall.id }
                    newState = newState.copy(
                        pendingPermissionCalls = remaining,
                        rejectedToolResults = newState.rejectedToolResults + (
                            action.toolCall.id to ToolBatchResult(
                                id = action.toolCall.id,
                                toolName = action.toolCall.name,
                                result = rawResult,
                                isError = true
                            )
                            )
                    )
                    if (remaining.isNotEmpty()) {
                        effects.add(AgentSideEffect.RequestPermission(remaining.first()))
                    } else {
                        effects.add(AgentSideEffect.ExecuteToolBatch(newState.approvedToolCalls))
                    }
                }
            }
            is AgentAction.ToolBatchFinished -> {
                // 本批工具全部执行完，按 batchToolCalls 原始顺序组装 tool 响应：
                // 优先取策略拒绝结果，其次取并行执行结果，保证与 assistant(toolCalls) 顺序一致。
                val resultsById = action.results.associateBy { it.id }
                val appendedMessages = mutableListOf<AgentMessage>()
                newState.batchToolCalls.forEach { call ->
                    val batchResult = newState.rejectedToolResults[call.id] ?: resultsById[call.id] ?: return@forEach
                    appendedMessages.add(
                        AgentMessage.ToolResultMessage(
                            id = batchResult.id,
                            toolName = batchResult.toolName,
                            result = batchResult.result,
                            images = batchResult.images,
                            modelResult = modelToolResultText(batchResult.toolName, batchResult.result)
                        )
                    )
                }
                newState = state.copy(
                    messages = state.messages + appendedMessages,
                    batchToolCalls = emptyList(),
                    pendingPermissionCalls = emptyList(),
                    approvedToolCalls = emptyList(),
                    rejectedToolResults = emptyMap()
                )
                effects.add(AgentSideEffect.CallLlm)
            }
        }
        
        return Pair(newState, effects)
    }

    override fun executeEvents(
        userRequest: String,
        context: AgentContext,
        tools: List<AgentTool>
    ): Flow<AgentEvent> {
        val hook = RunHookContext(
            sessionId = context.sessionId,
            runId = if (context.sessionId == null) "" else UUID.randomUUID().toString(),
            scope = if (context.agentDefinition != null) "subagent" else "main",
            agentName = context.agentDefinition?.name
        )
        var hookStarted = false
        var hookCompleted = false
        var hookTerminalError = false
        var runProvider: AIProvider? = null
        var hookErrorCode: String? = null
        var hookToolCalls = 0
        var hookMode = context.mode.name

        return channelFlow {
            val delegations = mutableMapOf<String, ToolDelegation>()
            if (hook.sessionId != null) {
                hookStarted = true
                pluginHookDispatcher.dispatch(
                    AgentObserveEvent.RunStarted(
                        runId = hook.runId,
                        sessionId = hook.sessionId,
                        mode = hookMode,
                        scope = hook.scope,
                        agentName = hook.agentName
                    )
                )
            }
        var currentContext = context
        var state = AgentSessionState()
        var currentTools = tools
        val actionQueue = ArrayDeque<AgentAction>()
        // 模式提醒仅在模式变化时随最新用户消息注入一次（不进 system，避免切换时 system 前缀变化打断缓存）。
        val modeReminder = modeTransitions.takeModeReminderIfChanged(currentContext.sessionId, currentContext.mode)
        actionQueue.addLast(
            AgentAction.InitRequest(
                currentContext.history + AgentMessage.UserMessage(
                    id = currentContext.inputMessageId,
                    content = if (modeReminder == null) userRequest else "$userRequest\n\n$modeReminder",
                    images = currentContext.inputImages
                )
            )
        )

        // 提示词构建会读取技能/子代理/记忆等文件（远程模式经 SFTP），必须离开收集本工作流的线程（Main），
        // 否则远程模式下每次会话首次发消息都会在主线程做多次文件/网络往返。
        val promptStartedNs = System.nanoTime()
        FileLogger.memoryCheckpoint(TAG, "prompt.start", details = "operation=$promptStartedNs")
        val systemPrompt = runInterruptible(Dispatchers.IO) { promptProvider.build(currentContext) }
        FileLogger.memoryCheckpoint(
            TAG,
            "prompt.ready",
            elapsedMs = (System.nanoTime() - promptStartedNs) / 1_000_000,
            details = "operation=$promptStartedNs promptChars=${systemPrompt.length}"
        )
        val providerStartedNs = System.nanoTime()
        FileLogger.memoryCheckpoint(TAG, "provider.start", details = "operation=$providerStartedNs")
        val aiProvider = modelResolver.effectiveProvider(currentContext)
        runProvider = aiProvider
        FileLogger.memoryCheckpoint(
            TAG,
            "provider.ready",
            elapsedMs = (System.nanoTime() - providerStartedNs) / 1_000_000,
            details = "operation=$providerStartedNs"
        )
        // 压缩失败后本轮（本次用户请求内）不再重复尝试压缩，避免每次 LLM 调用都白试一次。
        var compactionAttemptFailed = false
        val metadata = modelResolver.metadataFor(aiProvider)
        // 思考能力随模型走：每次请求刷新，切模型后档位集合立即变化（resolver 用它判断能否关闭与降级目标）。
        aiProvider.reasoningCapability = metadata.toReasoningCapability()
        val lastAssistantIndex = currentContext.history.indexOfLast { it is AgentMessage.AssistantMessage && it.inputTokens > 0 }
        var baselineEstimate = withContext(Dispatchers.Default) {
            ContextTokenEstimator.estimate(systemPrompt,
                currentContext.history.take(lastAssistantIndex.coerceAtLeast(0)), currentTools)
        }
        var baselineUsage = if (currentContext.lastInputTokens > 0 && lastAssistantIndex >= 0) {
            (currentContext.history[lastAssistantIndex] as AgentMessage.AssistantMessage).inputTokens
        } else 0
        var overflowRecoveryAttempted = false

        while (!state.isFinished && actionQueue.isNotEmpty()) {
            val action = actionQueue.removeFirst()
            val (newState, effects) = reduce(state, action)
            state = newState

            for (effect in effects) {
                when (effect) {
                    is AgentSideEffect.PersistUser -> {
                        if (currentContext.turn != null) {
                            currentContext.turn.persistence.persistUserContinuation(effect.message)
                        } else {
                            currentContext.sessionId?.let { sessionId ->
                                messagePersistenceUseCase.persist(sessionId, com.aicode.feature.agent.domain.model.MessageRole.USER,
                                    effect.message.content, id = effect.message.id)
                                messagePersistenceUseCase.invalidateHistory(sessionId)
                            }
                        }
                    }
                    is AgentSideEffect.CallLlm -> {
                        val result = llmPipeline.call(
                            state = state,
                            context = currentContext,
                            tools = currentTools,
                            provider = aiProvider,
                            systemPrompt = systemPrompt,
                            modelMetadata = metadata,
                            baselineEstimate = baselineEstimate,
                            baselineUsage = baselineUsage,
                            compactionAttemptFailed = compactionAttemptFailed,
                            overflowRecoveryAttempted = overflowRecoveryAttempted,
                            hook = hook
                        ) { send(it) }
                        state = result.state
                        baselineEstimate = result.baselineEstimate
                        baselineUsage = result.baselineUsage
                        compactionAttemptFailed = result.compactionAttemptFailed
                        overflowRecoveryAttempted = result.overflowRecoveryAttempted
                        hookToolCalls += result.toolCalls
                        actionQueue.addLast(result.nextAction)
                    }
                    is AgentSideEffect.RequestPermission -> {
                        if (hook.sessionId != null) {
                            agentNotificationCenter.peek(hook.sessionId)
                                .lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
                                ?.newMode
                                ?.let { newMode ->
                                    currentContext = modeTransitions.applyExternalModeChange(currentContext, newMode)
                                }
                        }
                        actionQueue.addLast(
                            toolPipeline.authorize(
                                effect.toolCall, currentContext, hook, delegations, currentTools.map { it.name }.toSet()
                            ) { send(it) }
                        )
                    }
                    is AgentSideEffect.CancelToolBatch -> {
                        // 整批取消：已批准未执行的工具补发完成事件（内容为未执行），
                        // 让 ViewModel 清理 runningTool 并 REPLACE 掉「执行中」占位消息。
                        effect.toolCalls.forEach { toolCall ->
                            delegations.remove(toolCall.id)
                            send(
                                AgentEvent.ToolCallFinished(
                                    id = toolCall.id,
                                    toolName = toolCall.name,
                                    result = ToolResult.Error(
                                        "用户拒绝了本轮工具调用，该调用未执行。",
                                        USER_REJECTED_CODE
                                    ).toTransportString(),
                                    isError = true
                                )
                            )
                        }
                    }
                    is AgentSideEffect.ExecuteToolBatch -> {
                        val (updatedContext, batchResults) = toolPipeline.executeBatch(
                            effect.toolCalls, currentContext, delegations, hook
                        ) { send(it) }
                        currentContext = updatedContext
                        actionQueue.addLast(AgentAction.ToolBatchFinished(batchResults))
                    }
                }
            }
        }
        
        state.error?.let {
            hookTerminalError = true
            hookErrorCode = state.errorCode
            send(AgentEvent.Failed(it, state.errorCode))
        }
        hookMode = currentContext.mode.name
        send(AgentEvent.Completed)
        hookCompleted = true
    }.onCompletion { cause ->
        runCatching { runProvider?.close() }
        if (!hookStarted || hook.sessionId == null) return@onCompletion
        val status = when {
            hookCompleted -> if (hookTerminalError) "error" else "success"
            cause is CancellationException -> "cancelled"
            cause != null -> "error"
            hookTerminalError -> "error"
            else -> "success"
        }
        val code = if (status == "error" && hookErrorCode == null) {
            cause?.javaClass?.simpleName
        } else {
            hookErrorCode
        }
        pluginHookDispatcher.dispatch(
            AgentObserveEvent.RunFinished(
                runId = hook.runId,
                sessionId = hook.sessionId,
                mode = hookMode,
                scope = hook.scope,
                agentName = hook.agentName,
                status = status,
                toolCalls = hookToolCalls,
                errorCode = code
            )
        )
    }
    }

    /**
     * 为新建会话生成标题：默认跟随当前聊天模型，配置了标题总结专用模型则用之。
     * 提示词来自 [SystemPromptProvider] 的 `agent/title-generator.md`。
     * 生成失败或取不到标题时返回 null（调用方保留临时标题）。
     */
    override suspend fun generateTitle(sessionId: String, request: String): String? = runCatching {
        val provider = modelResolver.titleProvider(sessionId) ?: modelResolver.effectiveProvider(sessionId)
        val prompt = promptProvider.resolvePrompt(TITLE_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val callStartWall = System.currentTimeMillis()
        val callStartElapsed = SystemClock.elapsedRealtime()
        var callCompleted = false
        var callError: String? = null
        var usage: AIResponse? = null
        val messages = listOf(AgentMessage.UserMessage(content = request))
        val response = try {
            val resp = provider.complete(
                systemPrompt = prompt,
                messages = messages,
                tools = emptyList()
            )
            usage = resp
            callCompleted = true
            resp
        } catch (e: CancellationException) {
            callError = "cancelled"
            throw e
        } catch (e: Exception) {
            callError = e.message ?: e.javaClass.simpleName
            throw e
        } finally {
            val durationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            val status = if (callCompleted) "success" else "error"
            val resolution = ContextTokenEstimator.resolveUsage(
                reported = usage,
                status = status,
                hasOutputContent = !usage?.content.isNullOrEmpty() ||
                    !usage?.reasoning.isNullOrEmpty() ||
                    usage?.toolCalls?.isNotEmpty() == true,
                estimateInput = { ContextTokenEstimator.estimateRequest(prompt, messages, emptyList(), provider.model) },
                estimateOutput = {
                    ContextTokenEstimator.estimateAssistantOutput(
                        usage?.content.orEmpty(),
                        usage?.reasoning.orEmpty(),
                        usage?.toolCalls.orEmpty(),
                        provider.model
                    )
                }
            )
            runCancellationSafeTail {
                runCatching {
                    callRecorder.recordLocally(
                        LlmCallStats(
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            kind = "title",
                            inputTokens = resolution.inputTokens,
                            outputTokens = resolution.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            createdAt = callStartWall,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            tokensEstimated = resolution.estimated
                        ),
                        sessionId
                    )
                }
            }
        }
        response.content.trim().take(TITLE_MAX_CHARS).ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "生成会话标题失败", e)
    }.getOrNull()

    override suspend fun generateCommitMessage(diff: String): String? = runCatching {
        if (diff.isBlank()) return@runCatching null
        val provider = modelResolver.effectiveProvider(sessionId = null)
        val prompt = promptProvider.resolvePrompt(COMMIT_GENERATOR_FILE)
            .replace(LEADING_COMMENT, "")
        val truncatedDiff = diff.take(12000)
        val resp = provider.complete(
            systemPrompt = prompt,
            messages = listOf(AgentMessage.UserMessage(content = "git diff:\n```diff\n$truncatedDiff\n```")),
            tools = emptyList()
        )
        val line = resp.content.lines().firstOrNull { it.isNotBlank() }?.trim()
            ?.removeSurrounding("`")
            ?.removePrefix("\"")
            ?.removeSuffix("\"")
            ?.trim()
        line?.take(100)?.ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "生成提交信息失败", e)
    }.getOrNull()
}
