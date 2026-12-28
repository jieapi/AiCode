package com.aicode.feature.agent.presentation.component

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.command.SlashCommand
import com.aicode.feature.agent.domain.mention.FileMentionState
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatDisplayText
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.model.TodoItem
import com.aicode.feature.agent.domain.model.UserMessageAnchor
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import com.aicode.feature.agent.domain.provider.model.modelMetadataKey
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.session.external.PendingExternalQuestion
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalRequest
import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.boundProviderConfig
import com.aicode.feature.agent.domain.workflow.defaultProviderFallback
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.ChatDisplayViewModel
import com.aicode.feature.agent.presentation.ChatMessagesState
import com.aicode.feature.agent.presentation.KeySwitchState
import com.aicode.feature.agent.presentation.LlmCallEvent
import com.aicode.feature.agent.presentation.QueuedRequest
import com.aicode.feature.agent.presentation.RequestQueueState
import com.aicode.feature.agent.presentation.RetryState
import com.aicode.feature.agent.presentation.RunningToolOutput
import com.aicode.feature.agent.presentation.SessionGoalUi
import com.aicode.feature.agent.presentation.StreamingAssistantMessage
import com.aicode.feature.agent.presentation.SubAgentCardState
import com.aicode.feature.agent.presentation.dashboard.ChatPluginDashboardEffects
import com.aicode.feature.agent.presentation.dashboard.ChatPluginDashboardsViewModel
import com.aicode.feature.agent.presentation.run.RewindContextUsage
import com.aicode.feature.execution.domain.ConnectionState
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import java.io.File
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** 消息未就绪时延迟多久才显示加载提示（ms）：本地读库很快，立即显示反而闪。 */
private const val MESSAGES_LOADING_HINT_DELAY_MS = 220L

/**
 * 回滚冲突提示里最多列出几个文件路径。Toast 空间有限，超出部分折叠成「另有 N 个」，
 * 完整清单仍可从日志查看。
 */
private const val MAX_REWIND_CONFLICT_LINES = 3

/** 会话与消息分页相关的只读快照。 */
internal data class ChatPanelSessionState(
    val sessionId: String?,
    val session: ChatSession?,
    val title: String,
    val messages: ChatMessagesState,
    val messagesReady: Boolean,
    val messagesLoading: Boolean,
    val inputTokens: Int,
    val outputTokens: Int,
    val lastInputTokens: Int,
    val navigationAnchors: List<UserMessageAnchor>,
    val todoItems: List<TodoItem>,
    val mode: AgentMode,
    val goal: SessionGoalUi?,
    val reasoningEffort: ReasoningEffort,
    val fastMode: Boolean,
    val autoExpandReasoning: Boolean,
    val providerModel: Pair<String?, String?>,
    /** 当前会话的模型调用聚合（来自 llm_call_records），供面板上下文使用；未绑定会话时为 null。 */
    val callSummary: CallSummary?
)

/** 运行态（流式、重试、排队、审批、提问等）的只读快照。 */
internal data class ChatPanelRunState(
    val agentState: AgentUIState,
    val isBusy: Boolean,
    /**
     * 运行中工具的实时输出。每个进度事件都会发射，所以不在面板作用域里取值，
     * 由使用它的列表项与悬浮层各自收集，避免整屏每帧重组。
     */
    val runningTool: StateFlow<List<RunningToolOutput>>,
    val preparingTool: String?,
    val isCompacting: Boolean,
    val retryState: RetryState?,
    val requestQueueState: RequestQueueState?,
    val keySwitchState: KeySwitchState?,
    /**
     * 当前流式回复。每个 delta 都会发射，所以不在面板作用域里取值，由渲染它的尾部列表项收集。
     */
    val streamingAssistant: StateFlow<StreamingAssistantMessage?>,
    val pluginThinkingLabel: String?,
    val isCancelling: Boolean,
    val queuedRequests: List<QueuedRequest>,
    val contextUsages: Map<String, AgentEvent.ContextUsage>,
    val rewindContextUsages: Map<String, RewindContextUsage>,
    val pendingPermission: PendingToolPermission?,
    val pendingPermissionSessionTitle: String,
    val pendingQuestion: PendingUserQuestion?,
    val activeExternalSession: ExternalSessionSummary?,
    val activeExternalPendingQuestion: PendingExternalQuestion?,
    val hasPendingUserQuestion: Boolean,
    val pendingPlanApproval: PlanApprovalRequest?,
    val pendingPlanApprovalSessionTitle: String,
    val targetRewindMessageId: String?,
    val rewindConflicts: List<String>,
    val isRewinding: Boolean,
    val pendingScroll: Pair<String, String>?,
    val subAgentCards: Map<String, SubAgentCardState>
)

