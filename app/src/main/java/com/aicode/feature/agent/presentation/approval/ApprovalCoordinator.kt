package com.aicode.feature.agent.presentation.approval

import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.session.external.ExternalSessionPort
import com.aicode.feature.agent.domain.session.external.PendingExternalQuestion
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalRequest
import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * 审批协调器：工具授权、向用户提问、退出计划审批与外部会话提问的待处理状态及解决入口，
 * 并把待审批会话解析成标题供弹窗标注归属（多会话并行时避免批错会话）。
 */
class ApprovalCoordinator @Inject constructor(
    private val toolPermissionManager: ToolPermissionManager,
    private val askUserQuestionManager: AskUserQuestionManager,
    private val planApprovalManager: PlanApprovalManager,
    private val externalSessionPort: ExternalSessionPort
) {
    val pendingToolPermission: StateFlow<PendingToolPermission?> = toolPermissionManager.pendingRequest

    /** 正在等待用户授权的会话 id 集合，供侧边栏会话行点亮橙色指示灯。 */
    val awaitingPermissionSessionIds: StateFlow<Set<String>> = toolPermissionManager.awaitingSessionIds

    val pendingUserQuestion: StateFlow<PendingUserQuestion?> = askUserQuestionManager.pendingQuestion

    val pendingPlanApproval: StateFlow<PlanApprovalRequest?> = planApprovalManager.pendingApproval

    /** 插件外部会话中等待用户回答的结构化问题；页面按当前外部会话 id 过滤展示。 */
    val externalPendingQuestions: StateFlow<List<PendingExternalQuestion>> =
        externalSessionPort.pendingQuestions

    /** 当前正阻塞等待用户审批的会话 id 集合（工具授权 / 提问 / 退出计划审批）。 */
    fun approvalSessionIds(): Flow<Set<String>> = combine(
        awaitingPermissionSessionIds,
        askUserQuestionManager.pendingQuestion,
        planApprovalManager.pendingApproval
    ) { awaiting, question, plan ->
        buildSet {
            addAll(awaiting)
            question?.sessionId?.takeIf { it.isNotBlank() }?.let { add(it) }
            plan?.sessionId?.takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }

    /** 当前展示的授权弹窗所属会话标题；会话不存在时回退空串。 */
    fun permissionSessionTitle(
        sessions: StateFlow<List<ChatSession>>,
        subSessionsByParent: StateFlow<Map<String, List<ChatSession>>>
    ): Flow<String> = sessionTitle(
        requestSessionId = toolPermissionManager.pendingRequest.map { it?.sessionId.orEmpty() }.distinctUntilChanged(),
        sessions = sessions,
        subSessionsByParent = subSessionsByParent
    )

    /** 当前展示的计划审批面板所属会话标题。 */
    fun planApprovalSessionTitle(
        sessions: StateFlow<List<ChatSession>>,
        subSessionsByParent: StateFlow<Map<String, List<ChatSession>>>
    ): Flow<String> = sessionTitle(
        requestSessionId = planApprovalManager.pendingApproval.map { it?.sessionId.orEmpty() }.distinctUntilChanged(),
        sessions = sessions,
        subSessionsByParent = subSessionsByParent
    )

    private fun sessionTitle(
        requestSessionId: Flow<String>,
        sessions: StateFlow<List<ChatSession>>,
        subSessionsByParent: StateFlow<Map<String, List<ChatSession>>>
    ): Flow<String> = combine(requestSessionId, sessions, subSessionsByParent) { sid, roots, subs ->
        if (sid.isBlank()) return@combine ""
        val title = roots.firstOrNull { it.id == sid }?.title
            ?: subs.values.asSequence().flatten().firstOrNull { it.id == sid }?.title
        title.orEmpty()
    }

    fun resolveToolPermission(id: String, choice: PermissionChoice) {
        toolPermissionManager.resolve(id, choice)
    }

    fun resolveUserQuestion(id: String, answer: UserQuestionAnswer) {
        askUserQuestionManager.resolve(id, answer)
    }

    /**
     * 用户批准计划，唤醒 workflow 继续在 BUILD 模式执行。
     * 绑定请求 id：多会话下面板展示的可能是较早挂起的请求，隐式取队列头会批错对象；
     * 过期 id（已被通知路径解决）在 Manager 侧是 no-op。
     */
    fun approvePlan(id: String) {
        planApprovalManager.resolve(id, PlanApprovalChoice.APPROVE)
    }

    /** 用户选择继续反馈，唤醒 workflow 回滚到 PLAN 模式。绑定请求 id，理由同 [approvePlan]。 */
    fun refinePlan(id: String) {
        planApprovalManager.resolve(id, PlanApprovalChoice.REFINE)
    }

    /** 回答外部会话的提问；没有选中的外部会话时无法归属，返回 false。 */
    fun resolveExternalQuestion(id: String, answer: UserQuestionAnswer, selectedSessionId: String?): Boolean {
        val sessionId = selectedSessionId ?: return false
        return externalSessionPort.resolveQuestion(id, sessionId, answer)
    }
}
