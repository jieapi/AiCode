package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.provider.WorkspaceModelPreferences
import com.aicode.feature.agent.domain.repository.ProviderModelEvents
import com.aicode.feature.plugin.runtime.PluginProviderModelEvents
import com.aicode.feature.plugin.runtime.PluginWorkspaceModelRegistry
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 把 agent / settings 侧依赖的供应商与工作区模型端口绑定到插件运行时的实现：
 * 插件声明的工作区默认模型，以及使用者改动插件供应商模型列表后的定向通知。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginModelPortModule {

    @Binds
    abstract fun bindWorkspaceModelPreferences(impl: PluginWorkspaceModelRegistry): WorkspaceModelPreferences

    @Binds
    abstract fun bindProviderModelEvents(impl: PluginProviderModelEvents): ProviderModelEvents
}