/** 输入框相关的只读快照。 */
internal data class ChatPanelInputState(
    val text: String,
    val attachments: List<PendingUploadAttachment>,
    val slashCommands: List<SlashCommand>,
    val fileMentionState: FileMentionState,
    val enterToSend: Boolean
)

/** 模型与提供商相关的只读快照。 */
internal data class ChatPanelProviderState(
    val providers: List<AIProviderConfig>,
    val modelMetadata: Map<String, ModelMetadata>,
    val activeProvider: AIProviderConfig?,
    val activeModel: String,
    val activeModelMetadata: ModelMetadata?,
    val providerDashboards: Map<String, ProviderDashboardState>,
    val currentDashboardState: ProviderDashboardState,
    val canUploadFiles: Boolean,
    val canUploadImages: Boolean,
    val dashboardBarVisible: Boolean
)

/** 执行后端与工作区连接相关的只读快照。 */
internal data class ChatPanelConnectionState(
    val activeBackend: ExecutionBackend?,
    val connectionState: ConnectionState?,
    val isRemote: Boolean,
    val isBuiltinRemoteSsh: Boolean,
    val workspace: Workspace?,
    val workspaceInitError: String?,
    val projectRoot: String
)

/** 插件聊天显示投影相关的只读快照。 */
internal data class ChatPanelDisplayState(
    val viewModel: ChatDisplayViewModel,
    val displays: Map<String, ChatDisplayText>,
    val active: Boolean,
    val revision: Long
)

