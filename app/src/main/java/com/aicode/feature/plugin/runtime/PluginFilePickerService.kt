package com.aicode.feature.plugin.runtime

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginHostPaths
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 插件文件选择器：拉起系统选择器后，把用户选中的文件复制到插件数据目录的 `picked/` 下，
 * 返回可直接用于 `host.fs.*` / `host.ui.openFile` 的 `data://picked/…` 路径。
 */
@Singleton
class PluginFilePickerService @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val pluginManager: PluginManager,
    private val coordinator: PluginFilePickerCoordinator,
    private val appForegroundMonitor: AppForegroundMonitor,
    private val executionChannelResolver: PluginExecutionChannelResolver,
    private val homeResolver: PathHomeResolver
) {

    suspend fun pickFile(pluginId: String, params: JsonObject): JsonElement {
        ensureActive(pluginId)
        val multiple = (params["multiple"] as? JsonPrimitive)?.booleanOrNull ?: false
        val mimeTypes = parseMimeTypes(params["mimeTypes"])
        if (!appForegroundMonitor.current()) {
            throw PluginHostException("NO_ACTIVITY", "app is not in foreground")
        }
        val uris = coordinator.pick(mimeTypes, multiple)
        if (uris.isEmpty()) return buildJsonObject { put("files", JsonArray(emptyList())) }
        return executionChannelResolver.withChannel(null) { channel ->
            val access = channel.backend.fileAccess
            val paths = PluginHostPaths(access, homeResolver, { channel.workspaceRoot }, pluginId)
            withContext(Dispatchers.IO) {
                val files = uris.take(MAX_PICKED_FILES).map { uri -> copyPickedFile(uri, access, paths) }
                buildJsonObject { put("files", JsonArray(files)) }
            }
        }
    }

    private fun parseMimeTypes(raw: JsonElement?): List<String> {
        if (raw == null || raw is JsonNull) return listOf(WILDCARD_MIME)
        val array = raw as? JsonArray
            ?: throw PluginHostException("PARAM_INVALID", "mimeTypes must be an array")
        if (array.size > MAX_MIME_TYPES) {
            throw PluginHostException("PARAM_INVALID", "too many mimeTypes")
        }
        val values = array.map { element ->
            val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?: throw PluginHostException("PARAM_INVALID", "mimeTypes must contain strings")
            if (text.isEmpty() || text.length > MAX_MIME_TYPE_CHARS || text.any { it.isISOControl() }) {
                throw PluginHostException("PARAM_INVALID", "invalid mime type")
            }
            text
        }
        return values.ifEmpty { listOf(WILDCARD_MIME) }
    }

    private fun copyPickedFile(uri: Uri, access: FileAccessProvider, paths: PluginHostPaths): JsonObject {
        val resolver = context.contentResolver
        val displayName = queryDisplayName(resolver, uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "file"
        val safeName = sanitizeFileName(displayName)
        var index = 0
        var storedName = safeName
        var virtualPath = "$PICKED_DIR/$storedName"
        var target = paths.resolveForAccess(virtualPath)
        while (access.exists(target)) {
            index += 1
            val dot = safeName.lastIndexOf('.')
            val stem = if (dot > 0) safeName.substring(0, dot) else safeName
            val extension = if (dot > 0) safeName.substring(dot) else ""
            storedName = "${stem}_$index$extension"
            virtualPath = "$PICKED_DIR/$storedName"
            target = paths.resolveForAccess(virtualPath)
        }
        access.parentPath(target)?.let { access.mkdirs(it) }
        val input = resolver.openInputStream(uri)
            ?: throw PluginHostException("IO_ERROR", "cannot read picked file")
        input.use { stream -> access.writeStream(target, stream, overwrite = true) }
        return buildJsonObject {
            put("name", displayName)
            put("path", virtualPath)
            put("size", access.fileSize(target))
            put("mimeType", resolver.getType(uri)?.takeIf { it.isNotBlank() } ?: "application/octet-stream")
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0) cursor.getString(column) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun sanitizeFileName(raw: String): String = raw
        .map { if (it.code < 32 || it in "\\/:*?\"<>|") '_' else it }
        .joinToString("")
        .trim()
        .trim('.')
        .ifBlank { "file" }
        .take(160)

    private fun ensureActive(pluginId: String) {
        pluginManager.ensureLoaded()
        pluginManager.plugins.value.firstOrNull { it.id == pluginId && it.isActive }
            ?: throw PluginHostException("PLUGIN_INACTIVE", "plugin is not active: $pluginId")
    }

    private companion object {
        const val WILDCARD_MIME = "*/*"
        const val MAX_MIME_TYPES = 20
        const val MAX_MIME_TYPE_CHARS = 128
        const val MAX_PICKED_FILES = 20
        const val PICKED_DIR = "data://picked"
    }
}
