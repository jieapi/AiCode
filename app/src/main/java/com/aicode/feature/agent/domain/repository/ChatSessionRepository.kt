package com.aicode.feature.agent.domain.repository

import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import kotlinx.coroutines.flow.Flow

/** 会话记录的 domain 端口：读取返回 [ChatSession]，写入接收 [ChatSession]。 */
interface ChatSessionRepository {
    suspend fun upsert(session: ChatSession)

    fun getAllStandardSessionsFlow(): Flow<List<ChatSession>>

    fun getAllSessionsByWorkspaces(workspacePaths: List<String>): Flow<List<ChatSession>>

    /** 跨工作区迁移根会话及其派生子代理会话（legacy 路径之间）。 */
    suspend fun moveSessionsToWorkspace(sessionIds: List<String>, targetWorkspacePath: String): Int

    /** 显式移动到离线 legacy 路径：根会话与子代理会话一并清空 ref。 */
    suspend fun moveSessionsToLegacyWorkspace(sessionIds: List<String>, targetWorkspacePath: String): Int

    /** 将根会话及其子代理会话迁移到目标工作区，并在同一事务内写入目标 workspace ref。 */
    suspend fun moveSessionsToWorkspaceRef(
        sessionIds: List<String>,
        targetWorkspacePath: String,
        backendInstanceId: String,
        workspaceId: String
    ): Int

    fun getAllSessionsByWorkspaceRef(backendInstanceId: String, workspaceId: String): Flow<List<ChatSession>>

    /** 当前后端全部可见工作区的会话（ref 精确匹配 + 无歧义的 legacy 同路径）。 */
    fun getAllSessionsByBackendWorkspaces(
        backendInstanceId: String,
        workspaceIds: List<String>,
        legacyPaths: List<String>
    ): Flow<List<ChatSession>>

    /** 当前后端全部可见工作区的会话快照，供切区时挑选最近/空会话。 */
    suspend fun getAllSessionsByBackendWorkspacesOnce(
        backendInstanceId: String,
        workspaceIds: List<String>,
        legacyPaths: List<String>
    ): List<ChatSession>

    fun getRootSessionsByWorkspaceRef(backendInstanceId: String, workspaceId: String): Flow<List<ChatSession>>

    suspend fun getAllSessionsByWorkspaceOnce(workspacePath: String): List<ChatSession>

    suspend fun getRootSessionsByWorkspaceOnce(workspacePath: String): List<ChatSession>

    suspend fun getEmptyRootSessionByWorkspace(workspacePath: String): ChatSession?

    /** 最近更新的根会话（忽略置顶），供启动时「打开最近会话」。 */
    suspend fun getLatestRootSessionByWorkspace(workspacePath: String): ChatSession?

    suspend fun getAllSessionsByWorkspaceRefOnce(backendInstanceId: String, workspaceId: String): List<ChatSession>

    suspend fun getRootSessionsByWorkspaceRefOnce(backendInstanceId: String, workspaceId: String): List<ChatSession>

    suspend fun getLatestRootSessionByWorkspaceRef(backendInstanceId: String, workspaceId: String): ChatSession?

    suspend fun getEmptyRootSessionByWorkspaceRef(backendInstanceId: String, workspaceId: String): ChatSession?

    /** 目标工作区（ref 精确匹配）或同路径无歧义 legacy 记录中的空根会话，供迁移后回收。 */
    suspend fun getEmptyRootSessionsByWorkspaceRefOrLegacy(
        backendInstanceId: String,
        workspaceId: String,
        workspacePath: String
    ): List<ChatSession>

    suspend fun deleteByWorkspaceRef(backendInstanceId: String, workspaceId: String)

    suspend fun getLegacySessionsByWorkspaceOnce(workspacePath: String): List<ChatSession>

    suspend fun claimLegacySessions(sessionIds: List<String>, backendInstanceId: String, workspaceId: String): Int

    /** 同路径是否存在已绑定到其他 workspace/后端实例的会话，供 legacy 准入 fail-closed。 */
    suspend fun hasConflictingWorkspaceOnPath(path: String, instanceId: String, id: String): Boolean

    /** 指定父会话的全部子会话（子代理），按最近更新降序。 */
    suspend fun getSubSessionsByParentOnce(parentId: String): List<ChatSession>

    /** 全部会话的一次性快照。 */
    suspend fun getAllOnce(): List<ChatSession>

    suspend fun getById(id: String): ChatSession?

    suspend fun getByIdAndWorkspaceRef(id: String, backendInstanceId: String, workspaceId: String): ChatSession?

    /** 单个会话的实时流（根会话与子会话通用）。 */
    fun getByIdFlow(id: String): Flow<ChatSession?>

    suspend fun updateTitle(id: String, title: String)

    suspend fun touch(id: String, updatedAt: Long)

    suspend fun updatePinned(id: String, pinned: Boolean)

    suspend fun delete(id: String)

    suspend fun deleteByWorkspace(workspacePath: String)

    suspend fun updateProviderModel(id: String, providerId: String?, model: String?)

    /** 返回变更前的会话快照；会话不存在或 provider/model 未变时返回 null。 */
    suspend fun changeProviderModel(id: String, providerId: String, model: String): ChatSession?

    /** 返回变更前的模式；会话不存在或模式未变时返回 null。 */
    suspend fun changeMode(id: String, mode: AgentMode): AgentMode?

    suspend fun updateReasoningEffort(id: String, effort: String)

    suspend fun updateFastMode(id: String, enabled: Boolean)

    /** 设定/覆盖 goal：同时重置轮次计数与 token 快照。goal 为 null 表示清除。 */
    suspend fun updateGoal(id: String, goal: String?, status: GoalStatus?, startInput: Int, startOutput: Int)

    suspend fun updateGoalStatus(id: String, status: GoalStatus?)

    suspend fun incrementGoalTurn(id: String)

    suspend fun addTokenUsage(id: String, inputTokens: Int, outputTokens: Int)

    suspend fun updateLastInputTokens(id: String, lastInputTokens: Int)

    suspend fun updateWorkflow(id: String, workflowId: String?, workflowState: String? = null)

    suspend fun updateWorkflowState(id: String, workflowState: String?)
}
