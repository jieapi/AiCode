package com.aicode.feature.plugin.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.InstalledPlugin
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

private const val TAG = "PluginChatDisplayPermissionRepository"

private val Context.pluginChatDisplayDataStore by preferencesDataStore(
    name = "plugin_chat_display_permission",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * 一个插件的聊天显示转化授权。
 *
 * 除插件 ID 与版本外还记录安装代际：同版本重装会生成新的 [installRevision]，旧授权随之失效；
 * 旧记录没有 installRevision 时退回安装时间与包摘要比对。授权按插件 ID 独立保存，多个插件可同时
 * 启用；宿主只保存使用者明确选用的插件，停用或卸载后的匹配由调用方按实际安装状态判断。
 */
@Serializable
data class PluginChatDisplayGrant(
    val pluginId: String,
    val pluginVersion: String,
    val installRevision: String? = null,
    val installedAt: Long,
    val archiveSha256: String,
    val grantedAt: Long
)

/** 授权是否仍属于这个实际安装的插件实例；版本相同但重装过也不匹配。 */
fun PluginChatDisplayGrant?.matches(plugin: InstalledPlugin): Boolean {
    if (this == null || pluginId != plugin.id || pluginVersion != plugin.record.version) return false
    return if (installRevision != null) {
        plugin.record.installRevision == installRevision
    } else {
        plugin.record.installRevision == null &&
            plugin.record.installedAt == installedAt &&
            plugin.record.archiveSha256 == archiveSha256
    }
}

/**
 * 插件级聊天显示转化授权集合，按插件 ID 独立保存。
 *
 * 默认不授权；插件必须在详情里由使用者明确选用。每个插件的启用与撤销只影响自身，互不替换。
 * 停用、卸载与版本变化不在这里改授权，由调用方按实际安装状态判断是否仍匹配；运行中的在途输出
 * 与缓存由转化服务负责丢弃。
 *
 * 授权按插件 ID 存储为集合，单个插件的启用或撤销只变更对应条目。
 */
@Singleton
class PluginChatDisplayPermissionRepository internal constructor(
    private val dataStore: DataStore<Preferences>
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.pluginChatDisplayDataStore)

    private val json = Json { ignoreUnknownKeys = true }

    /** 当前全部授权；未授权或记录损坏时为空 Map。 */
    val grants: Flow<Map<String, PluginChatDisplayGrant>> =
        dataStore.data.map { prefs -> decode(prefs[KEY]) ?: emptyMap() }

    /** 选用一个已安装插件；只新增或替换该插件自己的授权。 */
    suspend fun select(plugin: InstalledPlugin, now: Long = System.currentTimeMillis()) {
        val record = plugin.record
        if (record.id.isBlank() || record.version.isBlank()) return
        val next = PluginChatDisplayGrant(
            pluginId = record.id,
            pluginVersion = record.version,
            installRevision = record.installRevision,
            installedAt = record.installedAt,
            archiveSha256 = record.archiveSha256,
            grantedAt = now
        )
        dataStore.edit { prefs ->
            val current = decode(prefs[KEY]) ?: return@edit
            val nextGrants = current.toMutableMap()
            nextGrants[record.id] = next
            prefs[KEY] = encode(nextGrants.values)
        }
    }

    /** 撤销指定插件的授权；其他插件的授权保持不变。 */
    suspend fun revoke(pluginId: String) {
        dataStore.edit { prefs ->
            val current = decode(prefs[KEY]) ?: return@edit
            if (!current.containsKey(pluginId)) return@edit
            val nextGrants = current.toMutableMap()
            nextGrants.remove(pluginId)
            if (nextGrants.isEmpty()) {
                prefs.remove(KEY)
            } else {
                prefs[KEY] = encode(nextGrants.values)
            }
        }
    }

    /** 清除全部授权；用于调试或后续「关闭聊天显示转化」的全局入口。 */
    suspend fun clear() {
        dataStore.edit { prefs -> prefs.remove(KEY) }
    }

    /** 冷读当前全部授权。 */
    suspend fun current(): Map<String, PluginChatDisplayGrant> = grants.first()

    /** 键不存在视为空 Map；解析失败返回 null，写路径必须中止，否则会把旧授权覆盖掉。 */
    private fun decode(raw: String?): Map<String, PluginChatDisplayGrant>? {
        if (raw.isNullOrBlank()) return emptyMap()
        val stored: List<PluginChatDisplayGrant> = runCatching {
            json.decodeFromString<List<PluginChatDisplayGrant>>(raw)
        }.getOrElse {
            FileLogger.w(TAG, "聊天显示授权记录解析失败", it)
            return null
        }
        return stored
            .filter { grant ->
                grant.pluginId.isNotBlank() &&
                    grant.pluginVersion.isNotBlank() &&
                    grant.archiveSha256.isNotBlank()
            }
            .associateBy { grant -> grant.pluginId }
    }

    private fun encode(grants: Collection<PluginChatDisplayGrant>): String =
        json.encodeToString(grants.sortedBy { grant -> grant.pluginId })

    private companion object {
        val KEY = stringPreferencesKey("grant")
    }
}