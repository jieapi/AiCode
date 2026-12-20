package com.aicode.feature.plugin.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TAG = "PluginOverlayPermissionRepository"

private val Context.pluginOverlayDataStore by preferencesDataStore(
    name = "plugin_overlay_permissions",
    corruptionHandler = preferencesCorruptionHandler
)

/** 使用者对某个插件的系统悬浮窗授权。 */
@Serializable
data class PluginOverlayGrant(val grantedAt: Long)

/**
 * 插件级悬浮窗授权。
 *
 * 悬浮窗能覆盖其他应用，必须与插件启用分开授权；系统级
 * [android.provider.Settings.canDrawOverlays] 仍由使用者单独开启。
 */
@Singleton
class PluginOverlayPermissionRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }

    val grants: Flow<Map<String, PluginOverlayGrant>> =
        context.pluginOverlayDataStore.data.map { prefs -> decode(prefs[KEY]) ?: emptyMap() }

    suspend fun grant(pluginId: String, now: Long = System.currentTimeMillis()) {
        context.pluginOverlayDataStore.edit { prefs ->
            val current = decode(prefs[KEY]) ?: return@edit
            val next = current.toMutableMap()
            next[pluginId] = PluginOverlayGrant(grantedAt = now)
            prefs[KEY] = json.encodeToString(next)
        }
    }

    suspend fun revoke(pluginId: String) {
        context.pluginOverlayDataStore.edit { prefs ->
            val current = decode(prefs[KEY]) ?: return@edit
            val next = current.toMutableMap()
            if (next.remove(pluginId) != null) prefs[KEY] = json.encodeToString(next)
        }
    }

    suspend fun isGranted(pluginId: String): Boolean =
        grants.first().containsKey(pluginId)

    /** 键不存在视为空 Map；解析失败返回 null，写路径必须中止，否则会把旧授权覆盖掉。 */
    private fun decode(raw: String?): Map<String, PluginOverlayGrant>? {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, PluginOverlayGrant>>(raw)
        }.getOrElse {
            FileLogger.w(TAG, "悬浮窗授权记录解析失败", it)
            null
        }
    }

    private companion object {
        val KEY = stringPreferencesKey("grants")
    }
}
