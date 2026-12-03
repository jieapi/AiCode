package com.aicode.core.theme

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class ThemeIconRole { NORMAL, MUTED, SELECTED }

/** [file] 由宿主校验并存入应用私有主题目录，替换图标时使用新路径。 */
data class ThemeIconEntry(val bitmap: ImageBitmap? = null, val file: File? = null, val tint: Color? = null)

data class ThemeIconSet(
    val entries: Map<String, ThemeIconEntry> = emptyMap(),
    val colors: Map<ThemeIconRole, Color> = emptyMap()
)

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

@Composable
fun ThemeIcon(
    key: String,
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    role: ThemeIconRole = ThemeIconRole.NORMAL
) {
    val icons = LocalThemeIcons.current
    val entry = icons.entries[key]
    val iconTint = entry?.tint ?: icons.colors[role] ?: tint
    val bitmap = entry?.bitmap ?: entry?.file?.let { file ->
        val context = LocalContext.current
        var decoded by remember(context, file) { mutableStateOf<ImageBitmap?>(null) }
        LaunchedEffect(context, file) {
            decoded = loadThemeIconBitmap(context, file)
        }
        decoded
    }
    if (bitmap != null) {
        Icon(
            bitmap = bitmap,
            contentDescription = contentDescription,
            // 位图的固有大小是像素，不能让它撑开默认按 vector 尺寸布局的按钮。
            modifier = modifier.size(imageVector.defaultWidth, imageVector.defaultHeight),
            tint = iconTint
        )
    } else {
        Icon(imageVector = imageVector, contentDescription = contentDescription, modifier = modifier, tint = iconTint)
    }
}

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
