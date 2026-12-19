package com.aicode.feature.plugin.di

import com.aicode.feature.plugin.runtime.PluginWorkspaceSourceImpl
import com.aicode.feature.workspace.domain.PluginWorkspaceSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 将 workspace 侧依赖的 [PluginWorkspaceSource] 端口绑定到插件运行时的 [PluginWorkspaceSourceImpl] 实现。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginWorkspaceSourceModule {

    @Binds
    abstract fun bindPluginWorkspaceSource(impl: PluginWorkspaceSourceImpl): PluginWorkspaceSource
}
