package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 将 agent 侧依赖的 [ChatObservationEvents] 端口绑定到插件运行时的 [PluginObservationEvents] 实现。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginObservationModule {

    @Binds
    abstract fun bindChatObservationEvents(impl: PluginObservationEvents): ChatObservationEvents
}
