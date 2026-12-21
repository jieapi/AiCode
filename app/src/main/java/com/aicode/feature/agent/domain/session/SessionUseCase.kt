package com.aicode.feature.agent.domain.session

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.model.ReasoningEffort
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.core.workspace.model.WorkspaceRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.util.UUID
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionUseCase @Inject constructor(
    private val chatSessionRepository: ChatSessionRepository,
    private val messageRepository: MessageRepository,
    @param:ApplicationContext private val appContext: Context,
    private val observationEvents: ChatObservationEvents
) {
    companion object {
        private const val TAG = "SessionUseCase"
        const val TITLE_MAX = 20
        /** 工具占位行前缀：标记「执行中、结果未回」的孤儿，UI 与回放据此识别。 */
        const val PENDING_TOOL_MARKER = "[running]"
        /** 历史版本 emoji 前缀；冷启动收尾与回放仍需识别。 */
        const val LEGACY_PENDING_TOOL_MARKER = "\u23F3"
        /** 历史版本停止 emoji 前缀；UI 剥离结果文本时兼容。 */
        const val LEGACY_STOPPED_TOOL_MARKER = "\u23F9"
    }

    /** 冷启动收尾：上次进程被杀时若有工具正在执行，其占位行会永久显示「执行中」。 */
    suspend fun initColdStartCleanup() {
        runCatching {
            val n = listOf(PENDING_TOOL_MARKER, LEGACY_PENDING_TOOL_MARKER).sumOf { marker ->
                messageRepository.markPendingToolsInterrupted(
                    toolRole = MessageRole.TOOL.name,
                    pendingPrefix = "$marker%",
                    interruptedContent = appContext.getString(R.string.chat_tool_interrupted)
                )
            }
            if (n > 0) FileLogger.i(TAG, "冷启动收尾 $n 条残留「执行中」工具行为已中断")
        }.onFailure { FileLogger.e(TAG, "回收残留执行中工具行失败", it) }
    }

    fun newSession(
        workspacePath: String,
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: String = ReasoningEffort.MEDIUM.name,
        mode: AgentMode = AgentMode.BUILD
    ): ChatSession {
        val now = System.currentTimeMillis()
        return ChatSession(
            id = UUID.randomUUID().toString(),
            title = appContext.getString(R.string.chat_default_session_title),
            workspacePath = workspacePath,
            createdAt = now,
            updatedAt = now,
            mode = mode,
            providerId = providerId,
            model = model,
            reasoningEffort = runCatching { ReasoningEffort.valueOf(reasoningEffort) }.getOrDefault(ReasoningEffort.MEDIUM)
        )
    }

    fun newSession(
        workspaceRef: WorkspaceRef,
        workspacePath: String,
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: String = ReasoningEffort.MEDIUM.name,
        mode: AgentMode = AgentMode.BUILD
    ): ChatSession = newSession(workspacePath, providerId, model, reasoningEffort, mode).copy(workspaceRef = workspaceRef)

    fun getSessionsOfWorkspace(workspaceRef: WorkspaceRef) =
        chatSessionRepository.getAllSessionsByWorkspaceRef(workspaceRef.backendInstanceId, workspaceRef.workspaceId)

    fun getRootSessionsOfWorkspace(workspaceRef: WorkspaceRef) =
        chatSessionRepository.getRootSessionsByWorkspaceRef(workspaceRef.backendInstanceId, workspaceRef.workspaceId)

    suspend fun deleteSessionsByWorkspace(workspaceRef: WorkspaceRef): Int {
        val sessions = chatSessionRepository.getAllSessionsByWorkspaceRefOnce(workspaceRef.backendInstanceId, workspaceRef.workspaceId)
        if (sessions.isEmpty()) return 0
        sessions.forEach { messageRepository.deleteBySession(it.id) }
        chatSessionRepository.deleteByWorkspaceRef(workspaceRef.backendInstanceId, workspaceRef.workspaceId)
        sessions.forEach { session -> notifySessionDeleted(session, workspaceRef) }
        return sessions.size
    }

    suspend fun getFirstSessionOfWorkspace(workspaceRef: WorkspaceRef): ChatSession? =
        chatSessionRepository.getRootSessionsByWorkspaceRefOnce(workspaceRef.backendInstanceId, workspaceRef.workspaceId).firstOrNull()

    suspend fun getMostRecentSessionOfWorkspace(workspaceRef: WorkspaceRef): ChatSession? =
        chatSessionRepository.getLatestRootSessionByWorkspaceRef(workspaceRef.backendInstanceId, workspaceRef.workspaceId)

    suspend fun getEmptySessionOfWorkspace(workspaceRef: WorkspaceRef): ChatSession? =
        chatSessionRepository.getEmptyRootSessionByWorkspaceRef(workspaceRef.backendInstanceId, workspaceRef.workspaceId)

    suspend fun recycleEmptySessions(workspaceRef: WorkspaceRef, keepId: String? = null): Int {
        var count = 0
        chatSessionRepository.getRootSessionsByWorkspaceRefOnce(workspaceRef.backendInstanceId, workspaceRef.workspaceId).forEach { session ->
            if (session.id != keepId && !messageRepository.hasMessages(session.id)) {
                deleteSession(session.id)
                count++
            }
        }
        return count
    }

    suspend fun getLegacySessionsByWorkspace(workspacePath: String): List<ChatSession> =
        chatSessionRepository.getLegacySessionsByWorkspaceOnce(workspacePath)

    suspend fun claimLegacySessions(sessionIds: List<String>, workspaceRef: WorkspaceRef): Int {
        if (sessionIds.isEmpty()) return 0
        return chatSessionRepository.claimLegacySessions(sessionIds, workspaceRef.backendInstanceId, workspaceRef.workspaceId)
    }

    fun deriveTitle(request: String): String {
        val clean = request.trim().replace(Regex("\\s+"), " ")
        return if (clean.length <= TITLE_MAX) clean.ifBlank { appContext.getString(R.string.chat_session_fallback_title) }
        else clean.take(TITLE_MAX) + "…"
    }

    /** 删除会话及其全部子代理会话（消息 + 会话记录一并删除）。返回被删除的会话 id 列表。 */
    suspend fun deleteSession(id: String): List<String> {
        val root = chatSessionRepository.getById(id)
        val deleted = mutableListOf(id)
        // 递归收集子会话（v1 仅一层，循环即可）
        val children = chatSessionRepository.getSubSessionsByParentOnce(id)
        children.forEach { child ->
            messageRepository.deleteBySession(child.id)
            chatSessionRepository.delete(child.id)
            deleted.add(child.id)
        }
        messageRepository.deleteBySession(id)
        chatSessionRepository.delete(id)
        root?.let(::notifySessionDeleted)
        children.forEach(::notifySessionDeleted)
        return deleted
    }

    private fun notifySessionDeleted(session: ChatSession, fallbackRef: WorkspaceRef? = null) {
        val ref = session.workspaceRef ?: fallbackRef ?: observationEvents.captureWorkspaceRef()
        val path = if (session.workspaceRef == null) session.workspacePath else null
        observationEvents.sessionDeleted(session.id, ref, path, null)
    }

    /** 删除某工作区下的全部会话（含子代理会话）及其消息，返回删除的会话数。 */
    suspend fun deleteSessionsByWorkspace(workspacePath: String): Int {
        val sessions = chatSessionRepository.getAllSessionsByWorkspaceOnce(workspacePath)
        if (sessions.isEmpty()) return 0
        val fallbackRef = observationEvents.captureWorkspaceRef()
        sessions.forEach { session -> messageRepository.deleteBySession(session.id) }
        chatSessionRepository.deleteByWorkspace(workspacePath)
        sessions.forEach { session -> notifySessionDeleted(session, fallbackRef) }
        return sessions.size
    }

    suspend fun getFirstSessionOfWorkspace(workspacePath: String): ChatSession? {
        return chatSessionRepository.getRootSessionsByWorkspaceOnce(workspacePath).firstOrNull()
    }

    /** 工作区里最近更新的根会话（忽略置顶），供启动时进入最近会话。 */
    suspend fun getMostRecentSessionOfWorkspace(workspacePath: String): ChatSession? {
        return chatSessionRepository.getLatestRootSessionByWorkspace(workspacePath)
    }

    /** 工作区下可复用的空会话（从未发送过消息的根会话，取最近更新的一个），供「新建会话」直接切过去。 */
    suspend fun getEmptySessionOfWorkspace(workspacePath: String): ChatSession? {
        return chatSessionRepository.getEmptyRootSessionByWorkspace(workspacePath)
    }

    /** 回收工作区下多余的空会话（从未发送过消息），保留 [keepId]；保证列表最多一个空会话。 */
    suspend fun recycleEmptySessions(workspacePath: String, keepId: String? = null): Int {
        var count = 0
        chatSessionRepository.getRootSessionsByWorkspaceOnce(workspacePath).forEach { session ->
            if (session.id != keepId && !messageRepository.hasMessages(session.id)) {
                deleteSession(session.id)
                count++
            }
        }
        return count
    }

    /**
     * 创建子代理会话，继承父会话的 provider/model/reasoningEffort/workspacePath。
     * @param title 子会话标题（由 task 描述派生）
     * @param parentId 父会话 id
     * @param subagentType 子代理类型 id（自定义 agent 名，或默认通用子代理标识）
     * @param providerId 覆盖 provider；null 表示继承父会话
     * @param model 覆盖模型；null 表示继承父会话
     * @param reasoningEffort 覆盖思考强度；null 表示继承父会话
     * @param mode 覆盖运行模式；null 表示继承父会话（只能往更严的方向收，不能放大，见 [resolveChildMode]）
     */
    fun newSubSession(
        title: String,
        parentId: String,
        parent: ChatSession,
        subagentType: String,
        providerId: String? = null,
        model: String? = null,
        reasoningEffort: ReasoningEffort? = null,
        mode: AgentMode? = null
    ): ChatSession {
        val now = System.currentTimeMillis()
        return ChatSession(
            id = UUID.randomUUID().toString(),
            title = title,
            workspacePath = parent.workspacePath,
            workspaceRef = parent.workspaceRef,
            createdAt = now,
            updatedAt = now,
            // 默认继承父会话 mode：权限引擎按会话 mode 判定写拦截，默认 BUILD 会让 PLAN
            // 模式下派出的子代理绕过只读限制，反过来 AUTO 模式的子代理又会弹授权窗打扰用户。
            mode = resolveChildMode(mode, parent.mode),
            providerId = providerId ?: parent.providerId,
            model = model ?: parent.model,
            reasoningEffort = reasoningEffort ?: parent.reasoningEffort,
            parentId = parentId,
            subagentType = subagentType
        )
    }

    /**
     * 子会话实际生效的模式：默认继承父会话；自定义子代理的定义可覆盖，但只能更严、不能更宽。
     *
     * 若允许放大，PLAN 下派一个 `mode: build` 的子代理就能直接改文件——这正是业界把
     * 「子代理不继承父权限」列为安全漏洞的原因。
     */
    internal fun resolveChildMode(requested: AgentMode?, parent: AgentMode): AgentMode =
        (requested ?: parent).limitedBy(parent)

    suspend fun upsertSession(session: ChatSession) {
        chatSessionRepository.upsert(session)
    }

    suspend fun updateTitle(sessionId: String, title: String) {
        chatSessionRepository.updateTitle(sessionId, title)
    }

    suspend fun updatePinned(sessionId: String, pinned: Boolean) {
        chatSessionRepository.updatePinned(sessionId, pinned)
    }

    suspend fun touch(sessionId: String, timestamp: Long) {
        chatSessionRepository.touch(sessionId, timestamp)
    }

    suspend fun getSessionById(id: String): ChatSession? {
        return chatSessionRepository.getById(id)
    }

    suspend fun getSessionById(id: String, workspaceRef: WorkspaceRef): ChatSession? {
        return chatSessionRepository.getByIdAndWorkspaceRef(id, workspaceRef.backendInstanceId, workspaceRef.workspaceId)
    }

    suspend fun updateMode(sessionId: String, mode: String): AgentMode? {
        val newMode = AgentMode.entries.firstOrNull { it.name == mode } ?: return null
        return chatSessionRepository.changeMode(sessionId, newMode)
    }

    suspend fun changeProviderModel(sessionId: String, providerId: String, model: String): ChatSession? =
        chatSessionRepository.changeProviderModel(sessionId, providerId, model)

    suspend fun updateProviderModel(sessionId: String, providerId: String?, model: String?) {
        chatSessionRepository.updateProviderModel(sessionId, providerId, model)
    }

    suspend fun updateReasoningEffort(sessionId: String, effort: String) {
        chatSessionRepository.updateReasoningEffort(sessionId, effort)
    }

    suspend fun updateFastMode(sessionId: String, enabled: Boolean) {
        chatSessionRepository.updateFastMode(sessionId, enabled)
    }

    suspend fun updateWorkflow(id: String, workflowId: String?, workflowState: String? = null) {
        chatSessionRepository.updateWorkflow(id, workflowId, workflowState)
    }

    suspend fun updateWorkflowState(id: String, workflowState: String?) {
        chatSessionRepository.updateWorkflowState(id, workflowState)
    }

    /**
     * 设定/覆盖会话 goal：重置轮次计数，并记录当前累计 token 作为消耗基线，状态置 ACTIVE。
     * [goal] 为 null/空白则清除目标。
     */
    suspend fun setGoal(sessionId: String, goal: String?, startInputTokens: Int, startOutputTokens: Int) {
        val trimmed = goal?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmed == null) {
            chatSessionRepository.updateGoal(sessionId, null, null, 0, 0)
        } else {
            chatSessionRepository.updateGoal(sessionId, trimmed, GoalStatus.ACTIVE, startInputTokens, startOutputTokens)
        }
    }

    suspend fun updateGoalStatus(sessionId: String, status: GoalStatus?) {
        chatSessionRepository.updateGoalStatus(sessionId, status)
    }

    suspend fun incrementGoalTurn(sessionId: String) {
        chatSessionRepository.incrementGoalTurn(sessionId)
    }

    suspend fun isSessionEmpty(sessionId: String): Boolean {
        return !messageRepository.hasMessages(sessionId)
    }

    fun getAllStandardSessionsFlow(): Flow<List<ChatSession>> =
        chatSessionRepository.getAllStandardSessionsFlow()

    fun getAllSessionsByWorkspaces(workspacePaths: List<String>): Flow<List<ChatSession>> {
        val paths = workspacePaths.filter { it.isNotBlank() }.distinct()
        if (paths.isEmpty()) return flowOf(emptyList())
        return chatSessionRepository.getAllSessionsByWorkspaces(paths)
    }

    /**
     * 将指定的根会话（连同其子代理会话）迁移到 [targetWorkspacePath]。
     * 仅处理当前存在、属于根会话（`parentId == null`）且不在目标工作区的会话；不修改 `updatedAt`。
     * 若迁入了空会话，按目标工作区最多保留一个空会话的规则回收多余空会话（优先保留 [preferredEmptyId] 或首个迁入空会话）。
     * 传 [targetWorkspaceRef] 时一并写入目标 workspace 身份，并允许迁移已绑定其他 ref 的会话；
     * 此时空会话回收覆盖目标 ref 与同路径 legacy 记录（调用方需保证该路径在当前后端无歧义）。
     * 目标是离线 legacy 路径（[targetWorkspaceRef] 为 null）时，默认只迁移原本就是 legacy 的会话；
     * Settings 显式选择离线 bucket 时传 [allowBoundSessionsToLegacyTarget] = true，会把源会话（含子会话）清空 ref 后落到纯 path 目标。
     * 返回实际迁移的根会话列表（迁移前快照）。
     */
    suspend fun moveSessionsToWorkspace(
        sessionIds: Collection<String>,
        targetWorkspacePath: String,
        preferredEmptyId: String? = null,
        targetWorkspaceRef: WorkspaceRef? = null,
        allowBoundSessionsToLegacyTarget: Boolean = false
    ): List<ChatSession> {
        if (sessionIds.isEmpty() || targetWorkspacePath.isBlank()) return emptyList()
        val movable = sessionIds.distinct().mapNotNull { id ->
            val session = chatSessionRepository.getById(id) ?: return@mapNotNull null
            if (session.parentId != null) return@mapNotNull null
            when {
                targetWorkspaceRef != null -> session.takeUnless {
                    it.workspaceRef == targetWorkspaceRef && it.workspacePath == targetWorkspacePath
                }
                allowBoundSessionsToLegacyTarget -> session.takeUnless {
                    it.workspacePath == targetWorkspacePath
                }
                else -> session.takeIf {
                    it.workspaceRef == null && it.workspacePath != targetWorkspacePath
                }
            }
        }
        if (movable.isEmpty()) return emptyList()
        val movableIds = movable.map { it.id }
        when {
            targetWorkspaceRef != null -> chatSessionRepository.moveSessionsToWorkspaceRef(
                movableIds,
                targetWorkspacePath,
                targetWorkspaceRef.backendInstanceId,
                targetWorkspaceRef.workspaceId
            )
            allowBoundSessionsToLegacyTarget -> chatSessionRepository.moveSessionsToLegacyWorkspace(
                movableIds,
                targetWorkspacePath
            )
            else -> chatSessionRepository.moveSessionsToWorkspace(movableIds, targetWorkspacePath)
        }
        val movedEmptyIds = movable.filter { !messageRepository.hasMessages(it.id) }.map { it.id }
        if (movedEmptyIds.isNotEmpty()) {
            val keepEmpty = preferredEmptyId?.takeIf { it in movedEmptyIds } ?: movedEmptyIds.first()
            if (targetWorkspaceRef != null) {
                recycleEmptySessions(targetWorkspaceRef, targetWorkspacePath, keepId = keepEmpty)
            } else {
                recycleEmptySessions(targetWorkspacePath, keepId = keepEmpty)
            }
        }
        return movable
    }

    /** 回收目标工作区（ref + 同路径 legacy）的多余空根会话，保留 [keepId]。 */
    private suspend fun recycleEmptySessions(
        workspaceRef: WorkspaceRef,
        workspacePath: String,
        keepId: String?
    ): Int {
        var count = 0
        chatSessionRepository.getEmptyRootSessionsByWorkspaceRefOrLegacy(
            workspaceRef.backendInstanceId,
            workspaceRef.workspaceId,
            workspacePath
        ).forEach { session ->
            if (session.id != keepId) {
                deleteSession(session.id)
                count++
            }
        }
        return count
    }
}
