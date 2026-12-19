package com.aicode.feature.execution.domain
import com.aicode.core.util.FileLogger
import com.aicode.core.util.shellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// 与 RemoteSshConnection 共用日志标签，便于按连接统一过滤
private const val TAG = "RemoteSshConnection"

/**
 * 远程 Git 凭据注入：把 App 保存的凭据写到远程 `~/.aicode/`（store 文件、helper 脚本与 credential 配置），
 * 并生成命令执行时要附加的 `GIT_CONFIG_*` 环境前缀（见 [RemoteSshEngine]）。
 *
 * 已注入的工作区根集合由 [connection] 持有，随连接断开一起清空。
 */
internal class RemoteGitCredentials(
    private val connection: RemoteSshConnection,
    private val containerInstaller: ContainerInstaller,
    private val fileWriter: RemoteFileWriter,
    private val credentialSource: SshCredentialSource
) {
    private val credentialSyncMutex = Mutex()

    /** 注入凭据（列表取自 [SshCredentialSource]）；语义与参数见 [RemoteSshConnection.uploadGitCredentialConfig]。 */
    suspend fun upload(workspaceRoot: String): Boolean =
        credentialSyncMutex.withLock {
            if (connection.execClient == null) return@withLock false
            val home = connection.remoteHome ?: return@withLock false
            val aicodeDir = home.trimEnd('/') + "/.aicode"
            val wsRoot = workspaceRoot.trimEnd('/').ifEmpty { return@withLock false }
            val credentials = credentialSource.gitCredentials()
            withContext(Dispatchers.IO) {
                try {
                    val creds = credentials.joinToString("\n") { c ->
                        "https://${enc(c.username)}:${enc(c.token)}@${c.host}"
                    }.let { if (it.isNotEmpty()) "$it\n" else "" }

                    // 上传 credential helper 脚本（本地由 ContainerInstaller 提取），配置为唯一 helper；
                    // 服务器上没有 App，用 AICODE_CRED_NO_PROMPT 让未命中时直接空退出而非等待弹窗。
                    containerInstaller.extractCredentialHelper()
                    val helperScript = java.io.File(containerInstaller.aicodeDir, "git-credential-aicode").readText()
                    check(helperScript.isNotBlank()) { "Git credential helper is empty" }
                    val remoteHelperScript = helperScript.replaceFirst(
                        "#!/bin/sh\n",
                        "#!/bin/sh\nexport AICODE_CRED_NO_PROMPT=1\n"
                    )

                    connection.withSftpChannel { sftp ->
                        sftp.mkdirs(aicodeDir)
                        fileWriter.write(sftp, "$aicodeDir/git-credential-aicode", remoteHelperScript.toByteArray(Charsets.UTF_8), executable = true)
                        fileWriter.write(sftp, "$aicodeDir/git-credentials", encodeCreds(creds).toByteArray(Charsets.UTF_8))

                        val credentialConfig = buildString {
                            append("[credential]\n")
                            append("    helper = !AICODE_CRED_NO_PROMPT=1 $aicodeDir/git-credential-aicode\n")
                        }
                        fileWriter.write(sftp, "$aicodeDir/gitconfig.credential", credentialConfig.toByteArray(Charsets.UTF_8))
                    }
                    connection.gitCredentialWorkspaceRoots = connection.gitCredentialWorkspaceRoots + wsRoot
                    FileLogger.i(TAG, "已注入 git 凭据到远程 $aicodeDir（限定 $wsRoot/）")
                    true
                } catch (e: Exception) {
                    FileLogger.w(TAG, "注入 git 凭据到远程失败", e)
                    false
                }
            }
        }

    /** 撤销注入；语义见 [RemoteSshConnection.removeGitCredentialConfig]。 */
    suspend fun remove(): Boolean = credentialSyncMutex.withLock {
        // 先停用当前进程的环境注入；远程文件删除失败也不能继续使用旧凭据。
        connection.gitCredentialWorkspaceRoots = emptySet()
        val home = connection.remoteHome ?: return@withLock false
        if (connection.execClient == null) return@withLock false
        val aicodeDir = home.trimEnd('/') + "/.aicode"
        withContext(Dispatchers.IO) {
            try {
                connection.withSftpChannel { sftp ->
                    listOf("gitconfig.credential", "git-credentials", "git-credential-aicode").forEach { name ->
                        val path = "$aicodeDir/$name"
                        if (sftp.statExistence(path) != null) sftp.rm(path)
                    }
                }
                FileLogger.i(TAG, "已撤销远程 git 凭据注入")
                true
            } catch (e: Exception) {
                FileLogger.w(TAG, "撤销远程 git 凭据注入失败", e)
                false
            }
        }
    }

    /** 生成命令环境前缀；语义见 [RemoteSshConnection.gitCredentialEnvironmentPrefix]。 */
    fun environmentPrefix(workspacePath: String? = null): String {
        val roots = connection.gitCredentialWorkspaceRoots
        if (roots.isEmpty()) return ""
        val selected = if (workspacePath == null) {
            roots.sorted()
        } else {
            val target = workspacePath.trimEnd('/')
            roots.filter { target == it || target.startsWith("$it/") }.sorted()
        }
        if (selected.isEmpty()) return ""
        val home = connection.remoteHome?.trimEnd('/') ?: return ""
        val credentialFile = shellQuote("$home/.aicode/gitconfig.credential")
        return buildString {
            append("export GIT_CONFIG_COUNT=${selected.size}; ")
            selected.forEachIndexed { index, wsRoot ->
                append("export GIT_CONFIG_KEY_$index=")
                append(shellQuote("includeIf.gitdir:$wsRoot/.path"))
                append("; export GIT_CONFIG_VALUE_$index=")
                append(credentialFile)
                append("; ")
            }
        }
    }

    private fun enc(part: String): String = java.net.URLEncoder.encode(part, "UTF-8")

    /** 与 app 侧一致的编码：base64 后整体反转（属混淆，非加密）。 */
    private fun encodeCreds(plain: String): String =
        android.util.Base64.encodeToString(plain.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP).reversed()
}
