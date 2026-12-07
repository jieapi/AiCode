package com.aicode.feature.agent.domain.container

import com.aicode.core.util.BoundedLineReader
import com.aicode.core.util.FileLogger
import com.aicode.core.util.LINE_TRUNCATED_NOTE
import com.aicode.core.util.StreamLine
import com.aicode.feature.agent.domain.tool.explorer.shellQuote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.direct.Signal
import java.io.InputStream
import java.io.InputStreamReader
import javax.inject.Inject

private const val TAG = "RemoteSshEngine"
private const val EXEC_CLOSE_TIMEOUT_MS = 1_000L

/**
 * [CommandEngine] 的远程 SSH 实现：用 sshj exec channel 在远程服务器上执行命令。
 *
 * 共享一个 [RemoteSshConnection]（持有 sshj [SSHClient]）执行命令；文件读写由 [RemoteSftpFileAccess]
 * 走另一条独立的 SFTP transport（见 [RemoteSshConnection.sftp]），两者隔离互不影响。
 *
 * 与 [LinuxContainerEngine] 的语义对应：
 * - [ensureInstalled]：建立/维持 SSH 连接（对应本地解压 rootfs）；
 * - [isContainerInstalled]：SSH 连接是否存活（对应本地 rootfs 是否就绪）；
 * - [isProvisioned]：恒 true（远程工具由用户自行保证，对应本地 apk 装包完成）；
 * - [defaultShell]：/bin/bash（远程服务器通常有 bash）。
 */
