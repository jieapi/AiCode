package com.aicode.feature.agent.domain.mcp

import com.aicode.core.util.FileLogger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 纯 MCP 配置解析器：从 `{"mcpServers": {...}}` 文本解析出 server 列表。
 * 用户配置与插件包内的 MCP 文件共用同一套解析规则，避免两套行为漂移。
 */
object McpConfigParser {
    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 解析失败（根不是 JSON 对象，或 mcpServers 不是对象）返回 null，调用方不得据此写回；合法的空配置返回空列表。 */
    fun parseOrNull(raw: String, logTag: String = "McpConfig"): List<McpServerConfig>? {
        val root = runCatching { JSON.parseToJsonElement(raw).jsonObject }.getOrElse {
            FileLogger.w(logTag, "MCP 配置 JSON 解析失败: ${it.message}")
            return null
        }
        val servers = root["mcpServers"] ?: return emptyList()
        if (servers !is JsonObject) {
            FileLogger.w(logTag, "MCP 配置的 mcpServers 不是对象，已拒绝解析")
            return null
        }
        return parseServers(servers, logTag)
    }

    fun parse(raw: String, logTag: String = "McpConfig"): List<McpServerConfig> =
        parseOrNull(raw, logTag) ?: emptyList()

    /** 单个 server 字段不合法只跳过它，不影响其余 server。 */
    private fun parseServers(servers: JsonObject, logTag: String): List<McpServerConfig> =
        servers.mapNotNull { (name, element) ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val enabled = (obj["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true

            val command = (obj["command"] as? JsonPrimitive)?.contentOrNull
            val url = (obj["url"] as? JsonPrimitive)?.contentOrNull

            val disabledTools = (obj["disabledTools"] as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.contentOrNull
            }?.toSet() ?: emptySet()

            when {
                !command.isNullOrBlank() -> {
                    val args = (obj["args"] as? JsonArray)?.mapNotNull {
                        (it as? JsonPrimitive)?.contentOrNull
                    } ?: emptyList()
                    val env = (obj["env"] as? JsonObject)?.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
                    }?.toMap() ?: emptyMap()
                    McpServerConfig(
                        name = name,
                        command = command,
                        args = args,
                        env = env,
                        enabled = enabled,
                        disabledTools = disabledTools
                    )
                }
                !url.isNullOrBlank() -> {
                    // 常见客户端配置用 "type": "sse" 标记旧版双端点传输；其余写法一律按 Streamable HTTP。
                    val type = when ((obj["type"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()) {
                        "sse" -> McpTransportType.SSE
                        else -> McpTransportType.STREAMABLE_HTTP
                    }
                    val headers = (obj["headers"] as? JsonObject)?.mapNotNull { (k, v) ->
                        (v as? JsonPrimitive)?.contentOrNull?.let { k to it }
                    }?.toMap() ?: emptyMap()
                    val auth = (obj["auth"] as? JsonObject)?.let { authObj ->
                        McpAuthConfig(
                            type = (authObj["type"] as? JsonPrimitive)?.contentOrNull ?: McpAuthConfig.TYPE_OAUTH,
                            clientId = (authObj["clientId"] as? JsonPrimitive)?.contentOrNull,
                            authServer = (authObj["authServer"] as? JsonPrimitive)?.contentOrNull,
                            scopes = (authObj["scopes"] as? JsonArray)?.mapNotNull {
                                (it as? JsonPrimitive)?.contentOrNull
                            }
                        )
                    }
                    McpServerConfig(
                        name = name,
                        url = url,
                        type = type,
                        headers = headers,
                        enabled = enabled,
                        disabledTools = disabledTools,
                        auth = auth
                    )
                }
                else -> {
                    FileLogger.i(logTag, "跳过无法识别的 MCP server（缺 url/command）: $name")
                    null
                }
            }
        }
}
