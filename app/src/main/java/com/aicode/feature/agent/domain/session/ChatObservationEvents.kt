package com.aicode.feature.agent.domain.session

import com.aicode.feature.workspace.domain.model.WorkspaceRef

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

    fun modeChanged(sessionId: String, previousMode: String, mode: String, source: String, workspaceRef: WorkspaceRef?)

    fun approvalChanged(sessionId: String?, requestId: String, kind: String, status: String, workspaceRef: WorkspaceRef?)

    fun messagesChanged(sessionId: String, workspaceRef: WorkspaceRef)
}
