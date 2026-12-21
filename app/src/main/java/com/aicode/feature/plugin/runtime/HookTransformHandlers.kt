package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.matches
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID

private const val TRANSFORM_TAG = "PluginHook"

/** 变换链某一步的决定：[Continue] 带着更新后的状态进入下一个 hook，[Stop] 带着最终结果提前结束整条链。 */
internal sealed class ChainDecision<out S, out R> {
    data class Continue<S>(val state: S) : ChainDecision<S, Nothing>()
    data class Stop<R>(val result: R) : ChainDecision<Nothing, R>()
}

/**
 * 可写 hook 的通用链式骨架：按插件安装顺序逐个等待 hook，把返回值交给 [apply] 决定继续还是结束；
 * 总预算 [totalTimeoutMs] 由整条链共享，单个 hook 最多等 [invoke] 收到的剩余预算。
 *
 * 没有声明该事件的 hook，或 [initialState] 求值为 null 时返回 null，由调用方按「未改动」构造结果；
 * [initialState] 只在确认有 hook 之后才求值，避免没有 hook 时白白解析工具结果。
 */
internal suspend fun <S, R> runTransformChain(
    engine: HookDispatchEngine,
    spec: HookEventSpec,
    totalTimeoutMs: Long,
    budgetExhausted: (PluginHook) -> String,
    initialState: () -> S?,
    buildPayload: (S) -> JsonObject,
    invoke: suspend (version: String, hook: PluginHook, payload: JsonObject, timeoutMs: Long) -> JsonElement?,
    skip: (PluginHook) -> Boolean = { false },
    apply: (version: String, hook: PluginHook, result: JsonElement, state: S) -> ChainDecision<S, R>
): ChainDecision<S, R>? {
    val targets = engine.hooksFor(spec)
    if (targets.isEmpty()) return null
    var state: S = initialState() ?: return null
    val deadline = System.currentTimeMillis() + totalTimeoutMs
    for ((version, hook) in targets) {
        val remaining = deadline - System.currentTimeMillis()
        if (remaining <= 0L) {
            FileLogger.w(TRANSFORM_TAG, budgetExhausted(hook))
            break
        }
        if (!engine.isActiveHook(hook, spec) || skip(hook)) continue
        val result = invoke(version, hook, buildPayload(state), remaining) ?: continue
        when (val decision = apply(version, hook, result, state)) {
            is ChainDecision.Continue -> state = decision.state
            is ChainDecision.Stop -> return decision
        }
    }
    return ChainDecision.Continue(state)
}

/**
 * 带变换与审核语义的可写 hook 处理器：工具前后置、HTTP 前置、权限代审核与聊天显示转化。
 * 目标筛选、并发额度、超时与熔断由 [HookDispatchEngine] 负责，逐 hook 的链式流程见 [runTransformChain]。
 */
