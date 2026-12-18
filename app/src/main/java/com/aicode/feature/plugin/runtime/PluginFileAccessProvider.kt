package com.aicode.feature.plugin.runtime

import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.FileEntry
import com.aicode.feature.workspace.domain.FileReadTooLargeException
import com.aicode.feature.workspace.domain.sha256Fingerprint
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 基于插件 `fs` handler 的 [FileAccessProvider] 实现。
 */
internal class PluginFileAccessProvider(
    private val support: PluginBackendSupport
) : FileAccessProvider {

    private fun fsHandler(): String {
        if (!support.capabilities.filesystem) {
            throw IOException("当前执行后端不支持文件系统操作: ${support.id}")
        }
        return support.definition.handlers.fs
            ?: throw IOException("执行后端缺少 fs handler: ${support.id}")
    }

    private fun fsCall(
        op: String,
        path: String,
        payload: ByteArray = BinaryFrame.EMPTY_BYTES,
        extra: JsonObject = JsonObject(emptyMap()),
        maxBytesForError: Long? = null
    ): BinaryResult = runBlocking(Dispatchers.IO) {
        val handler = fsHandler()
        val args = buildJsonObject {
            put("backendId", support.id)
            put("op", op)
            put("path", path)
            extra.forEach { (k, v) -> put(k, v) }
        }
        try {
            support.callBinary(handler = handler, args = args, payload = payload)
        } catch (e: PluginProcessException) {
            throw mapFsError(path, e, maxBytesForError)
        }
    }

    private fun statMeta(path: String): JsonObject =
        support.unwrapMeta(fsCall(op = "stat", path = path))

    override fun readFile(path: String): String {
        val result = fsCall(op = "readFile", path = path)
        if (result.payload.isNotEmpty()) {
            return result.payload.toString(Charsets.UTF_8)
        }
        val meta = support.unwrapMeta(result)
        meta["content"]?.stringVal()?.let { return it }
        meta["base64"]?.stringVal()?.let { b64 ->
            return Base64.getDecoder().decode(b64).toString(Charsets.UTF_8)
        }
        return ""
    }

    override fun readLines(path: String): Sequence<String> = sequence {
        val temporary = File.createTempFile("aicode_plugin_lines_", ".tmp").apply { deleteOnExit() }
        try {
            runBlocking(Dispatchers.IO) {
                support.runtimeManager.openBinaryStream(
                    pluginId = support.definition.pluginId,
                    version = support.definition.pluginVersion,
                    runtime = support.definition.runtime,
                    handler = fsHandler(),
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "readStream")
                        put("path", path)
                    },
                    method = BACKEND_INVOKE_METHOD
                ).collect { chunk ->
                    if (chunk.payload.isNotEmpty()) temporary.appendBytes(chunk.payload)
                }
            }
            temporary.bufferedReader().use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    yield(line)
                }
            }
        } finally {
            runCatching { temporary.delete() }
        }
    }

    override fun writeFile(
        path: String,
        content: String,
        overwrite: Boolean,
        encoding: Charset
    ) {
        val bytes = content.toByteArray(encoding)
        fsCall(
            op = "writeFile",
            path = path,
            payload = bytes,
            extra = buildJsonObject {
                put("overwrite", overwrite)
                put("encoding", encoding.name())
            }
        )
    }

    override fun exists(path: String): Boolean =
        statMeta(path)["exists"]?.booleanVal() ?: false

    override fun isDirectory(path: String): Boolean {
        val meta = statMeta(path)
        val exists = meta["exists"]?.booleanVal() ?: true
        return exists && (meta["isDirectory"]?.booleanVal() ?: meta["isDir"]?.booleanVal() ?: false)
    }

    override fun isFile(path: String): Boolean {
        val meta = statMeta(path)
        val exists = meta["exists"]?.booleanVal() ?: true
        return exists && (meta["isFile"]?.booleanVal() ?: false)
    }

    override fun fileSize(path: String): Long =
        statMeta(path)["size"]?.longVal() ?: 0L

    override fun lastModified(path: String): Long =
        statMeta(path)["lastModified"]?.longVal()
            ?: statMeta(path)["mtime"]?.longVal()
            ?: 0L

    override fun fingerprint(path: String): String? {
        return try {
            val meta = support.unwrapMeta(fsCall(op = "fingerprint", path = path))
            if (meta["unsupported"]?.booleanVal() == true) {
                computeFingerprintFallback(path)
            } else {
                meta["fingerprint"]?.stringVal()?.takeIf { it.isNotBlank() }
                    ?: if (meta["exists"]?.booleanVal() == false) null else computeFingerprintFallback(path)
            }
        } catch (_: NoSuchFileException) {
            null
        } catch (e: IOException) {
            computeFingerprintFallback(path)
        }
    }

    private fun computeFingerprintFallback(path: String): String? {
        if (!isFile(path)) return null
        val bytes = readBytes(path, BACKEND_MAX_FINGERPRINT_BYTES)
        return sha256Fingerprint(bytes)
    }

    override fun permissions(path: String): String =
        support.unwrapMeta(fsCall(op = "permissions", path = path))["permissions"]?.stringVal() ?: "---"

    override fun listFiles(path: String): List<FileEntry> {
        val meta = support.unwrapMeta(fsCall(op = "listFiles", path = path))
        val entries = meta["entries"] as? JsonArray ?: return emptyList()
        return entries.mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            val name = item["name"]?.stringVal() ?: return@mapNotNull null
            FileEntry(
                name = name,
                isDirectory = item["isDirectory"]?.booleanVal() ?: item["isDir"]?.booleanVal() ?: false,
                size = item["size"]?.longVal() ?: 0L,
                lastModified = item["lastModified"]?.longVal() ?: item["mtime"]?.longVal() ?: 0L,
                localFile = null,
                permissions = item["permissions"]?.stringVal() ?: "---"
            )
        }
    }

    override fun listFilesRecursive(path: String, maxDepth: Int): List<String> {
        val result = runCatching {
            support.unwrapMeta(
                fsCall(
                    op = "listFilesRecursive",
                    path = path,
                    extra = buildJsonObject { put("maxDepth", maxDepth) }
                )
            )
        }.getOrNull()
        val array = (result?.get("paths") ?: result?.get("files")) as? JsonArray
        if (array != null && result?.get("unsupported")?.booleanVal() != true) {
            return array.mapNotNull { it.stringVal() }
        }
        if (!isDirectory(path)) return emptyList()
        val collected = mutableListOf<String>()
        fun walk(dir: String, rel: String, depth: Int) {
            if (depth > maxDepth) return
            val entries = runCatching { listFiles(dir) }.getOrDefault(emptyList())
            for (entry in entries) {
                val childRel = if (rel.isEmpty()) entry.name else "$rel/${entry.name}"
                val childPath = dir.trimEnd('/') + "/" + entry.name
                if (entry.isDirectory) {
                    if (depth < maxDepth) walk(childPath, childRel, depth + 1)
                } else {
                    collected += childRel
                }
            }
        }
        walk(path, "", 1)
        return collected
    }

    override fun readBytes(path: String): ByteArray {
        val result = fsCall(op = "readBytes", path = path)
        return support.extractBytes(result)
    }

    override fun readBytes(path: String, maxBytes: Long): ByteArray {
        val result = fsCall(
            op = "readBytes",
            path = path,
            extra = buildJsonObject { put("maxBytes", maxBytes) },
            maxBytesForError = maxBytes
        )
        val bytes = support.extractBytes(result)
        if (bytes.size.toLong() > maxBytes) {
            throw FileReadTooLargeException(maxBytes)
        }
        return bytes
    }

    override fun resolvePath(path: String, followFinalLink: Boolean): String {
        val meta = support.unwrapMeta(
            fsCall(
                op = "resolvePath",
                path = path,
                extra = buildJsonObject { put("followFinalLink", followFinalLink) }
            )
        )
        return meta["path"]?.stringVal() ?: path
    }

    override fun writeBytes(path: String, bytes: ByteArray, overwrite: Boolean) {
        fsCall(
            op = "writeBytes",
            path = path,
            payload = bytes,
            extra = buildJsonObject { put("overwrite", overwrite) }
        )
    }

    override fun writeStream(path: String, input: InputStream, overwrite: Boolean): Long {
        val bytes = input.asFlow()
        val result = runBlocking(Dispatchers.IO) {
            support.runtimeManager.uploadBinary(
                pluginId = support.definition.pluginId,
                version = support.definition.pluginVersion,
                runtime = support.definition.runtime,
                handler = fsHandler(),
                args = buildJsonObject {
                    put("backendId", support.id)
                    put("op", "writeStream")
                    put("path", path)
                    put("overwrite", overwrite)
                },
                payload = bytes,
                method = BACKEND_INVOKE_METHOD
            )
        }
        val meta = support.unwrapMeta(result)
        return meta["bytesWritten"]?.longVal() ?: result.payload.size.toLong()
    }

    override fun copyToLocal(path: String): File {
        val temporary = File.createTempFile("aicode_plugin_", ".copy").apply { deleteOnExit() }
        try {
            runBlocking(Dispatchers.IO) {
                support.runtimeManager.openBinaryStream(
                    pluginId = support.definition.pluginId,
                    version = support.definition.pluginVersion,
                    runtime = support.definition.runtime,
                    handler = fsHandler(),
                    args = buildJsonObject {
                        put("backendId", support.id)
                        put("op", "readStream")
                        put("path", path)
                    },
                    method = BACKEND_INVOKE_METHOD
                ).collect { chunk ->
                    if (chunk.payload.isNotEmpty()) temporary.appendBytes(chunk.payload)
                }
            }
        } catch (e: Exception) {
            runCatching { temporary.delete() }
            throw e
        }
        return temporary
    }

    private fun InputStream.asFlow(): Flow<ByteArray> = flow {
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            if (count > 0) emit(buffer.copyOf(count))
        }
    }

    override fun delete(path: String) {
        fsCall(op = "delete", path = path)
    }

    override fun deleteRecursively(path: String) {
        fsCall(op = "deleteRecursively", path = path)
    }

    override fun rename(path: String, newPath: String) {
        fsCall(
            op = "rename",
            path = path,
            extra = buildJsonObject { put("newPath", newPath) }
        )
    }

    override fun copy(path: String, newPath: String, overwrite: Boolean) {
        fsCall(
            op = "copy",
            path = path,
            extra = buildJsonObject {
                put("newPath", newPath)
                put("overwrite", overwrite)
            }
        )
    }

    override fun move(path: String, newPath: String, overwrite: Boolean) {
        fsCall(
            op = "move",
            path = path,
            extra = buildJsonObject {
                put("newPath", newPath)
                put("overwrite", overwrite)
            }
        )
    }

    override fun mkdirs(path: String) {
        fsCall(op = "mkdirs", path = path)
    }

    override fun parentPath(path: String): String? {
        val trimmed = path.trim().trimEnd('/')
        if (trimmed.isEmpty() || trimmed == "/") return null
        val idx = trimmed.lastIndexOf('/')
        if (idx < 0) return null
        return if (idx == 0) "/" else trimmed.substring(0, idx)
    }

    override fun toDisplayPath(path: String): String = path

    private fun mapFsError(
        path: String,
        e: PluginProcessException,
        maxBytes: Long?
    ): IOException = when (e.code) {
        "NOT_FOUND", "ENOENT" -> NoSuchFileException(path)
        "FILE_EXISTS", "EEXIST" -> FileAlreadyExistsException(path)
        "TOO_LARGE" -> FileReadTooLargeException(maxBytes ?: Long.MAX_VALUE)
        else -> IOException(e.message, e)
    }
}
