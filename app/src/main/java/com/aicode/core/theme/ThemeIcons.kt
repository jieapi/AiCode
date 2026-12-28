package com.aicode.core.theme

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ThemeIconRole { NORMAL, MUTED, SELECTED }

/** [file] 由宿主校验并存入应用私有主题目录，替换图标时使用新路径。 */
data class ThemeIconEntry(val bitmap: ImageBitmap? = null, val file: File? = null, val tint: Color? = null)

data class ThemeProviderIconEntry(val keywords: List<String>, val entry: ThemeIconEntry)

data class ThemeFileIconEntry(
    val entry: ThemeIconEntry,
    val extensions: Set<String> = emptySet(),
    val names: Set<String> = emptySet(),
    val directory: Boolean = false
)

data class ThemeIconSet(
    val entries: Map<String, ThemeIconEntry> = emptyMap(),
    val glyphs: Map<String, ThemeIconEntry> = emptyMap(),
    val providerIcons: List<ThemeProviderIconEntry> = emptyList(),
    val fileIcons: List<ThemeFileIconEntry> = emptyList(),
    val colors: Map<ThemeIconRole, Color> = emptyMap()
)

/** 按列表顺序返回第一个命中候选文本（不区分大小写的子串）的供应商图标。 */
fun ThemeIconSet.findProviderIcon(candidates: List<String>): ThemeIconEntry? = providerIcons.firstOrNull { item ->
    item.keywords.any { keyword -> keyword.isNotEmpty() && candidates.any { it.contains(keyword, ignoreCase = true) } }
}?.entry

/** 目录只匹配 directory 项；文件先按精确文件名、再按扩展名（均不区分大小写），类内按数组顺序。 */
fun ThemeIconSet.findFileIcon(name: String, isDirectory: Boolean): ThemeIconEntry? {
    if (isDirectory) return fileIcons.firstOrNull { it.directory }?.entry
    val lower = name.lowercase()
    fileIcons.firstOrNull { lower in it.names }?.let { return it.entry }
    val dot = lower.lastIndexOf('.')
    if (dot in 0 until lower.lastIndex) {
        val ext = lower.substring(dot + 1)
        fileIcons.firstOrNull { ext in it.extensions }?.let { return it.entry }
    }
    return null
}

val LocalThemeIcons = compositionLocalOf { ThemeIconSet() }

val STARTUP_THEME_ICON_KEYS: Set<String> = setOf(
    "chat.menu",
    "chat.new",
    "chat.overflow",
    "chat.add",
    "chat.idleSend"
)

val THEME_ICON_KEYS: Set<String> = STARTUP_THEME_ICON_KEYS + setOf(
    "chat.touchLock",
    "chat.expandInput",
    "chat.collapseInput",
    "navigation.terminal",
    "navigation.git",
    "navigation.browser",
    "navigation.settings",
    "drawer.search",
    "drawer.clearSearch",
    "drawer.addFolder",
    "drawer.refreshFiles",
    "editor.tab.close",
    "settings.general",
    "settings.appearance",
    "settings.terminal",
    "settings.background",
    "settings.language",
    "settings.providers",
    "settings.defaultModels",
    "settings.mcp",
    "settings.skills",
    "settings.subAgents",
    "settings.plugins",
    "settings.prompts",
    "settings.container",
    "settings.proxy",
    "settings.remoteServers",
    "settings.permissions",
    "settings.appPermissions",
    "settings.backgroundRun",
    "settings.sessionManagement",
    "settings.tokenStats",
    "settings.storage",
    "settings.backup",
    "settings.log",
    "settings.userGuide",
    "settings.onboarding",
    "settings.sponsor",
    "settings.about"
)

private const val MAX_THEME_ICON_BYTES = 256L * 1024
private const val MAX_THEME_ICON_EDGE = 256

suspend fun loadThemeIconBitmap(context: Context, file: File): ImageBitmap? = withContext(Dispatchers.IO) {
    try {
        val privateRoot = context.filesDir.canonicalFile.resolve("appearance-packs").toPath()
        val asset = file.canonicalFile
        if (!asset.toPath().startsWith(privateRoot) || !asset.isFile || asset.length() !in 1..MAX_THEME_ICON_BYTES) {
            return@withContext null
        }
        val mimeType = when (asset.extension.lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> return@withContext null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(asset.path, bounds)
        if (bounds.outMimeType != mimeType || bounds.outWidth !in 1..MAX_THEME_ICON_EDGE ||
            bounds.outHeight !in 1..MAX_THEME_ICON_EDGE
        ) {
            return@withContext null
        }
        val bitmap = BitmapFactory.decodeFile(asset.path) ?: return@withContext null
        if (bitmap.hasAlpha()) bitmap.asImageBitmap() else {
            bitmap.recycle()
            null
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}
