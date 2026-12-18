package com.aicode.feature.workspace.data.repository

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.ConnectionState
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.container.RemoteSshConnection
import com.aicode.feature.credentials.data.CredentialInjectSettingsRepository
import com.aicode.feature.credentials.domain.repository.CredentialRepository
import com.aicode.feature.workspace.domain.PathHomeResolver
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 远程 SSH 后端的工作区访问：目录位于 `remoteWorkspacePath` 下，通过 exec 操作。 */
internal class RemoteSshWorkspaceAccess(
    private val executionBackendRegistry: ExecutionBackendRegistry,
    private val remoteSshConnection: RemoteSshConnection,
    private val pathHomeResolver: PathHomeResolver,
    private val credentialInjectSettings: CredentialInjectSettingsRepository,
    private val credentialRepository: CredentialRepository
) : WorkspaceAccess {

    /** 等待 SSH 连接进入 CONNECTED 或 FAILED；后端实例在等待期间变化时抛取消异常。 */
    suspend fun waitForConnection(
        backend: ExecutionBackend,
        instanceId: String,
        checkCurrent: suspend () -> Unit
    ) {
        val state = withTimeoutOrNull(5_000) {
            combine(remoteSshConnection.connectionState, executionBackendRegistry.activeBackend) { state, active ->
                if (active !== backend || active.instanceId != instanceId) {
                    throw CancellationException("Workspace backend changed")
                }
                state
            }.first { it == ConnectionState.CONNECTED || it == ConnectionState.FAILED }
        }
        checkCurrent()
        if (state == ConnectionState.FAILED) {
            FileLogger.w(WORKSPACE_TAG, "SSH 连接失败，工作区保持空")
        }
    }

    /** 远程模式：确保 remoteWorkspacePath 存在（用户填写的路径可能尚不存在），不存在则 mkdir -p 创建。
     *  @return 是否成功；连接不可用时不提示直接返回 false。 */
    suspend fun ensureWorkspaceRoot(
        checkCurrent: suspend () -> Unit,
        onCreateFailed: suspend () -> Unit
    ): Boolean {
        val cfg = remoteSshConnection.config ?: return false
        if (!remoteSshConnection.isConnected()) return false
        val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
        if (wsRoot.isEmpty()) return false
        val exit = execRemoteExit("mkdir -p ${shellQuote(wsRoot)}")
        checkCurrent()
        if (exit != 0) {
            FileLogger.w(WORKSPACE_TAG, "创建远程工作区根目录失败: $wsRoot (exit=$exit)")
            onCreateFailed()
            return false
        }
        return true
    }

    /** 按 SSH 配置把凭证注入配置上传到工作区目录。 */
    suspend fun syncCredentials(workspacePath: String, checkCurrent: suspend () -> Unit) {
        val config = remoteSshConnection.config ?: return
        val key = credentialInjectSettings.serverKey(config.host, config.port)
        if (!credentialInjectSettings.isAutoInjectEnabled(key)) return
        val credentials = credentialRepository.getAll().first()
        checkCurrent()
        remoteSshConnection.uploadGitCredentialConfig(credentials, workspacePath)
    }

    /** exec 列出 remoteWorkspacePath 下的子目录作为工作区（不用 SFTP，避免 sshj Buffer bug）。 */
    override suspend fun listWorkspaces(backend: ExecutionBackend): List<Workspace> {
        val cfg = remoteSshConnection.config ?: return emptyList()
        if (!remoteSshConnection.isConnected()) return emptyList()
        val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
        return runCatching {
            // 目录名可含空格，不能交给 xargs/basename 按空白分词（会把 "new api" 拆成两条），
            // 用 glob 逐项原样输出目录名。
            val output = execRemote(
                "cd ${shellQuote(wsRoot)} 2>/dev/null || exit 0; " +
                    "for d in */; do [ -d \"\$d\" ] && printf '%s\\0' \"\${d%/}\"; done"
            )
            if (output.isEmpty()) emptyList()
            else output.split('\u0000').filter { it.isNotEmpty() }
                .sortedBy { it.lowercase() }
                .map {
                    Workspace(
                        name = it,
                        path = "$wsRoot/$it",
                        type = WorkspaceType.REMOTE,
                        backendId = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
                    )
                }
        }.getOrElse {
            FileLogger.w(WORKSPACE_TAG, "远程工作区列表失败: $wsRoot", it)
            emptyList()
        }
    }

    override suspend fun createWorkspace(
        backend: ExecutionBackend,
        name: String,
        existingNames: Set<String>,
        checkCurrent: suspend () -> Unit
    ): Workspace? {
        val cfg = remoteSshConnection.config ?: return null
        if (!remoteSshConnection.isConnected()) return null
        val wsRoot = pathHomeResolver.expandHome(cfg.remoteWorkspacePath.trimEnd('/'))
        val remotePath = "$wsRoot/$name"
        checkCurrent()
        if (execRemoteExit("test -d ${shellQuote(remotePath)}") == 0) {
            FileLogger.w(WORKSPACE_TAG, "新建工作区失败：已存在 '$name'")
            return null
        }
        checkCurrent()
        if (execRemoteExit("mkdir -p ${shellQuote(remotePath)}") != 0) return null
        return Workspace(
            name = name,
            path = remotePath,
            type = WorkspaceType.REMOTE,
            backendId = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        )
    }

    override suspend fun deleteWorkspace(
        backend: ExecutionBackend,
        target: Workspace,
        checkCurrent: suspend () -> Unit
    ): Boolean {
        val cfg = remoteSshConnection.config ?: return false
        val root = pathHomeResolver.expandHome(cfg.remoteWorkspacePath).trimEnd('/')
        if (target.path.substringBeforeLast('/') != root || target.path.substringAfterLast('/') in setOf("", ".", "..")) {
            return false
        }
        checkCurrent()
        return execRemoteExit("rm -rf -- ${shellQuote(target.path)}") == 0
    }

    override fun fallbackPath(): String? =
        remoteSshConnection.config?.remoteWorkspacePath
            ?.let { pathHomeResolver.expandHome(it) }
            ?.takeIf { it.isNotBlank() }

    /** 同步执行远程命令并返回 stdout（供工作区列表用）。 */
    private suspend fun execRemote(command: String): String =
        withContext(Dispatchers.IO) {
            val session = remoteSshConnection.startExecSession(command)
            try {
                val output = java.io.BufferedReader(java.io.InputStreamReader(session.inputStream)).readText()
                runCatching { session.close() }
                output
            } catch (e: Exception) {
                runCatching { session.close() }
                throw e
            }
        }

    /** 同步执行远程命令并返回退出码。 */
    private suspend fun execRemoteExit(command: String): Int =
        withContext(Dispatchers.IO) {
            val session = remoteSshConnection.startExecSession(command)
            try {
                java.io.BufferedReader(java.io.InputStreamReader(session.inputStream)).readText()
                runCatching { session.close() }
                session.exitStatus ?: -1
            } catch (e: Exception) {
                runCatching { session.close() }
                -1
            }
        }

    /** 单引号转义，保证 shell 命令安全。 */
    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
}
