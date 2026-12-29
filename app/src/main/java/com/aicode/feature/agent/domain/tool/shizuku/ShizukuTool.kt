package com.aicode.feature.agent.domain.tool.shizuku

import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.execution.domain.BoundedOutput
import com.aicode.feature.agent.domain.shizuku.ShizukuFileTransferRunner
import com.aicode.feature.agent.domain.shizuku.ShizukuManager
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferException
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferFile
import com.aicode.feature.agent.domain.shizuku.parseShizukuTransferSpecs
import com.aicode.feature.agent.domain.shizuku.resolveShizukuTransferFiles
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
 * 通过 Shizuku 执行命令的工具。
 *
 * 与 [com.aicode.feature.agent.domain.tool.container.ExecuteCommandTool]（本地容器 / 远程 SSH）不同，
 * 本工具直接作用于 Android 系统本身：可执行 `pm` / `am` / `cmd` 等系统命令。
 * 需用户已安装 Shizuku 并授予本应用权限，否则返回错误提示。
 *
 * 可选 `push` / `pull` 把工作区文件经 App 中转，与宿主临时目录 [STAGING_DIR] 互传。
 * 文件搬运由 [ShizukuFileTransferRunner] 负责，与插件 `host.shizuku.exec` 共用同一套逻辑。
 *
 * UserService 的 AIDL 调用是同步、一次性的（无逐行回传），故不实现流式输出。
 */
