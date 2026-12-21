package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.PluginDashboardRef
import com.aicode.feature.plugin.domain.PluginErrorCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** 单插件可声明的自定义面板数：面板堆在输入框上方，过多会挤占聊天区域。 */
const val MAX_DASHBOARDS_PER_PLUGIN = 2

private val DASHBOARD_REFRESH_REASONS = setOf("session", "llm", "done", "manual", "button")

internal class DashboardsManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为空列表；每项必须有局部 ID、标题与 handler；refreshOn 可选、去重。 */
    fun readDashboards(raw: JsonElement?, path: String): List<PluginDashboardRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_DASHBOARDS_PER_PLUGIN) return null.also { invalid(path) }
        val result = mutableListOf<PluginDashboardRef>()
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
            val handler = item["handler"]?.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            val refreshOn = readRefreshOn(item["refreshOn"], "$itemPath.refreshOn")
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (title == null) { invalid("$itemPath.title"); ok = false }
            if (handler == null) { invalid("$itemPath.handler"); ok = false }
            if (refreshOn == null) ok = false
            if (id != null && title != null && handler != null && refreshOn != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginDashboardRef(id = id, title = title, handler = handler, refreshOn = refreshOn)
                }
            }
        }
        return if (ok) result else null
    }

    /** 空数组表示沿用默认时机；出现未知值或重复值即无效。 */
    private fun readRefreshOn(raw: JsonElement?, path: String): List<String>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        val result = mutableListOf<String>()
        for ((index, element) in array.withIndex()) {
            val value = element.stringOrNull()?.trim()?.lowercase()
            if (value == null || value !in DASHBOARD_REFRESH_REASONS || value in result) {
                invalid("$path[$index]")
                return null
            }
            result += value
        }
        return result
    }
}
