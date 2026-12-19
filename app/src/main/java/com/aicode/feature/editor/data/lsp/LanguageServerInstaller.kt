package com.aicode.feature.editor.data.lsp

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ContainerRuntime
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.agent.domain.container.RootfsSource
import com.aicode.feature.plugin.runtime.PluginTerminalException
import com.aicode.feature.plugin.runtime.PluginTerminalPoll
import com.aicode.feature.plugin.runtime.PluginTerminalRunner
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionMode
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 语言服务器安装结果；失败时 message 只带退出码与截断输出，供 UI 直接展示。 */
data class LanguageServerInstallResult(
    val success: Boolean,
    val message: String? = null
)

/** 按 `<pluginId>:<localId>` 记录的安装状态；放在单例里，离开页面后仍可查询。 */
data class LanguageServerInstallState(
    val running: Boolean = false,
    val ready: Boolean? = null,
    val message: String? = null
)

/**
 * 在本地容器执行插件声明的语言服务器安装命令。
 *
 * 命令来自清单的 `languageServers[].install`，首项已由清单解析限定为包管理器；这里逐项
 * 加单引号后交给固定 shell，不拼接插件提供的脚本文本。安装目录由包管理器决定，宿主只
 * 补充 LSP 进程与常见工具链使用的 PATH。
 */
