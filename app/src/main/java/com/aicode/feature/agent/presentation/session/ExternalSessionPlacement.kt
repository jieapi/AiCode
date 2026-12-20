package com.aicode.feature.agent.presentation.session

import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.session.external.ExternalSessionGroup
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary

/**
 * 外部会话在侧栏中的归属：摘要的 `backendId + workspaceId` 对应到已注册工作区时归入该工作区组，
 * 对应不到的留在按插件的兜底组；对应到但工作区不在当前可见后端的会话不展示，与本地会话一致。
 */
internal object ExternalSessionPlacement {

    fun workspaceRefOf(session: ExternalSessionSummary, workspaces: List<Workspace>): WorkspaceRef? {
        val backendId = session.backendId ?: return null
        val workspaceId = session.workspaceId?.takeIf { it.isNotBlank() } ?: return null
        return workspaces.firstOrNull { it.backendId == backendId && it.id == workspaceId }?.ref
    }

    fun unplacedGroups(
        groups: List<ExternalSessionGroup>,
        workspaces: List<Workspace>
    ): List<ExternalSessionGroup> = groups.mapNotNull { group ->
        val sessions = group.sessions.filter { workspaceRefOf(it, workspaces) == null }
        if (sessions.isEmpty() && !group.loading && group.error == null) return@mapNotNull null
        group.copy(sessions = sessions)
    }
}
