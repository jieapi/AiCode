package com.aicode.feature.agent.data.provider

import com.aicode.core.util.AILogger
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.DisableFieldKind
import com.aicode.feature.agent.domain.model.ReasoningWire
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.agent.domain.provider.ReasoningLearning
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.provider.currentKeyId
import com.aicode.feature.agent.domain.provider.enrichWithHttpErrorBody
import com.aicode.feature.agent.domain.provider.launchStreamIdleWatchdog
import com.aicode.feature.agent.domain.provider.retryDelayMillis
import com.aicode.feature.agent.domain.provider.retryStaircase
import com.aicode.feature.agent.domain.provider.streamWithStaircaseRetry
import com.aicode.feature.agent.domain.provider.switchKeyOnFailure
import com.aicode.feature.agent.domain.provider.toRetryErrorInfo
import com.aicode.feature.agent.domain.provider.withFirstContentTimeout
import com.google.gson.JsonParser
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.Request

/**
 * Responses 请求体。system prompt 作为首个 message item 进 `input`（与顶层 `instructions` 等价，
 * 服务端同样按首条 system 消息处理），因此不再单独发 `instructions`。
 */
private fun OpenAIAdapter.buildResponsesRequest(
    systemPrompt: String,
    messages: List<AgentMessage>,
    tools: List<AgentTool>,
    reasoningEffort: String?,
    stream: Boolean,
    fastMode: Boolean = false
): Map<String, Any?> {
    val isDeepSeek = model.contains("deepseek", ignoreCase = true)
    val request = mutableMapOf<String, Any?>(
        "model" to model,
        // 官方默认 store=true，会把整份代码上下文留在服务端 ≥30 天；本地 messages 表才是唯一事实源。
        "store" to false,
        "input" to buildResponsesInput(
            systemPrompt = systemPrompt,
            systemRole = systemRoleForModel(),
            messages = messages,
            // DeepSeek 思考模式：带 tools 的请求必须把历史每轮的思考内容回传（同 Chat
            // Completions 那边的 reasoning_content）；官方/通用路径在存有合法快照时也会自动回传。
            includeReasoningItems = isDeepSeek
        )
    )
    buildResponsesTools(tools)?.let {
        request["tools"] = it
        request["tool_choice"] = "auto"
    }
    if (stream) request["stream"] = true
    if (fastMode) request["service_tier"] = "fast"
    // Responses 端点的思考字段：effort 走 reasoning.effort；厂商私有开关走 thinking / enable_thinking。
    when (val wire = responsesReasoningPlan(reasoningEffort).wire) {
        is ReasoningWire.Effort -> {
            if (isDeepSeek) {
                request["reasoning"] = mapOf("effort" to wire.value)
            } else {
                // OpenAI 官方/通用 Responses 规范：显式开启思考总结（summary: "auto"），
                // 并索取 encrypted_content 密文，供无状态多轮对话连续推理。
                request["reasoning"] = mapOf("effort" to wire.value, "summary" to "auto")
                request["include"] = listOf("reasoning.encrypted_content")
            }
        }
        // OpenAI 官方关闭思考的唯一可靠写法（chat/completions 上 none 常被降成 low）。
        ReasoningWire.DisableEffortNone -> request["reasoning"] = mapOf("effort" to "none")
        is ReasoningWire.DisableToggle -> when (wire.field) {
            DisableFieldKind.THINKING_TYPE -> {
                request["thinking"] = mapOf("type" to "disabled")
                // 少数厂商关闭时仍需带档位（Anthropic 系），OpenAI 兼容侧一般为空。
                effectiveReasoningCapability()?.effortWhileDisabled?.let {
                    request["reasoning"] = mapOf("effort" to it.apiValue)
                }                }
            DisableFieldKind.ENABLE_THINKING -> request["enable_thinking"] = false
        }
        ReasoningWire.BetweenTools -> request["thinking"] = mapOf("type" to "between_tools")
        // 预算型与「不发」在这条端点上没有对应字段，交给服务端默认。
        is ReasoningWire.Budget, ReasoningWire.Omit -> Unit
    }
    // OpenAI 官方 Responses 原生支持 prompt_cache_key（同会话路由到同一缓存 shard）；
    // 自动管理缓存的服务（如 DeepSeek）会静默忽略该字段，不会报错。
    logSessionId?.let { request["prompt_cache_key"] = it }
    return request
}

