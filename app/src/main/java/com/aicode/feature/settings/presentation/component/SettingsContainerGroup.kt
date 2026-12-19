package com.aicode.feature.settings.presentation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.execution.domain.ContainerImageEntry
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.DownloadedImageRecord
import com.aicode.core.net.ProxyConfig
import com.aicode.feature.settings.presentation.ContainerImageDownloadUiState
import com.aicode.feature.settings.presentation.ContainerResetUiState
import com.aicode.feature.settings.presentation.LogViewerUiState
import com.aicode.feature.settings.presentation.SettingsViewModel.ProxyTestUiState
import com.aicode.feature.settings.presentation.SettingsLogViewer
import com.aicode.feature.workspace.domain.model.RemoteConnection

/** 容器与镜像下载 / 代理 / 日志分区渲染所需的只读数据。 */
internal data class SettingsContainerState(
    val viewModel: SettingsViewModel,
    val logViewer: SettingsLogViewer,
    val containerProfiles: List<ContainerProfile>,
    val activeProfileId: String,
    val defaultContainerId: String,
    val containerOsMap: Map<String, String>,
    val pluginExecutionBackends: List<ExecutionBackend>,
    val activeBackendId: String,
    val containerReset: ContainerResetUiState?,
    val remoteConnections: List<RemoteConnection>,
    val imageCatalog: List<ContainerImageEntry>,
    val imageVersions: Map<String, String>,
    val imageDownload: ContainerImageDownloadUiState,
    val downloadedImages: Map<String, DownloadedImageRecord>,
    val sourceUnavailableIds: Set<String>,
    val selectedImageSource: String,
    val languageTag: String?,
    val proxyConfig: ProxyConfig,
    val proxyTestState: ProxyTestUiState,
    val logLevel: LogLevel,
    val logViewerState: LogViewerUiState,
    val onStopAllAndCloseTerminal: () -> Unit
)

@Composable
internal fun SettingsContainerGroupBody(
    current: SettingsSection,
    state: SettingsContainerState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.Container -> {
                    val imageImporting by viewModel.imageImporting.collectAsStateWithLifecycle()
                    ContainerSection(
                    profiles = containerProfiles,
                    activeProfileId = activeProfileId,
                    defaultContainerId = defaultContainerId,
                    osMap = containerOsMap,
                    showAddSheetExternal = showContainerAddSheet,
                    onDismissAddSheet = { showContainerAddSheet = false },
                    importing = imageImporting,
                    onSelect = { viewModel.setActiveContainerProfile(it) },
                    pluginBackends = pluginExecutionBackends,
                    activeBackendId = activeBackendId,
                    onSelectPluginBackend = { viewModel.setActiveExecutionBackend(it) },
                    onSetDefaultContainer = { viewModel.setDefaultContainerId(it) },
                    onSaveCustom = { viewModel.saveCustomContainerProfile(it) },
                    onEditCustom = { viewModel.editCustomContainerProfile(it) },
                    onDeleteProfile = { viewModel.deleteContainerProfile(it) },
                    onResetProfile = { profile ->
                        // 重置与切换容器同等破坏性：rootfs 整体删掉，AI 会话与终端标签必须全部停掉，
                        // 否则它们会继续读写正在被删的目录。
                        onStopAllAndCloseTerminal()
                        viewModel.resetContainer(profile)
                    },
                    resetState = containerReset,
                    onRestoreBuiltin = { viewModel.restoreBuiltinAlpine() },
                    remoteConnections = remoteConnections,
                    onReorder = { fromIndex, toIndex ->
                        viewModel.reorderContainerProfiles(fromIndex, toIndex)
                    }
                )
                }
                SettingsSection.ContainerDownloads -> {
                    val downloadedIdsWithFile by viewModel.downloadedIdsWithFile.collectAsStateWithLifecycle()
                    ContainerImageDownloadSection(
                        catalog = imageCatalog,
                        imageVersions = imageVersions,
                        state = imageDownload,
                        downloadedImages = downloadedImages,
                        downloadedIdsWithFile = downloadedIdsWithFile,
                        sourceUnavailableIds = sourceUnavailableIds,
                        selectedSourceName = viewModel.sourceDisplayName(selectedImageSource, languageTag),
                        selection = selectionFor(SettingsSection.ContainerDownloads),
                        onDownload = { entry -> viewModel.startContainerImageDownload(entry, selectedImageSource) },
                        onCancel = { viewModel.cancelContainerImageDownload() },
                        onImport = { entryId, fileUri -> viewModel.importDownloadedImage(entryId, fileUri) },
                        onDelete = { entryId -> viewModel.deleteDownloadedImage(entryId) },
                        onBatchDelete = { ids -> viewModel.deleteDownloadedImages(ids) }
                    )
                }
                SettingsSection.Proxy -> ProxySection(
                    config = proxyConfig,
                    testState = proxyTestState,
                    onTestProxy = viewModel::testProxy,
                    onSetEnabled = viewModel::setProxyEnabled,
                    onSetType = viewModel::setProxyType,
                    onSetHost = viewModel::setProxyHost,
                    onSetPort = viewModel::setProxyPort,
                    onSetUsername = viewModel::setProxyUsername,
                    onSetPassword = viewModel::setProxyPassword,
                    onSetNoProxy = viewModel::setProxyNoProxy
                )
                SettingsSection.Log -> LogSection(
                    current = logLevel,
                    onOpenLevelSheet = { showLogLevelSheet = true },
                    state = logViewerState,
                    onSelectSource = { logViewer.selectLogSource(it) },
                    onSelectFile = { logViewer.selectLogFile(it) },
                    onDeleteFile = { logViewer.deleteLogFile(it) },
                    onSelectLevelFilter = { logViewer.setLogLevelFilter(it) },
                    onSelectTagFilter = { logViewer.setLogTagFilter(it) },
                    onClearMcpFilter = { logViewer.refreshLogs(filterServerName = null) },
                    onLoadEarlier = { logViewer.loadEarlierLogs() },
                    onLoadAiDetail = { logViewer.loadAiBlockDetail(it) },
                    onRefresh = { logViewer.refreshLogs(silent = true) }
                )
                else -> {}
            }
        }
    }
}
