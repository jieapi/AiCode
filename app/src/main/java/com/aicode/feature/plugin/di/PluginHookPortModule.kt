package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 将 agent 侧依赖的 [AgentHookDispatcher] 端口绑定到插件运行时的 [PluginHookDispatcher] 实现。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginHookPortModule {

    @Binds
    abstract fun bindAgentHookDispatcher(impl: PluginHookDispatcher): AgentHookDispatcher
}
