package com.aicode.feature.agent.domain.session

import com.aicode.core.workspace.model.WorkspaceRef

/**
 * agent 向插件等观察者发布会话事件的端口：agent 只依赖该接口，具体实现由观察方提供并通过 DI 绑定。
 */
interface ChatObservationEvents {
    fun captureWorkspaceRef(): WorkspaceRef?

    fun sessionCreated(sessionId: String, source: String, workspaceRef: WorkspaceRef?)

    fun sessionSelected(previousSessionId: String?, sessionId: String)

    fun modelChanged(
        sessionId: String, previousProviderId: String?, previousModel: String?, providerId: String, model: String,
        workspaceRef: WorkspaceRef?
    )

    /** 使用者改动会话的思考强度，成功写入后触发；[effort] 为空字符串表示清除。 */
    fun reasoningEffortChanged(
        sessionId: String, previousEffort: String?, effort: String, workspaceRef: WorkspaceRef?
    )

    fun modeChanged(sessionId: String, previousMode: String, mode: String, source: String, workspaceRef: WorkspaceRef?)

    fun approvalChanged(sessionId: String?, requestId: String, kind: String, status: String, workspaceRef: WorkspaceRef?)

    fun messagesChanged(sessionId: String, workspaceRef: WorkspaceRef)
}