@Singleton
class LanguageServerInstaller @Inject constructor(
    private val engine: LinuxContainerEngine,
    private val containerInstaller: ContainerInstaller,
    private val terminalRunner: PluginTerminalRunner,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val executionModeHolder: ExecutionModeHolder,
    @param:ApplicationContext private val appContext: Context
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, LanguageServerInstallState>>(emptyMap())
    val states: StateFlow<Map<String, LanguageServerInstallState>> = _states.asStateFlow()

    /**
     * 在插件自己的终端标签里启动安装：标签默认隐藏，离开页面后仍由终端管理器继续执行。
     */
    fun start(
        key: String,
        pluginId: String,
        command: List<String>?,
        title: String?
    ) {
        if (command.isNullOrEmpty()) return
        if (_states.value[key]?.running == true) return
        _states.update { it + (key to LanguageServerInstallState(running = true)) }
        scope.launch {
            val result = try {
                val unsupported = localProfileError()
                if (unsupported != null) {
                    LanguageServerInstallResult(false, unsupported)
                } else {
                    runInPluginTerminal(pluginId, command, title)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "安装 LSP server 失败: ${e.javaClass.simpleName}")
                LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_failed))
            }
            _states.update {
                it + (
                    key to LanguageServerInstallState(
                        running = false,
                        ready = result.success,
                        message = result.message
                    )
                )
            }
        }
    }

    /** 编辑器安装路径：在容器内同步执行，调用方等待结果后重试启动。 */
    suspend fun install(
        command: List<String>?,
        profile: ContainerProfile? = null
    ): LanguageServerInstallResult {
        if (command.isNullOrEmpty()) {
            return LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_no_command))
        }
        val target = profile ?: containerSettingsRepository.resolveRuntimeProfile(
            executionModeHolder.currentBackend().capabilities.isRemoteEnvironment
        )
        if (target.mode != ExecutionMode.LOCAL_PROOT ||
            target.runtime != ContainerRuntime.PROOT ||
            target.rootfsSource is RootfsSource.RemoteSsh
        ) {
            return LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_local_proot_only))
        }
        if (!containerInstaller.isInstalledFor(target)) {
            return LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_container_not_ready))
        }
        FileLogger.i(TAG, "安装语言服务器: ${command.first()} (${command.size} 段)")
        val result = engine.runCommandSyncWithExit(
            command = buildCommandLine(command),
            projectPath = null,
            timeoutMs = INSTALL_TIMEOUT_MS
        )
        return if (result.exitCode == 0) {
            LanguageServerInstallResult(true)
        } else {
            LanguageServerInstallResult(false, failureMessage(result.exitCode, result.output))
        }
    }

    private fun buildCommandLine(command: List<String>): String {
        val prefix = "PATH=$INSTALL_PATH"
        return (listOf(prefix) + command.map(::shellQuote)).joinToString(" ")
    }

    private suspend fun localProfileError(): String? {
        if (executionModeHolder.mode.value != ExecutionMode.LOCAL_PROOT) {
            return appContext.getString(R.string.lsp_install_local_proot_only)
        }
        val target = containerSettingsRepository.resolveRuntimeProfile(false)
        return if (target.mode != ExecutionMode.LOCAL_PROOT ||
            target.runtime != ContainerRuntime.PROOT ||
            target.rootfsSource is RootfsSource.RemoteSsh
        ) {
            appContext.getString(R.string.lsp_install_local_proot_only)
        } else {
            null
        }
    }

    private suspend fun runInPluginTerminal(
        pluginId: String,
        command: List<String>,
        title: String?
    ): LanguageServerInstallResult {
        val tabId = try {
            terminalRunner.start(pluginId, buildCommandLine(command), title)
        } catch (e: PluginTerminalException) {
            return LanguageServerInstallResult(false, terminalFailure(e))
        } catch (e: Exception) {
            FileLogger.w(TAG, "启动安装终端失败: ${e.javaClass.simpleName}")
            return LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_terminal_start_failed))
        }
        val output = StringBuilder()
        return try {
            val finished: PluginTerminalPoll? = withTimeoutOrNull(INSTALL_TIMEOUT_MS) {
                var offset = 0L
                while (true) {
                    val poll = terminalRunner.poll(pluginId, tabId, offset)
                    offset = poll.offset
                    if (poll.output.isNotEmpty()) {
                        output.append(poll.output)
                        if (output.length > MAX_OUTPUT_CHARS) {
                            output.delete(0, output.length - MAX_OUTPUT_CHARS)
                        }
                    }
                    if (poll.state != "running") {
                        return@withTimeoutOrNull poll
                    }
                    kotlinx.coroutines.delay(POLL_INTERVAL_MS)
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }
            if (finished == null) {
                LanguageServerInstallResult(false, appContext.getString(R.string.lsp_install_timeout))
            } else if (finished.exitCode == 0) {
                LanguageServerInstallResult(true)
            } else {
                LanguageServerInstallResult(
                    false,
                    failureMessage(finished.exitCode, output.toString())
                )
            }
        } finally {
            runCatching { terminalRunner.close(pluginId, tabId) }
        }
    }

    private fun terminalFailure(error: PluginTerminalException): String = when (error.code) {
        "PLUGIN_INACTIVE" -> appContext.getString(R.string.lsp_install_plugin_inactive)
        "CONTAINER_NOT_INITIALIZED" -> appContext.getString(R.string.lsp_install_container_not_ready)
        else -> appContext.getString(R.string.lsp_install_terminal_start_failed)
    }

    private fun failureMessage(exitCode: Int?, output: String): String {
        val tail = output.trim().lines().takeLast(MAX_TAIL_LINES)
            .joinToString("\n")
            .take(MAX_TAIL_CHARS)
        val headline = if (exitCode == null) {
            appContext.getString(R.string.lsp_install_abnormal_exit)
        } else {
            appContext.getString(R.string.lsp_install_exit_code, exitCode)
        }
        return if (tail.isBlank()) headline else appContext.getString(R.string.lsp_install_failed_with_output, headline, tail)
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val TAG = "LspInstaller"
        const val INSTALL_TIMEOUT_MS = 10 * 60_000L
        const val MAX_TAIL_LINES = 12
        const val MAX_TAIL_CHARS = 1_200
        const val MAX_OUTPUT_CHARS = 8_000
        const val POLL_INTERVAL_MS = 300L
        const val INSTALL_PATH =
            "/root/go/bin:/root/.local/bin:/root/.cargo/bin:/usr/local/go/bin:" +
                "/root/.aicode/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
    }
}
