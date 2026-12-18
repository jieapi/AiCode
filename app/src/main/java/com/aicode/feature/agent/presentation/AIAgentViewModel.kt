package com.aicode.feature.agent.presentation

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.MainActivity
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.util.toUserMessage
import com.aicode.feature.agent.data.local.dao.AgentMessageDao
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.data.local.dao.CheckpointDao
import com.aicode.feature.agent.data.local.dao.ChatSessionDao
import com.aicode.feature.agent.data.local.dao.TodoItemDao
import com.aicode.feature.agent.data.local.dao.UserMessageAnchor
import com.aicode.feature.agent.domain.model.TodoItem
import com.aicode.feature.agent.data.local.entity.AgentMessageEntity
import com.aicode.feature.agent.data.local.entity.ChatSessionEntity
import com.aicode.feature.agent.domain.container.ContainerInitState
import com.aicode.feature.agent.domain.container.ContainerOsDetector
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.ModelReasoningEffortRepository
import com.aicode.feature.settings.data.repository.StartupSessionMode
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.AgentNotificationFormatter
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.notification.NotificationOutcome
import com.aicode.feature.agent.domain.notification.PendingNotification
import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.mcp.McpManager
import com.aicode.feature.agent.domain.subagent.AgentDefinition
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.subagent.SubAgentEvent
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.core.watch.FileChangeHub
import com.aicode.feature.agent.domain.subagent.SubAgentDigester
import com.aicode.feature.agent.domain.subagent.SubAgentDigest
import com.aicode.feature.agent.domain.subagent.SubAgentEventType
import com.aicode.feature.agent.domain.workflow.AgentWorkflow
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.SessionRef
import com.aicode.feature.agent.domain.workflow.WorkflowDescriptor
import com.aicode.feature.plugin.domain.session.ExternalAttachmentContext
import com.aicode.feature.plugin.domain.session.ExternalMessageBlock
import com.aicode.feature.plugin.domain.session.ExternalSessionGroup
import com.aicode.feature.plugin.domain.session.ExternalSessionMessage
import com.aicode.feature.plugin.domain.session.ExternalSessionPage
import com.aicode.feature.plugin.domain.session.ExternalSessionSummary
import com.aicode.feature.plugin.runtime.ExternalSessionQuestionService
import com.aicode.feature.plugin.runtime.ExternalSessionService
import com.aicode.feature.plugin.runtime.ExternalSessionStore
import com.aicode.feature.plugin.runtime.ExternalSessionWatchApply
import com.aicode.feature.plugin.runtime.ExternalSessionWatchProtocol
import com.aicode.feature.plugin.runtime.ExternalSessionWatchRetry
import com.aicode.feature.plugin.runtime.ExternalSessionWatchState
import com.aicode.feature.plugin.runtime.PendingExternalQuestion
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import com.aicode.feature.plugin.runtime.PluginProcessException
import com.aicode.feature.terminal.domain.TabFinishedEvent
import com.aicode.feature.terminal.domain.TerminalKeepaliveService
import com.aicode.feature.terminal.domain.RemoteTerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import com.aicode.feature.terminal.domain.takeTailLines
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aicode.feature.agent.presentation.component.PendingUploadAttachment
import com.aicode.feature.agent.presentation.component.toAgentAttachments
import com.aicode.feature.agent.presentation.component.toPendingAttachment
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalRequest
import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.agent.domain.session.AgentChatRequest
import com.aicode.feature.agent.domain.session.AgentChatRequestBus
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.session.SessionSelectionStore
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import com.aicode.feature.backup.domain.BackupManager
import com.aicode.feature.agent.domain.command.SlashCommand
import com.aicode.feature.agent.domain.command.SlashCommandContext
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.mention.FileMentionRepository
import com.aicode.feature.agent.domain.mention.FileMentionState
import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.presentation.AgentAttachment
import com.aicode.feature.agent.presentation.browse.FileBrowseController
import com.aicode.feature.agent.presentation.notification.AgentLiveNotificationManager
import com.aicode.feature.agent.presentation.notification.AgentApprovalNotificationManager
import com.aicode.feature.agent.presentation.run.AgentRunManager
import com.aicode.feature.agent.presentation.run.ReasoningDurationEvent
import com.aicode.feature.agent.presentation.notification.AgentApprovalNotificationManager.ApprovalKind
import com.aicode.feature.agent.presentation.component.RewindOption
import com.aicode.feature.agent.presentation.component.toolRunningLabelRes
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject

enum class EnqueueAgentRequestResult {
    Accepted,
    ExternalSessionBusy,
    AttachmentsUnsupported
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class AIAgentViewModel @Inject constructor(
    private val agentWorkflow: AgentWorkflow,
    private val toolRegistry: ToolRegistry,
    private val agentMessageDao: AgentMessageDao,
    private val chatSessionDao: ChatSessionDao,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val modelReasoningEffortRepository: ModelReasoningEffortRepository,
    private val toolPermissionManager: ToolPermissionManager,
    private val askUserQuestionManager: AskUserQuestionManager,
    private val containerEngine: LinuxContainerEngine,
    private val sessionUseCase: SessionUseCase,
    private val sessionSelectionStore: SessionSelectionStore,
    private val messagePersistenceUseCase: MessagePersistenceUseCase,
    private val planApprovalManager: PlanApprovalManager,
    private val terminalSessionManager: TerminalSessionManager,
    private val remoteTerminalSessionManager: RemoteTerminalSessionManager,
    private val terminalSessionProvider: TerminalSessionProvider,
    private val slashCommandRegistry: SlashCommandRegistry,
    private val fileMentionRepository: FileMentionRepository,
    private val checkpointManager: CheckpointManager,
    private val checkpointDao: CheckpointDao,
    private val backupManager: BackupManager,
    private val mcpManager: McpManager,
    private val agentSoundSettings: AgentSoundSettingsRepository,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val containerOsDetector: ContainerOsDetector,
    private val generalSettingsRepository: GeneralSettingsRepository,
    private val keepaliveSettings: KeepaliveSettingsRepository,
    private val liveNotificationSettings: LiveNotificationSettingsRepository,
    private val agentLiveNotificationManager: AgentLiveNotificationManager,
    private val approvalNotificationSettings: ApprovalNotificationSettingsRepository,
    private val agentApprovalNotificationManager: AgentApprovalNotificationManager,
    private val subAgentEventBus: SubAgentEventBus,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val agentDefinitionRepository: AgentDefinitionRepository,
    private val todoItemDao: TodoItemDao,
    val fileAccess: FileAccessProvider,
    private val fileChangeHub: FileChangeHub,
    private val executionModeHolder: ExecutionModeHolder,
    private val workspaceRepository: WorkspaceRepository,
    private val agentRunManager: AgentRunManager,
    private val workflowRegistry: AgentWorkflowRegistry,
    private val externalSessionStore: ExternalSessionStore,
    private val externalSessionService: ExternalSessionService,
    private val externalSessionQuestionService: ExternalSessionQuestionService,
    private val pluginObservations: PluginObservationEvents,
    @param:ApplicationContext private val context: Context
) : ViewModel(), SlashCommandContext {

    private val streamingAssistantOwner = Any()
    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()
    private val _isLoadingSessions = MutableStateFlow(false)
    val isLoadingSessions: StateFlow<Boolean> = _isLoadingSessions.asStateFlow()
    private var restoreSavedSessionOnInitialWorkspace = false
    private var restoreSavedSessionConfigured = false
    @Volatile
    private var pendingInitialWorkspace: Workspace? = null

    fun configureSavedSessionRestore(restoreSavedSession: Boolean) {
        if (restoreSavedSessionConfigured) return
        restoreSavedSessionConfigured = true
        restoreSavedSessionOnInitialWorkspace = restoreSavedSession
        pendingInitialWorkspace?.let { workspace ->
            pendingInitialWorkspace = null
            applyCurrentWorkspace(workspace)
        }
    }

    private fun updateSelectedSessionId(sessionId: String?) {
        val previous = _currentSessionId.value
        agentRunManager.setSelectedLocalSession(streamingAssistantOwner, sessionId)
        _currentSessionId.value = sessionId
        if (sessionId != null) pluginObservations.sessionSelected(previous, sessionId)
    }

    override fun onCleared() {
        agentRunManager.setSelectedLocalSession(streamingAssistantOwner, null)
        super.onCleared()
    }

    val externalSessionGroups: StateFlow<List<ExternalSessionGroup>> = externalSessionStore.groups

    private val _activeExternalSession = MutableStateFlow<ExternalSessionSummary?>(null)
    val activeExternalSession: StateFlow<ExternalSessionSummary?> = _activeExternalSession.asStateFlow()

    private val _externalMessagesState = MutableStateFlow(
        ChatMessagesState(null, emptyList(), loaded = false)
    )
    @Volatile
    private var externalRawMessages: List<ExternalSessionMessage> = emptyList()
    private var externalNextCursor: kotlinx.serialization.json.JsonElement? = null
    private var externalLoadJob: Job? = null
    @Volatile
    private var externalWatchJob: Job? = null
    @Volatile
    private var externalWatchState: ExternalSessionWatchState? = null
    @Volatile
    private var externalSelectionGeneration = 0L
    private var localSessionIdBeforeExternal: String? = null

    val pluginThinkingLabel: StateFlow<String?> = combine(
        _activeExternalSession,
        externalSessionStore.thinking
    ) { active, thinkingMap ->
        active?.let { thinkingMap[it.id] }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val currentSessionTodoItems: StateFlow<List<TodoItem>> = _currentSessionId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList())
            else todoItemDao.getBySession(id).map { entities -> entities.map { it.toDomain() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val agentStates: StateFlow<Map<String, AgentUIState>> = agentRunManager.agentStates

    val completedSessions: StateFlow<Set<String>> = agentRunManager.completedSessions

    val subAgentCards: StateFlow<Map<String, SubAgentCardState>> = agentRunManager.subAgentCards

    val agentState: StateFlow<AgentUIState> = combine(
        _currentSessionId,
        agentRunManager.agentStates
    ) { id, states ->
        if (id == null) AgentUIState.Idle else (states[id] ?: AgentUIState.Idle)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AgentUIState.Idle)

    private val _messageLimit = MutableStateFlow<Map<String, Int>>(emptyMap())
    private val defaultLimit = 30
    /**
     * 分页上限的天花板：整页消息（含正文 / 思考 / 工具参数）会常驻内存，每次表变更还要整页重查，
     * 上限不封顶时一次跳转到早期消息就能把几千条读进堆里。到达上限后不再补载，待定位消息找不到就放弃。
     */
    private val maxMessageLimit = 1500
    private val loadedMessageLimits = mutableMapOf<String, Int>()

    /** 聊天记录搜索：命中条数上限、输入防抖、片段上下文宽度、定位时预留的分页余量。 */
    private val chatSearchLimit = 50
    private val chatSearchDebounceMs = 300L
    private val snippetContext = 40
    private val messageLimitMargin = 5

    /**
     * 各会话各自的输入草稿，按会话区分持久化到磁盘：进程重启后草稿依然保留。
     * 以前是全局单一一份，在 A 打了半截话切到 B 那半截话会跟着跑过去。
     */
    private val draftPrefs = context.getSharedPreferences("agent_input_drafts", Context.MODE_PRIVATE)
    private val _inputDrafts = MutableStateFlow<Map<String, String>>(
        draftPrefs.all.mapNotNull { (k, v) ->
            (v as? String)?.takeIf { it.isNotEmpty() }?.let { k to it }
        }.toMap()
    )
    val inputDraft: StateFlow<String> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf("") else _inputDrafts.map { it[id].orEmpty() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    fun updateInputDraft(text: String) {
        val id = _currentSessionId.value ?: return
        val editor = draftPrefs.edit()
        if (text.isEmpty()) {
            _inputDrafts.value = _inputDrafts.value - id
            editor.remove(id)
        } else {
            _inputDrafts.value = _inputDrafts.value + (id to text)
            editor.putString(id, text)
        }
        editor.apply()
    }

    fun clearInputDraft() {
        val id = _currentSessionId.value ?: return
        _inputDrafts.value = _inputDrafts.value - id
        draftPrefs.edit().remove(id).apply()
        updateAttachmentDraft(emptyList(), id)
    }

    private val attachmentDraftPrefs = context.getSharedPreferences("agent_input_attachment_drafts", Context.MODE_PRIVATE)
    private val attachmentDraftJson = Json { ignoreUnknownKeys = true }
    private val _attachmentDrafts = MutableStateFlow<Map<String, List<PendingUploadAttachment>>>(emptyMap())
    internal val attachmentDraft: StateFlow<List<PendingUploadAttachment>> = _currentSessionId
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else _attachmentDrafts.map { it[id].orEmpty() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val restored = attachmentDraftPrefs.all.mapNotNull { (k, v) ->
                val raw = (v as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val list = runCatching {
                    attachmentDraftJson.decodeFromString<List<AgentAttachment>>(raw)
                }.getOrNull()?.map { it.toPendingAttachment() }
                list?.takeIf { it.isNotEmpty() }?.let { k to it }
            }.toMap()
            if (restored.isNotEmpty()) {
                _attachmentDrafts.update { current -> restored + current }
            }
        }
    }

    internal fun updateAttachmentDraft(
        attachments: List<PendingUploadAttachment>,
        sessionId: String? = _currentSessionId.value
    ) {
        val id = sessionId ?: return
        val editor = attachmentDraftPrefs.edit()
        if (attachments.isEmpty()) {
            _attachmentDrafts.value = _attachmentDrafts.value - id
            editor.remove(id)
        } else {
            _attachmentDrafts.value = _attachmentDrafts.value + (id to attachments)
            editor.putString(id, attachmentDraftJson.encodeToString(attachments.toAgentAttachments()))
        }
        editor.apply()
    }

    internal fun addAttachmentDraft(
        attachment: PendingUploadAttachment,
        sessionId: String? = _currentSessionId.value
    ) {
        val id = sessionId ?: return
        val next = _attachmentDrafts.value[id].orEmpty() + attachment
        updateAttachmentDraft(next, id)
    }

    internal fun removeAttachmentDraft(
        index: Int,
        sessionId: String? = _currentSessionId.value
    ) {
        val id = sessionId ?: return
        val current = _attachmentDrafts.value[id].orEmpty()
        if (index !in current.indices) return
        updateAttachmentDraft(current.filterIndexed { i, _ -> i != index }, id)
    }

    /**
     * 工具调用（分组头与单条工具卡片）的手动展开态：key = 分组 key（`toolgroup:<组内首条消息 id>`）
     * 或单条消息 id。
     *
     * 放在 ViewModel 而不是组合里：窄窗下打开设置 / 终端 / Git / 编辑器都是全屏路由，聊天页整棵
     * 组合被 dispose，`remember` 的 map 与按 message.id 的 remember 会一起丢——展开过的工具
     * 一离开视线（滚出屏幕被回收、切页返回）就缩回默认态。这里按 App 进程的内存保留，
     * 会话间互不影响（key 取消息 id，全局唯一），不落盘。
     */
    val toolExpansionOverrides = mutableStateMapOf<String, Boolean>()

    /** 记录一次手动展开/收起（取值由调用方按当前可见态取反后传入）。 */
    fun setToolExpanded(key: String, expanded: Boolean) {
        toolExpansionOverrides[key] = expanded
    }

    /**
     * 整轮任务折叠（外层「执行中 / 已完成」头）的手动展开态：key = `turn:<轮首消息 id>`。
     *
     * 与 [toolExpansionOverrides] 同款：按 App 进程内存保留、不落盘。没记录时按「末轮运行中默认展开、
     * 其余默认收起」推默认值（见 AIChatPanel.buildChatItems 的 activeTurnKey）；一旦用户手动点过，
     * 就以其选择为准，任务完成自动收起也不会覆盖它。
     */
    val turnExpansionOverrides = mutableStateMapOf<String, Boolean>()

    val turnMessageKeys: MutableMap<String, MutableMap<String, String>> =
        object : LinkedHashMap<String, MutableMap<String, String>>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, MutableMap<String, String>>?
            ): Boolean = size > MAX_CACHED_TURN_KEY_SESSIONS
        }

    /** 记录一次整轮折叠的手动展开/收起。 */
    fun setTurnExpanded(key: String, expanded: Boolean) {
        turnExpansionOverrides[key] = expanded
    }

    /**
     * 思考过程展开态的手动选择：key = 助手消息 id。与 [toolExpansionOverrides] 同款（进程内存、不落盘），
     * 使思考卡片划出视口回收、切页返回后仍保持展开/收起。
     */
    val reasoningExpansionOverrides = mutableStateMapOf<String, Boolean>()
    val reasoningScrollStates: MutableMap<String, androidx.compose.foundation.lazy.LazyListState> =
        object : LinkedHashMap<String, androidx.compose.foundation.lazy.LazyListState>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, androidx.compose.foundation.lazy.LazyListState>?
            ): Boolean = size > MAX_REASONING_SCROLL_STATES
        }

