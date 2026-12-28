package com.aicode.core.theme

import androidx.compose.ui.graphics.Color
import com.aicode.core.ui.featherIcon
import com.aicode.core.ui.featherIconName
import androidx.compose.ui.graphics.luminance
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
enum class ThemePackSlot { APP, ICONS, TERMINAL, EDITOR, BACKGROUND }

@Serializable
data class ThemePackSpec(
    val schemaVersion: Int,
    val name: String,
    val app: ThemePackApp? = null,
    val icons: Map<String, ThemePackIcon> = emptyMap(),
    val glyphs: Map<String, ThemePackIcon> = emptyMap(),
    val iconColors: ThemePackIconColors? = null,
    val terminal: ThemePackTerminal? = null,
    val editor: ThemePackEditor? = null,
    val background: ThemePackBackground? = null
) {
    fun supplies(slot: ThemePackSlot): Boolean = when (slot) {
        ThemePackSlot.APP -> app != null
        ThemePackSlot.ICONS -> icons.isNotEmpty() || glyphs.isNotEmpty() || iconColors != null
        ThemePackSlot.TERMINAL -> terminal != null
        ThemePackSlot.EDITOR -> editor != null && (editor.light != null || editor.dark != null)
        ThemePackSlot.BACKGROUND -> background != null
    }

    fun forSlot(slot: ThemePackSlot): ThemePackSpec = copy(
        app = app.takeIf { slot == ThemePackSlot.APP },
        icons = if (slot == ThemePackSlot.ICONS) icons else emptyMap(),
        glyphs = if (slot == ThemePackSlot.ICONS) glyphs else emptyMap(),
        iconColors = iconColors.takeIf { slot == ThemePackSlot.ICONS },
        terminal = terminal.takeIf { slot == ThemePackSlot.TERMINAL },
        editor = editor.takeIf { slot == ThemePackSlot.EDITOR },
        background = background.takeIf { slot == ThemePackSlot.BACKGROUND }
    )
}

@Serializable
data class ThemePackApp(val light: ThemePackSeed, val dark: ThemePackSeed)

@Serializable
data class ThemePackSeed(
    val primary: String,
    val secondary: String,
    val tertiary: String,
    val background: String,
    val surface: String,
    val surfaceVariant: String,
    val onSurface: String,
    val onSurfaceVariant: String,
    val outline: String,
    val outlineVariant: String
) {
    internal fun values(): List<String> = listOf(
        primary, secondary, tertiary, background, surface, surfaceVariant,
        onSurface, onSurfaceVariant, outline, outlineVariant
    )

    internal fun toSeed(): AppThemeSeed = values().map(::themePackColor).let { colors ->
        AppThemeSeed(
            colors[0], colors[1], colors[2], colors[3], colors[4], colors[5],
            colors[6], colors[7], colors[8], colors[9]
        )
    }
}

@Serializable
data class ThemePackIcon(val file: String? = null, val lightColor: String? = null, val darkColor: String? = null)

@Serializable
data class ThemePackIconColors(val light: ThemePackRoleColors? = null, val dark: ThemePackRoleColors? = null)

@Serializable
data class ThemePackRoleColors(val normal: String? = null, val muted: String? = null, val selected: String? = null) {
    internal fun values(): List<String> = listOfNotNull(normal, muted, selected)
}

@Serializable
data class ThemePackTerminal(val background: String, val foreground: String, val cursor: String, val ansi: List<String>)

/** 主题包提供的编辑器语义色板；light / dark 至少提供一个，缺少的一侧回落到内置预设。 */
@Serializable
data class ThemePackEditor(
    val light: ThemePackEditorColors? = null,
    val dark: ThemePackEditorColors? = null
)

@Serializable
data class ThemePackEditorColors(
    val background: String,
    val foreground: String,
    val comment: String,
    val string: String,
    val keyword: String,
    val number: String,
    val function: String,
    val type: String,
    val variable: String,
    val constant: String,
    val operator: String,
    val selection: String? = null
) {
    internal fun values(): List<String> = listOfNotNull(
        background, foreground, comment, string, keyword, number, function, type,
        variable, constant, operator, selection
    )
}

@Serializable
data class ThemePackBackground(val file: String, val opacity: Float = 0.15f)

@Serializable
data class PreparedThemePack(val pluginId: String, val themeId: String, val revision: String, val spec: ThemePackSpec) {
    val key: String get() = "$pluginId:$themeId"
}

internal val themePackColorPattern = Regex("^#[0-9a-fA-F]{6}$")
internal fun themePackArgb(value: String): Int = (0xFF000000L or value.substring(1).toLong(16)).toInt()
internal fun themePackColor(value: String): Color = Color(themePackArgb(value))

