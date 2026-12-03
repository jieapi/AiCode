package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 插件工作流本轮附件暂存与只读句柄。
 *
 * 用户选中附件后先复制到宿主私有缓存形成稳定快照；下发给插件的只有不透明句柄，
 * 不包含真实路径。句柄绑定插件、会话与轮次，轮次结束/取消、插件停用、会话删除后失效。
 * 状态读写统一走 [mutex]；撤销时先在锁内使引用失效，磁盘清理在锁外异步进行。
 */
@Singleton
class PluginWorkflowAttachmentRegistry @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val pluginManager: PluginManager,
    private val externalSessionStore: ExternalSessionStore
) {

    /**
     * 宿主侧候选附件。只接受与选择时绑定的本地缓存或内联字节：
     * 不以容器路径重新读取，避免切换后端后读到同名的另一份文件。
     */
    data class Material(
        val fileName: String?,
        val mimeType: String,
        val localPath: String?,
        val inlineBase64: String? = null,
        val isImage: Boolean = false
    )

    /** 下发给插件的描述；[id] 是仅本轮有效的不透明句柄。 */
    data class Descriptor(
        val id: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val isImage: Boolean
    )

    private class Handle(
        val pluginId: String,
        val sessionKey: String,
        val runId: String,
        val file: File,
        val name: String,
        val mimeType: String,
        val size: Long,
        val isImage: Boolean
    )

    private class RunState(val pluginId: String, val sessionKey: String, val dir: File)

    private val mutex = Mutex()
    private val handles = HashMap<String, Handle>()
    private val runs = HashMap<String, RunState>()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * 把本轮选中的内容复制到私有暂存目录并登记句柄。
     *
     * 任一文件失败会清掉整轮，避免半套附件仍被插件读到。调用方应在 `finally` 调 [closeRun]。
     */
    suspend fun openTurn(
        pluginId: String,
        sessionKey: String,
        runId: String,
        materials: List<Material>
    ): List<Descriptor> = mutex.withLock {
        if (materials.isEmpty()) return@withLock emptyList()
        requirePluginActive(pluginId)
        if (materials.size > MAX_FILES) {
            throw PluginHostException("ATTACHMENT_TOO_MANY", "本轮附件最多 $MAX_FILES 个")
        }
        val runKey = runKey(pluginId, runId)
        if (runs.size >= MAX_ACTIVE_RUNS && !runs.containsKey(runKey)) {
            throw PluginHostException("ATTACHMENT_BUSY", "同时打开的附件轮次过多，请稍后重试")
        }
        // openTurn 与 revoke/close 共用同一把锁：撤销要么发生在开始前，要么排在本轮登记后
        // 立即清掉整轮，不存在“复制中途被撤销却仍留下句柄”的交错。
        val dir = File(context.cacheDir, "$ROOT_DIR/$runId")
        val created = mutableListOf<Handle>()
        var completed = false
        try {
            withContext(Dispatchers.IO) {
                if (!dir.isDirectory && !dir.mkdirs()) {
                    throw PluginHostException("ATTACHMENT_IO_ERROR", "无法创建附件暂存目录")
                }
            }
            var total = 0L
            val descriptors = materials.mapIndexed { index, material ->
                val bytes = readMaterial(material, index)
                if (bytes.isEmpty()) {
                    throw PluginHostException("ATTACHMENT_EMPTY", "附件为空：${material.fileName.orEmpty()}")
                }
                if (bytes.size > MAX_FILE_BYTES) {
                    throw PluginHostException("ATTACHMENT_TOO_LARGE", "单个附件超过 ${MAX_FILE_BYTES / 1024 / 1024} MiB")
                }
                total += bytes.size
                if (total > MAX_TOTAL_BYTES) {
                    throw PluginHostException("ATTACHMENT_TOO_LARGE", "本轮附件总大小超过 ${MAX_TOTAL_BYTES / 1024 / 1024} MiB")
                }
                val id = UUID.randomUUID().toString()
                val file = File(dir, id)
                withContext(Dispatchers.IO) { file.writeBytes(bytes) }
                val descriptor = Descriptor(
                    id = id,
                    name = sanitizeName(material.fileName, index),
                    mimeType = sanitizeMime(material.mimeType),
                    size = bytes.size.toLong(),
                    isImage = material.isImage
                )
                created += Handle(
                    pluginId = pluginId,
                    sessionKey = sessionKey,
                    runId = runId,
                    file = file,
                    name = descriptor.name,
                    mimeType = descriptor.mimeType,
                    size = descriptor.size,
                    isImage = descriptor.isImage
                )
                descriptor
            }
            runs[runKey] = RunState(pluginId, sessionKey, dir)
            created.forEach { handles[it.file.name] = it }
            completed = true
            descriptors
        } finally {
            if (!completed) {
                created.forEach { handles.remove(it.file.name) }
                withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
            }
        }
    }

    /**
     * 按块读取句柄内容；只接受登记过的插件与仍在活动轮次内的句柄。
     *
     * 读取全程持有 [mutex]，撤销/关闭会等在途分块结束后生效；返回的块一定属于当前有效句柄。
     */
    suspend fun read(pluginId: String, params: JsonObject): JsonObject = mutex.withLock {
        val attachmentId = params.string("attachmentId")
            ?: throw PluginHostException("PARAM_INVALID", "attachmentId is required")
        val turnId = params.string("turnId")
            ?: throw PluginHostException("PARAM_INVALID", "turnId is required")
        val offset = params.long("offset") ?: 0L
        if (offset < 0) throw PluginHostException("PARAM_INVALID", "offset must be >= 0")
        val maxBytes = (params.long("maxBytes") ?: MAX_CHUNK_BYTES.toLong())
            .coerceIn(1L, MAX_CHUNK_BYTES.toLong())
        val handle = handles[attachmentId]
            ?: throw PluginHostException("ATTACHMENT_EXPIRED", "附件句柄不存在或已失效")
        if (handle.pluginId != pluginId) {
            throw PluginHostException("ATTACHMENT_EXPIRED", "附件句柄不存在或已失效")
        }
        if (handle.runId != turnId) {
            throw PluginHostException("ATTACHMENT_EXPIRED", "附件句柄不存在或已失效")
        }
        val run = runs[runKey(handle.pluginId, handle.runId)]
        if (run == null || run.sessionKey != handle.sessionKey) {
            throw PluginHostException("ATTACHMENT_EXPIRED", "附件句柄不存在或已失效")
        }
        ensureReadable(handle)
        if (offset > handle.size) throw PluginHostException("PARAM_INVALID", "offset beyond attachment size")
        val length = minOf(maxBytes, handle.size - offset).toInt()
        val bytes = withContext(Dispatchers.IO) {
            if (length <= 0) {
                ByteArray(0)
            } else {
                RandomAccessFile(handle.file, "r").use { file ->
                    file.seek(offset)
                    val buffer = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val count = file.read(buffer, read, length - read)
                        if (count < 0) break
                        read += count
                    }
                    if (read < length) {
                        throw PluginHostException("ATTACHMENT_IO_ERROR", "附件读取不完整")
                    }
                    buffer
                }
            }
        }
        ensureReadable(handle)
        buildJsonObject {
            put("data", Base64.getEncoder().encodeToString(bytes))
            put("offset", offset)
            put("size", handle.size)
            put("eof", offset + bytes.size >= handle.size)
            put("name", handle.name)
            put("mimeType", handle.mimeType)
        }
    }

    /** 轮次结束、取消或失败时撤销整轮句柄并清理暂存文件。 */
    suspend fun closeRun(pluginId: String, runId: String) {
        val dir = mutex.withLock {
            val run = runs.remove(runKey(pluginId, runId)) ?: return
            handles.entries.removeAll { it.value.pluginId == pluginId && it.value.runId == runId }
            run.dir
        }
        withContext(Dispatchers.IO) { dir.deleteRecursively() }
    }

    /** 插件停用/卸载或来源移除：先使全部引用失效，再异步清理磁盘。 */
    suspend fun revokePlugin(pluginId: String) {
        val dirs = mutex.withLock {
            handles.entries.removeAll { it.value.pluginId == pluginId }
            val removed = mutableListOf<File>()
            runs.entries.removeAll { (_, run) ->
                if (run.pluginId == pluginId) {
                    removed += run.dir
                    true
                } else false
            }
            removed
        }
        if (dirs.isNotEmpty()) cleanupScope.launch { dirs.forEach { it.deleteRecursively() } }
    }

    /** 外部会话被删除或主动关闭：先使该会话句柄失效，再异步清理磁盘。 */
    suspend fun revokeSession(sessionKey: String) {
        val dirs = mutex.withLock {
            handles.entries.removeAll { it.value.sessionKey == sessionKey }
            val removed = mutableListOf<File>()
            runs.entries.removeAll { (_, run) ->
                if (run.sessionKey == sessionKey) {
                    removed += run.dir
                    true
                } else false
            }
            removed
        }
        if (dirs.isNotEmpty()) cleanupScope.launch { dirs.forEach { it.deleteRecursively() } }
    }

    private fun requirePluginActive(pluginId: String) {
        if (!pluginManager.plugins.value.any { it.id == pluginId && it.isActive }) {
            throw PluginHostException("ATTACHMENT_EXPIRED", "插件已停用或附件句柄已失效")
        }
    }

    /**
     * 每次分块读取前校验调用方插件仍启用、外部会话仍登记在当前来源下；
     * 会话删除或来源 replaceAll 后旧句柄自然不可读。
     */
    private fun ensureReadable(handle: Handle) {
        requirePluginActive(handle.pluginId)
        val prefix = "external:${handle.pluginId}:"
        if (handle.sessionKey.startsWith(prefix)) {
            val compositeId = handle.sessionKey.removePrefix(prefix)
            if (compositeId.isBlank()) {
                throw PluginHostException("ATTACHMENT_EXPIRED", "附件句柄不存在或已失效")
            }
            val summary = externalSessionStore.findSession(compositeId)
            if (summary == null || summary.pluginId != handle.pluginId) {
                throw PluginHostException("ATTACHMENT_EXPIRED", "附件会话已移除或附件句柄已失效")
            }
        }
    }

    private suspend fun readMaterial(material: Material, index: Int): ByteArray {
        material.inlineBase64?.takeIf { it.isNotBlank() }?.let { inline ->
            return try {
                Base64.getDecoder().decode(inline)
            } catch (e: IllegalArgumentException) {
                throw PluginHostException("ATTACHMENT_INVALID", "附件 ${index + 1} 的 Base64 编码无效")
            }
        }
        val localPath = material.localPath?.takeIf { it.isNotBlank() }
            ?: throw PluginHostException("ATTACHMENT_UNAVAILABLE", "附件 ${index + 1} 缺少本机缓存，无法安全读取")
        val file = File(localPath)
        if (!file.isFile) {
            throw PluginHostException("ATTACHMENT_UNAVAILABLE", "附件 ${index + 1} 的本机缓存已失效，请重新选择")
        }
        return withContext(Dispatchers.IO) {
            FileInputStream(file).use { input -> readBounded(input, MAX_FILE_BYTES) }
        }
    }

    /** 分段读取并在超过上限前中止，避免 file.length 与实际读取之间的变化把内存撑爆。 */
    private fun readBounded(input: FileInputStream, maxBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            total += count
            if (total > maxBytes) {
                throw PluginHostException("ATTACHMENT_TOO_LARGE", "单个附件超过 ${MAX_FILE_BYTES / 1024 / 1024} MiB")
            }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun runKey(pluginId: String, runId: String): String = "$pluginId\u0000$runId"

    private fun sanitizeName(raw: String?, index: Int): String {
        val base = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
            .filterNot { it.isISOControl() }
            .trim()
        return (base.ifBlank { "attachment-${index + 1}" }).take(MAX_NAME_CHARS)
    }

    private fun sanitizeMime(raw: String): String {
        val normalized = raw.trim().lowercase()
        if (normalized.isEmpty() || normalized.length > MAX_MIME_CHARS || !MIME_PATTERN.matches(normalized)) {
            return "application/octet-stream"
        }
        return normalized
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.let { it.longOrNull ?: it.intOrNull?.toLong() }

    companion object {
        const val MAX_FILES = 8
        const val MAX_FILE_BYTES = 16L * 1024 * 1024
        const val MAX_TOTAL_BYTES = 32L * 1024 * 1024
        const val MAX_CHUNK_BYTES = 256 * 1024
        private const val MAX_ACTIVE_RUNS = 16
        private const val MAX_NAME_CHARS = 120
        private const val MAX_MIME_CHARS = 120
        private const val ROOT_DIR = "plugin-workflow-attachments"
        private val MIME_PATTERN = Regex("^[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*$")
    }
}