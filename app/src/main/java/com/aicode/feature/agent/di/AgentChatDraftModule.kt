package com.aicode.feature.agent.di

import com.aicode.feature.agent.domain.session.ChatDraftPort
import com.aicode.feature.agent.presentation.input.ChatDraftStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 把输入草稿存储绑定到 agent domain 端口。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentChatDraftModule {
    @Binds
    abstract fun bindChatDraftPort(impl: ChatDraftStore): ChatDraftPort
}
