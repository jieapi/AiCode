package com.aicode.feature.plugin.domain.manifest

import com.aicode.core.plugin.LocalizedText
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginLanguageContributionReader
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.SemVer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal val PLUGIN_ID = Regex("^[a-z][a-z0-9-]{0,31}\\.[a-z][a-z0-9-]{0,31}$")
internal const val DEVELOPMENT_ID_PREFIX = "dev-"
internal val LOCAL_ID = Regex("^[A-Za-z][A-Za-z0-9_-]{0,63}$")
internal val HANDLER_NAME = Regex("^[A-Za-z][A-Za-z0-9_.-]{0,63}$")
internal val FILE_EXTENSION = Regex("^[a-z0-9_+-]{1,20}$")
internal val FILE_NAME = Regex("^[A-Za-z0-9_.+-]{1,64}$")

internal const val MAX_NAME = 80
internal const val MAX_DESCRIPTION = 600
internal const val MAX_IDS_PER_TYPE = 64
internal const val MAX_LANGUAGE_EXTENSIONS = 16
internal const val MAX_LANGUAGE_FILENAMES = 16

private val LANGUAGE_TAG = Regex("^[a-z]{2,3}(-[a-z0-9]{2,8})*$")
private const val MAX_LOCALES = 16

internal class ManifestReaderContext(val hostApi: SemVer) {
    val errors = mutableListOf<PluginError>()

    fun err(code: PluginErrorCode, detail: String = "") {
        errors += PluginError(code, detail)
    }

    fun missing(path: String) = err(PluginErrorCode.FIELD_MISSING, path)

    fun invalid(path: String) = err(PluginErrorCode.FIELD_INVALID, path)

    val languageContributions = PluginLanguageContributionReader(
        localId = LOCAL_ID,
        maxName = MAX_NAME,
        onError = { code, detail -> err(code, detail) },
        parseLocalized = { raw, path, maxLength, allowNewlines ->
            parseLocalized(raw, path, maxLength, allowNewlines)
        },
        readExtensions = { raw, path, lowercase, trim ->
            readLanguageList(raw, path, FILE_EXTENSION, MAX_LANGUAGE_EXTENSIONS, lowercase, trim)
        },
        readFilenames = { raw, path, lowercase, trim ->
            readLanguageList(raw, path, FILE_NAME, MAX_LANGUAGE_FILENAMES, lowercase, trim)
        }
    )

    fun parseLocalized(
        raw: JsonElement,
        path: String,
        maxLength: Int,
        allowNewlines: Boolean = false
    ): LocalizedText? {
        fun validText(text: String?): String? = text?.trim()?.takeIf {
            it.isNotEmpty() && it.length <= maxLength && !hasControlChars(it, allowNewlines)
        }

        raw.stringOrNull()?.let { single ->
            val text = validText(single) ?: return null.also { invalid(path) }
            return LocalizedText.single(text)
        }
        val map = raw as? JsonObject ?: return null.also { invalid(path) }
        if (map.isEmpty() || map.size > MAX_LOCALES) return null.also { invalid(path) }
        val values = LinkedHashMap<String, String>()
        for ((tag, element) in map) {
            val normalized = LocalizedText.normalize(tag)
            val tagOk = normalized == LocalizedText.DEFAULT_KEY || LANGUAGE_TAG.matches(normalized)
            val text = validText(element.stringOrNull())
            if (!tagOk || text == null || values.put(normalized, text) != null) {
                return null.also { invalid("$path.$tag") }
            }
        }
        return LocalizedText(values)
    }

    /** extensions / filenames 的公共校验：小写扩展名或精确文件名，去重且有数量上限。 */
    fun readLanguageList(
        raw: JsonElement?,
        path: String,
        pattern: Regex,
        maxItems: Int,
        lowercase: Boolean,
        trim: Boolean = true
    ): List<String>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > maxItems) return null.also { invalid(path) }
        val result = mutableListOf<String>()
        var ok = true
        array.forEachIndexed { index, element ->
            val value = element.stringOrNull()?.let { if (trim) it.trim() else it }
                ?.let { if (lowercase) it.lowercase() else it }
            if (value == null || !pattern.matches(value) || value in result) {
                invalid("$path[$index]")
                ok = false
            } else {
                result += value
            }
        }
        return if (ok) result else null
    }
}

internal fun JsonElement.stringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun hasControlChars(text: String, allowNewlines: Boolean = false) =
    text.any { it.isISOControl() && !(allowNewlines && it == '\n') }

/** 各贡献类型解析器的公共基类：共享错误上报、本地化文本与通用校验。 */
internal abstract class ManifestSectionParser(protected val ctx: ManifestReaderContext) {
    protected val hostApi: SemVer get() = ctx.hostApi

    protected fun err(code: PluginErrorCode, detail: String = "") = ctx.err(code, detail)

    protected fun missing(path: String) = ctx.missing(path)

    protected fun invalid(path: String) = ctx.invalid(path)

    protected fun parseLocalized(
        raw: JsonElement,
        path: String,
        maxLength: Int,
        allowNewlines: Boolean = false
    ): LocalizedText? = ctx.parseLocalized(raw, path, maxLength, allowNewlines)

    protected fun readLanguageList(
        raw: JsonElement?,
        path: String,
        pattern: Regex,
        maxItems: Int,
        lowercase: Boolean,
        trim: Boolean = true
    ): List<String>? = ctx.readLanguageList(raw, path, pattern, maxItems, lowercase, trim)

    protected fun isSafeRelativePath(path: String) = PluginManifestParser.isSafeRelativePath(path)

    protected fun isIconFilePath(value: String) = PluginManifestParser.isIconFilePath(value)
}
