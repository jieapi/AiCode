package com.aicode.feature.plugin.presentation

import android.content.Context
import com.aicode.R
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginTextEdit
import com.aicode.core.plugin.PluginUiActionResult
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginLog
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 槽位动作执行器：复核插件仍启用后调用 runtime 的 `ui.invoke`，把返回的 edits 解析成宿主模型。
 * handler 可返回 `{message}` 与可选的 `edits`；edits 交给调用方按编辑器会话校验后应用。
 * 返回 `type: "AdaptiveCard"` 的对象时整体作为 [PluginUiActionResult.card] 交给宿主弹层渲染。
 *
 * 不持有协程作用域：动作经 [scope] 参数在调用方作用域执行。
 */
class PluginUiActionRunner @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: PluginManager,
    private val pluginRuntimeManager: PluginRuntimeManager
) {
    /**
     * [extraArgs] 追加到 handler 参数：卡片弹层的 submit 回调用它传 `action` 与 `formValues`。
     */
    fun runAction(
        entry: PluginUiEntry,
        entryContext: PluginEntryContext,
        scope: CoroutineScope,
        extraArgs: JsonObject = JsonObject(emptyMap()),
        onResult: (PluginUiActionResult) -> Unit
    ) {
        val handler = entry.handler ?: return
        scope.launch {
            val result = try {
                val plugin = manager.plugins.value.firstOrNull { it.id == entry.pluginId && it.isActive }
                    ?: throw IllegalStateException(context.getString(R.string.plugin_tool_not_authorized))
                val runtime = plugin.content.runtime
                    ?: throw IllegalStateException(context.getString(R.string.plugin_runtime_failed))
                val raw = withContext(Dispatchers.IO) {
                    pluginRuntimeManager.invoke(
                        pluginId = plugin.id,
                        version = plugin.record.version,
                        runtime = runtime,
                        handler = handler,
                        args = buildJsonObject {
                            put("entryId", entry.localId)
                            put("slot", entry.slot)
                            entryContext.sessionId?.let { put("sessionId", it) }
                            entryContext.path?.let { put("path", it) }
                            entryContext.isDirectory?.let { put("isDirectory", it) }
                            entryContext.selection?.let { put("selection", it) }
                            entryContext.language?.let { put("language", it) }
                            entryContext.lineStart?.let { put("lineStart", it) }
                            entryContext.lineEnd?.let { put("lineEnd", it) }
                            entryContext.startColumn?.let { put("startColumn", it) }
                            entryContext.endColumn?.let { put("endColumn", it) }
                            entryContext.selectionTruncated.takeIf { it }?.let { put("selectionTruncated", true) }
                            entryContext.documentText?.let { put("documentText", it) }
                            entryContext.documentTruncated.takeIf { it }?.let { put("documentTruncated", true) }
                            entryContext.lineCount?.let { put("lineCount", it) }
                            put("dirty", entryContext.dirty)
                            entryContext.editorSessionId?.let { put("editorSessionId", it) }
                            entryContext.documentVersion?.let { put("documentVersion", it) }
                            entryContext.dashboardContext?.let { put("context", it) }
                            extraArgs.forEach { (key, value) -> put(key, value) }
                        },
                        method = "ui.invoke",
                        timeoutMs = ACTION_TIMEOUT_MS
                    )
                }
                val obj = raw as? JsonObject
                val card = obj?.adaptiveCardOrNull() ?: obj?.get("card")?.let { it as? JsonObject }?.adaptiveCardOrNull()
                val edits = parsePluginUiEdits(raw)
                if (edits == null) {
                    PluginUiActionResult(message = context.getString(R.string.plugin_action_invalid_edits))
                } else {
                    PluginUiActionResult(
                        message = obj?.get("message")
                            ?.let { (it as? JsonPrimitive)?.contentOrNull },
                        edits = edits,
                        card = card
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PluginLog.w(entry.pluginId, "插件槽位动作失败: ${entry.localId}", e)
                PluginUiActionResult(message = e.message ?: context.getString(R.string.plugin_runtime_failed))
            }
            onResult(result)
        }
    }

    private companion object {
        const val ACTION_TIMEOUT_MS = 30_000L
    }
}

/** 返回 null 表示声明了 edits 但结构不合法；字段缺失视为没有修改。 */
internal fun parsePluginUiEdits(result: Any?): List<PluginTextEdit>? {
    val obj = result as? JsonObject ?: return emptyList()
    val raw = obj["edits"] ?: return emptyList()
    if (raw is JsonNull) return emptyList()
    val array = raw as? JsonArray ?: return null
    if (array.size > MAX_PLUGIN_EDITS) return null
    var totalChars = 0
    val edits = ArrayList<PluginTextEdit>(array.size)
    for (element in array) {
        val item = element as? JsonObject ?: return null
        val startLine = item.intValue("startLine") ?: return null
        val startColumn = item.intValue("startColumn") ?: return null
        val endLine = item.intValue("endLine") ?: return null
        val endColumn = item.intValue("endColumn") ?: return null
        val newText = (item["newText"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            ?: return null
        if (startLine < 1 || startColumn < 1 || endLine < 1 || endColumn < 1) return null
        if (endLine < startLine || (endLine == startLine && endColumn < startColumn)) return null
        if (newText.length > MAX_PLUGIN_EDIT_CHARS) return null
        totalChars += newText.length
        if (totalChars > MAX_PLUGIN_EDIT_TOTAL_CHARS) return null
        edits += PluginTextEdit(startLine, startColumn, endLine, endColumn, newText)
    }
    return edits
}

private fun JsonObject.intValue(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

/** 返回值整体（或 `card` 字段）是 Adaptive Card 时取出，供宿主弹层渲染。 */
internal fun JsonObject.adaptiveCardOrNull(): JsonObject? =
    takeIf { (it["type"] as? JsonPrimitive)?.contentOrNull == "AdaptiveCard" }

private const val MAX_PLUGIN_EDITS = 100
// 整文件格式化会返回一条覆盖全文的替换，单条上限需与 documentText 上限匹配。
private const val MAX_PLUGIN_EDIT_CHARS = 1024 * 1024
private const val MAX_PLUGIN_EDIT_TOTAL_CHARS = 2 * 1024 * 1024
