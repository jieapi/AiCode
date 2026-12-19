package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.presentation.PluginSettingsContributionImpl
import com.aicode.feature.settings.plugin.PluginSettingsContribution
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** 将设置页依赖的插件 UI 贡献端口绑定到插件侧实现。 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginSettingsContributionModule {

    @Binds
    abstract fun bindPluginSettingsContribution(impl: PluginSettingsContributionImpl): PluginSettingsContribution
}
