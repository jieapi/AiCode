package com.aicode.feature.agent.di

import com.aicode.feature.agent.domain.command.ActionCommandHandler
import com.aicode.feature.agent.domain.command.CompressCommandHandler
import com.aicode.feature.agent.domain.command.GoalCommandHandler
import com.aicode.feature.agent.domain.command.InitCommandHandler
import com.aicode.feature.agent.domain.command.UsageCommandHandler
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

/**
 * 斜杠命令 multibinding：将每个内置 [ActionCommandHandler] 实现汇集为 Set，
 * 供 [com.aicode.feature.agent.domain.command.SlashCommandRegistry] 构造注入（技能由注册表另行从 SkillRepository 读取）。
 *
 * 新增内置命令时在此追加一行 `@Binds @IntoSet` 绑定即可。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SlashCommandModule {

    @Binds
    @IntoSet
    abstract fun bindCompressCommandHandler(handler: CompressCommandHandler): ActionCommandHandler

    @Binds
    @IntoSet
    abstract fun bindInitCommandHandler(handler: InitCommandHandler): ActionCommandHandler

    @Binds
    @IntoSet
    abstract fun bindUsageCommandHandler(handler: UsageCommandHandler): ActionCommandHandler

    @Binds
    @IntoSet
    abstract fun bindGoalCommandHandler(handler: GoalCommandHandler): ActionCommandHandler
}
