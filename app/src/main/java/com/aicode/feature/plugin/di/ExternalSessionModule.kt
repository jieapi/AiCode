package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.session.external.ExternalSessionPort
import com.aicode.feature.agent.domain.session.external.ExternalSessionWatch
import com.aicode.feature.plugin.runtime.ExternalSessionPortAdapter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 将 agent 侧依赖的 [ExternalSessionPort] / [ExternalSessionWatch] 端口绑定到插件运行时的
 * [ExternalSessionPortAdapter] 实现。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class ExternalSessionModule {

    @Binds
    abstract fun bindExternalSessionPort(impl: ExternalSessionPortAdapter): ExternalSessionPort

    @Binds
    abstract fun bindExternalSessionWatch(impl: ExternalSessionPortAdapter): ExternalSessionWatch
}
