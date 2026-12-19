package com.aicode.feature.agent.domain.hook

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * hook 把一次工具调用委托给自己执行的凭据，对 agent 不透明：agent 只读 [pluginId]
 * 以跳过该插件自己的代审核，执行时把实例原样交回 [AgentHookDispatcher.executeDelegatedTool]，
 * 具体载荷由派发实现方携带与还原。
 */
interface ToolDelegation {
    val pluginId: String
}

/** `agent.tool.before` 返回的受限变更；[arguments] 为 null 表示不改参数。 */
data class ToolBeforeHookResult(
    val denied: Boolean = false,
    val denyReason: String? = null,
    val arguments: JsonObject? = null,
    val delegate: ToolDelegateDescriptor? = null,
    val delegation: ToolDelegation? = null
)

data class ToolDelegateDescriptor(val handler: String)

/** `agent.tool.after` 返回的受限变更；[data] 为 null 表示不改结果。 */
data class ToolAfterHookResult(val data: JsonElement? = null)

enum class PermissionReviewDecision { ALLOW, DENY, PASS }

/** `agent.permission.review` 的三态决定；[reason] 只用于展示与日志。 */
data class PermissionReviewHookResult(
    val decision: PermissionReviewDecision,
    val reason: String? = null
)
