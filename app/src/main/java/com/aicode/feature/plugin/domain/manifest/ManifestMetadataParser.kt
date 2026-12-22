package com.aicode.feature.plugin.domain.manifest

import com.aicode.core.plugin.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.SemVer
import com.aicode.feature.plugin.domain.SemVerRange
import java.net.URI
import java.net.URISyntaxException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

private val TOP_LEVEL_KEYS = setOf(
    // 仅给编辑器（JSON Schema）用，宿主不解析其内容。
    "\$schema",
    "manifestVersion", "id", "name", "version", "publisher", "repository",
    "description", "license", "engines", "runtime", "contributes", "configPage", "icon"
)
private val ENGINE_KEYS = setOf("pluginApi")
private val PUBLISHER = Regex("^[a-z][a-z0-9-]{0,31}$")
private val BUILTIN_ICON = Regex("^[a-z][a-z0-9-]{0,31}$")
internal const val MAX_LICENSE = 100
private const val MAX_REPOSITORY = 300

internal class ManifestMetadataParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    fun readManifestVersion(obj: JsonObject): Int? {
        val raw = obj["manifestVersion"] ?: return null.also { missing("manifestVersion") }
        val value = (raw as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: return null.also { invalid("manifestVersion") }
        if (value != 1) {
            err(PluginErrorCode.UNSUPPORTED_MANIFEST_VERSION, value.toString())
            return null
        }
        return value
    }


    fun readPluginId(obj: JsonObject): String? {
        val raw = obj["id"] ?: return null.also { missing("id") }
        val id = raw.stringOrNull()
        if (id == null || !PLUGIN_ID.matches(id) || id.startsWith(DEVELOPMENT_ID_PREFIX)) return null.also { invalid("id") }
        return id
    }


    fun readPublisher(obj: JsonObject, id: String?): String? {
        val raw = obj["publisher"] ?: return null.also { missing("publisher") }
        val publisher = raw.stringOrNull()
        if (publisher == null || !PUBLISHER.matches(publisher)) return null.also { invalid("publisher") }
        // 发布者必须与插件 ID 的第一段一致，避免展示的发布者与 ID 命名空间不符
        if (id != null && id.substringBefore('.') != publisher) return null.also { invalid("publisher") }
        return publisher
    }


    fun readVersion(obj: JsonObject): SemVer? {
        val raw = obj["version"] ?: return null.also { missing("version") }
        return raw.stringOrNull()?.let { SemVer.parse(it) } ?: null.also { invalid("version") }
    }

    /** 可选插件图标：内置标识符，或以 `.png` / `.webp` 结尾的包内相对路径。 */
    fun readIcon(obj: JsonObject): String? {
        val raw = obj["icon"] ?: return null
        val text = raw.stringOrNull()?.trim()
        if (text.isNullOrEmpty()) return null.also { invalid("icon") }
        if (isIconFilePath(text)) {
            return if (isSafeRelativePath(text)) text else null.also { invalid("icon") }
        }
        // 不支持的图片后缀（如 .svg / .jpg）在这里明确拒绝，不静默当作内置图标名
        return if (BUILTIN_ICON.matches(text)) text else null.also { invalid("icon") }
    }

    fun readText(obj: JsonObject, key: String, maxLength: Int): String? {
        val raw = obj[key] ?: return null.also { missing(key) }
        val text = raw.stringOrNull()?.trim()
        if (text.isNullOrEmpty() || text.length > maxLength || hasControlChars(text)) {
            return null.also { invalid(key) }
        }
        return text
    }

    fun readRepository(obj: JsonObject): String? {
        val text = readText(obj, "repository", MAX_REPOSITORY) ?: return null
        val uri = try {
            URI(text)
        } catch (e: URISyntaxException) {
            return null.also { invalid("repository") }
        }
        val valid = uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.trim('/').isNotEmpty()
        return if (valid) text else null.also { invalid("repository") }
    }

    fun readLocalized(
        obj: JsonObject,
        key: String,
        maxLength: Int,
        allowNewlines: Boolean = false
    ): LocalizedText? {
        val raw = obj[key] ?: return null.also { missing(key) }
        return parseLocalized(raw, key, maxLength, allowNewlines)
    }

    /** 返回 pluginApi 范围原文。 */
    fun readEngines(obj: JsonObject): String? {
        val raw = obj["engines"] ?: return null.also { missing("engines") }
        val engines = raw as? JsonObject ?: return null.also { invalid("engines") }

        val apiText = engines["pluginApi"]?.stringOrNull()?.trim()
        if (apiText == null) {
            if (engines["pluginApi"] == null) missing("engines.pluginApi") else invalid("engines.pluginApi")
            return null
        }
        val apiRange = SemVerRange.parse(apiText) ?: return null.also { invalid("engines.pluginApi") }
        if (!apiRange.matches(hostApi)) {
            err(PluginErrorCode.API_INCOMPATIBLE, apiText)
            return null
        }
        return apiText
    }
}
