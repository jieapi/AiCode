package com.aicode.feature.agent.di

import com.aicode.feature.agent.data.repository.RoomCheckpointRepository
import com.aicode.feature.agent.data.repository.RoomChatSessionRepository
import com.aicode.feature.agent.data.repository.RoomLlmCallRecordRepository
import com.aicode.feature.agent.data.repository.RoomMessageRepository
import com.aicode.feature.agent.data.repository.RoomTodoRepository
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.CheckpointRepository
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.repository.TodoRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 把 data 层的 Room 仓储实现按 agent 的 domain 端口暴露。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class AgentRepositoryModule {

    @Binds
    abstract fun bindTodoRepository(impl: RoomTodoRepository): TodoRepository

    @Binds
    abstract fun bindCheckpointRepository(impl: RoomCheckpointRepository): CheckpointRepository

    @Binds
    abstract fun bindChatSessionRepository(impl: RoomChatSessionRepository): ChatSessionRepository

    @Binds
    abstract fun bindMessageRepository(impl: RoomMessageRepository): MessageRepository

    @Binds
    abstract fun bindLlmCallRecordRepository(impl: RoomLlmCallRecordRepository): LlmCallRecordRepository
}
