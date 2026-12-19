package com.aicode.feature.agent.domain.hook

import com.aicode.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * agent 工作流派发运行事件与可写 hook 的端口：只声明工作流实际调用的入口，
 * 具体的插件筛选、超时与熔断由实现方提供并通过 DI 绑定。
 */
interface AgentHookDispatcher {

    fun dispatchRunStarted(
        sessionId: String,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?
    )

    /** [status] 取 `success` / `error` / `cancelled`；[toolCalls] 是本次运行的工具调用次数。 */
    fun dispatchRunFinished(
        sessionId: String,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        toolCalls: Int,
        errorCode: String?
    )

    /** 一次模型请求即将发出。 */
    fun dispatchRequestStarted(
        sessionId: String?,
        runId: String,
        requestId: String,
        mode: String,
        scope: String,
        agentName: String?,
        messageCount: Int,
        toolCount: Int,
        estimatedInputTokens: Int
    )

    /** 一次模型响应结束（成功、失败或取消）。 */
    fun dispatchRequestFinished(
        sessionId: String?,
        runId: String,
        requestId: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        inputTokens: Int,
        outputTokens: Int,
        toolCalls: Int,
        durationMs: Int,
        stopReason: String?,
        errorCode: String?
    )

    /** 一次工具调用真正开始执行。 */
    fun dispatchToolStarted(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?
    )

    /** 一次工具调用结束；[status] 取 `success` / `error`。 */
    fun dispatchToolFinished(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        status: String,
        durationMs: Int
    )

    /** 上下文压缩实际发生。 */
    fun dispatchCompaction(
        sessionId: String?,
        runId: String,
        mode: String,
        scope: String,
        agentName: String?,
        estimatedInputTokens: Int
    )

    /**
     * 工具执行前的可写 hook：可拒绝调用、改写参数或把执行委托给 hook 提供方。
     * 改写后的参数由调用方重新走完整权限判断；没有任何 hook 改动时 [ToolBeforeHookResult.arguments] 原样返回。
     */
    suspend fun beforeToolCall(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        arguments: JsonObject
    ): ToolBeforeHookResult

    /** 执行 [beforeToolCall] 委托的工具调用；进度经 [onProgress] 分段回传。 */
    suspend fun executeDelegatedTool(
        delegation: ToolDelegation,
        runId: String,
        callId: String,
        toolName: String,
        arguments: JsonObject,
        onProgress: suspend (String) -> Unit
    ): ToolResult

    /**
     * 工具成功结束后的可写 hook：只允许改写结果的 `data`，[ToolAfterHookResult.data] 为 null 表示保持原值。
     * [data] 按需求值，避免没有 hook 时白白解析结果。
     */
    suspend fun afterToolCall(
        sessionId: String?,
        runId: String,
        callId: String,
        toolName: String,
        mode: String,
        scope: String,
        agentName: String?,
        data: () -> JsonElement?
    ): ToolAfterHookResult

    /**
     * 宿主判定为 ASK 后、弹出用户确认前的代审核。[excludedPluginId] 是不得参与审核的插件
     * （例如把该调用委托出去的插件自己），全部 hook 不处理时回到用户确认。
     */
    suspend fun reviewPermission(
        runId: String,
        sessionId: String?,
        mode: String,
        scope: String,
        agentName: String?,
        callId: String,
        toolName: String,
        arguments: JsonObject,
        excludedPluginId: String? = null
    ): PermissionReviewHookResult
}