class ShizukuTool @Inject constructor(
    private val shizukuManager: ShizukuManager,
    private val fileAccess: FileAccessProvider,
    private val fileTransfer: ShizukuFileTransferRunner
) : AgentTool() {
    private companion object {
        const val TAG = "ShizukuTool"

        const val DEFAULT_TIMEOUT_SECONDS = 120L
        const val MAX_TIMEOUT_SECONDS = 1_800L

        const val MAX_TRANSFER_BYTES = ShizukuFileTransferRunner.MAX_TRANSFER_BYTES
        const val STAGING_DIR = ShizukuFileTransferRunner.STAGING_DIR
    }

    private val transferItemSchema = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "path" to mapOf(
                "type" to "string",
                "description" to "工作区文件路径（如 ~/workspace/xxx）"
            ),
            "name" to mapOf(
                "type" to "string",
                "description" to "宿主临时目录下的文件名，不含路径分隔符；省略时取 path 的文件名"
            )
        ),
        "required" to listOf("path")
    )

    override val name = "Shizuku"

    override val description =
        "通过 Shizuku 在宿主 Android 系统上执行 pm/am/cmd 等命令，用于辅助调试。" +
            "可选 push/pull 在工作区与宿主临时目录 $STAGING_DIR 之间搬运文件：执行前推送，执行后拉回，成功后清理临时文件。" +
            "需已安装、运行并授权 Shizuku；默认每次调用需用户确认。"

    override val permissionPolicy = ToolPermissionPolicy.ASK
    override val capabilities = setOf(ToolCapability.EXECUTE_COMMANDS)

    override val parameters: Map<String, ToolParameter> = mapOf(
        "command" to ToolParameter(
            name = "command",
            type = ParameterType.STRING,
            description = "要通过 Shizuku 执行的 Shell 命令",
            required = true
        ),
        "timeout" to ToolParameter(
            name = "timeout",
            type = ParameterType.INTEGER,
            description = "命令最长执行时间（秒），超时将被强制终止。默认 $DEFAULT_TIMEOUT_SECONDS 秒，上限 $MAX_TIMEOUT_SECONDS 秒。",
            required = false
        ),
        "push" to ToolParameter(
            name = "push",
            type = ParameterType.ARRAY,
            description = "可选。执行命令前从工作区推送到宿主临时目录 $STAGING_DIR 的文件列表，" +
                "每项 {\"path\": \"工作区路径\", \"name\": \"宿主文件名（可选）\"}；" +
                "命令中用 $STAGING_DIR/<name> 引用。单文件上限 ${MAX_TRANSFER_BYTES / 1024 / 1024}MB。",
            required = false,
            itemsSchema = transferItemSchema
        ),
        "pull" to ToolParameter(
            name = "pull",
            type = ParameterType.ARRAY,
            description = "可选。命令执行后从宿主临时目录 $STAGING_DIR 拉回工作区的文件列表，" +
                "每项 {\"path\": \"工作区路径\", \"name\": \"宿主文件名（可选）\"}；" +
                "读取 $STAGING_DIR/<name> 写入 path。",
            required = false,
            itemsSchema = transferItemSchema
        )
    )

    private fun resolveTimeoutMs(args: Map<String, JsonElement>): Long {
        val seconds = args["timeout"]?.jsonPrimitive?.longOrNull ?: DEFAULT_TIMEOUT_SECONDS
        return seconds.coerceIn(1L, MAX_TIMEOUT_SECONDS) * 1000L
    }

    private fun parseTransfers(args: Map<String, JsonElement>, key: String): Result<List<ShizukuTransferFile>> =
        runCatching {
            val specs = parseShizukuTransferSpecs(args[key], key)
            resolveShizukuTransferFiles(specs, key) { it }
        }

    private fun buildTransferSummary(push: List<ShizukuTransferFile>, pull: List<ShizukuTransferFile>): String {
        if (push.isEmpty() && pull.isEmpty()) return ""
        return buildString {
            if (push.isNotEmpty()) {
                append("已推送：")
                append(push.joinToString("；") { "${fileAccess.toDisplayPath(it.path)} → $STAGING_DIR/${it.name}" })
            }
            if (pull.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append("已拉回：")
                append(pull.joinToString("；") { "$STAGING_DIR/${it.name} → ${fileAccess.toDisplayPath(it.path)}" })
            }
        }
    }

    override fun buildPermissionRequest(
        callId: String,
        args: Map<String, JsonElement>,
        argsPreview: String
    ): PendingToolPermission {
        val command = args["command"]?.jsonPrimitive?.contentOrNull ?: "未知命令"
        val timeoutSeconds = resolveTimeoutMs(args) / 1000L
        val push = parseTransfers(args, "push").getOrDefault(emptyList())
        val pull = parseTransfers(args, "pull").getOrDefault(emptyList())
        val details = buildString {
            append("将通过 Shizuku 在 Android 系统上执行。\n超时：${timeoutSeconds} 秒")
            if (push.isNotEmpty()) {
                append("\n推送：")
                append(push.joinToString("；") { "${fileAccess.toDisplayPath(it.path)} → $STAGING_DIR/${it.name}" })
            }
            if (pull.isNotEmpty()) {
                append("\n拉回：")
                append(pull.joinToString("；") { "$STAGING_DIR/${it.name} → ${fileAccess.toDisplayPath(it.path)}" })
            }
        }
        return PendingToolPermission(
            id = callId,
            toolName = name,
            title = "确认执行 Shizuku 命令",
            summary = command,
            details = details,
            argsPreview = argsPreview
        )
    }

    override suspend fun execute(args: Map<String, JsonElement>): ToolResult {
        val command = args["command"]?.jsonPrimitive?.contentOrNull
            ?: return ToolResult.Error("缺少必需参数：command")

        val push = parseTransfers(args, "push").getOrElse {
            return ToolResult.Error("参数 push 不合法：${it.message}", "INVALID_ARGS")
        }
        val pull = parseTransfers(args, "pull").getOrElse {
            return ToolResult.Error("参数 pull 不合法：${it.message}", "INVALID_ARGS")
        }

        val state = shizukuManager.state.value
        if (state != ShizukuState.READY) {
            return ToolResult.Error("Shizuku 未就绪：${stateHint(state)}", code = "SHIZUKU_NOT_READY")
        }

        val timeoutMs = resolveTimeoutMs(args)
        return try {
            val result = fileTransfer.run(command, timeoutMs, push, pull)
            val summary = buildTransferSummary(push, pull)
            val output = BoundedOutput().apply {
                if (summary.isNotEmpty()) {
                    append(summary)
                    append("\n")
                }
                append(result.output)
            }.build()
            FileLogger.v(TAG, "Shizuku exec 完成，输出 ${result.output.length} 字符，退出码 ${result.exitCode}")
            ToolResult.Success(JsonPrimitive(output))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ShizukuTransferException) {
            FileLogger.e(TAG, "Shizuku 文件搬运失败: ${e.message}", e)
            ToolResult.Error(e.message, code = e.code)
        } catch (e: Exception) {
            FileLogger.e(TAG, "Shizuku exec 失败: $command", e)
            ToolResult.Error("执行 Shizuku 命令失败：${e.message}")
        }
    }

    private fun stateHint(state: ShizukuState): String = when (state) {
        ShizukuState.NOT_INSTALLED -> "未安装 Shizuku，请先安装并启动 Shizuku 服务"
        ShizukuState.NOT_RUNNING -> "Shizuku 服务未运行，请在 Shizuku 应用中启动服务"
        ShizukuState.PERMISSION_DENIED -> "本应用尚未获得 Shizuku 授权，请在设置中授予"
        ShizukuState.READY -> ""
    }
}
