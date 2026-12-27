package com.aicode.feature.agent.di

import com.aicode.feature.agent.domain.session.ChatQueuePort
import com.aicode.feature.agent.presentation.run.AgentChatQueuePortImpl
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 把运行器的会话队列实现绑定到 agent domain 端口。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentChatQueuePortModule {
    @Binds
    abstract fun bindChatQueuePort(impl: AgentChatQueuePortImpl): ChatQueuePort
}
