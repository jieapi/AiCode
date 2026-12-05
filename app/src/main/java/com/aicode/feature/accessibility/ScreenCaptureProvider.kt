package com.aicode.feature.accessibility

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.root.RootManager
import com.aicode.feature.agent.domain.shizuku.ShizukuManager
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** 截图来源，用于结果回显与排障（AI 与用户都能看出这张图是怎么来的）。 */
enum class ScreenCaptureSource(val label: String) {
    ACCESSIBILITY("无障碍服务"),
    ROOT("root screencap"),
    SHIZUKU("Shizuku screencap")
}

/** 一张截图的最终产物：落盘 JPEG + 供模型直接看图的 base64。 */
data class CapturedScreen(
    val file: File,
    val base64Data: String,
    val width: Int,
    val height: Int,
    val source: ScreenCaptureSource
)

/**
 * 截屏的三级回退。
 *
 * 无障碍截屏（`AccessibilityService.takeScreenshot`，API 30+）在不少 ROM / 定制系统上会被
 * 直接拒绝或返回空帧——此时 AI 就只能读节点文本、看不到画面。为了不让能力凭空消失，
 * 按下面的顺序找可用通道：
 *
 * 1. **无障碍**：最快，不需要额外权限；
 * 2. **root**：`su -c screencap -p`，直接写进应用私有 cacheDir（root 身份写，0644 可读）；
 * 3. **Shizuku**：shell 身份 `screencap -p` 到 `/data/local/tmp`，再用 `base64` 经命令通道
 *    回传（走 FD 管道读取，不受 binder 事务大小限制）。
 *
 * 三条都不通才返回 null——调用方据此给出「用 dump 读文本」的替代建议。
 */
