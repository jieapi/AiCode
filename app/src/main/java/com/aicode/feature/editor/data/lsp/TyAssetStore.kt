package com.aicode.feature.editor.data.lsp

import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream

/**
 * 内置 ty 1.2.0 的固定资产清单与原子安装。
 *
 * 上游通过 `releases.astral.sh` 下载 aarch64-musl tar.gz，仓库内只保留这一份 gzip 资产
 * （不预解压、不复制到其他 sourceSet）。安装时先校验整个归档的 SHA-256，再只提取固定成员
 * `ty-aarch64-unknown-linux-musl/ty`，校验二进制 SHA-256 后原子替换到 App 私有目录。
 */
internal object TyAssetStore {
    const val ASSET_PATH = "lsp/ty-1.2.0-aarch64-unknown-linux-musl.tgz.tya"
    const val MEMBER_NAME = "ty-aarch64-unknown-linux-musl/ty"
    const val FILE_NAME = "ty"

    const val ARCHIVE_BYTES = 14_577_689L
    const val ARCHIVE_SHA256 = "54ff3bf523f798b4204606bd43ca31dccec21eddfa4b36a7da0c7caa8eb36c5f"
    const val BINARY_BYTES = 31_024_608L
    const val BINARY_SHA256 = "97eb1c14ec777626ade250c2633d919b7a7831debc82272555187496d8e9aa67"

    private const val TARGET_NAME = FILE_NAME
    private const val BUFFER_BYTES = 64 * 1024

    /**
     * 安装到 [targetDir] 下的固定文件名 `ty`。已有且哈希正确时直接复用；否则先写同目录临时文件，
     * 校验通过后再 `ATOMIC_MOVE + REPLACE_EXISTING` 替换。失败只清理临时文件，旧文件保持不变，
     * 不会触碰容器 rootfs。
     */
    fun install(asset: InputStream, targetDir: File): File {
        prepareDirectory(targetDir)
        cleanupStaleTemps(targetDir)
        val target = File(targetDir, TARGET_NAME)
        if (verify(target)) {
            applyGuestMode(target)
            lockDirectory(targetDir)
            return target
        }

        var archiveTemp: File? = null
        var extractedTemp: File? = null
        try {
            archiveTemp = File.createTempFile(".ty-archive-", ".tmp", targetDir)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            BufferedInputStream(asset).use { input ->
                FileOutputStream(archiveTemp).use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > ARCHIVE_BYTES) {
                            throw IOException("LSP_ASSET_OVERSIZE")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            if (total != ARCHIVE_BYTES || digest.digest().toHex() != ARCHIVE_SHA256) {
                throw IOException("LSP_ASSET_HASH_MISMATCH")
            }

            extractedTemp = File.createTempFile(".ty-binary-", ".tmp", targetDir)
            extractMember(archiveTemp, extractedTemp, MEMBER_NAME, BINARY_BYTES)
            if (extractedTemp.length() != BINARY_BYTES || sha256(extractedTemp) != BINARY_SHA256) {
                throw IOException("LSP_COMMAND_HASH_MISMATCH")
            }
            applyGuestMode(extractedTemp)
            Files.move(
                extractedTemp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            applyGuestMode(target)
            return target
        } finally {
            runCatching { archiveTemp?.delete() }
            runCatching { extractedTemp?.delete() }
            lockDirectory(targetDir)
        }
    }

    /** 轻量可用性：真实普通文件、长度正确、可执行；不重新计算 31 MB 哈希。 */
    fun isUsable(target: File): Boolean = runCatching {
        val path = target.toPath()
        Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
            target.length() == BINARY_BYTES &&
            target.canRead() &&
            target.canExecute()
    }.getOrDefault(false)

    /** 启动前深度校验：真实普通文件 + 长度 + SHA-256。 */
    fun verify(target: File): Boolean = runCatching {
        if (!isUsable(target)) return false
        sha256(target) == BINARY_SHA256
    }.getOrDefault(false)

    /**
     * 只提取一个固定普通文件成员。归档校验已在调用方完成；这里仍拒绝非目录的多余成员、
     * 符号链接/硬链接、重复成员、越界大小和拷贝超限，避免归档解析本身成为攻击面。
     */
    internal fun extractMember(archive: File, destination: File, memberName: String, maxBytes: Long) {
        if (!isSafeMemberName(memberName)) throw IOException("LSP_ASSET_MEMBER_INVALID")
        var found = false
        FileInputStream(archive).use { raw ->
            GZIPInputStream(BufferedInputStream(raw)).use { gzip ->
                TarArchiveInputStream(gzip).use { tar ->
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        if (entry.name != memberName) {
                            if (entry.isDirectory) continue
                            throw IOException("LSP_ASSET_MEMBER_UNEXPECTED")
                        }
                        if (found) throw IOException("LSP_ASSET_MEMBER_DUPLICATE")
                        if (!entry.isFile || entry.isSymbolicLink || entry.isLink) {
                            throw IOException("LSP_ASSET_MEMBER_INVALID")
                        }
                        if (entry.size <= 0L || entry.size > maxBytes) {
                            throw IOException("LSP_ASSET_MEMBER_SIZE")
                        }
                        destination.outputStream().use { output ->
                            var written = 0L
                            val buffer = ByteArray(BUFFER_BYTES)
                            while (true) {
                                val read = tar.read(buffer)
                                if (read < 0) break
                                written += read
                                if (written > maxBytes) throw IOException("LSP_ASSET_MEMBER_SIZE")
                                output.write(buffer, 0, read)
                            }
                            output.fd.sync()
                        }
                        if (destination.length() != entry.size) {
                            throw IOException("LSP_ASSET_MEMBER_TRUNCATED")
                        }
                        found = true
                    }
                }
            }
        }
        if (!found) throw IOException("LSP_ASSET_MEMBER_MISSING")
    }

    internal fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun prepareDirectory(dir: File) {
        if (Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            !Files.isDirectory(dir.toPath(), LinkOption.NOFOLLOW_LINKS)
        ) {
            throw IOException("LSP_COMMAND_DIR_INVALID")
        }
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("LSP_COMMAND_DIR_INVALID")
        if (Files.isSymbolicLink(dir.toPath())) throw IOException("LSP_COMMAND_DIR_INVALID")
        dir.setReadable(true, false)
        dir.setExecutable(true, false)
        dir.setWritable(true, false)
    }

    private fun cleanupStaleTemps(dir: File) {
        dir.listFiles()?.forEach { file ->
            if (file.name.startsWith(".ty-archive-") || file.name.startsWith(".ty-binary-")) {
                runCatching { file.delete() }
            }
        }
    }

    private fun lockDirectory(dir: File) {
        dir.setReadable(true, false)
        dir.setExecutable(true, false)
        dir.setWritable(false, false)
    }

    private fun applyGuestMode(file: File) {
        file.setReadable(true, false)
        file.setExecutable(true, false)
        file.setWritable(false, false)
    }

    private fun isSafeMemberName(name: String): Boolean =
        name.isNotEmpty() &&
            !name.startsWith("/") &&
            !name.contains('\u0000') &&
            !name.contains('\n') &&
            name.split('/').none { it.isEmpty() || it == "." || it == ".." }

    private fun ByteArray.toHex(): String {
        val chars = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (index in indices) {
            val value = this[index].toInt() and 0xff
            chars[index * 2] = digits[value ushr 4]
            chars[index * 2 + 1] = digits[value and 0x0f]
        }
        return String(chars)
    }
}