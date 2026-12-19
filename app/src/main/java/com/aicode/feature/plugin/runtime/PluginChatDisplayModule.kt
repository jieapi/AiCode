package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.session.ChatDisplayPort
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class PluginChatDisplayModule {

    @Binds
    abstract fun bindChatDisplayPort(impl: ChatMessageDisplayService): ChatDisplayPort
}
