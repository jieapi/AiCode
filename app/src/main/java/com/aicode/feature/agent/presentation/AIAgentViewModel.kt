package com.aicode.feature.agent.presentation

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.command.SlashCommand
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.mention.FileMentionRepository
import com.aicode.feature.agent.domain.preferences.AppLanguageSettings
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.model.TodoItem
import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.session.AgentChatRequest
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.ExternalSessionObservation
import com.aicode.feature.agent.domain.session.external.ExternalSessionGroup
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.session.external.ExternalSessionPort
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatch
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.WorkflowDescriptor
import com.aicode.feature.agent.presentation.approval.ApprovalCoordinator
import com.aicode.feature.agent.presentation.browse.FileBrowseController
import com.aicode.feature.agent.presentation.component.ChatExpansionState
import com.aicode.feature.agent.presentation.component.PendingUploadAttachment
import com.aicode.feature.agent.presentation.component.RewindOption
import com.aicode.feature.agent.presentation.external.ExternalSessionController
import com.aicode.feature.agent.presentation.history.ChatHistoryCoordinator
import com.aicode.feature.agent.presentation.input.ChatDraftStore
import com.aicode.feature.agent.presentation.input.MentionController
import com.aicode.feature.agent.presentation.run.AgentRunManager
import com.aicode.feature.agent.presentation.session.SessionCoordinator
import com.aicode.feature.execution.domain.ContainerSettings
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.execution.domain.ContainerInitState
import com.aicode.feature.execution.domain.ContainerOsDetector
import com.aicode.feature.execution.domain.LinuxContainerEngine
import com.aicode.feature.terminal.domain.RemoteTerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionManager
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.workspace.watch.FileChangeHub
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.core.workspace.model.WorkspaceRef
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.io.OutputStream
import javax.inject.Inject

enum class EnqueueAgentRequestResult {
    Accepted,
    ExternalSessionBusy,
    AttachmentsUnsupported
}

/** 在插件注册的工作区里新建会话时，插件侧的处理结果。 */
sealed interface ExternalSessionCreateOutcome {
    data class Created(val session: ExternalSessionSummary) : ExternalSessionCreateOutcome
    data object NotHandled : ExternalSessionCreateOutcome
    data class Failed(val error: Throwable) : ExternalSessionCreateOutcome
}

