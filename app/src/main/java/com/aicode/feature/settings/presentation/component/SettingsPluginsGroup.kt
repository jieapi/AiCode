package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.luminance
import com.aicode.feature.plugin.domain.PluginPage
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.presentation.PluginDetailSection
import com.aicode.feature.plugin.presentation.PluginDevDetailSection
import com.aicode.feature.plugin.presentation.PluginDevProject
import com.aicode.feature.plugin.presentation.PluginStoreDetailSection
import com.aicode.feature.plugin.presentation.PluginsSection
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.editor.data.lsp.LanguageServerInstallState
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.presentation.PluginImportState
import com.aicode.feature.plugin.runtime.PluginDependencyUiState

/** 插件列表 / 详情 / 商店详情 / 开发详情分区渲染所需的只读数据。 */
internal data class SettingsPluginsState(
    val pluginsViewModel: PluginsViewModel,
    val plugins: List<InstalledPlugin>,
    val pluginsLoaded: Boolean,
    val pluginDevMode: Boolean,
    val pluginDevProjects: List<PluginDevProject>,
    val pluginDevRefreshing: Boolean,
    val pluginsRefreshing: Boolean,
    val pluginDependencyStates: Map<String, PluginDependencyUiState>,
    val pluginLanguageServerInstallStates: Map<String, LanguageServerInstallState>,
    val shizukuGrantedPluginIds: Set<String>,
    val shizukuState: ShizukuState,
    val overlayGrantedPluginIds: Set<String>,
    val backupGrantedPluginIds: Set<String>,
    val chatDisplayGrants: Map<String, PluginChatDisplayGrant>,
    val pluginImportState: PluginImportState,
    val pluginLanguageTag: String,
    val selectedPlugin: InstalledPlugin?,
    val currentDevProject: PluginDevProject?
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
                SettingsSection.Plugins -> PluginsSection(
                    plugins = plugins,
                    loaded = pluginsLoaded,
                    devMode = pluginDevMode,
                    devProjects = pluginDevProjects,
                    devRootPath = pluginsViewModel.devRootPath,
                    refreshing = pluginsRefreshing,
                    devRefreshing = pluginDevRefreshing,
                    onRefresh = {
                        pluginsViewModel.refresh()
                        pluginsViewModel.refreshRuntimeStatus()
                    },
                    onRefreshRuntimeStatus = pluginsViewModel::refreshRuntimeStatus,
                    onRefreshDevProjects = pluginsViewModel::refreshDevProjects,
                    onOpenDevDetail = {
                        selectedDevProject = it
                        section = SettingsSection.PluginDevDetail
                    },
                    onSetDevEnabled = { project, enabled ->
                        val installed = plugins.firstOrNull { it.id == project.pluginId }
                        when {
                            installed != null -> if (installed.status == PluginStatus.OK) {
                                pluginsViewModel.setEnabled(installed.id, enabled)
                            }
                            enabled && project.error == null -> pluginsViewModel.installDevProject(project)
                        }
                    },
                    onOpenDetail = {
                        selectedPluginId = it.id
                        section = SettingsSection.PluginDetail
                    },
                    onToggleEnabled = { plugin, enabled -> pluginsViewModel.setEnabled(plugin.id, enabled) },
                    onShowStorePreview = pluginsViewModel::showPreview,
                    onOpenStoreDetail = {
                        selectedStoreItem = it
                        section = SettingsSection.PluginStoreDetail
                    }
                )
                SettingsSection.PluginDetail -> selectedPlugin?.let { plugin ->
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    PluginDetailSection(
                        plugin = plugin,
                        onToggleEnabled = { pluginsViewModel.setEnabled(plugin.id, it) },
                        bridgeFactory = { page, post, onClosePage ->
                            pluginsViewModel.createWebBridge(
                                page = page,
                                pluginVersion = page.pluginVersion,
                                languageTag = pluginLanguageTag,
                                theme = { if (isDark) "dark" else "light" },
                                onClosePage = onClosePage,
                                post = post
                            )
                        },
                        onClosePage = {
                            section = SettingsSection.Plugins
                        },
                        dependencyState = pluginDependencyStates[plugin.id],
                        onPrepareDependencies = { pluginsViewModel.prepareDependencies(plugin.id) },
                        languageServerInstallStates = pluginLanguageServerInstallStates,
                        onInstallLanguageServer = { localId ->
                            pluginsViewModel.installLanguageServer(plugin.id, localId)
                        },
                        shizukuGranted = plugin.id in shizukuGrantedPluginIds,
                        shizukuState = shizukuState,
                        onSetShizukuGranted = { pluginsViewModel.setShizukuGranted(plugin, it) },
                        overlayGranted = plugin.id in overlayGrantedPluginIds,
                        onSetOverlayGranted = { pluginsViewModel.setOverlayGranted(plugin, it) },
                        backupGranted = plugin.id in backupGrantedPluginIds,
                        onSetBackupGranted = { pluginsViewModel.setBackupGranted(plugin, it) },
                        chatDisplayGrants = chatDisplayGrants,
                        onSetChatDisplayGranted = { pluginsViewModel.setChatDisplayGranted(plugin, it) }
                    )
                }
                SettingsSection.PluginStoreDetail -> selectedStoreItem?.let { item ->
                    PluginStoreDetailSection(
                        item = item,
                        installState = pluginImportState,
                        onShowPreview = pluginsViewModel::showPreview
                    )
                }
                SettingsSection.PluginDevDetail -> currentDevProject?.let { project ->
                    PluginDevDetailSection(
                        project = project,
                        plugins = plugins,
                        devRootPath = pluginsViewModel.devRootPath,
                        onInstall = { pluginsViewModel.installDevProject(project) }
                    )
                }
                SettingsSection.PluginPage -> {} // 已在外层全屏分支处理
                else -> {}
            }
        }
    }
}
