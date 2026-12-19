package com.aicode.feature.workspace.domain

import kotlinx.coroutines.flow.Flow

/** 移除外部工作区时是否一并删除其聊天记录；由 settings 侧实现并绑定。 */
interface WorkspaceRemovalSettings {
    val deleteExternalWorkspaceSessionsFlow: Flow<Boolean>
    suspend fun deleteExternalWorkspaceSessions(): Boolean
}
