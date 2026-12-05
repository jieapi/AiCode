package com.aicode.feature.editor.domain.lsp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

private const val LSP_MAX_PENDING_REQUESTS = 64
private const val LSP_MAX_OUTGOING_QUEUE = 64
private const val LSP_SYNC_ENQUEUE_TIMEOUT_MS = 5_000L
private const val LSP_CANCEL_ENQUEUE_TIMEOUT_MS = 500L
private const val LSP_STOP_SYNC_BARRIER_MS = 500L
private const val LSP_INITIALIZE_TIMEOUT_MS = 15_000L
private const val LSP_COMPLETION_TIMEOUT_MS = 10_000L
private const val LSP_HOVER_TIMEOUT_MS = 5_000L
private const val LSP_DEFINITION_TIMEOUT_MS = 5_000L
private const val LSP_DIAGNOSTIC_TIMEOUT_MS = 10_000L
private const val LSP_SHUTDOWN_TIMEOUT_MS = 2_000L
private const val LSP_EXIT_GRACE_MS = 1_000L
private const val LSP_DESTROY_GRACE_MS = 500L

class LspClient private constructor(
    private val process: Process,
    private val rootUri: String,
    private val workspaceName: String,
    private val settings: JsonObject,
    private val preferPullDiagnostics: Boolean,
    private val ioDispatcher: CoroutineDispatcher
) {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val input: InputStream = BufferedInputStream(process.inputStream)
    private val output: OutputStream = BufferedOutputStream(process.outputStream)
    private val frameReader = LspFrameReader(input)
    private val outgoing = Channel<JsonObject>(capacity = LSP_MAX_OUTGOING_QUEUE)
    private val stateMutex = Mutex()
    private val finishMutex = Mutex()

    private val pendingLock = Any()
    private val pending = LinkedHashMap<Long, PendingRequest>()
    private val nextRequestId = AtomicLong(0)
    private val nextVersion = AtomicInteger(0)
    private val documents = ConcurrentHashMap<String, LspDocument>()
    private val pullResultIds = ConcurrentHashMap<String, String>()

    private val accepting = AtomicBoolean(true)
    private val stopping = AtomicBoolean(false)
    private val stopStarted = AtomicBoolean(false)
    private val transportClosed = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)

    private val diagnosticsFlow = MutableSharedFlow<LspDiagnostics>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    private val refreshFlow = MutableStateFlow(0L)
    private val refreshSequence = AtomicLong(0)
    private val termination = CompletableDeferred<Unit>()

    private var textSync = LspTextSyncOptions(openClose = false, change = LspSyncKind.None, save = false, saveIncludeText = false)

    /**
     * 服务端推送的诊断。version 可能为 null；客户端不会猜测无版本推送的新旧，
     * 调用方需按当前 URI/最新已知版本过滤，并优先使用 [pullDiagnostics]。
     */
    val diagnostics: SharedFlow<LspDiagnostics> = diagnosticsFlow.asSharedFlow()

    /** 服务端 workspace/diagnostic/refresh 的刷新序号；调用方应重新拉取诊断。 */
    val diagnosticRefresh: StateFlow<Long> = refreshFlow.asStateFlow()
    val terminated: Deferred<Unit> = termination

    var capabilities: LspCapabilities = LspCapabilities(
        completion = false,
        hover = false,
        definition = false,
        pullDiagnostics = false,
        completionTriggers = emptySet()
    )
        private set

    companion object {
        suspend fun start(
            process: Process,
            rootUri: String,
            workspaceName: String,
            initializationOptions: JsonObject? = null,
            settings: JsonObject = JsonObject(emptyMap()),
            preferPullDiagnostics: Boolean = true
        ): LspClient {
            val client = LspClient(
                process = process,
                rootUri = rootUri,
                workspaceName = workspaceName,
                settings = settings,
                preferPullDiagnostics = preferPullDiagnostics,
                ioDispatcher = Dispatchers.IO
            )
            client.launchReaders()
            return try {
                client.initialize(initializationOptions)
                client
            } catch (t: Throwable) {
                client.abortStart()
                throw t
            }
        }
    }

    suspend fun open(uri: String, languageId: String, text: String): Int {
        ensureAccepting()
        return stateMutex.withLock {
            ensureAccepting()
            val existing = documents[uri]
            if (existing != null) {
                if (textSync.openClose) {
                    enqueueForSync(
                        notificationMessage(
                            "textDocument/didClose",
                            buildJsonObject {
                                put("textDocument", buildJsonObject { put("uri", uri) })
                            }
                        )
                    )
                }
                documents.remove(uri)
                pullResultIds.remove(uri)
                cancelPendingForUri(uri, LspException("文档已重新打开: $uri"))
            }

            val version = nextDocumentVersion()
            val document = LspDocument(uri, languageId, version, text)
            documents[uri] = document
            if (textSync.openClose) {
                try {
                    enqueueForSync(
                        notificationMessage(
                            "textDocument/didOpen",
                            buildJsonObject {
                                put("textDocument", buildJsonObject {
                                    put("uri", uri)
                                    put("languageId", languageId)
                                    put("version", version)
                                    put("text", text)
                                })
                            }
                        )
                    )
                } catch (t: Throwable) {
                    documents.remove(uri)
                    throw t
                }
            }
            version
        }
    }

    suspend fun change(uri: String, text: String): Int {
        ensureAccepting()
        return stateMutex.withLock {
            ensureAccepting()
            val document = documents[uri] ?: throw LspException("文档未打开: $uri")
            if (document.text == text) return@withLock document.version

            val change = when (textSync.change) {
                LspSyncKind.Incremental -> {
                    withContext(ioDispatcher) {
                        computeIncrementalChange(document.text, text)
                            ?: fullDocumentChange(document.text, text)
                    }
                }
                LspSyncKind.Full -> LspContentChange(text, null)
                LspSyncKind.None -> null
            }

            val version = nextDocumentVersion()
            if (textSync.change != LspSyncKind.None && change != null) {
                enqueueForSync(didChangeMessage(uri, version, change)) {
                    document.text = text
                    document.version = version
                    pullResultIds.remove(uri)
                }
            } else {
                document.text = text
                document.version = version
                pullResultIds.remove(uri)
            }
            version
        }
    }

    suspend fun save(uri: String, savedText: String) {
        if (!accepting.get() || transportClosed.get()) return
        stateMutex.withLock {
            if (!accepting.get() || !textSync.save) return@withLock
            documents[uri] ?: return@withLock
            val params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                if (textSync.saveIncludeText) put("text", savedText)
            }
            enqueueForSync(notificationMessage("textDocument/didSave", params))
        }
    }

    suspend fun closeDocument(uri: String) {
        if (!accepting.get() || transportClosed.get()) return
        stateMutex.withLock {
            val document = documents.remove(uri) ?: return@withLock
            pullResultIds.remove(uri)
            try {
                if (textSync.openClose) {
                    enqueueForSync(
                        notificationMessage(
                            "textDocument/didClose",
                            buildJsonObject {
                                put("textDocument", buildJsonObject { put("uri", uri) })
                            }
                        )
                    )
                }
            } finally {
                cancelPendingForUri(uri, LspException("文档已关闭: $uri"))
            }
            document.version
        }
    }

    suspend fun complete(
        uri: String,
        position: LspPosition,
        triggerCharacter: String? = null
    ): List<LspCompletion> {
        ensureAccepting()
        requireDocument(uri)
        if (!capabilities.completion) return emptyList()
        val context = buildJsonObject {
            if (triggerCharacter.isNullOrEmpty()) {
                put("triggerKind", 1)
            } else {
                put("triggerKind", 2)
                put("triggerCharacter", triggerCharacter)
            }
        }
        val result = request(
            method = "textDocument/completion",
            params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                put("position", positionJson(position))
                put("context", context)
            },
            uri = uri,
            timeoutMs = LSP_COMPLETION_TIMEOUT_MS
        )
        return withContext(ioDispatcher) { parseCompletion(result) }
    }

    suspend fun hover(uri: String, position: LspPosition): String? {
        ensureAccepting()
        requireDocument(uri)
        if (!capabilities.hover) return null
        val result = request(
            method = "textDocument/hover",
            params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                put("position", positionJson(position))
            },
            uri = uri,
            timeoutMs = LSP_HOVER_TIMEOUT_MS
        )
        return withContext(ioDispatcher) { parseHover(result) }
    }

    suspend fun definition(uri: String, position: LspPosition): List<LspLocation> {
        ensureAccepting()
        requireDocument(uri)
        if (!capabilities.definition) return emptyList()
        val result = request(
            method = "textDocument/definition",
            params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                put("position", positionJson(position))
            },
            uri = uri,
            timeoutMs = LSP_DEFINITION_TIMEOUT_MS
        )
        return withContext(ioDispatcher) { parseLocations(result) }
    }

    suspend fun pullDiagnostics(uri: String): List<LspDiagnostic>? {
        ensureAccepting()
        requireDocument(uri)
        if (!capabilities.pullDiagnostics) return null
        val previous = pullResultIds[uri]
        val result = request(
            method = "textDocument/diagnostic",
            params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                if (previous != null) put("previousResultId", previous)
            },
            uri = uri,
            timeoutMs = LSP_DIAGNOSTIC_TIMEOUT_MS
        )
        return withContext(ioDispatcher) { parseDiagnosticReport(uri, result) }
    }

    suspend fun stop() {
        if (!stopStarted.compareAndSet(false, true)) {
            withTimeoutOrNull(
                LSP_STOP_SYNC_BARRIER_MS + LSP_SHUTDOWN_TIMEOUT_MS + LSP_EXIT_GRACE_MS +
                    2 * LSP_DESTROY_GRACE_MS + 1_000
            ) {
                termination.await()
            }
            return
        }

        withContext(NonCancellable) {
            stopping.set(true)
            accepting.set(false)

            withTimeoutOrNull(LSP_STOP_SYNC_BARRIER_MS) {
                stateMutex.withLock { }
            }

            failAllPending(LspException("LSP client 已停止"))

            if (initialized.get() && !transportClosed.get() && process.isAlive) {
                runCatching {
                    requestInternal(
                        method = "shutdown",
                        params = null,
                        uri = null,
                        timeoutMs = LSP_SHUTDOWN_TIMEOUT_MS,
                        allowStopping = true
                    )
                }
                enqueueBestEffort(notificationMessage("exit", null))
            }

            val exited = waitForProcess(LSP_EXIT_GRACE_MS)
            if (!exited) {
                runCatching { process.destroy() }
                if (!waitForProcess(LSP_DESTROY_GRACE_MS)) {
                    runCatching { process.destroyForcibly() }
                    waitForProcess(LSP_DESTROY_GRACE_MS)
                }
            }

            finishTransport(LspException("LSP client 已停止"), destroyProcess = true)
        }
    }

    private fun launchReaders() {
        scope.launch { drainStderr() }
        scope.launch { writerLoop() }
        scope.launch { readLoop() }
    }

    private suspend fun initialize(initializationOptions: JsonObject?) {
        val params = buildJsonObject {
            put("processId", JsonNull)
            put("clientInfo", buildJsonObject {
                put("name", "AiCode")
                put("version", "1")
            })
            put("rootUri", rootUri)
            put("workspaceFolders", buildJsonArray {
                add(buildJsonObject {
                    put("uri", rootUri)
                    put("name", workspaceName)
                })
            })
            put("capabilities", clientCapabilities())
            if (initializationOptions != null) put("initializationOptions", initializationOptions)
        }

        val result = requestInternal(
            method = "initialize",
            params = params,
            uri = null,
            timeoutMs = LSP_INITIALIZE_TIMEOUT_MS,
            allowStopping = false
        )
        val resultObject = result as? JsonObject
            ?: throw LspException("initialize 响应不是 JSON 对象")
        val serverCapabilities = resultObject["capabilities"] as? JsonObject
            ?: throw LspException("initialize 响应缺少 capabilities")
        val encodingElement = serverCapabilities["positionEncoding"]
        if (encodingElement != null && encodingElement !is JsonNull) {
            val encoding = encodingElement.asStringOrNull()
                ?: throw LspException("initialize capabilities.positionEncoding 不是字符串")
            if (encoding != "utf-16") {
                throw LspException("LSP server 要求不支持的 positionEncoding=$encoding，仅支持 utf-16")
            }
        }

        textSync = parseTextSync(serverCapabilities)
        val completionTriggers = (serverCapabilities["completionProvider"] as? JsonObject)
            ?.arrayOrNull("triggerCharacters")
            ?.mapNotNull { it.asStringOrNull() }
            ?.toSet()
            ?: emptySet()
        capabilities = LspCapabilities(
            completion = serverCapabilities["completionProvider"] is JsonObject,
            hover = isProviderEnabled(serverCapabilities["hoverProvider"]),
            definition = isProviderEnabled(serverCapabilities["definitionProvider"]),
            pullDiagnostics = preferPullDiagnostics && serverCapabilities["diagnosticProvider"] is JsonObject,
            completionTriggers = completionTriggers
        )
        initialized.set(true)
        enqueueMessage(notificationMessage("initialized", buildJsonObject { }))
    }

    private suspend fun abortStart() {
        withContext(NonCancellable) {
            accepting.set(false)
            failAllPending(LspException("LSP 初始化失败"))
            finishTransport(LspException("LSP 初始化失败"), destroyProcess = true)
        }
    }

    private suspend fun readLoop() {
        try {
            while (!transportClosed.get()) {
                val body = frameReader.readFrame() ?: break
                val message = decodeLspMessage(body)
                handleIncoming(message)
            }
            finishTransport(LspException("LSP server 关闭了 stdout"), destroyProcess = true)
        } catch (e: CancellationException) {
            if (!transportClosed.get() && !stopping.get()) {
                finishTransport(e, destroyProcess = true)
            }
            throw e
        } catch (t: Throwable) {
            finishTransport(t, destroyProcess = true)
        }
    }

    private suspend fun writerLoop() {
        try {
            for (message in outgoing) {
                writeLspFrame(output, message)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            if (!transportClosed.get()) {
                finishTransport(LspException("写入 LSP 消息失败", t), destroyProcess = true)
            }
        }
    }

    private suspend fun drainStderr() {
        try {
            val buffer = ByteArray(4096)
            process.errorStream.use { stream ->
                while (!transportClosed.get()) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                }
            }
        } catch (_: Exception) {
            // stderr 只排空，不记录正文，也不影响协议通道。
        }
    }

    private suspend fun handleIncoming(message: JsonObject) {
        val method = message.string("method")
        val hasId = message.containsKey("id")
        when {
            method != null && hasId -> handleServerRequest(message["id"], method, message["params"])
            method != null -> handleServerNotification(method, message["params"])
            hasId -> handleResponse(message)
            else -> Unit
        }
    }

    private fun handleResponse(message: JsonObject) {
        val id = (message["id"] as? JsonPrimitive)?.longOrNull ?: return
        val pendingRequest = synchronized(pendingLock) { pending.remove(id) } ?: return
        val error = message.objectOrNull("error")
        if (error != null) {
            val code = error.int("code")?.toString() ?: "unknown"
            val detail = error.string("message") ?: "unknown error"
            pendingRequest.reply.complete(
                LspReply.Failure(LspException("LSP ${pendingRequest.method} 失败 ($code): $detail"))
            )
        } else {
            pendingRequest.reply.complete(LspReply.Success(message["result"]))
        }
    }

    private suspend fun handleServerRequest(id: JsonElement?, method: String, params: JsonElement?) {
        when (method) {
            "workspace/configuration" -> {
                val result = try {
                    configurationResult(params)
                } catch (e: Exception) {
                    sendError(id, -32602, "Invalid workspace/configuration params: ${e.message}")
                    return
                }
                sendResponse(id, result)
            }
            "workspace/workspaceFolders" -> sendResponse(
                id,
                buildJsonArray {
                    add(buildJsonObject {
                        put("uri", rootUri)
                        put("name", workspaceName)
                    })
                }
            )
            "workspace/diagnostic/refresh" -> {
                sendResponse(id, JsonNull)
                refreshDiagnostics()
            }
            "workspace/applyEdit" -> sendResponse(
                id,
                buildJsonObject {
                    put("applied", false)
                    put("failureReason", "workspace/applyEdit is not supported")
                }
            )
            else -> sendError(id, -32601, "Method not found: $method")
        }
    }

    private suspend fun handleServerNotification(method: String, params: JsonElement?) {
        when (method) {
            "textDocument/publishDiagnostics" -> {
                val objectParams = params as? JsonObject ?: return
                val uri = objectParams.string("uri") ?: return
                if (!documents.containsKey(uri)) return
                val version = objectParams.int("version")
                val items = objectParams.arrayOrNull("diagnostics")
                    ?.mapNotNull { parseDiagnostic(it as? JsonObject) }
                    ?: emptyList()
                diagnosticsFlow.tryEmit(LspDiagnostics(uri, version, items))
            }
            "workspace/diagnostic/refresh" -> refreshDiagnostics()
            else -> Unit
        }
    }

    private fun refreshDiagnostics() {
        pullResultIds.clear()
        refreshFlow.value = refreshSequence.incrementAndGet()
    }

    private fun configurationResult(params: JsonElement?): JsonElement {
        val objectParams = params as? JsonObject
            ?: throw LspException("workspace/configuration 缺少 params")
        val items = objectParams.arrayOrNull("items")
            ?: throw LspException("workspace/configuration 缺少 items")
        return buildJsonArray {
            for (itemElement in items) {
                val item = itemElement as? JsonObject
                    ?: throw LspException("workspace/configuration item 不是对象")
                val scopeUri = item.string("scopeUri")
                if (scopeUri != null && scopeUri != rootUri && !documents.containsKey(scopeUri)) {
                    add(JsonNull)
                    continue
                }
                val section = item.string("section")
                val value = if (section.isNullOrEmpty()) {
                    settings
                } else {
                    lookupSettings(settings, section)
                }
                add(value ?: JsonNull)
            }
        }
    }

    private fun lookupSettings(root: JsonObject, section: String): JsonElement? {
        var current: JsonElement = root
        for (part in section.split('.')) {
            val currentObject = current as? JsonObject ?: return null
            current = currentObject[part] ?: return null
        }
        return current
    }

    private suspend fun sendResponse(id: JsonElement?, result: JsonElement) {
        enqueueMessage(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("result", result)
            }
        )
    }

    private suspend fun sendError(id: JsonElement?, code: Int, message: String) {
        enqueueMessage(
            buildJsonObject {
                put("jsonrpc", "2.0")
                put("id", id ?: JsonNull)
                put("error", buildJsonObject {
                    put("code", code)
                    put("message", message)
                })
            }
        )
    }

    private suspend fun request(
        method: String,
        params: JsonObject?,
        uri: String?,
        timeoutMs: Long
    ): JsonElement? {
        ensureAccepting()
        return requestInternal(method, params, uri, timeoutMs, allowStopping = false)
    }

    private suspend fun requestInternal(
        method: String,
        params: JsonObject?,
        uri: String?,
        timeoutMs: Long,
        allowStopping: Boolean
    ): JsonElement? {
        if (!allowStopping) ensureAccepting()
        val id = nextRequestId.incrementAndGet()
        val reply = CompletableDeferred<LspReply>()
        val pendingRequest = PendingRequest(id, method, uri, reply)
        synchronized(pendingLock) {
            if (pending.size >= LSP_MAX_PENDING_REQUESTS) {
                throw LspException("LSP pending 请求超过上限 $LSP_MAX_PENDING_REQUESTS")
            }
            pending[id] = pendingRequest
        }
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }

        val received = try {
            withTimeoutOrNull(timeoutMs) {
                outgoing.send(message)
                reply.await()
            }
        } catch (e: CancellationException) {
            if (removePending(id)) launchCancelRequest(id)
            throw e
        } catch (t: Throwable) {
            removePending(id)
            throw t as? LspException ?: LspException("发送 LSP 请求 $method 失败", t)
        }
        if (received == null) {
            if (removePending(id)) launchCancelRequest(id)
            throw LspException("LSP 请求 $method 在 ${timeoutMs}ms 内超时")
        }
        return when (received) {
            is LspReply.Success -> received.result
            is LspReply.Failure -> throw received.error
        }
    }

    private fun removePending(id: Long): Boolean =
        synchronized(pendingLock) { pending.remove(id) != null }

    private fun failAllPending(error: LspException) {
        val requests = synchronized(pendingLock) {
            val values = pending.values.toList()
            pending.clear()
            values
        }
        requests.forEach { it.reply.complete(LspReply.Failure(error)) }
    }

    private fun cancelPendingForUri(uri: String, error: LspException) {
        val requests = synchronized(pendingLock) {
            val values = pending.values.filter { it.uri == uri }
            values.forEach { pending.remove(it.id) }
            values
        }
        if (requests.isEmpty()) return
        requests.forEach { it.reply.complete(LspReply.Failure(error)) }
        for (request in requests) {
            enqueueBestEffort(cancelNotificationMessage(request.id))
        }
    }

    private fun launchCancelRequest(id: Long) {
        enqueueBestEffort(cancelNotificationMessage(id))
    }

    private fun cancelNotificationMessage(id: Long): JsonObject = buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", "\$/cancelRequest")
        put("params", buildJsonObject { put("id", id) })
    }

    private fun didChangeMessage(uri: String, version: Int, change: LspContentChange): JsonObject =
        notificationMessage(
            "textDocument/didChange",
            buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("uri", uri)
                    put("version", version)
                })
                putJsonArray("contentChanges") {
                    add(buildJsonObject {
                        if (change.range != null) put("range", rangeJson(change.range))
                        put("text", change.text)
                    })
                }
            }
        )

    private fun notificationMessage(method: String, params: JsonObject?): JsonObject =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }

    private suspend fun enqueueMessage(message: JsonObject) {
        if (transportClosed.get()) throw LspException("LSP 连接已关闭")
        try {
            outgoing.send(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LspException("LSP 消息入队失败", e)
        }
    }

    private suspend fun enqueueForSync(message: JsonObject, afterQueued: () -> Unit = {}) {
        if (transportClosed.get()) throw LspException("LSP 连接已关闭")
        var timedOut = false
        try {
            withContext(NonCancellable) {
                val queued = withTimeoutOrNull(LSP_SYNC_ENQUEUE_TIMEOUT_MS) {
                    outgoing.send(message)
                }
                if (queued != null) {
                    afterQueued()
                } else {
                    timedOut = true
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LspException("LSP 消息入队失败", e)
        }
        if (timedOut) {
            val error = LspException("LSP 发送队列在 ${LSP_SYNC_ENQUEUE_TIMEOUT_MS}ms 内未腾出空间")
            finishTransport(error, destroyProcess = true)
            throw error
        }
    }

    private fun enqueueBestEffort(message: JsonObject) {
        if (transportClosed.get()) return
        if (outgoing.trySend(message).isSuccess) return
        scope.launch {
            runCatching {
                withTimeoutOrNull(LSP_CANCEL_ENQUEUE_TIMEOUT_MS) { outgoing.send(message) }
            }
        }
    }

    private suspend fun finishTransport(cause: Throwable, destroyProcess: Boolean) {
        withContext(NonCancellable) {
            finishMutex.withLock {
                if (transportClosed.get()) {
                    termination.complete(Unit)
                    return@withLock
                }
                transportClosed.set(true)
                accepting.set(false)
                initialized.set(false)
                outgoing.close()
                failAllPending(
                    cause as? LspException ?: LspException("LSP 连接已关闭: ${cause.message}", cause)
                )
                if (destroyProcess && process.isAlive) {
                    runCatching { process.destroy() }
                    if (!waitForProcess(LSP_DESTROY_GRACE_MS)) {
                        runCatching { process.destroyForcibly() }
                        waitForProcess(LSP_DESTROY_GRACE_MS)
                    }
                }
                withContext(ioDispatcher) { closeStreams() }
                termination.complete(Unit)
                scope.cancel()
            }
        }
    }

    private suspend fun waitForProcess(timeoutMs: Long): Boolean = withContext(ioDispatcher) {
        runCatching {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }.getOrDefault(!process.isAlive)
    }

    private fun closeStreams() {
        runCatching { input.close() }
        runCatching { output.close() }
        runCatching { process.errorStream.close() }
    }

    private fun ensureAccepting() {
        if (!accepting.get() || transportClosed.get()) {
            throw LspException("LSP client 已关闭或正在停止")
        }
    }

    private fun requireDocument(uri: String) {
        if (!documents.containsKey(uri)) throw LspException("文档未打开: $uri")
    }

    private fun nextDocumentVersion(): Int {
        val version = nextVersion.incrementAndGet()
        if (version <= 0) throw LspException("文档版本号已耗尽")
        return version
    }

    private fun positionJson(position: LspPosition): JsonObject = buildJsonObject {
        put("line", position.line)
        put("character", position.character)
    }

    private fun rangeJson(range: LspRange): JsonObject = buildJsonObject {
        put("start", positionJson(range.start))
        put("end", positionJson(range.end))
    }

    private fun parseTextSync(serverCapabilities: JsonObject): LspTextSyncOptions {
        val sync = serverCapabilities["textDocumentSync"]
        if (sync is JsonPrimitive) {
            val kind = LspSyncKind.fromWire(sync.intOrNull)
            return LspTextSyncOptions(
                openClose = kind != LspSyncKind.None,
                change = kind,
                save = false,
                saveIncludeText = false
            )
        }
        if (sync is JsonObject) {
            val change = LspSyncKind.fromWire(sync.int("change"))
            val saveElement = sync["save"]
            val save = saveElement is JsonObject ||
                (saveElement is JsonPrimitive && saveElement.contentOrNull == "true")
            val includeText = (saveElement as? JsonObject)?.boolean("includeText") == true
            return LspTextSyncOptions(
                openClose = sync.boolean("openClose") == true,
                change = change,
                save = save,
                saveIncludeText = includeText
            )
        }
        return LspTextSyncOptions(false, LspSyncKind.None, false, false)
    }

    private fun isProviderEnabled(element: JsonElement?): Boolean = when (element) {
        null, JsonNull -> false
        is JsonPrimitive -> element.contentOrNull != "false"
        is JsonObject -> true
        is JsonArray -> false
    }

    private fun clientCapabilities(): JsonObject = buildJsonObject {
        putJsonObject("workspace") {
            put("applyEdit", false)
            put("configuration", true)
            put("workspaceFolders", true)
            putJsonObject("didChangeConfiguration") { put("dynamicRegistration", false) }
            putJsonObject("symbol") { put("dynamicRegistration", false) }
            putJsonObject("executeCommand") { put("dynamicRegistration", false) }
            putJsonObject("diagnostics") { put("refreshSupport", true) }
        }
        putJsonObject("textDocument") {
            putJsonObject("synchronization") {
                put("dynamicRegistration", false)
                put("willSave", false)
                put("willSaveWaitUntil", false)
                put("didSave", true)
            }
            putJsonObject("completion") {
                put("dynamicRegistration", false)
                put("contextSupport", true)
                putJsonObject("completionItem") {
                    put("snippetSupport", false)
                    put("insertReplaceSupport", true)
                    putJsonArray("documentationFormat") { add("plaintext") }
                }
            }
            putJsonObject("hover") {
                put("dynamicRegistration", false)
                putJsonArray("contentFormat") { add("plaintext") }
            }
            putJsonObject("definition") {
                put("dynamicRegistration", false)
                put("linkSupport", true)
            }
            putJsonObject("diagnostic") {
                put("dynamicRegistration", false)
                put("relatedDocumentSupport", false)
            }
            putJsonObject("publishDiagnostics") {
                put("versionSupport", true)
                put("relatedInformation", false)
            }
        }
        putJsonObject("general") {
            putJsonArray("positionEncodings") { add("utf-16") }
        }
    }

    private fun parseCompletion(result: JsonElement?): List<LspCompletion> {
        val root = result as? JsonObject
        val items = when (result) {
            null, JsonNull -> return emptyList()
            is JsonArray -> result
            is JsonObject -> result.arrayOrNull("items") ?: return emptyList()
            else -> return emptyList()
        }
        val defaults = root?.objectOrNull("itemDefaults")
        val defaultInsertText = defaults?.string("insertText")
        val defaultFormat = defaults?.int("insertTextFormat")
        val defaultEditRange = defaults?.get("editRange")
        val completions = ArrayList<LspCompletion>(items.size)
        for (element in items) {
            val item = element as? JsonObject ?: continue
            val label = item.string("label") ?: continue
            val insertTextFormat = item.int("insertTextFormat") ?: defaultFormat ?: 1
            if (insertTextFormat == 2) continue

            val insertText = item.string("insertText")
                ?: defaultInsertText.takeIf { item["textEdit"] == null }
            val defaultRange = (defaultEditRange as? JsonObject)?.let { parseEditRange(it) }
            val textEdit = parseCompletionTextEdit(item.objectOrNull("textEdit"))
                ?: defaultRange?.let { LspTextEdit(it, insertText ?: label) }
            val additional = item.arrayOrNull("additionalTextEdits")
                ?.mapNotNull { parseTextEdit(it as? JsonObject) }
                ?: emptyList()
            completions += LspCompletion(
                label = label,
                detail = item.string("detail"),
                insertText = insertText,
                textEdit = textEdit,
                additionalTextEdits = additional,
                sortText = item.string("sortText")
            )
        }
        return completions
    }

    private fun parseCompletionTextEdit(edit: JsonObject?): LspTextEdit? {
        if (edit == null) return null
        val newText = edit.string("newText") ?: return null
        val range = parseEditRange(edit) ?: return null
        return LspTextEdit(range, newText)
    }

    private fun parseEditRange(edit: JsonObject): LspRange? {
        return parseRange(edit)
            ?: parseRange(edit["range"] as? JsonObject)
            ?: parseRange(edit["replace"] as? JsonObject)
            ?: parseRange(edit["insert"] as? JsonObject)
    }

    private fun parseTextEdit(edit: JsonObject?): LspTextEdit? {
        if (edit == null) return null
        val newText = edit.string("newText") ?: return null
        val range = parseRange(edit["range"] as? JsonObject) ?: return null
        return LspTextEdit(range, newText)
    }

    private fun parseHover(result: JsonElement?): String? {
        val contents = (result as? JsonObject)?.get("contents") ?: return null
        val parts = when (contents) {
            is JsonPrimitive -> listOf(contents.content)
            is JsonObject -> listOfNotNull(contents.string("value"))
            is JsonArray -> contents.mapNotNull { element ->
                when (element) {
                    is JsonPrimitive -> element.content
                    is JsonObject -> element.string("value")
                    else -> null
                }
            }
        }
        return parts.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }
    }

    private fun parseLocations(result: JsonElement?): List<LspLocation> {
        val single = { element: JsonElement ->
            val objectElement = element as? JsonObject
            if (objectElement == null) null else parseLocation(objectElement)
        }
        return when (result) {
            null, JsonNull -> emptyList()
            is JsonArray -> result.mapNotNull(single)
            is JsonObject -> listOfNotNull(single(result))
            else -> emptyList()
        }
    }

    private fun parseLocation(location: JsonObject): LspLocation? {
        val uri = location.string("uri") ?: location.string("targetUri") ?: return null
        val range = parseRange(location["range"] as? JsonObject)
            ?: parseRange(location["targetSelectionRange"] as? JsonObject)
            ?: parseRange(location["targetRange"] as? JsonObject)
            ?: return null
        return LspLocation(uri, range)
    }

    private fun parseDiagnosticReport(uri: String, result: JsonElement?): List<LspDiagnostic>? {
        if (result == null || result is JsonNull) return null
        if (result is JsonArray) {
            return result.mapNotNull { parseDiagnostic(it as? JsonObject) }
        }
        val report = result as? JsonObject ?: return null
        val kind = report.string("kind")
        if (kind == "unchanged") {
            report.string("resultId")?.let { pullResultIds[uri] = it }
            return null
        }
        if (kind != null && kind != "full") return null
        val items = report.arrayOrNull("items") ?: return null
        val resultId = report.string("resultId")
        if (resultId != null) pullResultIds[uri] = resultId else pullResultIds.remove(uri)
        return items.mapNotNull { parseDiagnostic(it as? JsonObject) }
    }

    private fun parseDiagnostic(diagnostic: JsonObject?): LspDiagnostic? {
        if (diagnostic == null) return null
        val range = parseRange(diagnostic["range"] as? JsonObject) ?: return null
        val message = diagnostic.string("message") ?: return null
        val code = when (val raw = diagnostic["code"]) {
            is JsonPrimitive -> raw.content
            else -> null
        }
        return LspDiagnostic(
            range = range,
            severity = diagnostic.int("severity"),
            message = message,
            source = diagnostic.string("source"),
            code = code
        )
    }

    private fun parseRange(range: JsonObject?): LspRange? {
        if (range == null) return null
        val start = parsePosition(range["start"] as? JsonObject) ?: return null
        val end = parsePosition(range["end"] as? JsonObject) ?: return null
        return LspRange(start, end)
    }

    private fun parsePosition(position: JsonObject?): LspPosition? {
        if (position == null) return null
        val line = position.int("line") ?: return null
        val character = position.int("character") ?: return null
        if (line < 0 || character < 0) return null
        return LspPosition(line, character)
    }

    private data class LspDocument(
        val uri: String,
        val languageId: String,
        var version: Int,
        var text: String
    )

    private data class PendingRequest(
        val id: Long,
        val method: String,
        val uri: String?,
        val reply: CompletableDeferred<LspReply>
    )

    private sealed interface LspReply {
        data class Success(val result: JsonElement?) : LspReply
        data class Failure(val error: LspException) : LspReply
    }
}