/**
 * 聊天页 ViewModel：Compose 调用面的统一入口，持有各协调器而不是几十个仓储。
 *
 * 会话/工作区落点在 [SessionCoordinator]，消息分页、搜索与回滚在 [ChatHistoryCoordinator]，
 * 审批状态在 [ApprovalCoordinator]，输入草稿在 [ChatDraftStore]，运行态由 [AgentRunManager] 承接；
 * 本类只负责把这些状态投影成页面需要的形状，并承接跨协调器的编排（外部会话与本地会话的切换、运行接线）。
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class AIAgentViewModel @Inject constructor(
    private val containerEngine: LinuxContainerEngine,
    private val terminalSessionManager: TerminalSessionManager,
    private val remoteTerminalSessionManager: RemoteTerminalSessionManager,
    private val terminalSessionProvider: TerminalSessionProvider,
    private val slashCommandRegistry: SlashCommandRegistry,
    private val fileMentionRepository: FileMentionRepository,
    val fileAccess: FileAccessProvider,
    private val fileChangeHub: FileChangeHub,
    private val containerSettingsRepository: ContainerSettings,
    private val executionModeHolder: ExecutionModeHolder,
    private val containerOsDetector: ContainerOsDetector,
    private val agentRunManager: AgentRunManager,
    private val workflowRegistry: AgentWorkflowRegistry,
    private val externalSessionPort: ExternalSessionPort,
    private val externalSessionWatch: ExternalSessionWatch,
    private val languageSettings: AppLanguageSettings,
    private val sessionCoordinator: SessionCoordinator,
    private val observationEvents: ChatObservationEvents,
    private val history: ChatHistoryCoordinator,
    private val approvals: ApprovalCoordinator,
    private val drafts: ChatDraftStore,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    val currentSessionId: StateFlow<String?> = sessionCoordinator.currentSessionId

    val isLoadingSessions: StateFlow<Boolean> = sessionCoordinator.isLoadingSessions

    fun configureSavedSessionRestore(restoreSavedSession: Boolean) {
        sessionCoordinator.configureSavedSessionRestore(restoreSavedSession, sessionHost)
    }

    override fun onCleared() {
        sessionCoordinator.onHostCleared()
        super.onCleared()
    }

    val externalSessions = ExternalSessionController(
        context = context,
        externalSessionPort = externalSessionPort,
        externalSessionWatch = externalSessionWatch,
        agentRunManager = agentRunManager,
        workflowRegistry = workflowRegistry,
        languageSettings = languageSettings,
        currentWorkspace = sessionCoordinator.currentWorkspace,
        currentLocalSessionId = currentSessionId,
        scope = viewModelScope,
        onSessionSelected = { sessionCoordinator.select(it) }
    )

    /** 会话协调器需要聊天页承接的动作：搜索清理、消息定位、外部会话切换与已删会话的草稿清理。 */
    private val sessionHost = object : SessionCoordinator.Host {
        override fun onFocusReplaced() {
            history.clearSearchQuery()
        }

        override fun revealMessage(sessionId: String, messageId: String) {
            viewModelScope.launch { history.reveal(sessionId, messageId, currentSessionId) }
        }

        override fun leaveExternalSession() {
            externalSessions.leaveForLocalSwitch()
        }

        override fun openExternalSession(session: ExternalSessionSummary) {
            externalSessions.open(session)
        }

        override fun resetExternalForWorkspaceSwitch() {
            externalSessions.resetForWorkspaceSwitch()
        }

        override fun onSessionsDeleted(sessionIds: Set<String>) {
            sessionIds.forEach { drafts.clearText(it) }
        }
    }

    val activeExternalSession: StateFlow<ExternalSessionSummary?> get() = externalSessions.activeSession

    val pluginThinkingLabel: StateFlow<String?> = combine(
        externalSessions.activeSession,
        externalSessionPort.thinking
    ) { active, thinkingMap ->
        active?.let { thinkingMap[it.id] }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val currentSessionTodoItems: StateFlow<List<TodoItem>> = sessionCoordinator.todoItems(currentSessionId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val agentStates: StateFlow<Map<String, AgentUIState>> = agentRunManager.agentStates

    val completedSessions: StateFlow<Set<String>> = agentRunManager.completedSessions

    val subAgentCards: StateFlow<Map<String, SubAgentCardState>> = agentRunManager.subAgentCards

    val agentState: StateFlow<AgentUIState> = combine(
        currentSessionId,
        agentRunManager.agentStates
    ) { id, states ->
        if (id == null) AgentUIState.Idle else (states[id] ?: AgentUIState.Idle)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AgentUIState.Idle)

    val inputDraft: StateFlow<String> = drafts.inputDraft(currentSessionId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun updateInputDraft(text: String) {
        currentSessionId.value?.let { drafts.updateText(it, text) }
    }

    fun clearInputDraft() {
        currentSessionId.value?.let { drafts.clearText(it) }
    }

    internal val attachmentDraft: StateFlow<List<PendingUploadAttachment>> = drafts.attachmentDraft(currentSessionId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    internal fun updateAttachmentDraft(
        attachments: List<PendingUploadAttachment>,
        sessionId: String? = currentSessionId.value
    ) {
        val id = sessionId ?: return
        drafts.updateAttachments(id, attachments)
    }

    internal fun addAttachmentDraft(
        attachment: PendingUploadAttachment,
        sessionId: String? = currentSessionId.value
    ) {
        val id = sessionId ?: return
        drafts.addAttachment(id, attachment)
    }

    internal fun removeAttachmentDraft(
        index: Int,
        sessionId: String? = currentSessionId.value
    ) {
        val id = sessionId ?: return
        drafts.removeAttachmentAt(id, index)
    }

    /** 聊天列表的进程内展开态与思考耗时（见 [ChatExpansionState]）。 */
    internal val chatExpansion = ChatExpansionState()

    /** 容器初始化实时进度（解压/部署/装包），AI 页底部气泡展示。 */
    val containerInit: StateFlow<ContainerInitState> = containerEngine.initProgress

    fun prepareFollowSession(workspaceRef: WorkspaceRef, workspacePath: String, sessionId: String, messageId: String? = null) {
        sessionCoordinator.prepareFollowSession(workspaceRef, workspacePath, sessionId, messageId, sessionHost)
    }

    /** 侧栏组头「新建」已先问过插件，这里只落本地新会话；焦点不在目标工作区时挂起到切区后。 */
    fun prepareNewSessionInWorkspace(workspaceRef: WorkspaceRef, workspacePath: String) {
        if (sessionCoordinator.prepareNewSessionInWorkspace(workspaceRef, workspacePath, sessionHost)) {
            newLocalSession()
        }
    }

    fun prepareOpenExternalSession(workspaceRef: WorkspaceRef, workspacePath: String, session: ExternalSessionSummary) {
        if (sessionCoordinator.prepareOpenExternalSession(workspaceRef, workspacePath, session, sessionHost)) {
            externalSessions.open(session)
        }
    }

    /** 若当前选中的本地会话已在会话管理页被删除或移走，切到当前工作区其余会话或补建空会话。 */
    fun ensureCurrentSessionStillInWorkspace() = viewModelScope.launch {
        if (externalSessions.activeSession.value != null) return@launch
        sessionCoordinator.ensureCurrentSelection(sessionHost)
    }

    private val backendSessions = sessionCoordinator.allSessions()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val sidebarGroups: StateFlow<SessionCoordinator.SidebarSessionGroups> =
        sessionCoordinator.sidebarGroups(backendSessions, externalSessionPort.groups)
            .stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                SessionCoordinator.SidebarSessionGroups(emptyList(), emptyList())
            )

    /** 侧边栏按当前执行后端的工作区分组，组内为根会话与归属到该工作区的外部会话。 */
    val workspaceSessionGroups: StateFlow<List<WorkspaceSessionGroup>> =
        sidebarGroups.map { it.workspace }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 未能对应已注册工作区的外部会话，仍按插件分组展示在侧栏顶部。 */
    val unplacedExternalSessionGroups: StateFlow<List<ExternalSessionGroup>> =
        sidebarGroups.map { it.unplacedExternal }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val sessions: StateFlow<List<ChatSession>> = sessionCoordinator.sessions(workspaceSessionGroups)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 所有根会话的子代理，按父会话 id 分组，供侧边栏会话行就地展开。 */
    val subSessionsByParent: StateFlow<Map<String, List<ChatSession>>> =
        sessionCoordinator.subSessions(backendSessions)
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // ── 聊天记录全局搜索（限当前后端可见工作区）──
    val chatSearchQuery: StateFlow<String> = history.chatSearchQuery

    /** 待定位的消息（会话 id to 消息 id）；聊天页滚动到位或确认无法定位后消费清除。 */
    val pendingScrollMessage: StateFlow<Pair<String, String>?> = history.pendingScrollMessage

    /**
     * 搜索状态：当前后端可见工作区与关键词变化时防抖后查询，命中映射为带片段的 UI 模型。
     * 查询走 IO 调度器，避免 LIKE 全表扫描卡住主线程。
     */
    val chatSearchState: StateFlow<ChatSearchState> = history.search(sessionCoordinator.queryScopeChanges())
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatSearchState())

    fun updateChatSearchQuery(query: String) {
        history.updateChatSearchQuery(query)
    }

    fun clearChatSearch() {
        history.clearChatSearch()
    }

    fun consumePendingScroll() {
        history.consumePendingScroll()
    }

    /**
     * 从右侧导航条跳到某条用户消息：先把分页上限抬到足以包含它，再登记待定位消息。
     * 与搜索跳转同一条路径，因此目标消息在尚未加载的历史里也能一次到位。
     */
    fun openNavigationAnchor(messageId: String, timestamp: Long) {
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { history.revealAnchor(sid, messageId, timestamp) }
    }

    fun loadMoreMessages() {
        if (externalSessions.activeSession.value != null) {
            externalSessions.loadMoreMessages()
            return
        }
        val sid = currentSessionId.value ?: return
        history.loadMore(sid, messagesState.value)
    }

    /** 侧栏文件树的控制器；调用方直接读它的状态与方法。 */
    val fileBrowse = FileBrowseController(
        context = context,
        fileAccess = fileAccess,
        fileChangeHub = fileChangeHub,
        containerSettingsRepository = containerSettingsRepository,
        executionModeHolder = executionModeHolder,
        containerOsDetector = containerOsDetector,
        currentWorkspaceModel = sessionCoordinator.currentWorkspaceModel,
        scope = viewModelScope
    )

    /** 侧栏可见性变化时整树刷新（AppNavigation 调用）。 */
    fun refreshBrowse() = fileBrowse.refreshBrowse()

    /**
     * 当前会话完整信息（根会话与子会话通用；null 表示尚未解析出会话）。
     */
    val currentSessionState: StateFlow<ChatSession?> = sessionCoordinator.currentSession(
        externalActive = externalSessions.activeSession,
        externalSession = { ext ->
            ExternalSessionUiMapper.toChatSession(ext, context.getString(R.string.storage_untitled_session))
        }
    ).stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val currentSessionMode: StateFlow<AgentMode> = currentSessionState.map { it?.mode ?: AgentMode.BUILD }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AgentMode.BUILD)

    /** 当前会话的持续目标（goal）快照；null 表示未设定目标。 */
    val currentSessionGoal: StateFlow<SessionGoalUi?> = currentSessionState
        .map { s ->
            s?.goal?.takeIf { it.isNotBlank() }?.let {
                SessionGoalUi(it, s.goalStatus ?: GoalStatus.ACTIVE, s.goalTurnCount)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** 当前会话的思考强度（默认 MEDIUM）。 */
    val currentSessionReasoningEffort: StateFlow<ReasoningEffort> =
        currentSessionState.map { it?.reasoningEffort ?: ReasoningEffort.MEDIUM }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ReasoningEffort.MEDIUM)

    val currentSessionFastMode: StateFlow<Boolean> = currentSessionState
        .map { it?.fastMode ?: false }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** 「思考自动展开」偏好：没有手动展开/收起记录的思考卡片默认是否展开正文。 */
    val autoExpandReasoning: StateFlow<Boolean> = sessionCoordinator.autoExpandReasoning()
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** 当前会话绑定的 providerId/model（null 表示未绑定，回退全局 active provider）。 */
    val currentSessionProviderModel: StateFlow<Pair<String?, String?>> = currentSessionState
        .map { session ->
            (session?.providerId ?: "") to (session?.model ?: "")
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Pair(null, null))

    /**
     * 当前会话的消息状态：本地会话经 MessageRepository 分页流。
     */
    val messagesState: StateFlow<ChatMessagesState> = history.messages(
        currentSessionId = currentSessionId,
        externalActive = externalSessions.activeSession,
        externalMessages = externalSessions.messagesState
    ).stateIn(viewModelScope, SharingStarted.Eagerly, ChatMessagesState(null, emptyList(), loaded = false))

    /**
     * 当前会话的全部用户消息（轻量投影，按时间正序），供聊天区右侧导航条使用。
     * 外部会话源不走 Room，返回空。
     */
    val navigationAnchors = history.anchors(currentSessionId, externalSessions.activeSession)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val runningTool: StateFlow<List<RunningToolOutput>> = combine(currentSessionId, agentRunManager.runningTools) { id, tools ->
        if (id == null) emptyList() else tools[id]?.values?.toList() ?: emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val preparingTool: StateFlow<String?> = combine(currentSessionId, agentRunManager.preparingTools) { id, tools ->
        if (id == null) null else tools[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val contextUsages: StateFlow<Map<String, AgentEvent.ContextUsage>> = agentRunManager.contextUsages
    val rewindContextUsages = agentRunManager.rewindContextUsages

    val llmCallEvents: SharedFlow<LlmCallEvent> = agentRunManager.llmCallEvents

    val isCompacting: StateFlow<Boolean> = combine(currentSessionId, agentRunManager.compactingSessions) { id, compacting ->
        compacting[id] == true
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val streamingAssistant: StateFlow<StreamingAssistantMessage?> = combine(
        currentSessionId, agentRunManager.streamingAssistants
    ) { id, assistants ->
        if (id == null) null else assistants[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun acknowledgeRenderedAssistant(sessionId: String, messageId: String) {
        agentRunManager.acknowledgeRenderedAssistant(sessionId, messageId)
    }

    val retryState: StateFlow<RetryState?> = combine(currentSessionId, agentRunManager.retryStates) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val requestQueueState: StateFlow<RequestQueueState?> = combine(
        currentSessionId, agentRunManager.requestQueueStates
    ) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** 当前会话是否处于「已点停止、上一轮仍在收尾」的真空期。 */
    val isCancelling: StateFlow<Boolean> = combine(
        currentSessionId, agentRunManager.cancellingSessions
    ) { id, sessions ->
        id != null && id in sessions
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val keySwitchState: StateFlow<KeySwitchState?> = combine(currentSessionId, agentRunManager.keySwitchStates) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val pendingToolPermission = approvals.pendingToolPermission

    /** 当前展示的授权弹窗所属会话标题（多会话并行时供弹窗标注归属）。会话不存在时回退空串。 */
    val pendingToolPermissionSessionTitle: StateFlow<String> = approvals.permissionSessionTitle(sessions, subSessionsByParent)
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** 当前展示的计划审批面板所属会话标题（多会话并行时供面板标注归属，避免批错会话）。 */
    val pendingPlanApprovalSessionTitle: StateFlow<String> = approvals.planApprovalSessionTitle(sessions, subSessionsByParent)
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** 正在等待用户授权的会话 id 集合，供侧边栏会话行点亮橙色指示灯。 */
    val awaitingPermissionSessionIds: StateFlow<Set<String>> = approvals.awaitingPermissionSessionIds

    val pendingUserQuestion = approvals.pendingUserQuestion

    /** 插件外部会话中等待用户回答的结构化问题；页面按当前外部会话 id 过滤展示。 */
    val externalPendingQuestions = approvals.externalPendingQuestions

    val queuedRequests: StateFlow<List<QueuedRequest>> = combine(currentSessionId, agentRunManager.queuedRequests) { id, queues ->
        if (id == null) emptyList() else queues[id] ?: emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pendingPlanApproval = approvals.pendingPlanApproval

    /** 当前正阻塞等待用户审批的会话 id 集合（工具授权 / 提问 / 退出计划审批）。 */
    val approvalSessionIds: StateFlow<Set<String>> = approvals.approvalSessionIds()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** 是否有正在运行、可被打断的 agent 任务。 */
    val isRunning: Boolean get() {
        val sid = currentSessionId.value ?: return false
        return agentRunManager.isSessionRunning(sid)
    }

    fun hasRunningSessionsInCurrentWorkspace(): Boolean {
        val roots = sessions.value
        val ids = roots.map { it.id } + roots.flatMap { root ->
            subSessionsByParent.value[root.id].orEmpty().map { it.id }
        }
        return agentRunManager.hasActiveSessions(ids)
    }

    /** 内置后端同 backend 切区只换焦点，不再停任务/关终端；插件后端保留切换前停止的安全边界。 */
    fun requiresWorkspaceSwitchStop(): Boolean {
        val backendId = executionModeHolder.currentBackend().id
        if (backendId.startsWith("builtin:")) return false
        return hasRunningSessionsInCurrentWorkspace()
    }

    /** 插件后端切区前才需要停任务/关终端；内置后端同实例切区不再触发。 */
    fun stopForWorkspaceSwitchIfNeeded() {
        if (!executionModeHolder.currentBackend().id.startsWith("builtin:")) {
            stopAllAndCloseTerminal()
        }
    }

    /** 删除工作区前的占用检查：该 ref 下仍有运行/排队会话或打开的终端标签时阻止删除。 */
    fun isWorkspaceBusy(ref: WorkspaceRef, workspacePath: String): Boolean {
        val ids = sessionCoordinator.sessionIdsInWorkspace(ref, workspacePath, backendSessions.value)
        if (ids.any { agentRunManager.isSessionRunning(it) }) return true
        if (ids.any { it in agentRunManager.runningCommandSessions.value }) return true
        if (ids.any { agentRunManager.queuedRequests.value[it].orEmpty().isNotEmpty() }) return true
        if (terminalSessionManager.tabs.value.any { it.workspaceRef == ref }) return true
        return remoteTerminalSessionManager.tabs.value.any { it.workspaceRef == ref }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) { drafts.restoreAttachmentDrafts() }

        // 当前工作区以 WorkspaceRepository 为唯一来源；同一实例内切区只换焦点，不重建 VM。
        viewModelScope.launch { sessionCoordinator.observeCurrentWorkspace(sessionHost) }

        // 冷启动收尾：上次进程被杀时残留的「执行中」工具回填为「已中断」。在后台执行，不阻塞首屏与会话展示。
        viewModelScope.launch(Dispatchers.IO) { sessionCoordinator.cleanupColdStart() }

        // 启动与工作区切换时重新扫描技能（项目级技能随工作区变化），刷新 `/` 命令菜单。
        viewModelScope.launch {
            sessionCoordinator.currentWorkspace.collect { slashCommandRegistry.refresh() }
        }

        viewModelScope.launch {
            sessionCoordinator.observeWorkspaceFocus(sessionHost, viewModelScope)
        }

        // 记住当前会话：Activity 被回收重建后按它恢复。
        viewModelScope.launch { sessionCoordinator.observeSelectionPersistence() }

        // 运行器已接管执行与通知订阅；聊天页只转发 UI 请求、承接运行态里的 UI 副作用。
        agentRunManager.start()
        viewModelScope.launch {
            agentRunManager.uiRequests.collect { request -> handleUiRequest(request) }
        }
        viewModelScope.launch {
            agentRunManager.reasoningDurationEvents.collect { event ->
                chatExpansion.reasoningDurations[event.messageId] = event.durationMs
            }
        }
    }

    /** 消费来自运行器/外部的会话 UI 请求：发送/停止由运行器处理，切会话/写草稿/删除仍由聊天页执行。 */
    private suspend fun handleUiRequest(request: AgentChatRequest) {
        when (request) {
            is AgentChatRequest.Select -> selectSession(request.sessionId)
            is AgentChatRequest.SetDraft -> {
                val target = request.sessionId ?: currentSessionId.value ?: sessionCoordinator.ensureSession()
                if (target.isBlank() || !sessionCoordinator.hasSession(target)) return
                sessionCoordinator.select(target)
                if (request.append) drafts.appendText(target, request.text) else drafts.updateText(target, request.text)
            }
            is AgentChatRequest.Delete -> deleteSession(request.sessionId)
            is AgentChatRequest.Send, is AgentChatRequest.Stop -> Unit
        }
    }

    fun enqueueAgentRequest(
        request: String,
        modelRequest: String = request,
        currentFile: String? = null,
        selectedCode: String? = null,
        projectRoot: String = "",
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList(),
        isAutoTrigger: Boolean = false,
        persistUserMessage: Boolean = true,
        targetSessionId: String? = null
    ): EnqueueAgentRequestResult {
        val ext = externalSessions.activeSession.value
        if (ext != null && (targetSessionId == null || targetSessionId == ext.id)) {
            if (agentRunManager.isSessionRunning(ext.id)) {
                return EnqueueAgentRequestResult.ExternalSessionBusy
            }
            if ((inputImages.isNotEmpty() || inputAttachments.isNotEmpty()) &&
                !externalSessions.supportsAttachments(ext)
            ) {
                return EnqueueAgentRequestResult.AttachmentsUnsupported
            }
            externalSessions.sendTurn(ext, request, modelRequest, projectRoot, inputImages, inputAttachments)
            return EnqueueAgentRequestResult.Accepted
        }
        if ((inputImages.isNotEmpty() || inputAttachments.isNotEmpty()) && currentSessionRejectsAttachments()) {
            return EnqueueAgentRequestResult.AttachmentsUnsupported
        }
        agentRunManager.enqueueAgentRequest(
            request = request,
            modelRequest = modelRequest,
            currentFile = currentFile,
            selectedCode = selectedCode,
            projectRoot = projectRoot,
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            isAutoTrigger = isAutoTrigger,
            persistUserMessage = persistUserMessage,
            targetSessionId = targetSessionId ?: currentSessionId.value
        )
        return EnqueueAgentRequestResult.Accepted
    }

    /** 当前会话是否选中了声明附件能力的插件工作流；用于选择器改走 App 私有草稿缓存。 */
    fun currentSessionUsesPluginAttachmentWorkflow(): Boolean {
        val ext = externalSessions.activeSession.value
        val workflowId = ext?.workflowId ?: currentSessionState.value?.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return false
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return false
        return descriptor.pluginId != null && descriptor.capabilities.attachments
    }

    /** 当前本地会话明确选中了不支持附件的插件工作流时，在入队前拒绝以保留草稿。 */
    private fun currentSessionRejectsAttachments(): Boolean {
        if (externalSessions.activeSession.value != null) return false
        val workflowId = currentSessionState.value?.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return false
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return true
        return descriptor.pluginId != null && !descriptor.capabilities.attachments
    }

    /** 从当前会话队列移除指定条目（队列面板删除按钮）。 */
    fun removeQueuedRequest(id: String) {
        currentSessionId.value?.let { agentRunManager.removeQueuedRequest(it, id) }
    }

    /** 调整当前会话队列条目的顺序（队列面板拖拽排序）。 */
    fun moveQueuedRequest(fromIndex: Int, toIndex: Int) {
        currentSessionId.value?.let { agentRunManager.moveQueuedRequest(it, fromIndex, toIndex) }
    }

    /** 编辑当前会话队列条目的文本（队列面板编辑）。 */
    fun updateQueuedRequest(id: String, newText: String) {
        currentSessionId.value?.let { agentRunManager.updateQueuedRequest(it, id, newText) }
    }

    /**
     * 把当前会话队列中某条消息立即插入正在运行的轮次：从队列移除，转成用户插话通知交给
     * 运行器的统一分发——忙碌时搭车注入本批工具结果，空闲时作为新一轮用户消息发送。
     */
    fun interjectQueuedRequest(id: String) {
        currentSessionId.value?.let { agentRunManager.interjectQueuedRequest(it, id) }
    }

    fun resolveToolPermission(id: String, choice: PermissionChoice) {
        approvals.resolveToolPermission(id, choice)
    }

    fun resolveUserQuestion(id: String, answer: UserQuestionAnswer) {
        approvals.resolveUserQuestion(id, answer)
    }

    fun resolveExternalQuestion(id: String, answer: UserQuestionAnswer): Boolean {
        val selectedSessionId = externalSessions.activeSession.value?.id
        return approvals.resolveExternalQuestion(id, answer, selectedSessionId)
    }

    /** 停止当前工作区所有正在运行的 AI 会话并关闭所有终端标签（切换工作区/后端前调用）。 */
    fun stopAllAndCloseTerminal() {
        stopAllAgents()
        terminalSessionManager.tabs.value.map { it.id }.forEach { terminalSessionManager.closeTab(it) }
        terminalSessionProvider.listTabs().forEach { terminalSessionProvider.closeTab(it.id) }
    }

    /** 停止当前工作区所有正在运行的 AI 会话（切换工作区前调用）。 */
    fun stopAllAgents() {
        agentRunManager.stopAllAgents()
    }

    /**
     * 主动打断当前会话正在运行的 agent：取消协程（会一并取消挂起的网络请求与容器命令进程），
     * 并把「执行中」的工具占位行收尾为「已停止」，避免悬挂的 spinner 与孤儿记录。
     */
    fun stopAgent() {
        val sessionId = currentSessionId.value ?: return
        stopAgentSession(sessionId)
    }

    /**
     * 停止指定会话的 AI 任务（子代理停止/用户手动停止共用）。
     * 取消 job 并把未完成的流式内容落库为「已停止」；队列下一条照常执行。
     */
    fun stopAgentSession(sessionId: String) {
        agentRunManager.stopAgentSession(sessionId)
    }

    /**
     * 问插件是否接管在目标工作区新建会话：只有该后端所属插件有来源声明 `createSession` 才会发起 IPC。
     * 插件报错映射为 [ExternalSessionCreateOutcome.Failed]，由调用方提示且不回退本地新建。
     */
    suspend fun createExternalSessionInWorkspace(workspaceRef: WorkspaceRef): ExternalSessionCreateOutcome =
        try {
            externalSessions.createSessionInWorkspace(workspaceRef)
                ?.let { ExternalSessionCreateOutcome.Created(it) }
                ?: ExternalSessionCreateOutcome.NotHandled
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "插件新建外部会话失败: ${workspaceRef.stableKey}", e)
            ExternalSessionCreateOutcome.Failed(e)
        }

    /** 聊天页「新建会话」：当前工作区由插件接管时打开插件会话，否则本地新建；插件报错只提示不回退。 */
    fun newSession() = viewModelScope.launch {
        val ref = sessionCoordinator.currentWorkspaceModel.value?.ref
        if (ref != null) {
            when (val outcome = createExternalSessionInWorkspace(ref)) {
                is ExternalSessionCreateOutcome.Created -> {
                    externalSessions.open(outcome.session)
                    return@launch
                }
                is ExternalSessionCreateOutcome.Failed -> {
                    Toast.makeText(
                        context,
                        context.getString(R.string.chat_external_session_create_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }
                ExternalSessionCreateOutcome.NotHandled -> Unit
            }
        }
        newLocalSession()
    }

    private fun newLocalSession() = viewModelScope.launch { sessionCoordinator.newSession(sessionHost) }

    fun setCurrentSessionId(id: String) {
        externalSessions.leaveForLocalSwitch()
        sessionCoordinator.selectIfChanged(id)
    }

    fun setSessionMode(mode: AgentMode) {
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { sessionCoordinator.setMode(sid, mode) }
    }

    fun setSessionReasoningEffort(effort: ReasoningEffort) {
        val active = externalSessions.activeSession.value
        if (active != null) {
            if (active.reasoningEffort != effort.name) {
                externalSessions.updateSummary { it.copy(reasoningEffort = effort.name) }
                observationEvents.reasoningEffortChanged(
                    sessionId = active.id,
                    previousEffort = active.reasoningEffort,
                    effort = effort.name,
                    workspaceRef = observationEvents.captureWorkspaceRef()
                )
            }
            return
        }
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { sessionCoordinator.setReasoningEffort(sid, effort) }
    }

    fun setSessionFastMode(enabled: Boolean) {
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { sessionCoordinator.setFastMode(sid, enabled) }
    }

    val workflows: StateFlow<List<WorkflowDescriptor>> = workflowRegistry.workflows

    fun setSessionWorkflow(workflowId: String?) {
        val normalized = sessionCoordinator.normalizedWorkflowId(workflowId)
        if (externalSessions.activeSession.value != null) {
            externalSessions.updateSummary { it.copy(workflowId = normalized) }
            return
        }
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { sessionCoordinator.setWorkflow(sid, normalized) }
    }

    fun setSessionProviderModel(providerId: String, model: String) {
        val active = externalSessions.activeSession.value
        if (active != null) {
            externalSessions.updateSummary { it.copy(providerId = providerId, model = model) }
            // 外部会话同样向观察者发布模型切换，插件据此同步自己的会话模型。
            if (active.providerId != providerId || active.model != model) {
                observationEvents.modelChanged(
                    sessionId = active.id,
                    previousProviderId = active.providerId,
                    previousModel = active.model,
                    providerId = providerId,
                    model = model,
                    workspaceRef = observationEvents.captureWorkspaceRef()
                )
            }
            return
        }
        val sid = currentSessionId.value ?: return
        viewModelScope.launch { sessionCoordinator.setProviderModel(sid, providerId, model) }
    }

    /** 输入框 `@` 文件引用菜单状态机。 */
    val fileMention = MentionController(
        fileMentionRepository = fileMentionRepository,
        currentWorkspace = sessionCoordinator.currentWorkspace,
        scope = viewModelScope
    )

    /** 暴露给 UI：输入框 `/` 菜单展示的命令列表（内置命令 + 已启用技能）。 */
    val slashCommands: StateFlow<List<SlashCommand>> get() = slashCommandRegistry.commands

    /** 重新扫描技能并刷新命令菜单；进入 `/` 菜单时调用，反映技能的增删改。 */
    fun refreshSlashCommands() {
        viewModelScope.launch { slashCommandRegistry.refresh(force = true) }
    }

    /** UI：暂停/恢复当前会话的 goal 自主循环。 */
    fun setGoalPaused(paused: Boolean) {
        val sid = currentSessionId.value ?: return
        agentRunManager.setGoalPaused(sid, paused)
    }

    /** UI：清除当前会话的 goal。 */
    fun clearGoal() {
        val sid = currentSessionId.value ?: return
        agentRunManager.clearGoal(sid)
    }

    /** 用户批准计划，唤醒 workflow 继续在 BUILD 模式执行（绑定请求 id，见 [ApprovalCoordinator.approvePlan]）。 */
    fun approvePlanAndBuild(id: String) {
        approvals.approvePlan(id)
    }

    /** 用户选择继续反馈，唤醒 workflow 回滚到 PLAN 模式。 */
    fun refinePlan(id: String) {
        approvals.refinePlan(id)
    }

    fun selectSession(id: String) {
        externalSessions.leaveForLocalSwitch()
        sessionCoordinator.selectIfChanged(id)
    }

    // region 外部会话源

    fun refreshExternalSessions() = externalSessions.refreshSessions()

    fun openExternalSession(session: ExternalSessionSummary) = externalSessions.open(session)

    fun deleteExternalSession(session: ExternalSessionSummary) {
    val workspaceRef = externalWorkspaceRef(session)
    externalSessions.delete(session) { deleted ->
      if (deleted) {
        observationEvents.sessionDeleted(
          sessionId = session.id,
          workspaceRef = workspaceRef,
          workspacePath = null,
          external = ExternalSessionObservation(session.pluginId, session.sourceKey)
        )
      }
    }
  }

  private fun externalWorkspaceRef(session: ExternalSessionSummary): WorkspaceRef? {
    val backendId = session.backendId?.takeIf { it.isNotBlank() }
    val workspaceId = session.workspaceId?.takeIf { it.isNotBlank() }
    return if (backendId != null && workspaceId != null) WorkspaceRef(backendId, workspaceId)
    else observationEvents.captureWorkspaceRef()
  }

  private fun externalObservation(session: ExternalSessionSummary): ExternalSessionObservation =
    ExternalSessionObservation(session.pluginId, session.sourceKey)

    fun renameExternalSession(session: ExternalSessionSummary, newTitle: String) =
        externalSessions.rename(session, newTitle)

    fun togglePinExternalSession(session: ExternalSessionSummary) = externalSessions.togglePin(session)

    fun closeExternalSession() = externalSessions.close()

    suspend fun loadExternalAttachment(attachment: AgentAttachment): File? =
        externalSessions.loadAttachment(attachment)

    fun isExternalAttachmentCurrent(attachment: AgentAttachment): Boolean =
        externalSessions.isAttachmentCurrent(attachment)

    // endregion

    fun deleteSessions(ids: Set<String>) = viewModelScope.launch {
        sessionCoordinator.deleteSessions(ids, sessionHost)
    }

    fun deleteSession(id: String) = viewModelScope.launch {
        sessionCoordinator.deleteSession(id, sessionHost)
    }

    val targetRewindMessageId: StateFlow<String?> = history.targetRewindMessageId

    /**
     * 最近一次「回滚代码」因文件已被其他会话/用户改过而跳过的文件清单（逻辑路径）。
     * UI 消费后调用 [clearRewindConflicts] 置空，避免重组时重复提示。
     */
    val rewindConflicts: StateFlow<List<String>> = history.rewindConflicts

    /** 当前是否正在执行检查点回滚（恢复文件与撤销对话），用于显示进度遮罩。 */
    val isRewinding: StateFlow<Boolean> = history.isRewinding

    /** UI 已展示过冲突提示，清空以免重复弹。 */
    fun clearRewindConflicts() {
        history.clearRewindConflicts()
    }

    fun openRewindMenu(messageId: String) {
        history.openRewindMenu(messageId)
    }

    fun dismissRewindMenu() {
        history.dismissRewindMenu()
    }

    fun executeRewindOption(
        messageId: String,
        option: RewindOption,
        onFillPrompt: (String, List<AgentAttachment>) -> Unit
    ) = viewModelScope.launch {
        val external = externalSessions.activeSession.value
        if (external != null) {
            val workspaceRef = externalWorkspaceRef(external)
            val observation = externalObservation(external)
            if (option == RewindOption.RESTORE_CODE) {
                observationEvents.sessionRewound(external.id, messageId, "code", workspaceRef, observation)
                return@launch
            }
            val result = externalSessions.rewindMessage(messageId)
            if (result != null) {
                observationEvents.sessionRewound(
                    sessionId = external.id,
                    messageId = messageId,
                    option = "conversation",
                    workspaceRef = workspaceRef,
                    external = observation
                )
                if (currentSessionId.value == external.id) {
                    onFillPrompt(result.content, result.attachments)
                }
            }
            return@launch
        }
        val sessionId = currentSessionId.value ?: return@launch
        history.executeRewindOption(
            sessionId = sessionId,
            messageId = messageId,
            option = option,
            currentSessionId = currentSessionId,
            isExternalActive = { externalSessions.activeSession.value != null },
            onFillPrompt = onFillPrompt
        )
    }

    fun renameSession(id: String, newTitle: String) = viewModelScope.launch {
        sessionCoordinator.renameSession(id, newTitle)
    }

    fun togglePinSession(id: String) = viewModelScope.launch {
        sessionCoordinator.togglePinSession(id, sessions.value)
    }

    /** 从指定消息处分叉出新会话并切换过去；截断与复制规则见 [SessionCoordinator.forkFromMessage]。 */
    fun forkFromMessage(messageId: String) = viewModelScope.launch {
        sessionCoordinator.forkFromMessage(messageId, sessionHost)
    }

    /** 导出单个会话为无密码备份格式（tar.gz），流式写入 [output]（调用方打开，本方法负责关闭）。 */
    fun exportSession(sessionId: String, output: OutputStream, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        onResult(sessionCoordinator.exportSession(sessionId, output))
    }

    fun updateMessageContent(messageId: String, newContent: String) = viewModelScope.launch {
        val external = externalSessions.activeSession.value
        if (external != null) {
            if (externalSessions.editMessage(messageId, newContent)) {
                observationEvents.messageEdited(
                    sessionId = external.id,
                    messageId = messageId,
                    content = newContent,
                    workspaceRef = externalWorkspaceRef(external),
                    external = externalObservation(external)
                )
            }
            return@launch
        }
        history.updateMessageContent(messageId, newContent)
    }

    fun deleteMessage(messageId: String) = viewModelScope.launch {
        val external = externalSessions.activeSession.value
        if (external != null) {
            val deletedIds = externalSessions.deleteMessage(messageId)
            if (!deletedIds.isNullOrEmpty()) {
                observationEvents.messagesDeleted(
                    sessionId = external.id,
                    messageIds = deletedIds,
                    workspaceRef = externalWorkspaceRef(external),
                    external = externalObservation(external)
                )
            }
            return@launch
        }
        history.deleteMessage(messageId)
    }

    private companion object {
        const val TAG = "AIAgentViewModel"
    }
}

