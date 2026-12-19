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