object ThemePackAssetReader {
    private const val MAX_SPEC_BYTES = 128L * 1024
    internal const val MAX_ICON_BYTES = 256L * 1024
    internal const val MAX_BACKGROUND_BYTES = 4L * 1024 * 1024
    private val iconKey = Regex("^[a-z][a-zA-Z0-9]*(\\.[a-z][a-zA-Z0-9]*)+$")
    private val glyphKey = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    internal const val GLYPH_FALLBACK_KEY = "*"
    private val iconExtensions = setOf("png", "webp")
    private val backgroundExtensions = setOf("png", "webp", "jpg", "jpeg")

    @Throws(IOException::class)
    fun read(root: File, relativePath: String): ThemePackSpec {
        val file = asset(root, relativePath, setOf("json"), MAX_SPEC_BYTES)
        val spec = try {
            Json.decodeFromString<ThemePackSpec>(file.readText())
        } catch (e: SerializationException) {
            throw IOException("theme: invalid JSON", e)
        }
        checkAsset(spec.schemaVersion == 1, "schemaVersion")
        checkAsset(spec.name.isNotBlank() && spec.name.length <= 80 && spec.name.none { it.isISOControl() }, "name")
        checkAsset(ThemePackSlot.entries.any(spec::supplies), "theme: no appearance data")
        spec.app?.let {
            colors(it.light.values() + it.dark.values())
            // 部分现有界面通过主题底色判断明暗。
            checkAsset(themePackColor(it.light.background).luminance() >= 0.5f &&
                themePackColor(it.dark.background).luminance() < 0.5f, "app: light/dark background")
        }
        checkAsset(spec.icons.size <= 256, "icons: too many entries")
        for ((key, icon) in spec.icons) {
            checkAsset(key.length <= 80 && iconKey.matches(key), "icons: invalid key")
            checkAsset(icon.file != null || icon.lightColor != null || icon.darkColor != null, "icons.$key")
            colors(listOfNotNull(icon.lightColor, icon.darkColor))
            icon.file?.let { iconAsset(root, it) }
        }
        checkAsset(spec.glyphs.size <= 256, "glyphs: too many entries")
        val glyphs = spec.glyphs.entries.associate { (rawKey, icon) ->
            val key = if (rawKey == GLYPH_FALLBACK_KEY) rawKey else featherIconName(rawKey)
            checkAsset(key.length <= 80 && (key == GLYPH_FALLBACK_KEY || glyphKey.matches(key)), "glyphs: invalid key")
            checkAsset(key == GLYPH_FALLBACK_KEY || featherIcon(key) != null, "glyphs: unknown icon $rawKey")
            checkAsset(icon.file != null || icon.lightColor != null || icon.darkColor != null, "glyphs.$rawKey")
            colors(listOfNotNull(icon.lightColor, icon.darkColor))
            icon.file?.let { iconAsset(root, it) }
            key to icon
        }
        checkAsset(glyphs.size == spec.glyphs.size, "glyphs: duplicate keys")
        spec.iconColors?.let {
            val values = it.light?.values().orEmpty() + it.dark?.values().orEmpty()
            checkAsset(values.isNotEmpty(), "iconColors")
            colors(values)
        }
        spec.terminal?.let {
            checkAsset(it.ansi.size == 16, "terminal.ansi: expected 16 colors")
            colors(listOf(it.background, it.foreground, it.cursor) + it.ansi)
        }
        spec.editor?.let {
            checkAsset(it.light != null || it.dark != null, "editor: expected light or dark")
            it.light?.let { palette ->
                colors(palette.values())
                checkAsset(themePackColor(palette.background).luminance() >= 0.5f, "editor.light.background")
            }
            it.dark?.let { palette ->
                colors(palette.values())
                checkAsset(themePackColor(palette.background).luminance() < 0.5f, "editor.dark.background")
            }
        }
        spec.background?.let {
            checkAsset(it.opacity in 0f..0.2f, "background.opacity")
            backgroundAsset(root, it.file)
        }
        return spec.copy(glyphs = glyphs)
    }

    internal fun iconAsset(root: File, path: String): File = asset(root, path, iconExtensions, MAX_ICON_BYTES)
    internal fun backgroundAsset(root: File, path: String): File = asset(root, path, backgroundExtensions, MAX_BACKGROUND_BYTES)

    private fun colors(values: List<String>) = checkAsset(values.all(themePackColorPattern::matches), "color: expected #RRGGBB")

    private fun asset(root: File, path: String, extensions: Set<String>, maxBytes: Long): File {
        val parts = path.split('/')
        checkAsset(path.length in 1..200 && parts.size <= 8 && path.none { it == '\\' || it.isISOControl() } &&
            parts.none { it.isEmpty() || it == "." || it == ".." }, "unsafe theme path")
        val directory = root.canonicalFile
        val file = File(directory, path)
        checkAsset(file.canonicalFile == file && file.extension.lowercase() in extensions &&
            file.isFile && file.length() in 1..maxBytes, "invalid theme asset: $path")
        return file
    }

    private fun checkAsset(valid: Boolean, message: String) {
        if (!valid) throw IOException(message)
    }
}
