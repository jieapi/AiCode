package com.aicode.feature.settings.presentation.component

import androidx.compose.runtime.Composable
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.settings.plugin.PluginSettingsController

/** 插件列表 / 详情 / 商店详情 / 开发详情分区渲染所需的只读数据。 */
internal data class SettingsPluginsState(
    val pluginController: PluginSettingsController,
    val selectedPlugin: InstalledPlugin?
)

@Composable
internal fun SettingsPluginsGroupBody(
    current: SettingsSection,
    state: SettingsPluginsState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.Plugins -> pluginController.Section(
                    onOpenDevDetail = {
                        selectedDevProject = it
                        section = SettingsSection.PluginDevDetail
                    },
                    onOpenDetail = {
                        selectedPluginId = it.id
                        section = SettingsSection.PluginDetail
                    },
                    onOpenStoreDetail = {
                        selectedStoreItem = it
                        section = SettingsSection.PluginStoreDetail
                    }
                )
                SettingsSection.PluginDetail -> selectedPlugin?.let { plugin ->
                    pluginController.DetailSection(
                        plugin = plugin,
                        onClosePage = { section = SettingsSection.Plugins }
                    )
                }
                SettingsSection.PluginStoreDetail -> selectedStoreItem?.let { item ->
                    pluginController.StoreDetailSection(item)
                }
                SettingsSection.PluginDevDetail -> selectedDevProject?.let { project ->
                    pluginController.DevDetailSection(project)
                }
                SettingsSection.PluginPage -> {} // 已在外层全屏分支处理
                else -> {}
            }
        }
    }
}
