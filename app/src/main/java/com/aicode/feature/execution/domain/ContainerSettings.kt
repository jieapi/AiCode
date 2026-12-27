package com.aicode.feature.execution.domain

import kotlinx.coroutines.flow.Flow

/** 容器 profile、默认容器与已下载镜像记录的持久化契约；消费方只依赖接口，DataStore 实现在 data 层。 */
interface ContainerSettings {
    val activeProfileIdFlow: Flow<String>
    val defaultContainerIdFlow: Flow<String>
    val customProfilesFlow: Flow<List<ContainerProfile>>
    val activeProfileFlow: Flow<ContainerProfile>
    suspend fun resolveRuntimeProfile(useDefault: Boolean): ContainerProfile
    suspend fun setActiveProfile(id: String)
    suspend fun setDefaultContainerId(id: String)
    suspend fun ensureBuiltinDefault()
    suspend fun ensureProfileDisplayOrder()
    suspend fun reorderCustomProfiles(orderedIds: List<String>)
    val announcementShownHashFlow: Flow<String?>
    suspend fun markAnnouncementShown(hash: String)
    val downloadedImagesFlow: Flow<List<DownloadedImageRecord>>
    suspend fun upsertDownloadedImage(record: DownloadedImageRecord)
    suspend fun removeDownloadedImage(entryId: String)
    suspend fun upsertCustomProfile(profile: ContainerProfile)
    suspend fun deleteCustomProfile(id: String)
}

/**
 * 本地容器执行应使用的 profile：当前选中的是本地 PRoot 容器时直接用它；
 * 选中的是远程 SSH profile（例如当前处于远程模式）时回退到默认本地容器，
 * 避免本地执行、路径映射误用远程 profile 的占位 rootfs 目录。
 */
internal suspend fun ContainerSettings.resolveLocalRuntimeProfile(active: ContainerProfile): ContainerProfile =
    if (active.mode == ExecutionMode.LOCAL_PROOT) active else resolveRuntimeProfile(true)
