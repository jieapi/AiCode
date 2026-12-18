package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginUiEntryRef
import com.aicode.feature.plugin.domain.PluginUiEntryWhenRef
import com.aicode.feature.plugin.domain.PluginUiSlots
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private val UI_ENTRY_KEYS = setOf("id", "slot", "title", "page", "handler", "confirm", "icon", "when")
private val UI_ENTRY_WHEN_KEYS = setOf("extensions", "filenames")

internal class UiEntriesManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为空列表；每项必须有局部 ID、标题、已知槽位，以及 page / handler 二者之一。 */
    fun readUiEntries(raw: JsonElement?, path: String): List<PluginUiEntryRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_IDS_PER_TYPE) return null.also { invalid(path) }
        val result = mutableListOf<PluginUiEntryRef>()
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
            val slot = item["slot"]?.stringOrNull()?.takeIf { it in PluginUiSlots.ALL }
            val page = item["page"]?.stringOrNull()
            val handlerRaw = item["handler"]?.stringOrNull()
            val handler = handlerRaw?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            val confirmRaw = item["confirm"]
            val confirm = if (confirmRaw != null) (confirmRaw as? JsonPrimitive)?.booleanOrNull else false
            val icon = item["icon"]?.stringOrNull()?.trim() ?: "book"
            val whenFilter = if (item["when"] != null) {
                readUiEntryWhen(item["when"], "$itemPath.when") ?: run { ok = false; null }
            } else null
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (title == null) { invalid("$itemPath.title"); ok = false }
            if (slot == null) { invalid("$itemPath.slot"); ok = false }
            if (page != null && (!isSafeRelativePath(page) ||
                    !(page.endsWith(".html", ignoreCase = true) || page.endsWith(".htm", ignoreCase = true)))
            ) {
                invalid("$itemPath.page")
                ok = false
            }
            if (handlerRaw != null && handler == null) { invalid("$itemPath.handler"); ok = false }
            if (confirmRaw != null && confirm == null) { invalid("$itemPath.confirm"); ok = false }
            if (slot != null) {
                if (slot in PluginUiSlots.DATA_ONLY) {
                    // 数据选项由宿主渲染开关，不接受页面、动作或确认框。
                    if (page != null) { invalid("$itemPath.page"); ok = false }
                    if (handlerRaw != null) { invalid("$itemPath.handler"); ok = false }
                    if (confirmRaw != null) { invalid("$itemPath.confirm"); ok = false }
                    if (result.count { it.slot == slot } >= 1) { invalid("$itemPath.slot"); ok = false }
                } else {
                    val kinds = listOfNotNull(page, handler)
                    if (kinds.size != 1) { invalid(itemPath); ok = false }
                    if (confirm == true && handler == null) { invalid("$itemPath.confirm"); ok = false }
                    if (slot in PluginUiSlots.ACTION_ONLY && page != null) {
                        invalid("$itemPath.page")
                        ok = false
                    }
                    if (PluginUiSlots.isSettingsSlot(slot) && handler != null) {
                        invalid("$itemPath.slot")
                        ok = false
                    }
                    if (result.count { it.slot == slot } >= PluginUiSlots.MAX_ENTRIES_PER_PLUGIN) {
                        invalid("$itemPath.slot")
                        ok = false
                    }
                }
            }
            if (icon.isEmpty() || icon.length > 32) {
                invalid("$itemPath.icon")
                ok = false
            }
            if (whenFilter != null && slot != PluginUiSlots.EDITOR_SELECTION_MENU) {
                invalid("$itemPath.when")
                ok = false
            }
            if (ok && id != null && title != null && slot != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginUiEntryRef(
                        id = id,
                        slot = slot,
                        title = title,
                        page = page,
                        handler = handler,
                        confirm = confirm == true,
                        icon = icon,
                        whenFilter = whenFilter
                    )
                }
            }
        }
        return if (ok) result else null
    }

    /** `when` 仅允许编辑器选区菜单使用；扩展名/文件名至少一个。 */
    private fun readUiEntryWhen(raw: JsonElement?, path: String): PluginUiEntryWhenRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        val extensions = readLanguageList(
            obj["extensions"], "$path.extensions", FILE_EXTENSION, MAX_LANGUAGE_EXTENSIONS, lowercase = true
        )
        val filenames = readLanguageList(
            obj["filenames"], "$path.filenames", FILE_NAME, MAX_LANGUAGE_FILENAMES, lowercase = false
        )
        if (extensions == null || filenames == null) return null
        if (extensions.isEmpty() && filenames.isEmpty()) return null.also { invalid(path) }
        return PluginUiEntryWhenRef(extensions, filenames)
    }
}
