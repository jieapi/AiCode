package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.dashboard.DashboardSource
import com.aicode.feature.plugin.runtime.PluginDashboardSource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 把 agent 侧的自定义面板端口绑定到插件运行时的实现。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginDashboardModule {

    @Binds
    abstract fun bindDashboardSource(impl: PluginDashboardSource): DashboardSource
}