    /** 记录一次思考卡片的展开/收起。 */
    fun setReasoningExpanded(messageId: String, expanded: Boolean) {
        reasoningExpansionOverrides[messageId] = expanded
    }

    /** 思考过程耗时（毫秒）：key = 助手消息 id。记录流式思考的实际耗时，供落库后的卡片展示一位小数秒数。 */
    val reasoningDurations = mutableStateMapOf<String, Long>()

    fun loadMoreMessages() {
        val ext = _activeExternalSession.value
        if (ext != null) {
            loadMoreExternalMessages(ext)
            return
        }
        val sid = _currentSessionId.value ?: return
        val state = messagesState.value
        if (state.sessionId != sid || !state.loaded || !state.hasMore) return
        val currentLimit = _messageLimit.value[sid] ?: defaultLimit
        if (currentLimit >= maxMessageLimit) return
        if (loadedMessageLimits[sid] != currentLimit) return
        // 按当前上限的一定比例递增：一轮长过程折叠后可见项很少，定步长 30 条要连续补载很多次才能翻过它。
        // 单次步长封顶 90：每次补载都要重查、重转换并重建列表，步长随上限无界增长会让单次卡顿越来越长。
        _messageLimit.value = _messageLimit.value +
            (sid to (currentLimit + (currentLimit / 2).coerceIn(30, 90)).coerceAtMost(maxMessageLimit))
    }

    /** 容器初始化实时进度（解压/部署/装包），AI 页底部气泡展示。 */
    val containerInit: StateFlow<ContainerInitState> = containerEngine.initProgress

    private data class PendingFollowSession(
        val ref: WorkspaceRef,
        val workspacePath: String,
        val sessionId: String,
        val messageId: String?
    )

    @Volatile
    private var pendingFollowSession: PendingFollowSession? = null

    /** 组内新建：切区落地后再创建会话，避免用旧工作区路径落库。 */
    @Volatile
    private var pendingNewSessionWorkspace: Pair<WorkspaceRef, String>? = null

    fun prepareFollowSession(workspaceRef: WorkspaceRef, workspacePath: String, sessionId: String, messageId: String? = null) {
        if (workspacePath.isBlank() || sessionId.isBlank()) return
        pendingNewSessionWorkspace = null
        val focus = _workspaceFocus.value
        if (focus.path == workspacePath && focus.ref == workspaceRef) {
            pendingFollowSession = null
            selectSession(sessionId)
            if (messageId != null) revealChatMessage(sessionId, messageId)
            return
        }
        pendingFollowSession = PendingFollowSession(workspaceRef, workspacePath, sessionId, messageId)
        leaveExternalSessionForLocalSwitch()
    }

    fun prepareNewSessionInWorkspace(workspaceRef: WorkspaceRef, workspacePath: String) {
        if (workspacePath.isBlank()) return
        pendingFollowSession = null
        val focus = _workspaceFocus.value
        if (focus.ref == workspaceRef && focus.path == workspacePath) {
            newSession()
            return
        }
        pendingNewSessionWorkspace = workspaceRef to workspacePath
        leaveExternalSessionForLocalSwitch()
    }

    /** 若当前选中的本地会话已在会话管理页被删除或移走，切到当前工作区其余会话或补建空会话。 */
    fun ensureCurrentSessionStillInWorkspace() = viewModelScope.launch {
        if (_activeExternalSession.value != null) return@launch
        val focus = _workspaceFocus.value
        val ref = focus.ref ?: return@launch
        if (focus.path.isBlank()) return@launch
        val curId = _currentSessionId.value
        if (curId != null) {
            val cur = sessionUseCase.getSessionById(curId)
            val scope = currentQueryScope()
            if (cur != null && scope != null && scope.belongsTo(cur, ref, focus.path)) return@launch
        }
        val nextId = workspaceSessionsSnapshot(focus).firstOrNull { it.parentId == null }?.id
            ?: createAndUpsertSession(ref, focus.path)
        updateSelectedSessionId(nextId)
    }

    private data class WorkspaceFocus(val ref: WorkspaceRef?, val path: String)

    private val _workspaceFocus = MutableStateFlow(WorkspaceFocus(null, ""))
    private val _currentWorkspaceModel = MutableStateFlow<Workspace?>(null)
    private val _currentWorkspace = MutableStateFlow("")

    private fun applyCurrentWorkspace(workspace: Workspace) {
        val focus = WorkspaceFocus(workspace.ref, workspace.path)
        if (_workspaceFocus.value == focus && _currentWorkspaceModel.value?.ref == workspace.ref) return
        updateSelectedSessionId(null)
        _isLoadingSessions.value = true
        _currentWorkspaceModel.value = workspace
        _workspaceFocus.value = focus
        _currentWorkspace.value = workspace.path
        // 搜索限定当前后端可见工作区；切区后旧结果无意义。
        _chatSearchQuery.value = ""
    }

    /** 切后端期间 current 会短暂为 null：清空焦点，避免把旧路径套到新后端上读文件。 */
    private fun clearCurrentWorkspace() {
        if (_workspaceFocus.value.path.isBlank() && _currentWorkspaceModel.value == null) return
        updateSelectedSessionId(null)
        _isLoadingSessions.value = true
        _currentWorkspaceModel.value = null
        _workspaceFocus.value = WorkspaceFocus(null, "")
        _currentWorkspace.value = ""
        _chatSearchQuery.value = ""
    }

    private data class WorkspaceQueryScope(
        val instanceId: String,
        val workspaceIds: List<String>,
        /** 仅包含在当前后端内 path 唯一的工作区，legacy 记录可无歧义归属。 */
        val legacyPaths: List<String>
    )

    private fun buildQueryScope(workspaces: List<Workspace>, focus: WorkspaceFocus): WorkspaceQueryScope? {
        val instanceId = focus.ref?.backendInstanceId
            ?: workspaces.firstOrNull()?.ref?.backendInstanceId
            ?: return null
        val visible = workspaces.filter { it.ref.backendInstanceId == instanceId }
        if (visible.isEmpty()) return null
        return WorkspaceQueryScope(
            instanceId = instanceId,
            workspaceIds = visible.map { it.id }.distinct(),
            legacyPaths = visible.groupBy { it.path }.filterValues { it.size == 1 }.keys.toList()
        )
    }

    private fun currentQueryScope(): WorkspaceQueryScope? =
        buildQueryScope(workspaceRepository.workspaces.value, _workspaceFocus.value)

    private fun WorkspaceQueryScope.belongsTo(
        entity: ChatSessionEntity,
        ref: WorkspaceRef?,
        path: String
    ): Boolean = (ref != null && entity.workspaceRef == ref) ||
        (entity.backendInstanceId == null && entity.workspaceId == null &&
            entity.workspacePath == path && path in legacyPaths)

    private fun WorkspaceQueryScope.legacyIn(): List<String> = legacyPaths.ifEmpty { listOf(LEGACY_NONE_PATH) }

    /** 当前后端可见工作区的根会话快照，供启动/切区选择最近、空会话。 */
    private suspend fun workspaceSessionsSnapshot(focus: WorkspaceFocus): List<ChatSessionEntity> {
        val scope = buildQueryScope(workspaceRepository.workspaces.value, focus) ?: return emptyList()
        return chatSessionDao.getAllSessionsByBackendWorkspacesOnce(
            scope.instanceId,
            scope.workspaceIds,
            scope.legacyIn()
        ).filter { it.parentId == null && scope.belongsTo(it, focus.ref, focus.path) }
    }

    /** 指定会话是否属于目标工作区（根/子代理均可）；legacy 仅在路径无歧义时通过。 */
    private suspend fun sessionInWorkspace(focus: WorkspaceFocus, sessionId: String): ChatSessionEntity? {
        val scope = buildQueryScope(workspaceRepository.workspaces.value, focus) ?: return null
        val entity = chatSessionDao.getById(sessionId) ?: return null
        return entity.takeIf { scope.belongsTo(it, focus.ref, focus.path) }
    }

    /** 每个工作区首次进入时回收多余空会话；避免重复扫描覆盖运行中的新会话。 */
    private val recycledWorkspaceKeys = mutableSetOf<String>()

