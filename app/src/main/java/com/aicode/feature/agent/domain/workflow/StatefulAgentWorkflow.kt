package com.aicode.feature.agent.domain.workflow

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.aicode.R
import com.aicode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.plugin.runtime.PermissionReviewDecision
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import com.aicode.feature.plugin.runtime.ToolDelegation
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.notification.AgentEventInjector
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.notification.PendingNotification
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.permission.PermissionScope
import com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.model.id
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.ThinkingSignatureInvalidException
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.StreamingAgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.agent.domain.tool.ToolOutputStore
import com.aicode.feature.agent.domain.tool.ToolStreamEvent
import com.aicode.feature.agent.domain.tool.modelToolResultText
import com.aicode.feature.agent.domain.tool.toTransportString
import com.aicode.feature.agent.presentation.AgentAttachment
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.TitleModelSettingsRepository
import com.aicode.feature.settings.domain.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.AnthropicAdapter
import com.aicode.feature.agent.domain.provider.GeminiAdapter
import com.aicode.feature.agent.domain.provider.ProviderInstanceFactory
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.provider.clampedFrom
import com.aicode.feature.agent.domain.provider.reasoningPlanFor
import com.aicode.feature.agent.domain.provider.toReasoningCapability
import com.aicode.feature.agent.domain.provider.wireSummary
import com.aicode.feature.plugin.runtime.PluginProviderIds
import com.aicode.feature.settings.domain.model.ProviderType
import com.aicode.feature.settings.domain.model.ModelContextPolicy
import com.aicode.feature.settings.domain.model.ModelMetadata
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * 阶段三重构 (完全版)：基于不可变状态 (Immutable State) 与 MVI 架构的 Agent 工作流引擎。
 * 通过定义明确的 AgentSessionState, AgentAction 与 AgentSideEffect，
 * 采用 Reducer 来进行状态扭转，将纯函数的业务逻辑与带有副作用的外部环境操作完全解耦。
 */
