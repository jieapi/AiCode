package com.aicode.core.plugin

import java.io.File

/** 模型与使用者看到的贡献名：`<插件ID>:<局部ID>`。命名空间由宿主生成，插件无法覆盖内置功能、使用者自建内容或其他插件的同名内容。 */
fun pluginContributionName(pluginId: String, localId: String): String = "$pluginId:$localId"

/** 已校验存在性的插件 HTML 页面；[slot] 非空时表示它由某个槽位入口打开。 */
data class PluginPage(
    val pluginId: String,
    val localId: String,
    val title: LocalizedText,
    val slot: String?,
    val pageFile: String,
    val icon: String,
    val installDir: File,
    val pluginVersion: String = "",
    val installRevision: String? = null
) {
    val key: String get() = pluginContributionName(pluginId, localId)

    /** WebView/页面桥缓存键：安装 revision 变化后强制创建新实例，避免开发重载继续使用旧页面。 */
    val cacheKey: String get() = listOfNotNull(key, pluginVersion, installRevision)
        .filter { it.isNotBlank() }
        .joinToString("@")
}

/** 已解析的槽位入口：页面或运行时动作。 */
data class PluginUiEntry(
    val pluginId: String,
    val localId: String,
    val title: LocalizedText,
    val slot: String,
    val icon: String,
    val page: PluginPage? = null,
    val handler: String? = null,
    val confirm: Boolean = false,
    val whenFilter: PluginUiEntryWhenRef? = null
) {
    val key: String get() = pluginContributionName(pluginId, localId)

    /** 没有过滤条件时始终显示；有过滤条件时按当前编辑器文件的扩展名/文件名匹配。 */
    fun matches(path: String?): Boolean {
        val filter = whenFilter ?: return true
        if (path.isNullOrBlank()) return false
        val fileName = path.substringAfterLast('/')
        val extension = fileName.substringAfterLast('.', "").lowercase()
        return (extension.isNotEmpty() && extension in filter.extensions) || fileName in filter.filenames
    }

    val kind: PluginUiEntryKind
        get() = when {
            slot == PluginUiSlots.BACKUP_DATA -> PluginUiEntryKind.DATA
            page != null -> PluginUiEntryKind.PAGE
            else -> PluginUiEntryKind.ACTION
        }

    /** 仅页面入口有 WebView 缓存键。 */
    val cacheKey: String? get() = page?.cacheKey
}
