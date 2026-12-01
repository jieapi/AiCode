package com.aicove.feature.settings.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aicove.core.datastore.preferencesCorruptionHandler
import com.aicove.feature.agent.domain.container.ContainerProfile
import com.aicove.feature.agent.domain.container.versionFromDownloadFileName
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.containerDataStore by preferencesDataStore(
    name = "container_prefs",
    corruptionHandler = preferencesCorruptionHandler
)

/** 下载镜像页里已下载/已安装的镜像记录，跨重启保留。 */
@Serializable
data class DownloadedImageRecord(
    val entryId: String,
    val fileUri: String,
    /**
     * 下载当时的版本号（如 `3.21.8` / `12.15`）。
     * 目录版本会随上游刷新，而磁盘上的文件不会跟着变，靠它才能判断「已下载的是不是旧补丁」。
     * 空串表示升级前留下的旧记录，此时由 [effectiveVersion] 退回文件名解析。
     */
    val version: String = "",
    val installed: Boolean = false
)

/**
 * 磁盘上这份下载文件的版本号：记录字段优先；升级前的旧记录没有该字段，
 * 退回从下载文件名解析（文件名一直带版本号），这样旧记录也能正确提示「有新版」，不必做数据迁移。
 * 两者都拿不到时返回空串，调用方按「不知道版本」处理，不误报。
 */
fun DownloadedImageRecord.effectiveVersion(): String =
    version.takeIf { it.isNotBlank() } ?: versionFromDownloadFileName(entryId, fileUri)

/**
 * 持久化当前选中的容器 profile 与用户自定义 profile 列表。
 *
 * DataStore 用法与 [ThemeSettingsRepository] 一致（构造注入即可，无需 DI module）。
 * 无 [ACTIVE_PROFILE_ID_KEY] 时返回 [ContainerProfile.BUILTIN_ID]，等同改动前——默认内置 Alpine。
 */
