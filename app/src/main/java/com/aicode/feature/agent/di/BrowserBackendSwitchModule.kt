package com.aicode.feature.agent.di

import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.tool.browser.BrowserWorkspaceState
import com.aicode.feature.execution.domain.BackendSwitchListener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 把浏览器工作区状态接到执行后端注册表：激活后端变化时作废基于旧后端的 token，
 * 并让注册表与浏览器的工作区操作共用同一把锁。
 */
@Singleton
class BrowserBackendSwitchListener @Inject constructor(
    private val state: BrowserWorkspaceState
) : BackendSwitchListener {

    override val lock: Any get() = state.lock

    override fun isWorkspaceCurrent(ref: WorkspaceRef?): Boolean =
        state.token.value?.workspaceRef == ref

    override fun onBackendSwitch(publish: () -> Unit) = state.changeBackend(publish)
}

@Module
@InstallIn(SingletonComponent::class)
abstract class BrowserBackendSwitchModule {

    @Binds
    abstract fun bindBackendSwitchListener(listener: BrowserBackendSwitchListener): BackendSwitchListener
}
