package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.PluginDependencyRef
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginRuntimeRef
import com.aicode.feature.plugin.domain.PluginRuntimeTypes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

private val RUNTIME_KEYS = setOf("type", "entry", "command", "dependencies", "resident")
private val RUNTIME_DEPENDENCY_KEYS = setOf("tool", "file")
private const val MAX_COMMAND_PARTS = 16
private const val MAX_COMMAND_PART_CHARS = 200

internal class RuntimeManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为纯声明式包；存在时必须指定运行时类型、包内入口与可选命令/依赖。 */
    fun readRuntime(obj: JsonObject): PluginRuntimeRef? {
        val raw = obj["runtime"] ?: return null
        val runtime = raw as? JsonObject ?: return null.also { invalid("runtime") }
        val type = runtime["type"]?.stringOrNull()?.trim()
        if (type == null) {
            if (runtime["type"] == null) missing("runtime.type") else invalid("runtime.type")
            return null
        }
        if (type !in PluginRuntimeTypes.ALL) {
            err(PluginErrorCode.UNSUPPORTED_CONTRIBUTION, "runtime.type")
            return null
        }
        val entry = runtime["entry"]?.stringOrNull()?.trim()
        if (entry == null) {
            if (runtime["entry"] == null) missing("runtime.entry") else invalid("runtime.entry")
            return null
        }
        if (!isSafeRelativePath(entry) || !entryMatchesType(entry, type)) {
            invalid("runtime.entry")
            return null
        }
        val command = readCommand(runtime["command"])
        val dependencies = readDependencies(runtime["dependencies"])
        if (command == null && runtime["command"] != null) return null
        if (dependencies == null && runtime["dependencies"] != null) return null
        val resident = when (val raw = runtime["resident"]) {
            null -> false
            else -> (raw as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                ?: return null.also { invalid("runtime.resident") }
        }
        return PluginRuntimeRef(type, entry, command, dependencies, resident)
    }


    private fun entryMatchesType(entry: String, type: String): Boolean = when (type) {
        PluginRuntimeTypes.JAVASCRIPT ->
            entry.endsWith(".js", true) || entry.endsWith(".mjs", true) || entry.endsWith(".cjs", true)
        PluginRuntimeTypes.PYTHON -> entry.endsWith(".py", true)
        else -> false
    }

    /** 命令数组直接交给 execve，不经 shell；限制长度并禁止绝对路径与控制字符。 */
    private fun readCommand(raw: JsonElement?): List<String>? {
        if (raw == null) return null
        val array = raw as? JsonArray ?: return null.also { invalid("runtime.command") }
        if (array.isEmpty() || array.size > MAX_COMMAND_PARTS) {
            return null.also { invalid("runtime.command") }
        }
        val parts = array.map { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        }
        if (parts.any { part ->
                part == null || part.isEmpty() || part.length > MAX_COMMAND_PART_CHARS ||
                    part.any { it.isISOControl() } || part.startsWith('/') || part.contains("..")
            }
        ) {
            invalid("runtime.command")
            return null
        }
        return parts.filterNotNull()
    }

    private fun readDependencies(raw: JsonElement?): PluginDependencyRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid("runtime.dependencies") }
        val tool = obj["tool"]?.stringOrNull()?.trim()
        val file = obj["file"]?.stringOrNull()?.trim()
        if (tool != "npm" && tool != "pip") {
            err(PluginErrorCode.UNSUPPORTED_CONTRIBUTION, "runtime.dependencies.tool")
            return null
        }
        if (file == null || !isSafeRelativePath(file) || !file.endsWith(
                if (tool == "npm") ".json" else ".txt",
                ignoreCase = true
            )
        ) {
            invalid("runtime.dependencies.file")
            return null
        }
        return PluginDependencyRef(tool, file)
    }
}
