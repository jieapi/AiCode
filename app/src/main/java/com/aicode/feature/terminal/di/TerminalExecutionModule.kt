package com.aicode.feature.terminal.di

import com.aicode.feature.execution.domain.BackendTerminalSessions
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.terminal.domain.RemoteTerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

/**
 * 内置后端的终端会话提供方：用 [Provider] 延迟取用两个会话管理器，
 * 后端只在首次访问时才实例化它们，避开 `ExecutionModeHolder` / `WorkspaceRepository` 的 Hilt 单例环。
 */
@Module
@InstallIn(SingletonComponent::class)
object TerminalExecutionModule {

    @Provides
    @Singleton
    fun provideBackendTerminalSessions(
        localManager: Provider<TerminalSessionManager>,
        remoteManager: Provider<RemoteTerminalSessionManager>
    ): BackendTerminalSessions = object : BackendTerminalSessions {
        override val local: TerminalSessionProvider get() = localManager.get()
        override val remote: TerminalSessionProvider get() = remoteManager.get()
    }
}