@Singleton
class ContainerSettingsRepository @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        val ACTIVE_PROFILE_ID_KEY = stringPreferencesKey("active_profile_id")
        val CUSTOM_PROFILES_KEY = stringPreferencesKey("custom_profiles_json")
        /** 远程工作区模式下本地 MCP stdio 等服务的运行容器；无值时默认内置 Alpine。 */
        val DEFAULT_CONTAINER_ID_KEY = stringPreferencesKey("default_container_profile_id")
        /** 首次启动是否已写入内置 Alpine 默认项；置位后用户删光列表不再自动补回。 */
        val INITIALIZED_KEY = booleanPreferencesKey("initialized")
        /** 列表顺序是否已归一为「新建在前」的显示序；见 [ensureProfileDisplayOrder]。 */
        val ORDER_MIGRATED_KEY = booleanPreferencesKey("profile_order_migrated")
        /** 「容器与镜像」页使用说明公告已展示内容的哈希；无值或与当前内容哈希不一致时重新弹出。 */
        val ANNOUNCEMENT_SHOWN_HASH_KEY = stringPreferencesKey("container_announcement_shown_hash")
        /** 下载镜像页已下载/已安装的记录（JSON 列表）。 */
        val DOWNLOADED_IMAGES_KEY = stringPreferencesKey("downloaded_images_json")
        val downloadedImageSerializer = ListSerializer(DownloadedImageRecord.serializer())
        val profileSerializer = ListSerializer(ContainerProfile.serializer())
        val json = Json { ignoreUnknownKeys = true }
    }

    /** 当前选中的 profile id；无值时默认内置 Alpine。 */
    val activeProfileIdFlow: Flow<String> = context.containerDataStore.data.map { prefs ->
        prefs[ACTIVE_PROFILE_ID_KEY]?.takeIf { it.isNotBlank() } ?: ContainerProfile.BUILTIN_ID
    }

    /** 远程模式下的默认容器 id；无值时默认内置 Alpine。 */
    val defaultContainerIdFlow: Flow<String> = context.containerDataStore.data.map { prefs ->
        prefs[DEFAULT_CONTAINER_ID_KEY]?.takeIf { it.isNotBlank() } ?: ContainerProfile.BUILTIN_ID
    }

    /** 用户自定义 profile 列表（不含内置）。解析失败回退空列表。 */
    val customProfilesFlow: Flow<List<ContainerProfile>> = context.containerDataStore.data.map { prefs ->
        prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
            runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
        } ?: emptyList()
    }

    /**
     * 当前选中的 profile。id 在列表中已不存在（被删除）时回退列表首项，列表为空回退内置 Alpine，
     * 保证调用方总能拿到一个可用 profile。
     */
    val activeProfileFlow: Flow<ContainerProfile> = combine(activeProfileIdFlow, customProfilesFlow) { id, profiles ->
        profiles.firstOrNull { it.id == id }
            ?: profiles.firstOrNull()
            ?: ContainerProfile.BUILTIN_ALPINE
    }

    /**
     * 解析默认容器：设置的 id 且为本地 PRoot 模式；id 为空、已被删除或是远程时回退列表里第一个本地容器，
     * 没有本地容器才回退内置 Alpine，避免指向一个并未初始化的内置容器。
     */
    private suspend fun resolveDefaultProfile(): ContainerProfile {
        val id = defaultContainerIdFlow.first()
        val local = customProfilesFlow.first().filter { it.mode == ExecutionMode.LOCAL_PROOT }
        return local.firstOrNull { it.id == id }
            ?: local.firstOrNull()
            ?: ContainerProfile.BUILTIN_ALPINE
    }

    /**
     * 本地服务（MCP stdio、插件进程）的运行容器。本地模式跟随用户当前选中的容器；
     * 当前后端是远程（[useDefault] 为 true）或选中的不是本地 PRoot 容器时，用默认容器。
     */
    suspend fun resolveRuntimeProfile(useDefault: Boolean): ContainerProfile {
        if (!useDefault) {
            val id = activeProfileIdFlow.first()
            val active = customProfilesFlow.first().firstOrNull { it.id == id }
                ?: ContainerProfile.BUILTIN_ALPINE
            if (active.mode == ExecutionMode.LOCAL_PROOT) return active
        }
        return resolveDefaultProfile()
    }

    suspend fun setActiveProfile(id: String) {
        context.containerDataStore.edit { it[ACTIVE_PROFILE_ID_KEY] = id }
    }

    suspend fun setDefaultContainerId(id: String) {
        context.containerDataStore.edit { it[DEFAULT_CONTAINER_ID_KEY] = id }
    }

    /**
     * 首次启动（或旧版本升级）兜底：把内置 Alpine 补入列表（若缺），保证列表始终有内置项。
     * 置位初始化标记后不再自动补回——用户后续删光列表由空态手动恢复。
     * 存量设备已配自定义镜像时同样补入（旧版列表始终含内置项，升级不能让它消失）。
     */
    suspend fun ensureBuiltinDefault() {
        context.containerDataStore.edit { prefs ->
            if (prefs[INITIALIZED_KEY] == true) return@edit
            prefs[INITIALIZED_KEY] = true
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            if (current.none { it.id == ContainerProfile.BUILTIN_ID }) {
                prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(
                    profileSerializer, listOf(ContainerProfile.BUILTIN_ALPINE) + current
                )
            }
        }
    }

    /**
     * 存量用户顺序归一：列表历史上「新建在前」是靠读取时按 createdAt 倒序排出来的，
     * 存储顺序其实是插入序（旧在前）。改用显式拖拽顺序后不再实时排序，
     * 故首次升级把存储顺序按 createdAt 倒序重写一次，保证升级前后用户看到的一致。
     */
    suspend fun ensureProfileDisplayOrder() {
        context.containerDataStore.edit { prefs ->
            if (prefs[ORDER_MIGRATED_KEY] == true) return@edit
            prefs[ORDER_MIGRATED_KEY] = true
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(
                profileSerializer, current.sortedByDescending { it.createdAt }
            )
        }
    }

    /**
     * 按传入 id 顺序重排列表（只改顺序，不碰内容）。
     * 未出现在 [orderedIds] 里的项（并发新增）按原相对顺序追加到末尾，不会丢配置。
     */
    suspend fun reorderCustomProfiles(orderedIds: List<String>) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            val byId = current.associateBy { it.id }
            val ordered = orderedIds.mapNotNull { byId[it] } + current.filterNot { it.id in orderedIds }
            prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(profileSerializer, ordered)
        }
    }

    /** 已展示公告内容的哈希；无值表示从未展示过。 */
    val announcementShownHashFlow: Flow<String?> = context.containerDataStore.data.map { prefs ->
        prefs[ANNOUNCEMENT_SHOWN_HASH_KEY]
    }

    suspend fun markAnnouncementShown(hash: String) {
        context.containerDataStore.edit { it[ANNOUNCEMENT_SHOWN_HASH_KEY] = hash }
    }

    /** 已下载镜像记录列表（按 entryId 去重，最新覆盖旧的）。 */
    val downloadedImagesFlow: Flow<List<DownloadedImageRecord>> = context.containerDataStore.data.map { prefs ->
        prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
            runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
        } ?: emptyList()
    }

    suspend fun upsertDownloadedImage(record: DownloadedImageRecord) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
            } ?: emptyList()
            val merged = current.filterNot { it.entryId == record.entryId } + record
            prefs[DOWNLOADED_IMAGES_KEY] = json.encodeToString(downloadedImageSerializer, merged)
        }
    }

    suspend fun removeDownloadedImage(entryId: String) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[DOWNLOADED_IMAGES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(downloadedImageSerializer, raw) }.getOrNull()
            } ?: emptyList()
            prefs[DOWNLOADED_IMAGES_KEY] =
                json.encodeToString(downloadedImageSerializer, current.filterNot { it.entryId == entryId })
        }
    }

    /**
     * 新增或覆盖同名 id 的自定义 profile。
     * createdAt 规则：传入非 0 则用传入值；为 0 时若原记录存在（编辑场景，表单重建丢了时间）保留原时间。
     * 位置规则：列表顺序由用户拖拽决定（存储顺序即显示顺序），故新增插到最前（沿用旧的「新建在前」观感），
     * 编辑原地替换、不动位置。
     */
    suspend fun upsertCustomProfile(profile: ContainerProfile) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            val existing = current.firstOrNull { it.id == profile.id }
            val final = when {
                profile.createdAt != 0L -> profile
                existing != null && existing.createdAt != 0L -> profile.copy(createdAt = existing.createdAt)
                else -> profile.copy(createdAt = System.currentTimeMillis())
            }
            val merged = if (existing != null) {
                current.map { if (it.id == final.id) final else it }
            } else {
                listOf(final) + current
            }
            prefs[CUSTOM_PROFILES_KEY] = json.encodeToString(profileSerializer, merged)
        }
    }

    suspend fun deleteCustomProfile(id: String) {
        context.containerDataStore.edit { prefs ->
            val current = prefs[CUSTOM_PROFILES_KEY]?.let { raw ->
                runCatching { json.decodeFromString(profileSerializer, raw) }.getOrNull()
            } ?: emptyList()
            prefs[CUSTOM_PROFILES_KEY] =
                json.encodeToString(profileSerializer, current.filterNot { it.id == id })
        }
    }
}
