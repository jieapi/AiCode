package com.aicode.feature.editor.domain.lsp

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.data.lsp.LspChoiceRepository
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.editor.data.lsp.LspRuntimeException
import com.aicode.feature.editor.data.lsp.LspRuntimeFailure
import com.aicode.feature.plugin.domain.LspPluginRegistry
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.model.Workspace
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 一个编辑器文档的本地 LSP 会话；生命周期与当前 UI 句柄一致。 */
interface LspDocumentSession {
    val state: StateFlow<LspDocumentState>

    /** UI 每次改动只调用这里：非阻塞、不做 IO，立即让旧版本请求/诊断失效。 */
    fun changed(revision: Long)

    /** UI debounce 后从主线程取当前 buffer 调用；启动/失效时也应保存最新快照。 */
    suspend fun sync(text: String, revision: Long)

    /** 文件确实写盘成功后调用；传写入成功的快照，不能覆盖更新的未保存修改。 */
    suspend fun saved(text: String, revision: Long)

    suspend fun completion(
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String? = null
    ): List<LspCompletion>

    suspend fun hover(text: String, revision: Long, position: LspPosition): String?

    suspend fun definition(
        text: String,
        revision: Long,
        position: LspPosition
    ): List<LspNavigationTarget>

    /**
     * 必须由 UI 已确认选择，并带上用户确认时看到的插件安装修订号。修订号不匹配
     * （候选项在点击前被更新/替换）时拒绝，要求重新选择。
     */
    fun choose(serverId: String, expectedPluginRevision: String? = null)

    fun retry()

    /** 执行插件声明的安装命令；仅当当前状态提供安装入口时生效。 */
    fun install()

    fun prepareContainer()

    fun close()
}

/** 编辑器可加载的工作区路径（`~/workspace/...`）与 0-based UTF-16 位置。 */
data class LspNavigationTarget(val path: String, val position: LspPosition)

data class LspDocumentState(
    val status: LspStatus,
    val server: LspServerSpec? = null,
    val candidates: List<LspServerSpec> = emptyList(),
    val capabilities: LspCapabilities? = null,
    val diagnostics: List<LspDiagnostic> = emptyList(),
    val canPrepareContainer: Boolean = false,
    /** 当前 server 声明了安装命令，且缺少启动命令时可在状态条直接安装。 */
    val canInstallServer: Boolean = false,
    val installingServer: Boolean = false,
    val installServerFailed: Boolean = false,
    /** 最近一次安装失败的详情（退出码与截断输出）。 */
    val installServerMessage: String? = null
)

enum class LspStatus {
    /** 非本地后端、无匹配 server 或绑定/路径已失效；UI 应隐藏 LSP。 */
    UNAVAILABLE,
    DISABLED,
    CHOOSE_SERVER,
    NEEDS_CONTAINER,
    STARTING,
    READY,
    FAILED,
    PAUSED,
    TOO_LARGE,
    MISSING_COMMAND
}

internal enum class LspPauseReason {
    BACKGROUND,
    MEMORY,
    MAINTENANCE
}

/** 进程复用键：同工作区 + 同 profile/后端环境 + 同 server（含插件修订与命令）才复用。 */
internal data class LspProcessKey(
    val backendInstanceId: String,
    val backendEnvironmentKey: String,
    val workspaceRef: String,
    val workspacePath: String,
    val profileIdentity: String,
    val maintenanceGeneration: Long,
    val serverId: String,
    val pluginRevision: String?,
    val command: String
)

/**
 * 全局唯一的 LSP 进程持有者。任意时刻最多一个 server 进程；
 * 文档关闭后保留 15 秒供同工作区切文件复用，之后停止。
 */
internal class LspProcessHost(
    private val scope: CoroutineScope
) {
    companion object {
        private const val IDLE_STOP_MS = 15_000L
        private const val NO_OWNER = 0L
    }

    data class OpenResult(val version: Int, val opened: Boolean)

    private class Running(
        val key: LspProcessKey,
        val client: LspClient,
        var ownerId: Long,
        var openUri: String? = null
    )

    private val mutex = Mutex()
    private var current: Running? = null
    private var idleJob: Job? = null
    private val expectedStops = Collections.newSetFromMap(ConcurrentHashMap<LspClient, Boolean>())

    suspend fun acquire(
        ownerId: Long,
        key: LspProcessKey,
        start: suspend () -> LspClient
    ): LspClient = mutex.withLock {
        idleJob?.cancel()
        idleJob = null
        val existing = current
        if (existing != null && existing.key == key && !existing.client.terminated.isCompleted) {
            if (existing.ownerId != ownerId && existing.openUri != null) {
                runCatching { existing.client.closeDocument(requireNotNull(existing.openUri)) }
                existing.openUri = null
            }
            existing.ownerId = ownerId
            return@withLock existing.client
        }

        stopLocked()
        val client = start()
        current = Running(key, client, ownerId)
        client
    }

    suspend fun openOrChange(ownerId: Long, uri: String, languageId: String, text: String): OpenResult =
        mutex.withLock {
            val running = requireRunning(ownerId)
            if (running.openUri == uri) {
                return@withLock OpenResult(running.client.change(uri, text), opened = false)
            }
            running.openUri?.let { previous ->
                runCatching { running.client.closeDocument(previous) }
            }
            running.openUri = null
            val version = running.client.open(uri, languageId, text)
            running.openUri = uri
            OpenResult(version, opened = true)
        }

    suspend fun change(ownerId: Long, uri: String, text: String): Int = mutex.withLock {
        val running = requireRunning(ownerId)
        check(running.openUri == uri) { "LSP document is not open: $uri" }
        running.client.change(uri, text)
    }

    suspend fun save(ownerId: Long, uri: String, savedText: String) = mutex.withLock {
        val running = requireRunning(ownerId)
        check(running.openUri == uri) { "LSP document is not open: $uri" }
        running.client.save(uri, savedText)
    }

    suspend fun closeDocument(ownerId: Long, uri: String) = mutex.withLock {
        val running = current ?: return@withLock
        if (running.ownerId != ownerId || running.openUri != uri) return@withLock
        running.openUri = null
        runCatching { running.client.closeDocument(uri) }
    }

    suspend fun currentClient(ownerId: Long): LspClient? = mutex.withLock {
        val running = current ?: return@withLock null
        if (running.ownerId != ownerId || running.client.terminated.isCompleted) null else running.client
    }

    suspend fun stopOwner(ownerId: Long) = mutex.withLock {
        if (current?.ownerId == ownerId) stopLocked()
    }

    /** UI 句柄关闭：先 didClose，再保留进程至空闲超时。 */
    fun release(ownerId: Long) {
        scope.launch {
            mutex.withLock {
                val running = current ?: return@withLock
                if (running.ownerId != ownerId) return@withLock
                running.openUri?.let { uri ->
                    runCatching { running.client.closeDocument(uri) }
                }
                running.openUri = null
                running.ownerId = NO_OWNER
                scheduleIdleStopLocked(running)
            }
        }
    }

    fun requestStop() {
        scope.launch {
            mutex.withLock { stopLocked() }
        }
    }

    fun requestStopIf(predicate: (LspProcessKey) -> Boolean) {
        scope.launch {
            mutex.withLock {
                val running = current ?: return@withLock
                if (predicate(running.key)) stopLocked()
            }
        }
    }

    fun isExpectedStop(client: LspClient): Boolean = expectedStops.contains(client)

    fun forgetExpected(client: LspClient) {
        expectedStops.remove(client)
    }

    fun onClientTerminated(client: LspClient) {
        scope.launch {
            mutex.withLock {
                if (current?.client === client) {
                    current = null
                    idleJob?.cancel()
                    idleJob = null
                }
            }
        }
    }

    private fun scheduleIdleStopLocked(running: Running) {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_STOP_MS)
            mutex.withLock {
                if (current === running && running.ownerId == NO_OWNER) {
                    stopLocked()
                }
            }
        }
    }

    private fun requireRunning(ownerId: Long): Running {
        val running = current ?: throw LspException("LSP server 未启动")
        check(running.ownerId == ownerId) { "LSP server 已切换" }
        check(!running.client.terminated.isCompleted) { "LSP server 已停止" }
        return running
    }

    private suspend fun stopLocked() {
        idleJob?.cancel()
        idleJob = null
        val running = current ?: return
        current = null
        expectedStops += running.client
        withContext(NonCancellable) {
            running.openUri?.let { uri ->
                runCatching { running.client.closeDocument(uri) }
            }
            running.openUri = null
            runCatching { running.client.stop() }
        }
        // 会话的 terminated 监听通常立刻取走 expected；兜底防泄漏，不影响错误判定。
        scope.launch {
            delay(60_000)
            expectedStops.remove(running.client)
        }
    }
}

