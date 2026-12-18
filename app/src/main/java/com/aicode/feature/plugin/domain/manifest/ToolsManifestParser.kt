package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginToolRef
import com.aicode.feature.plugin.domain.PluginWorkspaceToolRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

private val TOOL_KEYS = setOf("id", "title", "description", "inputSchema", "handler")
private val WORKSPACE_TOOL_KEYS = setOf("id", "title", "description", "icon", "category", "pageFile")
private const val MAX_WORKSPACE_TOOL_ICON = 32
private const val MAX_WORKSPACE_TOOL_CATEGORY = 32

internal class ToolsManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    fun readTools(raw: JsonElement?, path: String): List<PluginToolRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_IDS_PER_TYPE) return null.also { invalid(path) }
        val result = mutableListOf<PluginToolRef>()
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val item = element as? JsonObject
            if (item == null) {
                invalid(itemPath)
                return@forEachIndexed
            }
            val id = item["id"]?.stringOrNull()?.takeIf { LOCAL_ID.matches(it) }
            val titleRaw = item["title"]
            val title = if (titleRaw != null) parseLocalized(titleRaw, "$itemPath.title", MAX_NAME) else null
            val descRaw = item["description"]
            val description = if (descRaw != null) {
                parseLocalized(descRaw, "$itemPath.description", MAX_DESCRIPTION)
            } else {
                LocalizedText.single("")
            }
            val inputSchema = item["inputSchema"]?.stringOrNull()
            val handler = item["handler"]?.stringOrNull()?.trim()
            var valid = true
            if (id == null) { invalid("$itemPath.id"); valid = false }
            if (title == null) { invalid("$itemPath.title"); valid = false }
            if (inputSchema == null || !isSafeRelativePath(inputSchema) || !inputSchema.endsWith(".json", ignoreCase = true)) {
                invalid("$itemPath.inputSchema")
                valid = false
            }
            if (handler == null || !HANDLER_NAME.matches(handler)) {
                invalid("$itemPath.handler")
                valid = false
            }
            if (description == null) {
                invalid("$itemPath.description")
                valid = false
            }
            if (valid && id != null && title != null && inputSchema != null && handler != null && description != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                } else {
                    result += PluginToolRef(
                        id = id,
                        title = title,
                        description = description,
                        inputSchema = inputSchema,
                        handler = handler
                    )
                }
            }
        }
        return result
    }

    fun readWorkspaceTools(raw: JsonElement?, path: String): List<PluginWorkspaceToolRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_IDS_PER_TYPE) return null.also { invalid(path) }
        val result = mutableListOf<PluginWorkspaceToolRef>()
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
            val titleRaw = item["title"]
            val title = if (titleRaw != null) parseLocalized(titleRaw, "$itemPath.title", MAX_NAME) else null
            val descRaw = item["description"]
            val description = if (descRaw != null) parseLocalized(descRaw, "$itemPath.description", MAX_DESCRIPTION) ?: LocalizedText.single("") else LocalizedText.single("")
            var icon = "play"
            val iconRaw = item["icon"]
            if (iconRaw != null) {
                val text = readWorkspaceToolLabel(iconRaw, "$itemPath.icon", MAX_WORKSPACE_TOOL_ICON)
                if (text == null) {
                    ok = false
                } else {
                    icon = text
                }
            }
            var category = "通用"
            val categoryRaw = item["category"]
            if (categoryRaw != null) {
                val text = readWorkspaceToolLabel(categoryRaw, "$itemPath.category", MAX_WORKSPACE_TOOL_CATEGORY)
                if (text == null) {
                    ok = false
                } else {
                    category = text
                }
            }
            val pageFile = item["pageFile"]?.stringOrNull()
            val isHtmlPage = pageFile != null && (
                pageFile.endsWith(".html", ignoreCase = true) ||
                    pageFile.endsWith(".htm", ignoreCase = true)
                )
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (title == null) { invalid("$itemPath.title"); ok = false }
            if (pageFile == null || !isSafeRelativePath(pageFile) || !isHtmlPage) {
                invalid("$itemPath.pageFile")
                ok = false
            }
            if (id != null && title != null && pageFile != null && ok) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginWorkspaceToolRef(
                        id = id,
                        title = title,
                        description = description,
                        icon = icon,
                        category = category,
                        pageFile = pageFile
                    )
                }
            }
        }
        return if (ok) result else null
    }

    /** workspaceTools 的 icon/category 是短标签：非空、有长度上限、不含控制字符。 */
    private fun readWorkspaceToolLabel(raw: JsonElement, path: String, maxLength: Int): String? {
        val text = raw.stringOrNull()?.trim()
        if (text.isNullOrEmpty() || text.length > maxLength || hasControlChars(text)) {
            invalid(path)
            return null
        }
        return text
    }
}