    /** 当前后端所有可见工作区的会话（root + 子代理）。 */
    private val backendSessionEntities: StateFlow<List<ChatSessionEntity>> =
        combine(workspaceRepository.workspaces, _workspaceFocus) { workspaces, focus ->
            buildQueryScope(workspaces, focus)
        }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) flowOf(emptyList())
                else chatSessionDao.getAllSessionsByBackendWorkspaces(
                    scope.instanceId,
                    scope.workspaceIds,
                    scope.legacyIn()
                )
            }
            .onEach { _isLoadingSessions.value = false }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** 侧边栏按当前执行后端的工作区分组，组内为根会话。 */
    val workspaceSessionGroups: StateFlow<List<WorkspaceSessionGroup>> =
        combine(
            workspaceRepository.workspaces,
            _workspaceFocus,
            backendSessionEntities
        ) { workspaces, focus, entities ->
            val scope = buildQueryScope(workspaces, focus)
            val roots = entities.filter { it.parentId == null }
            val focusInstance = focus.ref?.backendInstanceId
            val visibleWorkspaces = if (focusInstance == null) workspaces
            else workspaces.filter { it.ref.backendInstanceId == focusInstance }
            visibleWorkspaces.sortedWith(
                compareBy<Workspace> { it.name.lowercase() }.thenBy { it.id }
            ).map { ws ->
                WorkspaceSessionGroup(
                    ref = ws.ref,
                    name = ws.name,
                    path = ws.path,
                    type = ws.type,
                    available = ws.available,
                    sessions = if (scope == null) emptyList() else roots
                        .filter { scope.belongsTo(it, ws.ref, ws.path) }
                        .map { it.toDomain() }
                )
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val sessions: StateFlow<List<ChatSession>> =
        combine(workspaceSessionGroups, _workspaceFocus) { groups, focus ->
            groups.firstOrNull { it.ref == focus.ref }?.sessions.orEmpty()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * 所有根会话的子代理，按父会话 id 分组，供侧边栏会话行就地展开。
     * 查询覆盖当前后端所有可见工作区，一次读完避免逐行订阅。
     */
    val subSessionsByParent: StateFlow<Map<String, List<ChatSession>>> =
        backendSessionEntities.map { list ->
            list.filter { it.parentId != null }
                .groupBy({ it.parentId!! }, { it.toDomain() })
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    // ── 聊天记录全局搜索（限当前后端可见工作区）──
    private val _chatSearchQuery = MutableStateFlow("")
    val chatSearchQuery: StateFlow<String> = _chatSearchQuery.asStateFlow()

    /** 待定位的消息（会话 id to 消息 id）；聊天页滚动到位或确认无法定位后消费清除。 */
    private val _pendingScrollMessage = MutableStateFlow<Pair<String, String>?>(null)
    val pendingScrollMessage: StateFlow<Pair<String, String>?> = _pendingScrollMessage.asStateFlow()

    /**
     * 搜索状态：当前后端可见工作区与关键词变化时防抖后查询，命中映射为带片段的 UI 模型。
     * 查询走 IO 调度器，避免 LIKE 全表扫描卡住主线程。
     */
    val chatSearchState: StateFlow<ChatSearchState> =
        combine(
            workspaceRepository.workspaces,
            _workspaceFocus,
            _chatSearchQuery
        ) { workspaces, focus, query -> Triple(workspaces, focus, query) }
            .debounce(chatSearchDebounceMs)
            .flatMapLatest { (workspaces, focus, query) ->
                val keyword = query.trim()
                val scope = buildQueryScope(workspaces, focus)
                if (scope == null || keyword.isEmpty()) {
                    flowOf(ChatSearchState(query = query))
                } else {
                    flow {
                        emit(ChatSearchState(query = query, loading = true))
                        val hits = withContext(Dispatchers.IO) {
                            agentMessageDao.searchInBackendWorkspaces(
                                scope.instanceId,
                                scope.workspaceIds,
                                scope.legacyIn(),
                                escapeLike(keyword),
                                chatSearchLimit
                            ).map { m ->
                                ChatSearchHit(
                                    sessionId = m.sessionId,
                                    sessionTitle = m.sessionTitle,
                                    messageId = m.messageId,
                                    snippet = buildSnippet(m.content, keyword),
                                    timestamp = m.timestamp,
                                    workspaceRef = m.backendInstanceId?.let { backend ->
                                        m.workspaceId?.let { workspaceId -> WorkspaceRef(backend, workspaceId) }
                                    },
                                    workspacePath = m.workspacePath
                                )
                            }
                        }
                        emit(ChatSearchState(query = query, hits = hits))
                    }
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, ChatSearchState())

    fun updateChatSearchQuery(query: String) {
        _chatSearchQuery.value = query
    }

    fun clearChatSearch() {
        _chatSearchQuery.value = ""
        _pendingScrollMessage.value = null
    }

    private fun revealChatMessage(sessionId: String, messageId: String) = viewModelScope.launch {
        val needed = withContext(Dispatchers.IO) {
            val message = agentMessageDao.getMessageById(messageId)?.takeIf { it.sessionId == sessionId }
                ?: return@withContext null
            agentMessageDao.countMessagesFromTimestamp(sessionId, message.timestamp) + messageLimitMargin
        } ?: return@launch
        if (_currentSessionId.value != sessionId) return@launch
        val current = _messageLimit.value[sessionId] ?: defaultLimit
        if (needed > current) {
            _messageLimit.value = _messageLimit.value +
                (sessionId to needed.coerceAtMost(maxMessageLimit))
        }
        _pendingScrollMessage.value = sessionId to messageId
    }

    fun consumePendingScroll() {
        _pendingScrollMessage.value = null
    }

    /**
     * 从右侧导航条跳到某条用户消息：先把分页上限抬到足以包含它，再登记待定位消息。
     * 与搜索跳转同一条路径，因此目标消息在尚未加载的历史里也能一次到位。
     */
    fun openNavigationAnchor(messageId: String, timestamp: Long) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val needed = withContext(Dispatchers.IO) {
                agentMessageDao.countMessagesFromTimestamp(sid, timestamp)
            } + messageLimitMargin
            val current = _messageLimit.value[sid] ?: defaultLimit
            if (needed > current) {
                _messageLimit.value = _messageLimit.value + (sid to needed.coerceAtMost(maxMessageLimit))
            }
            _pendingScrollMessage.value = sid to messageId
        }
    }

    /** 转义 LIKE 通配符，配合 SQL 里的 ESCAPE '!'（转义字符本身需最先处理）。 */
    private fun escapeLike(raw: String): String =
        raw.replace("!", "!!").replace("%", "!%").replace("_", "!_")

    /** 以命中词为中心截取片段：折叠换行空白，两端按需加省略号；未命中时退回开头一段。 */
    private fun buildSnippet(content: String, keyword: String): String {
        val flat = content.replace(Regex("\\s+"), " ").trim()
        val index = flat.indexOf(keyword, ignoreCase = true)
        if (index < 0) return flat.take(snippetContext * 2)
        val start = (index - snippetContext).coerceAtLeast(0)
        val end = (index + keyword.length + snippetContext).coerceAtMost(flat.length)
        return buildString {
            if (start > 0) append('\u2026')
            append(flat, start, end)
            if (end < flat.length) append('\u2026')
        }
    }

    val fileBrowse = FileBrowseController(
        context = context,
        fileAccess = fileAccess,
        fileChangeHub = fileChangeHub,
        containerSettingsRepository = containerSettingsRepository,
        executionModeHolder = executionModeHolder,
        containerOsDetector = containerOsDetector,
        currentWorkspaceModel = _currentWorkspaceModel,
        scope = viewModelScope
    )

    val expandedPaths: StateFlow<Set<String>> get() = fileBrowse.expandedPaths
    val expandingPath: StateFlow<String?> get() = fileBrowse.expandingPath
    val fileOpPaths: StateFlow<Set<String>> get() = fileBrowse.fileOpPaths
    val browseState: StateFlow<FileBrowseState> get() = fileBrowse.browseState
    val browseClipboard: StateFlow<BrowseClipboard?> get() = fileBrowse.browseClipboard
    val pasteConflict: StateFlow<Pair<String, String>?> get() = fileBrowse.pasteConflict

    fun refreshBrowse() = fileBrowse.refreshBrowse()

    fun addLocalFolder(uri: Uri, onResult: (Boolean) -> Unit) = fileBrowse.addLocalFolder(uri, onResult)

    fun removeLocalFolder(hostPath: String) = fileBrowse.removeLocalFolder(hostPath)

    fun toggleExpand(path: String) = fileBrowse.toggleExpand(path)

    fun createBrowseFile(parent: String, name: String, onResult: (Boolean) -> Unit) =
        fileBrowse.createBrowseFile(parent, name, onResult)

    fun createBrowseFolder(parent: String, name: String, onResult: (Boolean) -> Unit) =
        fileBrowse.createBrowseFolder(parent, name, onResult)

    fun renameBrowseEntry(path: String, newName: String, onResult: (Boolean) -> Unit) =
        fileBrowse.renameBrowseEntry(path, newName, onResult)

    fun deleteBrowseEntry(path: String, onResult: (Boolean) -> Unit) =
        fileBrowse.deleteBrowseEntry(path, onResult)

    fun copyBrowseEntry(path: String, name: String) = fileBrowse.copyBrowseEntry(path, name)

    fun cutBrowseEntry(path: String, name: String) = fileBrowse.cutBrowseEntry(path, name)

    fun clearBrowseClipboard() = fileBrowse.clearBrowseClipboard()

    fun pasteBrowseEntry(targetDir: String, onResult: (Boolean) -> Unit) =
        fileBrowse.pasteBrowseEntry(targetDir, onResult)

    fun pasteBrowseEntryOverwrite() = fileBrowse.pasteBrowseEntryOverwrite()

    fun clearPasteConflict() = fileBrowse.clearPasteConflict()

    fun uploadBrowseFiles(targetDir: String, uris: List<Uri>, onResult: (Boolean) -> Unit) =
        fileBrowse.uploadBrowseFiles(targetDir, uris, onResult)

    fun uploadBrowseFolder(targetDir: String, treeUri: Uri, onResult: (Boolean) -> Unit) =
        fileBrowse.uploadBrowseFolder(targetDir, treeUri, onResult)

    /**
     * 当前会话完整信息（根会话与子会话通用；null 表示尚未解析出会话）。
     */
    val currentSessionState: StateFlow<ChatSession?> = combine(
        _currentSessionId,
        _activeExternalSession
    ) { id, ext -> id to ext }
        .flatMapLatest { (id, ext) ->
            when {
                ext != null -> flowOf(ExternalSessionUiMapper.toChatSession(ext, context.getString(R.string.storage_untitled_session)))
                id == null -> flowOf(null)
                else -> chatSessionDao.getByIdFlow(id).map { it?.toDomain() }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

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
    val autoExpandReasoning: StateFlow<Boolean> = generalSettingsRepository.autoExpandReasoningFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** 当前会话绑定的 providerId/model（null 表示未绑定，回退全局 active provider）。 */
    val currentSessionProviderModel: StateFlow<Pair<String?, String?>> = currentSessionState
        .map { session ->
            (session?.providerId ?: "") to (session?.model ?: "")
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Pair(null, null))

    /**
     * 当前会话的消息状态：Room/AgentMessageDao 分页流。
     */
    val messagesState: StateFlow<ChatMessagesState> = combine(
        _currentSessionId,
        _messageLimit,
        _activeExternalSession,
        _externalMessagesState
    ) { id, limitMap, ext, extState ->
        Triple(id, limitMap[id] ?: defaultLimit, if (ext != null) extState else null)
    }
        .flatMapLatest { (id, limit, extState) ->
            if (extState != null) {
                flowOf(extState)
            } else if (id == null) {
                flowOf(ChatMessagesState(null, emptyList(), loaded = false))
            } else {
                agentMessageDao.getMessagesBySessionPaged(id, limit).map { list ->
                    ChatMessagesState(
                        sessionId = id,
                        messages = list.asSequence()
                            .filterNot {
                                it.role == MessageRole.ASSISTANT.name &&
                                    !it.content.hasVisibleContent() &&
                                    it.reasoning.isNullOrEmpty()
                            }
                            .map { entity -> entity.toUIMessage() }
                            .toList(),
                        loaded = true,
                        hasMore = list.size >= limit && limit < maxMessageLimit,
                        isLoadingMore = false,
                        limit = limit
                    )
                }.flowOn(Dispatchers.Default)
                    .onEach { loadedMessageLimits[id] = limit }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatMessagesState(null, emptyList(), loaded = false))

    /**
     * 当前会话的全部用户消息（轻量投影，按时间正序），供聊天区右侧导航条使用。
     *
     * 导航条要能跳到会话任意一轮，而 [messagesState] 只装当前分页内的消息，
     * 靠它算会在刚打开会话时只看到最新几条、要手动上滑补载才补齐。
     * 这里只取 id / timestamp / content，不把历史正文一并读进内存；外部会话源不走 Room，返回空。
     */
    val navigationAnchors: StateFlow<List<UserMessageAnchor>> = combine(
        _currentSessionId,
        _activeExternalSession
    ) { id, ext -> if (ext != null) null else id }
        .flatMapLatest { id ->
            if (id == null) flowOf(emptyList()) else agentMessageDao.getUserMessageAnchors(id)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())


    val runningTool: StateFlow<List<RunningToolOutput>> = combine(_currentSessionId, agentRunManager.runningTools) { id, tools ->
        if (id == null) emptyList() else tools[id]?.values?.toList() ?: emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val preparingTool: StateFlow<String?> = combine(_currentSessionId, agentRunManager.preparingTools) { id, tools ->
        if (id == null) null else tools[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val contextUsages: StateFlow<Map<String, AgentEvent.ContextUsage>> = agentRunManager.contextUsages
    val rewindContextUsages = agentRunManager.rewindContextUsages

    val llmCallEvents: SharedFlow<LlmCallEvent> = agentRunManager.llmCallEvents

    val isCompacting: StateFlow<Boolean> = combine(_currentSessionId, agentRunManager.compactingSessions) { id, compacting ->
        compacting[id] == true
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val streamingAssistant: StateFlow<StreamingAssistantMessage?> = combine(
        _currentSessionId, agentRunManager.streamingAssistants
    ) { id, assistants ->
        if (id == null) null else assistants[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun acknowledgeRenderedAssistant(sessionId: String, messageId: String) {
        agentRunManager.acknowledgeRenderedAssistant(sessionId, messageId)
    }

    val retryState: StateFlow<RetryState?> = combine(_currentSessionId, agentRunManager.retryStates) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val requestQueueState: StateFlow<RequestQueueState?> = combine(
        _currentSessionId, agentRunManager.requestQueueStates
    ) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** 当前会话是否处于「已点停止、上一轮仍在收尾」的真空期。 */
    val isCancelling: StateFlow<Boolean> = combine(
        _currentSessionId, agentRunManager.cancellingSessions
    ) { id, sessions ->
        id != null && id in sessions
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val keySwitchState: StateFlow<KeySwitchState?> = combine(_currentSessionId, agentRunManager.keySwitchStates) { id, states ->
        if (id == null) null else states[id]
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val pendingToolPermission = toolPermissionManager.pendingRequest

    /** 当前展示的授权弹窗所属会话标题（多会话并行时供弹窗标注归属）。会话不存在时回退空串。 */
    val pendingToolPermissionSessionTitle: StateFlow<String> = combine(
        toolPermissionManager.pendingRequest,
        sessions,
        subSessionsByParent
    ) { req, roots, subs ->
        val sid = req?.sessionId.orEmpty()
        if (sid.isBlank()) return@combine ""
        val title = roots.firstOrNull { it.id == sid }?.title
            ?: subs.values.asSequence().flatten().firstOrNull { it.id == sid }?.title
        title.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** 当前展示的计划审批面板所属会话标题（多会话并行时供面板标注归属，避免批错会话）。 */
    val pendingPlanApprovalSessionTitle: StateFlow<String> = combine(
        planApprovalManager.pendingApproval,
        sessions,
        subSessionsByParent
    ) { req, roots, subs ->
        val sid = req?.sessionId.orEmpty()
        if (sid.isBlank()) return@combine ""
        val title = roots.firstOrNull { it.id == sid }?.title
            ?: subs.values.asSequence().flatten().firstOrNull { it.id == sid }?.title
        title.orEmpty()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    /** 正在等待用户授权的会话 id 集合，供侧边栏会话行点亮橙色指示灯。 */
    val awaitingPermissionSessionIds: StateFlow<Set<String>> = toolPermissionManager.awaitingSessionIds

    val pendingUserQuestion = askUserQuestionManager.pendingQuestion

    /** 插件外部会话中等待用户回答的结构化问题；页面按当前外部会话 id 过滤展示。 */
    val externalPendingQuestions: StateFlow<List<PendingExternalQuestion>> =
        externalSessionQuestionService.pendingQuestions

    val queuedRequests: StateFlow<List<QueuedRequest>> = combine(_currentSessionId, agentRunManager.queuedRequests) { id, queues ->
        if (id == null) emptyList() else queues[id] ?: emptyList()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val pendingPlanApproval: StateFlow<PlanApprovalRequest?> = planApprovalManager.pendingApproval

    /** 当前正阻塞等待用户审批的会话 id 集合（工具授权 / 提问 / 退出计划审批）。 */
    val approvalSessionIds: StateFlow<Set<String>> = combine(
        awaitingPermissionSessionIds,
        askUserQuestionManager.pendingQuestion,
        planApprovalManager.pendingApproval
    ) { awaiting, question, plan ->
        buildSet {
            addAll(awaiting)
            question?.sessionId?.takeIf { it.isNotBlank() }?.let { add(it) }
            plan?.sessionId?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** 是否有正在运行、可被打断的 agent 任务。 */
    val isRunning: Boolean get() {
        val sid = _currentSessionId.value ?: return false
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
        val scope = currentQueryScope()
            ?: buildQueryScope(workspaceRepository.workspaces.value, WorkspaceFocus(ref, workspacePath))
            ?: return false
        val ids = backendSessionEntities.value
            .filter { scope.belongsTo(it, ref, workspacePath) }
            .map { it.id }
        if (ids.any { agentRunManager.isSessionRunning(it) }) return true
        if (ids.any { it in agentRunManager.runningCommandSessions.value }) return true
        if (ids.any { agentRunManager.queuedRequests.value[it].orEmpty().isNotEmpty() }) return true
        if (terminalSessionManager.tabs.value.any { it.workspaceRef == ref }) return true
        return remoteTerminalSessionManager.tabs.value.any { it.workspaceRef == ref }
    }

    private companion object {
        const val TAG = "AIAgentViewModel"
        const val MAX_CACHED_TURN_KEY_SESSIONS = 8
        const val MAX_REASONING_SCROLL_STATES = 24

        /** 空 legacy 列表的占位路径，避免 Room 生成空 IN 列表。 */
        const val LEGACY_NONE_PATH = "\u0000"
    }

    init {
        // 当前工作区以 WorkspaceRepository 为唯一来源；同一实例内切区只换焦点，不重建 VM。
        viewModelScope.launch {
            workspaceRepository.current.collect { workspace ->
                if (workspace == null) {
                    if (restoreSavedSessionConfigured) clearCurrentWorkspace() else pendingInitialWorkspace = null
                    return@collect
                }
                if (!restoreSavedSessionConfigured) {
                    pendingInitialWorkspace = workspace
                } else {
                    applyCurrentWorkspace(workspace)
                }
            }
        }

        // 冷启动收尾：上次进程被杀时残留的「执行中」工具回填为「已中断」。在后台执行，不阻塞首屏与会话展示。
        viewModelScope.launch(Dispatchers.IO) {
            sessionUseCase.initColdStartCleanup()
        }

        // 启动与工作区切换时重新扫描技能（项目级技能随工作区变化），刷新 `/` 命令菜单。
        viewModelScope.launch {
            _currentWorkspace.collect { slashCommandRegistry.refresh() }
        }

        // 外部会话源刷新可能移除摘要或改变 backend/workspace：尽早停掉被动订阅，不触碰本机轮次与历史。
        viewModelScope.launch {
            externalSessionStore.groups.collect { groups ->
                val active = _activeExternalSession.value ?: return@collect
                val current = groups.asSequence()
                    .flatMap { it.sessions.asSequence() }
                    .firstOrNull { it.id == active.id }
                if (!isExternalSessionBound(active, current)) {
                    externalWatchJob?.cancel()
                    externalWatchJob = null
                    externalWatchState?.invalidate()
                }
            }
        }

        // 本机外部轮次启动时立即取消空闲长流，不等下一块；结束后由 onFinished 重取快照并重接。
        viewModelScope.launch {
            agentRunManager.agentStates.collect {
                val active = _activeExternalSession.value ?: return@collect
                if (!agentRunManager.isSessionRunning(active.id)) return@collect
                if (externalWatchJob?.isActive == true) {
                    externalWatchJob?.cancel()
                    externalWatchJob = null
                    externalWatchState?.invalidate()
                }
            }
        }

        viewModelScope.launch {
            _workspaceFocus.collectLatest { focus ->
                val path = focus.path
                val ref = focus.ref ?: return@collectLatest
                if (path.isBlank()) return@collectLatest
                _activeExternalSession.value = null
                externalLoadJob?.cancel()
                externalWatchJob?.cancel()
                externalWatchJob = null
                externalWatchState?.invalidate()
                externalWatchState = null
                val roots = workspaceSessionsSnapshot(focus)
                val pending = pendingFollowSession?.takeIf {
                    it.workspacePath == path && it.ref == ref
                }
                val pendingNew = pendingNewSessionWorkspace?.takeIf { it.first == ref && it.second == path }
                val pendingSession = pending?.sessionId?.let { sessionInWorkspace(focus, it) }
                if (pending != null) pendingFollowSession = null
                if (pendingNew != null) pendingNewSessionWorkspace = null
                val recent = roots.maxByOrNull { it.updatedAt }
                // Activity 被回收重建时，若原会话仍在运行，优先回到它，而不是跳去新会话。
                val saved = sessionSelectionStore.load()
                val savedId = saved.first?.takeIf { saved.second == path }?.takeIf { id ->
                    sessionInWorkspace(focus, id) != null
                }
                val pendingSessionId = pendingSession?.id
                val restoreSavedSession = restoreSavedSessionOnInitialWorkspace
                restoreSavedSessionOnInitialWorkspace = false
                val savedSessionRunning = savedId?.let(agentRunManager::isSessionRunning) == true
                val startupSessionMode = if (
                    pendingSessionId == null && pendingNew == null &&
                    !(restoreSavedSession && savedId != null) && !savedSessionRunning
                ) {
                    generalSettingsRepository.startupSessionMode()
                } else {
                    null
                }
                val emptyRecentSessionId = recent?.id?.takeIf {
                    startupSessionMode == StartupSessionMode.NEW_SESSION && sessionUseCase.isSessionEmpty(it)
                }
                val targetId = if (pendingNew != null) {
                    mcpManager.reconnectUnconnectedAsync()
                    val newId = createAndUpsertSession(ref, path)
                    pluginObservations.sessionCreated(newId, source = "user", workspaceRef = ref)
                    newId
                } else {
                    resolveStartupSessionId(
                        pendingSessionId = pendingSessionId,
                        savedSessionId = savedId,
                        restoreSavedSession = restoreSavedSession,
                        savedSessionRunning = savedSessionRunning,
                        recentSessionId = recent?.id,
                        emptyRecentSessionId = emptyRecentSessionId,
                        startupSessionMode = startupSessionMode
                    ) ?: createAndUpsertSession(ref, path)
                }
                updateSelectedSessionId(targetId)
                if (targetId == pendingSessionId) pending?.messageId?.let { revealChatMessage(targetId, it) }

                // 空会话回收每个工作区首次进入时执行一次；删除前重查 busy 家族与消息，避免刮掉刚开始执行的会话。
                val staleEmptyIds = if (recycledWorkspaceKeys.add(ref.stableKey)) {
                    roots.filter { it.id != targetId && !agentMessageDao.hasMessages(it.id) }.map { it.id }
                } else {
                    emptyList()
                }
                if (staleEmptyIds.isNotEmpty()) {
                    launch(Dispatchers.IO) {
                        staleEmptyIds.forEach { id ->
                            val family = listOf(id) + chatSessionDao.getSubSessionsByParentOnce(id).map { it.id }
                            val busy = family.any { sessionId ->
                                agentRunManager.isSessionRunning(sessionId) ||
                                    sessionId in agentRunManager.runningCommandSessions.value ||
                                    agentRunManager.queuedRequests.value[sessionId].orEmpty().isNotEmpty()
                            }
                            if (!busy && !agentMessageDao.hasMessages(id)) {
                                sessionUseCase.deleteSession(id)
                            }
                        }
                    }
                }
            }
        }

        // 记住当前会话：Activity 被回收重建后按它恢复。
        viewModelScope.launch {
            combine(_currentSessionId, _currentWorkspace) { id, ws -> id to ws }
                .collect { (id, ws) ->
                    if (id != null && ws.isNotBlank()) {
                        sessionSelectionStore.save(id, ws)
                    }
                }
        }

        // 运行器已接管执行与通知订阅；聊天页只转发 UI 请求、承接运行态里的 UI 副作用。
        agentRunManager.start()
        viewModelScope.launch {
            agentRunManager.uiRequests.collect { request -> handleUiRequest(request) }
        }
        viewModelScope.launch {
            agentRunManager.reasoningDurationEvents.collect { event ->
                reasoningDurations[event.messageId] = event.durationMs
            }
        }
    }

    /** 消费来自运行器/外部的会话 UI 请求：发送/停止由运行器处理，切会话/写草稿/删除仍由聊天页执行。 */
    private suspend fun handleUiRequest(request: AgentChatRequest) {
        when (request) {
            is AgentChatRequest.Select -> selectSession(request.sessionId)
            is AgentChatRequest.SetDraft -> {
                val target = request.sessionId ?: _currentSessionId.value ?: ensureSession()
                if (target.isBlank() || sessionUseCase.getSessionById(target) == null) return
                updateSelectedSessionId(target)
                val next = if (request.append) {
                    val existing = _inputDrafts.value[target].orEmpty()
                    if (existing.isBlank()) request.text else existing.trimEnd() + "\n\n" + request.text
                } else {
                    request.text
                }
                updateInputDraft(next)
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
        val ext = _activeExternalSession.value
        if (ext != null && (targetSessionId == null || targetSessionId == ext.id)) {
            if (agentRunManager.isSessionRunning(ext.id)) {
                return EnqueueAgentRequestResult.ExternalSessionBusy
            }
            if ((inputImages.isNotEmpty() || inputAttachments.isNotEmpty()) &&
                !externalWorkflowSupportsAttachments(ext)
            ) {
                return EnqueueAgentRequestResult.AttachmentsUnsupported
            }
            sendExternalTurn(ext, request, modelRequest, projectRoot, inputImages, inputAttachments)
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
            targetSessionId = targetSessionId ?: _currentSessionId.value
        )
        return EnqueueAgentRequestResult.Accepted
    }

    /** 外部会话所选工作流是否接收附件；内建工作流支持图片，插件工作流按清单能力协商。 */
    private fun externalWorkflowSupportsAttachments(session: ExternalSessionSummary): Boolean {
        val workflowId = session.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return true
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return false
        return descriptor.pluginId == null || descriptor.capabilities.attachments
    }

    /** 当前会话是否选中了声明附件能力的插件工作流；用于选择器改走 App 私有草稿缓存。 */
    fun currentSessionUsesPluginAttachmentWorkflow(): Boolean {
        val ext = _activeExternalSession.value
        val workflowId = ext?.workflowId ?: currentSessionState.value?.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return false
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return false
        return descriptor.pluginId != null && descriptor.capabilities.attachments
    }

    /** 当前本地会话明确选中了不支持附件的插件工作流时，在入队前拒绝以保留草稿。 */
    private fun currentSessionRejectsAttachments(): Boolean {
        if (_activeExternalSession.value != null) return false
        val workflowId = currentSessionState.value?.workflowId
        if (workflowId.isNullOrBlank() || workflowId == AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID) return false
        val descriptor = workflowRegistry.findDescriptor(workflowId) ?: return true
        return descriptor.pluginId != null && !descriptor.capabilities.attachments
    }

    /** 从当前会话队列移除指定条目（队列面板删除按钮）。 */
    fun removeQueuedRequest(id: String) {
        _currentSessionId.value?.let { agentRunManager.removeQueuedRequest(it, id) }
    }

    /** 调整当前会话队列条目的顺序（队列面板拖拽排序）。 */
    fun moveQueuedRequest(fromIndex: Int, toIndex: Int) {
        _currentSessionId.value?.let { agentRunManager.moveQueuedRequest(it, fromIndex, toIndex) }
    }

    /** 编辑当前会话队列条目的文本（队列面板编辑）。 */
    fun updateQueuedRequest(id: String, newText: String) {
        _currentSessionId.value?.let { agentRunManager.updateQueuedRequest(it, id, newText) }
    }

    /**
     * 把当前会话队列中某条消息立即插入正在运行的轮次：从队列移除，转成用户插话通知交给
     * 运行器的统一分发——忙碌时搭车注入本批工具结果，空闲时作为新一轮用户消息发送。
     */
    fun interjectQueuedRequest(id: String) {
        _currentSessionId.value?.let { agentRunManager.interjectQueuedRequest(it, id) }
    }

    fun resolveToolPermission(id: String, choice: PermissionChoice) {
        toolPermissionManager.resolve(id, choice)
    }

    fun resolveUserQuestion(id: String, answer: UserQuestionAnswer) {
        askUserQuestionManager.resolve(id, answer)
    }

    fun resolveExternalQuestion(id: String, answer: UserQuestionAnswer): Boolean {
        val selectedSessionId = _activeExternalSession.value?.id ?: return false
        return externalSessionQuestionService.resolve(id, selectedSessionId, answer)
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
        val sessionId = _currentSessionId.value ?: return
        stopAgentSession(sessionId)
    }

    /**
     * 停止指定会话的 AI 任务（子代理停止/用户手动停止共用）。
     * 取消 job 并把未完成的流式内容落库为「已停止」；队列下一条照常执行。
     */
    fun stopAgentSession(sessionId: String) {
        agentRunManager.stopAgentSession(sessionId)
    }

    // region 会话管理

    /**
     * 清掉一个会话的全部运行时状态（并发名额、通知队列、待发请求、job、流式/工具占位）。
     * UI 删除与 task(action="del") 共用的收尾：不清的话，取消中 job 的 finally 会对着
     * 已删除的会话补送通知或执行队列下一条——白烧一轮 LLM、往不存在的会话落孤儿消息。
     */
    private fun clearSessionRuntimeState(sessionId: String) {
        agentRunManager.clearSessionRuntimeState(sessionId)
        _inputDrafts.value = _inputDrafts.value - sessionId
        draftPrefs.edit().remove(sessionId).apply()
        _attachmentDrafts.value = _attachmentDrafts.value - sessionId
        attachmentDraftPrefs.edit().remove(sessionId).apply()
    }

    /** 新建会话；工作区里已有空会话时直接切过去复用（当前会话为空则优先），避免堆积空会话。 */
    fun newSession() = viewModelScope.launch {
        leaveExternalSessionForLocalSwitch()
        val focus = _workspaceFocus.value
        val ref = focus.ref
        val ws = focus.path
        if (ws.isBlank() || ref == null) return@launch
        val curId = _currentSessionId.value
        val scope = currentQueryScope()
        val currentBelongs = curId?.let { id ->
            sessionUseCase.getSessionById(id)?.let { scope?.belongsTo(it, ref, ws) == true }
        } == true
        val reusableId = if (curId != null && currentBelongs && sessionUseCase.isSessionEmpty(curId)) {
            curId
        } else {
            workspaceSessionsSnapshot(focus)
                .filter { !agentMessageDao.hasMessages(it.id) }
                .maxByOrNull { it.updatedAt }?.id
        }
        if (reusableId != null) {
            updateSelectedSessionId(reusableId)
            return@launch
        }
        // 新会话时异步重连未连接的 MCP server，让 manageMcp 新增的配置真正生效；
        // 不阻塞会话创建——MCP 环境未就绪/超时时不能卡住「新建会话」。
        mcpManager.reconnectUnconnectedAsync()
        val sid = createAndUpsertSession(ref, ws)
        pluginObservations.sessionCreated(sid, source = "user", workspaceRef = ref)
        updateSelectedSessionId(sid)
    }

    fun setCurrentSessionId(id: String) {
        leaveExternalSessionForLocalSwitch()
        if (_currentSessionId.value == id) return
        updateSelectedSessionId(id)
    }

    fun setSessionMode(mode: AgentMode) {
        val sid = _currentSessionId.value ?: return
        val workspaceRef = pluginObservations.captureWorkspaceRef()
        viewModelScope.launch {
            val previous = sessionUseCase.updateMode(sid, mode.name) ?: return@launch
            pluginObservations.modeChanged(sid, previous.name, mode.name, source = "user", workspaceRef = workspaceRef)
            // 工作期间切换：把新模式作为系统事件投递给运行中的 agent，本轮即时生效（见 StatefulAgentWorkflow）。
            // 连续切换时队列只保留最新一次，AI 只看到最终模式而非中间状态。
            // 空闲时无需投递——下一轮开轮会按新模式注入一次提醒。
            if (agentRunManager.isSessionRunning(sid)) {
                agentNotificationCenter.enqueue(
                    sid,
                    PendingNotification(
                        kind = AgentNotificationKind.MODE_CHANGE,
                        sourceId = "user",
                        title = mode.name,
                        outcome = NotificationOutcome.COMPLETED,
                        newMode = mode
                    )
                )
            }
        }
    }

    fun setSessionReasoningEffort(effort: ReasoningEffort) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            sessionUseCase.updateReasoningEffort(sid, effort.name)
            // 同步记忆到模型级默认档位，供后续新建会话沿用
            val s = sessionUseCase.getSessionById(sid)?.toDomain()
            val pid = s?.providerId
            val model = s?.model
            if (!pid.isNullOrBlank() && !model.isNullOrBlank()) {
                modelReasoningEffortRepository.set(pid, model, effort.name)
            }
        }
    }

    fun setSessionFastMode(enabled: Boolean) {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            sessionUseCase.updateFastMode(sid, enabled)
        }
    }

    val workflows: StateFlow<List<WorkflowDescriptor>> = workflowRegistry.workflows

    fun setSessionWorkflow(workflowId: String?) {
        val normalized = workflowId?.trim()?.takeIf {
            it.isNotEmpty() && it != AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID
        }
        val ext = _activeExternalSession.value
        if (ext != null) {
            val updated = ext.copy(workflowId = normalized)
            _activeExternalSession.value = updated
            externalSessionStore.updateSummary(ext.sourceKey, ext.sessionId) {
                it.copy(workflowId = normalized)
            }
            return
        }
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            val existing = sessionUseCase.getSessionById(sid)
            if (existing?.workflowId == normalized) return@launch
            sessionUseCase.updateWorkflow(sid, normalized, workflowState = null)
        }
    }

    fun setSessionProviderModel(providerId: String, model: String) {
        val ext = _activeExternalSession.value
        if (ext != null) {
            val updated = ext.copy(providerId = providerId, model = model)
            _activeExternalSession.value = updated
            externalSessionStore.updateSummary(ext.sourceKey, ext.sessionId) {
                it.copy(providerId = providerId, model = model)
            }
            return
        }
        val sid = _currentSessionId.value ?: return
        agentRunManager.clearContextUsage(sid)
        val workspaceRef = pluginObservations.captureWorkspaceRef()
        viewModelScope.launch {
            val previous = sessionUseCase.changeProviderModel(sid, providerId, model) ?: return@launch
            pluginObservations.modelChanged(sid, previous.providerId, previous.model, providerId, model, workspaceRef)
            agentRunManager.clearContextUsage(sid)
            // 空会话中的选择视为「新会话默认模型」，供下次新建会话沿用
            if (sessionUseCase.isSessionEmpty(sid)) {
                defaultModelSettingsRepository.setDefaultModel(providerId, model)
            }
        }
    }

    /** 输入框 `@` 文件引用菜单状态。 */
    private val _fileMentionState = MutableStateFlow<FileMentionState>(FileMentionState.Idle)
    val fileMentionState: StateFlow<FileMentionState> = _fileMentionState.asStateFlow()

    private var fileMentionJob: Job? = null

    /**
     * 打开 `@` 菜单：当前无清单时拉取一次；一次 `@` 会话内（[dismissFileMention] 前）不重复拉取。
     */
    fun requestFileMention() {
        val current = _fileMentionState.value
        if (current is FileMentionState.Ready || current is FileMentionState.Loading) return
        fileMentionJob?.cancel()
        _fileMentionState.value = FileMentionState.Loading
        fileMentionJob = viewModelScope.launch {
            val result = fileMentionRepository.loadFiles(_currentWorkspace.value)
            _fileMentionState.value = when (result) {
                is FileMentionRepository.LoadResult.Success -> FileMentionState.Ready(result.files)
                FileMentionRepository.LoadResult.Unavailable -> FileMentionState.Unavailable
                is FileMentionRepository.LoadResult.Failed -> FileMentionState.Error(result.message)
            }
        }
    }

    /** 关闭 `@` 菜单：丢弃清单，下次打开重新拉取，保证拿到最新文件列表。 */
    fun dismissFileMention() {
        fileMentionJob?.cancel()
        fileMentionJob = null
        _fileMentionState.value = FileMentionState.Idle
    }

    /** 在已就绪的清单里匹配当前查询；未就绪返回空。 */
    fun matchFileMentions(query: String): List<String> {
        val files = (_fileMentionState.value as? FileMentionState.Ready)?.files ?: return emptyList()
        return fileMentionRepository.match(files, query)
    }

    /** 暴露给 UI：输入框 `/` 菜单展示的命令列表（内置命令 + 已启用技能）。 */
    val slashCommands: StateFlow<List<SlashCommand>> get() = slashCommandRegistry.commands

    /** 重新扫描技能并刷新命令菜单；进入 `/` 菜单时调用，反映技能的增删改。 */
    fun refreshSlashCommands() {
        viewModelScope.launch { slashCommandRegistry.refresh(force = true) }
    }

    /** /init —— 触发 agent 回合，分析代码库并生成/改进项目规则文件。 */
    override fun initProject(prompt: String) {
        val sid = _currentSessionId.value ?: return
        enqueueAgentRequest(
            request = prompt,
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
    }

    /** 技能触发 —— 把技能正文作为本轮指令执行。 */
    override fun runSkill(skill: Skill, args: String) {
        val sid = _currentSessionId.value ?: return
        enqueueAgentRequest(
            request = SlashCommandRegistry.buildSkillPrompt(skill, args),
            projectRoot = _currentWorkspace.value,
            targetSessionId = sid,
            isAutoTrigger = true
        )
    }

    /** /usage —— 以 Markdown 表格输出今日与累计的调用次数、token 用量与预估费用。 */
    override fun showUsage() {
        val sid = _currentSessionId.value ?: return
        agentRunManager.showUsage(sid)
    }

    /** /goal —— 管理当前会话的持续目标。 */
    override fun setSessionGoal(rawArgs: String) {
        val sid = _currentSessionId.value ?: return
        agentRunManager.setSessionGoal(sid, rawArgs, _currentWorkspace.value)
    }

    /** UI：暂停/恢复当前会话的 goal 自主循环。 */
    fun setGoalPaused(paused: Boolean) {
        val sid = _currentSessionId.value ?: return
        agentRunManager.setGoalPaused(sid, paused)
    }

    /** UI：清除当前会话的 goal。 */
    fun clearGoal() {
        val sid = _currentSessionId.value ?: return
        agentRunManager.clearGoal(sid)
    }

    /** /compress —— 手动触发当前会话的上下文压缩。 */
    override fun compactCurrentSession() {
        val sid = _currentSessionId.value ?: return
        agentRunManager.compactSession(sid)
    }

    /**
     * 用户批准计划，唤醒 workflow 继续在 BUILD 模式执行。
     * 绑定请求 id：多会话下面板展示的可能是较早挂起的请求，隐式取队列头会批错对象；
     * 过期 id（已被通知路径解决）在 Manager 侧是 no-op。
     */
    fun approvePlanAndBuild(id: String) {
        planApprovalManager.resolve(id, PlanApprovalChoice.APPROVE)
    }

    /** 用户选择继续反馈，唤醒 workflow 回滚到 PLAN 模式。绑定请求 id，理由同 [approvePlanAndBuild]。 */
    fun refinePlan(id: String) {
        planApprovalManager.resolve(id, PlanApprovalChoice.REFINE)
    }

    fun selectSession(id: String) {
        leaveExternalSessionForLocalSwitch()
        if (_currentSessionId.value == id) return
        updateSelectedSessionId(id)
    }

    // region 外部会话源

    fun refreshExternalSessions() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionService.syncDeclaredSources()
                externalSessionService.requestRefresh()
            }.onFailure {
                FileLogger.w(TAG, "刷新外部会话列表失败", it)
            }
        }
    }

    fun openExternalSession(session: ExternalSessionSummary) {
        val previous = _activeExternalSession.value
        if (previous == null) {
            localSessionIdBeforeExternal = _currentSessionId.value
        } else if (previous.id != session.id) {
            val oldDir = externalAttachmentCacheDir(previous, externalSelectionGeneration)
            viewModelScope.launch(Dispatchers.IO) { oldDir.deleteRecursively() }
        }
        externalSelectionGeneration += 1
        val generation = externalSelectionGeneration
        externalLoadJob?.cancel()
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        val watchState = ExternalSessionWatchState(session.sourceKey, session.sessionId)
        externalWatchState = watchState
        val updateEpoch = watchState.beginEpoch()
        externalNextCursor = null
        externalRawMessages = emptyList()
        _activeExternalSession.value = session
        updateSelectedSessionId(session.id)
        _externalMessagesState.value = ChatMessagesState(
            sessionId = session.id,
            messages = emptyList(),
            loaded = false,
            hasMore = false,
            isLoadingMore = true,
            limit = 0
        )
        externalLoadJob = viewModelScope.launch(Dispatchers.IO) {
            val page = loadExternalMessagesPage(
                session = session,
                cursor = null,
                appendOlder = false,
                selectionGeneration = generation,
                updateEpoch = updateEpoch,
                preserveExisting = false,
                startWatchAfterSnapshot = false
            )
            if (page != null) {
                startExternalWatch(
                    session = session,
                    selectionGeneration = generation,
                    updateEpoch = updateEpoch,
                    snapshotJustLoaded = true
                )
            }
        }
    }

    fun deleteExternalSession(session: ExternalSessionSummary) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                agentRunManager.stopAgentSession(session.id)
                externalSessionService.deleteSession(session.sourceKey, session.sessionId)
            }.onFailure {
                FileLogger.w(TAG, "删除外部会话失败: ${session.id}", it)
            }
            if (_activeExternalSession.value?.id == session.id) {
                closeExternalSession()
            }
        }
    }

    fun renameExternalSession(session: ExternalSessionSummary, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionService.renameSession(session.sourceKey, session.sessionId, trimmed)
            }.onSuccess { updated ->
                if (updated != null && _activeExternalSession.value?.id == session.id) {
                    _activeExternalSession.value = updated
                }
            }.onFailure {
                FileLogger.w(TAG, "重命名外部会话失败: ${session.id}", it)
            }
        }
    }

    fun togglePinExternalSession(session: ExternalSessionSummary) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                externalSessionService.pinSession(session.sourceKey, session.sessionId, !session.isPinned)
            }.onSuccess { updated ->
                if (updated != null && _activeExternalSession.value?.id == session.id) {
                    _activeExternalSession.value = updated
                }
            }.onFailure {
                FileLogger.w(TAG, "置顶外部会话失败: ${session.id}", it)
            }
        }
    }

    fun closeExternalSession() {
        if (_activeExternalSession.value == null) return
        clearExternalSessionState(restoreLocalSessionId = true)
    }

    private fun leaveExternalSessionForLocalSwitch() {
        if (_activeExternalSession.value != null) {
            clearExternalSessionState(restoreLocalSessionId = false)
        }
    }

    private fun clearExternalSessionState(restoreLocalSessionId: Boolean) {
        externalLoadJob?.cancel()
        externalLoadJob = null
        externalWatchJob?.cancel()
        externalWatchJob = null
        externalWatchState?.invalidate()
        externalWatchState = null
        _activeExternalSession.value?.let { session ->
            val dir = externalAttachmentCacheDir(session, externalSelectionGeneration)
            viewModelScope.launch(Dispatchers.IO) { dir.deleteRecursively() }
        }
        externalNextCursor = null
        externalRawMessages = emptyList()
        _activeExternalSession.value = null
        _externalMessagesState.value = ChatMessagesState(null, emptyList(), loaded = false)
        if (restoreLocalSessionId) {
            val restoreId = localSessionIdBeforeExternal
            localSessionIdBeforeExternal = null
            updateSelectedSessionId(restoreId)
        } else {
            localSessionIdBeforeExternal = null
        }
    }

    private fun loadMoreExternalMessages(session: ExternalSessionSummary) {
        val state = _externalMessagesState.value
        val cursor = externalNextCursor ?: return
        if (state.sessionId != session.id || !state.loaded || !state.hasMore || state.isLoadingMore) return
        if (_activeExternalSession.value?.id != session.id) return
        val watchState = externalWatchState ?: return
        val generation = externalSelectionGeneration
        val updateEpoch = watchState.currentEpoch()
        _externalMessagesState.value = state.copy(isLoadingMore = true)
        externalLoadJob = viewModelScope.launch(Dispatchers.IO) {
            loadExternalMessagesPage(
                session = session,
                cursor = cursor,
                appendOlder = true,
                selectionGeneration = generation,
                updateEpoch = updateEpoch
            )
        }
    }

    /** 外部历史附件是否仍属于当前打开的会话与已加载消息；供点击时二次确认。 */
    fun isExternalAttachmentCurrent(attachment: AgentAttachment): Boolean {
        if (!attachment.hasExternalSource) return false
        val active = _activeExternalSession.value ?: return false
        if (active.id != attachment.externalSessionId || active.sourceKey != attachment.externalSourceKey) {
            return false
        }
        if (attachment.externalPluginId != active.pluginId) return false
        if (attachment.externalSelectionToken != externalSelectionToken(active)) return false
        val registered = externalSessionStore.findSession(active.id) ?: return false
        if (registered.pluginId != attachment.externalPluginId) return false
        return loadedAttachmentBlock(attachment) != null
    }

    /**
     * 用户点击外部历史附件后按块回读并落到私有缓存；失败返回 null，由 UI 提示，不写入聊天历史。
     *
     * 每次读取前后都校验会话身份与当前已加载消息块，避免会话 A/B 切换或来源移除后复用旧缓存。
     */
    suspend fun loadExternalAttachment(attachment: AgentAttachment): File? {
        if (!attachment.hasExternalSource || !isExternalAttachmentCurrent(attachment)) return null
        val sourceKey = attachment.externalSourceKey ?: return null
        val pluginId = attachment.externalPluginId ?: return null
        val sessionId = attachment.externalSessionId ?: return null
        val messageId = attachment.externalMessageId ?: return null
        val attachmentId = attachment.externalAttachmentId ?: return null
        val source = externalSessionStore.findSource(sourceKey) ?: return null
        if (source.pluginId != pluginId || source.handlers.readAttachment.isNullOrBlank()) return null
        val block = loadedAttachmentBlock(attachment) ?: return null
        val declaredSize = (block.size ?: 0L).takeIf { it > 0L }
            ?: attachment.sizeBytes.takeIf { it > 0L }
        if ((declaredSize ?: 0L) > MAX_EXTERNAL_ATTACHMENT_BYTES) return null
        val selectionToken = externalSelectionToken(_activeExternalSession.value ?: return null)
        if (attachment.externalSelectionToken != selectionToken) return null
        val dir = externalAttachmentCacheDir(
            sourceKey = sourceKey,
            sessionId = sessionId,
            selectionToken = selectionToken
        )
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val file = File(dir, "attachment-${UUID.randomUUID()}")
        return try {
            file.outputStream().use { output ->
                var offset = 0L
                var totalSize = declaredSize ?: 0L
                while (true) {
                    val chunk = externalSessionService.readAttachment(
                        sourceKey = sourceKey,
                        sessionId = sessionId,
                        messageId = messageId,
                        attachmentId = attachmentId,
                        offset = offset,
                        maxBytes = EXTERNAL_ATTACHMENT_CHUNK_BYTES
                    )
                    if (!isExternalAttachmentCurrent(attachment)) {
                        throw IllegalStateException("external session changed")
                    }
                    if (chunk.offset != offset) throw IllegalStateException("attachment offset mismatch")
                    if (chunk.size > MAX_EXTERNAL_ATTACHMENT_BYTES) {
                        throw IllegalStateException("attachment too large")
                    }
                    if (totalSize == 0L) totalSize = chunk.size
                    if (chunk.size > 0L && totalSize != chunk.size) throw IllegalStateException("attachment size changed")
                    if (chunk.data.isEmpty() && !chunk.eof) throw IllegalStateException("empty attachment chunk")
                    output.write(chunk.data)
                    offset += chunk.data.size
                    if (offset > MAX_EXTERNAL_ATTACHMENT_BYTES) throw IllegalStateException("attachment too large")
                    if (chunk.eof) {
                        if (offset == 0L) throw IllegalStateException("empty attachment")
                        if (totalSize > 0L && offset != totalSize) {
                            throw IllegalStateException("attachment ended early")
                        }
                        break
                    }
                }
            }
            if (!isExternalAttachmentCurrent(attachment)) {
                file.delete()
                return null
            }
            val latestSource = externalSessionStore.findSource(sourceKey)
            if (latestSource?.pluginId != pluginId || latestSource.handlers.readAttachment.isNullOrBlank()) {
                file.delete()
                return null
            }
            file
        } catch (e: CancellationException) {
            file.delete()
            throw e
        } catch (e: Exception) {
            file.delete()
            FileLogger.w(TAG, "读取外部会话附件失败: ${attachment.fileName}", e)
            null
        }
    }

    private fun loadedAttachmentBlock(attachment: AgentAttachment): ExternalMessageBlock.Attachment? {
        val message = externalRawMessages.firstOrNull { it.id == attachment.externalMessageId } ?: return null
        return message.blocks.filterIsInstance<ExternalMessageBlock.Attachment>()
            .firstOrNull { it.id == attachment.externalAttachmentId }
    }

    private fun externalAttachmentCacheDir(
        session: ExternalSessionSummary,
        generation: Long
    ): File = externalAttachmentCacheDir(session.sourceKey, session.id, generation.toString())

    private fun externalAttachmentCacheDir(
        sourceKey: String,
        sessionId: String,
        selectionToken: String
    ): File {
        val key = UUID.nameUUIDFromBytes(
            "$sourceKey\u0000$sessionId\u0000$selectionToken".toByteArray()
        )
        return File(context.cacheDir, "external-session-attachments/$key")
    }

    private fun externalSelectionToken(session: ExternalSessionSummary): String =
        "${session.sourceKey}#${session.pluginId}@${session.pluginVersion}#${session.id}#$externalSelectionGeneration"

    private fun isExternalSelectionCurrent(
        session: ExternalSessionSummary,
        selectionGeneration: Long
    ): Boolean =
        externalSelectionGeneration == selectionGeneration &&
            _activeExternalSession.value?.id == session.id

    /** 来源仍活跃不代表会话仍属于原 provider/工作区；摘要被移除或改挂时丢弃旧正文。 */
    private fun isExternalSessionBound(
        request: ExternalSessionSummary,
        current: ExternalSessionSummary?
    ): Boolean {
        if (current == null) return false
        if (current.id != request.id ||
            current.sourceKey != request.sourceKey ||
            current.sessionId != request.sessionId ||
            current.pluginId != request.pluginId
        ) {
            return false
        }
        if (request.backendId != null && current.backendId != request.backendId) return false
        if (request.workspaceId != null && current.workspaceId != request.workspaceId) return false
        return true
    }

    private fun isExternalSessionStillBound(request: ExternalSessionSummary): Boolean =
        isExternalSessionBound(request, externalSessionStore.findSession(request.id))

    /** 快照/分页回包同时受选中代际与会话绑定约束，旧代际不能把正文写进新选中会话。 */
    private fun isExternalPageRequestCurrent(
        session: ExternalSessionSummary,
        selectionGeneration: Long
    ): Boolean =
        isExternalSelectionCurrent(session, selectionGeneration) &&
            isExternalSessionStillBound(session)

    /** 回包可省略 backend/workspace 等元数据，合并时保留已登记值，避免后续路由丢失。 */
    private fun mergeExternalSessionSummary(
        request: ExternalSessionSummary,
        response: ExternalSessionSummary
    ): ExternalSessionSummary = response.copy(
        backendId = response.backendId ?: request.backendId,
        workspaceId = response.workspaceId ?: request.workspaceId,
        workflowId = response.workflowId ?: request.workflowId,
        providerId = response.providerId ?: request.providerId,
        model = response.model ?: request.model,
        pluginVersion = response.pluginVersion.ifBlank { request.pluginVersion }
    )

    private fun isExternalWatchCurrent(
        session: ExternalSessionSummary,
        watchState: ExternalSessionWatchState,
        selectionGeneration: Long,
        updateEpoch: Long
    ): Boolean =
        isExternalSelectionCurrent(session, selectionGeneration) &&
            isExternalSessionStillBound(session) &&
            externalWatchState === watchState &&
            watchState.isCurrent(updateEpoch)

    private fun externalAttachmentContext(session: ExternalSessionSummary): ExternalAttachmentContext =
        ExternalAttachmentContext(
            sourceKey = session.sourceKey,
            pluginId = session.pluginId,
            sessionId = session.id,
            selectionToken = externalSelectionToken(session),
            readSupported = externalSessionService.supportsAttachmentRead(session.sourceKey)
        )

    private class ExternalWatchBudgetExceededException : Exception()

    /** 只接受与请求 id/source 完全一致的 readMessages 会话摘要，不能让普通回包重定向当前选中会话。 */
    private fun externalSessionSummaryMatches(
        request: ExternalSessionSummary,
        response: ExternalSessionSummary
    ): Boolean =
        response.id == request.id &&
            response.sessionId == request.sessionId &&
            response.sourceKey == request.sourceKey &&
            response.pluginId == request.pluginId

    /**
     * 拉取快照或更早一页。网络在 IO，状态应用与 UI 投影切回主线程，避免与 open/close/分页交叉写回。
     * 快照与分页共用 WatchState 的 epoch，迟到的旧结果直接丢弃；重取快照时保留用户已翻得的
     * 更早页面与深分页 cursor，且不覆盖快照读取期间被动流已更新的正文。
     */
    private suspend fun loadExternalMessagesPage(
        session: ExternalSessionSummary,
        cursor: kotlinx.serialization.json.JsonElement?,
        appendOlder: Boolean,
        selectionGeneration: Long = externalSelectionGeneration,
        updateEpoch: Long = externalWatchState?.currentEpoch() ?: 0L,
        preserveExisting: Boolean = !appendOlder && cursor == null,
        startWatchAfterSnapshot: Boolean = !appendOlder && cursor == null
    ): ExternalSessionPage? {
        try {
            val page = externalSessionService.readMessages(
                sourceKey = session.sourceKey,
                sessionId = session.sessionId,
                cursor = cursor,
                maxMessages = 50
            )
            return withContext(Dispatchers.Main.immediate) {
                val watchState = externalWatchState ?: return@withContext null
                if (!isExternalPageRequestCurrent(session, selectionGeneration)) return@withContext null
                val applied = if (appendOlder) {
                    watchState.applyOlderPage(updateEpoch, page.messages)
                } else {
                    watchState.applySnapshot(
                        epoch = updateEpoch,
                        messages = page.messages,
                        watchCursor = page.watchCursor,
                        preserveExisting = preserveExisting
                    )
                }
                if (!applied) return@withContext null
                page.session?.let { refreshed ->
                    if (externalSessionSummaryMatches(session, refreshed)) {
                        _activeExternalSession.value = mergeExternalSessionSummary(session, refreshed)
                    }
                }
                externalRawMessages = watchState.messages()
                val nextCursor = when {
                    appendOlder -> page.nextCursor
                    !preserveExisting -> page.nextCursor
                    else -> externalNextCursor ?: page.nextCursor
                }
                externalNextCursor = nextCursor
                val hasMore = when {
                    appendOlder || !preserveExisting -> page.hasMore && page.nextCursor != null
                    else -> nextCursor != null || (page.hasMore && page.nextCursor != null)
                }
                val uiMessages = ExternalSessionUiMapper.toUiMessages(
                    externalRawMessages,
                    externalAttachmentContext(session)
                )
                _externalMessagesState.value = _externalMessagesState.value.copy(
                    sessionId = session.id,
                    messages = uiMessages,
                    loaded = true,
                    hasMore = hasMore,
                    isLoadingMore = false,
                    limit = _externalMessagesState.value.limit + 1
                )
                if (startWatchAfterSnapshot) {
                    startExternalWatch(
                        session = session,
                        selectionGeneration = selectionGeneration,
                        updateEpoch = updateEpoch,
                        snapshotJustLoaded = true
                    )
                }
                page
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取外部会话消息失败: ${session.id}", e)
            withContext(Dispatchers.Main.immediate) {
                if (!isExternalPageRequestCurrent(session, selectionGeneration)) return@withContext
                _externalMessagesState.value = _externalMessagesState.value.copy(
                    sessionId = session.id,
                    loaded = true,
                    isLoadingMore = false
                )
            }
            return null
        }
    }

    /**
     * 被动订阅只在没有本机外部轮次时保持。打开会话先读快照，再用 watchCursor 接续；
     * 断流用最后 cursor 重连，无 cursor 先重取快照。所有事件在写入前校验选中代际与状态 epoch。
     */
    private fun startExternalWatch(
        session: ExternalSessionSummary,
        selectionGeneration: Long,
        updateEpoch: Long,
        snapshotJustLoaded: Boolean
    ) {
        val watchState = externalWatchState ?: return
        if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return
        if (agentRunManager.isSessionRunning(session.id)) return
        val source = externalSessionStore.findSource(session.sourceKey) ?: return
        if (source.handlers.watchMessages.isNullOrBlank()) return
        externalWatchJob?.cancel()
        externalWatchJob = viewModelScope.launch(Dispatchers.IO) {
            var failures = 0
            var needsSnapshot = !snapshotJustLoaded
            while (isActive) {
                if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return@launch
                if (agentRunManager.isSessionRunning(session.id)) return@launch
                if (needsSnapshot) {
                    loadExternalMessagesPage(
                        session = session,
                        cursor = null,
                        appendOlder = false,
                        selectionGeneration = selectionGeneration,
                        updateEpoch = updateEpoch,
                        preserveExisting = true,
                        startWatchAfterSnapshot = false
                    ) ?: return@launch
                    needsSnapshot = false
                }
                var received = false
                try {
                    externalSessionService.watchMessages(
                        sourceKey = session.sourceKey,
                        sessionId = session.sessionId,
                        afterCursor = watchState.lastCursor()
                    ).collect { event ->
                        val result = withContext(Dispatchers.Main.immediate) {
                            if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) {
                                return@withContext ExternalSessionWatchApply.STALE
                            }
                            if (agentRunManager.isSessionRunning(session.id)) {
                                return@withContext ExternalSessionWatchApply.STALE
                            }
                            val applied = watchState.applyUpsert(updateEpoch, event)
                            if (applied == ExternalSessionWatchApply.ADDED ||
                                applied == ExternalSessionWatchApply.UPDATED
                            ) {
                                publishExternalMessages(session, watchState, selectionGeneration, updateEpoch)
                                runCatching {
                                    externalSessionService.registerWatchAttachments(
                                        sourceKey = session.sourceKey,
                                        sessionId = session.sessionId,
                                        messages = listOf(event.message)
                                    )
                                }.onFailure {
                                    FileLogger.w(TAG, "登记外部订阅附件失败: ${session.id}", it)
                                }
                            }
                            applied
                        }
                        when (result) {
                            ExternalSessionWatchApply.STALE ->
                                throw CancellationException("stale external watch epoch")
                            ExternalSessionWatchApply.OVER_BUDGET ->
                                throw ExternalWatchBudgetExceededException()
                            ExternalSessionWatchApply.ADDED,
                            ExternalSessionWatchApply.UPDATED -> received = true
                            ExternalSessionWatchApply.DUPLICATE,
                            ExternalSessionWatchApply.REPLAYED,
                            ExternalSessionWatchApply.INVALID -> Unit
                        }
                    }
                } catch (e: ExternalWatchBudgetExceededException) {
                    FileLogger.i(TAG, "外部会话订阅超出被动窗口，重取快照: ${session.id}")
                    needsSnapshot = true
                    failures = 0
                    delay(ExternalSessionWatchRetry.backoffMs(1))
                    continue
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (ExternalSessionWatchProtocol.shouldFallBackToHistory(e)) {
                        FileLogger.i(TAG, "外部会话被动订阅不可用，保留历史分页: ${session.id}")
                        return@launch
                    }
                    FileLogger.w(TAG, "外部会话订阅断流，准备重连: ${session.id} [${watchErrorSummary(e)}]")
                }
                if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return@launch
                if (agentRunManager.isSessionRunning(session.id)) return@launch
                if (received) failures = 0 else failures += 1
                if (failures >= ExternalSessionWatchRetry.MAX_FAILURES_WITHOUT_PROGRESS) {
                    FileLogger.w(TAG, "外部会话订阅连续无进展，停止重试: ${session.id}")
                    return@launch
                }
                if (watchState.lastCursor() == null) needsSnapshot = true
                delay(ExternalSessionWatchRetry.backoffMs(if (received) 1 else failures))
            }
        }
    }

    private fun publishExternalMessages(
        session: ExternalSessionSummary,
        watchState: ExternalSessionWatchState,
        selectionGeneration: Long,
        updateEpoch: Long
    ): Boolean {
        if (!isExternalWatchCurrent(session, watchState, selectionGeneration, updateEpoch)) return false
        externalRawMessages = watchState.messages()
        val uiMessages = ExternalSessionUiMapper.toUiMessages(
            externalRawMessages,
            externalAttachmentContext(session)
        )
        _externalMessagesState.value = _externalMessagesState.value.copy(
            sessionId = session.id,
            messages = uiMessages,
            loaded = true
        )
        return true
    }

    private fun watchErrorSummary(error: Throwable): String =
        (error as? PluginProcessException)?.code
            ?: error.message?.take(120)
            ?: error.javaClass.simpleName

    private fun sendExternalTurn(
        session: ExternalSessionSummary,
        displayRequest: String,
        modelRequest: String,
        projectRoot: String,
        inputImages: List<AgentImage> = emptyList(),
        inputAttachments: List<AgentAttachment> = emptyList()
    ) {
        if (agentRunManager.isSessionRunning(session.id)) return
        val selectionGeneration = externalSelectionGeneration
        val now = System.currentTimeMillis()
        val userMsgId = "ext-user-$now-${UUID.randomUUID()}"
        val historySnapshot = ExternalSessionUiMapper.toAgentHistory(externalRawMessages)
        val pluginWorkflowAttachments = !session.workflowId.isNullOrBlank() &&
            session.workflowId != AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID &&
            externalWorkflowSupportsAttachments(session)
        val hasAttachments = inputImages.isNotEmpty() || inputAttachments.isNotEmpty()
        val requestForTurn = if (pluginWorkflowAttachments && hasAttachments) displayRequest else modelRequest
        val userUiMessage = AgentUIMessage(
            id = userMsgId,
            role = MessageRole.USER,
            content = displayRequest,
            timestamp = now,
            attachments = inputAttachments
        )
        externalRawMessages = externalRawMessages + ExternalSessionMessage(
            id = userMsgId,
            role = "user",
            blocks = buildList {
                if (displayRequest.isNotBlank()) add(ExternalMessageBlock.Text(displayRequest))
                inputAttachments.forEach { attachment ->
                    add(
                        ExternalMessageBlock.Attachment(
                            name = attachment.fileName,
                            mimeType = attachment.mimeType,
                            size = attachment.sizeBytes,
                            isImage = attachment.isImage
                        )
                    )
                }
            },
            timestamp = now
        )
        if (_activeExternalSession.value?.id == session.id) {
            _externalMessagesState.value = _externalMessagesState.value.copy(
                sessionId = session.id,
                loaded = true,
                messages = _externalMessagesState.value.messages + userUiMessage
            )
        }
        val workspacePath = projectRoot.ifBlank { session.workspaceId ?: _currentWorkspace.value }
        agentRunManager.launchExternalTurn(
            externalSessionId = session.id,
            workflowId = session.workflowId,
            request = requestForTurn,
            workspacePath = workspacePath,
            history = historySnapshot,
            providerId = session.providerId,
            model = session.model,
            workspaceId = session.workspaceId,
            backendId = session.backendId,
            sessionRef = SessionRef.External(
                owner = session.pluginId,
                opaqueId = session.id,
                sourceKey = session.sourceKey
            ),
            inputImages = inputImages,
            inputAttachments = inputAttachments,
            onCommittedEvent = { event ->
                if (externalSelectionGeneration != selectionGeneration ||
                    _activeExternalSession.value?.id != session.id
                ) {
                    return@launchExternalTurn
                }
                val appended = when (event) {
                    is AgentEvent.AssistantText -> AgentUIMessage(
                        id = event.messageId,
                        role = MessageRole.ASSISTANT,
                        content = event.content,
                        timestamp = System.currentTimeMillis(),
                        reasoning = event.reasoning.takeIf { it.isNotBlank() },
                        attachments = event.attachments,
                        inputTokens = event.inputTokens,
                        outputTokens = event.outputTokens,
                        cachedInputTokens = event.cachedInputTokens,
                        ttfbMillis = event.ttfbMillis,
                        generationWindowMillis = event.generationWindowMillis
                    )
                    is AgentEvent.ToolCallFinished -> AgentUIMessage(
                        id = "tool_${event.id}",
                        role = MessageRole.TOOL,
                        content = event.result,
                        timestamp = System.currentTimeMillis(),
                        toolName = event.toolName,
                        toolArgs = event.argsPreview.orEmpty(),
                        isError = event.isError,
                        attachments = event.attachments
                    )
                    else -> null
                }
                if (appended != null) {
                    _externalMessagesState.value = _externalMessagesState.value.copy(
                        sessionId = session.id,
                        messages = _externalMessagesState.value.messages.filterNot { it.id == appended.id } + appended
                    )
                }
            },
            onFinished = {
                externalSessionStore.clearThinking(session.id)
                if (_activeExternalSession.value?.id == session.id) {
                    loadExternalMessagesPage(session, cursor = null, appendOlder = false)
                }
            }
        )
    }

    // endregion

    fun deleteSessions(ids: Set<String>) = viewModelScope.launch {
        if (ids.isEmpty()) return@launch
        val allDeletedIds = mutableSetOf<String>()
        ids.forEach { id ->
            val deletedSession = sessionUseCase.getSessionById(id)
            if (deletedSession?.parentId != null) {
                subAgentEventBus.release(id)
            }
            checkpointManager.clearSessionCheckpoints(id)
            val deleted = sessionUseCase.deleteSession(id)
            allDeletedIds.addAll(deleted)
        }

        allDeletedIds.forEach { sid ->
            clearSessionRuntimeState(sid)
        }

        if (_currentSessionId.value in allDeletedIds) {
            updateSelectedSessionId(nextSessionIdInCurrentWorkspace())
        }
    }

    fun deleteSession(id: String) = viewModelScope.launch {
        // 删掉运行中的子代理时先取它的父会话与标题（删库后就取不到了），稍后告知父代理。
        // 删的是父会话时无需通知（父会话本身也没了），但级联删掉的子会话仍要交回并发槽位。
        val deletedSession = sessionUseCase.getSessionById(id)
        val stoppedSubAgent = deletedSession?.takeIf { it.parentId != null && subAgentEventBus.release(id) }

        checkpointManager.clearSessionCheckpoints(id)
        val deletedIds = sessionUseCase.deleteSession(id)

        deletedIds.forEach { sid ->
            clearSessionRuntimeState(sid)
        }

        if (_currentSessionId.value in deletedIds) {
            updateSelectedSessionId(nextSessionIdInCurrentWorkspace())
        }

        stoppedSubAgent?.let { sub ->
            agentRunManager.notifyParentSubAgentStopped(
                parentSessionId = sub.parentId!!,
                subSessionId = sub.id,
                title = sub.title,
                detail = "用户删除了这个子代理会话，任务未完成，其对话记录已不可读取。"
            )
        }
    }

    // Checkpoint Rewind 选中的目标消息 id
    private val _targetRewindMessageId = MutableStateFlow<String?>(null)
    val targetRewindMessageId: StateFlow<String?> = _targetRewindMessageId.asStateFlow()

    /**
     * 最近一次「回滚代码」因文件已被其他会话/用户改过而跳过的文件清单（逻辑路径）。
     *
     * 用一次性状态而不是事件流：UI 消费后调用 [clearRewindConflicts] 置空，避免重组时重复提示。
     */
    private val _rewindConflicts = MutableStateFlow<List<String>>(emptyList())
    val rewindConflicts: StateFlow<List<String>> = _rewindConflicts.asStateFlow()

    /** UI 已展示过冲突提示，清空以免重复弹。 */
    fun clearRewindConflicts() {
        _rewindConflicts.value = emptyList()
    }

    fun openRewindMenu(messageId: String) {
        _targetRewindMessageId.value = messageId
    }

    fun dismissRewindMenu() {
        _targetRewindMessageId.value = null
    }

    fun executeRewindOption(
        messageId: String,
        option: RewindOption,
        onFillPrompt: (String, List<AgentAttachment>) -> Unit
    ) = viewModelScope.launch {
        val sessionId = _currentSessionId.value ?: return@launch
        dismissRewindMenu()

        agentRunManager.withSessionRewind(sessionId) {
            val target = agentMessageDao.getMessageById(messageId) ?: return@withSessionRewind
            if (target.sessionId != sessionId || target.isCompactionMarker || target.isContextSummary) return@withSessionRewind
            checkpointManager.setActiveCheckpointId(sessionId, null)

            if (option != RewindOption.RESTORE_CONVERSATION) {
                val checkpoint = checkpointDao.getCheckpointBySessionAndMessage(sessionId, messageId)
                if (checkpoint != null) {
                    val result = checkpointManager.restoreCodeToCheckpoint(sessionId, checkpoint.id)
                    _rewindConflicts.value = result.skipped
                }
            }
            if (option != RewindOption.RESTORE_CODE) {
                messagePersistenceUseCase.rewindConversation(sessionId, target.timestamp)
                agentRunManager.estimateRewoundContext(sessionId)
                if (_currentSessionId.value == sessionId && _activeExternalSession.value == null) {
                    onFillPrompt(target.content, target.toUIMessage().attachments)
                }
            }
        }
    }

    /** 重命名会话标题。仅更新 title，不改 updatedAt，列表顺序保持不变。 */
    fun renameSession(id: String, newTitle: String) = viewModelScope.launch {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return@launch
        sessionUseCase.updateTitle(id, trimmed)
    }

    /** 置顶/取消置顶会话。置顶后排在列表最前（置顶分组），不改 updatedAt。 */
    fun togglePinSession(id: String) = viewModelScope.launch {
        val pinned = sessions.value.find { it.id == id }?.isPinned ?: return@launch
        sessionUseCase.updatePinned(id, !pinned)
    }

    /** 导出单个会话为无密码备份格式（tar.gz），流式写入 [output]（调用方打开，本方法负责关闭）。成功回调 true，失败回调 false。 */
    fun exportSession(sessionId: String, output: OutputStream, onResult: (Boolean) -> Unit) = viewModelScope.launch {
        try {
            backupManager.exportSession(sessionId, output)
            onResult(true)
        } catch (e: Exception) {
            FileLogger.e("AIAgentViewModel", "exportSession failed", e)
            onResult(false)
        } finally {
            runCatching { output.close() }
        }
    }

    private suspend fun nextSessionIdInCurrentWorkspace(): String? {
        val focus = _workspaceFocus.value
        val ref = focus.ref ?: return null
        if (focus.path.isBlank()) return null
        return workspaceSessionsSnapshot(focus).firstOrNull()?.id
            ?: createAndUpsertSession(ref, focus.path)
    }

    private suspend fun ensureSession(): String {
        _currentSessionId.value?.let { return it }
        val focus = _workspaceFocus.value
        val ref = focus.ref
        if (focus.path.isBlank() || ref == null) return ""
        val id = workspaceSessionsSnapshot(focus).firstOrNull()?.id
            ?: createAndUpsertSession(ref, focus.path)
        updateSelectedSessionId(id)
        return id
    }

    /** 新建会话并落库，返回 id。 */
    private suspend fun createAndUpsertSession(workspaceRef: WorkspaceRef, workspacePath: String): String {
        val s = createSession(workspaceRef, workspacePath)
        sessionUseCase.upsertSession(s)
        return s.id
    }

    /**
     * 创建新会话并按「新会话默认模型」绑定 provider/model；未设置默认时回退全局 active provider。
     * 所有新建会话的入口（冷启动、新建、删除兜底、ensureSession）都走这里。
     */
    private suspend fun createSession(workspaceRef: WorkspaceRef, workspacePath: String): ChatSessionEntity {
        val providerId = defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
        val model = defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
        val effort = if (providerId != null && model != null) {
            modelReasoningEffortRepository.get(providerId, model) ?: ReasoningEffort.MEDIUM.name
        } else {
            ReasoningEffort.MEDIUM.name
        }
        return sessionUseCase.newSessionEntity(
            workspaceRef = workspaceRef,
            workspacePath = workspacePath,
            providerId = providerId,
            model = model,
            reasoningEffort = effort
        )
    }

    // endregion

    fun updateMessageContent(messageId: String, newContent: String) = viewModelScope.launch {
        try {
            messagePersistenceUseCase.updateContent(messageId, newContent)
        } catch (e: Exception) {
            FileLogger.e(TAG, "更新消息失败", e)
        }
    }

    fun deleteMessage(messageId: String) = viewModelScope.launch {
        try {
            val msg = agentMessageDao.getMessageById(messageId)
            if (msg != null && msg.role == MessageRole.USER.name) {
                agentMessageDao.deleteMessagesAfterTimestamp(msg.sessionId, msg.timestamp)
            }
            agentMessageDao.deleteMessageById(messageId)
        } catch (e: Exception) {
            FileLogger.e(TAG, "删除消息失败", e)
        }
    }

    /**
     * 从指定消息处分叉新会话：复制该消息（含）之前的全部消息，标题「Fork of 原标题」，
     * 复制 provider/model/mode/思考档位/目标等配置，token 计数按复制消息重算，不复制
     * checkpoint/todo/LLM 调用记录（分叉是干净副本），完成后切换到新会话。
     *
     * 截断点按 timestamp 取前缀，与 rewind 同口径；被上下文压缩吞掉的旧消息 UI 不展示、
     * 选不中，分叉点必在压缩摘要之后，摘要行按时间戳自然随副本带走，回放上下文完整。
     */
    fun forkFromMessage(messageId: String) = viewModelScope.launch {
        val sourceId = _currentSessionId.value ?: return@launch
        try {
            val target = agentMessageDao.getMessageById(messageId) ?: return@launch
            if (target.sessionId != sourceId) return@launch
            if (target.isCompactionMarker || target.isContextSummary) return@launch
            val source = chatSessionDao.getById(sourceId) ?: return@launch

            val copied = trimIncompleteTurnTail(
                agentMessageDao.getMessagesBySessionOnce(sourceId).filter { it.timestamp <= target.timestamp }
            )
            if (copied.isEmpty()) return@launch

            val now = System.currentTimeMillis()
            val fork = source.copy(
                id = UUID.randomUUID().toString(),
                title = context.getString(R.string.chat_fork_title, source.title),
                createdAt = now,
                updatedAt = now,
                goalTurnCount = 0,
                goalStartInputTokens = 0,
                goalStartOutputTokens = 0,
                totalInputTokens = copied.sumOf { it.inputTokens },
                totalOutputTokens = copied.sumOf { it.outputTokens },
                lastInputTokens = 0,
                isPinned = false,
                parentId = null,
                subagentType = null
            )
            chatSessionDao.upsert(fork)
            agentMessageDao.insertAll(
                copied.map { it.copy(id = UUID.randomUUID().toString(), sessionId = fork.id) }
            )
            selectSession(fork.id)
        } catch (e: Exception) {
            FileLogger.e(TAG, "分叉会话失败", e)
        }
    }

    /**
     * 截齐尾部不完整的轮次：末尾是 TOOL 行（配对的 assistant 工具调用被截走）或带
     * toolCalls 的 ASSISTANT 行（工具结果在截断点之后）时从末尾逐行丢弃，保证副本
     * 以完整轮次收尾——否则回放时出现悬挂 tool_use，Anthropic 等端点会直接 400。
     */
    private fun trimIncompleteTurnTail(messages: List<AgentMessageEntity>): List<AgentMessageEntity> {
        var result = messages
        while (result.isNotEmpty()) {
            val last = result.last()
            val incomplete = last.role == MessageRole.TOOL.name ||
                (last.role == MessageRole.ASSISTANT.name && !last.toolCallsJson.isNullOrBlank())
            if (!incomplete) break
            result = result.dropLast(1)
        }
        return result
    }

}

private const val MAX_EXTERNAL_ATTACHMENT_BYTES = 32L * 1024 * 1024
private const val EXTERNAL_ATTACHMENT_CHUNK_BYTES = 256 * 1024

internal fun resolveStartupSessionId(
    pendingSessionId: String?,
    savedSessionId: String?,
    restoreSavedSession: Boolean,
    savedSessionRunning: Boolean,
    recentSessionId: String?,
    emptyRecentSessionId: String?,
    startupSessionMode: StartupSessionMode?
): String? = when {
    pendingSessionId != null -> pendingSessionId
    restoreSavedSession && savedSessionId != null -> savedSessionId
    savedSessionRunning && savedSessionId != null -> savedSessionId
    recentSessionId == null -> null
    startupSessionMode == StartupSessionMode.RECENT_SESSION -> savedSessionId ?: recentSessionId
    emptyRecentSessionId != null -> emptyRecentSessionId
    else -> null
}
