package com.aicode.feature.editor.domain.lsp

import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.data.lsp.LspChoiceRepository
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.plugin.domain.LspPluginRegistry
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.model.Workspace
import kotlinx.coroutines.CoroutineDispatcher

internal class LspSessionContext(
    val binding: BackendExecutionBinding,
    val workspace: Workspace?,
    val backends: ExecutionBackendRegistry,
    val workspaces: WorkspaceRepository,
    val runtime: LspLocalRuntime,
    val plugins: LspPluginRegistry,
    val choices: LspChoiceRepository,
    val editorSettings: EditorSettingsRepository,
    val containerSettings: ContainerSettingsRepository,
    val foreground: AppForegroundMonitor,
    val processHost: LspProcessHost,
    val startClient: suspend (LspServerSpec, ContainerProfile, String) -> LspClient,
    val dispatcher: CoroutineDispatcher
) {
    fun isLocalProotBackend(): Boolean =
        binding.backendId == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID &&
            !binding.backend.capabilities.isRemoteEnvironment

    fun bindingAvailable(): Boolean = runCatching { binding.isAvailable(backends) }.getOrDefault(false)

    fun workspaceCurrent(): Boolean {
        val workspace = workspace ?: return false
        return workspaces.current.value?.ref == workspace.ref && binding.workspace?.ref == workspace.ref
    }
}
