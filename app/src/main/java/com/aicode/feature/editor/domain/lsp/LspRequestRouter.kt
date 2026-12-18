package com.aicode.feature.editor.domain.lsp

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

private const val LSP_MAX_PENDING_REQUESTS = 64
private const val LSP_CANCEL_ENQUEUE_TIMEOUT_MS = 500L

internal interface LspRouterHost {
    fun ensureAccepting()
    fun hasDocument(uri: String): Boolean
    fun isTransportClosed(): Boolean
    fun refreshDiagnostics()
    fun publishDiagnostics(uri: String, version: Int?, items: List<LspDiagnostic>)
}

internal class LspRequestRouter(
    private val rootUri: String,
    private val workspaceName: String,
    private val settings: JsonObject,
    private val outgoing: Channel<JsonObject>,
    private val scope: CoroutineScope,
    private val host: LspRouterHost
) {

    private val pendingLock = Any()
    private val pending = LinkedHashMap<Long, PendingRequest>()
    private val nextRequestId = AtomicLong(0)

    suspend fun handleIncoming(message: JsonObject) {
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
                host.refreshDiagnostics()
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
                if (!host.hasDocument(uri)) return
                val version = objectParams.int("version")
                val items = objectParams.arrayOrNull("diagnostics")
                    ?.mapNotNull { LspDiagnosticsParser.parseDiagnostic(it as? JsonObject) }
                    ?: emptyList()
                host.publishDiagnostics(uri, version, items)
            }
            "workspace/diagnostic/refresh" -> host.refreshDiagnostics()
            else -> Unit
        }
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
                if (scopeUri != null && scopeUri != rootUri && !host.hasDocument(scopeUri)) {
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

    suspend fun request(
        method: String,
        params: JsonObject?,
        uri: String?,
        timeoutMs: Long
    ): JsonElement? {
        host.ensureAccepting()
        return requestInternal(method, params, uri, timeoutMs, allowStopping = false)
    }

    suspend fun requestInternal(
        method: String,
        params: JsonObject?,
        uri: String?,
        timeoutMs: Long,
        allowStopping: Boolean
    ): JsonElement? {
        if (!allowStopping) host.ensureAccepting()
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

    fun failAllPending(error: LspException) {
        val requests = synchronized(pendingLock) {
            val values = pending.values.toList()
            pending.clear()
            values
        }
        requests.forEach { it.reply.complete(LspReply.Failure(error)) }
    }

    fun cancelPendingForUri(uri: String, error: LspException) {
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

    suspend fun enqueueMessage(message: JsonObject) {
        if (host.isTransportClosed()) throw LspException("LSP 连接已关闭")
        try {
            outgoing.send(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw LspException("LSP 消息入队失败", e)
        }
    }

    fun enqueueBestEffort(message: JsonObject) {
        if (host.isTransportClosed()) return
        if (outgoing.trySend(message).isSuccess) return
        scope.launch {
            runCatching {
                withTimeoutOrNull(LSP_CANCEL_ENQUEUE_TIMEOUT_MS) { outgoing.send(message) }
            }
        }
    }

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

internal fun notificationMessage(method: String, params: JsonObject?): JsonObject =
    buildJsonObject {
        put("jsonrpc", "2.0")
        put("method", method)
        if (params != null) put("params", params)
    }

internal fun parseCompletion(result: JsonElement?): List<LspCompletion> {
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

internal fun parseHover(result: JsonElement?): String? {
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

internal fun parseLocations(result: JsonElement?): List<LspLocation> {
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

internal fun parseRange(range: JsonObject?): LspRange? {
    if (range == null) return null
    val start = parsePosition(range["start"] as? JsonObject) ?: return null
    val end = parsePosition(range["end"] as? JsonObject) ?: return null
    return LspRange(start, end)
}

internal fun parsePosition(position: JsonObject?): LspPosition? {
    if (position == null) return null
    val line = position.int("line") ?: return null
    val character = position.int("character") ?: return null
    if (line < 0 || character < 0) return null
    return LspPosition(line, character)
}
