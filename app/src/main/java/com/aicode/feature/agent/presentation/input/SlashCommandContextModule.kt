package com.aicode.feature.agent.presentation.input

import com.aicode.feature.agent.domain.command.SlashCommandContext
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent

/** 把聊天页的 [SlashCommandContextImpl] 绑定到 domain 的 [SlashCommandContext] 接口。 */
@Module
@InstallIn(ViewModelComponent::class)
abstract class SlashCommandContextModule {

    @Binds
    abstract fun bindSlashCommandContext(impl: SlashCommandContextImpl): SlashCommandContext
}
