package com.aicode.feature.agent.domain.mcp

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.mcp.auth.WwwAuthenticateParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * MCP「HTTP+SSE」旧版传输（2024-11-05 规范，用于只提供 SSE 的服务端）。
 *
 * 与 [StreamableHttpTransport] 的单端点 POST 不同：
 * 1. `GET <endpoint>` 建立长连接事件流（`Accept: text/event-stream`）；
 * 2. 服务端先下发 `event: endpoint`，`data` 是后续发消息的 URL（可能为相对路径）；
 * 3. 每条 JSON-RPC 消息 `POST` 到该 URL（通常返回 202），响应以 `event: message`
 *    的形式从第 1 步的事件流推回，按 id 路由到在途请求。
 *
 * 与 [StdioTransport] 一样支持并发请求（pending 表 + id 配对），但 server 主动发来的
 * 请求/通知当前不支持，记录后忽略。事件流断开时所有在途请求以异常收尾，避免永久挂起。
 */
class HttpSseTransport(
    private val endpoint: String,
    private val client: OkHttpClient,
    private val extraHeaders: Map<String, String> = emptyMap(),
    private val authorizationProvider: (() -> String?)? = null,
    private val json: Json = DEFAULT_JSON
) : McpTransport {

    private companion object {
        const val TAG = "McpSseTransport"

        /** 等待服务端下发 endpoint 事件的上限：超过说明连的不是旧版 SSE 端点。 */
        const val CONNECT_TIMEOUT_MS = 30_000L

        /** 单次请求等待响应的上限：工具调用可能较慢，与 stdio 保持一致。 */
        const val REQUEST_TIMEOUT_MS = 120_000L

        val JSON_MEDIA = "application/json".toMediaType()

        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        val DEFAULT_JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startMutex = Mutex()
    private val idCounter = AtomicLong(0)

    /** 已发出、等待响应的请求：id → 待完成的响应。 */
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonRpcResponse>>()

    @Volatile private var eventStreamCall: Call? = null
    @Volatile private var postUrl: String? = null
    @Volatile private var startError: Throwable? = null
    @Volatile private var closed = false
    private var startDeferred: CompletableDeferred<String>? = null

    override suspend fun request(method: String, params: JsonObject?): JsonRpcResponse {
        val id = idCounter.incrementAndGet()
        val payload = JsonRpcRequest(id = id, method = method, params = params)
        val deferred = CompletableDeferred<JsonRpcResponse>()
        pending[id] = deferred
        FileLogger.d(TAG, "→ [$method] id=$id")

        try {
            post(json.encodeToString(JsonRpcRequest.serializer(), payload), ensureEndpoint(), method)
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }

        val response = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { deferred.await() }
        if (response == null) {
            pending.remove(id)
            throw McpException(message = "$method 等待 SSE 响应超时（${REQUEST_TIMEOUT_MS}ms）")
        }
        response.error?.let {
            throw McpException(rpcCode = it.code, message = "$method 返回错误 [${it.code}] ${it.message}")
        }
        return response
    }

    override suspend fun notify(method: String, params: JsonObject?) {
        val payload = JsonRpcNotification(method = method, params = params)
        FileLogger.d(TAG, "→ notify [$method]")
        runCatching { post(json.encodeToString(JsonRpcNotification.serializer(), payload), ensureEndpoint(), method) }
            .onFailure { FileLogger.w(TAG, "发送通知 $method 失败: ${it.message}") }
    }

    override fun close() {
        if (closed) return
        closed = true
        FileLogger.i(TAG, "关闭 SSE 传输")
        runCatching { eventStreamCall?.cancel() }
        startDeferred?.cancel()
        startDeferred = null
        failAllPending("SSE 连接已关闭")
        scope.cancel()
    }

    /**
     * 惰性建立事件流并等待 endpoint 事件；成功后缓存 postUrl，后续请求直接复用。
     * 用 [startMutex] 串行化，避免并发请求重复建立连接。
     */
    private suspend fun ensureEndpoint(): String = startMutex.withLock {
        postUrl?.let { return@withLock it }
        if (closed) throw McpException(message = "SSE 传输已关闭")
        startError?.let { throw it }

        val deferred = CompletableDeferred<String>()
        startDeferred = deferred
        openEventStream()

        val url = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { deferred.await() }
        if (url == null) {
            val error = McpException(message = "SSE 连接超时：未收到 endpoint 事件")
            startError = error
            runCatching { eventStreamCall?.cancel() }
            throw error
        }
        url
    }

    private fun openEventStream() {
        scope.launch {
            try {
                val request = Request.Builder()
                    .url(endpoint)
                    .headers(buildHeaders("text/event-stream"))
                    .get()
                    .build()
                val call = client.newCall(request)
                eventStreamCall = call
                call.execute().use { resp ->
                    if (resp.code == 401) {
                        throw McpAuthRequiredException(WwwAuthenticateParser.parse(resp.header("WWW-Authenticate")))
                    }
                    if (!resp.isSuccessful) {
                        throw McpException(message = "SSE 连接返回 HTTP ${resp.code}: ${resp.message}")
                    }
                    val reader = resp.body?.charStream()?.buffered()
                        ?: throw McpException(message = "SSE 响应体为空")
                    FileLogger.i(TAG, "SSE 事件流已建立: $endpoint")
                    while (!closed) {
                        val event = readSseEvent(reader) ?: break
                        handleEvent(event)
                    }
                }
                if (!closed) failAllPending("server 关闭了 SSE 事件流")
            } catch (e: Exception) {
                if (closed) return@launch
                FileLogger.w(TAG, "SSE 事件流异常结束: ${e.message}")
                startError = e
                startDeferred?.completeExceptionally(e)
                startDeferred = null
                failAllPending("SSE 事件流中断: ${e.message}")
            }
        }
    }

    private fun handleEvent(event: SseEvent) {
        val data = event.data.trim()
        if (data.isEmpty()) return

        val isEndpointEvent = event.type.equals("endpoint", ignoreCase = true) ||
            (postUrl == null && !event.type.equals("message", ignoreCase = true) && !data.startsWith("{"))
        if (isEndpointEvent) {
            val base = endpoint.toHttpUrlOrNull()
                ?: throw McpException(message = "MCP server url 非法: $endpoint")
            val resolved = base.resolve(data)
                ?: throw McpException(message = "SSE endpoint 事件地址非法: $data")
            postUrl = resolved.toString()
            FileLogger.i(TAG, "收到 SSE endpoint: $postUrl")
            startDeferred?.complete(postUrl!!)
            startDeferred = null
            return
        }

        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: return
        // 带 method 的是 server→client 的请求/通知（如 sampling/roots），当前不支持，忽略。
        if (obj.containsKey("method")) {
            FileLogger.d(TAG, "忽略 server 主动消息: ${obj["method"]}")
            return
        }
        val response = runCatching {
            json.decodeFromJsonElement(JsonRpcResponse.serializer(), obj)
        }.getOrNull()
        val id = response?.id ?: return
        val deferred = pending.remove(id)
        if (deferred == null) {
            FileLogger.w(TAG, "收到无匹配请求的响应 id=$id")
        } else {
            deferred.complete(response)
        }
    }

    private suspend fun post(bodyJson: String, url: String, method: String) = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .headers(buildHeaders("application/json, text/event-stream"))
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(request).execute().use { resp ->
            if (resp.code == 401) {
                throw McpAuthRequiredException(WwwAuthenticateParser.parse(resp.header("WWW-Authenticate")))
            }
            if (!resp.isSuccessful) {
                throw McpException(message = "HTTP ${resp.code} 发送 $method 失败: ${resp.message}")
            }
        }
    }

    private fun buildHeaders(accept: String): Headers = Headers.Builder().apply {
        add("Accept", accept)
        // 用户显式配了 Authorization 时优先，不覆盖。
        val hasExplicitAuth = extraHeaders.keys.any { it.equals("Authorization", ignoreCase = true) }
        if (!hasExplicitAuth) {
            authorizationProvider?.invoke()?.takeIf { it.isNotBlank() }?.let { add("Authorization", "Bearer $it") }
        }
        extraHeaders.forEach { (k, v) -> add(k, v) }
    }.build()

    /** 让所有在途请求以异常收尾（事件流断开 / 关闭时调用），避免调用方永久挂起。 */
    private fun failAllPending(reason: String) {
        pending.keys.toList().forEach { id ->
            pending.remove(id)?.completeExceptionally(McpException(message = reason))
        }
    }
}
