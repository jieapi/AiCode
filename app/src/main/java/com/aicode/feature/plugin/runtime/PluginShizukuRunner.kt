package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.shizuku.ShizukuFileTransferRunner
import com.aicode.feature.agent.domain.shizuku.ShizukuManager
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferException
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferFile
import com.aicode.feature.plugin.data.PluginShizukuPermissionRepository
import com.aicode.feature.plugin.domain.PluginManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/** 插件调用 Shizuku 的失败原因；调用方转成页面桥/进程错误码。 */
class PluginShizukuException(val code: String, message: String) : Exception(message)

data class PluginShizukuResult(val output: String, val exitCode: Int, val truncated: Boolean)

/**
 * 插件侧的 Shizuku 执行入口：复用 [ShizukuManager] 的 UserService 后端，不复制连接逻辑。
 *
 * 授权模型：插件必须在清单声明用途，使用者单独授权后即可执行任意命令；
 * 每次调用仍检查插件启用、使用者授权与 Shizuku 已就绪。
 * 插件经 `tools.execute` 调用 Shizuku 工具时同样要过 [requireGrant]，两条路径只有这一道授权闸。
 *
 * 输出原样返回，不做限幅；需要截断的调用方（如 AI 工具）自行处理。
 */
@Singleton
class PluginShizukuRunner @Inject constructor(
    private val pluginManager: PluginManager,
    private val shizukuManager: ShizukuManager,
    private val permissionRepository: PluginShizukuPermissionRepository,
    private val fileTransfer: ShizukuFileTransferRunner
) {

    /**
     * 插件使用 Shizuku 的前置校验：插件已启用、清单声明了 `contributes.shizuku`、使用者已单独授权。
     * 任一不满足即抛 [PluginShizukuException]，调用方不得继续执行。
     */
    suspend fun requireGrant(pluginId: String) {
        pluginManager.ensureLoaded()
        val plugin = pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginShizukuException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
        plugin.content.shizuku
            ?: throw PluginShizukuException("SHIZUKU_NOT_DECLARED", "plugin did not declare shizuku")
        if (!permissionRepository.isGranted(pluginId)) {
            throw PluginShizukuException("SHIZUKU_NOT_AUTHORIZED", "user did not grant shizuku for this plugin")
        }
    }

    suspend fun exec(
        pluginId: String,
        command: String,
        timeoutSeconds: Long,
        push: List<ShizukuTransferFile> = emptyList(),
        pull: List<ShizukuTransferFile> = emptyList()
    ): PluginShizukuResult {
        requireGrant(pluginId)
        val trimmed = command.trim()
        if (trimmed.isEmpty()) throw PluginShizukuException("PARAM_INVALID", "empty command")
        if (trimmed.length > MAX_COMMAND_CHARS) {
            throw PluginShizukuException("PARAM_INVALID", "command too long")
        }
        val state = shizukuManager.state.value
        if (state != ShizukuState.READY) {
            throw PluginShizukuException("SHIZUKU_NOT_READY", "shizuku state: $state")
        }
        val timeoutMs = timeoutSeconds.coerceIn(1L, MAX_TIMEOUT_SECONDS) * 1000L
        return try {
            val result = if (push.isEmpty() && pull.isEmpty()) {
                shizukuManager.runCommand(trimmed, timeoutMs)
            } else {
                fileTransfer.run(trimmed, timeoutMs, push, pull)
            }
            PluginShizukuResult(result.output, result.exitCode, truncated = false)
        } catch (e: PluginShizukuException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: ShizukuTransferException) {
            val code = if (e.code == "INVALID_FILE") "PARAM_INVALID" else "SHIZUKU_FAILED"
            throw PluginShizukuException(code, e.message ?: "shizuku file transfer failed")
        } catch (e: Exception) {
            throw PluginShizukuException("SHIZUKU_FAILED", e.message ?: e.javaClass.simpleName)
        }
    }

    private companion object {
        const val MAX_COMMAND_CHARS = 4_096
        const val MAX_TIMEOUT_SECONDS = 1_800L
    }
}
