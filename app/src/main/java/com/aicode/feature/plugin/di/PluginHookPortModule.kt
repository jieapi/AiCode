package com.aicode.feature.plugin.di

import com.aicode.feature.agent.domain.hook.AgentHookDispatcher
import com.aicode.feature.plugin.runtime.HookRuntimeInvoker
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * 将 agent 侧依赖的 [AgentHookDispatcher] 端口绑定到插件运行时的 [PluginHookDispatcher] 实现。
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class PluginHookPortModule {

    @Binds
    abstract fun bindAgentHookDispatcher(impl: PluginHookDispatcher): AgentHookDispatcher

    /** hook 派发只依赖 [HookRuntimeInvoker] 这一个调用入口；生产环境由插件运行时门面提供。 */
    @Binds
    abstract fun bindHookRuntimeInvoker(impl: PluginRuntimeManager): HookRuntimeInvoker
}
