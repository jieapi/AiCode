package com.aicode.feature.agent.domain.provider

import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.ReasoningCapability
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.provider.model.ProviderKey
import com.aicode.feature.agent.domain.provider.model.ProviderType
import kotlinx.coroutines.flow.Flow

/**
 * 一次内置对话生成请求的不可变身份，随 Retrofit `@Tag` 传到共享 OkHttpClient，
 * 供 `agent.http.before` 与 `agent.request.started` / `agent.request.finished` 关联。
 *
 * 只在工作流实际发起生成时创建，不写入 HTTP 头或进程级状态；同一逻辑请求的网络重试、
 * 更换 Key 复用同一个实例，因此 `requestId` 保持不变。标题、压缩、测试、图片等辅助请求
 * 没有可信的生成上下文，不创建该对象，hook payload 中对应字段为 null。
 */
data class AgentHttpRequestContext(
    val runId: String,
    val sessionId: String,
    val scope: String,
    val agentName: String?,
    val mode: String,
    val requestId: String
)

data class AIResponse(
    val content: String,
    val toolCalls: List<ToolCall> = emptyList(),
    /**
     * 模型停止的原因。Anthropic: "end_turn" / "tool_use" / "max_tokens" / "refusal" /
     * "model_context_window_exceeded" / "pause_turn"；OpenAI: "stop" / "tool_calls" / "length"；
     * Gemini（generateContent 的 finishReason，全大写）: "STOP" / "MAX_TOKENS" / "SAFETY" 等；
     * Gemini（Interactions 的 status，小写）: "completed" / "requires_action" / "failed" /
     * "budget_exceeded"（`incomplete` 已由 [interactionStopReason] 归一为 "length"）。
     * 当值命中 [TRUNCATION_STOP_REASONS] 时表示输出因 token 上限被截断，Agent 循环应自动续写。
     */
    val stopReason: String? = null,
    /**
     * 服务端给出的停止原因说明（Anthropic `stop_details.explanation`）。
     * 拒答时正文可能为空，只有这里有可展示的理由。取不到时为 null。
     */
    val stopDetail: String? = null,
    /** 本轮模型的完整思考过程（对应 OpenAI/DeepSeek 的 reasoning_content）。非空时需回传给 API，否则 DeepSeek 思考模式会报 400。 */
    val reasoning: String? = null,
    /** Anthropic extended thinking 的加密签名（thinking block 的 signature）。多轮/工具循环须随 thinking 原样回传，否则 400。其他 provider 为 null。 */
    val signature: String? = null,
    /**
     * 本轮 provider 原生“思考 / 签名”块的原样快照（JSON 文本），下一轮需原样、原序回传：
     * - Anthropic：thinking / redacted_thinking 内容块数组（redacted 的 `data` 不可重建，合并多块会被 400）。
     * - Gemini（generateContent）：model 轮的 `parts` 数组，因为 `thoughtSignature` 是挂在任意 part
     *   （常在 functionCall part 或最后一个 part）上的元数据，只有整块原样回传才能保住推理连续性。
     * - Gemini（Interactions）：模型产出的 `steps` 数组（thought / model_output / function_call）。
     *   官方要求无状态模式下把这些 step 原样回传，thought 上的 `signature` 与 function_call 都不可重建。
     * 其他 provider 为 null。
     */
    val thinkingBlocksJson: String? = null,
    /** 本轮输入 token 数（来自 API 返回的 usage）。取不到时为 0。 */
    val inputTokens: Int = 0,
    /** 本轮输出 token 数（来自 API 返回的 usage）。取不到时为 0。 */
    val outputTokens: Int = 0,
    /** 本轮输入中命中服务端缓存的部分（OpenAI cached_tokens / Anthropic cache_read_input_tokens / Gemini cachedContentTokenCount）。取不到时为 0。 */
    val cachedInputTokens: Int = 0,
    /** 本轮写入服务端缓存的 token 数（Anthropic cache_creation_input_tokens）。按高于普通输入的单价计费，取不到时为 0。 */
    val cacheCreationTokens: Int = 0,
    /**
     * 本轮模型直接输出的图片（Gemini Nano Banana 图像模型走 Interactions 时产出）。
     * 元素带 base64 数据；工作流负责落盘并构造 UI 附件。其他 provider / 模型恒为空。
     */
    val images: List<AgentImage> = emptyList(),
    val responseId: String? = null
) {
    val isTruncated: Boolean
        get() = stopReason in TRUNCATION_STOP_REASONS

    /** 本轮因服务端策略/上下文超限而中止：正文可能残缺或为空，Agent 循环不应把它当正常完成继续。 */
    val isAborted: Boolean
        get() = stopReason in ABORT_STOP_REASONS

    companion object {
        /**
         * 输出被 token 上限截断（Anthropic / OpenAI / Gemini 三家的写法）。
         * Gemini Interactions 的 `incomplete` 由 [interactionStopReason] 归一到 `length` 后命中，
         * 不直接收录 `incomplete`——Responses API 的同名状态还涵盖 content_filter 等非截断原因。
         */
        val TRUNCATION_STOP_REASONS = setOf("max_tokens", "length", "MAX_TOKENS")

        /**
         * 需要向用户解释而非静默完成的 stop_reason。
         * 前两个是 Anthropic；大写那组是 Gemini generateContent 的 finishReason（安全拦截 /
         * 禁止内容 / 黑名单 / 敏感信息）；最后两个是 Gemini Interactions 的 status。
         */
        val ABORT_STOP_REASONS = setOf(
            "refusal",
            "model_context_window_exceeded",
            "SAFETY",
            "PROHIBITED_CONTENT",
            "BLOCKLIST",
            "SPII",
            "failed",
            "budget_exceeded"
        )
    }
}

