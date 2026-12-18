package com.aicode.feature.backup.data

import com.aicode.core.util.FileLogger
import com.aicode.feature.backup.domain.BackupCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.TAG

internal suspend fun BackupManagerImpl.prepareImportFile(input: InputStream, password: CharArray?): File = withContext(Dispatchers.IO) {
    val temp = createTempFile()
    try {
        FileOutputStream(temp).buffered().use { output ->
            val source = input.buffered()
            val pw = password?.takeIf { it.isNotEmpty() }
            if (pw == null) source.copyTo(output) else BackupCrypto.decryptStream(source, output, pw)
        }
        temp
    } catch (e: Throwable) {
        temp.delete()
        throw e
    }
}

/** 打开 tar 流：先按需解密到临时文件，再解压；调用方负责 [TarSource.close]。 */
internal fun BackupManagerImpl.openTar(input: InputStream, pw: CharArray?): TarSource {
    if (pw == null) {
        FileLogger.i(TAG, "明文备份：直接解压 tar.gz")
        val p = BufferedInputStream(input)
        val gz = GzipCompressorInputStream(p)
        return TarSource(TarArchiveInputStream(gz), null)
    }
    FileLogger.i(TAG, "加密备份：先解密到临时文件")
    val temp = createTempFile()
    try {
        BufferedInputStream(input).use { src ->
            FileOutputStream(temp).buffered().use { dst -> BackupCrypto.decryptStream(src, dst, pw) }
        }
        val p = FileInputStream(temp).buffered()
        val gz = GzipCompressorInputStream(p)
        return TarSource(TarArchiveInputStream(gz), temp)
    } catch (e: Throwable) {
        temp.delete()
        throw e
    }
}

internal fun BackupManagerImpl.writeTarEntry(tar: TarArchiveOutputStream, name: String, content: ByteArray) {
    val entry = TarArchiveEntry(name).apply { size = content.size.toLong() }
    tar.putArchiveEntry(entry)
    tar.write(content)
    tar.closeArchiveEntry()
}

/** 打开的 tar 流封装：加密导入时附带解密用的临时文件，关闭时一并清理。 */
internal class TarSource(
    val tar: TarArchiveInputStream,
    private val temp: File?
) : AutoCloseable {
    override fun close() {
        runCatching { tar.close() }
        temp?.delete()
    }
}
