package com.aicode.feature.terminal.domain.model

import com.aicode.feature.terminal.domain.font.TerminalFontManager

/** 终端配置模型。 */
data class TerminalSettings(
    val themeId: String = TerminalThemePreset.FOLLOW_APP.id,
    val fontSizeSp: Int = 12,
    val cursorStyle: Int = 0, // 0=Block, 1=Underline, 2=Bar
    /** 字体标识：空=系统等宽，TerminalFontManager.BUILTIN_PATH=内置 JetBrains Mono NL，其余为导入字体的绝对路径。 */
    val fontPath: String = TerminalFontManager.BUILTIN_PATH,
    /** 是否在终端标签栏显示插件创建的命令标签；默认隐藏。 */
    val showPluginTabs: Boolean = false,
    val packThemeName: String? = null,
    val packTheme: TerminalThemePreset? = null
) {
    val theme: TerminalThemePreset
        get() = packTheme ?: TerminalThemePreset.findById(themeId)
}
