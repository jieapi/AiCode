package com.aicode.feature.workspace.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.util.concurrent.ConcurrentHashMap

/**
 * 文件树通过系统目录选择器挂载的 SAF 目录登记表。
 *
 * SAF 目录没有可用的宿主文件路径，文件树用虚拟路径 `/.aicode-saf/<名称>` 表示它，
 * 由 [SafFileAccess] 经 ContentResolver 读写；这类目录不会绑定进容器。
 */
object SafMounts {
    const val ROOT_PREFIX = "/.aicode-saf"

    /** 虚拟根路径 → tree URI 字符串。 */
    private val roots = ConcurrentHashMap<String, String>()

    fun register(rootPath: String, treeUri: String) {
        roots[rootPath.trimEnd('/')] = treeUri
    }

    fun unregister(rootPath: String) {
        roots.remove(rootPath.trimEnd('/'))
    }

    /** 路径落在某个 SAF 根下时返回 (根路径, tree URI)。 */
    fun resolve(path: String): Pair<String, String>? {
        val normalized = path.trimEnd('/').ifEmpty { "/" }
        val root = roots.keys
            .filter { normalized == it || normalized.startsWith("$it/") }
            .maxByOrNull { it.length } ?: return null
        return root to roots.getValue(root)
    }

    fun isSafPath(path: String): Boolean = resolve(path) != null

    /** 给新挂载的 SAF 目录分配唯一的虚拟根路径（重名自动加 `-2` 后缀）。 */
    fun allocateRootPath(displayName: String): String {
        val base = displayName.trim()
            .replace('/', '_')
            .replace(':', '_')
            .ifBlank { "saf" }
        var candidate = "$ROOT_PREFIX/$base"
        var suffix = 2
        while (roots.containsKey(candidate)) {
            candidate = "$ROOT_PREFIX/$base-$suffix"
            suffix++
        }
        return candidate
    }

    /** 查询 tree URI 对应目录的显示名并确认可访问；失败或不是目录时返回 null。 */
    fun queryTreeDisplayName(context: Context, treeUri: Uri): String? = runCatching {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        context.contentResolver.query(
            docUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            ),
            null, null, null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val mime = cursor.getString(1)
            if (mime != DocumentsContract.Document.MIME_TYPE_DIR) return@use null
            cursor.getString(0)?.takeIf { it.isNotBlank() }
        }
    }.getOrNull()
}
