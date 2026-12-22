package com.aicode.core.ui

import androidx.compose.ui.graphics.vector.ImageVector
import compose.icons.FeatherIcons
import compose.icons.feathericons.Package

/** 插件页面 icon 名的语义别名，优先于 Feather 原名；未列出的名称直接查 [featherIcon]。 */
private val PAGE_ICON_ALIASES = mapOf(
    "memory" to "book",
    "brain" to "book",
    "text" to "file-text",
    "settings" to "sliders",
    "code" to "terminal",
    "browser" to "globe",
    "user" to "users",
    "bolt" to "zap",
    "photo" to "image",
    "box" to "package",
    "chart" to "bar-chart-2",
    "stats" to "bar-chart-2",
    "time" to "clock",
    "db" to "database",
    "storage" to "database"
)

/**
 * 插件页面 icon 名到宿主矢量图的映射。设置页、侧栏与顶栏菜单共用同一份，
 * 未知名称回退到包图标，保证同一个入口在不同位置外观一致。
 */
internal fun pluginPageIcon(icon: String): ImageVector {
    val name = featherIconName(icon)
    return PAGE_ICON_ALIASES[name]?.let(::featherIcon) ?: featherIcon(name) ?: FeatherIcons.Package
}