internal class HookTransformHandlers(
    private val engine: HookDispatchEngine,
    private val pluginManager: PluginManager,
    private val runtime: HookRuntimeInvoker,
    private val appForegroundMonitor: AppForegroundMonitor,
    private val chatDisplayPermissions: PluginChatDisplayPermissionRepository
) {
    // 聊天显示调用串行，避免可见多条消息同时打满插件进程；单条消息内的多个插件并行执行。
    private val chatDisplayMutex = Mutex()

    /** 一次聊天显示转化调用锁定的授权与实际安装实例。 */
    private data class ChatDisplayTarget(
        val pluginId: String,
        val pluginVersion: String,
        val hook: PluginHook,
        val grant: PluginChatDisplayGrant
    )

    /** `agent.tool.before` 的链状态：当前参数与首个胜出的委托。 */
    private data class BeforeState(val arguments: JsonObject, val delegation: ToolDelegation?)

    /** `agent.tool.after` 的链状态：当前 data 与是否被改写；data 按需求值，没有 hook 时不解析。 */
    private data class AfterState(val current: JsonElement, val changed: Boolean = false)

    /** `agent.http.before` 的链状态：当前 URL / headers / body 与各自是否被改写。 */
    private data class HttpState(
        val url: String,
        val headers: Map<String, String>,
        val body: String,
        val urlChanged: Boolean = false,
        val headersChanged: Boolean = false,
        val bodyChanged: Boolean = false
    )

    /** `chat.message.display` 的多插件授权转化调用，语义见 [PluginHookDispatcher.transformChatMessageDisplay]。 */
    suspend fun transformChatMessageDisplay(
        sessionId: String,
        messageId: String,
        text: String
    ): String? = withTimeoutOrNull(CHAT_DISPLAY_TOTAL_TIMEOUT_MS) {
        if (sessionId.isBlank() || messageId.isBlank() || text.isBlank()) return@withTimeoutOrNull null
        if (text.length > PluginHookTransform.MAX_CHAT_DISPLAY_CHARS) return@withTimeoutOrNull null
        chatDisplayMutex.withLock {
            val targets = chatDisplayTargets()
            if (targets.isEmpty()) return@withLock null
            val owners = PluginHookTransform.chatDisplayTokenOwners(text)
            if (owners.isEmpty()) return@withLock null
            val callTargets = targets.filter { it.pluginId in owners }
            if (callTargets.isEmpty()) return@withLock null

            val deadline = System.currentTimeMillis() + CHAT_DISPLAY_TOTAL_TIMEOUT_MS
            val outputs = coroutineScope {
                callTargets.map { target ->
                    async {
                        val remaining = deadline - System.currentTimeMillis()
                        if (remaining <= 0L) return@async null
                        val timeoutMs = minOf(CHAT_DISPLAY_HOOK_TIMEOUT_MS, remaining)
                        try {
                            // 每个插件单独限时：一个 handler 挂起不能拖到总预算，吞掉其他插件的成功结果。
                            withTimeoutOrNull(timeoutMs) {
                                val result = engine.performHookCall(
                                    hook = target.hook,
                                    version = target.pluginVersion,
                                    payload = buildJsonObject {
                                        put("sessionId", sessionId)
                                        put("messageId", messageId)
                                        put("text", text)
                                    },
                                    timeoutMs = timeoutMs
                                ) ?: return@withTimeoutOrNull null
                                PluginHookTransform.parseChatDisplay(result)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }.awaitAll()
            }

            val currentTargets = chatDisplayTargets()
            if (currentTargets.isEmpty()) return@withLock null
            val currentById = currentTargets.associateBy { it.pluginId }
            val validOutputs = ArrayList<Pair<ChatDisplayTarget, List<ChatDisplayReplacement>>>(callTargets.size)
            for (index in callTargets.indices) {
                val target = callTargets[index]
                val output = outputs[index] ?: continue
                val current = currentById[target.pluginId] ?: continue
                if (current.grant != target.grant) continue
                if (current.pluginVersion != target.pluginVersion || current.hook != target.hook) continue
                validOutputs += target to output
            }
            if (validOutputs.isEmpty()) return@withLock null

            val replacements = HashMap<String, String>()
            val conflicted = HashSet<String>()
            for ((target, output) in validOutputs) {
                for (replacement in output) {
                    val token = replacement.token
                    if (PluginHookTransform.chatDisplayTokenOwner(token) != target.pluginId) continue
                    if (!text.contains(token)) continue
                    if (token in conflicted) continue
                    val existing = replacements[token]
                    if (existing == null) {
                        replacements[token] = replacement.text
                    } else if (existing != replacement.text) {
                        replacements.remove(token)
                        conflicted += token
                    }
                }
            }
            PluginHookTransform.applyChatDisplayReplacements(text, replacements)
        }
    }

    /** 当前授权、启用、声明了 transform hook 且安装实例仍匹配的显示转化目标。 */
    private suspend fun chatDisplayTargets(): List<ChatDisplayTarget> = withContext(Dispatchers.IO) {
        try {
            val grants = chatDisplayPermissions.current()
            if (grants.isEmpty()) return@withContext emptyList()
            pluginManager.ensureLoaded()
            val plugins = pluginManager.plugins.value.associateBy { it.id }
            grants.entries.mapNotNull { (grantPluginId, grant) ->
                if (grantPluginId != grant.pluginId) return@mapNotNull null
                val plugin = plugins[grantPluginId] ?: return@mapNotNull null
                if (!plugin.isActive || !grant.matches(plugin)) return@mapNotNull null
                val hook = plugin.content.hooks.firstOrNull {
                    it.event == HookEventSpec.CHAT_MESSAGE_DISPLAY.event && it.mode == PluginHookModes.TRANSFORM
                } ?: return@mapNotNull null
                ChatDisplayTarget(plugin.id, plugin.record.version, hook, grant)
            }.sortedBy { it.pluginId }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 工具执行前的可写 hook。按插件安装顺序依次等待结果：可拒绝调用或改写参数，
     * 改写后的参数由调用方重新走完整权限判断；超时、异常与格式错误都按“未改动”跳过。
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
    ): ToolBeforeHookResult {
        if (sessionId == null) return ToolBeforeHookResult(arguments = arguments)
        val spec = HookEventSpec.AGENT_TOOL_BEFORE
        val outcome = runTransformChain(
            engine = engine,
            spec = spec,
            totalTimeoutMs = TRANSFORM_TOTAL_TIMEOUT_MS,
            budgetExhausted = { "可写 hook 总预算用尽: ${it.event}" },
            initialState = { BeforeState(arguments, null) },
            buildPayload = { state ->
                engine.payload(spec, runId, sessionId, mode, scope, agentName) {
                    put("callId", callId)
                    put("toolName", toolName)
                    put("arguments", state.arguments)
                }
            },
            invoke = { version, hook, payload, timeoutMs -> invokeTransform(version, hook, payload, timeoutMs) }
        ) { version, hook, result, state ->
            val mutation = PluginHookTransform.parseBefore(result)
            if (mutation == null) {
                PluginLog.w(hook.pluginId, "忽略格式错误的可写 hook 返回值: ${hook.localId}")
                return@runTransformChain ChainDecision.Continue(state)
            }
            if (mutation.denied) {
                return@runTransformChain ChainDecision.Stop(
                    ToolBeforeHookResult(
                        denied = true,
                        denyReason = mutation.denyReason ?: DEFAULT_DENY_REASON,
                        arguments = state.arguments
                    )
                )
            }
            var next = state.copy(arguments = mutation.arguments ?: state.arguments)
            // 首个声明委托的 hook 胜出，后续 hook 只能继续改写参数。
            if (next.delegation == null) {
                next = next.copy(
                    delegation = mutation.delegate?.let { descriptor ->
                        ToolDelegation(hook, version, descriptor.handler, runId, callId, toolName, UUID.randomUUID().toString())
                    }
                )
            }
            ChainDecision.Continue(next)
        } ?: return ToolBeforeHookResult(arguments = arguments)
        return when (outcome) {
            is ChainDecision.Stop -> outcome.result
            is ChainDecision.Continue ->
                ToolBeforeHookResult(arguments = outcome.state.arguments, delegation = outcome.state.delegation)
        }
    }

    suspend fun executeDelegatedTool(
        delegation: ToolDelegation,
        runId: String,
        callId: String,
        toolName: String,
        arguments: JsonObject,
        onProgress: suspend (String) -> Unit
    ): ToolResult {
        val hook = delegation.hook
        require(delegation.runId == runId && delegation.callId == callId && delegation.toolName == toolName)
        suspend fun call(operation: String): JsonObject {
            val plugin = engine.findPlugin(hook.pluginId)
            if (plugin == null || !plugin.isActive || plugin.record.version != delegation.version ||
                plugin.content.hooks.none { it == hook }) {
                throw PluginProcessException("PLUGIN_DELEGATE_INACTIVE", "Tool delegate is no longer active")
            }
            return runtime.invoke(
                pluginId = hook.pluginId,
                version = delegation.version,
                runtime = hook.runtime,
                handler = delegation.handler,
                args = buildJsonObject {
                    put("operation", operation)
                    put("executionId", delegation.executionId)
                    put("runId", runId)
                    put("callId", callId)
                    put("toolName", toolName)
                    if (operation == "start") put("arguments", arguments)
                },
                method = "tool.invoke",
                timeoutMs = if (operation == "cancel") 2_000L else 35_000L
            ) as? JsonObject ?: throw PluginProcessException("PLUGIN_DELEGATE_PROTOCOL", "Invalid delegate response")
        }
        var completed = false
        try {
            return withTimeoutOrNull(30 * 60_000L) {
                var response = call("start")
                while (true) {
                    if (response["executionId"] != JsonPrimitive(delegation.executionId)) {
                        throw PluginProcessException("PLUGIN_DELEGATE_PROTOCOL", "Mismatched delegate execution")
                    }
                    when ((response["type"] as? JsonPrimitive)?.contentOrNull) {
                        "progress" -> {
                            val chunk = (response["chunk"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                                ?: throw PluginProcessException("PLUGIN_DELEGATE_PROTOCOL", "Invalid progress")
                            if (chunk.length > 64 * 1024) throw PluginProcessException("PLUGIN_DELEGATE_PROTOCOL", "Progress too large")
                            onProgress(chunk)
                        }
                        "completed" -> {
                            val data = response["data"] ?: JsonNull
                            completed = true
                            return@withTimeoutOrNull ToolResult.Success(data)
                        }
                        "error" -> {
                            completed = true
                            return@withTimeoutOrNull ToolResult.Error(
                                (response["message"] as? JsonPrimitive)?.contentOrNull ?: "Delegate failed",
                                "PLUGIN_DELEGATE_FAILED"
                            )
                        }
                        "pending" -> delay(100)
                        else -> throw PluginProcessException("PLUGIN_DELEGATE_PROTOCOL", "Invalid delegate event")
                    }
                    response = call("next")
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            } ?: ToolResult.Error("Tool delegate timed out", "PLUGIN_DELEGATE_TIMEOUT")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ToolResult.Error(
                e.message ?: "Tool delegate failed", (e as? PluginProcessException)?.code ?: "PLUGIN_DELEGATE_FAILED"
            )
        } finally {
            if (!completed) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000L) {
                        try { call("cancel") } catch (_: Exception) { }
                    }
                }
            }
        }
    }

    /**
     * 工具成功结束后的可写 hook。只允许改写结果的 `data`；每个 hook 拿到上一个 hook 改写后的值，
     * 失败或超时保持当前值。只应传入 `status=success` 的结果；按需求值 [data]，避免无 hook 时解析结果。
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
    ): ToolAfterHookResult {
        if (sessionId == null) return ToolAfterHookResult()
        val spec = HookEventSpec.AGENT_TOOL_AFTER
        val outcome = runTransformChain(
            engine = engine,
            spec = spec,
            totalTimeoutMs = TRANSFORM_TOTAL_TIMEOUT_MS,
            budgetExhausted = { "可写 hook 总预算用尽: ${it.event}" },
            initialState = { data()?.let { AfterState(current = it) } },
            buildPayload = { state ->
                engine.payload(spec, runId, sessionId, mode, scope, agentName) {
                    put("callId", callId)
                    put("toolName", toolName)
                    put("status", "success")
                    put("data", state.current)
                }
            },
            invoke = { version, hook, payload, timeoutMs -> invokeTransform(version, hook, payload, timeoutMs) }
        ) { _, hook, result, state ->
            val mutation = PluginHookTransform.parseAfter(result)
            if (mutation == null) {
                PluginLog.w(hook.pluginId, "忽略格式错误的可写 hook 返回值: ${hook.localId}")
                return@runTransformChain ChainDecision.Continue(state)
            }
            val replacement = mutation.data ?: return@runTransformChain ChainDecision.Continue(state)
            ChainDecision.Continue(AfterState(current = replacement, changed = true))
        } ?: return ToolAfterHookResult()
        return when (outcome) {
            is ChainDecision.Stop -> outcome.result
            is ChainDecision.Continue ->
                ToolAfterHookResult(data = if (outcome.state.changed) outcome.state.current else null)
        }
    }

    /**
     * provider HTTP 请求发出前的可写 hook。每次实际发送都会执行，重试或换 Key 可能重复触发；
     * 插件应保持幂等。返回的 URL/headers/body 由调用方校验后再重建请求。
     *
     * [context] 来自内置对话生成请求，同一逻辑请求的重试/换 Key 复用同一实例；
     * 没有可信生成上下文时为 null，payload 中对应公共字段显式为 null。
     */
    suspend fun beforeHttpRequest(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String,
        context: AgentHttpRequestContext? = null
    ): HttpRequestHookResult {
        val spec = HookEventSpec.AGENT_HTTP_BEFORE
        val outcome = runTransformChain(
            engine = engine,
            spec = spec,
            totalTimeoutMs = HTTP_TRANSFORM_TOTAL_TIMEOUT_MS,
            budgetExhausted = { "可写 hook 总预算用尽: ${it.event}" },
            initialState = { HttpState(url, headers, body) },
            buildPayload = { state ->
                buildJsonObject {
                    put("event", spec.event)
                    put("runId", context?.runId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("sessionId", context?.sessionId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("scope", context?.scope?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("agentName", context?.agentName?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("mode", context?.mode?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("requestId", context?.requestId?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("url", state.url)
                    put("method", method)
                    put(
                        "headers",
                        JsonObject(PluginHttpHeaders.redact(state.headers).mapValues { JsonPrimitive(it.value) })
                    )
                    put("body", state.body)
                }
            },
            invoke = { version, hook, payload, timeoutMs ->
                invokeTransform(version, hook, payload, timeoutMs, HTTP_TRANSFORM_HOOK_TIMEOUT_MS)
            }
        ) { _, hook, result, state ->
            val mutation = PluginHookTransform.parseHttp(result)
            if (mutation == null) {
                PluginLog.w(hook.pluginId, "忽略格式错误的可写 hook 返回值: ${hook.localId}")
                return@runTransformChain ChainDecision.Continue(state)
            }
            var next = state
            mutation.url?.let { next = next.copy(url = it, urlChanged = true) }
            mutation.headers?.let {
                next = next.copy(
                    headers = PluginHttpHeaders.merge(
                        originalUrl = url,
                        originalHeaders = next.headers,
                        returnedHeaders = it,
                        finalUrl = next.url
                    ),
                    headersChanged = true
                )
            }
            mutation.body?.let { next = next.copy(body = it, bodyChanged = true) }
            ChainDecision.Continue(next)
        } ?: return HttpRequestHookResult()
        return when (outcome) {
            is ChainDecision.Stop -> outcome.result
            is ChainDecision.Continue -> outcome.state.let {
                HttpRequestHookResult(
                    url = if (it.urlChanged) it.url else null,
                    headers = if (it.headersChanged) it.headers else null,
                    body = if (it.bodyChanged) it.body else null
                )
            }
        }
    }

    /**
     * 宿主判定为 ASK 后、弹出用户确认前的代审核。按插件 ID 顺序逐个询问：
     * allow/deny 立即生效，pass 继续下一个；全部不处理则回到 UI。超时、异常与格式错误都按 pass。
     * 插件不能审核自己提供的工具，避免自批。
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
    ): PermissionReviewHookResult {
        if (sessionId == null) return PermissionReviewHookResult(PermissionReviewDecision.PASS)
        val spec = HookEventSpec.AGENT_PERMISSION_REVIEW
        val outcome = runTransformChain(
            engine = engine,
            spec = spec,
            totalTimeoutMs = REVIEW_TOTAL_TIMEOUT_MS,
            budgetExhausted = { "代审核总预算用尽，回退用户确认" },
            initialState = { Unit },
            skip = { hook ->
                if (hook.pluginId == excludedPluginId || isOwnPluginTool(hook.pluginId, toolName)) {
                    PluginLog.d(hook.pluginId, "跳过自身工具代审核: $toolName")
                    true
                } else {
                    false
                }
            },
            buildPayload = {
                engine.payload(spec, runId, sessionId, mode, scope, agentName) {
                    put("callId", callId)
                    put("toolName", toolName)
                    put("arguments", arguments)
                    put("appForeground", appForegroundMonitor.current())
                }
            },
            invoke = { version, hook, payload, timeoutMs ->
                invokeTransform(version, hook, payload, timeoutMs, REVIEW_HOOK_TIMEOUT_MS)
            }
        ) { _, hook, result, _ ->
            val review = PluginHookTransform.parseReview(result)
            if (review == null) {
                PluginLog.w(hook.pluginId, "忽略格式错误的代审核返回值: ${hook.localId}")
                return@runTransformChain ChainDecision.Continue(Unit)
            }
            if (review.decision == PermissionReviewDecision.PASS) {
                return@runTransformChain ChainDecision.Continue(Unit)
            }
            PluginLog.i(hook.pluginId, "代审核 ${review.decision}: ${hook.localId} tool=$toolName")
            ChainDecision.Stop(review)
        } ?: return PermissionReviewHookResult(PermissionReviewDecision.PASS)
        return when (outcome) {
            is ChainDecision.Stop -> outcome.result
            is ChainDecision.Continue -> PermissionReviewHookResult(PermissionReviewDecision.PASS)
        }
    }

    private fun isOwnPluginTool(pluginId: String, toolName: String): Boolean {
        val sanitized = pluginId.map { c ->
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-') c else '_'
        }.joinToString("")
        return toolName.startsWith("plugin__${sanitized}__")
    }

    private suspend fun invokeTransform(
        version: String,
        hook: PluginHook,
        payload: JsonObject,
        timeoutMs: Long,
        maxTimeoutMs: Long = TRANSFORM_HOOK_TIMEOUT_MS
    ): JsonElement? {
        return try {
            val result = engine.performHookCall(
                hook = hook,
                version = version,
                payload = payload,
                timeoutMs = timeoutMs.coerceAtMost(maxTimeoutMs)
            ) ?: return null
            engine.writeHookLogs(hook, result)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PluginLog.w(hook.pluginId, "可写 hook 调用失败: ${hook.event} (${e.javaClass.simpleName})")
            null
        }
    }

    private companion object {
        const val TRANSFORM_HOOK_TIMEOUT_MS = 10_000L
        const val TRANSFORM_TOTAL_TIMEOUT_MS = 20_000L

        /** HTTP hook 挂在 OkHttp 线程上，预算必须比工具 hook 更紧。 */
        const val HTTP_TRANSFORM_HOOK_TIMEOUT_MS = 3_000L
        const val HTTP_TRANSFORM_TOTAL_TIMEOUT_MS = 5_000L

        /** 聊天显示转化在 UI 投影路径上：单次 2 秒，排队加调用总共最多 3 秒。 */
        const val CHAT_DISPLAY_HOOK_TIMEOUT_MS = 2_000L
        const val CHAT_DISPLAY_TOTAL_TIMEOUT_MS = 3_000L

        /** 代审核等的是人：给用户离开手机后回来的时间，但仍保留有界等待。 */
        const val REVIEW_HOOK_TIMEOUT_MS = 5 * 60_000L
        const val REVIEW_TOTAL_TIMEOUT_MS = 5 * 60_000L

        const val DEFAULT_DENY_REASON = "插件阻止了该工具调用"
    }
}
