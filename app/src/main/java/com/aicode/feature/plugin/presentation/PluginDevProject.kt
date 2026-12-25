package com.aicode.feature.plugin.presentation

import com.aicode.core.plugin.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.InstalledPlugin

/** 开发者目录里的一个插件项目；登记后直接读取该目录，保存时自动重载。 */
data class PluginDevProject(
    val dirName: String,
    val pluginId: String,
    val version: String,
    val installedVersion: String?,
    val installedDevelopment: Boolean = false,
    /** 未注册时按开发目录清单生成的展示条目；清单无效时为 null。 */
    val preview: InstalledPlugin? = null,
    val lastModified: Long,
    val error: PluginErrorCode? = null,
    val name: LocalizedText? = null,
    val description: LocalizedText? = null,
    val publisher: String? = null
)