internal class LspSessionContext(
    val binding: BackendExecutionBinding,
    val workspace: Workspace?,
    val backends: ExecutionBackendRegistry,
    val workspaces: WorkspaceRepository,
    val runtime: LspLocalRuntime,
    val plugins: LspPluginRegistry,
    val choices: LspChoiceRepository,
    val editorSettings: EditorSettingsRepository,
    val containerSettings: ContainerSettingsRepository,
    val foreground: AppForegroundMonitor,
    val processHost: LspProcessHost,
    val startClient: suspend (LspServerSpec, ContainerProfile, String) -> LspClient,
    val dispatcher: CoroutineDispatcher
) {
    fun isLocalProotBackend(): Boolean =
        binding.backendId == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID &&
            !binding.backend.capabilities.isRemoteEnvironment

    fun bindingAvailable(): Boolean = runCatching { binding.isAvailable(backends) }.getOrDefault(false)

    fun workspaceCurrent(): Boolean {
        val workspace = workspace ?: return false
        return workspaces.current.value?.ref == workspace.ref && binding.workspace?.ref == workspace.ref
    }
}

internal class LspDocumentSessionImpl(
    private val context: LspSessionContext,
    private val initialText: String,
    private val ownerId: Long,
    private val document: LspWorkspaceUris.LocalDocument?,
    initialStatus: LspStatus,
    private val onClosed: (LspDocumentSessionImpl) -> Unit
) : LspDocumentSession {

    private companion object {
        const val TAG = "LspDocumentSession"
        const val START_WAIT_MS = 20_000L
        const val FIRST_EVALUATION_WAIT_MS = 15_000L
        const val DIAGNOSTIC_DEBOUNCE_MS = 250L
    }

    private data class Snapshot(val text: String, val revision: Long, val textRevision: Long)

    private val scope = CoroutineScope(SupervisorJob() + context.dispatcher)
    private val lifecycle = Mutex()
    private val syncMutex = Mutex()
    private val snapshotLock = Any()
    private val closedFlag = AtomicBoolean(false)
    private val requestEpoch = AtomicLong(0)
    private val firstEvaluation = CompletableDeferred<Unit>()

    private val _state = MutableStateFlow(LspDocumentState(status = initialStatus))
    override val state: StateFlow<LspDocumentState> = _state.asStateFlow()

    private var latestText: String = initialText
    private var latestRevision: Long = Long.MIN_VALUE
    private var latestTextRevision: Long = Long.MIN_VALUE

    private var clientText: String = initialText
    private var clientRevision: Long = Long.MIN_VALUE
    private var clientVersion: Int = -1
    private var clientOpen: Boolean = false

    @Volatile private var currentClient: LspClient? = null
    @Volatile private var currentKey: LspProcessKey? = null
    @Volatile private var selected: LspServerSpec? = null
    @Volatile private var cachedCandidates: List<LspServerSpec> = emptyList()
    @Volatile private var activeProfile: ContainerProfile? = null
    @Volatile private var installingServer = false
    @Volatile private var installServerFailed = false
    @Volatile private var installServerMessage: String? = null
    private val installGuard = AtomicBoolean(false)
    @Volatile private var pauseReason: LspPauseReason? = null
    @Volatile private var pluginServers: List<LspServerSpec> = emptyList()
    @Volatile private var clientJobs: List<Job> = emptyList()
    @Volatile private var diagnosticsJob: Job? = null
    @Volatile private var pendingPushDiagnostics: LspDiagnostics? = null
    @Volatile private var startingServer: Boolean = false
    @Volatile private var preparingContainer: Boolean = false
    @Volatile private var settingsEnabled: Boolean = true

    private val closed: Boolean get() = closedFlag.get()

    fun startSession() {
        if (closed) return
        if (document == null) {
            firstEvaluation.complete(Unit)
            return
        }
        launchCollectors()
        requestEvaluate()
    }

    override fun changed(revision: Long) {
        if (closed) return
        val accepted = synchronized(snapshotLock) {
            if (revision < latestRevision) return
            latestRevision = revision
            true
        }
        if (!accepted) return
        requestEpoch.incrementAndGet()
        diagnosticsJob?.cancel()
        _state.update {
            if (it.diagnostics.isEmpty()) it else it.copy(diagnostics = emptyList())
        }
    }

    override suspend fun sync(text: String, revision: Long) = withContext(context.dispatcher) {
        if (closed) return@withContext
        val update = updateSnapshot(text, revision, invalidateOnChange = true)
        if (!update.accepted) return@withContext
        if (LspWorkspaceUris.isTooLarge(text)) {
            enterTooLarge()
            return@withContext
        }
        if (!ensureSessionReady()) return@withContext
        val client = currentClient ?: return@withContext
        syncMutex.withLock {
            if (closed || currentClient !== client) return@withLock
            if (!snapshotMatches(revision, text)) return@withLock
            if (!selectionStillValid()) {
                requestEvaluate()
                return@withLock
            }
            try {
                applySnapshotLocked(client, text, revision)
            } catch (t: Throwable) {
                onClientOperationFailure(client, t)
                return@withLock
            }
            if (snapshotFullySynced()) scheduleDiagnostics()
        }
    }

    override suspend fun saved(text: String, revision: Long) = withContext(context.dispatcher) {
        if (closed) return@withContext
        val adoptAsLatest = synchronized(snapshotLock) {
            if (revision >= latestRevision) {
                latestRevision = revision
                latestText = text
                latestTextRevision = revision
                true
            } else {
                false
            }
        }
        if (LspWorkspaceUris.isTooLarge(text) || (adoptAsLatest && LspWorkspaceUris.isTooLarge(latestText))) {
            enterTooLarge()
            return@withContext
        }
        if (!selectionStillValid()) {
            requestEvaluate()
            return@withContext
        }
        val client = currentClient ?: return@withContext
        var oversizedAfter = false
        syncMutex.withLock {
            if (closed || currentClient !== client) return@withLock
            if (!selectionStillValid()) {
                requestEvaluate()
                return@withLock
            }
            val snapshot = readSnapshot()
            if (LspWorkspaceUris.isTooLarge(snapshot.text)) {
                oversizedAfter = true
                return@withLock
            }
            try {
                context.processHost.save(ownerId, requireNotNull(document).serverUri, text)
                // didSave 只带真正落盘的旧快照；若编辑器还有更新的未保存修改，必须把最新 buffer 重新同步回去。
                if (snapshot.text != clientText || snapshot.textRevision != clientRevision || !clientOpen) {
                    applySnapshotLocked(client, snapshot.text, snapshot.textRevision)
                }
            } catch (t: Throwable) {
                onClientOperationFailure(client, t)
                return@withLock
            }
            if (snapshotFullySynced()) scheduleDiagnostics()
        }
        if (oversizedAfter) enterTooLarge()
    }

    override suspend fun completion(
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String?
    ): List<LspCompletion> = withContext(context.dispatcher) {
        if (!acceptRequestSnapshot(text, revision)) return@withContext emptyList()
        if (!ensureSessionReady()) return@withContext emptyList()
        val client = currentClient ?: return@withContext emptyList()
        val epoch = requestEpoch.get()
        if (!prepareClientForRequest(client, text, revision, epoch)) return@withContext emptyList()
        val result = try {
            client.complete(requireNotNull(document).serverUri, position, triggerCharacter)
        } catch (t: Throwable) {
            onClientOperationFailure(client, t)
            return@withContext emptyList()
        }
        if (!requestStillCurrent(epoch, revision, text) || !selectionStillValid()) emptyList() else result
    }

    override suspend fun hover(
        text: String,
        revision: Long,
        position: LspPosition
    ): String? = withContext(context.dispatcher) {
        if (!acceptRequestSnapshot(text, revision)) return@withContext null
        if (!ensureSessionReady()) return@withContext null
        val client = currentClient ?: return@withContext null
        val epoch = requestEpoch.get()
        if (!prepareClientForRequest(client, text, revision, epoch)) return@withContext null
        val result = try {
            client.hover(requireNotNull(document).serverUri, position)
        } catch (t: Throwable) {
            onClientOperationFailure(client, t)
            return@withContext null
        }
        if (!requestStillCurrent(epoch, revision, text) || !selectionStillValid()) null else result
    }

    override suspend fun definition(
        text: String,
        revision: Long,
        position: LspPosition
    ): List<LspNavigationTarget> = withContext(context.dispatcher) {
        if (!acceptRequestSnapshot(text, revision)) return@withContext emptyList()
        if (!ensureSessionReady()) return@withContext emptyList()
        val client = currentClient ?: return@withContext emptyList()
        val epoch = requestEpoch.get()
        if (!prepareClientForRequest(client, text, revision, epoch)) return@withContext emptyList()
        val locations = try {
            client.definition(requireNotNull(document).serverUri, position)
        } catch (t: Throwable) {
            onClientOperationFailure(client, t)
            return@withContext emptyList()
        }
        if (!requestStillCurrent(epoch, revision, text) || !selectionStillValid()) {
            return@withContext emptyList()
        }
        val workspaceRoot = context.workspace?.path ?: return@withContext emptyList()
        locations.mapNotNull { location ->
            val path = LspWorkspaceUris.editorPathForServerUri(workspaceRoot, location.uri)
                ?: return@mapNotNull null
            LspNavigationTarget(path, location.range.start)
        }.distinct()
    }

    override fun choose(serverId: String, expectedPluginRevision: String?) {
        if (closed) return
        scope.launch {
            lifecycle.withLock {
                if (closed) return@withLock
                val doc = document ?: return@withLock
                if (!context.isLocalProotBackend() || !context.bindingAvailable() || !context.workspaceCurrent()) {
                    stopClientLocked(immediate = true)
                    emitUnavailable()
                    return@withLock
                }
                if (expectedPluginRevision == null) {
                    FileLogger.w(TAG, "拒绝缺少安装修订号的 LSP server 选择: $serverId")
                    evaluateLocked()
                    return@withLock
                }
                val spec = runCatching {
                    context.plugins.servers.first().firstOrNull {
                        it.id == serverId && it.matches(doc.relativePath) && context.plugins.isCurrent(it)
                    }
                }.getOrNull()
                if (spec == null || spec.pluginRevision != expectedPluginRevision) {
                    // 用户看到候选后插件被更新：旧授权不能静默扩展到新 revision。
                    FileLogger.w(TAG, "拒绝过期修订的 LSP server 选择: $serverId")
                    evaluateLocked()
                    return@withLock
                }
                val workspace = context.workspace ?: return@withLock
                val saved = runCatching {
                    context.choices.saveChoice(workspace.ref, spec.languageId, spec)
                }.isSuccess
                if (!saved) {
                    FileLogger.w(TAG, "插件 LSP server 选择持久化失败: ${spec.id}")
                    evaluateLocked()
                    return@withLock
                }
                selected = spec
                stopClientLocked(immediate = true)
                evaluateLocked()
            }
        }
    }

    override fun retry() {
        if (closed) return
        scope.launch {
            lifecycle.withLock {
                if (closed) return@withLock
                pauseReason = null
                evaluateLocked()
            }
        }
    }

    override fun install() {
        if (closed) return
        val current = _state.value
        if (current.status != LspStatus.MISSING_COMMAND || !current.canInstallServer) return
        val profile = activeProfile ?: return
        val spec = selected ?: return
        val doc = document ?: return
        if (spec.install.isNullOrEmpty()) return
        if (!selectionStillValidLocked(spec, doc)) return
        if (!installGuard.compareAndSet(false, true)) return
        installingServer = true
        installServerFailed = false
        installServerMessage = null
        emit(
            LspStatus.MISSING_COMMAND,
            server = spec,
            candidates = cachedCandidates,
            capabilities = null,
            diagnostics = emptyList(),
            canPrepare = false,
            canInstall = true
        )
        scope.launch {
            val result = try {
                context.runtime.installServer(profile, spec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "安装 LSP server 异常: ${spec.id} (${e.javaClass.simpleName})")
                null
            }
            installGuard.set(false)
            lifecycle.withLock {
                installingServer = false
                if (closed) return@withLock
                if (result?.success == true) {
                    evaluateLocked()
                } else {
                    installServerFailed = true
                    installServerMessage = result?.message
                    emit(
                        LspStatus.MISSING_COMMAND,
                        server = spec,
                        candidates = cachedCandidates,
                        capabilities = null,
                        diagnostics = emptyList(),
                        canPrepare = false,
                        canInstall = true
                    )
                }
            }
        }
    }

    override fun prepareContainer() {
        if (closed) return
        scope.launch {
            lifecycle.withLock {
                if (closed || preparingContainer) return@withLock
                if (!context.isLocalProotBackend() || !context.bindingAvailable() || !context.workspaceCurrent()) {
                    emitUnavailable()
                    return@withLock
                }
                val profile = runCatching { context.containerSettings.activeProfileFlow.first() }.getOrNull()
                    ?: return@withLock
                activeProfile = profile
                if (!runCatching { context.runtime.supports(profile) }.getOrDefault(false)) {
                    emitUnavailable()
                    return@withLock
                }
                if (runCatching { context.runtime.isReady(profile) }.getOrDefault(false)) {
                    evaluateLocked()
                    return@withLock
                }
                if (!runCatching { context.runtime.canPrepare(profile) }.getOrDefault(false)) {
                    emit(
                        LspStatus.NEEDS_CONTAINER,
                        server = selected,
                        capabilities = null,
                        diagnostics = emptyList(),
                        canPrepare = false
                    )
                    return@withLock
                }
                preparingContainer = true
                val clearMemoryPause = pauseReason == LspPauseReason.MEMORY
                emit(
                    LspStatus.STARTING,
                    server = selected,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = true
                )
                try {
                    context.runtime.prepareContainer(profile)
                    if (clearMemoryPause && pauseReason == LspPauseReason.MEMORY) pauseReason = null
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    FileLogger.w(TAG, "准备 LSP 容器失败: ${(t as? LspRuntimeException)?.reason ?: t.javaClass.simpleName}")
                    val failure = (t as? LspRuntimeException)?.reason?.let(::statusForRuntimeFailure)
                        ?: LspStatus.FAILED
                    emit(
                        failure,
                        server = selected,
                        capabilities = null,
                        diagnostics = emptyList(),
                        canPrepare = canPrepare(profile)
                    )
                    return@withLock
                } finally {
                    preparingContainer = false
                }
                evaluateLocked()
            }
        }
    }

    override fun close() {
        if (!closedFlag.compareAndSet(false, true)) return
        requestEpoch.incrementAndGet()
        diagnosticsJob?.cancel()
        clientJobs.forEach { it.cancel() }
        clientJobs = emptyList()
        scope.cancel()
        context.processHost.release(ownerId)
        onClosed(this)
    }

    fun onMemoryPressure() {
        if (closed) return
        pauseReason = LspPauseReason.MEMORY
        requestEpoch.incrementAndGet()
        diagnosticsJob?.cancel()
        val current = _state.value
        if (current.status == LspStatus.READY || current.status == LspStatus.STARTING) {
            _state.update {
                it.copy(status = LspStatus.PAUSED, capabilities = null, diagnostics = emptyList())
            }
        }
        scope.launch {
            lifecycle.withLock {
                if (closed) return@withLock
                stopClientLocked(immediate = true)
            }
        }
    }

    private fun launchCollectors() {
        scope.launch {
            context.editorSettings.settingsFlow
                .map { it.lspEnabled }
                .distinctUntilChanged()
                .collect { enabled -> onSettingChanged(enabled) }
        }
        scope.launch {
            context.foreground.isForeground
                .collect { foreground -> onForegroundChanged(foreground) }
        }
        scope.launch {
            context.containerSettings.activeProfileFlow
                .distinctUntilChanged()
                .collect { profile -> onProfileChanged(profile) }
        }
        scope.launch {
            context.plugins.servers.collect { servers ->
                pluginServers = servers
                requestEvaluate()
            }
        }
        scope.launch {
            context.workspaces.current
                .map { it?.ref }
                .distinctUntilChanged()
                .collect { requestEvaluate() }
        }
        scope.launch {
            context.backends.activeBackend.collect { requestEvaluate() }
        }
        scope.launch {
            context.runtime.maintenanceGeneration
                .drop(1)
                .collect { generation -> onMaintenanceChanged(generation) }
        }
    }

    private fun onSettingChanged(enabled: Boolean) {
        if (closed) return
        settingsEnabled = enabled
        if (!enabled) {
            pauseReason = null
            requestEpoch.incrementAndGet()
            diagnosticsJob?.cancel()
            _state.update {
                it.copy(status = LspStatus.DISABLED, capabilities = null, diagnostics = emptyList())
            }
            scope.launch {
                lifecycle.withLock {
                    if (!closed) stopClientLocked(immediate = true)
                }
            }
        } else {
            if (pauseReason != null && pauseReason != LspPauseReason.BACKGROUND) return
            scope.launch {
                lifecycle.withLock {
                    if (closed) return@withLock
                    evaluateLocked()
                }
            }
        }
    }

    private fun onForegroundChanged(foreground: Boolean) {
        if (closed) return
        if (!foreground) {
            if (_state.value.status == LspStatus.READY || _state.value.status == LspStatus.STARTING ||
                currentClient != null
            ) {
                pauseReason = LspPauseReason.BACKGROUND
                requestEpoch.incrementAndGet()
                diagnosticsJob?.cancel()
                _state.update {
                    it.copy(status = LspStatus.PAUSED, capabilities = null, diagnostics = emptyList())
                }
                scope.launch {
                    lifecycle.withLock {
                        if (!closed) stopClientLocked(immediate = true)
                    }
                }
            }
        } else {
            if (pauseReason != LspPauseReason.BACKGROUND) return
            scope.launch {
                lifecycle.withLock {
                    if (closed) return@withLock
                    pauseReason = null
                    evaluateLocked()
                }
            }
        }
    }

    private fun onProfileChanged(profile: ContainerProfile) {
        if (closed) return
        if (activeProfile == profile) return
        activeProfile = profile
        scope.launch {
            lifecycle.withLock {
                if (closed) return@withLock
                evaluateLocked()
            }
        }
    }

    private fun onMaintenanceChanged(@Suppress("UNUSED_PARAMETER") generation: Long) {
        if (closed) return
        // 维护开始后旧进程持有的 rootfs 已不可信；不进自动重启，等用户 retry/重新打开。
        pauseReason = LspPauseReason.MAINTENANCE
        requestEpoch.incrementAndGet()
        diagnosticsJob?.cancel()
        if (_state.value.status == LspStatus.READY || _state.value.status == LspStatus.STARTING ||
            currentClient != null
        ) {
            _state.update {
                it.copy(status = LspStatus.PAUSED, capabilities = null, diagnostics = emptyList())
            }
        }
        scope.launch {
            lifecycle.withLock {
                if (!closed) stopClientLocked(immediate = true)
            }
        }
    }

    private fun requestEvaluate() {
        if (closed) return
        scope.launch {
            lifecycle.withLock {
                if (!closed) {
                    try {
                        evaluateLocked()
                    } finally {
                        if (!firstEvaluation.isCompleted) firstEvaluation.complete(Unit)
                    }
                }
            }
        }
    }

    private suspend fun ensureSessionReady(): Boolean {
        if (closed) return false
        if (!firstEvaluation.isCompleted) {
            withTimeoutOrNull(FIRST_EVALUATION_WAIT_MS) { firstEvaluation.await() }
        }
        if (closed) return false
        when (_state.value.status) {
            LspStatus.READY -> return currentClient != null && clientOpen
            LspStatus.STARTING -> {
                if (!startingServer) return currentClient != null && clientOpen
                val result = withTimeoutOrNull(START_WAIT_MS) {
                    state.first { it.status != LspStatus.STARTING || closed }
                }
                return result?.status == LspStatus.READY && currentClient != null
            }
            LspStatus.PAUSED -> {
                if (pauseReason == LspPauseReason.MEMORY || pauseReason == LspPauseReason.MAINTENANCE) return false
                if (!context.foreground.current()) return false
                lifecycle.withLock {
                    if (closed) return@withLock
                    pauseReason = null
                    evaluateLocked()
                }
                return _state.value.status == LspStatus.READY && currentClient != null
            }
            else -> return false
        }
    }

    private suspend fun evaluateLocked() {
        if (closed) return
        installServerFailed = false
        installServerMessage = null
        val doc = document
        if (doc == null) {
            stopClientLocked(immediate = true)
            selected = null
            emitUnavailable()
            return
        }
        if (!LspWorkspaceUris.validateLocalDocument(doc)) {
            stopClientLocked(immediate = true)
            selected = null
            emitUnavailable()
            return
        }
        if (!context.isLocalProotBackend() || !context.bindingAvailable() ||
            !context.workspaceCurrent() || context.workspace?.available != true
        ) {
            pauseReason = null
            stopClientLocked(immediate = true)
            selected = null
            emitUnavailable()
            return
        }

        val boundWorkspace = requireNotNull(context.workspace)

        val settings = runCatching { context.editorSettings.settingsFlow.first() }.getOrNull()
        if (settings == null) {
            // 读不到设置时按关闭处理，避免未经用户确认启动进程。
            stopClientLocked(immediate = true)
            emitDisabled()
            return
        }
        if (!settings.loaded) {
            // UI 首次读取 DataStore 前的内存默认值不可作为启动依据；等 Flow 给出已加载值。
            stopClientLocked(immediate = true)
            emit(
                LspStatus.STARTING,
                server = selected,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }
        settingsEnabled = settings.lspEnabled
        if (!settings.lspEnabled) {
            stopClientLocked(immediate = true)
            emitDisabled()
            return
        }

        val profile = runCatching { context.containerSettings.activeProfileFlow.first() }.getOrNull()
        if (profile == null || !runCatching { context.runtime.supports(profile) }.getOrDefault(false)) {
            stopClientLocked(immediate = true)
            emitUnavailable()
            return
        }
        activeProfile = profile

        val pluginCandidates = runCatching { context.plugins.servers.first() }.getOrDefault(pluginServers)
            .filter { candidate ->
                candidate.matches(doc.relativePath) &&
                    runCatching { context.plugins.isCurrent(candidate) }.getOrDefault(false)
            }
            .distinctBy { it.id }
        pluginServers = pluginCandidates
        cachedCandidates = pluginCandidates

        if (LspWorkspaceUris.isTooLarge(readSnapshot().text)) {
            stopClientLocked(immediate = true)
            if (pluginCandidates.isEmpty()) {
                emitUnavailable()
            } else {
                emit(
                    LspStatus.TOO_LARGE,
                    server = null,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
            }
            return
        }

        if (pluginCandidates.isEmpty()) {
            selected = null
            stopClientLocked(immediate = true)
            emitUnavailable()
            return
        }

        val storedChoices = pluginCandidates.map { it.languageId }.distinct().mapNotNull { languageId ->
            runCatching { context.choices.choiceFor(boundWorkspace.ref, languageId) }.getOrNull()
        }
        val validChoice = storedChoices
            .firstOrNull { choice -> pluginCandidates.any { choice.matches(it) } }
            ?.let { choice -> pluginCandidates.first { choice.matches(it) } }

        if (validChoice == null) {
            // 首次使用、插件升级/卸载或尚未确认：不自动沿用任何候选，交给用户重新确认。
            selected = null
            stopClientLocked(immediate = true)
            emit(
                LspStatus.CHOOSE_SERVER,
                server = null,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = canPrepare(profile)
            )
            return
        }
        selected = validChoice

        val spec = requireNotNull(selected)
        if (!selectionStillValidLocked(spec, doc)) {
            selected = null
            stopClientLocked(immediate = true)
            if (pluginCandidates.isNotEmpty()) {
                emit(
                    LspStatus.CHOOSE_SERVER,
                    server = null,
                    candidates = pluginCandidates,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = canPrepare(profile)
                )
            } else {
                emitUnavailable()
            }
            return
        }
        if (spec.command.isEmpty() || spec.command.firstOrNull().isNullOrBlank()) {
            stopClientLocked(immediate = true)
            emit(
                LspStatus.MISSING_COMMAND,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = canPrepare(profile),
                canInstall = spec.install != null
            )
            return
        }

        val ready = runCatching { context.runtime.isReady(profile) }.getOrDefault(false)
        if (!ready) {
            stopClientLocked(immediate = true)
            emit(
                LspStatus.NEEDS_CONTAINER,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = canPrepare(profile)
            )
            return
        }

        if (!context.foreground.current()) {
            pauseReason = LspPauseReason.BACKGROUND
            stopClientLocked(immediate = true)
            emit(
                LspStatus.PAUSED,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }
        if (pauseReason == LspPauseReason.MEMORY) {
            stopClientLocked(immediate = true)
            emit(
                LspStatus.PAUSED,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }

        val key = LspProcessKey(
            backendInstanceId = context.binding.instanceId,
            backendEnvironmentKey = context.binding.environmentCacheKey,
            workspaceRef = boundWorkspace.ref.stableKey,
            workspacePath = boundWorkspace.path,
            profileIdentity = profile.id,
            maintenanceGeneration = context.runtime.maintenanceGeneration.value,
            serverId = spec.id,
            pluginRevision = spec.pluginRevision,
            command = spec.command.joinToString("\u0000")
        )

        val existingClient = context.processHost.currentClient(ownerId)
        if (existingClient != null && existingClient === currentClient && currentKey == key &&
            !existingClient.terminated.isCompleted
        ) {
            try {
                val current = readSnapshot()
                syncMutex.withLock {
                    applySnapshotLocked(existingClient, current.text, current.textRevision)
                }
                emit(
                    LspStatus.READY,
                    server = spec,
                    candidates = pluginCandidates,
                    capabilities = existingClient.capabilities,
                    diagnostics = _state.value.diagnostics,
                    canPrepare = false
                )
                if (snapshotFullySynced()) scheduleDiagnostics()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                FileLogger.w(TAG, "复用 LSP server 时同步文档失败: ${t.javaClass.simpleName}")
                stopClientLocked(immediate = true)
                emit(
                    LspStatus.FAILED,
                    server = spec,
                    candidates = pluginCandidates,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = !ready
                )
            }
            return
        }

        // server/profile/工作区变化或旧 client 已终止：先回收旧句柄，避免旧回调影响新文档。
        if (currentClient != null) stopClientLocked(immediate = true)

        startingServer = true
        emit(
            LspStatus.STARTING,
            server = spec,
            candidates = pluginCandidates,
            capabilities = null,
            diagnostics = emptyList(),
            canPrepare = false
        )
        val client = try {
            context.processHost.acquire(ownerId, key) {
                context.startClient(spec, profile, boundWorkspace.path)
            }
        } catch (t: Throwable) {
            startingServer = false
            if (t is CancellationException) throw t
            FileLogger.w(TAG, "启动 LSP server 失败: ${spec.id} (${t.javaClass.simpleName})")
            val failure = classifyStartFailure(t, spec)
            emit(
                failure,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = !ready,
                canInstall = failure == LspStatus.MISSING_COMMAND && spec.install != null
            )
            return
        }
        startingServer = false

        if (closed || !context.bindingAvailable() || !context.workspaceCurrent()) {
            stopClientLocked(immediate = true)
            selected = null
            emitUnavailable()
            return
        }
        if (!settingsEnabled) {
            stopClientLocked(immediate = true)
            emitDisabled()
            return
        }
        if (context.runtime.maintenanceGeneration.value != key.maintenanceGeneration) {
            pauseReason = LspPauseReason.MAINTENANCE
            stopClientLocked(immediate = true)
            emit(
                LspStatus.PAUSED,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }
        if (!context.foreground.current() || pauseReason == LspPauseReason.MEMORY ||
            pauseReason == LspPauseReason.MAINTENANCE
        ) {
            stopClientLocked(immediate = true)
            emit(
                LspStatus.PAUSED,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }
        if (!selectionStillValidLocked(spec, doc)) {
            stopClientLocked(immediate = true)
            selected = null
            emit(
                LspStatus.CHOOSE_SERVER,
                server = null,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
            return
        }

        currentClient = client
        currentKey = key
        clientOpen = false
        clientVersion = -1
        clientRevision = Long.MIN_VALUE
        clientText = initialText
        launchClientCollectors(client)

        try {
            val snapshotToOpen = readSnapshot()
            if (LspWorkspaceUris.isTooLarge(snapshotToOpen.text)) {
                stopClientLocked(immediate = true)
                emit(
                    LspStatus.TOO_LARGE,
                    server = null,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
                return
            }
            if (!context.bindingAvailable() || !context.workspaceCurrent()) {
                stopClientLocked(immediate = true)
                selected = null
                emitUnavailable()
                return
            }
            if (!settingsEnabled) {
                stopClientLocked(immediate = true)
                emitDisabled()
                return
            }
            val openResult = context.processHost.openOrChange(
                ownerId,
                doc.serverUri,
                spec.languageId,
                snapshotToOpen.text
            )
            clientOpen = true
            clientVersion = openResult.version
            clientText = snapshotToOpen.text
            clientRevision = snapshotToOpen.textRevision

            // 打开期间 UI 可能又改了；发送任何 didChange 前复核上限/绑定/授权，不能把握手期间粘贴的超大文本送出去。
            val after = readSnapshot()
            if (LspWorkspaceUris.isTooLarge(after.text)) {
                stopClientLocked(immediate = true)
                emit(
                    LspStatus.TOO_LARGE,
                    server = null,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
                return
            }
            if (!context.bindingAvailable() || !context.workspaceCurrent()) {
                stopClientLocked(immediate = true)
                selected = null
                emitUnavailable()
                return
            }
            if (!settingsEnabled) {
                stopClientLocked(immediate = true)
                emitDisabled()
                return
            }
            if (after.text != clientText || after.textRevision != clientRevision) {
                if (!selectionStillValidLocked(spec, doc)) {
                    stopClientLocked(immediate = true)
                    selected = null
                    emit(
                        LspStatus.CHOOSE_SERVER,
                        server = null,
                        candidates = pluginCandidates,
                        capabilities = null,
                        diagnostics = emptyList(),
                        canPrepare = false
                    )
                    return
                }
                val version = context.processHost.change(ownerId, doc.serverUri, after.text)
                clientVersion = version
                clientText = after.text
                clientRevision = after.textRevision
            }
            // 启动是长操作：完成前可能已切后台/关设置/撤销插件/切换工作区，必须复核再显示 READY。
            if (client.terminated.isCompleted || context.processHost.currentClient(ownerId) !== client) {
                stopClientLocked(immediate = true)
                emit(
                    LspStatus.PAUSED,
                    server = spec,
                    candidates = pluginCandidates,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
                requestEvaluate()
                return
            }
            if (!settingsEnabled) {
                stopClientLocked(immediate = true)
                emitDisabled()
                return
            }
            if (!context.foreground.current() || pauseReason == LspPauseReason.MEMORY ||
                pauseReason == LspPauseReason.MAINTENANCE
            ) {
                stopClientLocked(immediate = true)
                emit(
                    LspStatus.PAUSED,
                    server = spec,
                    candidates = pluginCandidates,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
                return
            }
            if (!selectionStillValidLocked(spec, doc)) {
                stopClientLocked(immediate = true)
                selected = null
                emit(
                    LspStatus.CHOOSE_SERVER,
                    server = null,
                    candidates = pluginCandidates,
                    capabilities = null,
                    diagnostics = emptyList(),
                    canPrepare = false
                )
                return
            }
            emit(
                LspStatus.READY,
                server = spec,
                candidates = pluginCandidates,
                capabilities = client.capabilities,
                diagnostics = _state.value.diagnostics,
                canPrepare = false
            )
            pendingPushDiagnostics?.let { pending ->
                pendingPushDiagnostics = null
                applyPushDiagnostics(client, doc, pending)
            }
            if (snapshotFullySynced()) scheduleDiagnostics()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            FileLogger.w(TAG, "打开 LSP 文档失败: ${spec.id} (${t.javaClass.simpleName})")
            stopClientLocked(immediate = true)
            emit(
                LspStatus.FAILED,
                server = spec,
                candidates = pluginCandidates,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
        }
    }

    private data class SnapshotUpdate(val accepted: Boolean, val changed: Boolean)

    private fun updateSnapshot(text: String, revision: Long, invalidateOnChange: Boolean): SnapshotUpdate {
        var changed = false
        val accepted = synchronized(snapshotLock) {
            if (revision < latestRevision) return SnapshotUpdate(false, false)
            changed = text != latestText || revision != latestTextRevision
            latestRevision = maxOf(latestRevision, revision)
            latestText = text
            latestTextRevision = revision
            true
        }
        if (accepted && changed && invalidateOnChange) {
            requestEpoch.incrementAndGet()
            diagnosticsJob?.cancel()
        }
        return SnapshotUpdate(accepted, changed)
    }

    private fun acceptRequestSnapshot(text: String, revision: Long): Boolean {
        if (closed) return false
        val update = updateSnapshot(text, revision, invalidateOnChange = true)
        if (!update.accepted) return false
        if (LspWorkspaceUris.isTooLarge(text)) {
            scope.launch { enterTooLarge() }
            return false
        }
        if (update.changed) {
            diagnosticsJob?.cancel()
            _state.update {
                if (it.diagnostics.isEmpty()) it else it.copy(diagnostics = emptyList())
            }
        }
        return true
    }

    private suspend fun prepareClientForRequest(
        client: LspClient,
        text: String,
        revision: Long,
        epoch: Long
    ): Boolean {
        if (!requestStillCurrent(epoch, revision, text)) return false
        if (!selectionStillValid()) {
            requestEvaluate()
            return false
        }
        return syncMutex.withLock {
            if (closed || currentClient !== client) return@withLock false
            if (!requestStillCurrent(epoch, revision, text)) return@withLock false
            if (clientText != text || clientRevision != revision || !clientOpen) {
                try {
                    applySnapshotLocked(client, text, revision)
                } catch (t: Throwable) {
                    onClientOperationFailure(client, t)
                    return@withLock false
                }
                if (snapshotFullySynced()) scheduleDiagnostics()
            }
            requestStillCurrent(epoch, revision, text)
        }
    }

    private suspend fun applySnapshotLocked(client: LspClient, text: String, revision: Long) {
        val doc = document ?: throw LspException("LSP 文档路径无效")
        if (clientOpen) {
            val version = context.processHost.change(ownerId, doc.serverUri, text)
            clientVersion = version
        } else {
            val result = context.processHost.openOrChange(ownerId, doc.serverUri, requireNotNull(selected).languageId, text)
            clientOpen = true
            clientVersion = result.version
        }
        clientText = text
        clientRevision = revision
    }

    private fun launchClientCollectors(client: LspClient) {
        clientJobs.forEach { it.cancel() }
        val doc = requireNotNull(document)
        clientJobs = listOf(
            scope.launch {
                client.diagnostics.collect { diagnostics ->
                    onPushDiagnostics(client, doc, diagnostics)
                }
            },
            scope.launch {
                client.diagnosticRefresh.drop(1).collect {
                    if (currentClient === client && _state.value.status == LspStatus.READY) {
                        scheduleDiagnostics()
                    }
                }
            },
            scope.launch {
                client.terminated.await()
                val expected = context.processHost.isExpectedStop(client)
                if (expected) context.processHost.forgetExpected(client)
                context.processHost.onClientTerminated(client)
                onClientTerminated(client, expected)
            }
        )
    }

    private fun onPushDiagnostics(client: LspClient, doc: LspWorkspaceUris.LocalDocument, diagnostics: LspDiagnostics) {
        if (closed || currentClient !== client) return
        if (diagnostics.uri != doc.serverUri) return
        if (_state.value.status == LspStatus.STARTING) {
            // didOpen 后、READY 前的首次 publishDiagnostics 不能丢；等版本/快照就绪后再判旧。
            pendingPushDiagnostics = diagnostics
            return
        }
        applyPushDiagnostics(client, doc, diagnostics)
    }

    private fun applyPushDiagnostics(
        client: LspClient,
        doc: LspWorkspaceUris.LocalDocument,
        diagnostics: LspDiagnostics
    ) {
        if (closed || currentClient !== client) return
        if (diagnostics.uri != doc.serverUri) return
        if (_state.value.status != LspStatus.READY) return
        if (diagnostics.version != null && diagnostics.version != clientVersion) return
        if (!snapshotFullySynced()) return
        _state.update { it.copy(diagnostics = diagnostics.items) }
    }

    private fun onClientTerminated(client: LspClient, expected: Boolean) {
        if (closed || currentClient !== client) return
        clientJobs.forEach { it.cancel() }
        clientJobs = emptyList()
        currentClient = null
        currentKey = null
        clientOpen = false
        clientVersion = -1
        clientRevision = Long.MIN_VALUE
        pendingPushDiagnostics = null
        diagnosticsJob?.cancel()
        if (expected) return
        if (_state.value.status == LspStatus.READY || _state.value.status == LspStatus.STARTING) {
            FileLogger.w(TAG, "LSP server 意外退出")
            emit(
                LspStatus.FAILED,
                server = selected,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = activeProfile?.let { runCatching { context.runtime.isReady(it) }.getOrDefault(false) } == false
            )
        }
    }

    private fun onClientOperationFailure(client: LspClient, t: Throwable) {
        if (t is CancellationException) throw t
        if (closed) return
        if (client.terminated.isCompleted || context.processHost.isExpectedStop(client)) {
            // terminated 监听负责状态迁移，这里只避免把主动停止误报成失败。
            return
        }
        FileLogger.w(TAG, "LSP 请求失败: ${selected?.id ?: "unknown"} (${t.javaClass.simpleName})")
    }

    private fun scheduleDiagnostics() {
        if (closed) return
        val client = currentClient ?: return
        if (_state.value.status != LspStatus.READY) return
        if (client.capabilities.pullDiagnostics.not()) return
        if (!snapshotFullySynced()) return
        val doc = document ?: return
        val epoch = requestEpoch.get()
        val snapshot = readSnapshot()
        val revision = snapshot.revision
        val text = snapshot.text
        diagnosticsJob?.cancel()
        diagnosticsJob = scope.launch {
            delay(DIAGNOSTIC_DEBOUNCE_MS)
            if (closed || currentClient !== client || !requestStillCurrent(epoch, revision, text)) return@launch
            if (!snapshotFullySynced()) return@launch
            val result = try {
                client.pullDiagnostics(doc.serverUri)
            } catch (t: Throwable) {
                onClientOperationFailure(client, t)
                return@launch
            } ?: return@launch
            if (!requestStillCurrent(epoch, revision, text) ||
                currentClient !== client || !snapshotFullySynced()
            ) {
                return@launch
            }
            _state.update { it.copy(diagnostics = result) }
        }
    }

    private suspend fun stopClientLocked(immediate: Boolean) {
        diagnosticsJob?.cancel()
        clientJobs.forEach { it.cancel() }
        clientJobs = emptyList()
        currentClient = null
        currentKey = null
        clientOpen = false
        clientVersion = -1
        clientRevision = Long.MIN_VALUE
        pendingPushDiagnostics = null
        if (immediate) {
            context.processHost.stopOwner(ownerId)
        } else {
            context.processHost.release(ownerId)
        }
    }

    private suspend fun enterTooLarge() {
        if (closed) return
        requestEpoch.incrementAndGet()
        diagnosticsJob?.cancel()
        lifecycle.withLock {
            if (closed) return@withLock
            stopClientLocked(immediate = true)
            emit(
                LspStatus.TOO_LARGE,
                server = null,
                capabilities = null,
                diagnostics = emptyList(),
                canPrepare = false
            )
        }
    }

    private fun snapshotMatches(revision: Long, text: String): Boolean = synchronized(snapshotLock) {
        latestRevision == revision && latestText == text && latestTextRevision == revision
    }

    private fun requestStillCurrent(epoch: Long, revision: Long, text: String): Boolean {
        if (closed || requestEpoch.get() != epoch) return false
        return snapshotMatches(revision, text)
    }

    private fun snapshotFullySynced(): Boolean = synchronized(snapshotLock) {
        latestRevision == latestTextRevision &&
            clientOpen &&
            clientRevision == latestRevision &&
            clientText == latestText
    }

    private fun readSnapshot(): Snapshot = synchronized(snapshotLock) {
        Snapshot(latestText, latestRevision, latestTextRevision)
    }

    private fun selectionStillValid(): Boolean {
        if (!context.isLocalProotBackend() || !context.bindingAvailable() ||
            !context.workspaceCurrent() || context.workspace?.available != true
        ) {
            requestEvaluate()
            return false
        }
        val spec = selected ?: return false
        val doc = document ?: return false
        return selectionStillValidLocked(spec, doc)
    }

    private fun selectionStillValidLocked(spec: LspServerSpec, doc: LspWorkspaceUris.LocalDocument): Boolean {
        if (!spec.matches(doc.relativePath)) return false
        return runCatching { context.plugins.isCurrent(spec) }.getOrDefault(false)
    }

    private fun canPrepare(profile: ContainerProfile): Boolean =
        runCatching { context.runtime.canPrepare(profile) }.getOrDefault(false)

    private fun classifyStartFailure(t: Throwable, spec: LspServerSpec): LspStatus {
        if (spec.command.isEmpty() || spec.command.firstOrNull().isNullOrBlank()) return LspStatus.MISSING_COMMAND
        val runtimeFailure = generateSequence(t) { it.cause }
            .filterIsInstance<LspRuntimeException>()
            .firstOrNull()
            ?.reason
        if (runtimeFailure != null) return statusForRuntimeFailure(runtimeFailure)
        val messages = generateSequence(t) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()
        return when {
            "unsupported" in messages -> LspStatus.UNAVAILABLE
            "no such file" in messages ||
                "not found" in messages ||
                "command not found" in messages ||
                "not installed" in messages ||
                "missing" in messages -> LspStatus.MISSING_COMMAND
            "container" in messages ||
                "not ready" in messages ||
                "not initialized" in messages -> LspStatus.NEEDS_CONTAINER
            else -> LspStatus.FAILED
        }
    }

    private fun statusForRuntimeFailure(reason: LspRuntimeFailure): LspStatus = when (reason) {
        LspRuntimeFailure.UNSUPPORTED -> LspStatus.UNAVAILABLE
        LspRuntimeFailure.NEEDS_CONTAINER -> LspStatus.NEEDS_CONTAINER
        LspRuntimeFailure.MISSING_COMMAND -> LspStatus.MISSING_COMMAND
        LspRuntimeFailure.FAILED -> LspStatus.FAILED
    }

    private fun emitUnavailable() {
        emit(
            LspStatus.UNAVAILABLE,
            server = null,
            capabilities = null,
            diagnostics = emptyList(),
            canPrepare = false
        )
    }

    private fun emitDisabled() {
        emit(
            LspStatus.DISABLED,
            server = null,
            capabilities = null,
            diagnostics = emptyList(),
            canPrepare = false
        )
    }

    private fun emit(
        status: LspStatus,
        server: LspServerSpec? = selected,
        candidates: List<LspServerSpec> = cachedCandidates,
        capabilities: LspCapabilities? = null,
        diagnostics: List<LspDiagnostic> = emptyList(),
        canPrepare: Boolean = false,
        canInstall: Boolean = false
    ) {
        if (status != LspStatus.MISSING_COMMAND) {
            installingServer = false
            installServerFailed = false
            installServerMessage = null
        }
        _state.value = LspDocumentState(
            status = status,
            server = server,
            candidates = candidates,
            capabilities = capabilities,
            diagnostics = diagnostics,
            canPrepareContainer = canPrepare,
            canInstallServer = canInstall,
            installingServer = installingServer,
            installServerFailed = installServerFailed,
            installServerMessage = installServerMessage
        )
    }
}