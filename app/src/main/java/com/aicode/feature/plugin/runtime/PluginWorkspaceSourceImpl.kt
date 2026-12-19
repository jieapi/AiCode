package com.aicode.feature.plugin.runtime

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.workspace.domain.PluginWorkspaceSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.StateFlow

/** 把插件注册工作区按 workspace 端口暴露。 */
@Singleton
class PluginWorkspaceSourceImpl @Inject constructor(
    private val registry: PluginWorkspaceRegistry
) : PluginWorkspaceSource {

    override val workspacesByBackend: StateFlow<Map<String, List<Workspace>>> = registry.workspacesByBackend

    override fun workspacesFor(backendId: String): List<Workspace> = registry.workspacesFor(backendId)

    override fun upsert(backendId: String, items: List<Workspace>) = registry.upsert(backendId, items)

    override fun remove(backendId: String, ids: Collection<String>) = registry.remove(backendId, ids)
}
