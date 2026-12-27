package com.aicode.feature.agent.presentation.session

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.mcp.McpManager
import com.aicode.feature.agent.domain.model.AgentMessageRecord
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.model.TodoItem
import com.aicode.feature.agent.domain.notification.AgentNotificationKind
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.notification.NotificationOutcome
import com.aicode.feature.agent.domain.notification.PendingNotification
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.feature.agent.domain.preferences.SessionModeMemory
import com.aicode.feature.agent.domain.provider.WorkspaceModelPreferences
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.repository.TodoRepository
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.SessionSelectionStore
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.session.external.ExternalSessionGroup
import com.aicode.feature.agent.domain.session.external.ExternalSessionPort
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.WorkspaceSessionGroup
import com.aicode.feature.agent.presentation.run.AgentRunManager
import com.aicode.feature.backup.domain.BackupManager
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.data.repository.ModelReasoningEffortRepository
import com.aicode.feature.settings.domain.model.StartupSessionMode
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.util.UUID
import javax.inject.Inject

/**
 * 会话协调器：工作区焦点与可见会话范围、会话列表、选中会话、启动与切区时的会话落点、会话增删改与分叉，
 * 以及会话级设置（模式、思考强度、快速模式、工作流、模型）。
 *
 * 不持有协程作用域：Room 查询以冷流交出，由聊天页 ViewModel 用 viewModelScope 订阅；
 * 启动落点、当前工作区与选中持久化是长生命周期收集，由 ViewModel 调用 [observeCurrentWorkspace]、
 * [observeWorkspaceFocus] 与 [observeSelectionPersistence] 启动。需要聊天页承接的动作经 [Host] 回调。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionCoordinator @Inject constructor(
    private val chatSessionRepository: ChatSessionRepository,
    private val messageRepository: MessageRepository,
    private val todoRepository: TodoRepository,
    private val sessionUseCase: SessionUseCase,
    private val sessionSelectionStore: SessionSelectionStore,
    private val workspaceRepository: WorkspaceRepository,
    private val mcpManager: McpManager,
    private val generalSettingsRepository: AgentRuntimeSettings,
    private val sessionModeMemory: SessionModeMemory,
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val modelReasoningEffortRepository: ModelReasoningEffortRepository,
    private val workspaceModelPreferences: WorkspaceModelPreferences,
    private val subAgentEventBus: SubAgentEventBus,
    private val checkpointManager: CheckpointManager,
    private val backupManager: BackupManager,
    private val agentNotificationCenter: AgentNotificationCenter,
    private val observationEvents: ChatObservationEvents,
    private val externalSessionPort: ExternalSessionPort,
    private val agentRunManager: AgentRunManager,
    @param:ApplicationContext private val context: Context
) {
    /** 协调器需要聊天页承接的动作：切区后清搜索状态、跳到指定消息、离开或重置外部会话、清理已删会话的草稿。 */
    interface Host {
        fun onFocusReplaced()

        /** 滚动到指定消息（必要时先抬高历史分页上限）；异步执行。 */
        fun revealMessage(sessionId: String, messageId: String)

        fun leaveExternalSession()

        fun openExternalSession(session: ExternalSessionSummary)

        fun resetExternalForWorkspaceSwitch()

        fun onSessionsDeleted(sessionIds: Set<String>)
    }

    private val streamingAssistantOwner = Any()

    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    private val _isLoadingSessions = MutableStateFlow(false)
    val isLoadingSessions: StateFlow<Boolean> = _isLoadingSessions.asStateFlow()

    private var restoreSavedSessionOnInitialWorkspace = false
    private var restoreSavedSessionConfigured = false

    @Volatile
    private var pendingInitialWorkspace: Workspace? = null

    private val _currentWorkspace = MutableStateFlow("")
    val currentWorkspace: StateFlow<String> = _currentWorkspace.asStateFlow()

    private val _currentWorkspaceModel = MutableStateFlow<Workspace?>(null)
    val currentWorkspaceModel: StateFlow<Workspace?> = _currentWorkspaceModel.asStateFlow()

    fun configureSavedSessionRestore(restoreSavedSession: Boolean, host: Host) {
        if (restoreSavedSessionConfigured) return
        restoreSavedSessionConfigured = true
        restoreSavedSessionOnInitialWorkspace = restoreSavedSession
        pendingInitialWorkspace?.let { workspace ->
            pendingInitialWorkspace = null
            applyCurrentWorkspace(workspace, host)
        }
    }

    /** 选中会话：通知运行器只保留该会话的流式消息，并向观察者发布选中事件。 */
    fun select(sessionId: String?) {
        val previous = _currentSessionId.value
        agentRunManager.setSelectedLocalSession(streamingAssistantOwner, sessionId)
        _currentSessionId.value = sessionId
        if (sessionId != null) observationEvents.sessionSelected(previous, sessionId)
    }

    fun selectIfChanged(sessionId: String) {
        if (_currentSessionId.value == sessionId) return
        select(sessionId)
    }

    /** 聊天页销毁：运行器不再为本页保留任何会话的流式消息。 */
    fun onHostCleared() {
        agentRunManager.setSelectedLocalSession(streamingAssistantOwner, null)
    }

    private data class PendingFollowSession(
        val ref: WorkspaceRef,
        val workspacePath: String,
        val sessionId: String,
        val messageId: String?
    )

    @Volatile
    private var pendingFollowSession: PendingFollowSession? = null

    private data class PendingExternalSession(
        val ref: WorkspaceRef,
        val workspacePath: String,
        val session: ExternalSessionSummary
    )

    /** 归属到其他工作区的外部会话：切区落地后再打开。 */
    @Volatile
    private var pendingExternalSession: PendingExternalSession? = null

    /** 组内新建：切区落地后再创建会话，避免用旧工作区路径落库。 */
    @Volatile
    private var pendingNewSessionWorkspace: Pair<WorkspaceRef, String>? = null

    fun prepareFollowSession(
        workspaceRef: WorkspaceRef,
        workspacePath: String,
        sessionId: String,
        messageId: String? = null,
        host: Host
    ) {
        if (workspacePath.isBlank() || sessionId.isBlank()) return
        pendingNewSessionWorkspace = null
        pendingExternalSession = null
        val focus = _workspaceFocus.value
        if (focus.path == workspacePath && focus.ref == workspaceRef) {
            pendingFollowSession = null
            host.leaveExternalSession()
            selectIfChanged(sessionId)
            if (messageId != null) host.revealMessage(sessionId, messageId)
            return
        }
        pendingFollowSession = PendingFollowSession(workspaceRef, workspacePath, sessionId, messageId)
        host.leaveExternalSession()
    }

    /** 组内新建：切区落地后再创建会话；焦点已在目标工作区时返回 true，由调用方立即新建。 */
    fun prepareNewSessionInWorkspace(workspaceRef: WorkspaceRef, workspacePath: String, host: Host): Boolean {
        if (workspacePath.isBlank()) return false
        pendingFollowSession = null
        pendingExternalSession = null
        val focus = _workspaceFocus.value
        if (focus.ref == workspaceRef && focus.path == workspacePath) {
            return true
        }
        pendingNewSessionWorkspace = workspaceRef to workspacePath
        host.leaveExternalSession()
        return false
    }

    /** 打开归属到其他工作区的外部会话：切区落地后再打开；焦点已在目标工作区时返回 true，由调用方立即打开。 */
    fun prepareOpenExternalSession(
        workspaceRef: WorkspaceRef,
        workspacePath: String,
        session: ExternalSessionSummary,
        host: Host
    ): Boolean {
        if (workspacePath.isBlank()) return true
        pendingFollowSession = null
        pendingNewSessionWorkspace = null
        val focus = _workspaceFocus.value
        if (focus.ref == workspaceRef && focus.path == workspacePath) {
            return true
        }
        pendingExternalSession = PendingExternalSession(workspaceRef, workspacePath, session)
        host.leaveExternalSession()
        return false
    }

    /** 若当前选中的本地会话已被删除或移走，切到当前工作区其余会话；都没有时先问插件，再回退补建空会话。 */
    suspend fun ensureCurrentSelection(host: Host) {
        val focus = _workspaceFocus.value
        val ref = focus.ref ?: return
        if (focus.path.isBlank()) return
        val curId = _currentSessionId.value
        if (curId != null) {
            val cur = sessionUseCase.getSessionById(curId)
            val scope = currentQueryScope()
            if (cur != null && scope != null && scope.belongsTo(cur, ref, focus.path)) return
        }
        val nextId = workspaceSessionsSnapshot(focus).firstOrNull { it.parentId == null }?.id
            ?: createSessionForWorkspace(ref, focus.path, host)
            ?: return
        select(nextId)
    }

    /**
     * 自动补建会话前先问工作区所属插件：声明了 createSession 的来源接管时直接打开外部会话并返回 null；
     * 不接管或调用失败时回退本地新建，保证自动路径总有可用会话。
     */
    private suspend fun createSessionForWorkspace(workspaceRef: WorkspaceRef, workspacePath: String, host: Host): String? {
        val created = runCatching {
            externalSessionPort.createSessionInWorkspace(workspaceRef.backendInstanceId, workspaceRef.workspaceId)
        }.onFailure {
            FileLogger.w(TAG, "插件接管自动新建会话失败，回退本地新建: ${workspaceRef.stableKey}", it)
        }.getOrNull()
        if (created != null) {
            host.openExternalSession(created)
            return null
        }
        return createAndUpsertSession(workspaceRef, workspacePath)
    }

    internal data class WorkspaceFocus(val ref: WorkspaceRef?, val path: String)

    private val _workspaceFocus = MutableStateFlow(WorkspaceFocus(null, ""))

    private fun applyCurrentWorkspace(workspace: Workspace, host: Host) {
        val focus = WorkspaceFocus(workspace.ref, workspace.path)
        if (_workspaceFocus.value == focus && _currentWorkspaceModel.value?.ref == workspace.ref) return
        select(null)
        _isLoadingSessions.value = true
        _currentWorkspaceModel.value = workspace
        _workspaceFocus.value = focus
        _currentWorkspace.value = workspace.path
        // 搜索限定当前后端可见工作区；切区后旧结果无意义。
        host.onFocusReplaced()
    }

    /** 切后端期间 current 会短暂为 null：清空焦点，避免把旧路径套到新后端上读文件。 */
    private fun clearCurrentWorkspace(host: Host) {
        if (_workspaceFocus.value.path.isBlank() && _currentWorkspaceModel.value == null) return
        select(null)
        _isLoadingSessions.value = true
        _currentWorkspaceModel.value = null
        _workspaceFocus.value = WorkspaceFocus(null, "")
        _currentWorkspace.value = ""
        host.onFocusReplaced()
    }

    data class WorkspaceQueryScope(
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

    fun currentQueryScope(): WorkspaceQueryScope? =
        buildQueryScope(workspaceRepository.workspaces.value, _workspaceFocus.value)

    /** 当前后端可见工作区范围的变化流（已去重），供会话列表订阅。 */
    fun queryScope(): Flow<WorkspaceQueryScope?> =
        combine(workspaceRepository.workspaces, _workspaceFocus) { workspaces, focus ->
            buildQueryScope(workspaces, focus)
        }.distinctUntilChanged()

    /** 可见工作区范围的每次变化（不去重），供聊天记录搜索重新查询。 */
    fun queryScopeChanges(): Flow<WorkspaceQueryScope?> =
        combine(workspaceRepository.workspaces, _workspaceFocus) { workspaces, focus ->
            buildQueryScope(workspaces, focus)
        }

    /** 属于指定工作区（含其 legacy 唯一路径）的会话 id，供删除工作区前的占用检查。 */
    fun sessionIdsInWorkspace(workspaceRef: WorkspaceRef, workspacePath: String, sessions: List<ChatSession>): List<String> {
        val scope = currentQueryScope()
            ?: buildQueryScope(workspaceRepository.workspaces.value, WorkspaceFocus(workspaceRef, workspacePath))
            ?: return emptyList()
        return sessions.filter { scope.belongsTo(it, workspaceRef, workspacePath) }.map { it.id }
    }

    suspend fun hasSession(sessionId: String): Boolean = sessionUseCase.getSessionById(sessionId) != null

    /** 冷启动收尾：上次进程被杀时残留的「执行中」工具回填为「已中断」；在后台执行，不阻塞首屏。 */
    suspend fun cleanupColdStart() {
        sessionUseCase.initColdStartCleanup()
    }

    /**
     * 当前选中会话的完整信息（根会话与子会话通用；null 表示尚未解析出会话）：
     * 外部会话经 [externalSession] 映射，本地会话走 Room 流。
     */
    fun currentSession(
        externalActive: StateFlow<ExternalSessionSummary?>,
        externalSession: (ExternalSessionSummary) -> ChatSession
    ): Flow<ChatSession?> = combine(_currentSessionId, externalActive) { id, ext -> id to ext }
        .flatMapLatest { (id, ext) ->
            when {
                ext != null -> flowOf(externalSession(ext))
                id == null -> flowOf(null)
                else -> chatSessionRepository.getByIdFlow(id)
            }
        }

    private fun WorkspaceQueryScope.belongsTo(
        session: ChatSession,
        ref: WorkspaceRef?,
        path: String
    ): Boolean = (ref != null && session.workspaceRef == ref) ||
        (session.workspaceRef == null && session.workspacePath == path && path in legacyPaths)

    private fun WorkspaceQueryScope.legacyIn(): List<String> = legacyPaths.ifEmpty { listOf(LEGACY_NONE_PATH) }

    /** 当前后端可见工作区的根会话快照，供启动/切区选择最近、空会话。 */
    private suspend fun workspaceSessionsSnapshot(focus: WorkspaceFocus): List<ChatSession> {
        val scope = buildQueryScope(workspaceRepository.workspaces.value, focus) ?: return emptyList()
        return chatSessionRepository.getAllSessionsByBackendWorkspacesOnce(
            scope.instanceId,
            scope.workspaceIds,
            scope.legacyIn()
        ).filter { it.parentId == null && scope.belongsTo(it, focus.ref, focus.path) }
    }

    /** 指定会话是否属于目标工作区（根/子代理均可）；legacy 仅在路径无歧义时通过。 */
    private suspend fun sessionInWorkspace(focus: WorkspaceFocus, sessionId: String): ChatSession? {
        val scope = buildQueryScope(workspaceRepository.workspaces.value, focus) ?: return null
        val session = chatSessionRepository.getById(sessionId) ?: return null
        return session.takeIf { scope.belongsTo(it, focus.ref, focus.path) }
    }

    /** 每个工作区首次进入时回收多余空会话；避免重复扫描覆盖运行中的新会话。 */
    private val recycledWorkspaceKeys = mutableSetOf<String>()

    /** 当前后端所有可见工作区的会话（root + 子代理）。 */
    fun allSessions(): Flow<List<ChatSession>> = queryScope()
        .flatMapLatest { scope ->
            if (scope == null) flowOf(emptyList())
            else chatSessionRepository.getAllSessionsByBackendWorkspaces(
                scope.instanceId,
                scope.workspaceIds,
                scope.legacyIn()
            )
        }
        .onEach { _isLoadingSessions.value = false }

    /** 侧栏分组：工作区组（含归属到它的外部会话）与未能对应已注册工作区的兜底外部会话组。 */
    data class SidebarSessionGroups(
        val workspace: List<WorkspaceSessionGroup>,
        val unplacedExternal: List<ExternalSessionGroup>
    )

    /** 侧边栏按当前执行后端的工作区分组，组内为根会话与归属到该工作区的外部会话。 */
    fun sidebarGroups(
        sessions: Flow<List<ChatSession>>,
        externalGroups: Flow<List<ExternalSessionGroup>>
    ): Flow<SidebarSessionGroups> =
        combine(workspaceRepository.workspaces, _workspaceFocus, sessions, externalGroups) { workspaces, focus, sessionList, extGroups ->
            val scope = buildQueryScope(workspaces, focus)
            val roots = sessionList.filter { it.parentId == null }
            val focusInstance = focus.ref?.backendInstanceId
            val visibleWorkspaces = if (focusInstance == null) workspaces
            else workspaces.filter { it.ref.backendInstanceId == focusInstance }
            val externalByRef = extGroups.asSequence()
                .flatMap { it.sessions.asSequence() }
                .mapNotNull { session -> ExternalSessionPlacement.workspaceRefOf(session, workspaces)?.let { it to session } }
                .groupBy({ it.first }, { it.second })
            val workspace = visibleWorkspaces.sortedWith(
                compareBy<Workspace> { it.name.lowercase() }.thenBy { it.id }
            ).map { ws ->
                WorkspaceSessionGroup(
                    ref = ws.ref,
                    name = ws.name,
                    path = ws.path,
                    type = ws.type,
                    available = ws.available,
                    worktreeParentPath = ws.worktreeParentPath,
                    sessions = if (scope == null) emptyList() else roots
                        .filter { scope.belongsTo(it, ws.ref, ws.path) },
                    externalSessions = if (scope == null) emptyList() else externalByRef[ws.ref].orEmpty()
                )
            }
            SidebarSessionGroups(
                workspace = workspace,
                unplacedExternal = ExternalSessionPlacement.unplacedGroups(extGroups, workspaces)
            )
        }

    /** 当前焦点工作区的根会话。 */
    fun sessions(groups: Flow<List<WorkspaceSessionGroup>>): Flow<List<ChatSession>> =
        combine(groups, _workspaceFocus) { sessionGroups, focus ->
            sessionGroups.firstOrNull { it.ref == focus.ref }?.sessions.orEmpty()
        }

    /** 所有根会话的子代理，按父会话 id 分组，供侧边栏会话行就地展开。 */
    fun subSessions(sessions: Flow<List<ChatSession>>): Flow<Map<String, List<ChatSession>>> =
        sessions.map { list ->
            list.filter { it.parentId != null }
                .groupBy { it.parentId!! }
        }

    /** 订阅当前工作区：首屏按配置决定是立即落地还是等调用方配置后再落地。 */
    suspend fun observeCurrentWorkspace(host: Host) {
        workspaceRepository.current.collect { workspace ->
            if (workspace == null) {
                if (restoreSavedSessionConfigured) clearCurrentWorkspace(host) else pendingInitialWorkspace = null
                return@collect
            }
            if (!restoreSavedSessionConfigured) {
                pendingInitialWorkspace = workspace
            } else {
                applyCurrentWorkspace(workspace, host)
            }
        }
    }

    /**
     * 工作区焦点变化时的会话落点：待跟进/待新建会话、上次选中、启动模式与空会话回收。
     * [scope] 用于启动不随焦点变化取消的后台回收任务。
     */
    suspend fun observeWorkspaceFocus(host: Host, scope: CoroutineScope) {
        _workspaceFocus.collectLatest { focus ->
            val path = focus.path
            val ref = focus.ref ?: return@collectLatest
            if (path.isBlank()) return@collectLatest
            host.resetExternalForWorkspaceSwitch()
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
            val targetId: String? = if (pendingNew != null) {
                mcpManager.reconnectUnconnectedAsync()
                val newId = createAndUpsertSession(ref, path)
                observationEvents.sessionCreated(newId, source = "user", workspaceRef = ref)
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
                ) ?: createSessionForWorkspace(ref, path, host)
            }
            if (targetId != null) select(targetId)
            if (targetId != null && targetId == pendingSessionId) pending?.messageId?.let { host.revealMessage(targetId, it) }
            pendingExternalSession?.takeIf { it.ref == ref && it.workspacePath == path }?.let { pendingExternal ->
                pendingExternalSession = null
                host.openExternalSession(pendingExternal.session)
            }
            // 显式固定了初始模式时，复用的空会话也要跟上，否则改完设置回到聊天页看到的仍是旧模式；
            // 「记住上次选择」不动它：空会话自己的模式就是用户上次的选择。
            if (targetId != null && targetId == emptyRecentSessionId) {
                val explicit = generalSettingsRepository.explicitSessionMode()
                val current = roots.firstOrNull { it.id == targetId }?.mode
                if (explicit != null && current != null && current != explicit) {
                    sessionUseCase.updateMode(targetId, explicit.name)
                }
            }

            // 空会话回收每个工作区首次进入时执行一次；删除前重查 busy 家族与消息，避免刮掉刚开始执行的会话。
            val staleEmptyIds = if (recycledWorkspaceKeys.add(ref.stableKey)) {
                roots.filter { it.id != targetId && !messageRepository.hasMessages(it.id) }.map { it.id }
            } else {
                emptyList()
            }
            if (staleEmptyIds.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    staleEmptyIds.forEach { id ->
                        val family = listOf(id) + chatSessionRepository.getSubSessionsByParentOnce(id).map { it.id }
                        val busy = family.any { sessionId ->
                            agentRunManager.isSessionRunning(sessionId) ||
                                sessionId in agentRunManager.runningCommandSessions.value ||
                                agentRunManager.queuedRequests.value[sessionId].orEmpty().isNotEmpty()
                        }
                        if (!busy && !messageRepository.hasMessages(id)) {
                            sessionUseCase.deleteSession(id)
                        }
                    }
                }
            }
        }
    }

    /** 记住当前会话：Activity 被回收重建后按它恢复。 */
    suspend fun observeSelectionPersistence() {
        combine(_currentSessionId, _currentWorkspace) { id, ws -> id to ws }
            .collect { (id, ws) ->
                if (id != null && ws.isNotBlank()) {
                    sessionSelectionStore.save(id, ws)
                }
            }
    }

    /** 新建会话；工作区里已有空会话时直接切过去复用（当前会话为空则优先），避免堆积空会话。 */
    suspend fun newSession(host: Host) {
        host.leaveExternalSession()
        val focus = _workspaceFocus.value
        val ref = focus.ref
        val ws = focus.path
        if (ws.isBlank() || ref == null) return
        val curId = _currentSessionId.value
        val scope = currentQueryScope()
        val currentBelongs = curId?.let { id ->
            sessionUseCase.getSessionById(id)?.let { scope?.belongsTo(it, ref, ws) == true }
        } == true
        val reusableId = if (curId != null && currentBelongs && sessionUseCase.isSessionEmpty(curId)) {
            curId
        } else {
            workspaceSessionsSnapshot(focus)
                .filter { !messageRepository.hasMessages(it.id) }
                .maxByOrNull { it.updatedAt }?.id
        }
        if (reusableId != null) {
            select(reusableId)
            return
        }
        // 新会话时异步重连未连接的 MCP server，让 manageMcp 新增的配置真正生效；
        // 不阻塞会话创建——MCP 环境未就绪/超时时不能卡住「新建会话」。
        mcpManager.reconnectUnconnectedAsync()
        val sid = createAndUpsertSession(ref, ws)
        observationEvents.sessionCreated(sid, source = "user", workspaceRef = ref)
        select(sid)
    }

    /** 内置工作流 id 归一：空串与内置工作流都视为「未选中」。 */
    fun normalizedWorkflowId(workflowId: String?): String? =
        workflowId?.trim()?.takeIf {
            it.isNotEmpty() && it != AgentWorkflowRegistry.BUILTIN_WORKFLOW_ID
        }

    suspend fun deleteSessions(ids: Set<String>, host: Host) {
        if (ids.isEmpty()) return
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
            agentRunManager.clearSessionRuntimeState(sid)
        }
        host.onSessionsDeleted(allDeletedIds)

        if (_currentSessionId.value in allDeletedIds) {
            select(nextSessionIdInCurrentWorkspace())
        }
    }

    suspend fun deleteSession(id: String, host: Host) {
        // 删掉运行中的子代理时先取它的父会话与标题（删库后就取不到了），稍后告知父代理。
        // 删的是父会话时无需通知（父会话本身也没了），但级联删掉的子会话仍要交回并发槽位。
        val deletedSession = sessionUseCase.getSessionById(id)
        val stoppedSubAgent = deletedSession?.takeIf { it.parentId != null && subAgentEventBus.release(id) }

        checkpointManager.clearSessionCheckpoints(id)
        val deletedIds = sessionUseCase.deleteSession(id)

        deletedIds.forEach { sid ->
            agentRunManager.clearSessionRuntimeState(sid)
        }
        host.onSessionsDeleted(deletedIds.toSet())

        if (_currentSessionId.value in deletedIds) {
            select(nextSessionIdInCurrentWorkspace())
        }

        stoppedSubAgent?.let { sub ->
            agentRunManager.notifyParentSubAgentStopped(
                parentSessionId = sub.parentId!!,
                subSessionId = sub.id,
                title = sub.title,
                detail = context.getString(R.string.chat_subagent_deleted_detail)
            )
        }
    }

    /** 重命名会话标题。仅更新 title，不改 updatedAt，列表顺序保持不变。 */
    suspend fun renameSession(id: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        sessionUseCase.updateTitle(id, trimmed)
    }

    /** 置顶/取消置顶会话。置顶后排在列表最前（置顶分组），不改 updatedAt。 */
    suspend fun togglePinSession(id: String, sessions: List<ChatSession>) {
        val pinned = sessions.find { it.id == id }?.isPinned ?: return
        sessionUseCase.updatePinned(id, !pinned)
    }

    /**
     * 从指定消息处分叉新会话：复制该消息（含）之前的全部消息，标题「Fork of 原标题」，
     * 复制 provider/model/mode/思考档位/目标等配置，token 计数按复制消息重算，不复制
     * checkpoint/todo/LLM 调用记录（分叉是干净副本），完成后切换到新会话。
     *
     * 截断点按 timestamp 取前缀，与 rewind 同口径；被上下文压缩吞掉的旧消息 UI 不展示、
     * 选不中，分叉点必在压缩摘要之后，摘要行按时间戳自然随副本带走，回放上下文完整。
     */
    suspend fun forkFromMessage(messageId: String, host: Host) {
        val sourceId = _currentSessionId.value ?: return
        try {
            val target = messageRepository.getMessageById(messageId) ?: return
            if (target.sessionId != sourceId) return
            if (target.isCompactionMarker || target.isContextSummary) return
            val source = chatSessionRepository.getById(sourceId) ?: return

            val copied = trimIncompleteTurnTail(
                messageRepository.getMessagesBySessionOnce(sourceId).filter { it.timestamp <= target.timestamp }
            )
            if (copied.isEmpty()) return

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
            chatSessionRepository.upsert(fork)
            messageRepository.insertAll(
                copied.map { it.copy(id = UUID.randomUUID().toString(), sessionId = fork.id) }
            )
            host.leaveExternalSession()
            selectIfChanged(fork.id)
        } catch (e: Exception) {
            FileLogger.e(TAG, "分叉会话失败", e)
        }
    }

    /** 导出单个会话为无密码备份格式（tar.gz），流式写入 [output]（调用方打开，本方法负责关闭）。 */
    suspend fun exportSession(sessionId: String, output: OutputStream): Boolean {
        return try {
            backupManager.exportSession(sessionId, output)
            true
        } catch (e: Exception) {
            FileLogger.e(TAG, "exportSession failed", e)
            false
        } finally {
            runCatching { output.close() }
        }
    }

    suspend fun setMode(sessionId: String, mode: AgentMode) {
        val workspaceRef = observationEvents.captureWorkspaceRef()
        val previous = sessionUseCase.updateMode(sessionId, mode.name) ?: return
        // 只有用户在工具栏的主动切换才计入「上次选择」；AI 经 planMode 进出 PLAN 与 goal 强切 BUILD 都不算。
        sessionModeMemory.rememberUserMode(mode)
        observationEvents.modeChanged(sessionId, previous.name, mode.name, source = "user", workspaceRef = workspaceRef)
        // 工作期间切换：把新模式作为系统事件投递给运行中的 agent，本轮即时生效（见 StatefulAgentWorkflow）。
        // 连续切换时队列只保留最新一次，AI 只看到最终模式而非中间状态。
        // 空闲时无需投递——下一轮开轮会按新模式注入一次提醒。
        if (agentRunManager.isSessionRunning(sessionId)) {
            agentNotificationCenter.enqueue(
                sessionId,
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

    suspend fun setReasoningEffort(sessionId: String, effort: ReasoningEffort) {
        val previous = sessionUseCase.getSessionById(sessionId)?.reasoningEffort?.name
        sessionUseCase.updateReasoningEffort(sessionId, effort.name)
        observationEvents.reasoningEffortChanged(
            sessionId = sessionId,
            previousEffort = previous,
            effort = effort.name,
            workspaceRef = observationEvents.captureWorkspaceRef()
        )
        // 同步记忆到模型级默认档位，供后续新建会话沿用
        val s = sessionUseCase.getSessionById(sessionId)
        val pid = s?.providerId
        val model = s?.model
        if (!pid.isNullOrBlank() && !model.isNullOrBlank()) {
            modelReasoningEffortRepository.set(pid, model, effort.name)
        }
    }

    suspend fun setFastMode(sessionId: String, enabled: Boolean) {
        sessionUseCase.updateFastMode(sessionId, enabled)
    }

    suspend fun setWorkflow(sessionId: String, normalizedWorkflowId: String?) {
        val existing = sessionUseCase.getSessionById(sessionId)
        if (existing?.workflowId == normalizedWorkflowId) return
        sessionUseCase.updateWorkflow(sessionId, normalizedWorkflowId, workflowState = null)
    }

    suspend fun setProviderModel(sessionId: String, providerId: String, model: String) {
        agentRunManager.clearContextUsage(sessionId)
        val workspaceRef = observationEvents.captureWorkspaceRef()
        val previous = sessionUseCase.changeProviderModel(sessionId, providerId, model) ?: return
        observationEvents.modelChanged(sessionId, previous.providerId, previous.model, providerId, model, workspaceRef)
        agentRunManager.clearContextUsage(sessionId)
        // 空会话中的选择视为「新会话默认模型」，供下次新建会话沿用
        if (sessionUseCase.isSessionEmpty(sessionId)) {
            defaultModelSettingsRepository.setDefaultModel(providerId, model)
        }
    }

    /** 「思考自动展开」偏好：没有手动展开/收起记录的思考卡片默认是否展开正文。 */
    fun autoExpandReasoning(): Flow<Boolean> = generalSettingsRepository.autoExpandReasoningFlow

    /** 当前会话的 todo 列表。 */
    fun todoItems(currentSessionId: StateFlow<String?>): Flow<List<TodoItem>> = currentSessionId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList())
            else todoRepository.observeBySession(id)
        }

    private suspend fun nextSessionIdInCurrentWorkspace(): String? {
        val focus = _workspaceFocus.value
        val ref = focus.ref ?: return null
        if (focus.path.isBlank()) return null
        return workspaceSessionsSnapshot(focus).firstOrNull()?.id
            ?: createAndUpsertSession(ref, focus.path)
    }

    /** 当前没有选中会话时补选或补建一个，返回会话 id。 */
    suspend fun ensureSession(): String {
        _currentSessionId.value?.let { return it }
        val focus = _workspaceFocus.value
        val ref = focus.ref
        if (focus.path.isBlank() || ref == null) return ""
        val id = workspaceSessionsSnapshot(focus).firstOrNull()?.id
            ?: createAndUpsertSession(ref, focus.path)
        select(id)
        return id
    }

    /** 新建会话并落库，返回 id。 */
    private suspend fun createAndUpsertSession(workspaceRef: WorkspaceRef, workspacePath: String): String {
        val s = createSession(workspaceRef, workspacePath)
        sessionUseCase.upsertSession(s)
        return s.id
    }

    /**
     * 创建新会话并按「新会话默认模型」绑定 provider/model、按「新会话默认模式」设定初始模式；未设置默认模型时回退全局 active provider。
     * 所有新建会话的入口（冷启动、新建、删除兜底、ensureSession）都走这里；插件为该工作区声明过默认模型时优先用它。
     */
    private suspend fun createSession(workspaceRef: WorkspaceRef, workspacePath: String): ChatSession {
        val declared = workspaceModelPreferences.defaultModelFor(workspaceRef.backendInstanceId, workspaceRef.workspaceId)
        val providerId = declared?.first
            ?: defaultModelSettingsRepository.getDefaultProviderId().takeIf { it.isNotBlank() }
        val model = declared?.second
            ?: defaultModelSettingsRepository.getDefaultModel().takeIf { it.isNotBlank() }
        val effort = if (providerId != null && model != null) {
            modelReasoningEffortRepository.get(providerId, model) ?: ReasoningEffort.MEDIUM.name
        } else {
            ReasoningEffort.MEDIUM.name
        }
        return sessionUseCase.newSession(
            workspaceRef = workspaceRef,
            workspacePath = workspacePath,
            providerId = providerId,
            model = model,
            reasoningEffort = effort,
            mode = generalSettingsRepository.newSessionMode()
        )
    }

    /**
     * 截齐尾部不完整的轮次：末尾是 TOOL 行（配对的 assistant 工具调用被截走）或带
     * toolCalls 的 ASSISTANT 行（工具结果在截断点之后）时从末尾逐行丢弃，保证副本
     * 以完整轮次收尾——否则回放时出现悬挂 tool_use，Anthropic 等端点会直接 400。
     */
    private fun trimIncompleteTurnTail(messages: List<AgentMessageRecord>): List<AgentMessageRecord> {
        var result = messages
        while (result.isNotEmpty()) {
            val last = result.last()
            val incomplete = last.role == MessageRole.TOOL ||
                (last.role == MessageRole.ASSISTANT && !last.toolCallsJson.isNullOrBlank())
            if (!incomplete) break
            result = result.dropLast(1)
        }
        return result
    }

    private companion object {
        const val TAG = "AIAgentViewModel"

        /** 空 legacy 列表的占位路径，避免 Room 生成空 IN 列表。 */
        const val LEGACY_NONE_PATH = "\u0000"
    }
}

/** 启动时落到哪个会话：待跟进会话 > 恢复上次选中 > 运行中的上次会话 > 按启动模式选最近/空会话，都没有则新建。 */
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
