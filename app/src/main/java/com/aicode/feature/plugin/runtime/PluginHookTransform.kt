package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.hook.ToolDelegation as AgentToolDelegation
import com.aicode.feature.plugin.domain.PluginHook
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 插件运行时内部沿用原名称引用 agent 侧的 hook 结果类型，定义见 `agent/domain/hook/HookResults.kt`。 */
typealias ToolBeforeHookResult = com.aicode.feature.agent.domain.hook.ToolBeforeHookResult

typealias ToolDelegateDescriptor = com.aicode.feature.agent.domain.hook.ToolDelegateDescriptor

typealias ToolAfterHookResult = com.aicode.feature.agent.domain.hook.ToolAfterHookResult

typealias PermissionReviewDecision = com.aicode.feature.agent.domain.hook.PermissionReviewDecision

typealias PermissionReviewHookResult = com.aicode.feature.agent.domain.hook.PermissionReviewHookResult

/** 插件侧的委托凭据：携带目标 hook 与绑定的运行身份，由 [PluginHookDispatcher.executeDelegatedTool] 还原后执行。 */
data class ToolDelegation internal constructor(
    val hook: PluginHook,
    val version: String,
    val handler: String,
    val runId: String,
    val callId: String,
    val toolName: String,
    val executionId: String
) : AgentToolDelegation {
    override val pluginId: String get() = hook.pluginId
}

/** `agent.http.before` 返回的受限变更；字段为 null 表示不修改。 */
data class HttpRequestHookResult(
    val url: String? = null,
    val headers: Map<String, String>? = null,
    val body: String? = null
)

/** `chat.message.display` 的一条结构化还原；[token] 是原始正文中的完整占位符。 */
data class ChatDisplayReplacement(val token: String, val text: String)

/**
 * 校验可写 hook 的返回值。只接受白名单字段，字段格式不对就整条丢弃，
 * 由调用方保持原值继续；插件不能借返回值改状态码、图片附件或工具名。
 */
object PluginHookTransform {
    const val MAX_JSON_CHARS = 256 * 1024
    const val MAX_REASON_CHARS = 500
    const val MAX_HTTP_URL_CHARS = 4096
    const val MAX_HTTP_HEADERS = 64
    const val MAX_HTTP_HEADER_VALUE_CHARS = 8192
    const val MAX_HTTP_BODY_BYTES = 4 * 1024 * 1024

    /** `chat.message.display` 的输入与输出上限；超过上限保持原文，避免把大段正文送进插件或卡住聊天。 */
    const val MAX_CHAT_DISPLAY_CHARS = 32 * 1024

    /** 单个插件一次返回的结构化还原条数上限，避免无界数组占用与重复提案。 */
    const val MAX_CHAT_DISPLAY_REPLACEMENTS = 256

    /**
     * 宿主约定的还原占位符：`{{AICODE_REDACT:<pluginId>:<opaqueId>}}`。
     * pluginId 与清单 ID 同规则；opaqueId 为 1-64 位 ASCII 字母、数字、下划线或连字符。
     */
    private val CHAT_DISPLAY_TOKEN = Regex(
        "\\{\\{AICODE_REDACT:((?:dev-)?[a-z][a-z0-9-]{0,31}\\.[a-z][a-z0-9-]{0,31}):[A-Za-z0-9_-]{1,64}\\}\\}"
    )

    private val HEADER_NAME = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
    private val FORBIDDEN_HEADERS = setOf(
        "host", "content-length", "transfer-encoding", "connection", "expect", "upgrade"
    )

    fun parseBefore(result: JsonElement): ToolBeforeHookResult? {
        val obj = result as? JsonObject ?: return null
        val decision = obj.stringField("decision") ?: run {
            if (obj.containsKey("decision")) return null
            null
        }
        if (decision != null && decision != "allow" && decision != "deny") return null
        val reason = obj.stringField("reason") ?: run {
            if (obj.containsKey("reason")) return null
            null
        }
        val arguments = if (obj.containsKey("arguments")) {
            val value = obj["arguments"] as? JsonObject ?: return null
            if (value.toString().length > MAX_JSON_CHARS) return null
            value
        } else {
            null
        }
        val delegate = if (obj.containsKey("delegate")) {
            val value = obj["delegate"] as? JsonObject ?: return null
            val handler = value.stringField("handler") ?: return null
            if (handler.isBlank() || handler.length > 256 || handler.any { it.isISOControl() }) return null
            if (value.keys != setOf("handler")) return null
            ToolDelegateDescriptor(handler)
        } else null
        return ToolBeforeHookResult(
            denied = decision == "deny",
            denyReason = reason?.trim()?.take(MAX_REASON_CHARS)?.takeIf { it.isNotEmpty() },
            arguments = arguments,
            delegate = delegate
        )
    }

    fun parseAfter(result: JsonElement): ToolAfterHookResult? {
        val obj = result as? JsonObject ?: return null
        if (!obj.containsKey("data")) return ToolAfterHookResult()
        val data = obj["data"] ?: return null
        if (data.toString().length > MAX_JSON_CHARS) return null
        return ToolAfterHookResult(data)
    }

