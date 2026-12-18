package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.container.BackendCapabilities
import com.aicode.feature.agent.domain.container.CommandEngine
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.hashProjectKey
import com.aicode.feature.plugin.domain.PluginExecutionBackendDefinition
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.model.Workspace
import java.util.Locale

/**
 * 将插件声明的 [PluginExecutionBackendDefinition] 适配为宿主统一的 [ExecutionBackend]。
 *
 * 所有能力调用优先走 [PluginRuntimeManager.invokeBinary] / [PluginRuntimeManager.openBinaryStream]
 * （method = `"backend.invoke"`），并在二进制 IPC 通道不可用时自动回退到 NDJSON。
 *
 * 本类只保留门面与公共 API：命令、文件、终端与工作区能力分别见
 * [PluginCommandEngine]、[PluginFileAccessProvider]、[PluginTerminalSessionProvider] 与 [PluginBackendWorkspace]，
 * IPC 调用上下文见 [PluginBackendSupport]。
 */
class PluginExecutionBackendAdapter(
    val definition: PluginExecutionBackendDefinition,
    runtimeManager: PluginRuntimeManager,
    languageTag: String = Locale.getDefault().toLanguageTag()
) : ExecutionBackend {

    private val support = PluginBackendSupport(definition, runtimeManager)
    private val workspace = PluginBackendWorkspace(support)

    override val id: String = support.id
    override val displayName: String = definition.name.resolve(languageTag)
    override val capabilities: BackendCapabilities = support.capabilities
    override val commandEngine: CommandEngine = PluginCommandEngine(support)
    override val fileAccess: FileAccessProvider = PluginFileAccessProvider(support)
    override val terminalSessionProvider: TerminalSessionProvider? =
        if (capabilities.terminal && definition.handlers.terminal != null) {
            PluginTerminalSessionProvider(support)
        } else {
            null
        }

    override fun environmentDescription(): String =
        "$displayName（插件：${definition.pluginId}）"

    override fun environmentCacheKey(): String =
        "plugin:${definition.pluginId}:${definition.localId}:${definition.pluginVersion}"

    override fun workspaceRootDisplay(workspacePath: String): String =
        workspacePath.trim()

    override fun projectConfigKey(workspacePath: String): String =
        hashProjectKey(workspacePath, "${definition.key}:$workspacePath")

    /** 若插件声明了 `workspaceList` handler，向插件拉取其工作区列表。 */
    suspend fun listWorkspaces(): List<Workspace> = workspace.listWorkspaces()

    /** 若插件声明了 `workspaceCreate` handler，请求插件新建工作区。 */
    suspend fun createWorkspace(name: String, parentId: String? = null): Workspace? =
        workspace.createWorkspace(name, parentId)

    /** 若插件声明了 `workspaceDelete` handler，请求插件删除工作区。 */
    suspend fun deleteWorkspace(workspaceId: String): Boolean = workspace.deleteWorkspace(workspaceId)

    /** 若插件声明了 `workspaceSelect` handler，通知插件当前激活的工作区切换。 */
    suspend fun selectWorkspace(workspace: Workspace): Boolean = this.workspace.selectWorkspace(workspace)
}