/**
 * 一次 Key 切换的结果：新 Key 条目与其在候选列表中的序号（1 起），供 adapter 改写凭据并通知 UI。
 * [newBaseUrl] 为该条目实际生效的地址（覆盖为空时即提供商主地址）。
 */
data class KeySwitchOutcome(
    val newEntry: ProviderKey,
    val newBaseUrl: String,
    val newIndex: Int,
    val total: Int
)

/**
 * 所有候选 Key 都失败时抛出。文案已包含原始失败原因，交由上层原样展示。
 */
class AllKeysFailedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 流式补全过程中向上游推送的分块。
 * [TextDelta] 为模型新吐出的一小段文字（增量，非累积）；
 * [Final] 在本轮结束时给出完整结果（聚合后的文字 + 工具调用），供 Agent 循环驱动后续工具执行。
 * [Retrying] 在网络重试时推送，供 UI 展示"正在重试"提示。
 * [KeySwitched] 在多 Key 自动切换时推送，供 UI 提示本次请求已改用的 Key。
 */
sealed class AIStreamChunk {
    data class RequestQueued(val requestsAhead: Int) : AIStreamChunk()
    object RequestStarted : AIStreamChunk()
    data class TextDelta(val text: String, val messageId: String? = null) : AIStreamChunk()
    /** 模型新吐出的一小段思考过程（增量，非累积）。仅用于 UI 实时展示，不进入上下文回放。 */
    data class ReasoningDelta(val text: String, val messageId: String? = null) : AIStreamChunk()
    /**
     * 模型刚开始产出一次工具调用、工具名已经确定（参数还在流式传输中）。
     *
     * 写整份文件、长命令这类工具的参数很长，这段流式可能持续好几秒；期间既没有正文也没有
     * 思考增量，UI 只能显示笼统的「正在思考」。上游在工具名一出现就推一条本事件，UI 就能把
     * 状态换成具体场景（「正在编辑文件」）。不参与任何执行判定，纯粹是 UI 提示。
     */
    data class ToolCallDeclared(val name: String) : AIStreamChunk()
    data class Final(val response: AIResponse) : AIStreamChunk()
    /** 网络请求正在重试。仅用于 UI 实时展示，不进入上下文回放。[error] 为触发重试的错误摘要，供 UI 展示具体原因。 */
    data class Retrying(val attempt: Int, val maxRetries: Int, val error: RetryErrorInfo) : AIStreamChunk()
    /** 当前 Key 不可用，已自动切到第 [newIndex]/[total] 个 Key 并重发本次请求。仅用于 UI 提示。 */
    data class KeySwitched(val newIndex: Int, val total: Int) : AIStreamChunk()
}

