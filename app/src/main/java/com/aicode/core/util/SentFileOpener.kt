package com.aicode.core.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 用系统对应 App 打开本地文件：APK（含 .apks / .xapk）走系统安装器，其余按 MIME 拉起 ACTION_VIEW。
 *
 * 聊天文件卡片点击与插件 `host.ui.openFile` 共用这一入口，保证授权判定、FileProvider 授权 URI
 * 与安装引导的行为一致。
 */
object SentFileOpener {

    sealed interface Result {
        /** 已拉起系统打开（`install = false`）或系统安装器（`install = true`）。 */
        data class Opened(val install: Boolean) : Result

        /** 本地文件不存在或不可读。 */
        data object Missing : Result

        /** 文件落在 FileProvider 目录树之外，且复制进 cacheDir 也失败。 */
        data object Unshareable : Result

        /** APK 缺少「安装未知应用」权限，需要先去系统设置页授权。 */
        data object InstallPermissionRequired : Result

        /** 设备上没有可处理该文件的 App。 */
        data object NoHandler : Result
    }

    suspend fun open(
        context: Context,
        localFile: File,
        fileName: String,
        mimeType: String
    ): Result {
        if (!localFile.isFile) return Result.Missing
        if (isApk(fileName, mimeType)) {
            val installable = withContext(Dispatchers.IO) {
                if (isShareable(context, localFile)) localFile else copyToShareCache(context, localFile)
            } ?: return Result.Unshareable
            return withContext(Dispatchers.Main) {
                when (ApkInstaller.install(context, installable)) {
                    ApkInstaller.Result.STARTED -> Result.Opened(install = true)
                    ApkInstaller.Result.NEED_PERMISSION -> Result.InstallPermissionRequired
                    ApkInstaller.Result.NO_HANDLER -> Result.NoHandler
                }
            }
        }
        val shareable = withContext(Dispatchers.IO) {
            if (isShareable(context, localFile)) localFile else copyToShareCache(context, localFile)
        } ?: return Result.Unshareable
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareable)
        }.getOrNull() ?: return Result.Unshareable
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeType.ifBlank { "*/*" })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return withContext(Dispatchers.Main) {
            try {
                context.startActivity(intent)
                Result.Opened(install = false)
            } catch (e: Exception) {
                Result.NoHandler
            }
        }
    }

    /** 路径落在 FileProvider 声明的目录树内时可直接授权；不能就抛异常，故按能否取到 URI 判定。 */
    private fun isShareable(context: Context, file: File): Boolean =
        runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file) }.isSuccess

    /**
     * 把无法直接授权的文件（外部本地目录工作区、自定义挂载源、SD 卡等）复制进 cacheDir 再分享。
     * 目标目录按源路径散列分隔：既避开同名文件互相覆盖，也不把散列值挂进分享出去的文件名。
     */
    private fun copyToShareCache(context: Context, source: File): File? = runCatching {
        val dir = File(File(context.cacheDir, SHARE_CACHE_DIR), source.absolutePath.hashCode().toString())
        dir.mkdirs()
        val target = File(dir, source.name.ifBlank { "file" })
        source.copyTo(target, overwrite = true)
        target
    }.getOrNull()

    private fun isApk(fileName: String, mimeType: String): Boolean {
        if (mimeType.equals(ApkInstaller.APK_MIME_TYPE, ignoreCase = true)) return true
        val name = fileName.lowercase()
        return name.endsWith(".apk") || name.endsWith(".apks") || name.endsWith(".xapk")
    }

    private const val SHARE_CACHE_DIR = "sent_files"
}
