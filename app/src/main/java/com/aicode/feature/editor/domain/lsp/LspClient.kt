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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private const val LSP_MAX_OUTGOING_QUEUE = 64
private const val LSP_SYNC_ENQUEUE_TIMEOUT_MS = 5_000L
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
    private val router = LspRequestRouter(
        rootUri = rootUri,
        workspaceName = workspaceName,
        settings = settings,
        outgoing = outgoing,
        scope = scope,
        host = object : LspRouterHost {
            override fun ensureAccepting() = this@LspClient.ensureAccepting()
            override fun hasDocument(uri: String) = documents.containsKey(uri)
            override fun isTransportClosed() = transportClosed.get()
            override fun refreshDiagnostics() = this@LspClient.refreshDiagnostics()
            override fun publishDiagnostics(uri: String, version: Int?, items: List<LspDiagnostic>) {
                diagnosticsFlow.tryEmit(LspDiagnostics(uri, version, items))
            }
        }
    )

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
                router.cancelPendingForUri(uri, LspException("文档已重新打开: $uri"))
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
                router.cancelPendingForUri(uri, LspException("文档已关闭: $uri"))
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
        val result = router.request(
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
        val result = router.request(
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
        val result = router.request(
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
        val result = router.request(
            method = "textDocument/diagnostic",
            params = buildJsonObject {
                put("textDocument", buildJsonObject { put("uri", uri) })
                if (previous != null) put("previousResultId", previous)
            },
            uri = uri,
            timeoutMs = LSP_DIAGNOSTIC_TIMEOUT_MS
        )
        return withContext(ioDispatcher) { LspDiagnosticsParser.parseDiagnosticReport(uri, result, pullResultIds) }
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

            router.failAllPending(LspException("LSP client 已停止"))

            if (initialized.get() && !transportClosed.get() && process.isAlive) {
                runCatching {
                    router.requestInternal(
                        method = "shutdown",
                        params = null,
                        uri = null,
                        timeoutMs = LSP_SHUTDOWN_TIMEOUT_MS,
                        allowStopping = true
                    )
                }
                router.enqueueBestEffort(notificationMessage("exit", null))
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
        val params = LspCapabilityNegotiator.initializeParams(
            rootUri = rootUri,
            workspaceName = workspaceName,
            initializationOptions = initializationOptions
        )
        val result = router.requestInternal(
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
        val negotiated = LspCapabilityNegotiator.negotiate(serverCapabilities, preferPullDiagnostics)
        textSync = negotiated.textSync
        capabilities = negotiated.capabilities
        initialized.set(true)
        router.enqueueMessage(notificationMessage("initialized", buildJsonObject { }))
    }

    private suspend fun abortStart() {
        withContext(NonCancellable) {
            accepting.set(false)
            router.failAllPending(LspException("LSP 初始化失败"))
            finishTransport(LspException("LSP 初始化失败"), destroyProcess = true)
        }
    }

    private suspend fun readLoop() {
        try {
            while (!transportClosed.get()) {
                val body = frameReader.readFrame() ?: break
                val message = decodeLspMessage(body)
                router.handleIncoming(message)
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

    private fun refreshDiagnostics() {
        pullResultIds.clear()
        refreshFlow.value = refreshSequence.incrementAndGet()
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
                router.failAllPending(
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

    private data class LspDocument(
        val uri: String,
        val languageId: String,
        var version: Int,
        var text: String
    )
}