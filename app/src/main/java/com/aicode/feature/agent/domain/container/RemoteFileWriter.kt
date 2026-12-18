package com.aicode.feature.agent.domain.container

import com.aicode.core.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.SFTPClient
import java.util.EnumSet
import java.util.UUID

// 与 RemoteSshConnection 共用日志标签，便于按连接统一过滤
private const val TAG = "RemoteSshConnection"

/** 经 SFTP 向远程写文件：释放 App 内置资源，并提供给凭据注入复用的原子写。 */
internal class RemoteFileWriter(private val connection: RemoteSshConnection) {

    /** 释放 App 内置资源到远程 `~/.aicode/<destSubdir>/`，只补缺失文件；语义见 [RemoteSshConnection.uploadBuiltinFiles]。 */
    suspend fun uploadBuiltinFiles(
        destSubdir: String,
        files: Map<String, ByteArray>,
        executable: Boolean = false
    ) {
        if (files.isEmpty()) return
        if (connection.execClient == null) return
        val home = connection.remoteHome ?: return
        val destDir = home.trimEnd('/') + "/.aicode/" + destSubdir.trim('/')
        withContext(Dispatchers.IO) {
            runCatching {
                connection.withSftpChannel { sftp ->
                    sftp.mkdirs(destDir)
                    for ((name, bytes) in files) {
                        val dest = "$destDir/$name"
                        if (sftp.statExistence(dest) == null) {
                            write(sftp, dest, bytes, executable, overwrite = false)
                        }
                    }
                }
                FileLogger.i(TAG, "已释放 ${files.size} 个内置文件到远程 $destDir")
            }.onFailure { FileLogger.w(TAG, "释放内置文件到远程失败: $destSubdir", it) }
        }
    }

    /** 写一个远程文件；调用方必须已持有该通道的租约。 */
    fun write(
        client: SFTPClient,
        dest: String,
        bytes: ByteArray,
        executable: Boolean = false,
        overwrite: Boolean = true
    ) {
        val temporary = "$dest.tmp.${UUID.randomUUID()}"
        try {
            client.open(temporary, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.EXCL)).use { file ->
                client.chmod(temporary, if (executable) 448 else 384)
                var offset = 0
                while (offset < bytes.size) {
                    val count = minOf(32 * 1024, bytes.size - offset)
                    file.write(offset.toLong(), bytes, offset, count)
                    offset += count
                }
            }
            check(client.size(temporary) == bytes.size.toLong()) { "Remote file size mismatch" }
            if (overwrite) {
                client.rename(temporary, dest, EnumSet.of(RenameFlags.ATOMIC, RenameFlags.OVERWRITE))
            } else if (client.statExistence(dest) == null) {
                client.rename(temporary, dest)
            }
        } finally {
            runCatching { client.rm(temporary) }
        }
    }
}
