package com.aicode.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicode.core.datastore.preferencesCorruptionHandler
import com.aicode.core.net.DEFAULT_GITHUB_MIRROR
import com.aicode.core.net.GitHubMirrorLookup
import com.aicode.core.net.isValidGitHubMirror
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.githubMirrorDataStore by preferencesDataStore(
    name = "github_mirror_settings",
    corruptionHandler = preferencesCorruptionHandler
)

private val Context.legacyPluginStoreDataStore by preferencesDataStore(
    name = "plugin_store_settings",
    corruptionHandler = preferencesCorruptionHandler
)

/**
 * GitHub 加速镜像前缀：更新包、插件商店、仓库数据与插件进程共用的唯一来源。
 * 空字符串表示直连；未写过时给 [DEFAULT_GITHUB_MIRROR]。
 */
@Singleton
class GitHubMirrorSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) : GitHubMirrorLookup {

    override val mirror: Flow<String> = context.githubMirrorDataStore.data
        .map { it[KEY_MIRROR] ?: DEFAULT_GITHUB_MIRROR }

    /** 非法输入直接忽略不落盘。 */
    suspend fun setMirror(value: String) {
        val text = value.trim()
        if (!isValidGitHubMirror(text)) return
        context.githubMirrorDataStore.edit { it[KEY_MIRROR] = text }
    }

    /**
     * 一次性把旧的「更新包下载镜像」（SharedPreferences）与「插件商店镜像」（DataStore）合并到新 key，
     * 之后删掉两个旧 key。插件商店侧配置过就以它为准（用户显式填过），否则沿用更新侧的值；
     * 新 key 已写过则整段跳过。
     */
    suspend fun migrateLegacyIfNeeded() {
        if (context.githubMirrorDataStore.data.first().contains(KEY_MIRROR)) return
        val legacyPlugin = runCatching {
            context.legacyPluginStoreDataStore.data.first()[KEY_LEGACY_PLUGIN]
        }.getOrNull()?.trim().orEmpty()
        val legacyUpdate = context
            .getSharedPreferences(LEGACY_UPDATE_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LEGACY_UPDATE, null)
            ?.trim()
        val resolved = legacyPlugin.ifEmpty { legacyUpdate ?: DEFAULT_GITHUB_MIRROR }
        context.githubMirrorDataStore.edit { it[KEY_MIRROR] = resolved }
        context.getSharedPreferences(LEGACY_UPDATE_PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_LEGACY_UPDATE).apply()
        runCatching { context.legacyPluginStoreDataStore.edit { it.remove(KEY_LEGACY_PLUGIN) } }
    }

    private companion object {
        val KEY_MIRROR = stringPreferencesKey("mirror")
        const val LEGACY_UPDATE_PREFS = "update_check_prefs"
        const val KEY_LEGACY_UPDATE = "download_mirror"
        val KEY_LEGACY_PLUGIN = stringPreferencesKey("download_mirror")
    }
}
