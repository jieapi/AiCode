package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.agent.domain.session.external.ExternalSessionMessage
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatchEvent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 订阅块解析结果；[ignoredReason] 只描述结构问题，不包含消息正文。 */
sealed interface ExternalSessionWatchParseResult {
    data class Event(val event: ExternalSessionWatchEvent) : ExternalSessionWatchParseResult
    data class Ignored(val ignoredReason: String) : ExternalSessionWatchParseResult
}

/** 由宿主统一提供正文/附件解析，订阅层不复制一套 block 解析。 */
fun interface ExternalSessionMessageDecoder {
    /** 稳定 ID 缺失或结构非法时必须返回 null。 */
    fun decode(message: JsonObject): ExternalSessionMessage?
}

/**
 * 被动订阅的最小协议：
 *
 * - `readMessages` 可选返回 `watchCursor`，表示该历史快照对应的订阅起点；
 * - `watchMessages` 通过 `sessions.invoke` 二进制流返回元数据块
 *   `{"type":"upsert","message":{...},"cursor":...}`；
 * - 稳定消息 ID 是唯一合并键，`cursor` 原样保存并在重连时作为 `afterCursor` 回传。
 *
 * 未知类型、超限块与坏块返回 [ExternalSessionWatchParseResult.Ignored]，调用方只记录
 * reason 并继续读取后续事件，不把正文写进日志。
 */
object ExternalSessionWatchProtocol {

    const val METHOD = "sessions.invoke"
    const val EVENT_UPSERT = "upsert"

    /** 单个流块元数据上限，避免异常插件把整段正文塞进一次订阅事件。 */
    const val MAX_CHUNK_META_CHARS = 512 * 1024

    /** 不透明游标上限；只约束序列化长度，不解释内容。 */
    const val MAX_CURSOR_JSON_CHARS = 16 * 1024

    private val HISTORY_FALLBACK_CODES = setOf(
        "PLUGIN_IPC_UNAVAILABLE",
        "BINARY_UNSUPPORTED",
        "HANDLER_NOT_FOUND",
        "METHOD_UNKNOWN",
        "UNSUPPORTED_OPERATION",
        "PLUGIN_INACTIVE",
        "SESSION_SOURCE_NOT_FOUND",
        "SESSION_SOURCE_INVALID"
    )

    fun buildArgs(
        sourceId: String,
        sourceKey: String,
        sessionId: String,
        afterCursor: JsonElement? = null
    ): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("sourceKey", sourceKey)
        put("sessionId", sessionId)
        if (afterCursor != null && afterCursor !is JsonNull) {
            put("afterCursor", afterCursor)
        }
    }

    fun parseChunk(
        chunk: BinaryStreamChunk,
        decodeMessage: ExternalSessionMessageDecoder
    ): ExternalSessionWatchParseResult {
        if (chunk.terminal) return ExternalSessionWatchParseResult.Ignored("terminal")
        val meta = chunk.meta
        if (meta.isEmpty()) return ExternalSessionWatchParseResult.Ignored("empty")
        if (meta.toString().length > MAX_CHUNK_META_CHARS) {
            return ExternalSessionWatchParseResult.Ignored("chunk_too_large")
        }
        val type = meta["type"]?.stringValue()
            ?: return ExternalSessionWatchParseResult.Ignored("type_missing")
        if (type != EVENT_UPSERT) {
            return ExternalSessionWatchParseResult.Ignored("unsupported_type")
        }
        val rawMessage = meta["message"] as? JsonObject
            ?: return ExternalSessionWatchParseResult.Ignored("message_missing")
        val cursor = meta["cursor"]?.takeUnless { it is JsonNull }
        if (cursor != null && cursor.toString().length > MAX_CURSOR_JSON_CHARS) {
            return ExternalSessionWatchParseResult.Ignored("cursor_too_large")
        }
        val message = decodeMessage.decode(rawMessage)
            ?: return ExternalSessionWatchParseResult.Ignored("message_invalid")
        if (message.id.isBlank()) {
            return ExternalSessionWatchParseResult.Ignored("message_id_missing")
        }
        return ExternalSessionWatchParseResult.Event(
            ExternalSessionWatchEvent(message = message, cursor = cursor)
        )
    }

    /** 从 `readMessages` 响应中取订阅起点；`nextCursor` 是向前翻页游标，不能混用。 */
    fun readWatchCursor(page: JsonObject): JsonElement? =
        page["watchCursor"]
            ?.takeUnless { it is JsonNull }
            ?.takeIf { it.toString().length <= MAX_CURSOR_JSON_CHARS }

    /**
     * 这些错误说明二进制订阅在当前版本/插件上不可用，直接退回历史分页，
     * 不进入重试循环。其余断流由调用方按 [ExternalSessionWatchRetry] 退避重连。
     */
    fun shouldFallBackToHistory(error: Throwable): Boolean {
        val code = when (error) {
            is PluginIpcUnavailableException -> error.code
            is PluginProcessException -> error.code
            is PluginHostException -> error.code
            else -> return false
        }
        return code in HISTORY_FALLBACK_CODES
    }
}

/** 断流重连的有界退避；有进展时从头计数，无进展时最多重试 [MAX_FAILURES_WITHOUT_PROGRESS] 次。 */
object ExternalSessionWatchRetry {

    const val INITIAL_DELAY_MS = 1_000L
    const val MAX_DELAY_MS = 30_000L
    const val MAX_FAILURES_WITHOUT_PROGRESS = 5

    fun backoffMs(failures: Int): Long {
        if (failures <= 0) return 0L
        var delay = INITIAL_DELAY_MS
        repeat(failures - 1) {
            delay = (delay * 2).coerceAtMost(MAX_DELAY_MS)
        }
        return delay
    }
}

private fun JsonElement.stringValue(): String? =
    (this as? kotlinx.serialization.json.JsonPrimitive)
        ?.takeIf { it.isString }
        ?.let { it.content }
