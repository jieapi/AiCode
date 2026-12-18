package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.AllKeysFailedException
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.workflow.ContextTokenEstimator
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.PathHomeResolver
import com.google.gson.Gson
import java.util.ArrayDeque
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 流里缓冲的一条事件及其序列化字符数。 */
internal data class BufferedEvent(val event: JsonObject, val chars: Int)

/** 一次模型补全的拉取式流：事件先缓冲，插件按 cursor 批量读取。 */
internal class Stream(
    val id: String,
    val pluginId: String,
    val handleId: String,
    val origin: String
) {
    val bufferLock = Any()
    val readLock = Mutex()
    val signal = kotlinx.coroutines.channels.Channel<Unit>(
        capacity = kotlinx.coroutines.channels.Channel.CONFLATED
    )
    val events = ArrayDeque<BufferedEvent>()
    var delivered = 0
    var bufferedChars = 0L
    @Volatile var done = false
    var status = "running"
    var final: JsonObject? = null
    var error: JsonObject? = null
    @Volatile var doneAt = 0L
    @Volatile var lastReadAt = System.currentTimeMillis()
    @Volatile var job: Job? = null
}

/** 标记流取消并取消在途任务；已缓冲的事件保留给最后一次读取。 */
internal fun cancelStream(stream: Stream) {
    synchronized(stream.bufferLock) {
        if (!stream.done) {
            stream.done = true
            stream.status = "cancelled"
            stream.doneAt = System.currentTimeMillis()
        }
    }
    stream.signal.trySend(Unit)
    stream.job?.cancel()
}

/**
 * 请求路由与流生命周期：解析请求、按句柄解析到的 provider/model 创建实例、
 * 运行补全并把事件缓冲成可拉取的流。
 */
