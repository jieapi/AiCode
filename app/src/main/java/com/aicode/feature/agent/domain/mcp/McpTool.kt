package com.aicode.feature.agent.domain.mcp

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolCapability
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.security.MessageDigest

/**
 * 把一个 MCP server 工具适配成应用内的 [AgentTool]，注册进 ToolRegistry 后即可被 Agent 循环复用。
 *
 * 关键点：
 * - [toJsonSchema] 覆写为透传 server 的原始 inputSchema（转成普通 Kotlin 类型供 Gson 序列化），
 *   绕过受限的 ParameterType 枚举——MCP 工具可以有任意复杂的入参 schema。
 * - 对模型暴露的 [name] 做命名空间化（`mcp__server__tool`）并清洗成 function-calling 合法字符，
 *   避免多个 server 工具重名；真正调用时用原始 [remoteName] 走 tools/call。
 */
class McpTool(
    private val client: McpClient,
    private val descriptor: McpToolDescriptor
) : AgentTool() {

    companion object {
        private const val TAG = "McpTool"
        private const val NAME_PREFIX = "mcp"

        /**
         * 拼接命名空间名并清洗成 function-calling 合法字符（^[a-zA-Z0-9_-]{1,64}$）。
         * 只能按 ASCII 判定——[Char.isLetterOrDigit] 会把中文等 Unicode 字母当成合法字符放行。
         */
        internal fun buildNamespacedName(server: String, tool: String): String {
            val raw = "${NAME_PREFIX}__${sanitize(server)}__${sanitize(tool)}"
            if (raw.length <= 64) return raw

            val hash = sha1(raw).take(8)
            val suffix = "__$hash"
            return raw.take(64 - suffix.length).trimEnd('_', '-') + suffix
        }

        private fun sanitize(s: String): String = s.map {
            if (it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-') it else '_'
        }.joinToString("")

        private fun sha1(value: String): String {
            val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    /** server 上的原始工具名，tools/call 必须用它。 */
    val remoteName: String = descriptor.name

    override val name: String = buildNamespacedName(client.serverName, descriptor.name)

    override val description: String =
        descriptor.description ?: "MCP 工具 ${descriptor.name}（来自 ${client.serverName}）"
    override val capabilities = setOf(ToolCapability.EXTERNAL_TOOL)

    // 所有 MCP 工具统一走工具权限：默认需审核，可「始终允许」记忆（见 ToolPermissionPolicyEngine）。
    override val permissionPolicy = ToolPermissionPolicy.ASK

    // MCP 工具直接用原始 schema，不走 parameters 这条路；保留空 map 满足基类契约。
    override val parameters: Map<String, ToolParameter> = emptyMap()

    /** 透传 server 的 inputSchema；缺失时回退为空对象 schema。 */
    override fun toJsonSchema(): Map<String, Any> {
        val schema = descriptor.inputSchema
        if (schema == null || schema.isEmpty()) {
            return mapOf("type" to "object", "properties" to emptyMap<String, Any>())
        }
        @Suppress("UNCHECKED_CAST")
        return (jsonElementToAny(schema) as? Map<String, Any>)
            ?: mapOf("type" to "object", "properties" to emptyMap<String, Any>())
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        workspaceMismatchReason()?.let { return ToolResult.Error(it, "WORKSPACE_MISMATCH") }
        return try {
            FileLogger.d(TAG, "调用 MCP 工具 $name (remote=$remoteName) args=${args.keys}")
            val call = client.callTool(remoteName, JsonObject(args))
            if (call.isError) {
                ToolResult.Error(call.text)
            } else {
                ToolResult.Success(JsonPrimitive(call.text))
            }
        } catch (e: McpException) {
            FileLogger.e(TAG, "MCP 工具调用失败: $name", e)
            ToolResult.Error("MCP 工具执行失败：${e.message}")
        } catch (e: Exception) {
            FileLogger.e(TAG, "MCP 工具调用异常: $name", e)
            ToolResult.Error("MCP 工具执行异常：${e.message}")
        }
    }

    /** 工具被调用时展示的权限请求，提供清晰的 MCP 工具上下文。 */
    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "确认调用 MCP 工具",
            summary = "AI 请求调用 MCP 工具「$remoteName」（服务 $serverName）",
            details = "MCP 工具：$remoteName\n服务：$serverName\n参数：$argsPreview",
            argsPreview = argsPreview
        )
    }

    private val serverName: String get() = client.serverName

    /**
     * 前台调用没有绑定，保持原有全局 MCP 语义；后台绑定运行时只允许调用与绑定工作区/后端
     * 完全一致的连接，否则 fail closed，避免 UI 切到别的项目后同名工具操作错项目。
     */
    private fun workspaceMismatchReason(): String? {
        val binding = BackendExecutionContext.binding() ?: return null
        val workspace = binding.workspace
            ?: return "MCP 工具需要已绑定的工作区，已拒绝在后台执行"
        if (binding.instanceId != client.backendInstanceId) {
            return "MCP 工具所属执行环境与当前会话不一致，已拒绝执行"
        }
        val owner = client.workspacePath
            ?: return "MCP 工具缺少工作区归属，已拒绝在后台执行"
        if (owner.trimEnd('/') != workspace.path.trimEnd('/')) {
            return "MCP 工具属于其他工作区，已拒绝在当前会话执行"
        }
        return null
    }

    /** kotlinx JsonElement → 普通 Kotlin 类型（Map/List/String/Number/Boolean/null），供 Gson 正确序列化。 */
    private fun jsonElementToAny(element: JsonElement): Any? = when (element) {
        is JsonObject -> element.mapValues { (_, v) -> jsonElementToAny(v) }
        is JsonArray -> element.map { jsonElementToAny(it) }
        is JsonNull -> null
        is JsonPrimitive -> when {
            element.isString -> element.content
            element.booleanOrNull != null -> element.booleanOrNull
            element.longOrNull != null -> element.longOrNull
            element.doubleOrNull != null -> element.doubleOrNull
            else -> element.content
        }
    }
}
