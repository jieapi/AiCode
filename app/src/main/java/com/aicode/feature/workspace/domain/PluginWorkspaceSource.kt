package com.aicode.feature.workspace.domain

import com.aicode.core.workspace.model.Workspace
import kotlinx.coroutines.flow.StateFlow

/** 插件动态注册的工作区；由 plugin 侧实现并绑定。 */
interface PluginWorkspaceSource {
    val workspacesByBackend: StateFlow<Map<String, List<Workspace>>>

    fun workspacesFor(backendId: String): List<Workspace>

    fun upsert(backendId: String, items: List<Workspace>)

    fun remove(backendId: String, ids: Collection<String>)
}
