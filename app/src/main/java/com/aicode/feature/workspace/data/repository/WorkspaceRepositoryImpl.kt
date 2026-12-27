package com.aicode.feature.workspace.data.repository

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ActiveWorkspacePathSource
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.RemoteConnectionConfig
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.execution.domain.WorkspaceDiscoveryMode
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.plugin.runtime.PluginExecutionBackendAdapter
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.workspace.domain.CredentialInjectSettings
import com.aicode.feature.workspace.domain.PluginWorkspaceSource
import com.aicode.feature.workspace.domain.UriPathResolver
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.WORKTREES_DIR
import com.aicode.feature.workspace.domain.uniqueName
import com.aicode.feature.workspace.domain.WorkspaceRemovalSettings
import com.aicode.core.workspace.model.BrowserWorkspaceState
import com.aicode.core.workspace.model.BrowserWorkspaceToken
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceSidebarPreferences
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.core.workspace.model.WorkspaceRef
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.workspaceDataStore by preferencesDataStore(
    name = "workspace_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 管理 App 内的"工作区/项目"。
 *
 * **本地模式**：所有项目放在内部私有目录 `filesDir/projects/<name>` 下——ext4 真实路径，
 * [java.io.File] 工具与 PRoot 容器挂载都能直接使用，无需运行时存储权限，且支持 symlink。
 *
 * **远程模式**：工作区 = 远程 SSH 服务器上 `remoteWorkspacePath` 下的子文件夹。
 * 列表/新建/删除通过 SFTP 操作远程目录，[Workspace.path] 为远程绝对路径。
 *
 * 当前选择与内置工作区 ID 按后端实例持久化；路径仅用于定位目录。
 */
@Singleton
class WorkspaceRepositoryImpl internal constructor(
    private val context: Context,
    private val executionBackendRegistry: ExecutionBackendRegistry,
    private val browserWorkspaceState: BrowserWorkspaceState,
    private val pluginWorkspaceSource: PluginWorkspaceSource,
    private val remoteSshConnection: RemoteSshConnection,
    private val pathHomeResolver: PathHomeResolver,
    private val sessionUseCase: SessionUseCase,
    private val chatSessionRepository: ChatSessionRepository,
    private val generalSettingsRepository: WorkspaceRemovalSettings,
    private val credentialInjectSettings: CredentialInjectSettings,
    private val worktreeManager: WorktreeManager,
    private val scope: CoroutineScope
) : WorkspaceRepository {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        executionBackendRegistry: ExecutionBackendRegistry,
        browserWorkspaceState: BrowserWorkspaceState,
        pluginWorkspaceSource: PluginWorkspaceSource,
        remoteSshConnection: RemoteSshConnection,
        pathHomeResolver: PathHomeResolver,
        sessionUseCase: SessionUseCase,
        chatSessionRepository: ChatSessionRepository,
        generalSettingsRepository: WorkspaceRemovalSettings,
        credentialInjectSettings: CredentialInjectSettings,
        worktreeManager: WorktreeManager
    ) : this(
        context = context,
        executionBackendRegistry = executionBackendRegistry,
        browserWorkspaceState = browserWorkspaceState,
        pluginWorkspaceSource = pluginWorkspaceSource,
        remoteSshConnection = remoteSshConnection,
        pathHomeResolver = pathHomeResolver,
        sessionUseCase = sessionUseCase,
        chatSessionRepository = chatSessionRepository,
        generalSettingsRepository = generalSettingsRepository,
        credentialInjectSettings = credentialInjectSettings,
        worktreeManager = worktreeManager,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )

    private val localAccess = LocalWorkspaceAccess(context) { readExternalWorkspaces() }
    private val remoteAccess = RemoteSshWorkspaceAccess(
        executionBackendRegistry,
        remoteSshConnection,
        pathHomeResolver,
        credentialInjectSettings
    )
    private val pluginAccess = PluginWorkspaceAccess()

    private fun accessFor(backend: ExecutionBackend): WorkspaceAccess = when {
        isBuiltinLocal(backend) -> localAccess
        isBuiltinRemoteSsh(backend) -> remoteAccess
        else -> pluginAccess
    }

    private class BackendOperation(
        val backend: ExecutionBackend,
        val instanceId: String,
        val backendGeneration: Long
    ) {
        val mutex = Mutex()
        val initialization = Mutex()
        @Volatile
        var initialized = false
        @Volatile
        var initializedRemoteConfig: RemoteConnectionConfig? = null
    }

    private val browserWorkspace = browserWorkspaceState
    private val operationLock = browserWorkspace.lock
    private val currentTransition = Mutex()
    @Volatile
    private var currentOperation = synchronized(operationLock) {
        activeBackend().let { BackendOperation(it, it.instanceId, browserWorkspace.backendGeneration) }
    }

    private fun operation(): BackendOperation = currentOperation

    override val browserWorkspaceToken: StateFlow<BrowserWorkspaceToken?> get() = browserWorkspace.token

    override fun bindBrowserWorkspace(expectedRef: WorkspaceRef?): BrowserWorkspaceToken? = synchronized(operationLock) {
        browserWorkspace.token.value?.takeIf { it.workspaceRef == expectedRef && _current.value?.ref == expectedRef }
    }

    internal suspend fun withCurrentWorkspace(expectedRef: WorkspaceRef?, action: suspend () -> Boolean): Boolean =
        currentTransition.withLock {
            if (_current.value?.ref != expectedRef) return@withLock false
            action()
        }

    override fun isInitializedForActiveBackend(): Boolean = synchronized(operationLock) {
        isInitializedFor(currentOperation, activeBackend())
    }

    private fun isInitializedFor(operation: BackendOperation, backend: ExecutionBackend): Boolean =
        operation.initialized && operation.backend === backend &&
            operation.backendGeneration == browserWorkspace.backendGeneration &&
            (!isBuiltinRemoteSsh(backend) || operation.initializedRemoteConfig == remoteSshConnection.config)

    private suspend fun checkCurrent(operation: BackendOperation) {
        currentCoroutineContext().ensureActive()
        requireCurrent(operation)
    }

    private fun requireCurrent(operation: BackendOperation) {
        synchronized(operationLock) {
            if (currentOperation !== operation || operation.backendGeneration != browserWorkspace.backendGeneration ||
                activeBackend() !== operation.backend
            ) {
                throw CancellationException("Workspace backend changed")
            }
        }
    }

    private suspend fun publish(operation: BackendOperation, update: () -> Unit) {
        currentCoroutineContext().ensureActive()
        synchronized(operationLock) {
            requireCurrent(operation)
            update()
        }
    }

    /** 校验失败时给 UI 的提示文案（如目录不可写/无法解析），消费后置 null。 */
    private val _addError = MutableStateFlow<String?>(null)
    override val addError: StateFlow<String?> = _addError.asStateFlow()

    /** UI 消费添加失败提示后调用，清除待展示的文案。 */
    override fun consumeAddError() {
        _addError.value = null
    }

    /** 创建工作树失败原因（git 输出或校验提示），消费后清空。 */
    private val _worktreeError = MutableStateFlow<String?>(null)
    override val worktreeError: StateFlow<String?> = _worktreeError.asStateFlow()

    override fun consumeWorktreeError() {
        _worktreeError.value = null
    }

    companion object {
        private const val TAG = WORKSPACE_TAG
        private const val DEFAULT_WORKSPACE = "default"
        private val json = Json { ignoreUnknownKeys = true }

        /** 外部工作区记录 → 工作区列表；[isDir] 判定目录当前是否存在，决定 available。 */
        internal fun mapExternalWorkspaces(
            records: List<ExternalWorkspaceRecord>,
            isDir: (String) -> Boolean
        ): List<Workspace> = records.map { rec ->
            Workspace(
                name = rec.name,
                path = rec.path,
                type = WorkspaceType.EXTERNAL_LOCAL,
                available = isDir(rec.path)
            )
        }

        /** 合并主动扫描与插件注册工作区：按 [Workspace.id] 去重，注册项优先覆盖同 ID 扫描项。 */
        internal fun mergeWorkspaces(
            scanned: List<Workspace>,
            registered: List<Workspace>
        ): List<Workspace> {
            if (registered.isEmpty()) return scanned
            if (scanned.isEmpty()) return registered
            val merged = LinkedHashMap<String, Workspace>(scanned.size + registered.size)
            scanned.forEach { ws -> merged[ws.id] = ws }
            registered.forEach { ws -> merged[ws.id] = ws }
            return merged.values.toList()
        }
    }

    private fun currentWorkspaceKey(operation: BackendOperation) =
        stringPreferencesKey("current_workspace_ref_${operation.instanceId}")
    private val externalWarningDismissedKey = booleanPreferencesKey("external_workspace_warning_dismissed")
    override val externalWarningDismissed = context.workspaceDataStore.data
        .map { it[externalWarningDismissedKey] ?: false }

    override suspend fun setExternalWarningDismissed(dismissed: Boolean) {
        context.workspaceDataStore.edit { it[externalWarningDismissedKey] = dismissed }
    }

    /** 外部本地工作区列表（用户所选设备目录），JSON 序列化持久化，重启保留。 */
    private val externalWorkspacesKey = stringPreferencesKey("external_workspaces")

    private val _workspaces = MutableStateFlow<List<Workspace>>(emptyList())
    override val workspaces: StateFlow<List<Workspace>> = _workspaces.asStateFlow()

    /** 移除外部本地工作区时是否一并删除其聊天记录（供删除确认文案判断）。 */
    override val deleteExternalWorkspaceSessionsFlow: Flow<Boolean> =
        generalSettingsRepository.deleteExternalWorkspaceSessionsFlow

    private val _current = MutableStateFlow<Workspace?>(null)
    override val current: StateFlow<Workspace?> = _current.asStateFlow()

    // 初始化暂时清空 current 不代表用户离开了该工作区。
    private val _committedSelection = MutableStateFlow<Workspace?>(null)
    override val committedSelection: StateFlow<Workspace?> = _committedSelection.asStateFlow()

    /** 远程工作区初始化失败（根路径/默认工作区创建失败）的提示文案；UI 消费后置 null。 */
    private val _initError = MutableStateFlow<String?>(null)
    override val initError: StateFlow<String?> = _initError.asStateFlow()

    /** 当前后端实例的侧栏展示偏好；切换实例时整体替换，不读取其他实例的数据。 */
    private val sidebarPreferencesMutex = Mutex()
    private val _sidebarPreferences = MutableStateFlow(
        WorkspaceSidebarPreferences(backendInstanceId = activeBackend().instanceId)
    )
    override val sidebarPreferences: StateFlow<WorkspaceSidebarPreferences> = _sidebarPreferences.asStateFlow()

    /** UI 消费错误提示后调用，清除待展示的文案。 */
    override fun consumeInitError() {
        _initError.value = null
    }

    init {
        val initialBackendGeneration = currentOperation.backendGeneration
        scope.launch {
            browserWorkspace.backendChanges.collectLatest { generation ->
                try {
                    if (generation != initialBackendGeneration) {
                        initialize()
                    } else if (browserWorkspace.token.value == null) {
                        prepareBackend()
                    }
                } catch (e: CancellationException) {
                    currentCoroutineContext().ensureActive()
                } catch (e: Exception) {
                    FileLogger.w(TAG, "Workspace backend initialization failed", e)
                }
            }
        }
        scope.launch {
            pluginWorkspaceSource.workspacesByBackend
                .drop(1)
                .collect {
                    try {
                        handlePluginWorkspacesChanged()
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    }
                }
        }
        scope.launch {
            executionBackendRegistry.activeBackend
                .map { it.instanceId }
                .distinctUntilChanged()
                .collectLatest { instanceId ->
                    try {
                        loadSidebarPreferences(instanceId)
                    } catch (e: CancellationException) {
                        currentCoroutineContext().ensureActive()
                    } catch (e: Exception) {
                        FileLogger.w(TAG, "侧栏偏好加载失败", e)
                    }
                }
        }
    }

    /** 扫描并恢复上次选中的工作区；首次启动按后端发现模式决定是否创建默认工作区。应在 App/ViewModel 启动时调用一次。 */
    override suspend fun initialize() = withContext(Dispatchers.IO) {
        val operation = prepareBackend()
        operation.initialization.withLock {
            checkCurrent(operation)
            loadSidebarPreferences(operation.instanceId)
            val backend = operation.backend
            if (synchronized(operationLock) { isInitializedFor(operation, backend) }) return@withLock
            if (isBuiltinRemoteSsh(backend)) {
                waitForConnection(operation)
                if (!remoteSshConnection.isConnected() && _current.value?.instanceId == operation.instanceId) {
                    return@withLock
                }
            }
            refreshAndRestore(operation)
            val target = current.value?.takeIf { it.instanceId == operation.instanceId }
            val location = when {
                isBuiltinLocal(backend) -> localAccess.fallbackPath()
                isBuiltinRemoteSsh(backend) -> remoteSshConnection.config?.remoteWorkspacePath.orEmpty()
                else -> backend.displayName
            }
            FileLogger.i(TAG, "工作区初始化完成，后端: ${backend.id}，当前: ${target?.name}，根目录: $location")
        }
    }

    private suspend fun prepareBackend(): BackendOperation = currentTransition.withLock {
        synchronized(operationLock) {
            if (browserWorkspace.token.value != null) return@withLock prepareBackendLocked()
        }
        withContext(NonCancellable) {
            browserWorkspace.drainAndClear()
            synchronized(operationLock) { prepareBackendLocked() }
        }
    }

    private fun prepareBackendLocked(): BackendOperation {
        val backend = activeBackend()
        val generation = browserWorkspace.backendGeneration
        val changed = currentOperation.backendGeneration != generation
        if (changed || currentOperation.backend !== backend) {
            currentOperation = BackendOperation(backend, backend.instanceId, generation)
            if (changed) {
                publishCurrentLocked(null, browserReady = false)
                _workspaces.value = emptyList()
                _initError.value = null
            }
        }
        return currentOperation
    }

    private suspend fun setCurrent(
        operation: BackendOperation,
        target: Workspace?,
        commitSelection: Boolean = true,
        beforePublish: suspend () -> Unit = {}
    ) = currentTransition.withLock {
        checkCurrent(operation)
        val changed = synchronized(operationLock) {
            requireCurrent(operation)
            (_current.value?.ref != target?.ref).also { if (it) browserWorkspace.invalidate() }
        }
        try {
            if (changed) withContext(NonCancellable) { browserWorkspace.drainAndClear() }
            checkCurrent(operation)
            beforePublish()
            publish(operation) { publishCurrentLocked(target, commitSelection = commitSelection) }
        } catch (e: CancellationException) {
            synchronized(operationLock) {
                if (changed && operation.backendGeneration == browserWorkspace.backendGeneration) {
                    browserWorkspace.activate(_current.value?.ref)
                }
            }
            throw e
        }
    }

    private fun publishCurrentLocked(
        target: Workspace?,
        browserReady: Boolean = true,
        commitSelection: Boolean = false
    ) {
        if (browserReady) browserWorkspace.activate(target?.ref)
        _current.value = target
        if (commitSelection) _committedSelection.value = target
    }

    private suspend fun refreshAndRestore(operation: BackendOperation) {
        val backend = operation.backend
        checkCurrent(operation)
        if (isBuiltinRemoteSsh(backend)) ensureRemoteWorkspaceRoot(operation)
        refreshWorkspaces(operation)

        if (_workspaces.value.none { it.available }) {
            when (backend.capabilities.workspaceDiscovery) {
                WorkspaceDiscoveryMode.REGISTER -> {
                    // REGISTER 模式下列表暂时为空时等待插件主动推送，不强行创建本地 fallback 目录
                }
                WorkspaceDiscoveryMode.SCAN, WorkspaceDiscoveryMode.HYBRID -> {
                    when {
                        isBuiltinLocal(backend) -> createLocalFallbackWorkspace(operation)
                        isBuiltinRemoteSsh(backend) -> {
                            val fallbackName = uniqueName(DEFAULT_WORKSPACE, _workspaces.value.map { it.name }.toSet())
                            checkCurrent(operation)
                            val created = createWorkspace(operation, fallbackName)
                            if (created == null && remoteSshConnection.isConnected()) {
                                publish(operation) {
                                    _initError.value = context.getString(R.string.workspace_remote_default_create_failed)
                                }
                            }
                        }
                        else -> {
                            val adapter = backend as? PluginExecutionBackendAdapter
                            if (adapter != null && adapter.definition.handlers.workspaceCreate != null) {
                                val fallbackName = uniqueName(DEFAULT_WORKSPACE, _workspaces.value.map { it.name }.toSet())
                                val created = backendCall { adapter.createWorkspace(fallbackName) }
                                checkCurrent(operation)
                                if (created != null) {
                                    refreshWorkspaces(operation)
                                }
                            }
                        }
                    }
                }
            }
        }

        operation.mutex.withLock {
            checkCurrent(operation)
            if (_current.value == null) restoreAndActivate(operation)
            operation.initializedRemoteConfig = remoteSshConnection.config
            operation.initialized = true
        }
    }

    private suspend fun restoreAndActivate(operation: BackendOperation) {
        val target = restoreTargetWorkspace(operation)
        setCurrent(operation, target) { onWorkspaceActivated(operation, target) }
    }

    private suspend fun restoreTargetWorkspace(operation: BackendOperation): Workspace? {
        val savedKey = context.workspaceDataStore.data.first()[currentWorkspaceKey(operation)]
        checkCurrent(operation)
        val saved = savedKey?.let { key ->
            _workspaces.value.firstOrNull { it.id == key && it.instanceId == operation.instanceId }
        }
        val target = saved?.takeIf { it.available }
            ?: _workspaces.value.firstOrNull { it.available }
        if (saved != null && !saved.available) {
            publish(operation) {
                _initError.value = target?.let {
                    context.getString(R.string.workspace_unavailable_fallback, saved.name, it.name)
                } ?: context.getString(R.string.workspace_unavailable_current, saved.name)
            }
            FileLogger.w(TAG, "上次工作区不可用，回退: ${saved.name} -> ${target?.name}")
        }
        return target
    }

    private suspend fun onWorkspaceActivated(operation: BackendOperation, target: Workspace?) {
        checkCurrent(operation)
        val backend = operation.backend
        if (target == null || target.instanceId != operation.instanceId) return
        when {
            isBuiltinRemoteSsh(backend) -> {
                // 命令统一使用真实工作区路径作为 CWD，不再改写 ~/workspace 符号链接。
                checkCurrent(operation)
                remoteAccess.syncCredentials(target.path) { checkCurrent(operation) }
            }
            !isBuiltinLocal(backend) -> {
                (backend as? PluginExecutionBackendAdapter)?.let { adapter ->
                    pluginAccess.selectWorkspace(adapter, target)
                    checkCurrent(operation)
                }
            }
        }
    }

    private fun activeBackend(): ExecutionBackend = executionBackendRegistry.currentBackend()

    private fun isBuiltinLocal(backend: ExecutionBackend = activeBackend()): Boolean =
        backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID

    private fun isBuiltinRemoteSsh(backend: ExecutionBackend = activeBackend()): Boolean =
        backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID

    private suspend fun waitForConnection(operation: BackendOperation) {
        remoteAccess.waitForConnection(operation.backend, operation.instanceId) { checkCurrent(operation) }
    }

    /** 远程模式：确保 remoteWorkspacePath 存在（用户填写的路径可能尚不存在），不存在则 mkdir -p 创建。
     *  @return 是否成功；连接不可用时不提示直接返回 false。 */
    private suspend fun ensureRemoteWorkspaceRoot(operation: BackendOperation): Boolean =
        remoteAccess.ensureWorkspaceRoot(
            checkCurrent = { checkCurrent(operation) },
            onCreateFailed = {
                publish(operation) {
                    _initError.value = context.getString(R.string.workspace_remote_root_create_failed)
                }
            }
        )

    /** 重新扫描工作区可用性（打开面板、拔插存储后调用），失联项置灰并在必要时回退当前工作区。 */
    override suspend fun refreshAvailability() = withContext(Dispatchers.IO) {
        val operation = operation()
        if (isBuiltinRemoteSsh(operation.backend) && !remoteSshConnection.isConnected()) return@withContext
        val initialized = operation.mutex.withLock { operation.initialized }
        if (!initialized && _current.value?.instanceId == operation.instanceId) {
            initialize()
        } else if (initialized) {
            refreshAndRestore(operation)
            if (isBuiltinRemoteSsh(operation.backend)) {
                operation.mutex.withLock {
                    checkCurrent(operation)
                    operation.initializedRemoteConfig = remoteSshConnection.config
                }
            }
        }
    }

    private suspend fun handlePluginWorkspacesChanged() {
        val operation = operation()
        val backend = operation.backend
        val discovery = backend.capabilities.workspaceDiscovery
        if (discovery != WorkspaceDiscoveryMode.REGISTER && discovery != WorkspaceDiscoveryMode.HYBRID) {
            return
        }
        operation.mutex.withLock {
            val discovered = discoverWorkspaces(operation)
            publish(operation) { _workspaces.value = discovered }
            if (_current.value != null) {
                ensureCurrentReachable(operation)
            } else if (operation.initialized) {
                restoreAndActivate(operation)
            }
        }
    }

    /** 重新读取工作区目录列表。按后端发现模式（SCAN / REGISTER / HYBRID）获取并校验当前选中项。 */
    private suspend fun refreshWorkspaces(operation: BackendOperation) {
        operation.mutex.withLock {
            checkCurrent(operation)
            val discovered = discoverWorkspaces(operation)
            publish(operation) { _workspaces.value = discovered }
            ensureCurrentReachable(operation)
        }
    }

    private suspend fun discoverWorkspaces(operation: BackendOperation): List<Workspace> {
        checkCurrent(operation)
        val backend = operation.backend
        val discovered = when (backend.capabilities.workspaceDiscovery) {
            WorkspaceDiscoveryMode.SCAN -> scanWorkspacesFor(backend)
            WorkspaceDiscoveryMode.REGISTER -> pluginWorkspaceSource.workspacesFor(backend.id)
            WorkspaceDiscoveryMode.HYBRID -> {
                val scanned = scanWorkspacesFor(backend)
                val registered = pluginWorkspaceSource.workspacesFor(backend.id)
                mergeWorkspaces(scanned, registered)
            }
        }
        checkCurrent(operation)
        val bound = if (isBuiltinLocal(backend) || isBuiltinRemoteSsh(backend)) {
            bindBuiltinWorkspaceIds(operation, discovered)
        } else discovered.filter { it.id.isNotBlank() }.distinctBy { it.id }
        return bound.map { it.copy(backendId = backend.id, instanceId = operation.instanceId) }
    }

    private fun builtinLocator(workspace: Workspace) = "${workspace.type.name}:${workspace.name}"

    private suspend fun bindBuiltinWorkspaceIds(operation: BackendOperation, workspaces: List<Workspace>): List<Workspace> {
        val key = stringPreferencesKey("workspace_ids_${operation.instanceId}")
        var ids = emptyMap<String, String>()
        context.workspaceDataStore.edit { prefs ->
            checkCurrent(operation)
            val stored = prefs[key]?.let { json.decodeFromString<Map<String, String>>(it) }.orEmpty()
            ids = stored + workspaces.associate {
                val locator = builtinLocator(it)
                locator to (stored[locator] ?: UUID.randomUUID().toString())
            }
            prefs[key] = json.encodeToString(ids)
        }
        checkCurrent(operation)
        return workspaces.map { it.copy(id = ids.getValue(builtinLocator(it))) }
    }

    private suspend fun forgetBuiltinWorkspaceId(operation: BackendOperation, target: Workspace) {
        val key = stringPreferencesKey("workspace_ids_${operation.instanceId}")
        context.workspaceDataStore.edit { prefs ->
            checkCurrent(operation)
            val stored = prefs[key]?.let { json.decodeFromString<Map<String, String>>(it) }.orEmpty()
            prefs[key] = json.encodeToString(stored - builtinLocator(target))
        }
    }

    private suspend fun scanWorkspacesFor(backend: ExecutionBackend): List<Workspace> =
        accessFor(backend).listWorkspaces(backend)

    /**
     * 刷新后校验当前工作区：已被移除或不可用（目录被移动/删除）时回退到第一个可用工作区，
     * 并在实际发生切换时通过 [_initError] 提示用户。
     */
    private suspend fun ensureCurrentReachable(operation: BackendOperation) {
        checkCurrent(operation)
        val backend = operation.backend
        val current = _current.value?.takeIf { it.instanceId == operation.instanceId } ?: return
        val matched = _workspaces.value.firstOrNull { it.ref == current.ref }
        if (matched != null && matched.available) {
            setCurrent(operation, matched, commitSelection = false) {
                if (isBuiltinRemoteSsh(backend)) {
                    // SSH 重连会清掉本地的注入状态；即使工作区仍可用，也必须重新上传配置并恢复环境注入。
                    onWorkspaceActivated(operation, matched)
                }
            }
            return
        }
        val fallback = _workspaces.value.firstOrNull { it.available }
            ?: if (isBuiltinLocal(backend)) createLocalFallbackWorkspaceLocked(operation) else null
        setCurrent(operation, fallback) {
            context.workspaceDataStore.edit { prefs ->
                checkCurrent(operation)
                val key = currentWorkspaceKey(operation)
                if (fallback != null) {
                    prefs[key] = fallback.id
                } else {
                    prefs.remove(key)
                }
            }
            onWorkspaceActivated(operation, fallback)
        }
        if (fallback != null && fallback.ref != current.ref) {
            publish(operation) {
                _initError.value = context.getString(R.string.workspace_unavailable_fallback, current.name, fallback.name)
            }
        }
        FileLogger.w(TAG, "当前工作区不可用，回退: ${current.name} -> ${fallback?.name}")
    }

    private suspend fun createLocalFallbackWorkspace(operation: BackendOperation): Workspace? = operation.mutex.withLock {
        createLocalFallbackWorkspaceLocked(operation)
    }

    private suspend fun createLocalFallbackWorkspaceLocked(operation: BackendOperation): Workspace? {
        checkCurrent(operation)
        val fallbackName = uniqueName(DEFAULT_WORKSPACE, _workspaces.value.map { it.name }.toSet())
        if (!localAccess.createFallbackDirectory(fallbackName)) return null
        val discovered = discoverWorkspaces(operation)
        publish(operation) { _workspaces.value = discovered }
        return _workspaces.value.firstOrNull { it.name == fallbackName && it.available }
    }

    @Deprecated("Pass WorkspaceRef to keep backend instance identity")
    override suspend fun selectWorkspace(id: String) = selectWorkspace(WorkspaceRef(activeBackend().instanceId, id))

    override suspend fun selectWorkspace(ref: WorkspaceRef) {
        val operation = operation()
        if (ref.backendInstanceId != operation.instanceId) return
        withContext(Dispatchers.IO) {
            operation.mutex.withLock {
                checkCurrent(operation)
                val target = _workspaces.value.firstOrNull { it.ref == ref && it.available } ?: return@withLock
                setCurrent(operation, target) {
                    onWorkspaceActivated(operation, target)
                    context.workspaceDataStore.edit {
                        checkCurrent(operation)
                        it[currentWorkspaceKey(operation)] = target.id
                    }
                }
                FileLogger.i(TAG, "切换工作区: ${target.name} (${target.id})")
            }
        }
    }

    /**
     * 新建工作区目录。名称会被清洗为安全的文件夹名。
     * 本地模式在 filesDir/projects 下创建 name；远程模式 mkdirs remoteWorkspacePath/name；插件后端委托给 `workspaceCreate`。
     * @return 创建成功的 [Workspace]；名称非法或已存在返回 null。
     */
    override suspend fun createWorkspace(rawName: String): Workspace? {
        val operation = operation()
        val created = withContext(Dispatchers.IO) { createWorkspace(operation, rawName) }
        checkCurrent(operation)
        return created
    }

    private suspend fun createWorkspace(operation: BackendOperation, rawName: String): Workspace? {
        val backend = operation.backend
        checkCurrent(operation)
        val name = sanitize(rawName)
        if (name.isEmpty() || name == "." || name == "..") {
            FileLogger.w(TAG, "新建工作区失败：名称非法 '$rawName'")
            return null
        }
        val existingNames = _workspaces.value.map { it.name }.toSet()
        return when {
            isBuiltinLocal(backend) -> {
                val created = localAccess.createWorkspace(backend, name, existingNames) { checkCurrent(operation) }
                    ?: return null
                refreshWorkspaces(operation)
                FileLogger.i(TAG, "新建工作区: $name")
                checkCurrent(operation)
                _workspaces.value.firstOrNull { it.path == created.path && it.type == WorkspaceType.INTERNAL }
            }
            isBuiltinRemoteSsh(backend) -> {
                val created = remoteAccess.createWorkspace(backend, name, existingNames) { checkCurrent(operation) }
                    ?: return null
                refreshWorkspaces(operation)
                FileLogger.i(TAG, "新建工作区(远程): $name")
                checkCurrent(operation)
                _workspaces.value.firstOrNull { it.path == created.path }
            }
            else -> {
                val created = pluginAccess.createWorkspace(backend, name, existingNames) { checkCurrent(operation) }
                    ?: return null
                checkCurrent(operation)
                if (backend.capabilities.workspaceDiscovery == WorkspaceDiscoveryMode.REGISTER) {
                    pluginWorkspaceSource.upsert(backend.id, listOf(created))
                }
                refreshWorkspaces(operation)
                FileLogger.i(TAG, "新建工作区(插件): ${created.name} (${backend.id})")
                checkCurrent(operation)
                created.copy(backendId = backend.id, instanceId = operation.instanceId)
            }
        }
    }

    /**
     * 在原工作区下创建 git 工作树（`<原工作区>/.worktrees/<name>`，基于新分支）。
     * 仅支持本地内部工作区与远程 SSH 工作区，且原工作区必须是 git 仓库根目录、本身不是工作树。
     */
    override suspend fun createWorktree(parentRef: WorkspaceRef, name: String, branch: String): Workspace? =
        withContext(Dispatchers.IO) {
            val operation = operation()
            if (parentRef.backendInstanceId != operation.instanceId) return@withContext null
            val parent = _workspaces.value.firstOrNull { it.ref == parentRef && it.available } ?: return@withContext null
            val backend = operation.backend
            val isRemote = isBuiltinRemoteSsh(backend)
            if (!isRemote && !isBuiltinLocal(backend)) return@withContext null
            val safeName = sanitizeWorktreeName(name)
            val trimmedBranch = branch.trim()
            val targetPath = "${parent.path.trimEnd('/')}/$WORKTREES_DIR/${safeName.orEmpty()}"
            val error = when {
                parent.isWorktree -> context.getString(R.string.workspace_worktree_error_nested)
                parent.type == WorkspaceType.EXTERNAL_LOCAL -> context.getString(R.string.workspace_worktree_error_external)
                safeName == null -> context.getString(R.string.workspace_worktree_error_name_invalid)
                trimmedBranch.isEmpty() -> context.getString(R.string.workspace_worktree_error_branch_empty)
                _workspaces.value.any { it.path.trimEnd('/') == targetPath } ->
                    context.getString(R.string.workspace_worktree_error_exists)
                else -> null
            }
            if (error != null) {
                _worktreeError.value = error
                return@withContext null
            }
            checkCurrent(operation)
            val failure = worktreeManager.createWorktree(parent, isRemote, safeName!!, trimmedBranch)
            if (failure != null) {
                _worktreeError.value = worktreeFailureMessage(failure)
                return@withContext null
            }
            refreshWorkspaces(operation)
            FileLogger.i(TAG, "创建工作树: ${parent.name} -> $safeName ($trimmedBranch)")
            checkCurrent(operation)
            _workspaces.value.firstOrNull { it.path.trimEnd('/') == targetPath }
        }

    /** 工作树名：沿用工作区名的字符清洗，再排除隐藏名与保留目录名。 */
    private fun sanitizeWorktreeName(raw: String): String? {
        val name = sanitize(raw)
        if (name.isEmpty() || name.startsWith(".") || name == WORKTREES_DIR) return null
        return name
    }

    private fun worktreeFailureMessage(failure: WorktreeManager.Failure): String = when (failure) {
        is WorktreeManager.Failure.GitOutput ->
            failure.message.ifEmpty { context.getString(R.string.workspace_worktree_create_failed) }
        is WorktreeManager.Failure.CommandUnavailable ->
            failure.message.ifEmpty { context.getString(R.string.workspace_worktree_error_command_unavailable) }
        WorktreeManager.Failure.NotGitRepo -> context.getString(R.string.workspace_worktree_error_not_repo)
        WorktreeManager.Failure.NotRepoRoot -> context.getString(R.string.workspace_worktree_error_not_repo_root)
        WorktreeManager.Failure.NestedWorktree -> context.getString(R.string.workspace_worktree_error_nested)
        WorktreeManager.Failure.InvalidPath -> context.getString(R.string.workspace_worktree_error_invalid_path)
    }

    /**
     * 注册用户所选设备目录为外部本地工作区（双向直读该目录，不复制）。
     * 校验：能解析为真实路径、是目录、可写。与现有工作区同名时自动加后缀。
     * @return 注册成功的 [Workspace]；校验失败返回 null（同时通过 [addError] 给出提示文案）。
     */
    override suspend fun addExternalWorkspace(uri: Uri): Workspace? = withContext(Dispatchers.IO) {
        val operation = operation()
        if (!isBuiltinLocal(operation.backend)) return@withContext null
        checkCurrent(operation)
        val uriFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val path = UriPathResolver.toFilePath(context, uri)
        if (path == null) {
            _addError.value = context.getString(R.string.workspace_external_unresolvable)
            FileLogger.w(TAG, "添加本地工作区失败：无法解析 uri")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        // 实际读写走 targetSdk 28 的 legacy storage + java.io.File；SAF grant 仅记录目录选择授权，不是文件后端。
        if (path.contains(':')) {
            _addError.value = context.getString(R.string.workspace_external_unsupported_path)
            FileLogger.w(TAG, "添加本地工作区失败：路径包含不支持的冒号 $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val dir = File(path)
        val existing = readExternalWorkspacesOrNull()
        checkCurrent(operation)
        if (existing == null) {
            _addError.value = context.getString(R.string.workspace_external_records_unreadable)
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        if (existing.any { it.path == path }) {
            _addError.value = context.getString(R.string.workspace_external_exists)
            FileLogger.w(TAG, "添加本地工作区失败：目录已是工作区 $path")
            return@withContext null
        }
        if (!dir.isDirectory) {
            _addError.value = context.getString(R.string.workspace_external_invalid)
            FileLogger.w(TAG, "添加本地工作区失败：不是目录 $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val writable = runCatching {
            val probe = File.createTempFile(".aicode_write_probe_", ".tmp", dir)
            try {
                probe.writeText("ok")
                if (!probe.delete()) error("probe delete failed")
                true
            } catch (e: Exception) {
                runCatching { probe.delete() }
                throw e
            }
        }.getOrDefault(false)
        if (!writable) {
            _addError.value = context.getString(R.string.workspace_external_unwritable)
            FileLogger.w(TAG, "添加本地工作区失败：目录不可写 $path")
            releaseUriGrant(uri, uriFlags)
            return@withContext null
        }
        val allNames = (_workspaces.value.map { it.name } + existing.map { it.name }).toSet()
        val baseName = sanitize(dir.name).ifBlank { DEFAULT_WORKSPACE }
        val name = uniqueName(baseName, allNames)
        checkCurrent(operation)
        writeExternalWorkspaces(operation, existing + ExternalWorkspaceRecord(name, path, uri.toString()))
        refreshWorkspaces(operation)
        checkCurrent(operation)
        val created = _workspaces.value.firstOrNull { it.path == path && it.type == WorkspaceType.EXTERNAL_LOCAL }
        FileLogger.i(TAG, "添加本地工作区: $name ($path)")
        created
    }

    private fun releaseUriGrant(uri: Uri, flags: Int) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, flags) }
    }

    /** 删除工作区。内部/远程工作区连同文件与会话记录删除；外部本地工作区只解除关联，不删除物理目录，
     *  其会话记录是否一并删除由「偏好设置」中的开关决定。
     *  若删的是当前工作区，则自动切到剩余的第一个。 */
    @Deprecated("Pass WorkspaceRef to keep backend instance identity")
    override suspend fun deleteWorkspace(id: String) = deleteWorkspace(WorkspaceRef(activeBackend().instanceId, id))

    /**
     * 精确 ref 的会话始终删除；legacy（ref 为空、只有路径）会话仅当同实例路径唯一且没有
     * 其他 workspace/环境在同路径写入过引用时才归本工作区，避免误删外环境历史。
     */
    private suspend fun deleteWorkspaceSessions(target: Workspace) {
        sessionUseCase.deleteSessionsByWorkspace(target.ref)
        val samePath = _workspaces.value.filter {
            it.instanceId == target.instanceId && it.path.trimEnd('/') == target.path.trimEnd('/')
        }.distinctBy { it.ref }
        if (samePath.size > 1) return
        if (chatSessionRepository.hasConflictingWorkspaceOnPath(target.path, target.instanceId, target.id)) return
        sessionUseCase.deleteSessionsByWorkspace(target.path)
    }

    override suspend fun deleteWorkspace(ref: WorkspaceRef) = withContext(Dispatchers.IO) {
        val operation = operation()
        val backend = operation.backend
        val target = _workspaces.value.firstOrNull { it.ref == ref && it.canDelete } ?: return@withContext
        if (ref.backendInstanceId != operation.instanceId) return@withContext
        checkCurrent(operation)
        when {
            isBuiltinLocal(backend) && target.type == WorkspaceType.EXTERNAL_LOCAL -> {
                val records = readExternalWorkspacesOrNull() ?: return@withContext
                checkCurrent(operation)
                val removed = records.firstOrNull { it.path == target.path } ?: return@withContext
                writeExternalWorkspaces(operation, records.filterNot { it.path == target.path })
                releaseUriGrant(
                    Uri.parse(removed.uri),
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                if (generalSettingsRepository.deleteExternalWorkspaceSessions()) {
                    checkCurrent(operation)
                    deleteWorkspaceSessions(target)
                }
                forgetBuiltinWorkspaceId(operation, target)
                FileLogger.i(TAG, "移除外部工作区关联: ${target.name}")
            }
            isBuiltinLocal(backend) -> {
                if (target.isWorktree) {
                    if (!worktreeManager.removeWorktree(target, isRemote = false)) return@withContext
                } else if (!localAccess.deleteWorkspace(backend, target) { checkCurrent(operation) }) return@withContext
                checkCurrent(operation)
                deleteWorkspaceSessions(target)
                forgetBuiltinWorkspaceId(operation, target)
            }
            isBuiltinRemoteSsh(backend) -> {
                if (target.isWorktree) {
                    if (!worktreeManager.removeWorktree(target, isRemote = true)) return@withContext
                } else if (!remoteAccess.deleteWorkspace(backend, target) { checkCurrent(operation) }) return@withContext
                checkCurrent(operation)
                deleteWorkspaceSessions(target)
                forgetBuiltinWorkspaceId(operation, target)
            }
            else -> {
                if (!pluginAccess.deleteWorkspace(backend, target) { checkCurrent(operation) }) return@withContext
                checkCurrent(operation)
                if (backend.capabilities.workspaceDiscovery == WorkspaceDiscoveryMode.REGISTER ||
                    backend.capabilities.workspaceDiscovery == WorkspaceDiscoveryMode.HYBRID
                ) {
                    pluginWorkspaceSource.remove(backend.id, listOf(target.id))
                }
                deleteWorkspaceSessions(target)
            }
        }
        checkCurrent(operation)
        refreshWorkspaces(operation)
        FileLogger.i(TAG, "删除工作区: ${target.id}")
    }

    /** 外部本地工作区持久化记录。 */
    @Serializable
    internal data class ExternalWorkspaceRecord(
        val name: String,
        val path: String,
        val uri: String
    )

    /**
     * 写路径从这里读：已落盘的内容解析不了时返回 null，调用方必须中止——
     * 把 null 当空列表写回会把其他外部工作区记录全部覆盖掉。
     */
    private suspend fun readExternalWorkspacesOrNull(): List<ExternalWorkspaceRecord>? {
        val raw = context.workspaceDataStore.data.first()[externalWorkspacesKey] ?: return emptyList()
        return runCatching { json.decodeFromString<List<ExternalWorkspaceRecord>>(raw) }
            .onFailure { FileLogger.w(TAG, "外部工作区记录解析失败，已忽略", it) }
            .getOrNull()
    }

    /** 只读视图：解析不了时当空列表，仅用于枚举与展示，不写回。 */
    private suspend fun readExternalWorkspaces(): List<ExternalWorkspaceRecord> =
        readExternalWorkspacesOrNull() ?: emptyList()

    private suspend fun writeExternalWorkspaces(operation: BackendOperation, list: List<ExternalWorkspaceRecord>) {
        context.workspaceDataStore.edit {
            checkCurrent(operation)
            it[externalWorkspacesKey] = json.encodeToString(list)
        }
    }

    override fun activeWorkspace(): Workspace? = _current.value?.takeIf { it.instanceId == activeBackend().instanceId }

    override suspend fun workspaceForBackend(backendId: String): Workspace? = withContext(Dispatchers.IO) {
        val backend = executionBackendRegistry.find(backendId) ?: return@withContext null
        val active = _current.value?.takeIf { it.instanceId == backend.instanceId }
        if (active != null) return@withContext active
        val discovered = backendCall { accessFor(backend).listWorkspaces(backend) }.orEmpty()
            .filter { it.available }
        val selected = discovered.firstOrNull()
        if (selected != null) {
            return@withContext selected.copy(backendId = backend.id, instanceId = backend.instanceId)
        }
        if (backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID) {
            return@withContext Workspace(
                name = "workspace",
                path = localAccess.fallbackPath(),
                backendId = backend.id,
                instanceId = backend.instanceId
            )
        }
        null
    }

    /**
     * 折叠/展开当前实例的侧栏工作区组。只更新本机展示偏好，不切换工作区，
     * 也不触碰 [Workspace.name]、路径或 [WorkspaceRef]。
     */
    override suspend fun setWorkspacesCollapsed(refs: List<WorkspaceRef>, collapsed: Boolean) {
        val instanceId = refs.firstOrNull()?.backendInstanceId?.takeIf { it.isNotBlank() } ?: return
        val workspaceIds = refs.filter { it.backendInstanceId == instanceId && it.workspaceId.isNotBlank() }
            .mapTo(mutableSetOf()) { it.workspaceId }
        if (workspaceIds.isEmpty()) return
        updateSidebarPreferences(instanceId) { current ->
            current.copy(collapsed = if (collapsed) current.collapsed + workspaceIds else current.collapsed - workspaceIds)
        }
    }

    /**
     * 保存某个实例的侧栏手动顺序。所属实例在方法入口从 refs 捕获，之后的 DataStore
     * 写入始终落到该实例，避免快速切换环境时把 ID 串写进新环境。
     *
     * 传入顺序去重后置前；已持久化但暂不在列表中的 ID 保留在末尾，离线工作区恢复后
     * 仍能沿用用户排序。
     */
    override suspend fun setWorkspaceOrder(refs: List<WorkspaceRef>) {
        val instanceId = refs.firstOrNull { it.backendInstanceId.isNotBlank() }?.backendInstanceId ?: return
        val requested = refs.asSequence()
            .filter { it.backendInstanceId == instanceId }
            .map { it.workspaceId }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        if (requested.isEmpty()) return
        updateSidebarPreferences(instanceId) { current ->
            current.copy(order = requested + current.order.filterNot { it in requested })
        }
    }

    /**
     * 修改工作区在本机的展示名。只持久化别名，不重命名磁盘目录，也不要求插件后端
     * 提供 rename 能力；[name] trim 后与原名相同时清除别名。
     *
     * @return ref 不属于当前已知工作区、名称为空或与同实例其他展示名不分大小写冲突时返回 false。
     */
    override suspend fun renameWorkspace(ref: WorkspaceRef, name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        val target = _workspaces.value.firstOrNull { it.ref == ref } ?: return false
        if (ref.backendInstanceId.isBlank() || ref.workspaceId.isBlank()) return false

        var updated: WorkspaceSidebarPreferences? = null
        sidebarPreferencesMutex.withLock {
            val key = sidebarPreferencesKey(ref.backendInstanceId)
            context.workspaceDataStore.edit { prefs ->
                val current = decodeSidebarPreferencesOrNull(prefs[key], ref.backendInstanceId) ?: return@edit
                val collides = _workspaces.value.asSequence()
                    .filter { it.instanceId == ref.backendInstanceId && it.ref != ref }
                    .map { current.names[it.id] ?: it.name }
                    .any { it.equals(trimmed, ignoreCase = true) }
                if (collides) return@edit
                val names = if (trimmed == target.name) {
                    current.names - ref.workspaceId
                } else {
                    current.names + (ref.workspaceId to trimmed)
                }
                val next = current.copy(names = names)
                if (next != current) prefs[key] = json.encodeToString(next)
                updated = next
            }
            updated?.let { preferences ->
                if (activeBackend().instanceId == ref.backendInstanceId) {
                    _sidebarPreferences.value = preferences
                }
            }
        }
        return updated != null
    }

    private fun sidebarPreferencesKey(instanceId: String) =
        stringPreferencesKey("sidebar_preferences_$instanceId")

    private suspend fun loadSidebarPreferences(instanceId: String) {
        if (instanceId.isBlank()) return
        sidebarPreferencesMutex.withLock {
            if (activeBackend().instanceId != instanceId) return@withLock
            if (_sidebarPreferences.value.backendInstanceId != instanceId) {
                _sidebarPreferences.value = WorkspaceSidebarPreferences(backendInstanceId = instanceId)
            }
            val loaded = readSidebarPreferences(instanceId)
            if (activeBackend().instanceId == instanceId) {
                _sidebarPreferences.value = loaded
            }
        }
    }

    private suspend fun readSidebarPreferences(instanceId: String): WorkspaceSidebarPreferences {
        val raw = context.workspaceDataStore.data.first()[sidebarPreferencesKey(instanceId)]
        return decodeSidebarPreferences(raw, instanceId)
    }

    private suspend fun updateSidebarPreferences(
        instanceId: String,
        transform: (WorkspaceSidebarPreferences) -> WorkspaceSidebarPreferences
    ): WorkspaceSidebarPreferences = sidebarPreferencesMutex.withLock {
        val key = sidebarPreferencesKey(instanceId)
        var updated: WorkspaceSidebarPreferences? = null
        context.workspaceDataStore.edit { prefs ->
            val current = decodeSidebarPreferencesOrNull(prefs[key], instanceId) ?: return@edit
            val next = transform(current).normalizedFor(instanceId)
            if (next != current) prefs[key] = json.encodeToString(next)
            updated = next
        }
        if (updated != null && activeBackend().instanceId == instanceId) {
            _sidebarPreferences.value = updated
        }
        updated ?: readSidebarPreferences(instanceId)
    }

    /** 写路径从这里读：解析不了时返回 null，调用方必须中止，不得把默认空偏好写回覆盖用户的排序与别名。 */
    private fun decodeSidebarPreferencesOrNull(raw: String?, instanceId: String): WorkspaceSidebarPreferences? {
        if (raw.isNullOrBlank()) return WorkspaceSidebarPreferences(backendInstanceId = instanceId)
        return runCatching { json.decodeFromString<WorkspaceSidebarPreferences>(raw) }
            .onFailure { FileLogger.w(TAG, "侧栏偏好解析失败，已忽略", it) }
            .getOrNull()
            ?.normalizedFor(instanceId)
    }

    /** 只读视图：解析不了时回退默认偏好，仅用于展示，不写回。 */
    private fun decodeSidebarPreferences(raw: String?, instanceId: String): WorkspaceSidebarPreferences =
        decodeSidebarPreferencesOrNull(raw, instanceId) ?: WorkspaceSidebarPreferences(backendInstanceId = instanceId)

    private fun WorkspaceSidebarPreferences.normalizedFor(instanceId: String): WorkspaceSidebarPreferences = copy(
        backendInstanceId = instanceId,
        order = order.filter { it.isNotBlank() }.distinct(),
        collapsed = collapsed.filter { it.isNotBlank() }.toSet(),
        names = names.filter { (workspaceId, alias) -> workspaceId.isNotBlank() && alias.isNotBlank() }
    )

    /**
     * 解析一个已持久化的 [WorkspaceRef]。
     *
     * 内置后端的列表只保留当前后端实例（切换后端由停止边界处理）；插件注册工作区按后端 ID
     * 常驻内存，但只有该后端仍是当前激活实例时才允许解析。目录是否可用由调用方结合
     * [Workspace.available] 判断。
     */
    override fun resolveWorkspace(ref: WorkspaceRef): Workspace? {
        _workspaces.value.firstOrNull { it.ref == ref }?.let { return it }
        // 插件工作区缓存按后端常驻；只有该后端仍是当前激活实例时才允许解析，
        // 避免把旧插件环境的 WorkspaceRef 当成可运行上下文。
        val active = activeBackend()
        if (ref.backendInstanceId != active.instanceId) return null
        return pluginWorkspaceSource.workspacesFor(ref.backendInstanceId)
            .firstOrNull { it.id == ref.workspaceId }
            ?.copy(backendId = ref.backendInstanceId, instanceId = ref.backendInstanceId)
    }

    /**
     * legacy 会话只带路径：仅当该路径能在当前后端实例内确认是已知工作区时才可用于运行，
     * 避免把历史路径误跑到别的前台环境。
     */
    override fun resolveLegacyWorkspace(path: String): Workspace? {
        val normalized = path.trim().trimEnd('/')
        if (normalized.isEmpty()) return null
        val backend = activeBackend()
        return (_workspaces.value + listOfNotNull(_current.value))
            .filter { it.instanceId == backend.instanceId && it.path.trimEnd('/') == normalized }
            .distinctBy { it.ref }
            .singleOrNull()
    }

    /**
     * legacy 会话运行的准入：路径必须在当前实例内唯一，且同一路径没有已绑定到其他
     * workspace/后端的会话（DAO 冲突检查），否则归属不可判定，直接失效。
     */
    override suspend fun resolveLegacyRunWorkspace(path: String): Workspace? {
        val workspace = resolveLegacyWorkspace(path) ?: return null
        if (chatSessionRepository.hasConflictingWorkspaceOnPath(
                workspace.path,
                workspace.instanceId,
                workspace.id
            )
        ) return null
        return workspace
    }

    /** 当前工作区的路径，供 projectRoot / 命令执行目录使用。
     * 本地模式返回宿主工作区绝对路径；远程模式返回选中工作区的远程绝对路径（命令 cd 到此）。
     * 无选中时本地回退到项目根目录，远程回退到配置的 remoteWorkspacePath，插件后端返回空串。
     *
     * 有 [BackendExecutionContext] 绑定时使用绑定工作区的真实根并校验后端仍可用，不跟随前台切换；
     * 绑定失效时直接失败，绝不回退到前台工作区。 */
    override fun currentPath(): String {
        BackendExecutionContext.binding()?.let { binding ->
            check(binding.isAvailable(executionBackendRegistry)) { "Execution backend is no longer available" }
            val workspace = binding.workspace
            if (workspace != null) {
                check(workspace.instanceId == binding.instanceId) {
                    "Bound workspace does not belong to the execution backend"
                }
                return workspace.path
            }
            return when (binding.backendId) {
                ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID -> localAccess.fallbackPath()
                ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID -> remoteAccess.fallbackPath() ?: "/"
                else -> ""
            }
        }
        val backend = activeBackend()
        val current = _current.value?.takeIf { it.instanceId == backend.instanceId }
        return when {
            isBuiltinLocal(backend) -> current?.path ?: localAccess.fallbackPath()
            isBuiltinRemoteSsh(backend) -> current?.path ?: remoteAccess.fallbackPath() ?: "/"
            else -> current?.path ?: ""
        }
    }

    /** 仅保留字母数字、下划线、连字符、点和空格，去掉路径分隔符等危险字符。 */
    private fun sanitize(raw: String): String =
        raw.trim()
            .replace(Regex("[^A-Za-z0-9 ._\\u4e00-\\u9fa5-]"), "")
            .trim()
            .take(64)
}
