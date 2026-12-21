package com.aicode.feature.agent.domain.hook

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * agent 工作流派发给插件的只读事件；payload 由 kotlinx.serialization 生成，字段名即协议。
 *
 * 事件名由 [AgentHookDispatcher] 的实现方映射到宿主的事件规格；本文件不依赖 plugin 侧类型。
 * 所有字段扁平输出，可空字段显式输出 `null`，与历史 payload 保持一致。
 */
@Serializable
sealed interface AgentObserveEvent {

    /** 带 run / session 公共字段的事件；子类各自重复声明以保持 payload 扁平。 */
    @Serializable
    sealed class RunEvent : AgentObserveEvent {
        abstract val runId: String
        abstract val sessionId: String
        abstract val mode: String
        abstract val scope: String
        abstract val agentName: String?
    }

    @Serializable
    @SerialName("agent.run.started")
    data class RunStarted(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val status: String = "started",
        val toolCalls: Int = 0,
        val errorCode: String? = null
    ) : RunEvent()

    /** [status] 取 `success` / `error` / `cancelled`；[toolCalls] 是本次运行的工具调用次数。 */
    @Serializable
    @SerialName("agent.run.finished")
    data class RunFinished(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val status: String,
        val toolCalls: Int,
        val errorCode: String?
    ) : RunEvent()

    /** 一次模型请求即将发出。 */
    @Serializable
    @SerialName("agent.request.started")
    data class RequestStarted(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val requestId: String,
        val messageCount: Int,
        val toolCount: Int,
        val estimatedInputTokens: Int
    ) : RunEvent()

    /** 一次模型响应结束（成功、失败或取消）。 */
    @Serializable
    @SerialName("agent.request.finished")
    data class RequestFinished(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val requestId: String,
        val status: String,
        val inputTokens: Int,
        val outputTokens: Int,
        val toolCalls: Int,
        val durationMs: Int,
        val stopReason: String?,
        val errorCode: String?
    ) : RunEvent()

    /** 一次工具调用真正开始执行。 */
    @Serializable
    @SerialName("agent.tool.started")
    data class ToolStarted(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val callId: String,
        val toolName: String
    ) : RunEvent()

    /** 一次工具调用结束；[status] 取 `success` / `error`。 */
    @Serializable
    @SerialName("agent.tool.finished")
    data class ToolFinished(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val callId: String,
        val toolName: String,
        val status: String,
        val durationMs: Int
    ) : RunEvent()

    /** 上下文压缩实际发生。 */
    @Serializable
    @SerialName("agent.compaction")
    data class Compaction(
        override val runId: String,
        override val sessionId: String,
        override val mode: String,
        override val scope: String,
        override val agentName: String?,
        val compacted: Boolean = true,
        val estimatedInputTokens: Int
    ) : RunEvent()
}
