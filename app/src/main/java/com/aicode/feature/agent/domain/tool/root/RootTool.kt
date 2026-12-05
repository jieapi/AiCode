package com.aicode.feature.agent.domain.tool.root

import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BoundedOutput
import com.aicode.feature.agent.domain.root.RootManager
import com.aicode.feature.agent.domain.root.RootState
import com.aicode.feature.agent.domain.tool.AgentTool
import com.aicode.feature.agent.domain.tool.ParameterType
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolCapability
import com.aicode.feature.agent.domain.tool.ToolParameter
import com.aicode.feature.agent.domain.tool.ToolPermissionPolicy
import com.aicode.feature.agent.domain.tool.ToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject

/**
 * 以 root（uid=0）身份在宿主 Android 系统上执行命令的工具。
 *
 * 与 [com.aicode.feature.agent.domain.tool.container.ExecuteCommandTool]（本地容器 / 远程 SSH）
 * 和 [com.aicode.feature.agent.domain.tool.shizuku.ShizukuTool]（adb shell，uid=2000）三者分工：
 * - `Bash`：容器内 Linux，与手机系统隔离；
 * - `Shizuku`：系统命令但受 shell 身份限制（不能写 /data/data、不能改 system 分区）；
 * - `Root`：真正 uid=0，可直接读写应用私有目录、系统属性、SELinux 相关配置等。
 *
 * 不传 `command` 时只做 root 状态探测（设备是否 root、su 路径、Android 版本），
 * 让 AI 先确认能力边界再决定后续动作。
 */
class RootTool @Inject constructor(
    private val rootManager: RootManager
) : AgentTool() {
    private companion object {
        const val TAG = "RootTool"

        const val DEFAULT_TIMEOUT_SECONDS = 120L
        const val MAX_TIMEOUT_SECONDS = 1_800L
    }

    override val name = "Root"

    override val description =
        "以 root（uid=0）身份在宿主 Android 系统上执行 Shell 命令，可读写应用私有目录、系统属性与 " +
            "需要 root 的 system/bin 命令。不传 command 时只探测 root 状态（是否已 root、su 路径、系统版本）。" +
            "首次调用会触发 root 管理应用的授权弹窗；默认每次调用需用户确认。"

    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.EXECUTE_COMMANDS)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "command" to ToolParameter(
            name = "command",
            type = ParameterType.STRING,
            description = "要执行的 Shell 命令（由设备上的 root shell 解析，支持管道/重定向/&&）。省略或留空表示只探测 root 状态。",
            required = false
        ),
        "timeout" to ToolParameter(
            name = "timeout",
            type = ParameterType.INTEGER,
            description = "命令最长执行时间（秒），超时将被强制终止。默认 $DEFAULT_TIMEOUT_SECONDS 秒，上限 $MAX_TIMEOUT_SECONDS 秒。",
            required = false
        )
    )

    private fun resolveTimeoutMs(args: Map<String, JsonElement>): Long {
        val seconds = args["timeout"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TIMEOUT_SECONDS
        return seconds.coerceIn(1L, MAX_TIMEOUT_SECONDS) * 1000L
    }

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val command = args["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val timeoutSeconds = resolveTimeoutMs(args) / 1000L
        return if (command.isEmpty()) {
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "确认探测 root 权限",
                summary = "探测设备 root 状态（会触发 su 授权弹窗）",
                details = "将以 su 身份执行 `id` 探测 uid。root 管理应用可能弹出授权请求。",
                argsPreview = argsPreview
            )
        } else {
            PendingToolPermission(
                id = callId,
                toolName = name,
                title = "确认执行 root 命令",
                summary = command,
                details = "将以 root（uid=0）在宿主 Android 系统上执行，权限高于 Shizuku 的 adb shell。\n超时：${timeoutSeconds} 秒",
                argsPreview = argsPreview
            )
        }
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val command = args["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        return try {
            if (command.isEmpty()) {
                probeOnly()
            } else {
                runRootCommand(command, resolveTimeoutMs(args))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "root 命令执行失败: $command", e)
            ToolResult.Error("执行 root 命令失败：${e.message}", code = "ROOT_EXEC_FAILED")
        }
    }

    private suspend fun probeOnly(): ToolResult {
        val state = rootManager.refreshState()
        val report = buildString {
            appendLine(rootManager.describeEnvironment())
            appendLine()
            append(
                when (state) {
                    RootState.READY -> "结论：可用 root 命令。"
                    RootState.DENIED ->
                        "结论：su 存在但未获授权。请在 root 管理应用（Magisk / KernelSU 等）中允许本应用，" +
                            "然后重试。"
                    RootState.NOT_ROOTED ->
                        "结论：设备未 root，无法使用 root 命令。可改用 Shizuku（adb shell 身份）或本地容器。"
                }
            )
        }
        return ToolResult.Success(JsonPrimitive(report))
    }

    private suspend fun runRootCommand(command: String, timeoutMs: Long): ToolResult {
        val result = rootManager.runCommand(command, timeoutMs)
        val output = BoundedOutput().apply { append(result.output) }.build()

        // su 在被拒/缺失时没有真实输出，补一句人话，避免模型把空输出当成命令执行成功。
        val hint = when (result.exitCode) {
            RootManager.EXIT_NO_SU -> "未找到 su：设备未 root。"
            RootManager.EXIT_DENIED -> "su 拒绝授权：请在 root 管理应用中允许本应用。"
            RootManager.EXIT_TIMEOUT -> "命令超时：进程已被强制终止。"
            RootManager.EXIT_SPAWN_FAILED -> "su 进程启动失败。"
            else -> null
        }

        val text = buildString {
            append(output.ifBlank { "(无输出)" })
            if (hint != null) {
                appendLine()
                appendLine()
                append(hint)
            }
            appendLine()
            appendLine()
            append("退出码：${result.exitCode}")
        }

        return if (result.isSuccess) {
            ToolResult.Success(JsonPrimitive(text))
        } else {
            ToolResult.Error(text, code = "ROOT_EXIT_${result.exitCode}")
        }
    }
}