package com.aicode.feature.agent.domain.session

import com.aicode.core.workspace.model.WorkspaceRef

/** 外部会话事件的来源身份；会话摘要已移除时宿主仍可据此把事件路由给所属插件。 */
data class ExternalSessionObservation(val pluginId: String, val sourceKey: String)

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

    /** 会话待执行请求队列发生变化；不携带消息正文。 */
    fun queueChanged(sessionId: String, workspaceRef: WorkspaceRef?)

    /** 本地会话删除成功后触发；级联删除的子会话逐个触发。[workspacePath] 仅在无 ref 的旧会话上用于校验归属。 */
    fun sessionDeleted(
        sessionId: String, workspaceRef: WorkspaceRef?, workspacePath: String?, external: ExternalSessionObservation?
    )

    /** 会话回滚到某条消息后触发；[option] 取 `code` / `conversation` / `both`。 */
    fun sessionRewound(
        sessionId: String, messageId: String, option: String, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    )

    /** 单条消息正文编辑成功后触发；外部会话额外携带编辑后的 [content]。 */
    fun messageEdited(
        sessionId: String, messageId: String, content: String?, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    )

    /** 消息删除成功后触发；[messageIds] 包含删除用户消息时连带删除的后续消息。 */
    fun messagesDeleted(
        sessionId: String, messageIds: List<String>, workspaceRef: WorkspaceRef?, external: ExternalSessionObservation?
    )
}
