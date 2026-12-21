package com.aicode.feature.agent.domain.hook

import com.aicode.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * agent 工作流派发运行事件与可写 hook 的端口：只声明工作流实际调用的入口，
 * 具体的插件筛选、超时与熔断由实现方提供并通过 DI 绑定。
 *
 * 只读事件统一经 [dispatch] 送出，payload 由 [AgentObserveEvent] 序列化生成；
 * 没有会话上下文（sessionId 为 null）时调用方不应派发。
 */
interface AgentHookDispatcher {

    /** 派发一次只读运行事件；实现方负责按事件名路由到声明了对应 hook 的插件。 */
    fun dispatch(event: AgentObserveEvent)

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
