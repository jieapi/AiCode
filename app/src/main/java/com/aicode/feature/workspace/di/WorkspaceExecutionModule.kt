package com.aicode.feature.workspace.di

import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.execution.domain.ActiveWorkspacePathSource
import com.aicode.feature.execution.domain.BackendFileAccesses
import com.aicode.feature.execution.domain.HomeResolver
import com.aicode.feature.execution.domain.RemoteConnectionSource
import com.aicode.feature.execution.domain.SavedRemoteConnection
import com.aicode.feature.workspace.data.local.dao.RemoteConnectionDao
import com.aicode.feature.workspace.data.local.entity.RemoteConnectionEntity
import com.aicode.feature.workspace.domain.LocalFileAccess
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.workspace.data.repository.WorkspaceRepositoryImpl
import com.aicode.feature.workspace.domain.RemoteSftpFileAccess
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** 把已保存的远程连接表按 execution 自有模型暴露给激活 profile 解析器。 */
@Singleton
class DaoRemoteConnectionSource @Inject constructor(
    private val dao: RemoteConnectionDao
) : RemoteConnectionSource {

    override fun connections(): Flow<List<SavedRemoteConnection>> =
        dao.getAllConnections().map { rows -> rows.map { it.toSaved() } }

    private fun RemoteConnectionEntity.toSaved() = SavedRemoteConnection(
        id = id,
        host = host,
        port = port,
        username = username,
        authType = authType,
        authData = authData,
        passphrase = passphrase
    )
}

/**
 * execution 侧端口的 workspace 实现：home 缓存、远程连接来源与内置后端的文件访问。
 * 文件访问用 [Provider] 延迟取用，后端只在首次访问时才实例化对应实现，避开 Hilt 单例环。
 */
@Module
@InstallIn(SingletonComponent::class)
object WorkspaceExecutionModule {

    @Provides
    @Singleton
    fun provideWorkspaceRepository(impl: WorkspaceRepositoryImpl): WorkspaceRepository = impl

    @Provides
    @Singleton
    fun provideActiveWorkspacePathSource(impl: WorkspaceRepositoryImpl): ActiveWorkspacePathSource = impl

    @Provides
    @Singleton
    fun provideHomeResolver(impl: PathHomeResolver): HomeResolver = impl

    @Provides
    @Singleton
    fun provideRemoteConnectionSource(impl: DaoRemoteConnectionSource): RemoteConnectionSource = impl

    @Provides
    @Singleton
    fun provideBackendFileAccesses(
        localAccess: Provider<LocalFileAccess>,
        remoteAccess: Provider<RemoteSftpFileAccess>
    ): BackendFileAccesses = object : BackendFileAccesses {
        override val local: FileAccessProvider get() = localAccess.get()
        override val remote: FileAccessProvider get() = remoteAccess.get()
    }
}
