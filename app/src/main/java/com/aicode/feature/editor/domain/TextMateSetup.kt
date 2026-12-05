package com.aicode.feature.editor.domain

import android.content.Context
import android.graphics.Color as AndroidColor
import com.aicode.core.theme.ThemePackEditor
import com.aicode.core.util.FileLogger
import com.aicode.feature.editor.domain.model.EditorThemePalette
import com.aicode.feature.editor.domain.model.EditorThemePreset
import com.aicode.feature.editor.domain.model.paletteFor
import io.github.rosemoe.sora.lang.analysis.AsyncIncrementalAnalyzeManager
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import java.util.Locale
import org.eclipse.tm4e.core.registry.IThemeSource

/**
 * 当前生效的编辑器主题。
 *
 * [tint] 是编辑器背景向 App 表面色靠拢的比例：跟随应用时保留 0.9，使用显式主题时为 0，
 * 否则主题自带的背景会被 App 配色冲淡。
 */
data class ResolvedEditorTheme(
    val themeName: String,
    val isDark: Boolean,
    val tint: Float,
    /** 补全弹窗选中项底色；sora 默认的 #EEEEEE 太浅，按主题给一个明显可见的选中色。 */
    val completionSelection: Int,
    /** 补全弹窗匹配字符高亮色，保证在选中底色上仍然可读。 */
    val completionMatched: Int
)

/**
 * TextMate 语法与主题的一次性初始化。
 *
 * 语法包体积近 1 MB，[GrammarRegistry.loadGrammars] 会全量解析，必须在 IO 线程调用，
 * 不能放 Application.onCreate 或主线程，否则拖慢冷启动 / 卡首帧。
 */
object TextMateSetup {

    const val THEME_DARK = "dark_plus"
    const val THEME_LIGHT = "light_plus"

    @Volatile
    private var initialized = false

    private val loadedThemes = mutableSetOf<String>()

