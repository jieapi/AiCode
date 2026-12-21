package com.aicode.feature.plugin.domain.manifest

import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginBackupRef
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginHookRef
import com.aicode.feature.plugin.domain.PluginModelAccessRef
import com.aicode.feature.plugin.domain.PluginShizukuRef
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

private val HOOK_KEYS = setOf("id", "event", "handler", "mode")
private val SHIZUKU_KEYS = setOf("purpose")
private val BACKUP_KEYS = setOf("purpose")
private val MODEL_ACCESS_KEYS = setOf("purpose")
private const val MAX_SHIZUKU_PURPOSE = 200
private const val MAX_BACKUP_PURPOSE = 200
private const val MAX_MODEL_ACCESS_PURPOSE = 200

internal class HooksAndPermissionsManifestParser(ctx: ManifestReaderContext) : ManifestSectionParser(ctx) {
    /** 缺省视为空列表；每项只允许 id/event/handler，event 必须在宿主支持的事件表内。 */
    fun readHooks(raw: JsonElement?, path: String): List<PluginHookRef>? {
        if (raw == null) return emptyList()
        val array = raw as? JsonArray ?: return null.also { invalid(path) }
        if (array.size > MAX_IDS_PER_TYPE) return null.also { invalid(path) }
        val result = mutableListOf<PluginHookRef>()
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
            val event = item["event"]?.stringOrNull()?.takeIf { it in HookEventSpec.ALL_EVENTS }
            val handler = item["handler"]?.stringOrNull()?.trim()?.takeIf { HANDLER_NAME.matches(it) }
            val mode = when (val raw = item["mode"]) {
                null -> PluginHookModes.OBSERVE
                else -> raw.stringOrNull()?.takeIf { it in PluginHookModes.ALL } ?: run {
                    invalid("$itemPath.mode")
                    ok = false
                    null
                }
            }
            if (id == null) { invalid("$itemPath.id"); ok = false }
            if (event == null) { invalid("$itemPath.event"); ok = false }
            if (handler == null) { invalid("$itemPath.handler"); ok = false }
            if (event != null && mode != null) {
                val expectedMode = when (event) {
                    in HookEventSpec.TRANSFORM_EVENTS -> PluginHookModes.TRANSFORM
                    in HookEventSpec.REVIEW_EVENTS -> PluginHookModes.REVIEW
                    else -> PluginHookModes.OBSERVE
                }
                if (mode != expectedMode) {
                    invalid("$itemPath.mode")
                    ok = false
                }
            }
            if (id != null && event != null && handler != null && mode != null) {
                if (result.any { it.id == id }) {
                    err(PluginErrorCode.DUPLICATE_ID, "$path.$id")
                    ok = false
                } else {
                    result += PluginHookRef(id, event, handler, mode)
                }
            }
        }
        return if (ok) result else null
    }

    /** 缺省表示不使用 Shizuku；声明只需给出用途。 */
    fun readShizuku(raw: JsonElement?, path: String): PluginShizukuRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        val purpose = obj["purpose"]?.stringOrNull()?.trim()
        if (purpose.isNullOrEmpty() || purpose.length > MAX_SHIZUKU_PURPOSE) {
            invalid("$path.purpose")
            return null
        }
        return PluginShizukuRef(purpose)
    }

    /** 缺省表示不接收备份事件；声明只需给出用途，展示在使用者授权界面。 */
    fun readBackup(raw: JsonElement?, path: String): PluginBackupRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        val purpose = obj["purpose"]?.stringOrNull()?.trim()
        if (purpose.isNullOrEmpty() || purpose.length > MAX_BACKUP_PURPOSE) {
            invalid("$path.purpose")
            return null
        }
        return PluginBackupRef(purpose)
    }

    /** 缺省表示不调用使用者供应商；声明只需给出用途，安装预览会展示。 */
    fun readModelAccess(raw: JsonElement?, path: String): PluginModelAccessRef? {
        if (raw == null) return null
        val obj = raw as? JsonObject ?: return null.also { invalid(path) }
        val purpose = obj["purpose"]?.stringOrNull()?.trim()
        if (purpose.isNullOrEmpty() || purpose.length > MAX_MODEL_ACCESS_PURPOSE) {
            invalid("$path.purpose")
            return null
        }
        return PluginModelAccessRef(purpose)
    }
}