/** 聊天页一次组合内需要的全部状态；由 [rememberChatPanelState] 从各 ViewModel 的 Flow 收口而来。 */
internal class ChatPanelState(
    val session: ChatPanelSessionState,
    val run: ChatPanelRunState,
    val input: ChatPanelInputState,
    val provider: ChatPanelProviderState,
    val connection: ChatPanelConnectionState,
    val display: ChatPanelDisplayState,
    val sessionReady: Boolean,
    val llmCallEvents: SharedFlow<LlmCallEvent>
) {
    /** 组装 Provider 面板脚本使用的上下文；未显式传最近 token 时从最后一条含 token 的助手消息兜底。 */
    fun buildDashboardContext(
        lastInput: Int = 0,
        lastOutput: Int = 0,
        lastCached: Int = 0,
        refreshReason: String = ""
    ): DashboardContext {
        val agentStateStr = when (run.agentState) {
            is AgentUIState.Idle -> "idle"
            is AgentUIState.Loading -> "loading"
            is AgentUIState.Streaming -> "streaming"
            is AgentUIState.Result -> "result"
            is AgentUIState.Error -> "error"
        }
        // 未显式传最近 token（切会话/任务完成/手动刷新等场景）时，从最后一条含 token 的助手消息兜底：
        // 否则面板的「最近输入/输出/缓存」会显示 0。llm 事件触发的刷新仍用事件带的实时值（更及时）。
        val lastTokenMsg = session.messages.messages.asReversed().firstOrNull {
            it.role == MessageRole.ASSISTANT && (it.inputTokens > 0 || it.outputTokens > 0)
        }
        val effLastInput = if (lastInput > 0) lastInput else (lastTokenMsg?.inputTokens ?: 0)
        val effLastOutput = if (lastOutput > 0) lastOutput else (lastTokenMsg?.outputTokens ?: 0)
        val effLastCached = if (lastCached > 0) lastCached else (lastTokenMsg?.cachedInputTokens ?: 0)
        val metadata = provider.activeModelMetadata
        return DashboardContext(
            model = provider.activeModel,
            // 面板脚本在容器内执行，工作区路径必须是容器视角（~/workspace）；宿主真实路径在容器内不存在
            workspacePath = WorkspacePathMapper.CONTAINER_ROOT,
            workspaceName = connection.projectRoot.takeIf { it.isNotBlank() }?.let { File(it).name }.orEmpty(),
            sessionId = session.sessionId.orEmpty(),
            lastInputTokens = effLastInput,
            lastOutputTokens = effLastOutput,
            lastCachedTokens = effLastCached,
            totalInputTokens = session.session?.totalInputTokens ?: 0,
            totalOutputTokens = session.session?.totalOutputTokens ?: 0,
            modelContextTokens = metadata?.contextTokens ?: 0,
            modelMaxInputTokens = metadata?.inputTokens ?: 0,
            modelMaxOutputTokens = metadata?.outputTokens ?: 0,
            modelInputCostUsdPerM = metadata?.inputCostUsdPerM ?: 0.0,
            modelOutputCostUsdPerM = metadata?.outputCostUsdPerM ?: 0.0,
            modelCacheReadCostUsdPerM = metadata?.cacheReadCostUsdPerM ?: 0.0,
            modelSupportsTools = metadata?.supportsTools ?: false,
            modelSupportsVision = metadata?.supportsVision ?: false,
            modelSupportsReasoning = metadata?.supportsReasoning ?: false,
            messageCount = session.messages.messages.size,
            agentState = agentStateStr,
            sessionMode = session.mode.name.lowercase(),
            reasoningEffort = session.reasoningEffort.apiValue,
            totalCachedTokens = session.callSummary?.cachedInputTokens ?: 0,
            callCount = session.callSummary?.calls ?: 0,
            modelDurationMillis = session.callSummary?.totalDurationMillis ?: 0,
            avgTtfbMillis = session.callSummary?.avgTtfbMillis ?: 0.0,
            outputTokensPerSecond = session.callSummary?.outputTokensPerSecond ?: 0.0,
            // 刚切换到本进程还没发过请求的会话时运行态没有估算，用最近一次请求返回的输入 token 近似。
            contextUsedTokens = session.sessionId?.let { run.contextUsages[it]?.inputTokens }?.takeIf { it > 0 } ?: effLastInput,
            contextLimitTokens = session.sessionId?.let { run.contextUsages[it]?.inputBudget }?.takeIf { it > 0 }
                ?: metadata?.let { ModelContextPolicy.effectiveInputBudget(it) } ?: 0,
            userTurnCount = session.messages.messages.count { it.role == MessageRole.USER },
            refreshReason = refreshReason
        )
    }
}

/**
 * 把聊天页需要的各 ViewModel Flow 收口为少量状态对象。
 *
 * 副作用（插件显示投影的会话同步、`/` 命令重扫、消息加载提示、工作区错误与回滚冲突 Toast、面板刷新）
 * 都挂在这里：它们只依赖已收口的状态，放在使用处会让入口 Composable 继续膨胀。
 */
