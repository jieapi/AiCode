package com.aicode.feature.agent.domain.shizuku

import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.FileAccessProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/** 一项待搬运文件：[path] 为当前执行环境中的真实路径，[name] 为宿主临时目录下的文件名。 */
data class ShizukuTransferFile(val path: String, val name: String)

/** 工具参数 / 插件接口传入的搬运声明；[name] 为空时取 path 的文件名。 */
data class ShizukuFileTransferSpec(val path: String, val name: String?)

/** 文件搬运失败；[code] 由内置工具与插件接口各自映射成自己的错误码。 */
class ShizukuTransferException(val code: String, override val message: String) : Exception(message)

/** 解析 push / pull 数组参数；缺省或 null 返回空列表，格式错误抛 [IllegalArgumentException]。 */
fun parseShizukuTransferSpecs(element: JsonElement?, field: String): List<ShizukuFileTransferSpec> {
    if (element == null || (element is JsonPrimitive && element.contentOrNull == null)) return emptyList()
    val array = element as? JsonArray ?: throw IllegalArgumentException("$field 必须是数组")
    if (array.size > ShizukuFileTransferRunner.MAX_TRANSFER_FILES) {
        throw IllegalArgumentException(
            "$field 最多 ${ShizukuFileTransferRunner.MAX_TRANSFER_FILES} 项，当前 ${array.size} 项"
        )
    }
    return array.mapIndexed { index, item ->
        val obj = item as? JsonObject ?: throw IllegalArgumentException("$field 第 ${index + 1} 项必须是对象")
        val path = obj["path"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifEmpty { throw IllegalArgumentException("$field 第 ${index + 1} 项缺少 path") }
        val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        ShizukuFileTransferSpec(path, name)
    }
}

/**
 * 把声明解析成待搬运文件：省略 name 时取路径最后一段，拒绝含路径分隔符的名字与重名，
 * 防止越出临时目录或互相覆盖。
 */
fun resolveShizukuTransferFiles(
    specs: List<ShizukuFileTransferSpec>,
    field: String,
    resolvePath: (String) -> String
): List<ShizukuTransferFile> {
    val files = specs.mapIndexed { index, spec ->
        val resolved = resolvePath(spec.path)
        val hostName = spec.name ?: resolved.substringAfterLast('/')
        if (!isValidHostName(hostName)) {
            throw IllegalArgumentException("$field 第 ${index + 1} 项的 name 不合法：$hostName")
        }
        ShizukuTransferFile(resolved, hostName)
    }
    val duplicate = files.groupBy { it.name }.entries.firstOrNull { it.value.size > 1 }
    if (duplicate != null) {
        throw IllegalArgumentException("$field 中宿主文件名重复：${duplicate.key}")
    }
    return files
}

private fun isValidHostName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\u0000' !in name

/**
 * 执行带可选文件搬运的 Shizuku 命令：校验推送文件、选择中转通道、执行命令、拉回文件并清理临时文件。
 * 内置 `Shizuku` 工具与插件 `host.shizuku.exec` 共用。
 */
@Singleton
class ShizukuFileTransferRunner @Inject constructor(
    private val shizukuManager: ShizukuManager,
    private val fileAccess: FileAccessProvider
) {
    companion object {
        private const val TAG = "ShizukuFileTransfer"

        const val STAGING_DIR = ShizukuShellService.STAGING_DIR
        const val MAX_TRANSFER_FILES = 16
        const val MAX_TRANSFER_BYTES = 64L * 1024 * 1024
    }

    suspend fun run(
        command: String,
        timeoutMs: Long,
        push: List<ShizukuTransferFile>,
        pull: List<ShizukuTransferFile>
    ): ShizukuCommandResult {
        for (file in push) {
            if (!fileAccess.exists(file.path) || !fileAccess.isFile(file.path)) {
                throw ShizukuTransferException(
                    "INVALID_FILE",
                    "推送失败：工作区文件不存在或不是普通文件：${fileAccess.toDisplayPath(file.path)}"
                )
            }
            if (fileAccess.fileSize(file.path) > MAX_TRANSFER_BYTES) {
                throw ShizukuTransferException(
                    "INVALID_FILE",
                    "推送失败：文件超过 ${MAX_TRANSFER_BYTES / 1024 / 1024}MB 上限：" +
                        "${fileAccess.toDisplayPath(file.path)}"
                )
            }
        }

        val channel = if (push.isEmpty() && pull.isEmpty()) null else shizukuManager.stagingChannel()

        val cleanupNames = LinkedHashSet<String>()
        try {
            if (channel != null) {
                try {
                    push.forEach { file ->
                        cleanupNames += file.name
                        val bytes = fileAccess.readBytes(file.path, MAX_TRANSFER_BYTES)
                        shizukuManager.putStagingFile(file.name, bytes, channel)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.e(TAG, "Shizuku 推送文件失败: ${e.message}", e)
                    throw ShizukuTransferException(
                        "SHIZUKU_TRANSFER_FAILED",
                        "推送工作区文件到宿主失败：${e.message}"
                    )
                }
            }

            FileLogger.d(TAG, "Shizuku exec (timeout=${timeoutMs}ms): $command")
            val result = shizukuManager.runCommand(command, timeoutMs)

            if (channel != null) {
                try {
                    pull.forEach { file ->
                        val bytes = shizukuManager.fetchStagingFile(file.name, channel)
                        fileAccess.writeBytes(file.path, bytes, overwrite = true)
                        cleanupNames += file.name
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.e(TAG, "Shizuku 拉回文件失败: ${e.message}", e)
                    throw ShizukuTransferException(
                        "SHIZUKU_TRANSFER_FAILED",
                        "命令已执行，但从宿主拉回工作区文件失败：${e.message}"
                    )
                }
            }
            return result
        } finally {
            if (cleanupNames.isNotEmpty() && channel != null) {
                withContext(NonCancellable) {
                    cleanupNames.forEach { shizukuManager.removeStagingFile(it, channel) }
                }
            }
        }
    }
}