internal class PluginModelStreamEngine(
    private val registry: PluginModelRegistry,
    private val providers: PluginModelProviderGateway,
    private val toolRegistry: ToolRegistry,
    private val fileAccess: FileAccessProvider,
    private val homeResolver: PathHomeResolver,
    private val workspaceRepository: WorkspaceRepository,
    private val executionModeHolder: ExecutionModeHolder,
    private val scope: CoroutineScope
) {
    private val gson = Gson()

    /** 发起一次流式补全；立即返回 streamId，事件由 [read] 拉取。 */
    suspend fun start(pluginId: String, params: JsonObject, origin: String): JsonElement {
        registry.ensureAccess(pluginId)
        registry.cleanupStale()
        if (params.toString().length > MAX_START_REQUEST_CHARS) {
            throw PluginHostException("REQUEST_TOO_LARGE", "start request is too large")
        }
        val handleId = PluginHostPaths.requireString(params, "handleId").trim()
        val handle = registry.handle(handleId, pluginId)
            ?: throw PluginHostException("HANDLE_NOT_FOUND", "model handle not found: $handleId")
        val hostPaths = PluginHostPaths(
            fileAccess = fileAccess,
            homeResolver = homeResolver,
            workspaceRoot = ::workspaceRoot,
            pluginId = pluginId
        )
        val messages = parseMessages(params["messages"], hostPaths)
        if (messages.all { it.textContent().isBlank() && it.imagesOf().isEmpty() }) {
            throw paramInvalid("messages are empty")
        }
        val tools = parseTools(params["tools"])
        val systemPrompt = optionalString(params, "systemPrompt") ?: handle.systemPrompt
        if (systemPrompt != null && systemPrompt.length > PluginModelRegistry.MAX_SYSTEM_PROMPT_CHARS) {
            throw paramInvalid("systemPrompt too long")
        }
        val modelParams = providers.mergeParams(
            handle.params,
            providers.parseParams(params["params"])
        )
        val config = providers.requireProvider(handle.providerId)
        providers.ensureProviderUsable(config)
        val model = providers.resolveModel(config, handle.model)
        val metadata = providers.resolveMetadata(config, model)
        providers.ensureChatModel(metadata)
        providers.validateParams(modelParams, metadata)
        val estimated = ContextTokenEstimator.estimate(systemPrompt.orEmpty(), messages, tools)
        val budget = ModelContextPolicy.effectiveInputBudget(metadata)
        if (estimated >= budget) {
            throw PluginHostException(
                "CONTEXT_TOO_LARGE",
                "estimated input $estimated tokens exceeds budget $budget"
            )
        }
        val scopeId = "plugin-$pluginId-${handle.id}"
        val provider = providers.createProvider(config, model, scopeId)
        modelParams.maxOutputTokens?.let { requested ->
            provider.maxOutputTokens = requested.coerceAtMost(
                metadata.outputTokens?.takeIf { it > 0 }
                    ?: PluginModelProviderGateway.MAX_OUTPUT_TOKENS
            )
        }
        modelParams.temperature?.let { provider.temperature = it }
        val stream = registry.publishStream(pluginId, handle, origin) { stream ->
            scope.launch(start = CoroutineStart.LAZY) {
                runStream(
                    stream = stream,
                    provider = provider,
                    systemPrompt = systemPrompt.orEmpty(),
                    messages = messages,
                    tools = tools,
                    params = modelParams,
                    secretValues = providers.secretValues(config)
                )
            }
        }
        return buildJsonObject { put("streamId", stream.id) }
    }

    /**
     * 按 cursor 读取一批事件；[waitMs] 内没有新事件时返回空批次。
     * done=true 时带 status 与 final/error。
     */
    suspend fun read(pluginId: String, params: JsonObject): JsonElement {
        registry.ensureAccess(pluginId)
        registry.cleanupStale()
        val streamId = PluginHostPaths.requireString(params, "streamId").trim()
        val stream = registry.stream(streamId, pluginId)
            ?: throw PluginHostException("STREAM_NOT_FOUND", "model stream not found: $streamId")
        val cursor = optionalInt(params, "cursor") ?: 0
        if (cursor < 0) throw paramInvalid("cursor must be >= 0")
        val maxEvents = (optionalInt(params, "maxEvents") ?: DEFAULT_READ_EVENTS)
            .coerceIn(1, MAX_READ_EVENTS)
        val waitMs = (optionalLong(params, "waitMs") ?: DEFAULT_READ_WAIT_MS)
            .coerceIn(MIN_READ_WAIT_MS, MAX_READ_WAIT_MS)
        return stream.readLock.withLock {
            val deadline = System.currentTimeMillis() + waitMs
            var result: JsonObject? = null
            while (result == null) {
                result = takeReadResult(stream, cursor, maxEvents)
                if (result == null) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) {
                        result = emptyReadResult(stream)
                    } else {
                        withTimeoutOrNull(remaining) { stream.signal.receive() }
                    }
                }
            }
            stream.lastReadAt = System.currentTimeMillis()
            result ?: emptyReadResult(stream)
        }
    }

    fun cancel(pluginId: String, params: JsonObject): JsonElement {
        registry.ensureAccess(pluginId)
        val streamId = PluginHostPaths.requireString(params, "streamId").trim()
        val stream = registry.stream(streamId, pluginId)
            ?: throw PluginHostException("STREAM_NOT_FOUND", "model stream not found: $streamId")
        cancelStream(stream)
        return buildJsonObject { put("ok", true) }
    }

    /** 页面关闭时取消该页面发起的流，不影响同插件的 runtime 请求。 */
    fun closeOrigin(origin: String) {
        registry.streamsByOrigin(origin).forEach { cancelStream(it) }
    }

    private suspend fun runStream(
        stream: Stream,
        provider: AIProvider,
        systemPrompt: String,
        messages: List<AgentMessage>,
        tools: List<AgentTool>,
        params: ModelParams,
        secretValues: List<String>
    ) {
        val startedAt = System.currentTimeMillis()
        val accumulated = StringBuilder()
        val deltaLock = Any()
        val pending = StringBuilder()
        var pendingType: String? = null

        fun flushDeltaLocked() {
            if (pending.isEmpty()) return
            val type = pendingType ?: "text"
            val text = pending.toString()
            pending.setLength(0)
            pendingType = null
            var offset = 0
            while (offset < text.length) {
                val end = minOf(offset + MAX_TEXT_EVENT_CHARS, text.length)
                emit(stream, textEvent(type, text.substring(offset, end)))
                offset = end
            }
        }

        fun flushDelta() {
            synchronized(deltaLock) { flushDeltaLocked() }
        }

        fun appendDelta(type: String, text: String) {
            if (text.isEmpty()) return
            synchronized(deltaLock) {
                if (pendingType != null && pendingType != type) flushDeltaLocked()
                pendingType = type
                pending.append(text)
                if (pending.length >= MAX_TEXT_EVENT_CHARS) flushDeltaLocked()
            }
        }

        var finalResponse: AIResponse? = null
        try {
            coroutineScope {
                val ticker = launch {
                    while (isActive && !stream.done) {
                        delay(DELTA_FLUSH_INTERVAL_MS)
                        flushDelta()
                    }
                }
                try {
                    provider.completeStream(systemPrompt, messages, tools, params.reasoningEffort)
                        .collect { chunk ->
                            if (stream.done) return@collect
                            when (chunk) {
                                is AIStreamChunk.RequestQueued, AIStreamChunk.RequestStarted -> Unit
                                is AIStreamChunk.TextDelta -> {
                                    accumulated.append(chunk.text)
                                    appendDelta("text", chunk.text)
                                }
                                is AIStreamChunk.ReasoningDelta -> appendDelta("reasoning", chunk.text)
                                is AIStreamChunk.ToolCallDeclared -> {
                                    flushDelta()
                                    emit(stream, buildJsonObject {
                                        put("type", "toolCall")
                                        put("name", chunk.name)
                                    })
                                }
                                is AIStreamChunk.Retrying -> {
                                    flushDelta()
                                    emit(stream, retryEvent(chunk))
                                }
                                is AIStreamChunk.KeySwitched -> {
                                    flushDelta()
                                    emit(stream, buildJsonObject {
                                        put("type", "keySwitch")
                                        put("index", chunk.newIndex)
                                        put("total", chunk.total)
                                    })
                                }
                                is AIStreamChunk.Final -> {
                                    flushDelta()
                                    finalResponse = chunk.response
                                }
                            }
                        }
                    flushDelta()
                    val response = finalResponse
                        ?: AIResponse(content = accumulated.toString())
                    finishSuccess(stream, response, System.currentTimeMillis() - startedAt)
                } finally {
                    ticker.cancel()
                }
            }
        } catch (e: CancellationException) {
            flushDelta()
            finishCancelled(stream)
            throw e
        } catch (e: Exception) {
            flushDelta()
            finishError(stream, e, accumulated.toString(), secretValues)
        } finally {
            runCatching { provider.close() }
        }
    }

    private fun emit(stream: Stream, event: JsonObject) {
        val chars = event.toString().length
        synchronized(stream.bufferLock) {
            if (stream.done) return
            if (stream.events.size >= MAX_BUFFERED_EVENTS || stream.bufferedChars + chars > MAX_BUFFERED_CHARS) {
                stream.done = true
                stream.status = "error"
                stream.doneAt = System.currentTimeMillis()
                stream.error = errorJson(
                    "STREAM_BUFFER_OVERFLOW",
                    "stream buffer overflow; read the stream more frequently"
                )
            } else {
                stream.events.addLast(BufferedEvent(event, chars))
                stream.bufferedChars += chars
            }
        }
        stream.signal.trySend(Unit)
        if (stream.done) stream.job?.cancel()
    }

    private fun takeReadResult(stream: Stream, cursor: Int, maxEvents: Int): JsonObject? {
        synchronized(stream.bufferLock) {
            if (cursor < stream.delivered || cursor > stream.delivered + stream.events.size) {
                throw PluginHostException("CURSOR_INVALID", "cursor is out of range")
            }
            if (stream.events.isEmpty() && !stream.done) return null
            val result = mutableListOf<JsonObject>()
            var chars = 0
            while (result.size < maxEvents && stream.events.isNotEmpty()) {
                val next = stream.events.first()
                if (result.isNotEmpty() && chars + next.chars > MAX_READ_CHARS) break
                stream.events.removeFirst()
                stream.bufferedChars -= next.chars
                stream.delivered += 1
                chars += next.chars
                result += next.event
            }
            return readResultJson(stream, result)
        }
    }

    private fun emptyReadResult(stream: Stream): JsonObject =
        synchronized(stream.bufferLock) { readResultJson(stream, emptyList()) }

    private fun readResultJson(stream: Stream, events: List<JsonObject>): JsonObject = buildJsonObject {
        val drained = stream.done && stream.events.isEmpty()
        put("streamId", stream.id)
        put("events", JsonArray(events))
        put("cursor", stream.delivered)
        put("done", drained)
        if (drained) {
            put("status", stream.status)
            stream.final?.let { put("final", it) }
            stream.error?.let { put("error", it) }
        }
    }

    private fun finishSuccess(stream: Stream, response: AIResponse, durationMs: Long) {
        val final = responseJson(response, durationMs)
        synchronized(stream.bufferLock) {
            if (stream.done) return
            stream.done = true
            stream.status = "success"
            stream.final = final
            stream.doneAt = System.currentTimeMillis()
        }
        stream.signal.trySend(Unit)
    }

    private fun finishCancelled(stream: Stream) {
        synchronized(stream.bufferLock) {
            if (stream.done) return
            stream.done = true
            stream.status = "cancelled"
            stream.doneAt = System.currentTimeMillis()
        }
        stream.signal.trySend(Unit)
    }

    private fun finishError(
        stream: Stream,
        error: Throwable,
        partial: String,
        secretValues: List<String>
    ) {
        val (code, message) = mapError(error)
        val payload = buildJsonObject {
            put("code", code)
            put("message", sanitizeMessage(message, secretValues))
            if (partial.isNotBlank()) {
                put("partialContent", partial.take(MAX_ERROR_PARTIAL_CHARS))
                if (partial.length > MAX_ERROR_PARTIAL_CHARS) put("partialContentTruncated", true)
            }
        }
        synchronized(stream.bufferLock) {
            if (stream.done) return
            stream.done = true
            stream.status = "error"
            stream.error = payload
            stream.doneAt = System.currentTimeMillis()
        }
        stream.signal.trySend(Unit)
    }

    private fun parseMessages(raw: JsonElement?, hostPaths: PluginHostPaths): List<AgentMessage> {
        val array = raw as? JsonArray
            ?: throw paramInvalid("messages must be an array")
        if (array.isEmpty()) throw paramInvalid("messages must not be empty")
        if (array.size > MAX_MESSAGES) throw paramInvalid("too many messages")
        val images = PluginModelImageCodec(hostPaths)
        val toolCallIds = mutableSetOf<String>()
        var totalChars = 0
        return array.mapIndexed { index, element ->
            val item = element as? JsonObject
                ?: throw paramInvalid("messages[$index] must be an object")
            val role = (item["role"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.trim()?.lowercase(Locale.ROOT)
                ?: throw paramInvalid("messages[$index].role is required")
            val content = (item["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw paramInvalid("messages[$index].content is required")
            if (content.length > MAX_MESSAGE_CHARS) {
                throw paramInvalid("messages[$index].content too long")
            }
            totalChars += content.length
            if (totalChars > MAX_MESSAGES_CHARS) throw paramInvalid("messages too large")
            when (role) {
                "user" -> AgentMessage.UserMessage(
                    content = content,
                    images = images.parse(item["images"], index)
                )
                "assistant" -> {
                    val toolCalls = parseToolCalls(item["toolCalls"], index)
                    val reasoning = optionalString(item, "reasoning") ?: ""
                    if (reasoning.length > MAX_REASONING_CHARS) {
                        throw paramInvalid("messages[$index].reasoning too long")
                    }
                    val providerState = parseProviderState(item["providerState"], index)
                    toolCalls.forEach { toolCallIds += it.id }
                    AgentMessage.AssistantMessage(
                        content = content,
                        toolCalls = toolCalls,
                        reasoning = reasoning,
                        signature = providerState.signature,
                        thinkingBlocksJson = providerState.thinkingBlocksJson
                    )
                }
                "tool" -> {
                    val toolCallId = (item["toolCallId"] as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: throw paramInvalid("messages[$index].toolCallId is required")
                    if (toolCallId !in toolCallIds) {
                        throw paramInvalid(
                            "messages[$index].toolCallId does not match a preceding assistant toolCalls"
                        )
                    }
                    val name = (item["name"] as? JsonPrimitive)
                        ?.takeIf { it.isString }?.content?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: throw paramInvalid("messages[$index].name is required")
                    AgentMessage.ToolResultMessage(
                        id = toolCallId,
                        toolName = name,
                        result = content,
                        images = images.parse(item["images"], index)
                    )
                }
                else -> throw paramInvalid("messages[$index].role must be user, assistant or tool")
            }
        }
    }

    private fun parseToolCalls(raw: JsonElement?, messageIndex: Int): List<ToolCall> {
        if (raw == null || raw is JsonNull) return emptyList()
        val array = raw as? JsonArray
            ?: throw paramInvalid("messages[$messageIndex].toolCalls must be an array")
        if (array.size > MAX_TOOL_CALLS) {
            throw paramInvalid("messages[$messageIndex].toolCalls has too many entries")
        }
        var totalArgs = 0
        return array.mapIndexed { callIndex, element ->
            val label = "messages[$messageIndex].toolCalls[$callIndex]"
            val item = element as? JsonObject ?: throw paramInvalid("$label must be an object")
            val id = (item["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw paramInvalid("$label.id is required")
            val name = (item["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw paramInvalid("$label.name is required")
            val arguments = item["arguments"] as? JsonObject
                ?: throw paramInvalid("$label.arguments must be an object")
            totalArgs += arguments.toString().length
            if (totalArgs > MAX_TOOL_CALL_ARGS_CHARS) throw paramInvalid("$label.arguments too large")
            ToolCall(id = id, name = name, arguments = arguments)
        }
    }

    private class ProviderState(val signature: String, val thinkingBlocksJson: String)

    private fun parseProviderState(raw: JsonElement?, messageIndex: Int): ProviderState {
        if (raw == null || raw is JsonNull) return ProviderState("", "")
        val item = raw as? JsonObject
            ?: throw paramInvalid("messages[$messageIndex].providerState must be an object")
        val signature = optionalString(item, "signature") ?: ""
        val thinkingBlocksJson = optionalString(item, "thinkingBlocksJson") ?: ""
        if (signature.length + thinkingBlocksJson.length > MAX_PROVIDER_STATE_CHARS) {
            throw paramInvalid("messages[$messageIndex].providerState too long")
        }
        return ProviderState(signature, thinkingBlocksJson)
    }

    private fun parseTools(raw: JsonElement?): List<AgentTool> {
        if (raw == null || raw is JsonNull) return emptyList()
        val array = raw as? JsonArray ?: throw paramInvalid("tools must be an array")
        if (array.size > MAX_TOOLS) throw paramInvalid("too many tools")
        val names = mutableSetOf<String>()
        var totalSchemaChars = 0
        return array.mapIndexed { index, element ->
            val item = element as? JsonObject ?: throw paramInvalid("tools[$index] must be an object")
            val type = (item["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.trim()?.lowercase(Locale.ROOT)
                ?: throw paramInvalid("tools[$index].type is required")
            val name = (item["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: throw paramInvalid("tools[$index].name is required")
            if (!names.add(name)) throw paramInvalid("duplicate tool name: $name")
            when (type) {
                "app" -> {
                    if (name.startsWith(PLUGIN_TOOL_PREFIX)) {
                        throw PluginHostException(
                            "TOOL_NOT_ALLOWED",
                            "plugin tools cannot be referenced: $name"
                        )
                    }
                    val tool = toolRegistry.getTool(name)
                        ?: throw PluginHostException("TOOL_NOT_FOUND", "tool not found: $name")
                    totalSchemaChars += gson.toJson(tool.toJsonSchema()).length
                    if (totalSchemaChars > MAX_TOOL_SCHEMAS_CHARS) {
                        throw paramInvalid("tool schemas are too large")
                    }
                    tool
                }
                "custom" -> {
                    if (!CUSTOM_TOOL_NAME_REGEX.matches(name)) {
                        throw paramInvalid("tools[$index].name is invalid")
                    }
                    val description = optionalString(item, "description")?.trim() ?: ""
                    if (description.length > MAX_CUSTOM_TOOL_DESCRIPTION_CHARS) {
                        throw paramInvalid("tools[$index].description too long")
                    }
                    val inputSchema = when (val schema = item["inputSchema"]) {
                        null, is JsonNull -> EMPTY_TOOL_SCHEMA
                        is JsonObject -> schema
                        else -> throw paramInvalid("tools[$index].inputSchema must be an object")
                    }
                    val schemaChars = inputSchema.toString().length
                    if (schemaChars > MAX_TOOL_SCHEMA_CHARS) {
                        throw paramInvalid("tools[$index].inputSchema too large")
                    }
                    totalSchemaChars += schemaChars
                    if (totalSchemaChars > MAX_TOOL_SCHEMAS_CHARS) {
                        throw paramInvalid("tool schemas are too large")
                    }
                    PluginModelToolDefinition(
                        name = name,
                        description = description,
                        inputSchema = inputSchema
                    )
                }
                else -> throw paramInvalid("tools[$index].type must be app or custom")
            }
        }
    }

    private fun AgentMessage.textContent(): String = when (this) {
        is AgentMessage.UserMessage -> content
        is AgentMessage.AssistantMessage -> content
        is AgentMessage.ToolResultMessage -> result
    }

    private fun AgentMessage.imagesOf(): List<AgentImage> = when (this) {
        is AgentMessage.UserMessage -> images
        is AgentMessage.AssistantMessage -> images
        is AgentMessage.ToolResultMessage -> images
    }

    /** 当前工作区在插件可见路径空间里的根：远程用远端绝对路径，本地容器用 `$HOME/workspace`。 */
    private fun workspaceRoot(): String {
        val backend = executionModeHolder.currentBackend()
        val currentPath = workspaceRepository.currentPath()
        return when {
            backend.capabilities.isRemoteEnvironment ->
                currentPath.ifBlank { backend.workspaceRootDisplay(currentPath) }
            backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID ->
                homeResolver.home().trimEnd('/') + "/workspace"
            else ->
                backend.workspaceRootDisplay(currentPath).ifBlank {
                    homeResolver.home().trimEnd('/') + "/workspace"
                }
        }
    }

    private fun textEvent(type: String, text: String): JsonObject = buildJsonObject {
        put("type", type)
        put("text", text)
    }

    private fun retryEvent(chunk: AIStreamChunk.Retrying): JsonObject = buildJsonObject {
        put("type", "retry")
        put("attempt", chunk.attempt)
        put("maxRetries", chunk.maxRetries)
        put("error", buildJsonObject {
            put("code", chunk.error.kind.name.lowercase(Locale.ROOT))
            chunk.error.statusCode?.let { put("statusCode", it) }
        })
    }

    private fun responseJson(response: AIResponse, durationMs: Long): JsonObject = buildJsonObject {
        val content = response.content
        put("content", content.take(MAX_FINAL_CONTENT_CHARS))
        if (content.length > MAX_FINAL_CONTENT_CHARS) put("contentTruncated", true)
        response.reasoning?.takeIf { it.isNotBlank() }?.let { reasoning ->
            put("reasoning", reasoning.take(MAX_FINAL_REASONING_CHARS))
            if (reasoning.length > MAX_FINAL_REASONING_CHARS) put("reasoningTruncated", true)
        }
        if (response.toolCalls.isNotEmpty()) {
            var totalArgs = 0
            var toolCallsTruncated = response.toolCalls.size > MAX_FINAL_TOOL_CALLS
            val calls = response.toolCalls.take(MAX_FINAL_TOOL_CALLS).mapNotNull { call ->
                val arguments = JsonObject(call.arguments)
                val encoded = arguments.toString()
                if (totalArgs + encoded.length > MAX_FINAL_TOOL_ARGS_TOTAL_CHARS) {
                    toolCallsTruncated = true
                    return@mapNotNull null
                }
                totalArgs += encoded.length
                buildJsonObject {
                    put("id", call.id)
                    put("name", call.name)
                    if (encoded.length <= MAX_TOOL_ARGS_CHARS) {
                        put("arguments", arguments)
                    } else {
                        put("arguments", encoded.take(MAX_TOOL_ARGS_CHARS))
                        put("argumentsTruncated", true)
                    }
                }
            }
            put("toolCalls", JsonArray(calls))
            if (toolCallsTruncated) put("toolCallsTruncated", true)
        }
        response.stopReason?.let { put("stopReason", it) }
        response.stopDetail?.let { put("stopDetail", it.take(MAX_STOP_DETAIL_CHARS)) }
        val providerState = buildJsonObject {
            response.signature?.takeIf { it.isNotEmpty() }?.let { put("signature", it) }
            response.thinkingBlocksJson?.takeIf { it.isNotEmpty() }
                ?.let { put("thinkingBlocksJson", it) }
        }
        if (providerState.isNotEmpty()) put("providerState", providerState)
        if (response.images.isNotEmpty()) put("imageCount", response.images.size)
        val images = PluginModelImageCodec.encodeOutput(response.images)
        if (images.array.isNotEmpty()) put("images", images.array)
        if (images.truncated) put("imagesTruncated", true)
        put("usage", buildJsonObject {
            put("input", response.inputTokens)
            put("output", response.outputTokens)
            put("cachedInput", response.cachedInputTokens)
            put("cacheCreation", response.cacheCreationTokens)
        })
        put("durationMs", durationMs)
    }

    private fun mapError(error: Throwable): Pair<String, String> = when (error) {
        is PluginHostException -> error.code to error.message
        is AllKeysFailedException -> "ALL_KEYS_FAILED" to (error.message ?: "all keys failed")
        is StreamApiException -> "MODEL_ERROR" to (error.message ?: "model request failed")
        else -> "MODEL_ERROR" to (error.message ?: error.javaClass.simpleName)
    }

    private fun sanitizeMessage(message: String, secretValues: List<String>): String {
        var result = message
        secretValues.filter { it.isNotBlank() }.forEach { secret ->
            result = result.replace(secret, "***")
        }
        result = result.filterNot { it.isISOControl() && it != '\n' }
        return result.take(MAX_ERROR_MESSAGE_CHARS)
    }

    private fun errorJson(code: String, message: String): JsonObject = buildJsonObject {
        put("code", code)
        put("message", message.take(MAX_ERROR_MESSAGE_CHARS))
    }

    private fun optionalString(params: JsonObject, key: String): String? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw paramInvalid("$key must be a string")
    }

    private fun optionalInt(params: JsonObject, key: String): Int? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        val value = (raw as? JsonPrimitive)?.longOrNull
            ?: throw paramInvalid("$key must be a number")
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw paramInvalid("$key is out of range")
        }
        return value.toInt()
    }

    private fun optionalLong(params: JsonObject, key: String): Long? {
        val raw = params[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.longOrNull
            ?: throw paramInvalid("$key must be a number")
    }

    private fun paramInvalid(message: String): PluginHostException =
        PluginHostException("PARAM_INVALID", message)

    private companion object {
        const val MAX_MESSAGES = 200
        const val MAX_MESSAGE_CHARS = 128 * 1024
        const val MAX_MESSAGES_CHARS = 512 * 1024
        const val MAX_TOOL_CALLS = 32
        const val MAX_TOOL_CALL_ARGS_CHARS = 64 * 1024
        const val MAX_REASONING_CHARS = 64 * 1024
        const val MAX_PROVIDER_STATE_CHARS = 256 * 1024
        const val MAX_TOOLS = 64
        const val MAX_START_REQUEST_CHARS = 3 * 1024 * 1024
        const val MAX_CUSTOM_TOOL_DESCRIPTION_CHARS = 600
        const val MAX_TOOL_SCHEMA_CHARS = 64 * 1024
        const val MAX_TOOL_SCHEMAS_CHARS = 256 * 1024
        const val PLUGIN_TOOL_PREFIX = "plugin__"
        val CUSTOM_TOOL_NAME_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        val EMPTY_TOOL_SCHEMA = JsonObject(
            mapOf(
                "type" to JsonPrimitive("object"),
                "properties" to JsonObject(emptyMap())
            )
        )

        const val DEFAULT_READ_EVENTS = 100
        const val MAX_READ_EVENTS = 500
        const val MIN_READ_WAIT_MS = 0L
        const val DEFAULT_READ_WAIT_MS = 10_000L
        const val MAX_READ_WAIT_MS = 20_000L
        const val MAX_READ_CHARS = 256 * 1024

        const val MAX_TEXT_EVENT_CHARS = 16 * 1024
        const val DELTA_FLUSH_INTERVAL_MS = 50L
        const val MAX_BUFFERED_EVENTS = 1_024
        const val MAX_BUFFERED_CHARS = 2L * 1024 * 1024
        const val MAX_FINAL_CONTENT_CHARS = 256 * 1024
        const val MAX_FINAL_REASONING_CHARS = 64 * 1024
        const val MAX_FINAL_TOOL_CALLS = 32
        const val MAX_TOOL_ARGS_CHARS = 64 * 1024
        const val MAX_FINAL_TOOL_ARGS_TOTAL_CHARS = 256 * 1024
        const val MAX_STOP_DETAIL_CHARS = 4_000
        const val MAX_ERROR_MESSAGE_CHARS = 4_000
        const val MAX_ERROR_PARTIAL_CHARS = 32 * 1024
    }
}