interface AIProvider {
    var apiKey: String
    var baseUrl: String
    var useFullUrl: Boolean

    /**
     * 切到该提供商的新版端点：OpenAI 走 Responses API（`v1/responses`），
     * Gemini 走 Interactions API（`v1beta/interactions`）。Anthropic 忽略。
     */
    var useResponseApi: Boolean

    var model: String

    /**
     * 当前 provider 配置 id（数据库主键），用于关联自定义模型元数据。
     * 调用前由工作流设置；为空时元数据解析回退纯自动（拉取/内置/默认）。
     */
    var providerId: String

    /** 提供商类型；由适配器构造时设置，供只有实例、没有配置的调用方推断类型。 */
    var providerType: ProviderType

    var requestConcurrencyLimiter: ProviderRequestConcurrencyLimiter?
    var maxConcurrentRequests: Int

    suspend fun <T> withRequestPermit(
        onQueued: suspend (Int) -> Unit = {},
        onAdmitted: suspend () -> Unit = {},
        block: suspend () -> T
    ): T {
        val limiter = requestConcurrencyLimiter ?: run {
            onAdmitted()
            return block()
        }
        return limiter.withPermit(providerId, maxConcurrentRequests, onQueued, onAdmitted, block)
    }

    /**
     * 当前会话 id，仅用于日志归档：调用前由工作流设置，[com.aicode.core.util.AILogger]
     * 据此把每次请求/响应写到对应会话的文件。为 null 时落到 `session-unknown.log`。
     */
    var logSessionId: String?

    /**
     * 自定义请求头（Header 名 -> 值，值可含 `{{SESSION_ID}}` / `{{API_KEY}}` 占位符）。
     * 由 [com.aicode.feature.agent.domain.provider.resolveCustomHeaders] 替换占位符后写出，
     * 完全覆盖该提供商请求的同名默认头。
     */
    var customHeaders: Map<String, String>

    /**
     * 当前使用的 Key 条目（值 + 覆盖地址 + 权重），由装配方设置、切换后由 [switchKeyOnFailure] 更新。
     * 轮换按条目身份而不是 Key 值识别：同一条 Key 配不同中转时，才能各自独立地粘住、失败切换与冷却。
     */
    var keyEntry: ProviderKey?

    /**
     * 多 Key 自动切换钩子，由工作流在装配 provider 时注入；为 null 表示不启用（如生图等旁路）。
     * 入参为本次失败异常、当前 Key 条目的身份（[ProviderKey.id]）、本次请求已试过的条目身份集合。
     * 返回非 null 表示已切到 [KeySwitchOutcome.newEntry]，adapter 应改写 [apiKey] 并重发；返回 null
     * 表示不是「Key 不可用」类失败或候选已用尽（用尽时实现方抛 [AllKeysFailedException]）。
     */
    var keySwitcher: (suspend (Throwable, String, Set<String>) -> KeySwitchOutcome?)?

    /**
     * 本次请求允许的最大输出 token 数，来自模型元数据的输出上限（models.dev `limit.output`）。
     * 调用前由工作流设置；为 null 时各 adapter 用自身默认值或不发该参数。
     */
    var maxOutputTokens: Int?

    /** 部分端点会在生成前校验输入与 max_tokens 之和：按本轮预测输入临时收紧输出上限；默认不处理。 */
    fun clampOutputTokensForInput(predictedInputTokens: Int, contextTokens: Int, fallbackOutputTokens: Int) = Unit

    /** 恢复 [clampOutputTokensForInput] 之前的输出上限；默认不处理。 */
    fun restoreOutputTokens() = Unit

    /**
     * 当前模型的思考控制能力，调用前由工作流按模型元数据注入（见 [com.aicode.feature.agent.domain.provider.toReasoningCapability]）。
     * 为 null 表示未知，此时 adapter 按协议经 [ReasoningResolver] 保守兜底，不会发可能被 400 的档位。
     */
    var reasoningCapability: ReasoningCapability?

    /**
     * 本次请求的采样温度，调用前由工作流按模型元数据设置（见 [fixedTemperature]）。
     * null 表示请求里不带该字段、用服务端默认——服务端把温度固定住的模型（kimi-k3、gpt-5 系等）
     * 带上任何值都会 400。
     */
    var temperature: Float?