class RemoteSshEngine @Inject constructor(
    private val connection: RemoteSshConnection
) : CommandEngine {

    private val _initProgress = MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
    override val initProgress: StateFlow<ContainerInitState> = _initProgress.asStateFlow()

    private val connectMutex = Mutex()

    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = channelFlow {
        ensureInstalled()
        val effectiveTimeout = timeoutMs.coerceIn(1L, CommandEngine.MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "执行命令(远程流式) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
        val session = connection.startExecSession(buildCdCommand(command, projectPath))
        var reachedEof = false
        try {
            val reader = BoundedLineReader(InputStreamReader(session.inputStream))
            reachedEof = withTimeoutOrNull(effectiveTimeout) {
                while (true) {
                    val line = reader.readInterruptibly() ?: break
                    send(CommandEvent.Line(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text))
                }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "命令读输出异常(已保留此前输出): ${sanitizeCommandForLog(command)}", e)
            send(CommandEvent.Line("[命令执行异常：${e.message}]"))
            send(CommandEvent.Exit(null))
            return@channelFlow
        } finally {
            closeExecSession(session, terminate = !reachedEof)
        }
        if (reachedEof) {
            val exitCode = session.exitStatus
            if (exitCode != 0) FileLogger.w(TAG, "命令退出码=$exitCode: ${sanitizeCommandForLog(command)}")
            else FileLogger.v(TAG, "命令完成(退出码 0): ${sanitizeCommandForLog(command)}")
            send(CommandEvent.Exit(exitCode))
        } else {
            FileLogger.w(TAG, "命令超时(${effectiveTimeout}ms): ${sanitizeCommandForLog(command)}")
            send(CommandEvent.Line("[命令执行超时：超过 ${effectiveTimeout}ms]"))
            send(CommandEvent.Exit(null))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = withContext(Dispatchers.IO) {
        ensureInstalled()
        execCaptured(command, projectPath, timeoutMs).output
    }

    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        ensureInstalled()
        execCaptured(command, projectPath, timeoutMs)
    }

    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? {
        if (!isContainerInstalled()) return null
        return runCatching { execCaptured(command, projectPath, timeoutMs) }
            .getOrElse {
                if (it is CancellationException) throw it
                FileLogger.w(TAG, "远程命令执行失败(连接可能已断): ${sanitizeCommandForLog(command)}", it)
                null
            }
    }

    override suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        ensureInstalled()
        execCaptured(command, projectPath, timeoutMs, unbounded = true)
    }

    private suspend fun execCaptured(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean = false
    ): CommandResult = withContext(Dispatchers.IO) {
        val effectiveTimeout = timeoutMs.coerceIn(1L, CommandEngine.MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "执行命令(远程同步) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
        val session = connection.startExecSession(buildCdCommand(command, projectPath))
        val output = if (unbounded) BoundedOutput.hardCapped(MAX_UNBOUNDED_CHARS) else BoundedOutput()
        var reachedEof = false
        try {
            reachedEof = withTimeoutOrNull(effectiveTimeout) {
                suspend fun appendOutput(stream: InputStream) {
                    val reader = BoundedLineReader(InputStreamReader(stream))
                    while (true) {
                        val line = reader.readInterruptibly() ?: break
                        output.append(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text)
                        output.append("\n")
                    }
                }
                appendOutput(session.inputStream)
                appendOutput(session.errorStream)
                true
            } ?: false
        } finally {
            closeExecSession(session, terminate = !reachedEof)
        }
        val exitCode = if (reachedEof) session.exitStatus else null
        if (!reachedEof) FileLogger.w(TAG, "命令超时(${effectiveTimeout}ms): ${sanitizeCommandForLog(command)}")
        FileLogger.v(TAG, "命令完成(远程, 退出码 $exitCode，输出 ${output.totalChars} 字符): ${sanitizeCommandForLog(command)}")
        CommandResult(output.build(), exitCode, output.truncated)
    }

    private suspend fun BoundedLineReader.readInterruptibly(): StreamLine? = try {
        runInterruptible { readLine() }
    } catch (e: Exception) {
        // sshj 把读等待的线程中断转换成 InterruptedIOException。
        currentCoroutineContext().ensureActive()
        throw e
    }

    private suspend fun closeExecSession(session: Session.Command, terminate: Boolean) {
        withContext(NonCancellable) {
            withTimeoutOrNull(EXEC_CLOSE_TIMEOUT_MS) {
                runInterruptible {
                    // 只关闭此命令的 channel；提前关闭输入流会让 sshj 拒收晚到的数据。
                    if (terminate && session.isOpen) runCatching { session.signal(Signal.TERM) }
                    runCatching { session.close() }
                }
            }
        }
    }

    override fun isContainerInstalled(): Boolean = connection.isConnected()

    override fun isProvisioned(): Boolean = true

    override fun defaultShell(): String = "/bin/bash"

    override suspend fun ensureInstalled() = connectMutex.withLock {
        if (connection.isConnected()) {
            _initProgress.value = ContainerInitState.Ready
            return@withLock
        }
        _initProgress.value = ContainerInitState.InstallingPackages(line = "正在连接 SSH 服务器…")
        try {
            connection.connect()
            _initProgress.value = ContainerInitState.Ready
        } catch (e: Exception) {
            FileLogger.e(TAG, "SSH 连接失败", e)
            val friendly = friendlySshError(e)
            _initProgress.value = ContainerInitState.Failed(friendly)
            throw RuntimeException(friendly, e)
        }
    }

    /** 拼接 cd 到 projectPath 再执行 command 的完整命令；projectPath 为 null 则直接执行。
     *  优先 cd 到 ~/workspace（符号链接），让 AI 执行 pwd 时看到 ~/workspace 而非真实路径。
     *  ~/workspace 不存在（符号链接未建成）时 fallback 到 projectPath。 */
    private fun buildCdCommand(command: String, projectPath: String?): String {
        val prefix = gitCredentialEnvPrefix()
        if (projectPath == null) return prefix + command
        return prefix + "cd ~/workspace 2>/dev/null || cd ${shellQuote(projectPath)} 2>/dev/null; $command"
    }

    /**
     * 凭证经 GIT_CONFIG_* 环境变量按命令注入，includeIf 限定到工作区根。
     *
     * 不用 GIT_CONFIG_GLOBAL 接管全局配置：那会把 App 生成的文件当成唯一全局配置，
     * `git config --global`（署名、代理等）也写进该文件，注入时整份重写就会丢失；
     * 同时读不到 ~/.config/git/config 与系统级配置。环境变量只影响当前 git 进程，
     * 用户自己的全局配置照常生效。未注入时返回空串，命令完全走用户自己的 git 配置。
     */
    private fun gitCredentialEnvPrefix(): String =
        connection.gitCredentialEnvironmentPrefix()
}
