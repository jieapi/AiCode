package com.aicode.feature.workspace.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.aicode.core.util.boundedLines
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.core.workspace.FileEntry
import com.aicode.core.workspace.FileReadTooLargeException
import com.aicode.core.workspace.readBytesBounded
import com.aicode.core.workspace.sha256Fingerprint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.FileAlreadyExistsException
import java.nio.file.NoSuchFileException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [FileAccessProvider] 的 SAF 实现：通过 ContentResolver 读写系统目录选择器授权的目录树。
 *
 * 路径形如 `/.aicode-saf/<名称>[/相对路径]`，由 [SafMounts] 映射到 tree URI。
 * 这些目录不在容器文件系统里，也不会被绑定进容器；文件树、编辑器和文件工具都经本实现访问。
 */
@Singleton
class SafFileAccess @Inject constructor(
    @param:ApplicationContext private val context: Context
) : FileAccessProvider {

    private val resolver get() = context.contentResolver

    private data class SafNode(
        val treeUri: Uri,
        val docUri: Uri,
        val docId: String,
        val name: String,
        val mimeType: String?,
        val size: Long,
        val lastModified: Long
    ) {
        val isDirectory: Boolean get() = mimeType == DocumentsContract.Document.MIME_TYPE_DIR
    }

    private val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
    )

    private fun normalize(path: String): String {
        val trimmed = path.trim().replace('\\', '/')
        val absolute = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        return absolute.trimEnd('/').ifEmpty { "/" }
    }

    private fun requireNode(path: String): SafNode =
        resolveNode(path) ?: throw NoSuchFileException(path)

    private fun resolveNode(path: String): SafNode? {
        val normalized = normalize(path)
        val (rootPath, treeUriStr) = SafMounts.resolve(normalized) ?: return null
        val treeUri = Uri.parse(treeUriStr)
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rel = normalized.removePrefix(rootPath).trim('/')
        if (rel.isEmpty()) {
            return queryDocument(treeUri, treeDocId) ?: SafNode(
                treeUri = treeUri,
                docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId),
                docId = treeDocId,
                name = rootPath.substringAfterLast('/'),
                mimeType = DocumentsContract.Document.MIME_TYPE_DIR,
                size = 0L,
                lastModified = 0L
            )
        }
        var parentId = treeDocId
        val segments = rel.split('/')
        for ((index, segment) in segments.withIndex()) {
            val child = queryChildren(treeUri, parentId).firstOrNull { it.name == segment } ?: return null
            if (index == segments.lastIndex) return child
            if (!child.isDirectory) return null
            parentId = child.docId
        }
        return null
    }

    private fun queryDocument(treeUri: Uri, docId: String): SafNode? {
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        return resolver.query(docUri, projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            nodeFromCursor(treeUri, docUri, cursor)
        }
    }

    private fun queryChildren(treeUri: Uri, parentDocId: String): List<SafNode> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        return resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val result = ArrayList<SafNode>()
            while (cursor.moveToNext()) {
                val docId = cursor.getString(0) ?: continue
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                result += nodeFromCursor(treeUri, docUri, cursor)
            }
            result
        } ?: emptyList()
    }

    private fun nodeFromCursor(
        treeUri: Uri,
        docUri: Uri,
        cursor: android.database.Cursor
    ): SafNode {
        val docId = cursor.getString(0)
        val name = cursor.getString(1) ?: docId.substringAfterLast('/')
        val mime = cursor.getString(2)
        val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
        val modified = if (cursor.isNull(4)) 0L else cursor.getLong(4)
        return SafNode(treeUri, docUri, docId, name, mime, size, modified)
    }

    private fun ensureWritableNode(path: String, overwrite: Boolean, mimeType: String): SafNode {
        val existing = resolveNode(path)
        if (existing != null) {
            if (!overwrite) throw FileAlreadyExistsException(normalize(path))
            if (existing.isDirectory) throw IOException("is a directory: $path")
            return existing
        }
        val parentPath = parentPath(path) ?: throw NoSuchFileException(path)
        val parent = resolveNode(parentPath) ?: throw NoSuchFileException(parentPath)
        if (!parent.isDirectory) throw NoSuchFileException(parentPath)
        val name = normalize(path).substringAfterLast('/')
        val createdUri = DocumentsContract.createDocument(resolver, parent.docUri, mimeType, name)
            ?: throw IOException("cannot create document: $path")
        val docId = DocumentsContract.getDocumentId(createdUri)
        return queryDocument(parent.treeUri, docId) ?: SafNode(
            treeUri = parent.treeUri,
            docUri = DocumentsContract.buildDocumentUriUsingTree(parent.treeUri, docId),
            docId = docId,
            name = name,
            mimeType = mimeType,
            size = 0L,
            lastModified = System.currentTimeMillis()
        )
    }

    override fun readFile(path: String): String {
        val node = requireNode(path)
        return resolver.openInputStream(node.docUri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: throw NoSuchFileException(path)
    }

    override fun readLines(path: String): Sequence<String> {
        val node = requireNode(path)
        return boundedLines {
            resolver.openInputStream(node.docUri)?.bufferedReader() ?: throw NoSuchFileException(path)
        }
    }

    override fun writeFile(path: String, content: String, overwrite: Boolean, encoding: Charset) {
        val node = ensureWritableNode(path, overwrite, "text/plain")
        resolver.openOutputStream(node.docUri, "wt")?.use { it.write(content.toByteArray(encoding)) }
            ?: throw IOException("cannot write: $path")
    }

    override fun exists(path: String): Boolean = resolveNode(path) != null

    override fun isDirectory(path: String): Boolean = resolveNode(path)?.isDirectory == true

    override fun isFile(path: String): Boolean = resolveNode(path)?.let { !it.isDirectory } == true

    override fun fileSize(path: String): Long = resolveNode(path)?.size ?: 0L

    override fun lastModified(path: String): Long = resolveNode(path)?.lastModified ?: 0L

    override fun fingerprint(path: String): String? {
        val node = resolveNode(path) ?: return null
        if (node.isDirectory) return null
        return resolver.openInputStream(node.docUri)?.use { sha256Fingerprint(it) }
    }

    override fun permissions(path: String): String =
        if (resolveNode(path) != null) "rw-" else "---"

    override fun listFiles(path: String): List<FileEntry> {
        val node = resolveNode(path) ?: return emptyList()
        if (!node.isDirectory) return emptyList()
        return queryChildren(node.treeUri, node.docId).map { child ->
            FileEntry(
                name = child.name,
                isDirectory = child.isDirectory,
                size = child.size,
                lastModified = child.lastModified,
                localFile = null,
                permissions = "rw-"
            )
        }
    }

    override fun listFilesRecursive(path: String, maxDepth: Int): List<String> {
        val root = resolveNode(path)?.takeIf { it.isDirectory } ?: return emptyList()
        val out = mutableListOf<String>()
        fun visit(node: SafNode, prefix: String, depth: Int, ancestors: Set<String>) {
            if (depth >= maxDepth) return
            for (child in queryChildren(node.treeUri, node.docId)) {
                val relative = prefix + child.name
                if (!child.isDirectory) out += relative
                if (child.isDirectory && child.docId !in ancestors) {
                    visit(child, "$relative/", depth + 1, ancestors + child.docId)
                }
            }
        }
        visit(root, "", 0, setOf(root.docId))
        return out
    }

    override fun readBytes(path: String): ByteArray {
        val node = requireNode(path)
        return resolver.openInputStream(node.docUri)?.use { it.readBytes() }
            ?: throw NoSuchFileException(path)
    }

    override fun readBytes(path: String, maxBytes: Long): ByteArray {
        val node = requireNode(path)
        if (node.size > maxBytes) throw FileReadTooLargeException(maxBytes)
        return resolver.openInputStream(node.docUri)?.use { it.readBytesBounded(maxBytes) }
            ?: throw NoSuchFileException(path)
    }

    override fun resolvePath(path: String, followFinalLink: Boolean): String = normalize(path)

    override fun writeBytes(path: String, bytes: ByteArray, overwrite: Boolean) {
        val node = ensureWritableNode(path, overwrite, "application/octet-stream")
        resolver.openOutputStream(node.docUri, "wt")?.use { it.write(bytes) }
            ?: throw IOException("cannot write: $path")
    }

    override fun writeStream(path: String, input: InputStream, overwrite: Boolean): Long {
        val node = ensureWritableNode(path, overwrite, "application/octet-stream")
        val output = resolver.openOutputStream(node.docUri, "wt") ?: throw IOException("cannot write: $path")
        return output.use { input.copyTo(it) }
    }

    override fun copyToLocal(path: String): File {
        val node = requireNode(path)
        if (node.isDirectory) throw IOException("is a directory: $path")
        val dir = File(context.cacheDir, "saf/${UUID.randomUUID()}").apply { mkdirs() }
        val target = File(dir, node.name.ifBlank { "file" })
        val input = resolver.openInputStream(node.docUri) ?: throw NoSuchFileException(path)
        input.use { source -> target.outputStream().use { source.copyTo(it) } }
        return target
    }

    override fun delete(path: String) {
        val node = resolveNode(path) ?: return
        deleteNode(node)
    }

    override fun deleteRecursively(path: String) {
        val node = resolveNode(path) ?: return
        deleteNode(node)
    }

    private fun deleteNode(node: SafNode) {
        if (node.docId == DocumentsContract.getTreeDocumentId(node.treeUri)) {
            throw IOException("cannot delete SAF root: ${node.name}")
        }
        if (node.isDirectory) {
            queryChildren(node.treeUri, node.docId).forEach { deleteNode(it) }
        }
        if (!DocumentsContract.deleteDocument(resolver, node.docUri)) {
            throw IOException("delete failed: ${node.name}")
        }
    }

    override fun rename(path: String, newPath: String) {
        val src = normalize(path)
        val dst = normalize(newPath)
        if (src == dst) return
        if (exists(dst)) throw FileAlreadyExistsException(dst)
        val node = resolveNode(src) ?: throw NoSuchFileException(src)
        if (parentPath(src) != parentPath(dst)) {
            move(src, dst, overwrite = false)
            return
        }
        val newName = dst.substringAfterLast('/')
        DocumentsContract.renameDocument(resolver, node.docUri, newName)
            ?: throw IOException("rename failed: $src")
    }

    override fun copy(path: String, newPath: String, overwrite: Boolean) {
        val src = normalize(path)
        val dst = normalize(newPath)
        if (dst == src || dst.startsWith("$src/")) {
            throw IOException("destination is the source or its descendant: $dst")
        }
        val node = resolveNode(src) ?: throw NoSuchFileException(src)
        if (exists(dst)) {
            if (!overwrite) throw FileAlreadyExistsException(dst)
            deleteRecursively(dst)
        }
        copyNode(node, dst)
    }

    private fun copyNode(source: SafNode, destPath: String) {
        if (source.isDirectory) {
            mkdirs(destPath)
            queryChildren(source.treeUri, source.docId).forEach { child ->
                copyNode(child, "$destPath/${child.name}")
            }
        } else {
            val input = resolver.openInputStream(source.docUri)
                ?: throw IOException("cannot read: ${source.name}")
            input.use { writeStream(destPath, it, overwrite = false) }
        }
    }

    override fun move(path: String, newPath: String, overwrite: Boolean) {
        val src = normalize(path)
        val dst = normalize(newPath)
        if (src == dst) return
        if (dst.startsWith("$src/")) {
            throw IOException("destination is a descendant of source: $dst")
        }
        val node = resolveNode(src) ?: throw NoSuchFileException(src)
        if (exists(dst)) {
            if (!overwrite) throw FileAlreadyExistsException(dst)
            deleteRecursively(dst)
        }
        if (parentPath(src) == parentPath(dst)) {
            val newName = dst.substringAfterLast('/')
            if (DocumentsContract.renameDocument(resolver, node.docUri, newName) != null) return
        }
        copyNode(node, dst)
        deleteRecursively(src)
    }

    override fun mkdirs(path: String) {
        val normalized = normalize(path)
        val (rootPath, treeUriStr) = SafMounts.resolve(normalized) ?: return
        val treeUri = Uri.parse(treeUriStr)
        var currentId = DocumentsContract.getTreeDocumentId(treeUri)
        var currentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentId)
        val rel = normalized.removePrefix(rootPath).trim('/')
        if (rel.isEmpty()) return
        for (segment in rel.split('/')) {
            val existing = queryChildren(treeUri, currentId).firstOrNull { it.name == segment }
            if (existing != null) {
                if (!existing.isDirectory) throw IOException("not a directory: $segment")
                currentId = existing.docId
                currentUri = existing.docUri
            } else {
                val created = DocumentsContract.createDocument(
                    resolver,
                    currentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    segment
                ) ?: throw IOException("cannot create directory: $segment")
                currentId = DocumentsContract.getDocumentId(created)
                currentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentId)
            }
        }
    }

    override fun parentPath(path: String): String? {
        val normalized = normalize(path)
        val (rootPath, _) = SafMounts.resolve(normalized) ?: return null
        if (normalized == rootPath) return null
        val index = normalized.lastIndexOf('/')
        return if (index <= 0) null else normalized.substring(0, index)
    }

    override fun toDisplayPath(path: String): String = normalize(path)
}
