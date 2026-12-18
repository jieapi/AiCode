package com.aicode.feature.workspace.data.repository

import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.plugin.runtime.PluginExecutionBackendAdapter
import com.aicode.feature.workspace.domain.model.Workspace

/** 插件执行后端的工作区访问：委托后端提供的 workspace 处理器。 */
internal class PluginWorkspaceAccess : WorkspaceAccess {

    override suspend fun listWorkspaces(backend: ExecutionBackend): List<Workspace> =
        (backend as? PluginExecutionBackendAdapter)
            ?.let { adapter -> backendCall { adapter.listWorkspaces() }.orEmpty() }
            .orEmpty()

    override suspend fun createWorkspace(
        backend: ExecutionBackend,
        name: String,
        existingNames: Set<String>,
        checkCurrent: suspend () -> Unit
    ): Workspace? {
        val adapter = backend as? PluginExecutionBackendAdapter ?: return null
        return backendCall { adapter.createWorkspace(name) }?.takeIf { it.id.isNotBlank() }
    }

    override suspend fun deleteWorkspace(
        backend: ExecutionBackend,
        target: Workspace,
        checkCurrent: suspend () -> Unit
    ): Boolean {
        val adapter = backend as? PluginExecutionBackendAdapter ?: return false
        return backendCall { adapter.deleteWorkspace(target.id) } == true
    }

    override fun fallbackPath(): String? = null

    /** 选中工作区后通知插件后端。 */
    suspend fun selectWorkspace(adapter: PluginExecutionBackendAdapter, target: Workspace) {
        backendCall { adapter.selectWorkspace(target) }
    }
}
