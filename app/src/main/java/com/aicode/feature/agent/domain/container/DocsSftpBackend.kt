package com.aicode.feature.agent.domain.container

import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import java.security.MessageDigest
import java.util.EnumSet

/**
 * 内置文档同步的 SFTP 后端：在远程 home 下的 `~/.aicode/docs` 内实现 [BuiltinDocsSync.Backend]。
 * [client] 由调用方在同步期间独占并在结束后关闭；每次远程操作前经 [checkActive] 确认任务仍属于当前连接。
 */
internal class DocsSftpBackend(
    private val client: SFTPClient,
    home: String,
    private val checkActive: () -> Unit
) : BuiltinDocsSync.Backend {
    private val root = home.trimEnd('/') + "/.aicode/docs"

    init {
        require(root.startsWith('/') && root.drop(1).split('/').all {
            it.isNotEmpty() && it != "." && it != ".." && it.none { char -> char <= '\u001f' }
        }) { "Invalid SSH home path" }
    }

    override fun type(path: String): BuiltinDocsSync.EntryType? =
        checkedPath(path)?.let { lstat(it) }?.let {
            when (it.type) {
                FileMode.Type.REGULAR -> BuiltinDocsSync.EntryType.FILE
                FileMode.Type.DIRECTORY -> BuiltinDocsSync.EntryType.DIRECTORY
                FileMode.Type.SYMLINK -> BuiltinDocsSync.EntryType.SYMLINK
                else -> BuiltinDocsSync.EntryType.OTHER
            }
        }

    override fun readFile(path: String): ByteArray {
        val remote = checkNotNull(checkedPath(path))
        val attrs = checkNotNull(lstat(remote))
        check(attrs.type == FileMode.Type.REGULAR && attrs.size in 0..BuiltinDocsSync.MAX_STATE_BYTES.toLong()) {
            "Unsafe built-in docs state file"
        }
        checkActive()
        return client.open(remote, EnumSet.of(OpenMode.READ)).use { file ->
            val bytes = ByteArray(attrs.size.toInt())
            var offset = 0
            while (offset < bytes.size) {
                checkActive()
                val count = file.read(offset.toLong(), bytes, offset, minOf(32 * 1024, bytes.size - offset))
                check(count > 0) { "Incomplete built-in docs state" }
                offset += count
            }
            checkActive()
            check(file.read(offset.toLong(), ByteArray(1), 0, 1) == -1) { "Built-in docs state changed" }
            bytes
        }
    }

    override fun fileHash(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        readChunks(path) { bytes, count -> digest.update(bytes, 0, count) }
        return BuiltinDocsSync.hexDigest(digest.digest())
    }

    private fun readChunks(path: String, consume: (ByteArray, Int) -> Unit) {
        val remote = checkNotNull(checkedPath(path))
        check(lstat(remote)?.type == FileMode.Type.REGULAR) { "Unsafe built-in docs source" }
        checkActive()
        client.open(remote, EnumSet.of(OpenMode.READ)).use { file ->
            val bytes = ByteArray(32 * 1024)
            var offset = 0L
            while (true) {
                checkActive()
                val count = file.read(offset, bytes, 0, bytes.size)
                if (count == -1) break
                check(count > 0) { "Incomplete built-in docs source" }
                consume(bytes, count)
                offset += count
            }
        }
    }

    override fun createDirectory(path: String) {
        val remote = checkNotNull(checkedPath(path, createParents = true))
        checkActive()
        client.mkdir(remote)
        if (path == BuiltinDocsSync.BACKUP_DIR || path.startsWith("${BuiltinDocsSync.BACKUP_DIR}/")) {
            checkActive()
            client.chmod(remote, 448)
        }
    }

    override fun replaceAtomically(path: String, bytes: ByteArray) = replace(path, path) { file ->
        var offset = 0
        while (offset < bytes.size) {
            checkActive()
            val count = minOf(32 * 1024, bytes.size - offset)
            file.write(offset.toLong(), bytes, offset, count)
            offset += count
        }
    }

    override fun backupFile(path: String, backupPath: String, expectedHash: String) = replace(backupPath, path) { file ->
        val digest = MessageDigest.getInstance("SHA-256")
        var offset = 0L
        readChunks(path) { bytes, count ->
            digest.update(bytes, 0, count)
            checkActive()
            file.write(offset, bytes, 0, count)
            offset += count
        }
        check(BuiltinDocsSync.hexDigest(digest.digest()) == expectedHash) { "Built-in docs source changed during backup" }
    }

    override fun cleanupTemporary(path: String) {
        val temporary = checkedPath(BuiltinDocsSync.temporaryPath(path)) ?: return
        val attrs = lstat(temporary) ?: return
        check(attrs.type == FileMode.Type.REGULAR) { "Unsafe built-in docs staging file" }
        checkActive()
        client.rm(temporary)
    }

    private fun replace(path: String, temporaryOwner: String, write: (RemoteFile) -> Unit) {
        val remote = checkNotNull(checkedPath(path))
        check(lstat(remote).let { it == null || it.type == FileMode.Type.REGULAR }) {
            "Unsafe built-in docs destination"
        }
        cleanupTemporary(temporaryOwner)
        val staging = checkNotNull(checkedPath(BuiltinDocsSync.STAGING_DIR))
        if (lstat(staging) == null) {
            checkActive()
            client.mkdir(staging)
        }
        check(lstat(staging)?.type == FileMode.Type.DIRECTORY) { "Unsafe built-in docs staging directory" }
        checkActive()
        client.chmod(staging, 448)
        val temporary = checkNotNull(checkedPath(BuiltinDocsSync.temporaryPath(temporaryOwner)))
        try {
            checkActive()
            client.open(temporary, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.EXCL)).use { file ->
                checkActive()
                client.chmod(temporary, 384)
                write(file)
            }
            checkNotNull(checkedPath(path))
            check(lstat(remote).let { it == null || it.type == FileMode.Type.REGULAR }) {
                "Unsafe built-in docs destination"
            }
            checkActive()
            client.rename(temporary, remote, EnumSet.of(RenameFlags.ATOMIC, RenameFlags.OVERWRITE))
        } finally {
            runCatching { cleanupTemporary(temporaryOwner) }
        }
    }

    override fun deleteFile(path: String) {
        val remote = checkedPath(path) ?: return
        val attrs = lstat(remote) ?: return
        check(attrs.type == FileMode.Type.REGULAR) { "Unsafe built-in docs removal path" }
        checkActive()
        client.rm(remote)
    }

    private fun checkedPath(path: String, createParents: Boolean = false): String? {
        require(path.isEmpty() || path.split('/').all {
            it.isNotEmpty() && it != "." && it != ".." && it.none { char -> char <= '\u001f' || char == '\\' }
        }) { "Invalid built-in docs path" }
        val remote = if (path.isEmpty()) root else "$root/$path"
        var parent = ""
        for (part in remote.drop(1).split('/').dropLast(1)) {
            parent += "/$part"
            val attrs = lstat(parent)
            if (attrs == null) {
                if (!createParents) return null
                checkActive()
                client.mkdir(parent)
                check(lstat(parent)?.type == FileMode.Type.DIRECTORY) { "Unsafe built-in docs parent" }
            } else {
                check(attrs.type == FileMode.Type.DIRECTORY) { "Unsafe built-in docs parent" }
            }
        }
        return remote
    }

    private fun lstat(path: String): FileAttributes? {
        checkActive()
        return try {
            client.lstat(path)
        } catch (error: SFTPException) {
            if (error.statusCode != StatusCode.NO_SUCH_FILE && error.statusCode != StatusCode.NO_SUCH_PATH) throw error
            null
        }
    }
}
