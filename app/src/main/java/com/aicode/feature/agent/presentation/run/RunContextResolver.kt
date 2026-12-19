package com.aicode.feature.agent.presentation.run

import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.tool.browser.BrowserWorkspaceToken
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import javax.inject.Inject
import javax.inject.Singleton

/** 一次会话运行固定下来的执行后端与工作区。 */
internal data class RunContext(
    val backend: ExecutionBackend,
    val workspace: Workspace,
    val browserToken: BrowserWorkspaceToken?
) {
    val workspacePath: String get() = workspace.path
}

/**
 * 运行上下文解析：按会话保存的 WorkspaceRef（或外部会话显式传入的路径/ID）固定本轮的执行后端与工作区。
 *
 * 解析失败一律返回 null 交由调用方拒绝运行，绝不在失败时回退到前台工作区。
 */
@Singleton
class RunContextResolver @Inject constructor(
    private val executionBackendRegistry: ExecutionBackendRegistry,
    private val workspaceRepository: WorkspaceRepository,
    private val sessionUseCase: SessionUseCase
) {
    /**
     * 按会话已保存的 WorkspaceRef 固定运行上下文；legacy 会话只带路径时，只有该路径能在当前
     * 后端实例内确认为已知工作区才继续，否则判定失效。
     */
    internal suspend fun resolve(sessionId: String): RunContext? {
        val session = sessionUseCase.getSessionById(sessionId) ?: return null
        val ref = session.workspaceRef
        if (ref != null) {
            val backend = findBackend(ref.backendInstanceId) ?: return null
            val workspace = workspaceRepository.resolveWorkspace(ref) ?: return null
            if (!isRunWorkspaceUsable(workspace, backend)) return null
            val bound = workspace.copy(backendId = backend.id, instanceId = backend.instanceId)
            return RunContext(backend, bound, browserTokenFor(bound))
        }
        // 只缺一个字段的“半截 ref”说明会话已有环境身份，不能降级成 legacy path。
        if (session.backendInstanceId != null || session.workspaceId != null) return null
        if (session.workspacePath.isBlank()) return null
        val backend = executionBackendRegistry.currentBackend()
        val workspace = workspaceRepository.resolveLegacyRunWorkspace(session.workspacePath) ?: return null
        if (!isRunWorkspaceUsable(workspace, backend)) return null
        val bound = workspace.copy(backendId = backend.id, instanceId = backend.instanceId)
        return RunContext(backend, bound, browserTokenFor(bound))
    }

    /**
     * 外部会话由插件显式传入工作区路径/ID。必须能解析到真实 Workspace（可用、路径一致）；
     * 解析不到时直接失效，不构造虚拟替工作区，避免宿主 fallback 工具跑到错误项目。
     */
    internal fun resolveExternal(
        workspacePath: String,
        workspaceId: String?,
        backendId: String?
    ): RunContext? {
        val backend = if (backendId.isNullOrBlank()) {
            executionBackendRegistry.currentBackend()
        } else {
            findBackend(backendId) ?: return null
        }
        val path = workspacePath.trim()
        val ref = workspaceId?.takeIf { it.isNotBlank() }
            ?.let { WorkspaceRef(backend.instanceId, it) }
        val workspace = if (ref != null) {
            val resolved = workspaceRepository.resolveWorkspace(ref) ?: return null
            if (path.isNotEmpty() && resolved.path.trimEnd('/') != path.trimEnd('/')) return null
            if (!isRunWorkspaceUsable(resolved, backend)) return null
            resolved
        } else {
            val resolved = workspaceRepository.resolveLegacyWorkspace(path) ?: return null
            if (!isRunWorkspaceUsable(resolved, backend)) return null
            resolved
        }
        val bound = workspace.copy(backendId = backend.id, instanceId = backend.instanceId)
        return RunContext(backend, bound, browserTokenFor(bound))
    }

    /** 当前选中的执行后端；无继承的运行上下文时用它启动子协程。 */
    fun currentBackend(): ExecutionBackend = executionBackendRegistry.currentBackend()

    /** 校验当前协程绑定的后端仍然可用，不可用时抛出取消。 */
    fun checkActiveBackend() {
        BackendExecutionContext.binding()?.checkActive(executionBackendRegistry)
    }

    private fun findBackend(instanceId: String): ExecutionBackend? {
        executionBackendRegistry.backends.value.firstOrNull { it.instanceId == instanceId }?.let { return it }
        val current = executionBackendRegistry.currentBackend()
        if (current.instanceId == instanceId) return current
        return executionBackendRegistry.find(instanceId)
    }

    /** 插件后端不支持同一后端的并发工作区，运行必须仍停在前台选中的工作区。 */
    private fun isRunWorkspaceUsable(workspace: Workspace, backend: ExecutionBackend): Boolean {
        if (!workspace.available || workspace.instanceId != backend.instanceId) return false
        if (backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID ||
            backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        ) return true
        return executionBackendRegistry.isWorkspaceCurrent(workspace.ref)
    }

    private fun browserTokenFor(workspace: Workspace): BrowserWorkspaceToken? =
        workspaceRepository.bindBrowserWorkspace(workspace.ref)
}
