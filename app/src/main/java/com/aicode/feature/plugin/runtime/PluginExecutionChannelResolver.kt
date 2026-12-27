package com.aicode.feature.plugin.runtime

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 插件 I/O 请求使用的执行通道：跟随当前后端，或在远程模式下固定到本地/远程。 */
enum class PluginExecutionChannel {
    FOLLOW,
    LOCAL,
    REMOTE;

    companion object {
        fun parse(value: JsonElement?): PluginExecutionChannel {
            val raw = (value as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
                ?: return FOLLOW
            return when (raw) {
                "follow", "current", "default" -> FOLLOW
                "local" -> LOCAL
                "remote" -> REMOTE
                else -> throw PluginHostException(
                    "PARAM_INVALID",
                    "unknown execution channel: $raw; expected follow, local or remote"
                )
            }
        }
    }
}

/** 一次插件请求固定下来的后端与工作区快照。 */
internal data class PluginExecutionChannelContext(
    val channel: PluginExecutionChannel,
    val backend: ExecutionBackend,
    val workspace: Workspace?,
    /** 插件可见空间里的工作区根：本地为容器内 `~/workspace`，远程为远端绝对路径。 */
    val workspaceRoot: String,
    /** 命令引擎使用的工作区原生路径：本地为宿主真实路径（供 PRoot 绑定），远程为远端路径。 */
    val nativeWorkspacePath: String?
)

/**
 * 解析插件 API 的 `channel` 参数，并将需要固定后端的操作放进绑定上下文。
 *
 * 默认 FOLLOW 完全复用当前执行后端；显式 LOCAL/REMOTE 不改变 App 的全局选择，只影响这一
 * 次插件调用。远程模式下 LOCAL 可访问本机 PRoot，REMOTE 固定当前 SSH 后端。
 */
@Singleton
class PluginExecutionChannelResolver @Inject constructor(
    private val backendRegistry: ExecutionBackendRegistry,
    private val workspaceRepository: WorkspaceRepository,
    private val homeResolver: PathHomeResolver,
    private val remoteSshConnection: RemoteSshConnection
) {

    internal suspend fun <T> withChannel(
        value: JsonElement?,
        block: suspend (PluginExecutionChannelContext) -> T
    ): T {
        val context = resolve(value)
        return withContext(
            BackendExecutionContext.bind(
                backend = context.backend,
                workspace = context.workspace,
                allowInactiveBackend = context.channel != PluginExecutionChannel.FOLLOW
            )
        ) {
            block(context)
        }
    }

    internal suspend fun resolve(value: JsonElement?): PluginExecutionChannelContext {
        val requested = PluginExecutionChannel.parse(value)
        val active = backendRegistry.currentBackend()
        val backend = when (requested) {
            PluginExecutionChannel.FOLLOW -> active
            PluginExecutionChannel.LOCAL ->
                backendRegistry.find(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
                    ?: throw PluginHostException("CHANNEL_UNAVAILABLE", "local execution channel is unavailable")
            PluginExecutionChannel.REMOTE -> {
                if (!active.capabilities.isRemoteEnvironment) {
                    throw PluginHostException(
                        "CHANNEL_UNAVAILABLE",
                        "remote execution channel is available only while the app is in remote mode"
                    )
                }
                backendRegistry.find(ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID)
                    ?: throw PluginHostException("CHANNEL_UNAVAILABLE", "remote execution channel is unavailable")
            }
        }
        val localInRemoteMode = requested == PluginExecutionChannel.LOCAL &&
            active.capabilities.isRemoteEnvironment
        // 远程模式下当前工作区在远端，local 通道只跑本地默认容器，不能拿宿主端某个本地工作区去绑 /root/workspace，
        // 否则命令会看到与当前会话无关的目录。
        val workspace = if (localInRemoteMode) null else workspaceRepository.workspaceForBackend(backend.id)
        if (backend.capabilities.filesystem && workspace == null &&
            requested != PluginExecutionChannel.FOLLOW && !localInRemoteMode
        ) {
            throw PluginHostException("WORKSPACE_UNAVAILABLE", "no workspace is available for ${backend.displayName}")
        }
        return PluginExecutionChannelContext(
            channel = requested,
            backend = backend,
            workspace = workspace,
            workspaceRoot = workspaceRoot(backend, workspace, localInRemoteMode),
            nativeWorkspacePath = workspace?.path?.takeIf { it.isNotBlank() }
        )
    }

    private fun workspaceRoot(
        backend: ExecutionBackend,
        workspace: Workspace?,
        localInRemoteMode: Boolean
    ): String {
        if (localInRemoteMode) {
            // 不挂工作区时相对路径落在本地容器 HOME，而不是一个并不存在的 ~/workspace。
            return (homeResolver.containerHome ?: "/root").trimEnd('/')
        }
        val currentPath = workspace?.path.orEmpty()
        return when {
            backend.capabilities.isRemoteEnvironment ->
                currentPath.ifBlank { backend.workspaceRootDisplay(currentPath) }
            backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID ->
                (homeResolver.containerHome ?: "/root").trimEnd('/') + "/workspace"
            backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID ->
                (remoteSshConnection.remoteHome ?: "/root").trimEnd('/') + "/workspace"
            else ->
                backend.workspaceRootDisplay(currentPath).ifBlank {
                    (homeResolver.containerHome ?: "/root").trimEnd('/') + "/workspace"
                }
        }
    }
}
