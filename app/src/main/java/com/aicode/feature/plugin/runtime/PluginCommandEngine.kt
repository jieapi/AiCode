package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.CommandEngine
import com.aicode.feature.agent.domain.container.CommandEvent
import com.aicode.feature.agent.domain.container.CommandResult
import com.aicode.feature.agent.domain.container.ContainerInitState
import com.aicode.feature.agent.domain.container.MAX_UNBOUNDED_CHARS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 基于插件 `exec` / `execStream` / `execHealth` handlers 的 [CommandEngine] 实现。
 */
internal class PluginCommandEngine(
    private val support: PluginBackendSupport
) : CommandEngine {

    private val _initProgress = MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
    override val initProgress: StateFlow<ContainerInitState> = _initProgress.asStateFlow()

    @Volatile
    private var healthy: Boolean = support.definition.handlers.execHealth == null && support.capabilities.command

    @Volatile
    private var provisionedCached: Boolean = true

    @Volatile
    private var shellCached: String = "/bin/sh"

    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        if (!support.capabilities.command) {
            emit(CommandEvent.Line("当前执行后端不支持命令执行"))
            emit(CommandEvent.Exit(null))
            return@flow
        }
        val effectiveTimeout = timeoutMs.coerceIn(1L, CommandEngine.MAX_TIMEOUT_MS)
        val streamHandler = support.definition.handlers.execStream
        if (streamHandler == null) {
            val result = runCommandSyncWithExit(command, projectPath, effectiveTimeout)
            if (result.output.isNotEmpty()) {
                result.output.lines().forEach { emit(CommandEvent.Line(it)) }
            }
            emit(CommandEvent.Exit(result.exitCode))
            return@flow
        }

        var exitEmitted = false
        try {
            val args = execArgs(command, projectPath, effectiveTimeout, unbounded = false)
            support.runtimeManager.openBinaryStream(
                pluginId = support.definition.pluginId,
                version = support.definition.pluginVersion,
                runtime = support.definition.runtime,
                handler = streamHandler,
                args = args,
                method = BACKEND_INVOKE_METHOD
            ).collect { chunk ->
                val type = chunk.meta["type"]?.stringVal()
                when {
                    type == "exit" || chunk.meta.containsKey("exitCode") -> {
                        exitEmitted = true
                        emit(CommandEvent.Exit(chunk.meta["exitCode"]?.intVal()))
                    }
                    else -> {
                        val text = chunk.meta["text"]?.stringVal()
                            ?: if (chunk.payload.isNotEmpty()) chunk.payload.toString(Charsets.UTF_8) else null
                        if (!text.isNullOrEmpty()) {
                            text.split('\n').forEach { line ->
                                if (line.isNotEmpty()) emit(CommandEvent.Line(line.trimEnd('\r')))
                            }
                        }
                    }
                }
            }
            healthy = true
            if (!exitEmitted) emit(CommandEvent.Exit(0))
        } catch (e: CancellationException) {
            throw e
        } catch (e: PluginProcessException) {
            if (e.code in BINARY_FALLBACK_CODES) {
                val result = runCommandSyncWithExit(command, projectPath, effectiveTimeout)
                if (result.output.isNotEmpty()) {
                    result.output.lines().forEach { emit(CommandEvent.Line(it)) }
                }
                emit(CommandEvent.Exit(result.exitCode))
            } else {
                FileLogger.w(PLUGIN_BACKEND_TAG, "[${support.id}] 流式命令执行异常: ${e.message}", e)
                emit(CommandEvent.Line("[命令执行异常：${e.message}]"))
                emit(CommandEvent.Exit(null))
            }
        } catch (e: Exception) {
            FileLogger.w(PLUGIN_BACKEND_TAG, "[${support.id}] 流式命令执行异常: ${e.message}", e)
            emit(CommandEvent.Line("[命令执行异常：${e.message}]"))
            emit(CommandEvent.Exit(null))
        }
    }

    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = runCommandSyncWithExit(command, projectPath, timeoutMs).output

    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = execSync(command, projectPath, timeoutMs, unbounded = false)

    override suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = execSync(command, projectPath, timeoutMs, unbounded = true)

    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? {
        if (!support.capabilities.command || !isContainerInstalled()) return null
        return runCatching { execSync(command, projectPath, timeoutMs, unbounded = false) }.getOrNull()
    }

    override fun isContainerInstalled(): Boolean = healthy

    override fun isProvisioned(): Boolean = provisionedCached

    override fun defaultShell(): String = shellCached

    override fun notReadyHint(): String? =
        if (support.capabilities.command && support.definition.handlers.exec != null) null
        else "当前执行后端不支持命令执行"

    override suspend fun ensureInstalled() {
        if (!support.capabilities.command) {
            val msg = "当前执行后端不支持命令执行"
            _initProgress.value = ContainerInitState.Failed(msg)
            throw IllegalStateException(msg)
        }
        val healthHandler = support.definition.handlers.execHealth
        if (healthHandler == null) {
            healthy = true
            _initProgress.value = ContainerInitState.Ready
            return
        }
        _initProgress.value = ContainerInitState.InstallingPackages(line = "正在检查后端环境…")
        try {
            val obj = support.callJson(
                handler = healthHandler,
                args = buildJsonObject { put("backendId", support.id) },
                timeoutMs = BACKEND_HEALTH_TIMEOUT_MS
            )
            val ready = obj["ready"]?.booleanVal()
                ?: obj["healthy"]?.booleanVal()
                ?: obj["ok"]?.booleanVal()
                ?: true
            provisionedCached = obj["provisioned"]?.booleanVal() ?: true
            obj["shell"]?.stringVal()?.takeIf { it.isNotBlank() }?.let { shellCached = it }
            if (ready) {
                healthy = true
                _initProgress.value = ContainerInitState.Ready
            } else {
                healthy = false
                val reason = obj["message"]?.stringVal()?.takeIf { it.isNotBlank() }
                    ?: obj["reason"]?.stringVal()?.takeIf { it.isNotBlank() }
                    ?: "执行后端未就绪"
                _initProgress.value = ContainerInitState.Failed(reason)
                throw IllegalStateException(reason)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            healthy = false
            val msg = e.message ?: "后端健康检查失败"
            _initProgress.value = ContainerInitState.Failed(msg)
            throw e
        }
    }

    private suspend fun execSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean
    ): CommandResult = withContext(Dispatchers.IO) {
        val handler = support.definition.handlers.exec
        if (!support.capabilities.command || handler == null) {
            return@withContext CommandResult("当前执行后端不支持命令执行", null)
        }
        val effectiveTimeout = timeoutMs.coerceIn(1L, CommandEngine.MAX_TIMEOUT_MS)
        try {
            val obj = support.callJson(
                handler = handler,
                args = execArgs(command, projectPath, effectiveTimeout, unbounded),
                timeoutMs = effectiveTimeout + BACKEND_RPC_OVERHEAD_MS
            )
            healthy = true
            val rawOutput = obj["output"]?.stringVal() ?: ""
            val exitCode = obj["exitCode"]?.intVal()
            val truncatedFlag = obj["truncated"]?.booleanVal() ?: false
            if (unbounded && rawOutput.length > MAX_UNBOUNDED_CHARS) {
                CommandResult(rawOutput.take(MAX_UNBOUNDED_CHARS), exitCode, outputTruncated = true)
            } else {
                CommandResult(rawOutput, exitCode, outputTruncated = truncatedFlag)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(PLUGIN_BACKEND_TAG, "[${support.id}] 命令执行失败: ${e.message}", e)
            CommandResult("Error: ${e.message}", null)
        }
    }

    private fun execArgs(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean
    ): JsonObject = buildJsonObject {
        put("backendId", support.id)
        put("command", command)
        if (projectPath != null) put("projectPath", projectPath)
        put("timeoutMs", timeoutMs)
        if (unbounded) put("unbounded", true)
    }
}
