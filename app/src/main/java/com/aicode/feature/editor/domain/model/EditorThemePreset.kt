package com.aicode.feature.editor.domain.model

import androidx.annotation.StringRes
import com.aicode.R
import com.aicode.core.theme.ThemePackEditor
import com.aicode.core.theme.ThemePackEditorColors
import java.util.Locale

/** TextMate 主题的语义色板；颜色统一用不透明的 `#RRGGBB`。 */
data class EditorThemePalette(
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
)

/**
 * 编辑器内置配色预设。
 *
 * [palette] 为 null 表示跟随应用明暗：深色用 Dark+、浅色用 Light+，背景还会向 App 表面色靠拢。
 * 显式预设按原色显示，避免主题背景被 App 配色冲淡。
 */
data class EditorThemePreset(
    val id: String,
    @param:StringRes val nameRes: Int,
    val dark: Boolean,
    val palette: EditorThemePalette? = null
) {
    companion object {
        val FOLLOW_APP = EditorThemePreset(
            id = "follow_app",
            nameRes = R.string.editor_theme_follow_app,
            dark = false
        )

        val ONE_DARK = EditorThemePreset(
            id = "one_dark",
            nameRes = R.string.editor_theme_one_dark,
            dark = true,
            palette = EditorThemePalette(
                background = "#282C34",
                foreground = "#ABB2BF",
                comment = "#5C6370",
                string = "#98C379",
                keyword = "#C678DD",
                number = "#D19A66",
                function = "#61AFEF",
                type = "#E5C07B",
                variable = "#E06C75",
                constant = "#D19A66",
                operator = "#56B6C2",
                selection = "#3E4451"
            )
        )

        val DRACULA = EditorThemePreset(
            id = "dracula",
            nameRes = R.string.editor_theme_dracula,
            dark = true,
            palette = EditorThemePalette(
                background = "#282A36",
                foreground = "#F8F8F2",
                comment = "#6272A4",
                string = "#F1FA8C",
                keyword = "#FF79C6",
                number = "#BD93F9",
                function = "#50FA7B",
                type = "#8BE9FD",
                variable = "#F8F8F2",
                constant = "#BD93F9",
                operator = "#FF79C6",
                selection = "#44475A"
            )
        )

        val MONOKAI = EditorThemePreset(
            id = "monokai",
            nameRes = R.string.editor_theme_monokai,
            dark = true,
            palette = EditorThemePalette(
                background = "#272822",
                foreground = "#F8F8F2",
                comment = "#75715E",
                string = "#E6DB74",
                keyword = "#F92672",
                number = "#AE81FF",
                function = "#A6E22E",
                type = "#66D9EF",
                variable = "#F8F8F2",
                constant = "#AE81FF",
                operator = "#F92672",
                selection = "#49483E"
            )
        )

        val GITHUB_DARK = EditorThemePreset(
            id = "github_dark",
            nameRes = R.string.editor_theme_github_dark,
            dark = true,
            palette = EditorThemePalette(
                background = "#0D1117",
                foreground = "#E6EDF3",
                comment = "#8B949E",
                string = "#A5D6FF",
                keyword = "#FF7B72",
                number = "#79C0FF",
                function = "#D2A8FF",
                type = "#FFA657",
                variable = "#E6EDF3",
                constant = "#79C0FF",
                operator = "#FF7B72",
                selection = "#264F78"
            )
        )

        val GITHUB_LIGHT = EditorThemePreset(
            id = "github_light",
            nameRes = R.string.editor_theme_github_light,
            dark = false,
            palette = EditorThemePalette(
                background = "#FFFFFF",
                foreground = "#1F2328",
                comment = "#6E7781",
                string = "#0A3069",
                keyword = "#CF222E",
                number = "#0550AE",
                function = "#8250DF",
                type = "#953800",
                variable = "#1F2328",
                constant = "#0550AE",
                operator = "#CF222E",
                selection = "#B6D7FF"
            )
        )

        val ALL_PRESETS = listOf(FOLLOW_APP, ONE_DARK, DRACULA, MONOKAI, GITHUB_DARK, GITHUB_LIGHT)

        fun findById(id: String?): EditorThemePreset =
            ALL_PRESETS.firstOrNull { it.id == id } ?: FOLLOW_APP
    }
}

/** 当前深色模式下主题包提供的色板；主题包只提供一种模式时，另一种模式回落到内置预设。 */
fun ThemePackEditor.paletteFor(dark: Boolean): EditorThemePalette? =
    (if (dark) this.dark else light)?.toPalette()

private fun ThemePackEditorColors.toPalette(): EditorThemePalette = EditorThemePalette(
    background = background.uppercase(Locale.ROOT),
    foreground = foreground.uppercase(Locale.ROOT),
    comment = comment.uppercase(Locale.ROOT),
    string = string.uppercase(Locale.ROOT),
    keyword = keyword.uppercase(Locale.ROOT),
    number = number.uppercase(Locale.ROOT),
    function = function.uppercase(Locale.ROOT),
    type = type.uppercase(Locale.ROOT),
    variable = variable.uppercase(Locale.ROOT),
    constant = constant.uppercase(Locale.ROOT),
    operator = operator.uppercase(Locale.ROOT),
    selection = selection?.uppercase(Locale.ROOT)
)