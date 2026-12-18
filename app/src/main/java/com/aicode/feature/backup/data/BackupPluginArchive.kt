package com.aicode.feature.backup.data

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.runtime.PluginBackupArchiveService
import com.aicode.feature.workspace.domain.FileReadTooLargeException
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.MAX_PLUGIN_FILE_BYTES
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.MAX_PLUGIN_TOTAL_BYTES
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.PLUGIN_PREFIX
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.TAG

/** 把插件写入的暂存目录打包为 `plugins/<pluginId>/…` 区段。 */
internal fun BackupManagerImpl.writePluginArchiveSections(
    tar: TarArchiveOutputStream,
    sections: List<PluginBackupArchiveService.Section>
) {
    sections.forEach { section ->
        var total = 0L
        for (relative in pluginArchive.listExportFiles(section)) {
            if (!pluginArchive.isValidSectionPath(relative)) continue
            val remaining = MAX_PLUGIN_TOTAL_BYTES - total
            if (remaining == 0L) break
            val limit = minOf(MAX_PLUGIN_FILE_BYTES, remaining)
            val bytes = try {
                pluginArchive.readExportFile(section, relative, limit)
            } catch (e: FileReadTooLargeException) {
                FileLogger.w(TAG, "跳过超过读取上限的插件文件: ${section.pluginId}/$relative (${limit}B)")
                continue
            } catch (e: Exception) {
                continue
            }
            writeTarEntry(tar, "$PLUGIN_PREFIX${section.pluginId}/$relative", bytes)
            total += bytes.size
        }
    }
}

/**
 * 还原 `plugins/<pluginId>/<相对路径>` 区段：只写入选中的插件数据目录，
 * 由插件在 `backup.import.finished` 中自行写回真实路径。
 */
internal suspend fun BackupManagerImpl.restorePluginEntry(
    tar: TarArchiveInputStream,
    entry: TarArchiveEntry,
    imported: MutableSet<String>,
    dirs: MutableMap<String, String?>,
    bytesByPlugin: MutableMap<String, Long>
) {
    if (entry.isDirectory) return
    val segments = entry.name.split("/", limit = 3)
    if (segments.size != 3) return
    val pluginId = segments[1]
    val relative = segments[2]
    if (!pluginArchive.isValidSectionPath(relative)) return
    val dir = if (dirs.containsKey(pluginId)) {
        dirs[pluginId]
    } else {
        pluginArchive.importTarget(pluginId).also { dirs[pluginId] = it }
    } ?: return
    val size = entry.size
    if (size < 0 || size > MAX_PLUGIN_FILE_BYTES) return
    val used = bytesByPlugin[pluginId] ?: 0L
    if (used + size > MAX_PLUGIN_TOTAL_BYTES) return
    val bytes = tar.readBytes()
    pluginArchive.writeImportFile(dir, relative, bytes)
    bytesByPlugin[pluginId] = used + bytes.size
    imported += pluginId
}