    /** 幂等：编辑器页每次打开都会调用，只有首次真正加载。 */
    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            // TextMate 分析是从第一行顺序跑到最后一行的（每行状态依赖上一行），大文件全量跑完要数秒。
            // 打开该开关后每分析 1000 行就把已得到的着色推给编辑器，首屏不必等全文分析结束。
            AsyncIncrementalAnalyzeManager.setUpdateStylesDuringAnalysis(true)
            FileProviderRegistry.getInstance()
                .addFileProvider(AssetsFileResolver(context.applicationContext.assets))
            loadThemes()
            GrammarRegistry.getInstance().loadGrammars(ASSET_LANGUAGES)
            initialized = true
        }
    }

    private fun loadThemes() {
        listOf(THEME_DARK to true, THEME_LIGHT to false).forEach { (name, dark) ->
            val path = "textmate/$name.json"
            val source = IThemeSource.fromInputStream(
                FileProviderRegistry.getInstance().tryGetInputStream(path),
                path,
                null
            )
            ThemeRegistry.getInstance().loadTheme(ThemeModel(source, name).apply { isDark = dark })
            loadedThemes += name
        }
        EditorThemePreset.ALL_PRESETS.mapNotNull { it.palette }.forEach { palette ->
            ensureGeneratedTheme(palette, dark = palette.isDarkPalette())
        }
    }

    /**
     * 解析并应用编辑器主题。优先级：主题包（当前明暗模式有对应色板）> 内置预设 > 跟随应用。
     */
    fun applyTheme(themeId: String, appDark: Boolean, pack: ThemePackEditor?): ResolvedEditorTheme {
        val packPalette = pack?.paletteFor(appDark)
        if (packPalette != null) {
            val name = ensureGeneratedTheme(packPalette, appDark)
            if (name != null && setTheme(name)) {
                return ResolvedEditorTheme(
                    themeName = name,
                    isDark = appDark,
                    tint = 0f,
                    completionSelection = AndroidColor.parseColor(selectionOf(packPalette)),
                    completionMatched = AndroidColor.parseColor(packPalette.keyword)
                )
            }
        }
        val preset = EditorThemePreset.findById(themeId)
        if (preset.palette != null) {
            val name = ensureGeneratedTheme(preset.palette, preset.dark)
            if (name != null && setTheme(name)) {
                return ResolvedEditorTheme(
                    themeName = name,
                    isDark = preset.dark,
                    tint = 0f,
                    completionSelection = AndroidColor.parseColor(selectionOf(preset.palette)),
                    completionMatched = AndroidColor.parseColor(preset.palette.keyword)
                )
            }
        }
        return applyFollowApp(appDark)
    }

    private fun applyFollowApp(dark: Boolean): ResolvedEditorTheme {
        val name = if (dark) THEME_DARK else THEME_LIGHT
        setTheme(name)
        return ResolvedEditorTheme(
            themeName = name,
            isDark = dark,
            tint = FOLLOW_APP_TINT,
            completionSelection = if (dark) FOLLOW_APP_DARK_SELECTION else FOLLOW_APP_LIGHT_SELECTION,
            completionMatched = if (dark) FOLLOW_APP_DARK_MATCHED else FOLLOW_APP_LIGHT_MATCHED
        )
    }

    private fun selectionOf(palette: EditorThemePalette): String =
        palette.selection ?: mix(palette.foreground, palette.background, 0.2f)

    private fun setTheme(name: String): Boolean = runCatching {
        ThemeRegistry.getInstance().setTheme(name)
    }.onFailure {
        FileLogger.w(TAG, "切换编辑器主题失败: $name", it)
    }.getOrDefault(false)

    /**
     * 把语义色板展开成 TextMate 主题 JSON 并注册；同名主题只加载一次。
     * 返回值是 ThemeRegistry 里的主题名，失败时为 null。
     */
    private fun ensureGeneratedTheme(palette: EditorThemePalette, dark: Boolean): String? {
        val name = "editor-${palette.themeKey()}-${if (dark) "dark" else "light"}"
        synchronized(this) {
            if (name in loadedThemes) return name
            return runCatching {
                val json = buildThemeJson(palette, dark)
                val source = IThemeSource.fromInputStream(
                    json.byteInputStream(Charsets.UTF_8),
                    "$name.json",
                    null
                )
                ThemeRegistry.getInstance().loadTheme(ThemeModel(source, name).apply { isDark = dark })
                loadedThemes += name
                name
            }.onFailure {
                FileLogger.w(TAG, "加载编辑器主题失败: $name", it)
            }.getOrNull()
        }
    }

    private fun buildThemeJson(palette: EditorThemePalette, dark: Boolean): String {
        val selection = selectionOf(palette)
        val lineHighlight = mix(palette.background, palette.foreground, 0.06f)
        val lineNumber = mix(palette.background, palette.foreground, 0.45f)
        val activeLineNumber = mix(palette.background, palette.foreground, 0.75f)
        val indentGuide = mix(palette.background, palette.foreground, 0.15f)
        val cursor = palette.keyword
        fun rule(scopes: List<String>, color: String, fontStyle: String? = null): String {
            val scopeJson = scopes.joinToString(",") { "\"$it\"" }
            val style = fontStyle?.let { ",\"fontStyle\":\"$it\"" }.orEmpty()
            return """{"scope":[$scopeJson],"settings":{"foreground":"$color"$style}}"""
        }
        val tokenColors = listOf(
            rule(listOf("comment", "punctuation.definition.comment"), palette.comment, "italic"),
            rule(listOf("string", "constant.other.symbol", "punctuation.definition.string"), palette.string),
            rule(listOf("constant.numeric", "constant.language", "constant.character"), palette.number),
            rule(listOf("constant.other", "variable.other.constant", "support.constant"), palette.constant),
            rule(listOf("keyword", "storage", "storage.type", "storage.modifier"), palette.keyword),
            rule(listOf("keyword.operator", "punctuation", "meta.brace", "meta.delimiter"), palette.operator),
            rule(listOf("entity.name.type", "entity.name.class", "entity.other.inherited-class", "support.type", "support.class"), palette.type),
            rule(listOf("entity.name.function", "support.function", "variable.function", "meta.function-call"), palette.function),
            rule(listOf("variable", "variable.other", "meta.object-literal.key"), palette.variable),
            rule(listOf("entity.name.tag", "support.class.component"), palette.keyword),
            rule(listOf("entity.other.attribute-name", "support.type.property-name"), palette.type),
            rule(listOf("markup.heading", "markup.bold"), palette.keyword, "bold"),
            rule(listOf("markup.inline.raw", "markup.fenced_code"), palette.string),
            rule(listOf("markup.link", "markup.underline.link"), palette.function)
        ).joinToString(",")
        return """
            {
              "name": "AiCode Editor",
              "type": "${if (dark) "dark" else "light"}",
              "colors": {
                "editor.background": "${palette.background}",
                "editor.foreground": "${palette.foreground}",
                "completionWindowBackgroundCurrent": "$selection",
                "editorSuggestWidget.selectedBackground": "$selection",
                "editorSuggestWidget.highlightForeground": "${palette.keyword}",
                "editor.selectionBackground": "$selection",
                "editor.selectionHighlightBackground": "$selection",
                "editorCursor.foreground": "$cursor",
                "editorLineNumber.foreground": "$lineNumber",
                "editorLineNumber.activeForeground": "$activeLineNumber",
                "editorIndentGuide.background1": "$indentGuide",
                "editorIndentGuide.activeBackground1": "$activeLineNumber",
                "editor.lineHighlightBackground": "$lineHighlight"
              },
              "tokenColors": [$tokenColors]
            }
        """.trimIndent()
    }

    /** 按权重把 [b] 混入 [a]；用于从前景/背景色派生行号、参考线等辅助色。 */
    private fun mix(a: String, b: String, weightB: Float): String {
        val ca = AndroidColor.parseColor(a)
        val cb = AndroidColor.parseColor(b)
        val w = weightB.coerceIn(0f, 1f)
        fun channel(shift: Int): Int =
            ((ca shr shift and 0xFF) * (1 - w) + (cb shr shift and 0xFF) * w).toInt()
        return String.format(Locale.ROOT, "#%02X%02X%02X", channel(16), channel(8), channel(0))
    }

    private fun EditorThemePalette.isDarkPalette(): Boolean {
        val color = AndroidColor.parseColor(background)
        val luminance = (0.2126 * AndroidColor.red(color) +
            0.7152 * AndroidColor.green(color) +
            0.0722 * AndroidColor.blue(color)) / 255.0
        return luminance < 0.5
    }

    private fun EditorThemePalette.themeKey(): String = Integer.toHexString(hashCode())

    /**
     * 给出 TextMate scopeName，仅覆盖 assets/textmate/languages.json 里实际打包的语法。
     * 返回 null 表示不高亮、按纯文本显示。
     *
     * 必须在 [ensureInitialized] 之后调用：扩展名映射与 languages.json 是两份独立清单，
     * 未打包的语法要在这里挡掉——TextMateLanguage.create 对未注册 scope 抛 IllegalArgumentException，
     * 会直接崩在编辑器构造上。
     */
    fun scopeNameFor(path: String): String? {
        val fileName = path.substringAfterLast('/')
        val scope = scopeByExtension(fileName.substringAfterLast('.', "").lowercase()) ?: return null
        return scope.takeIf { GrammarRegistry.getInstance().findGrammar(it) != null }
    }

    private fun scopeByExtension(ext: String): String? = when (ext) {
        "kt", "kts" -> "source.kotlin"
        "java" -> "source.java"
        "py", "pyw", "pyi" -> "source.python"
        "js", "mjs", "cjs", "jsx" -> "source.js"
        "ts", "mts", "cts" -> "source.ts"
        "tsx" -> "source.tsx"
        "json" -> "source.json"
        "jsonc", "json5" -> "source.json.comments"
        "yaml", "yml" -> "source.yaml"
        "sh", "bash", "zsh", "ksh", "bashrc", "zshrc", "profile" -> "source.shell"
        "go" -> "source.go"
        "rs" -> "source.rust"
        "c", "h" -> "source.c"
        "cpp", "cc", "cxx", "hpp", "hh", "hxx" -> "source.cpp"
        "css" -> "source.css"
        "php" -> "source.php"
        "lua" -> "source.lua"
        "xml" -> "text.xml"
        "html", "htm" -> "text.html.basic"
        "md", "markdown" -> "text.html.markdown"
        else -> null
    }

    private const val ASSET_LANGUAGES = "textmate/languages.json"

    /** 跟随应用时编辑器背景向 App 表面色靠拢的比例。 */
    private const val FOLLOW_APP_TINT = 0.9f

    private val FOLLOW_APP_LIGHT_SELECTION = 0xFFADD6FF.toInt()
    private val FOLLOW_APP_LIGHT_MATCHED = 0xFF005FB8.toInt()
    private val FOLLOW_APP_DARK_SELECTION = 0xFF264F78.toInt()
    private val FOLLOW_APP_DARK_MATCHED = 0xFF4FC1FF.toInt()

    private const val TAG = "TextMateSetup"
}