    fun parseHttp(result: JsonElement): HttpRequestHookResult? {
        val obj = result as? JsonObject ?: return null
        val url = obj.stringField("url") ?: run {
            if (obj.containsKey("url")) return null
            null
        }
        if (url != null && url.length > MAX_HTTP_URL_CHARS) return null

        val headers = if (obj.containsKey("headers")) {
            val raw = obj["headers"] as? JsonObject ?: return null
            if (raw.size > MAX_HTTP_HEADERS) return null
            val resultHeaders = LinkedHashMap<String, String>()
            for ((name, value) in raw) {
                if (!HEADER_NAME.matches(name) || name.lowercase() in FORBIDDEN_HEADERS) return null
                val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                if (text.length > MAX_HTTP_HEADER_VALUE_CHARS) return null
                if (text.any { it == '\r' || it == '\n' || it.isISOControl() }) return null
                resultHeaders[name] = text
            }
            resultHeaders
        } else {
            null
        }

        val body = obj.stringField("body") ?: run {
            if (obj.containsKey("body")) return null
            null
        }
        if (body != null) {
            if (body.toByteArray(Charsets.UTF_8).size > MAX_HTTP_BODY_BYTES) return null
            if (runCatching { Json.parseToJsonElement(body) }.getOrNull() !is JsonObject) return null
        }

        return HttpRequestHookResult(url = url, headers = headers, body = body)
    }

    fun parseReview(result: JsonElement): PermissionReviewHookResult? {
        val obj = result as? JsonObject ?: return null
        val decisionText = obj.stringField("decision") ?: run {
            if (obj.containsKey("decision")) return null
            null
        }
        val decision = when (decisionText) {
            null, "pass" -> PermissionReviewDecision.PASS
            "allow" -> PermissionReviewDecision.ALLOW
            "deny" -> PermissionReviewDecision.DENY
            else -> return null
        }
        val reason = obj.stringField("reason") ?: run {
            if (obj.containsKey("reason")) return null
            null
        }
        return PermissionReviewHookResult(
            decision = decision,
            reason = reason?.trim()?.take(MAX_REASON_CHARS)?.takeIf { it.isNotEmpty() }
        )
    }

    /**
     * `chat.message.display` 的返回值：只接受有界、纯文本的 `replacements` 数组。
     * 逐条校验 token 格式、替换文本与控制字符，并要求单插件替换文本合计不超过 32 KiB 字符；
     * `logs` 等额外字段一律忽略，不会进入宿主日志。
     */
    fun parseChatDisplay(result: JsonElement): List<ChatDisplayReplacement>? {
        val obj = result as? JsonObject ?: return null
        if (!obj.containsKey("replacements")) return null
        return parseChatDisplayReplacements(obj["replacements"])
    }

    private fun parseChatDisplayReplacements(element: JsonElement?): List<ChatDisplayReplacement>? {
        val array = element as? JsonArray ?: return null
        if (array.size > MAX_CHAT_DISPLAY_REPLACEMENTS) return null
        val parsed = ArrayList<ChatDisplayReplacement>(array.size)
        var totalChars = 0
        for (entry in array) {
            val item = entry as? JsonObject ?: return null
            val token = item.stringField("token") ?: return null
            if (chatDisplayTokenOwner(token) == null) return null
            val value = item.stringField("text") ?: return null
            if (!isPlainChatDisplayText(value)) return null
            totalChars += value.length
            if (totalChars > MAX_CHAT_DISPLAY_CHARS) return null
            parsed += ChatDisplayReplacement(token, value)
        }
        return parsed
    }

    /** 合法占位符的 owner pluginId；格式不完整或不在约定范围内时为 null。 */
    fun chatDisplayTokenOwner(token: String): String? =
        CHAT_DISPLAY_TOKEN.matchEntire(token)?.groupValues?.get(1)

    /** 原文中出现过的合法占位符 owner 集合；用于多选时只调用相关插件。 */
    fun chatDisplayTokenOwners(text: String): Set<String> {
        val owners = LinkedHashSet<String>()
        for (match in CHAT_DISPLAY_TOKEN.findAll(text)) {
            owners += match.groupValues[1]
        }
        return owners
    }

    /**
     * 只对原始正文做一次扫描并替换其中出现的 map 键；替换文本里即使含占位符也不会再次展开。
     * 没有任何实际替换或结果超过上限时返回 null，由调用方保持原文。
     */
    fun applyChatDisplayReplacements(text: String, replacements: Map<String, String>): String? {
        if (replacements.isEmpty()) return null
        val output = StringBuilder(text.length)
        var last = 0
        var replaced = false
        for (match in CHAT_DISPLAY_TOKEN.findAll(text)) {
            val replacement = replacements[match.value] ?: continue
            output.append(text, last, match.range.first)
            output.append(replacement)
            last = match.range.last + 1
            replaced = true
            if (output.length > MAX_CHAT_DISPLAY_CHARS) return null
        }
        if (!replaced) return null
        output.append(text, last, text.length)
        if (output.length > MAX_CHAT_DISPLAY_CHARS) return null
        return output.toString()
    }

    private fun isPlainChatDisplayText(text: String): Boolean {
        if (text.length > MAX_CHAT_DISPLAY_CHARS) return false
        return text.none { char ->
            char == '\u0000' || (char.isISOControl() && char != '\n' && char != '\r' && char != '\t')
        }
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
