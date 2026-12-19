package com.aicode.feature.plugin.presentation

import com.aicode.core.plugin.LocalizedText
import com.aicode.feature.plugin.domain.PluginErrorCode

/** 开发者目录里的一个插件项目；安装/重载按目录重新打包。 */
data class PluginDevProject(
    val dirName: String,
    val pluginId: String,
    val version: String,
    val installedVersion: String?,
    val installedDevelopment: Boolean = false,
    val lastModified: Long,
    val error: PluginErrorCode? = null,
    val name: LocalizedText? = null,
    val description: LocalizedText? = null,
    val publisher: String? = null
)
