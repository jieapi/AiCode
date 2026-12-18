package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginBackendConfigLocations
import com.aicode.feature.plugin.domain.PluginBackendDiscoveryModes
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginExecutionBackendCapabilitiesRef
import com.aicode.feature.plugin.domain.PluginExecutionBackendHandlersRef
import com.aicode.feature.plugin.domain.PluginExecutionBackendRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val EXECUTION_BACKEND_KEYS = setOf("id", "title", "description", "capabilities", "handlers")
private val EXECUTION_BACKEND_CAPABILITY_KEYS = setOf(
    "filesystem", "command", "terminal", "fileWatch", "portForward",
    "isRemoteEnvironment", "workspaceDiscovery", "projectConfigLocation"
)
private val EXECUTION_BACKEND_HANDLER_KEYS = setOf(
    "fs", "exec", "execStream", "execHealth", "terminal",
    "workspaceList", "workspaceCreate", "workspaceDelete", "workspaceSelect"
)
private const val MAX_EXECUTION_BACKENDS = 32

internal class ExecutionBackendsManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为空列表；每项声明插件提供的执行后端能力与 handler 映射。 */
    fun readExecutionBackends(raw: JsonElement?, path: String): List<PluginExecutionBackendRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_EXECUTION_BACKENDS) return null.also { invalid(path) }
        val result = mutableListOf<PluginExecutionBackendRef>()
        var ok = true
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                ok = false
                return@forEachIndexed
            }
            val id = item["id"]?.stringOrNull()?.takeIf { LOCAL_ID.matches(it) }
            val title = item["title"]?.let { parseLocalized(it, "$itemPath.title", MAX_NAME) }
            val descRaw = item["description"]
            val description = if (descRaw != null) {
                parseLocalized(descRaw, "$itemPath.description", MAX_DESCRIPTION)
            } else {
                LocalizedText.single("")
            }
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (title == null) { invalid("$itemPath.title"); ok = false }
            if (description == null) { ok = false }

            val caps = readExecutionBackendCapabilities(item["capabilities"], "$itemPath.capabilities")
            if (caps == null) ok = false
            val handlers = readExecutionBackendHandlers(item["handlers"], "$itemPath.handlers")
            if (handlers == null) ok = false

            if (caps != null && handlers != null) {
                if (caps.filesystem && handlers.fs == null) {
                    missing("$itemPath.handlers.fs")
                    ok = false
                }
                if (caps.command && handlers.exec == null) {
                    missing("$itemPath.handlers.exec")
                    ok = false
                }
                if (caps.terminal && handlers.terminal == null) {
                    missing("$itemPath.handlers.terminal")
                    ok = false
                }
            }

            if (ok && id != null && title != null && caps != null && handlers != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginExecutionBackendRef(
                        id = id,
                        name = title,
                        description = description ?: LocalizedText.single(""),
                        capabilities = caps,
                        handlers = handlers
                    )
                }
            }
        }
        return if (ok) result else null
    }


    private fun readExecutionBackendCapabilities(
        raw: JsonElement?,
        path: String
    ): PluginExecutionBackendCapabilitiesRef? {
        if (raw == null) return PluginExecutionBackendCapabilitiesRef()
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true

        fun readBool(key: String, default: Boolean = false): Boolean {
            val elem = obj[key] ?: return default
            val value = (elem as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
            if (value == null) {
                invalid("$path.$key")
                ok = false
                return false
            }
            return value
        }

        val filesystem = readBool("filesystem", true)
        val command = readBool("command", true)
        val terminal = readBool("terminal")
        val fileWatch = readBool("fileWatch")
        val portForward = readBool("portForward")
        val isRemoteEnvironment = readBool("isRemoteEnvironment", true)

        val discovery = when (val elem = obj["workspaceDiscovery"]) {
            null -> PluginBackendDiscoveryModes.SCAN
            else -> elem.stringOrNull()
                ?.takeIf { it in PluginBackendDiscoveryModes.ALL }
                ?: run { invalid("$path.workspaceDiscovery"); ok = false; PluginBackendDiscoveryModes.SCAN }
        }
        val configLocation = when (val elem = obj["projectConfigLocation"]) {
            null -> PluginBackendConfigLocations.APP_PRIVATE_DIR
            else -> elem.stringOrNull()
                ?.takeIf { it in PluginBackendConfigLocations.ALL }
                ?: run { invalid("$path.projectConfigLocation"); ok = false; PluginBackendConfigLocations.APP_PRIVATE_DIR }
        }

        if (isRemoteEnvironment && configLocation == PluginBackendConfigLocations.WORKSPACE_DIR) {
            invalid("$path.projectConfigLocation")
            ok = false
        }
        if (fileWatch) {
            invalid("$path.fileWatch")
            ok = false
        }
        if (portForward) {
            invalid("$path.portForward")
            ok = false
        }

        return if (ok) {
            PluginExecutionBackendCapabilitiesRef(
                filesystem = filesystem,
                command = command,
                terminal = terminal,
                fileWatch = fileWatch,
                portForward = portForward,
                isRemoteEnvironment = isRemoteEnvironment,
                workspaceDiscovery = discovery,
                projectConfigLocation = configLocation
            )
        } else null
    }


    private fun readExecutionBackendHandlers(
        raw: JsonElement?,
        path: String
    ): PluginExecutionBackendHandlersRef? {
        if (raw == null) {
            missing(path)
            return null
        }
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        var ok = true

        fun readHandler(key: String): String? {
            val elem = obj[key] ?: return null
            val value = elem.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            if (value == null) {
                invalid("$path.$key")
                ok = false
            }
            return value
        }

        val fs = readHandler("fs")
        val exec = readHandler("exec")
        val execStream = readHandler("execStream")
        val execHealth = readHandler("execHealth")
        val terminal = readHandler("terminal")
        val workspaceList = readHandler("workspaceList")
        val workspaceCreate = readHandler("workspaceCreate")
        val workspaceDelete = readHandler("workspaceDelete")
        val workspaceSelect = readHandler("workspaceSelect")

        return if (ok) {
            PluginExecutionBackendHandlersRef(
                fs = fs,
                exec = exec,
                execStream = execStream,
                execHealth = execHealth,
                terminal = terminal,
                workspaceList = workspaceList,
                workspaceCreate = workspaceCreate,
                workspaceDelete = workspaceDelete,
                workspaceSelect = workspaceSelect
            )
        } else null
    }
}