@Composable
internal fun rememberChatPanelState(
    viewModel: AIAgentViewModel,
    settingsViewModel: SettingsViewModel?,
    workspaceViewModel: WorkspaceViewModel?
): ChatPanelState {
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val pendingScroll by viewModel.pendingScrollMessage.collectAsStateWithLifecycle()
    val subAgentCards by viewModel.subAgentCards.collectAsStateWithLifecycle()
    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()
    val currentSession by viewModel.currentSessionState.collectAsStateWithLifecycle()
    val currentSessionMode by viewModel.currentSessionMode.collectAsStateWithLifecycle()
    val currentSessionGoal by viewModel.currentSessionGoal.collectAsStateWithLifecycle()
    val currentSessionReasoningEffort by viewModel.currentSessionReasoningEffort.collectAsStateWithLifecycle()
    val currentSessionFastMode by viewModel.currentSessionFastMode.collectAsStateWithLifecycle()
    val sessionProviderModel by viewModel.currentSessionProviderModel.collectAsStateWithLifecycle()
    val contextUsages by viewModel.contextUsages.collectAsStateWithLifecycle()
    val rewindContextUsages by viewModel.rewindContextUsages.collectAsStateWithLifecycle()
    val runningTool = viewModel.runningTool
    val isCompacting by viewModel.isCompacting.collectAsStateWithLifecycle()
    val retryState by viewModel.retryState.collectAsStateWithLifecycle()
    val requestQueueState by viewModel.requestQueueState.collectAsStateWithLifecycle()
    val keySwitchState by viewModel.keySwitchState.collectAsStateWithLifecycle()
    val streamingAssistant = viewModel.streamingAssistant
    val pluginThinkingLabel by viewModel.pluginThinkingLabel.collectAsStateWithLifecycle()
    val preparingTool by viewModel.preparingTool.collectAsStateWithLifecycle()
    val pendingPermission by viewModel.pendingToolPermission.collectAsStateWithLifecycle()
    val pendingPermissionSessionTitle by viewModel.pendingToolPermissionSessionTitle.collectAsStateWithLifecycle()
    val pendingQuestion by viewModel.pendingUserQuestion.collectAsStateWithLifecycle()
    val activeExternalSession by viewModel.activeExternalSession.collectAsStateWithLifecycle()
    val externalPendingQuestions by viewModel.externalPendingQuestions.collectAsStateWithLifecycle()
    val currentTodoItems by viewModel.currentSessionTodoItems.collectAsStateWithLifecycle()
    val queuedRequests by viewModel.queuedRequests.collectAsStateWithLifecycle()
    val isCancelling by viewModel.isCancelling.collectAsStateWithLifecycle()
    val targetRewindMessageId by viewModel.targetRewindMessageId.collectAsStateWithLifecycle()
    val rewindConflicts by viewModel.rewindConflicts.collectAsStateWithLifecycle()
    val isRewinding by viewModel.isRewinding.collectAsStateWithLifecycle()
    val pendingPlanApproval by viewModel.pendingPlanApproval.collectAsStateWithLifecycle()
    val pendingPlanApprovalSessionTitle by viewModel.pendingPlanApprovalSessionTitle.collectAsStateWithLifecycle()
    val navigationAnchors by viewModel.navigationAnchors.collectAsStateWithLifecycle()
    val slashCommands by viewModel.slashCommands.collectAsStateWithLifecycle()
    val inputText by viewModel.inputDraft.collectAsStateWithLifecycle()
    val pendingAttachments by viewModel.attachmentDraft.collectAsStateWithLifecycle()
    val fileMentionState by viewModel.fileMention.state.collectAsStateWithLifecycle()
    val autoExpandReasoning by viewModel.autoExpandReasoning.collectAsStateWithLifecycle()

    val providers = (settingsViewModel?.providers?.collectAsStateWithLifecycle()?.value ?: emptyList())
        .filter { it.isEnabled }
    val modelMetadata = settingsViewModel?.modelMetadata?.collectAsStateWithLifecycle()?.value.orEmpty()
    val defaultProviderId = settingsViewModel?.defaultModelProviderId?.collectAsStateWithLifecycle()?.value ?: ""
    val defaultModelName = settingsViewModel?.defaultModel?.collectAsStateWithLifecycle()?.value ?: ""
    val providerDashboards by (settingsViewModel?.providerDashboards?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(emptyMap()) })
    val activeBackend = settingsViewModel?.activeBackend?.collectAsStateWithLifecycle()?.value
    val connectionState = settingsViewModel?.connectionState?.collectAsStateWithLifecycle()?.value
    val enterToSend = settingsViewModel?.enterToSend?.collectAsStateWithLifecycle()?.value ?: false

    val currentWorkspace = workspaceViewModel?.current?.collectAsStateWithLifecycle()?.value
    val workspaceInitError = workspaceViewModel?.initError?.collectAsStateWithLifecycle()?.value

    val chatDisplayViewModel: ChatDisplayViewModel = hiltViewModel()
    val chatDisplays by chatDisplayViewModel.displays.collectAsStateWithLifecycle()
    val chatDisplayActive by chatDisplayViewModel.active.collectAsStateWithLifecycle()
    val chatDisplayRevision by chatDisplayViewModel.revision.collectAsStateWithLifecycle()

    val messagesReady = messagesState.loaded && messagesState.sessionId == currentSessionId
    val isBusy = agentState is AgentUIState.Loading || agentState is AgentUIState.Streaming
    val sessionReady = currentSession?.id == currentSessionId && messagesReady

    // 与 workflow.resolveProviderConfig 保持一致：绑定 provider 须启用且已填 apiKey，模型被移出列表时绑定失效。
    val (boundProviderId, boundModel) = sessionProviderModel
    val activeProvider = boundProviderConfig(
        providers.find { it.id == boundProviderId },
        boundModel
    ) ?: defaultProviderFallback(
        providers.find { it.id == defaultProviderId },
        defaultModelName
    )
    val activeModel = activeProvider?.effectiveModel.orEmpty()
    val activeModelMetadata = activeProvider?.let { modelMetadata[modelMetadataKey(it.id, activeModel)] }
    val currentDashboardState = activeProvider?.let { providerDashboards[it.id] } ?: ProviderDashboardState.Idle
    val projectRoot = currentWorkspace?.path ?: ""
    val isRemote = activeBackend?.capabilities?.isRemoteEnvironment == true
    val isBuiltinRemoteSsh = activeBackend?.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID

    val activeExternalPendingQuestion = activeExternalSession?.let { session ->
        externalPendingQuestions.firstOrNull { it.sessionId == session.id }
    }
    val sessionTitle = currentSession?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.chat_default_session_title)

    // 消息未就绪时的加载提示：本地读库通常几十毫秒，立刻显示反而闪一下，等一小会儿还没就绪才提示。
    var showMessagesLoading by remember(currentSessionId) { mutableStateOf(false) }
    LaunchedEffect(currentSessionId, messagesReady) {
        if (messagesReady) {
            showMessagesLoading = false
            return@LaunchedEffect
        }
        kotlinx.coroutines.delay(MESSAGES_LOADING_HINT_DELAY_MS)
        showMessagesLoading = true
    }

    val context = LocalContext.current
    LaunchedEffect(workspaceInitError) {
        if (workspaceInitError != null) {
            Toast.makeText(context, workspaceInitError, Toast.LENGTH_LONG).show()
            workspaceViewModel?.consumeInitError()
        }
    }
    // 回滚代码时若有文件因「快照后被改过」被跳过，必须告知用户——静默跳过等于把数据丢失
    // 换成了无声的失败。展示后立即清空状态，避免重组时重复弹。
    LaunchedEffect(rewindConflicts) {
        val skipped = rewindConflicts
        if (skipped.isEmpty()) return@LaunchedEffect
        val shown = skipped.take(MAX_REWIND_CONFLICT_LINES)
        val more = skipped.size - shown.size
        val listText = shown.joinToString("\n") + if (more > 0) "\n" + context.getString(R.string.rewind_conflicts_more, more) else ""
        val message = if (skipped.size == 1) {
            context.getString(R.string.checkpoint_skipped_single, listText)
        } else {
            context.getString(R.string.checkpoint_skipped_multiple, skipped.size, listText)
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.clearRewindConflicts()
    }

    // 插件聊天显示投影：只在当前本机会话的已完成助手消息上做纯文本投影，不写回消息本身。
    LaunchedEffect(currentSessionId) { chatDisplayViewModel.setSession(currentSessionId) }

    // 自定义面板共用的会话级模型调用聚合：跟随当前会话切换查询，供应商脚本面板与插件面板都从 buildDashboardContext 取。
    val pluginDashboards: ChatPluginDashboardsViewModel = hiltViewModel()
    LaunchedEffect(currentSessionId) { pluginDashboards.bindSession(currentSessionId) }
    val sessionCallSummary by pluginDashboards.sessionSummary.collectAsStateWithLifecycle()
    // 输入 "/" 打开命令菜单时重扫技能，反映磁盘上技能的增删改。
    LaunchedEffect(inputText) {
        if (inputText == "/") viewModel.refreshSlashCommands()
    }

    val state = ChatPanelState(
        session = ChatPanelSessionState(
            sessionId = currentSessionId,
            session = currentSession,
            title = sessionTitle,
            messages = messagesState,
            messagesReady = messagesReady,
            messagesLoading = showMessagesLoading,
            inputTokens = currentSession?.totalInputTokens ?: 0,
            outputTokens = currentSession?.totalOutputTokens ?: 0,
            lastInputTokens = currentSession?.lastInputTokens ?: 0,
            navigationAnchors = navigationAnchors,
            todoItems = currentTodoItems,
            mode = currentSessionMode,
            goal = currentSessionGoal,
            reasoningEffort = currentSessionReasoningEffort,
            fastMode = currentSessionFastMode,
            autoExpandReasoning = autoExpandReasoning,
            providerModel = sessionProviderModel,
            callSummary = sessionCallSummary
        ),
        run = ChatPanelRunState(
            agentState = agentState,
            isBusy = isBusy,
            runningTool = runningTool,
            preparingTool = preparingTool,
            isCompacting = isCompacting,
            retryState = retryState,
            requestQueueState = requestQueueState,
            keySwitchState = keySwitchState,
            streamingAssistant = streamingAssistant,
            pluginThinkingLabel = pluginThinkingLabel,
            isCancelling = isCancelling,
            queuedRequests = queuedRequests,
            contextUsages = contextUsages,
            rewindContextUsages = rewindContextUsages,
            pendingPermission = pendingPermission,
            pendingPermissionSessionTitle = pendingPermissionSessionTitle,
            pendingQuestion = pendingQuestion,
            activeExternalSession = activeExternalSession,
            activeExternalPendingQuestion = activeExternalPendingQuestion,
            hasPendingUserQuestion = pendingQuestion != null || activeExternalPendingQuestion != null,
            pendingPlanApproval = pendingPlanApproval,
            pendingPlanApprovalSessionTitle = pendingPlanApprovalSessionTitle,
            targetRewindMessageId = targetRewindMessageId,
            rewindConflicts = rewindConflicts,
            isRewinding = isRewinding,
            pendingScroll = pendingScroll,
            subAgentCards = subAgentCards
        ),
        input = ChatPanelInputState(
            text = inputText,
            attachments = pendingAttachments,
            slashCommands = slashCommands,
            fileMentionState = fileMentionState,
            enterToSend = enterToSend
        ),
        provider = ChatPanelProviderState(
            providers = providers,
            modelMetadata = modelMetadata,
            activeProvider = activeProvider,
            activeModel = activeModel,
            activeModelMetadata = activeModelMetadata,
            providerDashboards = providerDashboards,
            currentDashboardState = currentDashboardState,
            canUploadFiles = projectRoot.isNotBlank() && activeModelMetadata?.supportsTools == true,
            canUploadImages = projectRoot.isNotBlank(),
            dashboardBarVisible = activeProvider?.dashboardScriptPath?.isNotBlank() == true
        ),
        connection = ChatPanelConnectionState(
            activeBackend = activeBackend,
            connectionState = connectionState,
            isRemote = isRemote,
            isBuiltinRemoteSsh = isBuiltinRemoteSsh,
            workspace = currentWorkspace,
            workspaceInitError = workspaceInitError,
            projectRoot = projectRoot
        ),
        display = ChatPanelDisplayState(
            viewModel = chatDisplayViewModel,
            displays = chatDisplays,
            active = chatDisplayActive,
            revision = chatDisplayRevision
        ),
        sessionReady = sessionReady,
        llmCallEvents = viewModel.llmCallEvents
    )

    ChatDashboardEffects(state = state, viewModel = viewModel, settingsViewModel = settingsViewModel)
    ChatPluginDashboardEffects(state = state, viewModel = pluginDashboards)

    return state
}

