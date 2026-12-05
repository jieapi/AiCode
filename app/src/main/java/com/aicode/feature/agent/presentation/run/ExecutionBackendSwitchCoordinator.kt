package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.terminal.domain.RemoteTerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ExecutionBackendSwitchCoordinator @Inject constructor(
    private val agentRunManager: AgentRunManager,
    private val lspLocalRuntime: LspLocalRuntime
) {
    suspend fun cleanup(backend: ExecutionBackend) {
        // 后端/profile 切换会换掉 rootfs 与工作区路径；先终止 LSP，避免旧 ty 进程继续读旧工作区。
        lspLocalRuntime.stopAll()
        agentRunManager.stopAllAgentsAndJoin()
        val provider = backend.terminalSessionProvider ?: return
        val dispatcher = if (provider is TerminalSessionManager || provider is RemoteTerminalSessionManager) {
            Dispatchers.Main.immediate
        } else {
            Dispatchers.IO
        }
        withContext(dispatcher) {
            val tabIds = when (provider) {
                is TerminalSessionManager -> provider.tabs.value.map { it.id }
                is RemoteTerminalSessionManager -> provider.tabs.value.map { it.id }
                else -> provider.listTabs().map { it.id }
            }
            tabIds.forEach(provider::closeTab)
        }
    }
}
