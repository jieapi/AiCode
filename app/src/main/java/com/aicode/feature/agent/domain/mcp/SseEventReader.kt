package com.aicode.feature.agent.domain.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.BufferedReader

/**
 * 一个 SSE 事件：`event:` 字段类型（省略时按规范为 null，调用方视作 `message`）与
 * 所有 `data:` 行按换行拼接后的负载。
 */
internal data class SseEvent(
    val type: String?,
    val data: String
)

/**
 * 从 SSE 流中读取下一个完整事件，读到流末尾返回 null。
 *
 * 只处理协议必需字段：`event:`、`data:`；`id:` / `retry:` 与以 `:` 开头的注释行忽略
 * （本传输一问一答，不需要断线重放）。字段值按规范去掉冒号后的一个可选空格。
 */
internal fun readSseEvent(reader: BufferedReader): SseEvent? {
    var type: String? = null
    val data = StringBuilder()

    while (true) {
        val line = reader.readLine()
            ?: return if (type != null || data.isNotEmpty()) SseEvent(type, data.toString()) else null
        if (line.isEmpty()) {
            if (type != null || data.isNotEmpty()) return SseEvent(type, data.toString())
            continue
        }
        when {
            line.startsWith(":") -> Unit
            line.startsWith("event:") -> type = line.removePrefix("event:").removeSingleLeadingSpace()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.removePrefix("data:").removeSingleLeadingSpace())
            }
        }
    }
}

private fun String.removeSingleLeadingSpace(): String =
    if (startsWith(" ")) substring(1) else this

/**
 * 从 Streamable HTTP 的 SSE 响应中取出 JSON-RPC 响应负载。
 *
 * 部分服务端会先下发一条 `data` 为空的保活事件，直接取第一条 data 会拿到空串；
 * 这里跳过空负载与服务端主动通知（带 `method`），返回第一条形如响应对象的 data。
 */
internal fun readJsonRpcSseResponse(reader: BufferedReader, json: Json): String? {
    while (true) {
        val event = readSseEvent(reader) ?: return null
        val data = event.data.trim()
        if (data.isEmpty()) continue
        val obj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: continue
        if (obj.containsKey("method")) continue
        return data
    }
}