/** Provider 面板脚本的刷新时机：会话就绪、每次 LLM 请求返回、一轮任务结束、模型与提供商列表变化。 */
@Composable
private fun ChatDashboardEffects(
    state: ChatPanelState,
    viewModel: AIAgentViewModel,
    settingsViewModel: SettingsViewModel?
) {
    val activeProvider = state.provider.activeProvider
    val sessionReady = state.sessionReady

    // 首次进入、切换提供商、切换脚本路径或切换会话时拉取一次面板。
    // 会话切换时等 currentSession / messages 都落到新会话（sessionReady）再刷新：
    // 否则 buildDashboardContext 读到的是切换瞬间的旧会话快照，面板会显示旧数据或空 token。
    LaunchedEffect(activeProvider?.id, activeProvider?.dashboardScriptPath, state.session.sessionId, sessionReady) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
        if (!sessionReady) return@LaunchedEffect
        settingsViewModel?.refreshProviderDashboard(
            provider,
            context = state.buildDashboardContext(refreshReason = "session"),
            force = true
        )
    }

    // 每次单次 LLM 请求返回时，立即带上最新 Token 与上下文实时刷新面板。
    // 注意：LaunchedEffect(Unit) 只启动一次，collect 闭包会捕获首次组合时的变量快照，
    // 必须用 rememberUpdatedState 取最新值，否则会话累计 Token/消息数等永远停留在旧值。
    val latestState by rememberUpdatedState(state)
    LaunchedEffect(Unit) {
        viewModel.llmCallEvents.collect { callEvent ->
            val current = latestState
            val provider = current.provider.activeProvider ?: return@collect
            if (provider.dashboardScriptPath.isBlank()) return@collect
            settingsViewModel?.refreshProviderDashboard(
                provider,
                context = current.buildDashboardContext(
                    callEvent.inputTokens,
                    callEvent.outputTokens,
                    callEvent.cachedTokens,
                    "llm"
                ),
                force = true
            )
        }
    }

    // AI 一轮任务完成后刷新面板：让脚本拿到最终 agentState（result/idle/error），
    // 否则面板状态会一直停在「生成中」。busy→非busy 每轮只发生一次（Result 后再置 Idle 属
    // 非busy→非busy，不会重复触发），故这里触发的刷新恰好落在最终状态上。
    var lastAgentStateForPanel by remember { mutableStateOf<AgentUIState?>(null) }
    LaunchedEffect(state.run.agentState) {
        val prev = lastAgentStateForPanel
        lastAgentStateForPanel = state.run.agentState
        val wasBusy = prev is AgentUIState.Loading || prev is AgentUIState.Streaming
        val nowDone = state.run.agentState !is AgentUIState.Loading && state.run.agentState !is AgentUIState.Streaming
        if (wasBusy && nowDone) {
            val provider = latestState.provider.activeProvider ?: return@LaunchedEffect
            if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
            settingsViewModel?.refreshProviderDashboard(
                provider,
                context = latestState.buildDashboardContext(0, 0, 0, "done"),
                force = true
            )
        }
    }

    LaunchedEffect(activeProvider?.type, state.provider.activeModel) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (state.provider.activeModel.isNotBlank()) {
            settingsViewModel?.resolveModelMetadata(provider.id, provider.type, listOf(state.provider.activeModel))
        }
    }

    // 主页模型选择面板复用 ModelSelectionSheet，能力 Tag 依赖全量模型元数据；
    // 仅 resolve 当前激活模型会导致未选过的模型无 Tag（设置页进入时已全量加载，主页补齐）。
    // providers 异步加载，首次组合时为空，需等非空后再解析（providers 后续变化也会触发，成本低有缓存）。
    LaunchedEffect(state.provider.providers) {
        if (state.provider.providers.isNotEmpty()) {
            settingsViewModel?.loadAllModelMetadata()
        }
    }
}
