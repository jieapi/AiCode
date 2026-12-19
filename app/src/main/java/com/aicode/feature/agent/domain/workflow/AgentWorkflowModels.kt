package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.presentation.AgentAttachment

/** 不可变状态树 */
data class AgentSessionState(
    val messages: List<AgentMessage> = emptyList(),
    val iterations: Int = 0,
    val isFinished: Boolean = false,
    val error: String? = null,
    /** 错误类型码（如服务端 stop_reason），供 UI 换成本地化文案；null 表示直接展示 [error]。 */
    val errorCode: String? = null,
    /** 本批模型返回的 toolCalls（原始顺序，用于最后按序组装 tool 响应） */
    val batchToolCalls: List<ToolCall> = emptyList(),
    /** 待请求权限的 toolCall（逐个弹窗收集） */
    val pendingPermissionCalls: List<ToolCall> = emptyList(),
    /** 已批准、待并行执行的 toolCall */
    val approvedToolCalls: List<ToolCall> = emptyList(),
    /** 被策略/系统拒绝（非用户拒绝）的 tool 结果，key = toolCall.id */
    val rejectedToolResults: Map<String, ToolBatchResult> = emptyMap()
)

/** 改变状态的动作 (Action) */
sealed interface AgentAction {
    data class InitRequest(val initialMessages: List<AgentMessage>) : AgentAction
    data class LlmResponse(val response: AIResponse, val messageId: String) : AgentAction
    data class LlmError(val error: String, val reasonCode: String? = null) : AgentAction
    data class PermissionEvaluated(
        val toolCall: ToolCall,
        val approved: Boolean,
        val argsPreview: String,
        val denyReason: String = "用户拒绝执行该工具",
        val errorCode: String = "USER_REJECTED"
    ) : AgentAction
    data class ToolBatchFinished(
        val results: List<ToolBatchResult>
    ) : AgentAction
}

internal data class PermissionCheckResult(
    val approved: Boolean,
    val denyReason: String = "用户拒绝执行该工具",
    val errorCode: String = "USER_REJECTED"
)

internal data class ToolRunResult(
    val raw: String,
    val isError: Boolean,
    /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
    val attachments: List<AgentAttachment> = emptyList(),
    val images: List<AgentImage> = emptyList()
)

data class LlmCallResult(
    val state: AgentSessionState,
    val baselineEstimate: Int,
    val baselineUsage: Int,
    val compactionAttemptFailed: Boolean,
    val overflowRecoveryAttempted: Boolean,
    val toolCalls: Int,
    val nextAction: AgentAction
)

/** 批量工具执行结果：携带 toolCall 元信息，供最后按原始顺序组装 ToolResultMessage。 */
data class ToolBatchResult(
    val id: String,
    val toolName: String,
    val result: String,
    val isError: Boolean,
    /** 仅 sendFile 等展示型工具：随结果附带的文件卡片元数据，供 UI 渲染，不回放进模型上下文。 */
    val attachments: List<AgentAttachment> = emptyList(),
    val images: List<AgentImage> = emptyList()
)

/**
 * 一次运行在 hook 端口上的身份：会话、运行 id、作用域（main / subagent）与子代理名，
 * 贯穿运行级、请求级、压缩与工具级 hook 派发；没有可信会话时 [sessionId] 为 null。
 */
data class RunHookContext(
    val sessionId: String?,
    val runId: String,
    val scope: String,
    val agentName: String?
)

/** 需要在外部环境中执行的副作用 (SideEffect) */
sealed interface AgentSideEffect {
    object CallLlm : AgentSideEffect
    data class PersistUser(val message: AgentMessage.UserMessage) : AgentSideEffect
    data class RequestPermission(val toolCall: ToolCall) : AgentSideEffect
    /** 批量并行执行已批准的工具；传入空列表表示本批无工具可执行，直接进入收尾。 */
    data class ExecuteToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
    /** 整批取消（用户拒绝批次中某个调用）：补发已启动工具的完成事件，清理 UI「执行中」状态。 */
    data class CancelToolBatch(val toolCalls: List<ToolCall>) : AgentSideEffect
}