    /**
     * 流式请求等待首个内容块的上限（毫秒），调用前由工作流按「偏好设置 → 网络」写入。
     * 默认 5 分钟；0 表示不限制，此时仅靠连接超时与手动取消兜底。
     */
    var firstByteTimeoutMs: Long

    /**
     * 流式响应中相邻两个数据块之间的最大等待（毫秒），0（默认）表示不限制。
     * 非 0 时超过该间隔未收到任何数据即关闭流，触发可重试的 IOException。
     */
    var streamIdleTimeoutMs: Long

    /**
     * 网络请求（含流式）的最大重试次数，不含首次请求；调用前由工作流按「偏好设置 → 网络」写入。
     * 默认 6；0 表示失败即抛出、不重试。
     */
    var maxNetworkRetries: Int

    /**
     * 网络重试的指数退避参数（毫秒）：首次重试的等待与单次等待上限，调用前由工作流按「偏好设置 → 网络」写入。
     * 默认首次 1 秒、逐次翻倍、单次最长 10 秒。
     */
    var retryBackoff: RetryBackoff

    /**
     * 单轮补全。[tools] 会以提供商的 function-calling 格式真正发给模型，
     * 模型若决定调用工具，结果会出现在返回的 [AIResponse.toolCalls] 中。
     * [reasoningEffort] 为思考强度（"low"/"medium"/"high"），仅 OpenAI 系生效；
     * Anthropic/Gemini 与不支持该参数的模型忽略。
     */
    suspend fun complete(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool> = emptyList(),
        reasoningEffort: String? = null,
        fastMode: Boolean = false
    ): AIResponse

    /**
     * 流式单轮补全：以 SSE 逐字接收模型回复。文字以 [AIStreamChunk.TextDelta] 增量推送，
     * 本轮结束时以 [AIStreamChunk.Final] 给出聚合后的完整 [AIResponse]（含工具调用）。
     * 工具调用的 function-calling 语义与 [complete] 一致。
     * [reasoningEffort] 同 [complete]。
     *
     * [httpContext] 由工作流在发起对话生成时传入，adapter 以 Retrofit `@Tag` 附加到
     * 实际 HTTP 请求；辅助调用为 null，生命周期与复用规则见 [AgentHttpRequestContext]。
     */
    fun completeStream(
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool> = emptyList(),
        reasoningEffort: String? = null,
        fastMode: Boolean = false,
        httpContext: AgentHttpRequestContext? = null
    ): Flow<AIStreamChunk>

    suspend fun close() = Unit
}

private val VERSION_SEGMENT_REGEX = Regex("""^v\d+.*$""", RegexOption.IGNORE_CASE)

/**
 * 把提供商自定义请求头中的占位符替换为运行时值后返回最终待写出的 Header 表。
 * 目前支持 `{{SESSION_ID}}`（当前会话 id，无会话时替换为空串）与 `{{API_KEY}}`（本次实际取用的 Key）。
 * 空 Header 名在保存侧已被清洗，这里再防御性跳过一次。
 */
fun resolveCustomHeaders(
    customHeaders: Map<String, String>,
    sessionId: String?,
    apiKey: String
): Map<String, String> = customHeaders
    .filterKeys { it.isNotBlank() }
    .mapValues { (_, raw) ->
        raw.replace("{{SESSION_ID}}", sessionId ?: "")
            .replace("{{API_KEY}}", apiKey)
    }

/** 官方给出推荐采样温度、填别的值会明显掉效果的 Gemini 世代；其余 Gemini 不发温度。 */
private val GEMINI_MODELS_WITH_SAMPLING_DEFAULTS = listOf(
    Regex("""gemini-2[.-]5([.-]|$)"""),
    Regex("""gemini-3-(flash|pro)([.-]|$)"""),
    Regex("""gemini-3[.-]1([.-]|$)"""),
    Regex("""gemini-3[.-]5-flash(?!-lite)([.-]|$)""")
)

/**
 * 部分模型的采样温度被服务端钉死在某个值上（或官方明确要求用该值），这里按模型 id 给出它。
 * 表外模型返回 null，即请求不带 temperature、用服务端默认值。
 * 仅在模型元数据允许自定义温度时才取用本表：元数据说不允许的（kimi-k3、gpt-5 系等）一律不发。
 */