@Singleton
class ScreenCaptureProvider @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val rootManager: RootManager,
    private val shizukuManager: ShizukuManager
) {
    private companion object {
        const val TAG = "ScreenCaptureProvider"

        /** screencap 单次超时（毫秒）：4K 屏写 PNG 也能在几秒内完成，留足余量。 */
        const val ROOT_TIMEOUT_MS = 20_000L

        /** Shizuku 通道要额外做 base64，给更宽松的上限。 */
        const val SHIZUKU_TIMEOUT_MS = 30_000L

        /** Shizuku 回传用的临时文件（shell 可写、应用不可读，故必须编码回传）。 */
        const val SHIZUKU_TMP_DIR = "/data/local/tmp"

        /** 截图保留上限：最多留多少张、最长留多久（超龄或超量即删）。 */
        const val MAX_KEPT_CAPTURES = 30
        const val MAX_CAPTURE_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /** 本模块产生的文件名：`aicode-shot-<毫秒时间戳>.jpg|png`。 */
        val CAPTURE_NAME = Regex("^aicode-shot-\\d+\\.(jpg|png)$")
    }

    /** 按 无障碍 → root → Shizuku 的顺序尝试截屏；全部失败返回 null。 */
    suspend fun capture(maxWidth: Int = 1080, quality: Int = 80): CapturedScreen? {
        captureViaAccessibility(maxWidth, quality)?.let { return finish(it) }
        captureViaRoot(maxWidth, quality)?.let { return finish(it) }
        captureViaShizuku(maxWidth, quality)?.let { return finish(it) }
        FileLogger.w(TAG, "三条截屏通道均不可用")
        return null
    }

    /** 成功截屏后顺手做一次保留策略清理，避免 cacheDir 无限增长。 */
    private fun finish(capture: CapturedScreen): CapturedScreen {
        val removed = pruneOldCaptures()
        if (removed > 0) FileLogger.d(TAG, "清理旧截图 $removed 张")
        return capture
    }

    /**
     * 磁盘保留策略：按修改时间倒序只留最新 [keep] 张，并删掉超过 [maxAgeMs] 的。
     *
     * 只动本模块自己生成的文件（`aicode-shot-*`），不碰 cacheDir 里其它东西。
     * 返回删除的张数。
     */
    fun pruneOldCaptures(
        keep: Int = MAX_KEPT_CAPTURES,
        maxAgeMs: Long = MAX_CAPTURE_AGE_MS
    ): Int {
        val now = System.currentTimeMillis()
        var removed = 0
        captureFiles()
            .sortedByDescending { it.lastModified() }
            .forEachIndexed { index, file ->
                val expired = now - file.lastModified() > maxAgeMs
                if ((expired || index >= keep) && file.delete()) removed++
            }
        return removed
    }

    /** 当前保留的截图张数（设置页展示用）。 */
    fun captureFileCount(): Int = captureFiles().size

    /** 清空全部 AI 截图，返回删除张数（设置页「清空 AI 截图」用）。 */
    fun clearAllCaptures(): Int {
        var removed = 0
        captureFiles().forEach { if (it.delete()) removed++ }
        if (removed > 0) FileLogger.d(TAG, "已清空 AI 截图 $removed 张")
        return removed
    }

    private fun captureFiles(): List<File> =
        context.cacheDir
            .listFiles { file -> file.isFile && CAPTURE_NAME.matches(file.name) }
            ?.toList()
            .orEmpty()

    /** 无障碍截屏：系统可能不支持（API < 30）或直接拒绝（部分 ROM）。 */
    private suspend fun captureViaAccessibility(maxWidth: Int, quality: Int): CapturedScreen? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val service = AccessibilityBridge.service() ?: return null
        val shot = try {
            service.captureScreenshot(maxWidth, quality)
        } catch (e: Exception) {
            FileLogger.w(TAG, "无障碍截屏异常", e)
            null
        } ?: return null
        return CapturedScreen(
            file = shot.file,
            base64Data = shot.base64Data,
            width = shot.width,
            height = shot.height,
            source = ScreenCaptureSource.ACCESSIBILITY
        )
    }

    /** root 通道：screencap 直接写进 cacheDir，应用自己读得到。 */
    private suspend fun captureViaRoot(maxWidth: Int, quality: Int): CapturedScreen? {
        if (rootManager.findSuBinary() == null) return null
        val raw = File(context.cacheDir, "aicode-shot-${System.currentTimeMillis()}.png")
        val path = raw.absolutePath
        val result = rootManager.runCommand(
            "screencap -p '$path' && chmod 644 '$path'",
            timeoutMs = ROOT_TIMEOUT_MS
        )
        // 部分设备的 SELinux 策略不允许 root 进程写应用私有目录：此时文件不存在或为空。
        if (result.exitCode != 0 || !raw.isFile || raw.length() <= 0L) {
            FileLogger.w(
                TAG,
                "root screencap 失败：exit=${result.exitCode} ${result.output.take(200)}"
            )
            raw.delete()
            return null
        }
        return encodeFromFile(raw, maxWidth, quality, ScreenCaptureSource.ROOT, deleteSource = true)
    }

    /**
     * Shizuku 通道：shell 身份 screencap 到 /data/local/tmp（应用不可读），
     * 再 base64 回传后由应用解码。命令输出通过 FD 管道读取，不受 binder 1MB 限制。
     */
    private suspend fun captureViaShizuku(maxWidth: Int, quality: Int): CapturedScreen? {
        if (shizukuManager.state.value != ShizukuState.READY) return null
        val name = "aicode-shot-${System.currentTimeMillis()}.png"
        val remote = "$SHIZUKU_TMP_DIR/$name"
        val result = shizukuManager.runCommand(
            "screencap -p '$remote' && chmod 644 '$remote' && base64 '$remote'; rm -f '$remote'",
            timeoutMs = SHIZUKU_TIMEOUT_MS
        )
        val encoded = result.output.filterNot { it.isWhitespace() }
        if (encoded.isEmpty()) {
            FileLogger.w(TAG, "Shizuku screencap 无输出：exit=${result.exitCode}")
            return null
        }
        val bytes = try {
            Base64.decode(encoded, Base64.DEFAULT)
        } catch (e: Exception) {
            FileLogger.w(TAG, "Shizuku 截图 base64 解码失败", e)
            return null
        }
        if (bytes.isEmpty()) return null
        return encodeFromBytes(bytes, maxWidth, quality, ScreenCaptureSource.SHIZUKU)
    }

    /** PNG 落盘文件 → 缩放后的 JPEG + base64。 */
    private suspend fun encodeFromFile(
        source: File,
        maxWidth: Int,
        quality: Int,
        sourceKind: ScreenCaptureSource,
        deleteSource: Boolean
    ): CapturedScreen? = withContext(Dispatchers.IO) {
        try {
            val bytes = source.readBytes()
            if (deleteSource) source.delete()
            encodeFromBytes(bytes, maxWidth, quality, sourceKind)
        } catch (e: Exception) {
            FileLogger.w(TAG, "读取截图文件失败", e)
            null
        }
    }

    private suspend fun encodeFromBytes(
        bytes: ByteArray,
        maxWidth: Int,
        quality: Int,
        sourceKind: ScreenCaptureSource
    ): CapturedScreen? = withContext(Dispatchers.IO) {
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: OutOfMemoryError) {
            FileLogger.w(TAG, "截图解码 OOM（图太大）")
            null
        } catch (e: Exception) {
            FileLogger.w(TAG, "截图解码失败", e)
            null
        } ?: return@withContext null

        val scaled = scaleDown(bitmap, maxWidth)
        if (scaled !== bitmap) bitmap.recycle()

        val out = File(context.cacheDir, "aicode-shot-${System.currentTimeMillis()}.jpg")
        try {
            FileOutputStream(out).use { stream ->
                scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(10, 100), stream)
            }
            val jpegBytes = out.readBytes()
            CapturedScreen(
                file = out,
                base64Data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP),
                width = scaled.width,
                height = scaled.height,
                source = sourceKind
            )
        } catch (e: Exception) {
            FileLogger.e(TAG, "截图转 JPEG 失败", e)
            null
        } finally {
            scaled.recycle()
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxWidth: Int): Bitmap {
        if (maxWidth <= 0 || bitmap.width <= maxWidth) return bitmap
        val ratio = maxWidth.toFloat() / bitmap.width
        val height = (bitmap.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, maxWidth, height, true)
    }
}