class StatefulAgentWorkflow @Inject constructor(
    private val toolRegistry: ToolRegistry,
    private val aiProviderRepository: AIProviderRepository,
    private val providerFactory: ProviderInstanceFactory,
    private val promptProvider: SystemPromptProvider,
    private val permissionManager: ToolPermissionManager,
    private val policyEngine: ToolPermissionPolicyEngine,
    private val contextCompactor: ContextCompactor,
    private val planApprovalManager: PlanApprovalManager,
    private val toolOutputStore: ToolOutputStore,
    private val modelMetadataService: ModelMetadataService,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val checkpointManager: CheckpointManager,
    private val llmCallRecordDao: LlmCallRecordDao,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val eventInjector: AgentEventInjector,
    private val fileAccess: FileAccessProvider,
    private val pluginHookDispatcher: PluginHookDispatcher,
    private val pluginObservations: PluginObservationEvents,
    @param:ApplicationContext private val appContext: Context
) : AgentWorkflow {

    private companion object {
        const val TAG = "StatefulAgentWorkflow"
        const val LIVE_TAIL_CHARS = 4_000
        const val PROGRESS_INTERVAL_MS = 250L
        const val USER_REJECTED_CODE = "USER_REJECTED"
        const val PLUGIN_HOOK_DENIED = "PLUGIN_HOOK_DENIED"
        const val PLUGIN_REVIEW_DENIED = "PLUGIN_REVIEW_DENIED"
        const val TITLE_GENERATOR_FILE = "agent/title-generator.md"
        const val TITLE_MAX_CHARS = 50
        const val COMMIT_GENERATOR_FILE = "agent/commit-generator.md"
        /** 模式提醒提示词：复用 prompts 目录文件（用户可自定义覆盖），切换时随消息注入而非进 system。 */
        const val MODE_REMINDER_PLAN_FILE = "agent/plan-mode.md"
        const val MODE_REMINDER_AUTO_FILE = "agent/auto-mode.md"
        val LEADING_COMMENT = Regex("(?s)^\\s*<!--.*?-->\\s*")
        /** 模型直出图片落盘目录（与 GenerateImageTool 保持一致）。 */
        const val GENERATED_IMAGE_DIR = "~/.aicode/generated-images"
        const val MAX_GENERATED_IMAGE_BYTES = 20L * 1024 * 1024
    }

    /**
     * 每会话「上次已注入模式提醒的模式」。模式提醒只在变化时注入，避免每轮把同一段文本
     * 重复拼到最新用户消息上——那样下一轮重建历史时该位置（Anthropic 缓存断点）内容不一致，
     * 会白白丢掉一段前缀缓存。进程内缓存，重启后首轮再注入一次（无害）。
     */
    private val lastInjectedMode = java.util.concurrent.ConcurrentHashMap<String, AgentMode>()

    /** 不可变状态树 */
    data class AgentSessionState(
        val messages: List<AgentMessage> = emptyList(),
        val iterations: Int = 0,
        val isFinished: Boolean = false,
        val error: String? = null,
        /** 错误类型码（如服务端 stop_reason），供 UI 换成本地化文案；null 表示直接展示 [error]。 */
        val errorCode: String? = null,
        /** 本批模型返回的 toolCalls（原始顺序，用于最后按序组装 tool 响应） */
        val batchToolCalls: List<ToolCall> = emptyList(),
        /** 待请求权限的 toolCall（逐个弹窗收集） */
        val pendingPermissionCalls: List<ToolCall> = emptyList(),
        /** 已批准、待并行执行的 toolCall */
        val approvedToolCalls: List<ToolCall> = emptyList(),
        /** 被策略/系统拒绝（非用户拒绝）的 tool 结果，key = toolCall.id */
        val rejectedToolResults: Map<String, ToolBatchResult> = emptyMap()
    )

    /** 改变状态的动作 (Action) */
    sealed interface AgentAction {
        data class InitRequest(val initialMessages: List<AgentMessage>) : AgentAction
        data class LlmResponse(val response: AIResponse, val messageId: String) : AgentAction
        data class LlmError(val error: String, val reasonCode: String? = null) : AgentAction
        data class PermissionEvaluated(
            val toolCall: ToolCall,
            val approved: Boolean,
            val argsPreview: String,
            val denyReason: String = "用户拒绝执行该工具",
            val errorCode: String = "USER_REJECTED"
        ) : AgentAction
        data class ToolBatchFinished(
            val results: List<ToolBatchResult>
        ) : AgentAction
    }

    private data class PermissionCheckResult(
        val approved: Boolean,
        val denyReason: String = "用户拒绝执行该工具",
        val errorCode: String = "USER_REJECTED"
    )

    private data class ToolRunResult(
        val raw: String,
        val isError: Boolean,
        /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
        val attachments: List<AgentAttachment> = emptyList(),
        val images: List<AgentImage> = emptyList()
    )

    private data class LlmCallResult(
        val state: AgentSessionState,
        val baselineEstimate: Int,
        val baselineUsage: Int,
        val compactionAttemptFailed: Boolean,
        val overflowRecoveryAttempted: Boolean,
        val toolCalls: Int,
        val nextAction: AgentAction
    )

    /** 批量工具执行结果：携带 toolCall 元信息，供最后按原始顺序组装 ToolResultMessage。 */
    data class ToolBatchResult(
        val id: String,
        val toolName: String,
        val result: String,
        val isError: Boolean,
        /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
        val attachments: List<AgentAttachment> = emptyList(),
        val images: List<AgentImage> = emptyList()
    )

    /** 需要在外部环境中执行的副作用 (SideEffect) */
    sealed interface AgentSideEffect {
        object CallLlm : AgentSideEffect
        data class PersistUser(val message: AgentMessage.UserMessage) : AgentSideEffect
        data class RequestPermission(val toolCall: ToolCall) : AgentSideEffect
        /** 批量并行执行已批准的工具；传入空列表表示本批无工具可执行，直接进入收尾。 */
        data class ExecuteToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
        /** 整批取消（用户拒绝批次中某个调用）：补发已启动工具的完成事件，清理 UI「执行中」状态。 */
        data class CancelToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
    }

    private suspend fun getEffectiveProvider(sessionId: String?): AIProvider {
        val config = resolveProviderConfig(sessionId)
            ?: throw IllegalStateException("尚未配置 AI 供应商，请到设置中添加并选择一个")
        if (!config.hasUsableApiKey) throw IllegalStateException("「${config.name}」未填写 API Key")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        return createStandaloneProvider(config, sessionId)
    }

    private suspend fun getEffectiveProvider(context: AgentContext): AIProvider =
        createStandaloneProvider(resolveProviderConfig(context), context.sessionId)

    private suspend fun resolveProviderConfig(context: AgentContext): AIProviderConfig {
        val turn = context.turn
        val config = if (turn?.providerId.isNullOrBlank()) {
            resolveProviderConfig(context.sessionId)
        } else {
            val selected = findProviderConfig(turn.providerId!!)
            selected?.takeIf { it.isEnabled && it.hasUsableApiKey }
                ?.copy(selectedModel = turn.model?.takeIf { it.isNotBlank() } ?: selected.effectiveModel)
        } ?: throw IllegalStateException("尚未配置 AI 供应商，请到设置中添加并选择一个")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        return config
    }

    override suspend fun estimateContextUsage(context: AgentContext, tools: List<AgentTool>): ContextUsageEstimate {
        val config = resolveProviderConfig(context)
        val metadata = modelMetadataService.resolve(config.id, config.type, config.effectiveModel)
        val systemPrompt = runInterruptible(Dispatchers.IO) { promptProvider.build(context) }
        val tokens = withContext(Dispatchers.Default) { ContextTokenEstimator.estimate(systemPrompt, context.history, tools) }
        val usage = AgentEvent.ContextUsage(tokens, ModelContextPolicy.effectiveInputBudget(metadata), estimated = true)
        return ContextUsageEstimate(config.id, config.effectiveModel, usage)
    }

    /**
     * 解析当前生效的 provider 配置：优先用 session 绑定的 providerId/model，回退全局 active provider。
     * session 绑定的 provider 不存在或已禁用时回退全局，保证老会话与异常数据不中断。
     */
    private suspend fun resolveProviderConfig(sessionId: String?): AIProviderConfig? {
        if (sessionId != null) {
            val session = sessionUseCase.getSessionById(sessionId)
            val boundProviderId = session?.providerId
            val boundModel = session?.model
            if (!boundProviderId.isNullOrBlank()) {
                val config = findProviderConfig(boundProviderId)
                if (config == null && PluginProviderIds.isPluginId(boundProviderId)) {
                    throw IllegalStateException("插件提供商已被删除，或提供它的插件已停用/卸载，请重新选择模型")
                }
                if (config != null && config.isEnabled && config.hasUsableApiKey) {
                    // 绑定的模型可能已被移出该 provider 的模型列表，此时绑定失效、继续往下回退默认模型
                    if (boundModel.isNullOrBlank()) return config
                    if (boundModel in config.models) return config.copy(selectedModel = boundModel)
                }
            }
        }
        // 回退：新会话默认模型（主页空会话中选择后记忆）；未设置则返回 null，由调用方报错引导。
        val defaultProviderId = defaultModelSettingsRepository.getDefaultProviderId()
        val defaultModel = defaultModelSettingsRepository.getDefaultModel()
        if (defaultProviderId.isNotBlank() && defaultModel.isNotBlank()) {
            val config = findProviderConfig(defaultProviderId)
            if (config == null && PluginProviderIds.isPluginId(defaultProviderId)) {
                throw IllegalStateException("默认插件提供商已被删除，或提供它的插件已停用/卸载，请重新选择模型")
            }
            if (config != null && config.isEnabled && config.hasUsableApiKey && defaultModel in config.models) {
                return config.copy(selectedModel = defaultModel)
            }
        }
        return null
    }

    override suspend fun compactSession(sessionId: String, onEvent: suspend (AgentEvent) -> Unit): Boolean {
        val config = resolveProviderConfig(sessionId)
            ?: throw IllegalStateException("尚未配置 AI 供应商，请到设置中添加并选择一个")
        if (!config.hasUsableApiKey) throw IllegalStateException("「${config.name}」未填写 API Key")
        if (config.effectiveModel.isBlank()) throw IllegalStateException("「${config.name}」未选择模型")
        val provider = createStandaloneProvider(config, sessionId)
        val history = messagePersistenceUseCase.buildHistory(sessionId, "__manual_compress__")
        if (history.size <= 2) return false
        val compactionProvider = resolveCompactionFallbackProvider(sessionId) ?: provider
        // 摘要仍用专用压缩模型（尊重用户选择），但保留最近消息的窗口预算按主聊天模型算，
        // 与自动压缩一致——否则小窗口的压缩模型会让手动压缩保留的最近上下文偏少。
        val result = contextCompactor.compactIfNeeded(history, compactionProvider, sessionId, force = true, windowProvider = provider, onEvent = onEvent)
        return result.compacted
    }

    /** 插件提供商注册后就是普通提供商记录，直接查仓库即可。 */
    private suspend fun findProviderConfig(id: String): AIProviderConfig? =
        aiProviderRepository.getProviderById(id)

    /**
     * 根据 [config] 创建一个全新的、独立的 [AIProvider] 实例。
     * [scopeId] 用于 Key 粘性与 AI 日志：主会话传会话 id，压缩等旁路请求沿用调用方作用域。
     */
    private suspend fun createStandaloneProvider(config: AIProviderConfig, scopeId: String?): AIProvider =
        providerFactory.create(config, scopeId)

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
        val hookSessionId = context.sessionId
        var hookRunId = ""
        var hookStarted = false
        var hookCompleted = false
        var hookTerminalError = false
        var runProvider: AIProvider? = null
        var hookErrorCode: String? = null
        var hookToolCalls = 0
        var hookMode = context.mode.name
        val hookScope = if (context.agentDefinition != null) "subagent" else "main"
        val hookAgentName = context.agentDefinition?.name

        return channelFlow {
            val delegations = mutableMapOf<String, ToolDelegation>()
            if (hookSessionId != null) {
                hookRunId = UUID.randomUUID().toString()
                hookStarted = true
                pluginHookDispatcher.dispatchRunStarted(
                    sessionId = hookSessionId,
                    runId = hookRunId,
                    mode = hookMode,
                    scope = hookScope,
                    agentName = hookAgentName
                )
            }
        var currentContext = context
        var state = AgentSessionState()
        var currentTools = tools
        val actionQueue = ArrayDeque<AgentAction>()
        // 模式提醒仅在模式变化时随最新用户消息注入一次（不进 system，避免切换时 system 前缀变化打断缓存）。
        val modeReminder = takeModeReminderIfChanged(currentContext.sessionId, currentContext.mode)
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
        val aiProvider = getEffectiveProvider(currentContext)
        runProvider = aiProvider
        FileLogger.memoryCheckpoint(
            TAG,
            "provider.ready",
            elapsedMs = (System.nanoTime() - providerStartedNs) / 1_000_000,
            details = "operation=$providerStartedNs"
        )
        // 压缩失败后本轮（本次用户请求内）不再重复尝试压缩，避免每次 LLM 调用都白试一次。
        var compactionAttemptFailed = false
        val metadata = modelMetadataService.resolve(aiProvider.providerId, when (aiProvider) {
            is AnthropicAdapter -> ProviderType.ANTHROPIC
            is GeminiAdapter -> ProviderType.GEMINI
            else -> ProviderType.OPENAI
        }, aiProvider.model)
        // 思考能力随模型走：每次请求刷新，切模型后档位集合立即变化（resolver 用它判断能否关闭与降级目标）。
        aiProvider.reasoningCapability = metadata.toReasoningCapability()
        val lastAssistantIndex = currentContext.history.indexOfLast { it is AgentMessage.AssistantMessage && it.inputTokens > 0 }
        var baselineEstimate = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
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
                                messagePersistenceUseCase.persist(sessionId, com.aicode.feature.agent.presentation.MessageRole.USER,
                                    effect.message.content, id = effect.message.id)
                                messagePersistenceUseCase.invalidateHistory(sessionId)
                            }
                        }
                    }
                    is AgentSideEffect.CallLlm -> {
                        val result = executeLlmCall(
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
                            hookSessionId = hookSessionId,
                            hookRunId = hookRunId,
                            hookScope = hookScope,
                            hookAgentName = hookAgentName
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
                        if (hookSessionId != null) {
                            agentNotificationCenter.peek(hookSessionId)
                                .lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
                                ?.newMode
                                ?.let { newMode ->
                                    currentContext = applyExternalModeChange(currentContext, newMode)
                                }
                        }
                        val tool = toolRegistry.getTool(effect.toolCall.name)
                        var toolCall = effect.toolCall
                        val hookDecision = if (tool != null && hookSessionId != null) {
                            pluginHookDispatcher.beforeToolCall(
                                sessionId = hookSessionId,
                                runId = hookRunId,
                                callId = toolCall.id,
                                toolName = toolCall.name,
                                mode = currentContext.mode.name,
                                scope = hookScope,
                                agentName = hookAgentName,
                                arguments = JsonObject(toolCall.arguments)
                            )
                        } else {
                            null
                        }
                        if (hookDecision != null) {
                            toolCall = toolCall.copy(
                                arguments = hookDecision.arguments ?: JsonObject(toolCall.arguments)
                            )
                        }
                        val argsPreview = JsonObject(toolCall.arguments).toString().take(500)
                        // 参数可能已被插件改写：必须按最终参数重新走完整权限判断，原批准不沿用。
                        val checkResult = if (hookDecision?.denied == true) {
                            PermissionCheckResult(
                                approved = false,
                                denyReason = hookDecision.denyReason ?: "插件阻止了该工具调用",
                                errorCode = PLUGIN_HOOK_DENIED
                            )
                        } else {
                            requestPermissionIfNeeded(
                                tool = tool,
                                callId = toolCall.id,
                                arguments = toolCall.arguments,
                                argsPreview = argsPreview,
                                mode = currentContext.permissionMode,
                                sessionId = currentContext.sessionId,
                                runId = hookRunId,
                                scope = hookScope,
                                agentName = hookAgentName,
                                excludedPluginId = hookDecision?.delegation?.hook?.pluginId
                            )
                        }

                        delegations.remove(toolCall.id)
                        if (checkResult.approved) {
                            hookDecision?.delegation?.let { delegations[toolCall.id] = it }
                        }
                        if (!checkResult.approved) {
                            val rawResult = ToolResult.Error(checkResult.denyReason, checkResult.errorCode).toTransportString()
                            send(AgentEvent.ToolCallFinished(toolCall.id, toolCall.name, rawResult, true, argsPreview))
                        } else {
                            send(AgentEvent.ToolCallStarted(toolCall.id, toolCall.name, argsPreview))
                        }
                        actionQueue.addLast(AgentAction.PermissionEvaluated(toolCall, checkResult.approved, argsPreview, checkResult.denyReason, checkResult.errorCode))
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
                        val (updatedContext, batchResults) = executeToolBatch(
                            toolCalls = effect.toolCalls,
                            context = currentContext,
                            delegations = delegations,
                            hookSessionId = hookSessionId,
                            hookRunId = hookRunId,
                            hookScope = hookScope,
                            hookAgentName = hookAgentName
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
        if (!hookStarted || hookSessionId == null) return@onCompletion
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
        pluginHookDispatcher.dispatchRunFinished(
            sessionId = hookSessionId,
            runId = hookRunId,
            mode = hookMode,
            scope = hookScope,
            agentName = hookAgentName,
            status = status,
            toolCalls = hookToolCalls,
            errorCode = code
        )
    }
    }

    private suspend fun executeLlmCall(
        state: AgentSessionState,
        context: AgentContext,
        tools: List<AgentTool>,
        provider: AIProvider,
        systemPrompt: String,
        modelMetadata: ModelMetadata,
        baselineEstimate: Int,
        baselineUsage: Int,
        compactionAttemptFailed: Boolean,
        overflowRecoveryAttempted: Boolean,
        hookSessionId: String?,
        hookRunId: String,
        hookScope: String,
        hookAgentName: String?,
        sendEvent: suspend (AgentEvent) -> Unit
    ): LlmCallResult {
        val compactionProvider = resolveCompactionFallbackProvider(context.sessionId) ?: provider
        val roomSessionId = when (val turn = context.turn) {
            null -> context.sessionId
            else -> (turn.sessionRef as? SessionRef.Room)?.opaqueId
        }
        var currentState = state
        var currentBaselineEstimate = baselineEstimate
        var currentBaselineUsage = baselineUsage
        var didCompactionAttemptFail = compactionAttemptFailed
        var didAttemptOverflowRecovery = overflowRecoveryAttempted
        var compactedMessages = currentState.messages

        if (!didCompactionAttemptFail) {
            val estimate = kotlinx.coroutines.withContext(Dispatchers.Default) {
                ContextTokenEstimator.estimate(systemPrompt, currentState.messages, tools)
            }
            val predictedInput = ContextTokenEstimator.calibrated(
                estimate,
                currentBaselineEstimate,
                currentBaselineUsage
            )
            val compaction = contextCompactor.compactIfNeeded(
                currentState.messages,
                compactionProvider,
                roomSessionId,
                windowProvider = provider,
                systemPrompt = systemPrompt,
                tools = tools,
                currentInputTokens = predictedInput,
                persistence = context.turn?.persistence,
                onEvent = { event ->
                    if (event is AgentEvent.CompactionFailed) didCompactionAttemptFail = true
                    sendEvent(event)
                }
            )
            compactedMessages = compaction.messages
            if (compaction.compacted) {
                currentState = currentState.copy(messages = compaction.messages)
                currentBaselineUsage = 0
                currentBaselineEstimate = 0
                pluginHookDispatcher.dispatchCompaction(
                    sessionId = hookSessionId,
                    runId = hookRunId,
                    mode = context.mode.name,
                    scope = hookScope,
                    agentName = hookAgentName,
                    estimatedInputTokens = predictedInput
                )
            }
        }

        val requestEstimate = kotlinx.coroutines.withContext(Dispatchers.Default) {
            ContextTokenEstimator.estimate(systemPrompt, compactedMessages, tools)
        }
        val predictedInput = ContextTokenEstimator.calibrated(
            requestEstimate,
            currentBaselineEstimate,
            currentBaselineUsage
        )
        val inputBudget = ModelContextPolicy.effectiveInputBudget(modelMetadata)
        sendEvent(AgentEvent.ContextUsage(predictedInput, inputBudget, true))
        if (predictedInput >= inputBudget) {
            return LlmCallResult(
                currentState,
                currentBaselineEstimate,
                currentBaselineUsage,
                didCompactionAttemptFail,
                didAttemptOverflowRecovery,
                0,
                AgentAction.LlmError("", "input_budget_exceeded")
            )
        }

        val requestId = UUID.randomUUID().toString()
        pluginHookDispatcher.dispatchRequestStarted(
            sessionId = hookSessionId,
            runId = hookRunId,
            requestId = requestId,
            mode = context.mode.name,
            scope = hookScope,
            agentName = hookAgentName,
            messageCount = compactedMessages.size,
            toolCount = tools.size,
            estimatedInputTokens = predictedInput
        )
        // 没有可信会话上下文时不创建请求身份，HTTP hook 中相关字段保持 null。
        val httpContext = hookSessionId?.let { sessionId ->
            AgentHttpRequestContext(
                runId = hookRunId,
                sessionId = sessionId,
                scope = hookScope,
                agentName = hookAgentName,
                mode = context.mode.name,
                requestId = requestId
            )
        }

        val callStartElapsed = SystemClock.elapsedRealtime()
        val callStartWall = System.currentTimeMillis()
        var callError: String? = null
        var callCompleted = false
        var hookToolCalls = 0
        var callDurationMillis: Int? = null
        val responseMessageId = UUID.randomUUID().toString()
        val stream = StreamAccumulator(callStartElapsed, responseMessageId, emit = sendEvent)
        var nextAction: AgentAction? = null
        var messageUsageForEvent: ContextTokenEstimator.TokenUsageResolution? = null
        var messageUsageStatus: String? = null

        try {
            val supportsVision = activeModelSupportsVision(context)
            val messagesToSend = sanitizeImagesForModel(compactedMessages, supportsVision)
            val modelOutputLimit = provider.maxOutputTokens
            if (provider is AnthropicAdapter) {
                // 部分 Messages 端点会在生成前校验输入与 max_tokens 的总和。
                val contextWindow = modelMetadata.contextTokens.takeIf { it > 0 } ?: ModelContextPolicy.DEFAULT_CONTEXT_TOKENS
                val outputLimit = modelOutputLimit?.takeIf { it > 0 } ?: ModelContextPolicy.outputReserveTokens(modelMetadata)
                provider.maxOutputTokens = outputLimit.coerceAtMost(contextWindow - predictedInput)
            }
            try {
                provider.completeStream(
                    systemPrompt = systemPrompt,
                    messages = messagesToSend,
                    tools = tools,
                    reasoningEffort = context.reasoningEffort,
                    fastMode = context.fastMode,
                    httpContext = httpContext
                ).collect { stream.onChunk(it) }
            } finally {
                if (provider is AnthropicAdapter) provider.maxOutputTokens = modelOutputLimit
            }
            callDurationMillis = stream.durationElapsed?.toInt()
                ?: (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            stream.flush()
            val aiResponse = stream.finalResponse ?: AIResponse(content = stream.text.toString())
            hookToolCalls = aiResponse.toolCalls.size
            val (persistedImages, attachments) = if (aiResponse.images.isNotEmpty()) {
                persistModelImages(aiResponse.images)
            } else {
                emptyList<AgentImage>() to emptyList()
            }
            callCompleted = true

            if (aiResponse.stopReason == "model_context_window_exceeded" && !didAttemptOverflowRecovery) {
                didAttemptOverflowRecovery = true
                val recovery = contextCompactor.compactIfNeeded(
                    currentState.messages,
                    compactionProvider,
                    roomSessionId,
                    force = true,
                    windowProvider = provider,
                    systemPrompt = systemPrompt,
                    tools = tools,
                    currentInputTokens = predictedInput,
                    onEvent = sendEvent,
                    persistence = context.turn?.persistence
                )
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    nextAction = AgentAction.InitRequest(recovery.messages)
                }
            }

            if (nextAction == null) {
                val messageUsage = resolveUsageForMessage(
                    reported = aiResponse,
                    status = "success",
                    content = aiResponse.content,
                    reasoning = stream.reasoning.toString(),
                    toolCalls = aiResponse.toolCalls,
                    systemPrompt = systemPrompt,
                    messages = compactedMessages,
                    tools = tools,
                    provider = provider
                )
                messageUsageForEvent = messageUsage
                messageUsageStatus = "success"
                currentBaselineEstimate = requestEstimate
                currentBaselineUsage = aiResponse.inputTokens
                sendEvent(
                    AgentEvent.ContextUsage(
                        if (currentBaselineUsage > 0) currentBaselineUsage else messageUsage.inputTokens,
                        inputBudget,
                        currentBaselineUsage <= 0
                    )
                )
                val responseWithReasoning = if (stream.reasoning.isNotEmpty()) {
                    aiResponse.copy(reasoning = stream.reasoning.toString())
                } else {
                    aiResponse
                }

                if (aiResponse.content.isNotBlank() || aiResponse.toolCalls.isNotEmpty() || attachments.isNotEmpty()) {
                    val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
                    sendEvent(
                        AgentEvent.AssistantText(
                            aiResponse.content,
                            aiResponse.toolCalls,
                            stream.reasoning.toString(),
                            aiResponse.signature ?: "",
                            messageUsage.inputTokens,
                            messageUsage.outputTokens,
                            aiResponse.cachedInputTokens,
                            aiResponse.thinkingBlocksJson ?: "",
                            attachments = attachments,
                            messageId = responseMessageId,
                            persisted = persisted,
                            ttfbMillis = stream.ttfbElapsed?.toInt(),
                            generationWindowMillis = stream.generationWindowMillis(callDurationMillis)
                        )
                    )
                    persisted.await()
                }
                nextAction = AgentAction.LlmResponse(
                    if (persistedImages.isNotEmpty()) responseWithReasoning.copy(images = persistedImages)
                    else responseWithReasoning,
                    messageId = responseMessageId
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            callDurationMillis = (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
            // 签名校验失败：按官方恢复步骤清掉报错位置及其后的 thinking 快照、落库，再重发一次。
            if (error is ThinkingSignatureInvalidException && stream.text.isEmpty() && stream.reasoning.isEmpty()) {
                val (stripped, changedIds) = stripThinkingSnapshots(currentState.messages, error.fromMessageId)
                if (changedIds.isNotEmpty()) {
                    currentState = currentState.copy(messages = stripped)
                    context.sessionId?.let { sessionId ->
                        runCatching { messagePersistenceUseCase.clearThinkingSnapshots(sessionId, changedIds) }
                    }
                    callError = error.message
                    nextAction = AgentAction.InitRequest(stripped)
                }
            }
            if (!didAttemptOverflowRecovery && stream.text.isEmpty() && stream.reasoning.isEmpty() && isContextOverflow(error)) {
                didAttemptOverflowRecovery = true
                val recovery = contextCompactor.compactIfNeeded(
                    currentState.messages,
                    compactionProvider,
                    roomSessionId,
                    force = true,
                    windowProvider = provider,
                    systemPrompt = systemPrompt,
                    tools = tools,
                    currentInputTokens = predictedInput,
                    onEvent = sendEvent,
                    persistence = context.turn?.persistence
                )
                if (recovery.compacted) {
                    currentState = currentState.copy(messages = recovery.messages)
                    currentBaselineUsage = 0
                    currentBaselineEstimate = 0
                    callError = error.message
                    nextAction = AgentAction.InitRequest(recovery.messages)
                }
            }
            if (nextAction == null) {
                val partial = stream.text.toString()
                val reasoning = stream.reasoning.toString()
                if (partial.isNotEmpty() || reasoning.isNotBlank()) {
                    val messageUsage = resolveUsageForMessage(
                        reported = stream.finalResponse,
                        status = "error",
                        content = partial,
                        reasoning = reasoning,
                        toolCalls = emptyList(),
                        systemPrompt = systemPrompt,
                        messages = compactedMessages,
                        tools = tools,
                        provider = provider
                    )
                    messageUsageForEvent = messageUsage
                    messageUsageStatus = "error"
                    sendEvent(AgentEvent.AssistantText(
                        partial,
                        emptyList(),
                        reasoning,
                        inputTokens = messageUsage.inputTokens,
                        outputTokens = messageUsage.outputTokens,
                        messageId = responseMessageId
                    ))
                }
                nextAction = AgentAction.LlmError("LLM 调用失败: ${error.message}")
                callError = error.message ?: error.javaClass.simpleName
            }
        } finally {
            recordRequestFinished(
                stream = stream,
                context = context,
                provider = provider,
                callStartElapsed = callStartElapsed,
                callStartWall = callStartWall,
                callDurationMillis = callDurationMillis,
                callCompleted = callCompleted,
                callError = callError,
                messageUsageForEvent = messageUsageForEvent,
                messageUsageStatus = messageUsageStatus,
                requestId = requestId,
                hookSessionId = hookSessionId,
                hookRunId = hookRunId,
                hookScope = hookScope,
                hookAgentName = hookAgentName,
                systemPrompt = systemPrompt,
                messages = compactedMessages,
                tools = tools
            )
        }

        return LlmCallResult(
            currentState,
            currentBaselineEstimate,
            currentBaselineUsage,
            didCompactionAttemptFail,
            didAttemptOverflowRecovery,
            hookToolCalls,
            checkNotNull(nextAction)
        )
    }

    private fun resolveUsageForMessage(
        reported: AIResponse?,
        status: String,
        content: String,
        reasoning: String,
        toolCalls: List<ToolCall>,
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        provider: AIProvider
    ): ContextTokenEstimator.TokenUsageResolution = ContextTokenEstimator.resolveUsage(
        reported = reported,
        status = status,
        hasOutputContent = content.isNotEmpty() || reasoning.isNotEmpty() || toolCalls.isNotEmpty(),
        estimateInput = {
            ContextTokenEstimator.estimateRequest(systemPrompt, messages, tools, provider.model)
        },
        estimateOutput = {
            ContextTokenEstimator.estimateAssistantOutput(content, reasoning, toolCalls, provider.model)
        }
    )

    private suspend fun recordRequestFinished(
        stream: StreamAccumulator,
        context: AgentContext,
        provider: AIProvider,
        callStartElapsed: Long,
        callStartWall: Long,
        callDurationMillis: Int?,
        callCompleted: Boolean,
        callError: String?,
        messageUsageForEvent: ContextTokenEstimator.TokenUsageResolution?,
        messageUsageStatus: String?,
        requestId: String,
        hookSessionId: String?,
        hookRunId: String,
        hookScope: String,
        hookAgentName: String?,
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>
    ) {
        val durationMillis = callDurationMillis ?: (SystemClock.elapsedRealtime() - callStartElapsed).toInt()
        val usage = stream.finalResponse
        val outputContent = usage?.content?.takeIf { it.isNotEmpty() } ?: stream.text.toString()
        val outputReasoning = usage?.reasoning?.takeIf { it.isNotEmpty() } ?: stream.reasoning.toString()
        val outputToolCalls = usage?.toolCalls.orEmpty()
        val status = when {
            callCompleted -> "success"
            callError != null -> "error"
            else -> "cancelled"
        }
        val resolvedUsage = messageUsageForEvent?.takeIf { messageUsageStatus == status }
            ?: resolveUsageForMessage(
                reported = usage,
                status = status,
                content = outputContent,
                reasoning = outputReasoning,
                toolCalls = outputToolCalls,
                systemPrompt = systemPrompt,
                messages = messages,
                tools = tools,
                provider = provider
            )
        pluginHookDispatcher.dispatchRequestFinished(
            sessionId = hookSessionId,
            runId = hookRunId,
            requestId = requestId,
            mode = context.mode.name,
            scope = hookScope,
            agentName = hookAgentName,
            status = status,
            inputTokens = usage?.inputTokens ?: 0,
            outputTokens = usage?.outputTokens ?: 0,
            toolCalls = usage?.toolCalls?.size ?: 0,
            durationMs = durationMillis,
            stopReason = usage?.stopReason,
            errorCode = callError
        )
        withContext(NonCancellable) {
            runCatching {
                val reasoningPlan = reasoningPlanFor(provider, context.reasoningEffort)
                if (context.turn != null) {
                    context.turn.persistence.recordLlmCall(
                        LlmCallStats(
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            kind = "chat",
                            inputTokens = resolvedUsage.inputTokens,
                            outputTokens = resolvedUsage.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            createdAt = callStartWall,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            reasoningEffort = context.reasoningEffort,
                            reasoningWire = reasoningPlan.wireSummary(),
                            reasoningClampedFrom = reasoningPlan.clampedFrom(context.reasoningEffort),
                            ttfbMillis = stream.ttfbElapsed?.toInt(),
                            retryCount = stream.retryAttempts,
                            tokensEstimated = resolvedUsage.estimated
                        )
                    )
                } else {
                    llmCallRecordDao.insert(
                        LlmCallRecordEntity(
                            sessionId = context.sessionId,
                            providerId = provider.providerId.ifBlank { null },
                            model = provider.model,
                            reasoningEffort = context.reasoningEffort,
                            reasoningWire = reasoningPlan.wireSummary(),
                            reasoningClampedFrom = reasoningPlan.clampedFrom(context.reasoningEffort),
                            kind = "chat",
                            inputTokens = resolvedUsage.inputTokens,
                            outputTokens = resolvedUsage.outputTokens,
                            cachedInputTokens = usage?.cachedInputTokens ?: 0,
                            cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                            ttfbMillis = stream.ttfbElapsed?.toInt(),
                            durationMillis = durationMillis,
                            status = status,
                            errorMessage = callError,
                            stopReason = usage?.stopReason,
                            retryCount = stream.retryAttempts,
                            tokensEstimated = resolvedUsage.estimated,
                            createdAt = callStartWall
                        )
                    )
                }
            }
        }
    }

    // Keep batch orchestration outside channelFlow so its suspend state machine stays bounded.
    private suspend fun executeToolBatch(
        toolCalls: List<ToolCall>,
        context: AgentContext,
        delegations: MutableMap<String, ToolDelegation>,
        hookSessionId: String?,
        hookRunId: String,
        hookScope: String,
        hookAgentName: String?,
        sendEvent: suspend (AgentEvent) -> Unit
    ): Pair<AgentContext, List<ToolBatchResult>> {
        var currentContext = context
        val toolStartedAt = ConcurrentHashMap<String, Long>()
        toolCalls.forEach { toolCall ->
            if (toolCall.id !in delegations && (toolCall.name == "editFile" || toolCall.name == "writeFile")) {
                (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull?.let { path ->
                    currentContext.sessionId?.let { sessionId ->
                        if (currentContext.turn == null || currentContext.turn.sessionRef is SessionRef.Room) {
                            checkpointManager.beforeFileModified(sessionId, path)
                        }
                    }
                }
            }
        }

        val runResults = if (toolCalls.isEmpty()) {
            emptyList()
        } else {
            coroutineScope {
                val pathLocks = ConcurrentHashMap<String, Mutex>()
                toolCalls.map { toolCall ->
                    async {
                        toolStartedAt[toolCall.id] = SystemClock.elapsedRealtime()
                        pluginHookDispatcher.dispatchToolStarted(
                            sessionId = hookSessionId,
                            runId = hookRunId,
                            callId = toolCall.id,
                            toolName = toolCall.name,
                            mode = currentContext.mode.name,
                            scope = hookScope,
                            agentName = hookAgentName
                        )
                        val run: suspend () -> ToolRunResult = {
                            val delegation = delegations[toolCall.id]
                            val tool = toolRegistry.getTool(toolCall.name)
                            if (delegation != null) {
                                runToolDelegate(delegation, hookRunId, toolCall, sendEvent)
                            } else if (tool is StreamingAgentTool) {
                                runToolStream(tool, toolCall, currentContext, sendEvent)
                            } else {
                                runToolSync(tool, toolCall, currentContext)
                            }
                        }
                        // Same-path calls must remain serial; calls for different paths can still run concurrently.
                        val path = (toolCall.arguments["path"] as? JsonPrimitive)?.contentOrNull
                        if (path.isNullOrBlank()) run()
                        else pathLocks.computeIfAbsent(path) { Mutex() }.withLock { run() }
                    }
                }.awaitAll()
            }
        }

        val batchResults = mutableListOf<ToolBatchResult>()
        toolCalls.forEachIndexed { index, toolCall ->
            delegations.remove(toolCall.id)
            val runResult = runResults.getOrNull(index)
                ?: ToolRunResult(ToolResult.Error("工具未执行", "TOOL_NOT_EXECUTED").toTransportString(), true)
            var rawResult = runResult.raw
            var isError = runResult.isError
            val (newContext, updated) = checkAndUpdateMode(toolCall, isError, currentContext)
            if (updated) {
                val previousMode = currentContext.mode
                val workspaceRef = pluginObservations.captureWorkspaceRef()
                val reason = (toolCall.arguments["reason"] as? JsonPrimitive)?.content?.trim()
                    ?: toolCall.arguments["reason"]?.toString()?.replace("\"", "")?.trim()
                    ?: ""
                sendEvent(AgentEvent.ModeChanged(newContext.mode, reason))

                if (currentContext.mode == AgentMode.PLAN && newContext.mode != AgentMode.PLAN) {
                    val choice = planApprovalManager.awaitApproval(reason, currentContext.sessionId)
                    if (choice == PlanApprovalChoice.APPROVE) {
                        currentContext = newContext
                        rawResult = appendPlanModeNotice(rawResult, buildModeSwitchNotice(newContext.mode))
                    } else {
                        currentContext = currentContext.withMode(AgentMode.PLAN)
                        rawResult = ToolResult.Error(
                            appContext.getString(R.string.plan_mode_refinement_requested),
                            "MODE_SWITCH_REJECTED"
                        ).toTransportString()
                        isError = true
                    }
                } else {
                    currentContext = newContext
                    rawResult = appendPlanModeNotice(rawResult, buildModeSwitchNotice(newContext.mode))
                }
                if (!isError && hookSessionId != null) {
                    pluginObservations.modeChanged(
                        hookSessionId, previousMode.name, currentContext.mode.name, source = "agent", workspaceRef = workspaceRef
                    )
                }
            }
            if (!isError && hookSessionId != null) {
                val transform = pluginHookDispatcher.afterToolCall(
                    sessionId = hookSessionId,
                    runId = hookRunId,
                    callId = toolCall.id,
                    toolName = toolCall.name,
                    mode = currentContext.mode.name,
                    scope = hookScope,
                    agentName = hookAgentName,
                    data = { toolResultSuccessData(rawResult) }
                )
                transform.data?.let { rawResult = replaceToolResultData(rawResult, it) }
            }
            batchResults.add(ToolBatchResult(toolCall.id, toolCall.name, rawResult, isError, runResult.attachments, runResult.images))
        }

        batchResults.forEach { result ->
            val startedAt = toolStartedAt.remove(result.id)
            val duration = startedAt?.let { (SystemClock.elapsedRealtime() - it).toInt() } ?: 0
            pluginHookDispatcher.dispatchToolFinished(
                sessionId = hookSessionId,
                runId = hookRunId,
                callId = result.id,
                toolName = result.toolName,
                mode = currentContext.mode.name,
                scope = hookScope,
                agentName = hookAgentName,
                status = if (result.isError) "error" else "success",
                durationMs = duration
            )
        }

        val notifySessionId = currentContext.sessionId
        val notifications = if (notifySessionId != null && batchResults.isNotEmpty()) {
            agentNotificationCenter.peek(notifySessionId)
        } else {
            emptyList()
        }
        if (notifications.isNotEmpty()) {
            val modeChange = notifications.lastOrNull { it.kind == AgentNotificationKind.MODE_CHANGE }
            val newMode = modeChange?.newMode
            if (newMode != null) {
                currentContext = applyExternalModeChange(currentContext, newMode)
            }
            val last = batchResults.last()
            val outgoingNotifications = if (newMode != null) {
                notifications.map { item ->
                    if (item === modeChange) {
                        item.copy(detail = listOfNotNull(
                            item.detail?.takeIf { it.isNotBlank() },
                            buildExternalModeSwitchNotice(newMode).trim()
                        ).joinToString("\n\n"))
                    } else item
                }
            } else notifications
            batchResults[batchResults.lastIndex] = last.copy(
                result = eventInjector.inject(last.result, outgoingNotifications)
            )
        }

        batchResults.forEach { result ->
            val persisted = kotlinx.coroutines.CompletableDeferred<Unit>()
            sendEvent(
                AgentEvent.ToolCallFinished(
                    result.id,
                    result.toolName,
                    result.result,
                    result.isError,
                    attachments = result.attachments,
                    persisted = persisted
                )
            )
            persisted.await()
        }
        if (notifySessionId != null && notifications.isNotEmpty()) {
            agentNotificationCenter.ack(notifySessionId, notifications.map { it.seq })
        }
        return currentContext to batchResults
    }

    /**
     * 流式响应累计器：把 [AIProvider.completeStream] 的增量按时间窗口节流后推送，并保留最终响应与调用统计。
     *
     * 独立成类是为了不让 [executeEvents] 的协程状态机为每个增量都插入挂起点——那个 `channelFlow` 主体
     * 是本工程最大的协程方法，规模过大会被 ART 长期交给解释器执行。
     *
     * 节流：上游每个 chunk 都携带完整累积文本，逐条推送会让 ViewModel 端每秒重建几十次状态、
     * UI 端反复重启打字机协程。按时间窗口合并，窗口内只保留最新累积文本，到窗口边界才发送，
     * 把下游事件频率压到 ~16/s；打字机渲染本身有 100ms 节流，少发中间态无感知。
     */
    internal class StreamAccumulator(
        private val callStartElapsed: Long,
        private val responseMessageId: String,
        private val materialize: (StringBuilder) -> String = { it.toString() },
        private val emit: suspend (AgentEvent) -> Unit
    ) {
        private companion object {
            const val DELTA_THROTTLE_MS = 60L
        }

        /** 累积正文（节流推送与最终落库都用它）。 */
        val text = StringBuilder()

        /** 累积思考内容。 */
        val reasoning = StringBuilder()

        var finalResponse: AIResponse? = null
        var ttfbElapsed: Long? = null
        var durationElapsed: Long? = null
        private var requestStartElapsed = callStartElapsed
        var retryAttempts = 0

        private var textDirty = false
        private var reasoningDirty = false
        private var lastTextSentAt = 0L
        private var lastReasoningSentAt = 0L

        suspend fun onChunk(chunk: AIStreamChunk) {
            when (chunk) {
                is AIStreamChunk.RequestQueued -> emit(AgentEvent.RequestQueued(chunk.requestsAhead))
                AIStreamChunk.RequestStarted -> {
                    requestStartElapsed = SystemClock.elapsedRealtime()
                    emit(AgentEvent.RequestStarted)
                }
                is AIStreamChunk.TextDelta -> {
                    markTtfb()
                    text.append(chunk.text)
                    textDirty = true
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTextSentAt >= DELTA_THROTTLE_MS) {
                        flushText()
                        lastTextSentAt = now
                    }
                }
                is AIStreamChunk.ReasoningDelta -> {
                    // 思考内容也算首字（推理模型先吐思考再吐正文）
                    markTtfb()
                    reasoning.append(chunk.text)
                    reasoningDirty = true
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastReasoningSentAt >= DELTA_THROTTLE_MS) {
                        flushReasoning()
                        lastReasoningSentAt = now
                    }
                }
                is AIStreamChunk.Retrying -> {
                    retryAttempts = maxOf(retryAttempts, chunk.attempt)
                    reset()
                    emit(AgentEvent.Retrying(chunk.attempt, chunk.maxRetries, chunk.error))
                }
                is AIStreamChunk.KeySwitched -> {
                    reset()
                    emit(AgentEvent.KeySwitched(chunk.newIndex, chunk.total))
                }
                is AIStreamChunk.Final -> {
                    // 纯工具调用轮没有文本/思考增量，Final 是首个内容事件，兜底记为 TTFB
                    markTtfb()
                    durationElapsed = SystemClock.elapsedRealtime() - requestStartElapsed
                    finalResponse = chunk.response
                }
                is AIStreamChunk.ToolCallDeclared -> {
                    // 工具名先于参数到达：立刻告诉 UI「模型准备调什么」，
                    // 免得长参数流式期间一直停在「正在思考」。
                    markTtfb()
                    emit(AgentEvent.ToolCallPreparing(chunk.name))
                }
            }
        }

        /** 补发窗口内压着的最后一段文本（流结束时调用）。 */
        suspend fun flush() {
            flushText()
            flushReasoning()
        }

        fun generationWindowMillis(totalDurationMillis: Int?): Int? {
            val ttfb = ttfbElapsed ?: return null
            val duration = totalDurationMillis ?: return null
            return (duration - ttfb.toInt()).takeIf { it > 0 }
        }

        private fun markTtfb() {
            if (ttfbElapsed == null) {
                ttfbElapsed = SystemClock.elapsedRealtime() - requestStartElapsed
            }
        }

        /** 重试/换 Key 后重放：丢弃已推送内容，避免新旧文本拼接。 */
        private fun reset() {
            text.setLength(0)
            reasoning.setLength(0)
            textDirty = false
            reasoningDirty = false
            ttfbElapsed = null
            durationElapsed = null
            lastTextSentAt = 0L
            lastReasoningSentAt = 0L
        }

        private suspend fun flushText() {
            if (!textDirty) return
            textDirty = false
            emit(AgentEvent.AssistantDelta(materialize(text), responseMessageId))
        }

        private suspend fun flushReasoning() {
            if (!reasoningDirty) return
            reasoningDirty = false
            emit(AgentEvent.ReasoningDelta(materialize(reasoning), responseMessageId))
        }
    }

    private fun isContextOverflow(error: Throwable): Boolean {
        if (error is StreamApiException && error.code == "context_window_exceeded") return true
        val text = error.message.orEmpty().lowercase()
        return listOf("context_length_exceeded", "context_window_exceeded", "maximum context length",
            "prompt is too long", "input token limit").any { it in text }
    }

    /**
     * 清掉 [fromMessageId] 及其后所有 assistant 消息的 thinking 快照。
     * 定位失败时清理全部（官方允许的变体）；thinking 文本本身保留，只去掉回传用的签名与快照。
     */
    private fun stripThinkingSnapshots(
        messages: List<AgentMessage>,
        fromMessageId: String?
    ): Pair<List<AgentMessage>, List<String>> {
        val start = fromMessageId
            ?.let { id -> messages.indexOfFirst { it.id == id } }
            ?.takeIf { it >= 0 }
            ?: 0
        val changedIds = mutableListOf<String>()
        val stripped = messages.mapIndexed { index, message ->
            if (
                index >= start &&
                message is AgentMessage.AssistantMessage &&
                (message.signature.isNotEmpty() || message.thinkingBlocksJson.isNotEmpty())
            ) {
                changedIds.add(message.id)
                message.copy(signature = "", thinkingBlocksJson = "")
            } else {
                message
            }
        }
        return stripped to changedIds
    }

    private suspend fun runToolSync(tool: AgentTool?, toolCall: ToolCall, context: AgentContext): ToolRunResult {
        val name = toolCall.name
        if (tool == null) {
            return ToolRunResult(ToolResult.Error("工具 $name 不存在", "TOOL_NOT_FOUND").toTransportString(), true)
        }
        return try {
            // 工具实现在此被调用；工作流本身在主线程收集，故统一切到 IO——避免远程模式下工具里的
            // 同步文件/网络 IO 阻塞主线程。依赖主线程的工具（浏览器）在自身实现内已切回 Main。
            withContext(Dispatchers.IO) {
                val result = tool.executeWithContext(toolCall.arguments, context)
                val attachments = if (name == "sendFile" || name == "generateImage") extractAttachments(result) else emptyList()
                val images = if (result is ToolResult.Success) result.images else emptyList()
                val transportResult = if (attachments.isNotEmpty()) stripAttachments(result) else result
                val processed = toolOutputStore.process(name, toolCall.id, transportResult)
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, attachments, images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("工具执行失败: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    private suspend fun runToolDelegate(
        delegation: ToolDelegation,
        runId: String,
        toolCall: ToolCall,
        onEvent: suspend (AgentEvent) -> Unit
    ): ToolRunResult = withContext(Dispatchers.IO) {
        val live = StringBuilder()
        var lastEmitMs = 0L
        val result = pluginHookDispatcher.executeDelegatedTool(
            delegation, runId, toolCall.id, toolCall.name, JsonObject(toolCall.arguments)
        ) { chunk ->
            live.append(chunk).append('\n')
            if (live.length > LIVE_TAIL_CHARS) live.delete(0, live.length - LIVE_TAIL_CHARS)
            val now = System.currentTimeMillis()
            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                lastEmitMs = now
                onEvent(AgentEvent.ToolCallProgress(toolCall.id, toolCall.name, live.toString()))
            }
        }
        val processed = toolOutputStore.process(toolCall.name, toolCall.id, result)
        ToolRunResult(processed.toTransportString(), processed is ToolResult.Error)
    }

    private suspend fun activeModelSupportsVision(context: AgentContext): Boolean {
        val turn = context.turn
        val config = if (turn?.providerId.isNullOrBlank()) {
            resolveProviderConfig(context.sessionId)
        } else {
            findProviderConfig(turn.providerId!!)?.copy(
                selectedModel = turn.model?.takeIf { it.isNotBlank() } ?: turn.model.orEmpty()
            )
        } ?: return false
        val metadata = modelMetadataService.resolve(config.id, config.type, config.effectiveModel)
        return metadata.supportsVision
    }

    /**
     * 发送前按模型视觉能力处理消息中的图片：
     * - 支持 vision：原样返回。
     * - 不支持：剥离所有图片（仅影响本次发送，不动持久化数据），历史/输入中的图片不会原样发给
     *   非多模态模型导致请求失败；切回多模态模型后图片上下文仍可正常使用。
     */
    private fun sanitizeImagesForModel(
        messages: List<AgentMessage>,
        supportsVision: Boolean
    ): List<AgentMessage> {
        if (supportsVision) return messages
        return messages.map { msg ->
            when (msg) {
                is AgentMessage.UserMessage ->
                    if (msg.images.isEmpty()) msg
                    else msg.copy(images = emptyList(), content = msg.content.ifBlank { "（图片已省略：当前模型不支持图片输入）" })
                is AgentMessage.ToolResultMessage ->
                    if (msg.images.isEmpty()) msg else msg.copy(images = emptyList())
                is AgentMessage.AssistantMessage -> msg
            }
        }
    }

    /**
     * 压缩轮专用 provider 解析。若用户配置了压缩专用模型且 provider 存在、已启用、有 apiKey，
     * 则返回全新的独立 AIProvider 实例；否则返回 null（沿用当前聊天模型）。
     */
    private suspend fun resolveCompactionFallbackProvider(sessionId: String? = null): AIProvider? {
        val providerId = compactionModelSettingsRepository.getCompactionProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = compactionModelSettingsRepository.getCompactionModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return createStandaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /**
     * 标题生成专用 provider 解析。若用户配置了标题总结专用模型且 provider 存在、已启用、有 apiKey，
     * 则返回全新的独立 AIProvider 实例；否则返回 null（沿用当前聊天模型）。
     */
    private suspend fun resolveTitleFallbackProvider(sessionId: String?): AIProvider? {
        val providerId = titleModelSettingsRepository.getTitleProviderId().trim()
        if (providerId.isEmpty()) return null
        val model = titleModelSettingsRepository.getTitleModel().trim()
        if (model.isEmpty()) return null
        val config = aiProviderRepository.getProviderById(providerId) ?: return null
        if (!config.isEnabled || !config.hasUsableApiKey) return null
        return createStandaloneProvider(config.copy(selectedModel = model), sessionId)
    }

    /**
     * 为新建会话生成标题：默认跟随当前聊天模型，配置了标题总结专用模型则用之。
     * 提示词来自 [SystemPromptProvider] 的 `agent/title-generator.md`。
     * 生成失败或取不到标题时返回 null（调用方保留临时标题）。
     */
    override suspend fun generateTitle(sessionId: String, request: String): String? = runCatching {
        val provider = resolveTitleFallbackProvider(sessionId) ?: getEffectiveProvider(sessionId)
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
            runCatching {
                llmCallRecordDao.insert(
                    LlmCallRecordEntity(
                        sessionId = sessionId,
                        providerId = provider.providerId.ifBlank { null },
                        model = provider.model,
                        kind = "title",
                        inputTokens = resolution.inputTokens,
                        outputTokens = resolution.outputTokens,
                        cachedInputTokens = usage?.cachedInputTokens ?: 0,
                        cacheCreationTokens = usage?.cacheCreationTokens ?: 0,
                        ttfbMillis = null,
                        durationMillis = durationMillis,
                        status = status,
                        errorMessage = callError,
                        stopReason = usage?.stopReason,
                        tokensEstimated = resolution.estimated,
                        createdAt = callStartWall
                    )
                )
            }
        }
        response.content.trim().take(TITLE_MAX_CHARS).ifBlank { null }
    }.onFailure { e ->
        FileLogger.w(TAG, "生成会话标题失败", e)
    }.getOrNull()

    override suspend fun generateCommitMessage(diff: String): String? = runCatching {
        if (diff.isBlank()) return@runCatching null
        val provider = getEffectiveProvider(sessionId = null)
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

    private suspend fun runToolStream(
        tool: StreamingAgentTool, 
        toolCall: ToolCall,
        context: AgentContext,
        onEvent: suspend (AgentEvent) -> Unit
    ): ToolRunResult {
        return try {
            // 同 runToolSync：流式工具也可能在主线程收集上下文里被驱动，统一切 IO。
            withContext(Dispatchers.IO) {
                val live = StringBuilder()
                var lastEmitMs = 0L
                var finalResult: ToolResult? = null
                tool.executeStream(toolCall.arguments, context).collect { ev ->
                    when (ev) {
                        is ToolStreamEvent.Progress -> {
                            live.append(ev.chunk).append('\n')
                            if (live.length > LIVE_TAIL_CHARS) {
                                live.delete(0, live.length - LIVE_TAIL_CHARS)
                            }
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs >= PROGRESS_INTERVAL_MS) {
                                lastEmitMs = now
                                onEvent(AgentEvent.ToolCallProgress(toolCall.id, toolCall.name, live.toString()))
                            }
                        }
                        is ToolStreamEvent.Completed -> finalResult = ev.result
                    }
                }
                val result = finalResult ?: ToolResult.Error("流式工具未返回结果", "MISSING_STREAM_RESULT")
                val processed = toolOutputStore.process(toolCall.name, toolCall.id, result)
                val images = if (result is ToolResult.Success) result.images else emptyList()
                ToolRunResult(processed.toTransportString(), processed is ToolResult.Error, images = images)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolRunResult(ToolResult.Error("工具执行失败: ${e.message}", "TOOL_EXECUTION_FAILED").toTransportString(), true)
        }
    }

    /**
     * 把模型直出的图片（base64）落盘到 `~/.aicode/generated-images/`，返回带容器路径的 images
     * 与一一对应的 UI 附件（附件只带路径不含 base64，落库不撑爆数据库行）。
     */
    private suspend fun persistModelImages(images: List<AgentImage>): Pair<List<AgentImage>, List<AgentAttachment>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val persisted = mutableListOf<AgentImage>()
            val attachments = mutableListOf<AgentAttachment>()
            images.forEach { image ->
                runCatching {
                    val estimatedBytes = image.base64Data.length.toLong() * 3 / 4
                    if (estimatedBytes > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val bytes = Base64.decode(image.base64Data, Base64.DEFAULT)
                    if (bytes.isEmpty() || bytes.size > MAX_GENERATED_IMAGE_BYTES) return@runCatching
                    val unique = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
                    val targetPath = "$GENERATED_IMAGE_DIR/gen_$unique.${extForMime(image.mimeType)}"
                    fileAccess.writeBytes(targetPath, bytes, overwrite = false)
                    val displayPath = fileAccess.toDisplayPath(targetPath)
                    val localFile = fileAccess.copyToLocal(targetPath)
                    persisted.add(image.copy(path = displayPath))
                    attachments.add(
                        AgentAttachment(
                            fileName = targetPath.substringAfterLast('/'),
                            containerPath = displayPath,
                            localPath = localFile.absolutePath,
                            mimeType = image.mimeType,
                            sizeBytes = bytes.size.toLong(),
                            isImage = true
                        )
                    )
                }
            }
            persisted to attachments
        }

    private fun extForMime(mime: String): String = when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/webp" -> "webp"
        else -> "png"
    }

    private fun applyExternalModeChange(context: AgentContext, newMode: AgentMode): AgentContext {
        val previousMode = context.mode
        return if (newMode == AgentMode.PLAN) {
            context.withMode(
                mode = AgentMode.PLAN,
                modeBeforePlan = if (previousMode != AgentMode.PLAN) previousMode else context.modeBeforePlan
            )
        } else {
            context.withMode(mode = newMode, modeBeforePlan = null)
        }
    }

    private fun checkAndUpdateMode(toolCall: ToolCall, isError: Boolean, currentContext: AgentContext): Pair<AgentContext, Boolean> {
        if (toolCall.name == "planMode" && !isError) {
            val action = (toolCall.arguments["action"] as? JsonPrimitive)?.content?.trim()?.lowercase()
                ?: toolCall.arguments["action"]?.toString()?.replace("\"", "")?.trim()?.lowercase()
            when (action) {
                // 进入 PLAN 时记住当前模式；退出时恢复到它（AUTO→PLAN 的规划往返结束后回到 AUTO 而非 BUILD）。
                "enter" -> if (currentContext.mode != AgentMode.PLAN) {
                    return currentContext.withMode(
                        mode = AgentMode.PLAN,
                        modeBeforePlan = currentContext.mode
                    ) to true
                }
                "exit" -> if (currentContext.mode == AgentMode.PLAN) {
                    return currentContext.withMode(
                        mode = currentContext.modeBeforePlan ?: AgentMode.BUILD,
                        modeBeforePlan = null
                    ) to true
                }
            }
        }
        return currentContext to false
    }

    /**
     * 当前模式提醒：随最新用户消息注入（借鉴 opencode SessionReminders 的思路）。
     * 模式提示词不进 system——一旦切换就要重建 system、打断前缀缓存；
     * 改为消息级提醒：每次用户请求拼在最新用户消息末尾，位置在消息流尾部，前缀保持稳定。
     */
    private fun buildModeReminder(mode: AgentMode): String? = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "【模式提醒】$it" }
        AgentMode.AUTO -> promptProvider.resolvePrompt(MODE_REMINDER_AUTO_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
            .let { "【模式提醒】$it" }
        AgentMode.BUILD -> null
    }

    /**
     * 取本次应注入的模式提醒：仅当模式与上次注入时不同（含首次）才返回文本并记录，否则为 null。
     */
    private fun takeModeReminderIfChanged(sessionId: String?, mode: AgentMode): String? {
        if (sessionId == null) return buildModeReminder(mode)
        if (lastInjectedMode[sessionId] == mode) return null
        lastInjectedMode[sessionId] = mode
        return buildModeReminder(mode)
    }

    /** 工具调用成功后写入 planMode 结果 data 的模式状态通知（当轮即可见）。 */
    private fun buildModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "【模式切换】" + appContext.getString(R.string.plan_mode_approved_build)
        AgentMode.AUTO -> "【模式切换】" + appContext.getString(R.string.plan_mode_approved_auto)
    }

    /** 界面手动切换时写入模式通知 detail 的提示，区分计划审批与用户直接切换。 */
    private fun buildExternalModeSwitchNotice(mode: AgentMode): String = when (mode) {
        AgentMode.PLAN -> promptProvider.resolvePrompt(MODE_REMINDER_PLAN_FILE)
            .replace(LEADING_COMMENT, "")
            .trim()
        AgentMode.BUILD -> "【模式切换】" + appContext.getString(R.string.plan_mode_external_build)
        AgentMode.AUTO -> "【模式切换】" + appContext.getString(R.string.plan_mode_external_auto)
    }

    /**
     * 从 sendFile 工具结果的 `files` 数组提取文件卡片元数据（含宿主本地路径，供 UI 打开文件用）。
     * 任一文件缺关键字段则整体返回空（与 sendFile 的原子语义一致）。
     */
    private fun extractAttachments(result: ToolResult): List<AgentAttachment> {
        val data = (result as? ToolResult.Success)?.data as? JsonObject ?: return emptyList()
        val files = data["files"] as? JsonArray ?: return emptyList()
        val attachments = files.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val path = obj["path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val localPath = obj["local_path"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: path.substringAfterLast('/')
            val mimeType = obj["mime_type"]?.jsonPrimitive?.contentOrNull ?: "application/octet-stream"
            AgentAttachment(
                fileName = name,
                containerPath = path,
                localPath = localPath,
                mimeType = mimeType,
                sizeBytes = obj["size_bytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                isImage = obj["is_image"]?.jsonPrimitive?.booleanOrNull ?: mimeType.startsWith("image/")
            )
        }
        return if (attachments.size == files.size) attachments else emptyList()
    }

    /** 从回传给模型的 sendFile 结果中剥离宿主本地路径（模型只应看到容器路径）。 */
    private fun toolResultSuccessData(raw: String): JsonElement? {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        if ((obj["status"] as? JsonPrimitive)?.contentOrNull != "success") return null
        return obj["data"]
    }

    private fun replaceToolResultData(raw: String, data: JsonElement): String {
        val obj = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return raw
        return JsonObject(obj.toMutableMap().apply { this["data"] = data }).toString()
    }

    private fun stripAttachments(result: ToolResult): ToolResult {
        val success = result as? ToolResult.Success ?: return result
        val data = success.data as? JsonObject ?: return result
        val strippedFiles = (data["files"] as? JsonArray)?.map { elem ->
            val obj = elem as? JsonObject ?: return@map elem
            JsonObject(obj.toMutableMap().apply { remove("local_path") })
        } ?: return result
        val strippedData = data.toMutableMap().apply {
            this["files"] = JsonArray(strippedFiles)
            this["files_attached"] = JsonPrimitive(true)
        }
        return ToolResult.Success(JsonObject(strippedData))
    }

    private suspend fun requestPermissionIfNeeded(
        tool: AgentTool?,
        callId: String,
        arguments: Map<String, JsonElement>,
        argsPreview: String,
        mode: AgentMode,
        sessionId: String?,
        runId: String,
        scope: String,
        agentName: String?,
        excludedPluginId: String? = null
    ): PermissionCheckResult {
        if (tool == null) {
            return PermissionCheckResult(true)
        }

        // planMode 退出 PLAN 时，后续会有计划审查面板兜底用户决策，
        // 此处权限弹窗冗余，直接放行；进入 PLAN 的方向无后续审查面板，仍走权限弹窗。
        if (tool.name == "planMode" && mode == AgentMode.PLAN) {
            val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            if (action == "exit") {
                return PermissionCheckResult(true)
            }
        }

        val eval = policyEngine.evaluate(tool, tool.name, arguments, mode)
        if (eval.verdict == ToolPermissionPolicyEngine.Verdict.DENY) {
            val reason = eval.denyReason ?: "该工具被项目安全规则策略禁止执行"
            val code = if (mode == AgentMode.PLAN) "PLAN_MODE_REJECTED" else "SYSTEM_DENIED"
            return PermissionCheckResult(false, reason, code)
        }

        if (tool.permissionPolicy == ToolPermissionPolicy.AUTO_APPROVE) {
            return PermissionCheckResult(true)
        }

        return when (eval.verdict) {
            ToolPermissionPolicyEngine.Verdict.ALLOW -> PermissionCheckResult(true)
            ToolPermissionPolicyEngine.Verdict.DENY -> PermissionCheckResult(false)
            ToolPermissionPolicyEngine.Verdict.ASK -> {
                // 模式切换仍由本人确认；高危 ASK（Shizuku、elevate、配置修改、
                // 删除子代理、危险 rm）同样进入代审核链。
                if (tool.name != "planMode") {
                    val review = pluginHookDispatcher.reviewPermission(
                        runId = runId,
                        sessionId = sessionId,
                        mode = mode.name,
                        scope = scope,
                        agentName = agentName,
                        callId = callId,
                        toolName = tool.name,
                        arguments = JsonObject(arguments),
                        excludedPluginId = excludedPluginId
                    )
                    when (review.decision) {
                        PermissionReviewDecision.ALLOW -> return PermissionCheckResult(true)
                        PermissionReviewDecision.DENY -> return PermissionCheckResult(
                            approved = false,
                            denyReason = review.reason ?: "插件代审核拒绝了该工具调用",
                            errorCode = PLUGIN_REVIEW_DENIED
                        )
                        PermissionReviewDecision.PASS -> Unit
                    }
                }
                val base = tool.buildPermissionRequest(callId, arguments, argsPreview)
                val request = base.copy(
                    title = eval.askTitle ?: base.title,
                    rememberablePatterns = eval.rememberablePatterns,
                    rememberDisabledReason = eval.rememberDisabledReason,
                    sessionId = sessionId.orEmpty()
                )
                when (permissionManager.awaitApproval(request)) {
                    PermissionChoice.REJECT -> PermissionCheckResult(false, "用户拒绝执行该工具", "USER_REJECTED")
                    PermissionChoice.ONCE -> PermissionCheckResult(true)
                    PermissionChoice.ALWAYS -> {
                        if (eval.rememberablePatterns.isNotEmpty()) {
                            policyEngine.remember(tool.name, eval.rememberablePatterns, PermissionScope.PROJECT)
                        }
                        PermissionCheckResult(true)
                    }
                }
            }
        }
    }
}

internal fun appendPlanModeNotice(rawToolResult: String, notice: String): String {
    val result = Json.parseToJsonElement(rawToolResult).jsonObject
    val data = result.getValue("data").jsonPrimitive.content
    return JsonObject(result + ("data" to JsonPrimitive("$data\n\n${notice.trim()}"))).toString()
}
