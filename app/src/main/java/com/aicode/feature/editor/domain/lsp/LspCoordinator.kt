package com.aicode.feature.editor.domain.lsp

import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.data.lsp.LspChoiceRepository
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.plugin.domain.LspPluginRegistry
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 本地 LSP 会话编排入口。
 *
 * 只协调“一个进程 + 一个当前文档”的宿主侧策略：工作区/后端快照绑定、server 选择与插件修订、
 * 文档版本过期、容器准备、前后台/低内存停启。协议、传输、文档 diff、进程启动与插件清单分别
 * 由 [LspClient]、[LspLocalRuntime]、[LspPluginRegistry] 负责。
 */
@Singleton
class LspCoordinator @Inject constructor(
    private val workspaces: WorkspaceRepository,
    private val backends: ExecutionBackendRegistry,
    private val runtime: LspLocalRuntime,
    private val pluginRegistry: LspPluginRegistry,
    private val choices: LspChoiceRepository,
    private val editorSettings: EditorSettingsRepository,
    private val containerSettings: ContainerSettingsRepository,
    private val foreground: AppForegroundMonitor
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processHost = LspProcessHost(scope)
    private val activeLock = Any()
    private val nextOwnerId = AtomicLong(1L)
    private val collectorsStarted = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var active: LspDocumentSessionImpl? = null

    private fun startCollectorsOnce() {
        if (!collectorsStarted.compareAndSet(false, true)) return
        // 这些回收条件不能依赖某个文档会话的 scope：最后一个编辑器关闭后仍可能留有 15 秒 idle 进程。
        scope.launch {
            foreground.isForeground.drop(1).collect { isForeground ->
                if (!isForeground) processHost.requestStop()
            }
        }
        scope.launch {
            editorSettings.settingsFlow
                .map { it.lspEnabled }
                .distinctUntilChanged()
                .collect { enabled -> if (!enabled) processHost.requestStop() }
        }
        scope.launch {
            workspaces.current
                .map { it?.ref?.stableKey }
                .distinctUntilChanged()
                .collect { workspaceKey ->
                    processHost.requestStopIf { key -> key.workspaceRef != workspaceKey }
                }
        }
        scope.launch {
            backends.activeBackend.collect { backend ->
                processHost.requestStopIf { key ->
                    key.backendInstanceId != backend.instanceId ||
                        key.backendEnvironmentKey != backend.environmentCacheKey()
                }
            }
        }
        scope.launch {
            pluginRegistry.servers.collect { servers ->
                val current = servers.map { it.id to it.pluginRevision }.toSet()
                processHost.requestStopIf { key ->
                    !key.serverId.startsWith("builtin:") && (key.serverId to key.pluginRevision) !in current
                }
            }
        }
        scope.launch {
            runtime.maintenanceGeneration.drop(1).collect { processHost.requestStop() }
        }
    }

    /**
     * 绑定到当前打开的编辑器文档。重复 attach 同一文件会先关闭旧句柄（didClose），
     * 新句柄获得唯一的 owner token，旧句柄的异步 close/请求不会误关新文档。
     */
    fun attach(
        binding: BackendExecutionBinding,
        path: String,
        initialText: String
    ): LspDocumentSession {
        startCollectorsOnce()
        val workspace = binding.workspace
        val local = binding.backendId == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID &&
            !binding.backend.capabilities.isRemoteEnvironment
        val document = if (local) {
            workspace?.let { LspWorkspaceUris.resolveLocalDocumentLexical(it.path, path) }
        } else {
            null
        }
        val initialStatus = when {
            !local || workspace == null || document == null -> LspStatus.UNAVAILABLE
            else -> LspStatus.STARTING
        }

        val ownerId = nextOwnerId.getAndIncrement()
        val session = LspDocumentSessionImpl(
            context = context(
                binding = binding,
                workspace = workspace
            ),
            initialText = initialText,
            ownerId = ownerId,
            document = document,
            initialStatus = initialStatus,
            onClosed = ::forget
        )

        val previous = synchronized(activeLock) {
            active.also { active = session }
        }
        previous?.close()
        session.startSession()
        return session
    }

    /** 低内存回调：立即停进程并进入 PAUSED，不在此处拉起任何自动重启。 */
    fun onLowMemory() {
        active?.onMemoryPressure()
        processHost.requestStop()
    }

    private fun context(
        binding: BackendExecutionBinding,
        workspace: com.aicode.feature.workspace.domain.model.Workspace?
    ): LspSessionContext {
        return LspSessionContext(
            binding = binding,
            workspace = workspace,
            backends = backends,
            workspaces = workspaces,
            runtime = runtime,
            plugins = pluginRegistry,
            choices = choices,
            editorSettings = editorSettings,
            containerSettings = containerSettings,
            foreground = foreground,
            processHost = processHost,
            startClient = { spec, profile, workspacePath -> startClient(spec, profile, workspacePath) },
            dispatcher = Dispatchers.IO
        )
    }

    private suspend fun startClient(
        spec: LspServerSpec,
        profile: ContainerProfile,
        workspacePath: String
    ): LspClient {
        val process = runtime.start(profile, workspacePath, spec)
        return try {
            LspClient.start(
                process = process,
                rootUri = LspWorkspaceUris.SERVER_WORKSPACE_URI,
                workspaceName = WORKSPACE_NAME,
                initializationOptions = spec.initializationOptions,
                settings = spec.settings,
                preferPullDiagnostics = true
            )
        } catch (t: Throwable) {
            runCatching { process.destroy() }
            runCatching {
                if (!process.waitFor(PROCESS_DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                }
            }
            throw t
        }
    }

    private fun forget(session: LspDocumentSessionImpl) {
        synchronized(activeLock) {
            if (active === session) active = null
        }
    }

    private companion object {
        const val WORKSPACE_NAME = "workspace"
        const val PROCESS_DESTROY_GRACE_MS = 500L
    }
}