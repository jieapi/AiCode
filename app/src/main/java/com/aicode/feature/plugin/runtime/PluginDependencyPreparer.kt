package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ContainerNotInitializedException
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** 依赖准备结果；UI 按类型展示状态与原因。 */
sealed interface PluginDependencyResult {
    /** 依赖已就绪；[hash] 是依赖输入文件的摘要，文件变化后需要重新准备。 */
    data class Ready(val hash: String) : PluginDependencyResult

    /** 容器里缺少 node/npm 或 python3/venv，引导用户去终端「环境安装」。 */
    data class MissingRuntime(val message: String) : PluginDependencyResult

    /** 安装命令失败，[message] 带截断后的输出。 */
    data class Failed(val message: String, val code: String? = null) : PluginDependencyResult
}

/**
 * 在本地容器准备插件运行时依赖。
 *
 * 依赖清单由宿主读取和裁剪，npm 只看到生产 dependencies；容器只执行固定的安装命令，
 * 不负责解析插件包里的 devDependencies，也不接收插件提供的 shell 片段。
 */
@Singleton
class PluginDependencyPreparer @Inject constructor(
    private val installer: ContainerInstaller,
    private val engine: LinuxContainerEngine,
    private val terminalProvider: TerminalSessionProvider,
    private val containerSettingsRepository: ContainerSettingsRepository,
    private val executionModeHolder: ExecutionModeHolder,
    @param:ApplicationContext private val appContext: Context
) {

    suspend fun prepare(runtime: PluginRuntime): PluginDependencyResult {
        val dependency = runtime.dependencies
            ?: return PluginDependencyResult.Ready("")
        val profile = containerSettingsRepository.resolveRuntimeProfile(
            executionModeHolder.currentBackend().capabilities.isRemoteEnvironment
        )
        engine.notReadyHintFor(profile)?.let {
            return PluginDependencyResult.MissingRuntime(it)
        }

        val missing = if (dependency.tool == "npm") checkCommands("node", "npm")
        else checkCommands("python3")
        if (missing.isNotEmpty()) {
            return PluginDependencyResult.MissingRuntime(
                appContext.getString(
                    R.string.plugin_deps_missing_tools,
                    missing.joinToString(appContext.getString(R.string.common_list_separator))
                )
            )
        }

        return when (dependency.tool) {
            "npm" -> prepareNpm(runtime)
            "pip" -> preparePip(runtime, dependency.file)
            else -> PluginDependencyResult.Failed(appContext.getString(R.string.plugin_deps_unsupported_tool, dependency.tool))
        }
    }

    private suspend fun prepareNpm(runtime: PluginRuntime): PluginDependencyResult {
        val dependencyFile = runtime.dependencies?.file
            ?: return PluginDependencyResult.Failed(appContext.getString(R.string.plugin_deps_missing_manifest))
        val tempDir = File(runtime.installDir.parentFile, ".deps-${UUID.randomUUID()}")
        return try {
            val packageJson = productionPackageJson(dependencyFile)
            if (!tempDir.mkdirs()) throw IOException(appContext.getString(R.string.plugin_deps_create_dir_failed))
            File(tempDir, "package.json").writeText(packageJson)
            val tempPath = shellQuote(installer.containerPathFor(tempDir))
            val command = "cd $tempPath && npm install --no-save --package-lock=false --no-audit --no-fund"
            FileLogger.i(TAG, "[${runtime.pluginId}] 准备依赖: npm ${dependencyFile.name}")
            val result = runCommand(runtime.pluginId, command, appContext.getString(R.string.plugin_deps_tab_title, runtime.pluginId))
            if (result.exitCode != 0) {
                FileLogger.w(TAG, "[${runtime.pluginId}] 依赖安装失败 exitCode=${result.exitCode}")
                return PluginDependencyResult.Failed(tail(result.output))
            }
            val installed = File(tempDir, "node_modules")
            if (!installed.isDirectory) return PluginDependencyResult.Failed(appContext.getString(R.string.plugin_deps_npm_no_node_modules))
            replaceNodeModules(runtime.installDir, installed)
            PluginDependencyResult.Ready(sha256(dependencyFile))
        } catch (e: Exception) {
            FileLogger.w(TAG, "[${runtime.pluginId}] 依赖准备失败", e)
            PluginDependencyResult.Failed(
                    appContext.getString(
                        R.string.plugin_deps_install_failed, e.message ?: e.javaClass.simpleName
                    )
                )
        } finally {
            deleteTree(tempDir)
        }
    }

    private suspend fun preparePip(runtime: PluginRuntime, dependencyFile: File): PluginDependencyResult {
        val dir = shellQuote(installer.containerPathFor(runtime.installDir))
        val file = shellQuote(installer.containerPathFor(dependencyFile))
        val command = "cd $dir && python3 -m venv .venv && .venv/bin/pip install --disable-pip-version-check -r $file"
        FileLogger.i(TAG, "[${runtime.pluginId}] 准备依赖: pip ${dependencyFile.name}")
        val result = runCommand(runtime.pluginId, command, appContext.getString(R.string.plugin_deps_tab_title, runtime.pluginId))
        if (result.exitCode != 0) {
            FileLogger.w(TAG, "[${runtime.pluginId}] 依赖安装失败 exitCode=${result.exitCode}")
            return PluginDependencyResult.Failed(tail(result.output))
        }
        return PluginDependencyResult.Ready(sha256(dependencyFile))
    }

    private fun productionPackageJson(file: File): String {
        val source = Json.parseToJsonElement(file.readText()).jsonObject
        val production = buildJsonObject {
            source["name"]?.let { put("name", it) }
            source["version"]?.let { put("version", it) }
            put("private", true)
            put("dependencies", source["dependencies"] ?: JsonObject(emptyMap()))
        }
        return Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), production)
    }

    private suspend fun runCommand(pluginId: String, command: String, title: String): CommandResult {
        val tabId = try {
            terminalProvider.startPluginCommand(command, title, pluginId)
        } catch (e: ContainerNotInitializedException) {
            return CommandResult(1, e.message.orEmpty())
        } catch (e: Exception) {
            return CommandResult(1, e.message ?: e.javaClass.simpleName)
        }
        var output = ""
        var status: com.aicode.feature.terminal.domain.TerminalTabStatus? = null
        return try {
            val completed = withTimeoutOrNull(PREPARE_TIMEOUT_MS) {
                while (true) {
                    terminalProvider.getTabOutput(tabId)?.let { output = it.takeLast(MAX_OUTPUT_CHARS) }
                    status = terminalProvider.tabStatus(tabId)
                    val current = status
                    if (current == null || !current.running) return@withTimeoutOrNull true
                    kotlinx.coroutines.delay(POLL_INTERVAL_MS)
                }
                false
            } ?: false
            when {
                !completed -> CommandResult(1, appContext.getString(R.string.plugin_deps_timeout))
                status == null -> CommandResult(1, output.ifBlank { appContext.getString(R.string.plugin_deps_terminal_closed) })
                else -> CommandResult(status?.exitCode ?: 1, output)
            }
        } finally {
            runCatching { terminalProvider.closeTab(tabId) }
        }
    }

    private data class CommandResult(val exitCode: Int, val output: String)

    private suspend fun checkCommands(vararg commands: String): List<String> {
        val missing = mutableListOf<String>()
        commands.forEach { name ->
            val result = runCatching {
                engine.runCommandSyncWithExit(
                    "command -v ${shellQuote(name)}",
                    projectPath = null,
                    timeoutMs = CHECK_TIMEOUT_MS
                )
            }.getOrNull()
            if (result == null || result.exitCode != 0) missing += name
        }
        return missing
    }

    private fun replaceNodeModules(pluginDir: File, source: File) {
        val target = File(pluginDir, "node_modules")
        deleteTree(target)
        source.copyRecursively(target, overwrite = true)
    }

    private fun deleteTree(file: File) {
        if (!Files.exists(file.toPath(), NOFOLLOW_LINKS)) return
        Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun sha256(file: File): String = PluginPackageReader.sha256Hex(file.readBytes())

    private fun tail(output: String): String {
        val lines = output.trim().lines().takeLast(MAX_TAIL_LINES).joinToString("\n")
        return lines.take(MAX_TAIL_CHARS).ifBlank { appContext.getString(R.string.plugin_deps_no_output) }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val TAG = "PluginDeps"
        const val PREPARE_TIMEOUT_MS = 10 * 60_000L
        const val CHECK_TIMEOUT_MS = 30_000L
        const val MAX_TAIL_LINES = 20
        const val MAX_TAIL_CHARS = 2_000
        const val MAX_OUTPUT_CHARS = 16_000
        const val POLL_INTERVAL_MS = 300L
    }
}
