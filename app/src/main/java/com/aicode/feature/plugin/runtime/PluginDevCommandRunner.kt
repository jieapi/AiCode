package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ContainerNotInitializedException
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.execution.domain.LinuxContainerEngine
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.execution.domain.TerminalTabStatus
import com.aicode.feature.plugin.domain.PluginRuntime
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** 开发目录命令的结果；[message] 为失败时截断后的终端输出。 */
sealed interface PluginDevCommandResult {
    data object Success : PluginDevCommandResult
    data class Failed(val message: String) : PluginDevCommandResult
}

/**
 * 在开发目录执行开发模式需要的命令：缺少依赖时安装依赖、保存后执行项目自己的 build 脚本。
 * 容器只执行固定的安装命令与项目 package.json 里登记的 build 脚本。
 */
@Singleton
class PluginDevCommandRunner @Inject constructor(
    private val installer: ContainerInstaller,
    private val engine: LinuxContainerEngine,
    private val terminalProvider: TerminalSessionProvider,
    private val executionModeHolder: ExecutionModeHolder,
    @param:ApplicationContext private val appContext: Context
) {
    /** 项目 package.json 登记了 build 脚本时才需要构建；纯 JS / Python 项目直接读取目录。 */
    fun needsBuild(dir: File): Boolean {
        val file = File(dir, "package.json")
        if (!file.isFile) return false
        val scripts = runCatching {
            Json.parseToJsonElement(file.readText()).jsonObject["scripts"]?.jsonObject
        }.getOrNull() ?: return false
        return scripts["build"]?.toString()?.takeIf { it != "null" }?.isNotBlank() == true
    }

    suspend fun installDependencies(dir: File, pluginId: String): PluginDevCommandResult {
        val missing = missingCommands("node", "npm")
        if (missing.isNotEmpty()) return failed(appContext.getString(R.string.plugin_deps_missing_tools, missing.joinToString(", ")))
        return run(
            pluginId,
            "cd ${shellQuote(installer.containerPathFor(dir))} && npm install --no-audit --no-fund",
            appContext.getString(R.string.plugin_dev_deps_tab_title, pluginId)
        )
    }

    suspend fun build(dir: File, pluginId: String, skipPages: Boolean): PluginDevCommandResult {
        val missing = missingCommands("node", "npm")
        if (missing.isNotEmpty()) return failed(appContext.getString(R.string.plugin_deps_missing_tools, missing.joinToString(", ")))
        val skip = if (skipPages) "AICODE_SKIP_PAGE_BUILD=1 " else ""
        return run(
            pluginId,
            "cd ${shellQuote(installer.containerPathFor(dir))} && ${skip}npm run build",
            appContext.getString(R.string.plugin_dev_build_tab_title, pluginId)
        )
    }

    /** 在插件自己的终端标签里执行命令并等待结束；返回非零退出码或超时都视为失败。 */
    suspend fun run(pluginId: String, command: String, title: String): PluginDevCommandResult =
        withContext(Dispatchers.IO) {
            val tabId = try {
                terminalProvider.startPluginCommand(command, title, pluginId)
            } catch (e: ContainerNotInitializedException) {
                return@withContext failed(e.message.orEmpty())
            } catch (e: Exception) {
                return@withContext failed(e.message ?: e.javaClass.simpleName)
            }
            var output = ""
            var status: TerminalTabStatus? = null
            try {
                val completed = withTimeoutOrNull(COMMAND_TIMEOUT_MS) {
                    while (true) {
                        terminalProvider.getTabOutput(tabId)?.let { output = it.takeLast(MAX_OUTPUT_CHARS) }
                        status = terminalProvider.tabStatus(tabId)
                        val current = status
                        if (current == null || !current.running) return@withTimeoutOrNull true
                        delay(POLL_INTERVAL_MS)
                    }
                    false
                } ?: false
                val result: PluginDevCommandResult = when {
                    !completed -> failed(appContext.getString(R.string.plugin_deps_timeout))
                    status == null -> failed(output.ifBlank { appContext.getString(R.string.plugin_deps_terminal_closed) })
                    status?.exitCode == 0 -> PluginDevCommandResult.Success
                    else -> {
                        val tail = output.lines().takeLast(MAX_TAIL_LINES).joinToString("\n").take(MAX_TAIL_CHARS)
                        failed(tail.ifBlank { appContext.getString(R.string.plugin_deps_no_output) })
                    }
                }
                result
            } finally {
                runCatching { terminalProvider.closeTab(tabId) }
            }
        }

    private fun failed(message: String): PluginDevCommandResult = PluginDevCommandResult.Failed(message)

    private suspend fun missingCommands(vararg commands: String): List<String> =
        commands.filter { name ->
            val result = runCatching {
                engine.runCommandSyncWithExit("command -v ${shellQuote(name)}", projectPath = null, timeoutMs = CHECK_TIMEOUT_MS)
            }.getOrNull()
            result == null || result.exitCode != 0
        }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val COMMAND_TIMEOUT_MS = 10 * 60_000L
        const val CHECK_TIMEOUT_MS = 30_000L
        const val MAX_TAIL_LINES = 30
        const val MAX_TAIL_CHARS = 2_000
        const val MAX_OUTPUT_CHARS = 16_000
        const val POLL_INTERVAL_MS = 300L
    }
}