/**
 * Responses API 的非流式请求。与 Chat Completions 的差异集中在三处：工具定义字段扁平、
 * 历史是 input item 序列（见 [buildResponsesInput]）、结果从 `output` 的顶层 item 解析
 * （工具调用是独立的 function_call item，不在 assistant 消息的 content 里）。
 */
internal suspend fun OpenAIAdapter.completeViaResponses(
    systemPrompt: String,
    messages: List<AgentMessage>,
    tools: List<AgentTool>,
    reasoningEffort: String?,
    fastMode: Boolean
): AIResponse {
    val request = buildResponsesRequest(systemPrompt, messages, tools, reasoningEffort, stream = false, fastMode = fastMode)
    val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", resolveApiUrl(), request)

    val triedKeys = mutableSetOf(currentKeyId())
    val response = try {
        retryStaircase(
            maxRetries = maxNetworkRetries,
            backoff = retryBackoff,
            onKeyFailure = { e, _ -> switchKeyOnFailure(e, triedKeys) != null }
        ) {
            api.createResponses(url = resolveApiUrl(), authorization = "Bearer $apiKey", extraHeaders = extraHeaders(), request = request)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val enriched = e.enrichWithHttpErrorBody()
        AILogger.logError(logSessionId, "OpenAI", enriched, seq)
        // 400 文案常带白名单：学到之后后续请求直接用，不再重复踩同一个档位。
        ReasoningLearning.observe(providerId, model, enriched, effectiveReasoningCapability())
        throw enriched
    }
    AILogger.logResponse(logSessionId, "OpenAI", response, seq)

    val parsed = parseResponsesOutput(response.get("output")?.takeIf { it.isJsonArray }?.asJsonArray)
    val usage = parseResponsesUsage(response.get("usage")?.takeIf { it.isJsonObject }?.asJsonObject)
    val status = response.get("status")?.takeIf { it.isJsonPrimitive }?.asString
    val incompleteReason = response.get("incomplete_details")?.takeIf { it.isJsonObject }?.asJsonObject
        ?.get("reason")?.takeIf { it.isJsonPrimitive }?.asString
    return AIResponse(
        content = parsed.text,
        toolCalls = parsed.toolCalls,
        stopReason = responsesStopReason(status, incompleteReason, parsed.toolCalls.isNotEmpty()),
        reasoning = parsed.reasoning.takeIf { it.isNotEmpty() },
        thinkingBlocksJson = parsed.thinkingBlocksJson,
        inputTokens = usage.inputTokens,
        outputTokens = usage.outputTokens,
        cachedInputTokens = usage.cachedInputTokens,
        cacheCreationTokens = usage.cacheCreationTokens,
        images = parsed.images,
        responseId = response.get("id")?.takeIf { it.isJsonPrimitive }?.asString
    )
}

/**
 * Responses API 的流式请求。与 Chat Completions 的 delta 帧不同，这里是语义事件流（见
 * [ResponsesStreamAccumulator]），且**官方不发 `[DONE]`**：结束只能按 response.completed /
 * incomplete / failed 判定。沿用旧的“没收到 [DONE] 就报断流”会把正常结束当成错误，
 * 故这里以 [ResponsesStreamAccumulator.terminated] 作为退出条件，读到流尾仍未终止才算被截断。
 */
internal suspend fun ProducerScope<AIStreamChunk>.streamViaResponses(
    adapter: OpenAIAdapter,
    systemPrompt: String,
    messages: List<AgentMessage>,
    tools: List<AgentTool>,
    reasoningEffort: String?,
    fastMode: Boolean,
    httpContext: AgentHttpRequestContext?
) = with(adapter) {
    val request = buildResponsesRequest(systemPrompt, messages, tools, reasoningEffort, stream = true, fastMode = fastMode)
    val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "POST", resolveApiUrl(), request)
    // 原始 SSE 分批落盘（见 AILogger.beginRawSse），本轮结束在 finally 收尾。
    val sseLog = AILogger.beginRawSse(logSessionId, "OpenAI", seq)
    try {
        val triedKeys = mutableSetOf(currentKeyId())
        streamWithStaircaseRetry(
            maxRetries = maxNetworkRetries,
            backoff = retryBackoff,
            onKeyFailure = { e, canRetry ->
                val outcome = switchKeyOnFailure(e, triedKeys)
                if (outcome != null && canRetry) {
                    send(AIStreamChunk.KeySwitched(outcome.newIndex, outcome.total))
                    true
                } else false
            },
            attemptOnce = { onContent ->
                withFirstContentTimeout(firstByteTimeoutMs) { firstContent ->
                val acc = ResponsesStreamAccumulator()

                val body = firstContent.awaitBody(api.streamResponses(
                    url = resolveApiUrl(),
                    authorization = "Bearer $apiKey",
                    extraHeaders = extraHeaders(),
                    request = request,
                    httpContext = httpContext
                ))

                body.use { rb ->
                    firstContent.attach { rb.close() }
                    val idleWatchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { firstContent.closeBody() }
                    val closeHandle = coroutineContext[Job]?.invokeOnCompletion {
                        runCatching { rb.close() }
                    }
                    try {
                        val reader = rb.charStream().buffered()
                        while (!acc.terminated) {
                            coroutineContext.ensureActive()
                            val line = reader.readLine()
                                ?: throw IOException("SSE 流被中断：未收到 response.completed 结束事件（疑似网络断开）")
                            idleWatchdog.touch()
                            if (!line.startsWith("data:")) continue
                            val data = line.removePrefix("data:").trim()
                            if (data.isEmpty()) continue
                            sseLog.append(line)
                            // 官方 Responses 不发 [DONE]，但部分兼容服务会补发，收到即视为流结束。
                            if (data == "[DONE]") break
                            val obj = runCatching { JsonParser.parseString(data).asJsonObject }.getOrNull() ?: continue
                            obj.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.let { errObj ->
                                val code = errObj.get("code")?.takeIf { !it.isJsonNull }?.asString
                                val msg = errObj.get("message")?.takeIf { !it.isJsonNull }?.asString ?: "未知错误"
                                throw StreamApiException(code, msg)
                            }
                            // 单个事件的字段类型异常不应废掉整条流，只跳过该事件；
                            // 但 StreamApiException（response.failed）与取消信号必须放行。
                            val delta = try {
                                acc.accept(obj).also {
                                    if (acc.receivedContent) {
                                        firstContent.receivedContent()
                                        onContent()
                                    }
                                }
                            } catch (e: StreamApiException) {
                                throw e
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                coroutineContext.ensureActive()
                                null
                            }
                            when (delta) {
                                is ResponsesDelta.Text -> {
                                    firstContent.receivedContent()
                                    onContent()
                                    send(AIStreamChunk.TextDelta(delta.text))
                                }
                                // 思考增量仅用于 UI 展示，不计入正文；收到即说明连接已活，取消首字节超时。
                                is ResponsesDelta.Reasoning -> {
                                    firstContent.receivedContent()
                                    onContent()
                                    send(AIStreamChunk.ReasoningDelta(delta.text))
                                }
                                // 工具名先于参数到达：通知 UI 提前把状态换成具体场景
                                is ResponsesDelta.ToolCallDeclared -> {
                                    firstContent.receivedContent()
                                    onContent()
                                    send(AIStreamChunk.ToolCallDeclared(delta.name))
                                }
                                null -> {}
                            }
                        }
                    } finally {
                        idleWatchdog.cancel()
                        closeHandle?.dispose()
                    }
                }

                send(AIStreamChunk.Final(acc.toResponse()))
                }
            },
            onRetry = { attempt, max, error -> send(AIStreamChunk.Retrying(attempt, max, error)) }
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        coroutineContext.ensureActive()
        val enriched = e.enrichWithHttpErrorBody()
        AILogger.logError(logSessionId, "OpenAI", enriched, seq)
        // 400 文案常带白名单：学到之后后续请求直接用，不再重复踩同一个档位。
        ReasoningLearning.observe(providerId, model, enriched, effectiveReasoningCapability())
        throw enriched
    } finally {
        sseLog.finish()
    }
}

private data class ResponsesRequestState(
    val fullInput: List<Map<String, Any?>>,
    val request: MutableMap<String, Any?>,
    val sentMessages: List<AgentMessage>,
    val previousResponseId: String?
)

private fun OpenAIAdapter.prepareResponsesSocketRequest(
    systemPrompt: String,
    messages: List<AgentMessage>,
    tools: List<AgentTool>,
    reasoningEffort: String?,
    fastMode: Boolean
): ResponsesRequestState {
    val fullInput = buildResponsesInput(
        systemPrompt = systemPrompt,
        systemRole = systemRoleForModel(),
        messages = messages,
        includeReasoningItems = model.contains("deepseek", ignoreCase = true)
    )
    val continuation = prepareResponsesContinuationInput(
        fullInput = fullInput,
        messages = messages,
        submittedMessages = submittedMessages,
        previousResponseId = previousResponseId
    )
    val request = buildResponsesRequest(
        "",
        if (continuation.canContinue) emptyList() else messages,
        tools,
        reasoningEffort,
        stream = false,
        fastMode = fastMode
    ).toMutableMap()
    if (continuation.canContinue && systemPrompt.isNotBlank()) request["instructions"] = systemPrompt
    request["type"] = "response.create"
    request.remove("stream")
    request["input"] = continuation.input
    continuation.previousResponseId?.let { request["previous_response_id"] = it }
    return ResponsesRequestState(fullInput, request, messages.toList(), continuation.previousResponseId)
}

private fun OpenAIAdapter.responsesWebSocketUrl(): String {
    val httpUrl = resolveApiUrl()
    val wsUrl = when {
        httpUrl.startsWith("https://", ignoreCase = true) -> "wss://${httpUrl.substring(8)}"
        httpUrl.startsWith("http://", ignoreCase = true) -> "ws://${httpUrl.substring(7)}"
        else -> throw IllegalArgumentException("Responses WebSocket requires an http(s) API URL")
    }
    return wsUrl
}

private fun OpenAIAdapter.webSocketRequest(): Request {
    val headers = linkedMapOf("Authorization" to "Bearer $apiKey")
    extraHeaders().forEach { (name, value) ->
        headers.keys.firstOrNull { it.equals(name, ignoreCase = true) }?.let(headers::remove)
        headers[name] = value
    }
    val betaKey = headers.keys.firstOrNull { it.equals("OpenAI-Beta", ignoreCase = true) }
    val betaValue = betaKey?.let(headers::remove).orEmpty()
    headers["OpenAI-Beta"] = listOf(betaValue, "responses_websockets=2026-02-06")
        .filter { it.isNotBlank() }
        .joinToString(", ")
    return Request.Builder().url(responsesWebSocketUrl()).apply {
        headers.forEach { (name, value) -> header(name, value) }
    }.build()
}

private suspend fun ProducerScope<AIStreamChunk>.openResponsesSocket(
    adapter: OpenAIAdapter,
    triedKeys: MutableSet<String>
): ResponsesWebSocketConnection {
    var attempt = 0
    while (true) {
        val connection = ResponsesWebSocketConnection(
            client = adapter.webSocketClient,
            request = adapter.webSocketRequest(),
            connectTimeoutMs = adapter.firstByteTimeoutMs
        )
        try {
            connection.awaitOpen()
            return connection
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            connection.cancel()
            if (e is WebSocketHandshakeException) {
                val switched = adapter.switchKeyOnFailure(e, triedKeys)
                if (switched != null) {
                    send(AIStreamChunk.KeySwitched(switched.newIndex, switched.total))
                    continue
                }
                if (e.statusCode !in setOf(408, 429, 500, 502, 503, 504) || attempt >= adapter.maxNetworkRetries) throw e
            } else if (attempt >= adapter.maxNetworkRetries || e !is IOException) {
                throw e
            }
            send(AIStreamChunk.Retrying(attempt + 1, adapter.maxNetworkRetries, e.toRetryErrorInfo()))
            delay(retryDelayMillis(attempt, e, adapter.retryBackoff))
            attempt++
        }
    }
}

internal suspend fun ProducerScope<AIStreamChunk>.streamViaResponsesWebSocket(
    adapter: OpenAIAdapter,
    systemPrompt: String,
    messages: List<AgentMessage>,
    tools: List<AgentTool>,
    reasoningEffort: String?,
    fastMode: Boolean
) = with(adapter) {
    val seq = AILogger.logRequest(logSessionId, "OpenAI", model, "WS", responsesWebSocketUrl(), messages)
    val triedKeys = mutableSetOf(currentKeyId())
    var contentReceived = false
    val watchdog = launchStreamIdleWatchdog(streamIdleTimeoutMs) { responsesSocket?.cancel() }
    try {
        var socket = responsesSocket?.takeIf { it.isOpen }
            ?: openResponsesSocket(adapter, triedKeys).also { responsesSocket = it }
        var state = prepareResponsesSocketRequest(systemPrompt, messages, tools, reasoningEffort, fastMode)
        socket.send(state.request)
        var accumulator = ResponsesStreamAccumulator()
        var requestStartedAt = System.nanoTime()
        watchdog.touch()
        while (!accumulator.terminated) {
            coroutineContext.ensureActive()
            val event = if (!contentReceived && firstByteTimeoutMs > 0) {
                val elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - requestStartedAt)
                val remaining = firstByteTimeoutMs - elapsed
                if (remaining <= 0) throw java.net.SocketTimeoutException("Responses WebSocket first-content timeout")
                socket.nextEvent(remaining)
            } else {
                socket.nextEvent(0L)
            }
            watchdog.touch()
            val delta = try {
                accumulator.accept(event)
            } catch (e: StreamApiException) {
                if (e.code == "websocket_connection_limit_reached" && !contentReceived) {
                    responsesSocket?.close()
                    val replacement = openResponsesSocket(adapter, triedKeys).also { responsesSocket = it }
                    previousResponseId = null
                    submittedMessages = emptyList()
                    state = state.copy(
                        request = state.request.toMutableMap().apply {
                            remove("previous_response_id")
                            remove("instructions")
                            put("input", buildResponsesInput(
                                systemPrompt = systemPrompt,
                                systemRole = systemRoleForModel(),
                                messages = messages,
                                includeReasoningItems = model.contains("deepseek", ignoreCase = true)
                            ))
                        },
                        previousResponseId = null
                    )
                    accumulator = ResponsesStreamAccumulator()
                    requestStartedAt = System.nanoTime()
                    replacement.send(state.request)
                    socket = replacement
                    continue
                }
                val switched = if (!contentReceived) switchKeyOnFailure(e, triedKeys) else null
                if (switched != null) {
                    send(AIStreamChunk.KeySwitched(switched.newIndex, switched.total))
                    responsesSocket?.close()
                    val replacement = openResponsesSocket(adapter, triedKeys).also { responsesSocket = it }
                    previousResponseId = null
                    submittedMessages = emptyList()
                    state = state.copy(
                        request = state.request.toMutableMap().apply {
                            remove("previous_response_id")
                            remove("instructions")
                            put("input", state.fullInput)
                        },
                        previousResponseId = null
                    )
                    accumulator = ResponsesStreamAccumulator()
                    requestStartedAt = System.nanoTime()
                    replacement.send(state.request)
                    socket = replacement
                    continue
                }
                if (e.code == "previous_response_not_found" && state.previousResponseId != null && !contentReceived) {
                    previousResponseId = null
                    submittedMessages = emptyList()
                    val fullRequest = state.request.toMutableMap().apply {
                        remove("previous_response_id")
                        remove("instructions")
                        put("input", state.fullInput)
                    }
                    state = state.copy(
                        fullInput = buildResponsesInput(
                            systemPrompt = systemPrompt,
                            systemRole = systemRoleForModel(),
                            messages = messages,
                            includeReasoningItems = model.contains("deepseek", ignoreCase = true)
                        ),
                        request = fullRequest,
                        previousResponseId = null
                    )
                    fullRequest["input"] = state.fullInput
                    accumulator = ResponsesStreamAccumulator()
                    requestStartedAt = System.nanoTime()
                    socket.send(fullRequest)
                    continue
                }
                throw e
            }
            if (accumulator.receivedContent && !contentReceived) contentReceived = true
            when (delta) {
                is ResponsesDelta.Text -> send(AIStreamChunk.TextDelta(delta.text))
                is ResponsesDelta.Reasoning -> send(AIStreamChunk.ReasoningDelta(delta.text))
                is ResponsesDelta.ToolCallDeclared -> send(AIStreamChunk.ToolCallDeclared(delta.name))
                null -> Unit
            }
        }
        val response = accumulator.toResponse()
        previousResponseId = response.responseId
        submittedMessages = state.sentMessages
        AILogger.logResponse(logSessionId, "OpenAI WebSocket", response, seq)
        send(AIStreamChunk.Final(response))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        responsesSocket?.cancel()
        responsesSocket = null
        previousResponseId = null
        submittedMessages = emptyList()
        val enriched = e.enrichWithHttpErrorBody()
        AILogger.logError(logSessionId, "OpenAI", enriched, seq)
        ReasoningLearning.observe(providerId, model, enriched, effectiveReasoningCapability())
        throw enriched
    } finally {
        watchdog.cancel()
    }
}
