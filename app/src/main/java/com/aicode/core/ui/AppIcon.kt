package com.aicode.core.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon as MaterialIcon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import com.aicode.core.theme.LocalThemeIcons
import com.aicode.core.theme.ThemeIconEntry
import com.aicode.core.theme.ThemeIconRole
import com.aicode.core.theme.ThemeIconSet
import com.aicode.core.theme.ThemePackAssetReader
import com.aicode.core.theme.loadThemeIconBitmap

/**
 * 全 App 统一的图标入口：先按位置键（[themeKey]），再按 Feather 图形名查主题覆盖，
 * 最后回落到内置矢量图。未安装主题时与 Material3 Icon 行为一致。
 */
@Composable
fun AppIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    themeKey: String? = null,
    role: ThemeIconRole = ThemeIconRole.NORMAL
) {
    val icons = LocalThemeIcons.current
    val glyphId = remember(imageVector) { themeGlyphId(imageVector) }
    val entry = selectThemeIconEntry(icons, themeKey, glyphId)
    val bitmap = rememberThemeIconBitmap(entry)
    val roleColor = if (themeKey != null) icons.colors[role] else null
    val iconTint = resolveThemeIconTint(entry, bitmap != null, roleColor, tint)
    if (bitmap != null) {
        MaterialIcon(
            bitmap = bitmap,
            contentDescription = contentDescription,
            // 位图的固有大小是像素，不能让它撑开默认按 vector 尺寸布局的按钮。
            modifier = modifier.size(imageVector.defaultWidth, imageVector.defaultHeight),
            tint = iconTint
        )
    } else {
        MaterialIcon(imageVector = imageVector, contentDescription = contentDescription, modifier = modifier, tint = iconTint)
    }
}

@Composable
fun AppIcon(
    painter: Painter,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current
) {
    MaterialIcon(painter = painter, contentDescription = contentDescription, modifier = modifier, tint = tint)
}

@Composable
fun AppIcon(
    bitmap: ImageBitmap,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current
) {
    MaterialIcon(bitmap = bitmap, contentDescription = contentDescription, modifier = modifier, tint = tint)
}

@Composable
private fun rememberThemeIconBitmap(entry: ThemeIconEntry?): ImageBitmap? {
    entry?.bitmap?.let { return it }
    val file = entry?.file ?: return null
    val context = LocalContext.current
    var decoded by remember(context, file) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context, file) {
        decoded = loadThemeIconBitmap(context, file)
    }
    return decoded
}

internal fun themeGlyphId(imageVector: ImageVector): String? {
    val name = imageVector.name
    if (name.isBlank()) return null
    val id = featherIconName(name)
    return id.takeIf { featherIcon(it) === imageVector }
}

internal fun selectThemeIconEntry(icons: ThemeIconSet, themeKey: String?, glyphId: String?): ThemeIconEntry? {
    if (themeKey != null) icons.entries[themeKey]?.let { return it }
    if (glyphId != null) {
        icons.glyphs[glyphId]?.let { return it }
        icons.glyphs[ThemePackAssetReader.GLYPH_FALLBACK_KEY]?.let { return it }
    }
    return null
}

/**
 * 主题只给了位图而未指定 lightColor/darkColor 时保留图片原色，否则彩色图标会被角色色染成单色剪影。
 */
internal fun resolveThemeIconTint(
    entry: ThemeIconEntry?,
    hasBitmap: Boolean,
    roleColor: Color?,
    callerTint: Color
): Color = when {
    entry?.tint != null -> entry.tint
    hasBitmap -> Color.Unspecified
    roleColor != null -> roleColor
    else -> callerTint
}