fun fixedTemperature(modelId: String): Float? {
    val id = modelId.lowercase()
    return when {
        id.contains("glm-4.6") || id.contains("glm-4.7") -> 1.0f
        id.contains("minimax-m2") -> 1.0f
        id.contains("gemini") ->
            if (GEMINI_MODELS_WITH_SAMPLING_DEFAULTS.any { it.containsMatchIn(id) }) 1.0f else null
        // Kimi K2 的思考型（k2-thinking / k2.5 / k2.6 …）固定 1.0，非思考的 K2 固定 0.6。
        id.contains("kimi-k2") ->
            if (listOf("thinking", "k2.", "k2p", "k2-5").any { id.contains(it) }) 1.0f else 0.6f
        else -> null
    }
}

/**
 * Builds an absolute request URL from a user-configured base URL and an API path
 * such as "v1/chat/completions". Tolerates trailing slashes and a base URL that
 * already ends with a version segment (e.g. "https://host/v1", "https://host/api/v3", "https://host/v1beta")
 * so it isn't duplicated or conflicted with "v1/".
 *
 * 边界说明（规则 2 的「base 版本优先」假设）：当 base 末尾是版本段、且待拼路径也以版本段开头时，
 * 直接丢弃路径的版本段、以 base 的版本为准。这对项目支持的全部 base 形态都是正确的——
 * 唯一 base 末尾带版本段的内置源是智谱（`https://open.bigmodel.cn/api/paas/v4`，其真实端点是
 * `.../v4/chat/completions`），此时把 OpenAI 默认路径的 `v1` 换成 base 的 `v4` 恰是所需。
 * 其余内置源（OpenAI/Anthropic/Gemini/DeepSeek 等）base 均不含版本段，走末尾拼接分支。
 * 若未来出现「base 与 path 版本段不同、且应以 path 版本为准」的源，需在此改写成
 * 相等才去重、不等则直接拼接，而不是无条件丢弃 path 版本段。
 */
/**
 * 上报一次 Key 失败并切到下一个可用 Key。返回 null 表示 [keySwitcher] 未注入、判定为非 Key 故障、
 * 或没有可切换的候选；切换成功时改写 [AIProvider.apiKey]、[AIProvider.baseUrl] 与 [AIProvider.keyEntry]，
 * 并把新条目身份并入 [triedKeys]。
 */
suspend fun AIProvider.switchKeyOnFailure(error: Throwable, triedKeys: MutableSet<String>): KeySwitchOutcome? {
    val switcher = keySwitcher ?: return null
    val outcome = switcher(error, currentKeyId(), triedKeys) ?: return null
    apiKey = outcome.newEntry.value
    baseUrl = outcome.newBaseUrl
    keyEntry = outcome.newEntry
    triedKeys += outcome.newEntry.id
    return outcome
}

/** 当前 Key 条目的轮换身份；装配方未设置条目（如直接构造 adapter）时退回 Key 值本身。 */
fun AIProvider.currentKeyId(): String = keyEntry?.id ?: apiKey

fun joinUrl(baseUrl: String, path: String): String {
    val base = baseUrl.trim().trimEnd('/')
    val cleanPath = path.trimStart('/')
    
    val lastSegment = base.substringAfterLast('/', "")
    
    // 1. 如果 base 末尾与 path 开头是完全相同的 segment（如 /v1 与 v1/chat），去重
    if (lastSegment.isNotEmpty() && cleanPath.startsWith("$lastSegment/", ignoreCase = true)) {
        return "$base/${cleanPath.substring(lastSegment.length + 1)}"
    }
    
    // 2. 如果 base 末尾已经是版本号（如 /v3, /v2, /v1beta 等），且待拼路径也以版本段开头（如 v1/chat, v1/models）
    if (lastSegment.matches(VERSION_SEGMENT_REGEX)) {
        val pathFirstSegment = cleanPath.substringBefore('/')
        if (pathFirstSegment.matches(VERSION_SEGMENT_REGEX)) {
            val remainingPath = cleanPath.substringAfter('/', "")
            return if (remainingPath.isNotEmpty()) "$base/$remainingPath" else base
        }
    }
    
    return "$base/$cleanPath"
}
