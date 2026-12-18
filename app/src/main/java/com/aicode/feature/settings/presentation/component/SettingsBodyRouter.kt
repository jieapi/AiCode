package com.aicode.feature.settings.presentation.component

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.theme.semanticColors
import com.aicode.R
import com.aicode.feature.agent.domain.mcp.McpServerEntry
import com.aicode.feature.agent.domain.prompt.PromptFragmentSource
import com.aicode.feature.backup.presentation.BackupScreen
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.SkillUiEntry
import com.aicode.feature.settings.presentation.SubAgentUiEntry
import com.aicode.feature.plugin.domain.PluginUiEntry
import com.aicode.feature.plugin.presentation.PluginDevProject
import com.aicode.feature.plugin.presentation.PluginPageHost
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.onboarding.domain.OnboardingStep
import androidx.activity.result.ActivityResultLauncher
import androidx.compose.runtime.saveable.SaveableStateHolder
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.runtime.PluginRuntimeStatus
import com.aicode.feature.settings.data.repository.DownloadedImageRecord
import com.aicode.feature.settings.presentation.LogViewerUiState
import com.aicode.feature.settings.presentation.SessionManagementViewModel
import com.aicode.feature.settings.presentation.SettingsLogViewer
import com.aicode.feature.settings.presentation.SkillSaveState
import com.aicode.feature.settings.presentation.SubAgentSaveState
import com.aicode.feature.settings.presentation.SponsorViewModel
import com.aicode.feature.settings.presentation.StorageViewModel
import com.aicode.feature.workspace.domain.model.Workspace
import androidx.compose.runtime.getValue
import com.aicode.core.ui.settingsPageBackground

/** 路由层渲染早退分支（编辑器 / 插件页 / 备份等）所需的只读数据。 */
internal data class SettingsRouterState(
    val viewModel: SettingsViewModel,
    val pluginsViewModel: PluginsViewModel,
    val logViewer: SettingsLogViewer,
    val pluginZipLauncher: ActivityResultLauncher<Array<String>>,
    val onNavigateBack: () -> Unit,
    val pluginLanguageTag: String,
    val onboardingStep: OnboardingStep?,
    val onOnboardingModelAdded: (() -> Unit)?,
    val onOnboardingDismissFetchDialog: (() -> Unit)?,
    val providers: List<AIProviderConfig>,
    val modelMetadata: Map<String, ModelMetadata>,
    val backupDataEntries: List<PluginUiEntry>,
    val backupGrantedPluginIds: Set<String>,
    val mcpEntries: List<McpServerEntry>,
    val mcpReloading: Boolean,
    val downloadedImages: Map<String, DownloadedImageRecord>,
    val skills: List<SkillUiEntry>,
    val subAgents: List<SubAgentUiEntry>,
    val skillSaveState: SkillSaveState,
    val subAgentSaveState: SubAgentSaveState,
    val pluginRuntimeStatus: PluginRuntimeStatus?,
    val logViewerState: LogViewerUiState,
    val plugins: List<InstalledPlugin>,
    val pluginDevProjects: List<PluginDevProject>,
    val onStopAllAndCloseTerminal: () -> Unit,
    val onOpenSessionInWorkspace: (Workspace, String) -> Unit,
    val onFollowMovedSession: (Workspace, String) -> Unit,
    val onSessionsMutated: () -> Unit
)

/** 各分区正文 Composable 的参数快照。 */
internal data class SettingsBodyState(
    val appearance: SettingsAppearanceState,
    val general: SettingsGeneralState,
    val system: SettingsSystemState,
    val providers: SettingsProvidersState,
    val agents: SettingsAgentsState,
    val plugins: SettingsPluginsState,
    val container: SettingsContainerState
)

@Composable
internal fun SettingsSectionContent(
    current: SettingsSection,
    expanded: Boolean,
    parentSection: SettingsSection?,
    sectionStateHolder: SaveableStateHolder,
    ui: SettingsUiState,
    state: SettingsRouterState,
    groups: SettingsBodyState
) {
    with(state) {
        with(ui) {
            when {
                // 这两页自带顶栏，不能嵌进下面的 Scaffold（会双层顶栏）：窄窗占整屏，大屏占右栏。
                current == SettingsSection.ProviderEditor -> ProviderEditorScreen(
                    viewModel = viewModel,
                    initialProvider = editingProvider,
                    presetPrefill = providerPresetPrefill,
                    initialTab = if (
                        onboardingStep == OnboardingStep.PROVIDER_FETCH_MODELS ||
                        onboardingStep == OnboardingStep.SIMULATE_FETCH_DIALOG
                    ) 1 else 0,
                    onboardingStep = onboardingStep,
                    onOnboardingModelAdded = onOnboardingModelAdded,
                    onOnboardingDismissFetchDialog = onOnboardingDismissFetchDialog,
                    onNavigateBack = {
                        section = SettingsSection.Providers
                        providerPresetPrefill = null
                    },
                    onSave = { provider ->
                        viewModel.saveProvider(provider)
                    }
                )

                current == SettingsSection.SkillEditor -> SkillEditorScreen(
                    initial = editingSkill,
                    saveState = skillSaveState,
                    defaultScope = skillImportScope,
                    onSave = { form, scope -> viewModel.saveSkill(form, scope, editingSkill?.name) },
                    onSaved = { savedName ->
                        viewModel.clearSkillSaveState()
                        // 从详情页进来的改完回详情页，但得等新快照到位再展示
                        if (skillEditorReturn == SettingsSection.SkillDetail) {
                            pendingSkillName = savedName
                        }
                        section = skillEditorReturn
                    },
                    onNavigateBack = {
                        viewModel.clearSkillSaveState()
                        section = skillEditorReturn
                    }
                )

                current == SettingsSection.SubAgentEditor -> SubAgentEditorScreen(
                    initial = editingSubAgent,
                    providers = providers,
                    modelMetadata = modelMetadata,
                    availableTools = remember { viewModel.availableToolNames() },
                    saveState = subAgentSaveState,
                    onLoadMetadata = { viewModel.loadAllModelMetadata() },
                    onSave = { form, scope -> viewModel.saveSubAgent(form, scope, editingSubAgent?.name) },
                    onSaved = { savedName ->
                        viewModel.clearSubAgentSaveState()
                        // 从详情页进来的改完回详情页，但得等新快照到位再展示
                        if (subAgentEditorReturn == SettingsSection.SubAgentDetail) {
                            pendingSubAgentName = savedName
                        }
                        section = subAgentEditorReturn
                    },
                    onNavigateBack = {
                        viewModel.clearSubAgentSaveState()
                        section = subAgentEditorReturn
                    }
                )

                current == SettingsSection.PromptEditor -> {
                    val promptsViewModel: com.aicode.feature.settings.presentation.PromptsViewModel =
                        androidx.hilt.navigation.compose.hiltViewModel()
                    val promptsState by promptsViewModel.state.collectAsStateWithLifecycle()
                    val number = promptEditTarget?.number
                    val fragment = number?.let { value -> promptsState.fragments.firstOrNull { it.number == value } }
                    PromptEditorScreen(
                        isNew = number == null,
                        initialNumber = number ?: 0,
                        initialTitle = fragment?.title.orEmpty(),
                        initialDescription = fragment?.description.orEmpty(),
                        initialContent = fragment?.body.orEmpty(),
                        initialScope = fragment?.source ?: PromptFragmentSource.GLOBAL,
                        hasWorkspace = promptsState.hasWorkspace,
                        onSave = { savedNumber, title, scope, content ->
                            promptsViewModel.saveFragment(savedNumber, title, scope, content, previousNumber = number)
                            section = promptEditorReturn
                        },
                        onNavigateBack = { section = promptEditorReturn }
                    )
                }

                current == SettingsSection.PluginPage -> {
                    val page = activePluginPage
                    if (page == null) {
                        // 移动端退出插件页时 old 分支还在退场动画里，此时 activePluginPage 已清空；
                        // 不渲染大屏「从左侧选择」占位，避免返回瞬间闪一下空态。
                        if (expanded) SettingsDetailPlaceholder()
                    } else {
                        PluginPageHost(
                            page = page,
                            languageTag = pluginLanguageTag,
                            pluginsViewModel = pluginsViewModel,
                            onClose = {
                                activePluginPage = null
                                section = SettingsSection.Menu
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                current == SettingsSection.RemoteServers ->
                    com.aicode.feature.workspace.presentation.remote.RemoteServerScreen(
                        onNavigateBack = { section = SettingsSection.Menu }
                    )

                current == SettingsSection.Backup ->
                    BackupScreen(
                        viewModel = androidx.hilt.navigation.compose.hiltViewModel(),
                        pluginDataEntries = backupDataEntries,
                        backupGrantedPluginIds = backupGrantedPluginIds,
                        languageTag = pluginLanguageTag,
                        onNavigateBack = { section = SettingsSection.Menu }
                    )
                else -> {
                    // 用分区名接住本页内部的滚动位置等 rememberSaveable 状态，返回时原样恢复（详见 sectionStateHolder）。
                    // 详情页要带上条目身份：换成另一个技能 / 子代理 / 提示词进来，不能继承上一条的滚动位置。
                    val stateKey: String = when (current) {
                        SettingsSection.SkillDetail -> "SkillDetail:${selectedSkill?.name.orEmpty()}"
                        SettingsSection.SubAgentDetail -> "SubAgentDetail:${selectedSubAgent?.name.orEmpty()}"
                        SettingsSection.PluginDetail -> "PluginDetail:${selectedPluginId.orEmpty()}"
                        SettingsSection.PluginStoreDetail ->
                            "PluginStoreDetail:${selectedStoreItem?.source?.id.orEmpty()}:${selectedStoreItem?.plugin?.id.orEmpty()}"
                        SettingsSection.PluginDevDetail -> "PluginDevDetail:${selectedDevProject?.dirName.orEmpty()}"
                        SettingsSection.PluginPage -> "PluginPage:${activePluginPage?.key.orEmpty()}"
                        SettingsSection.PromptDetail -> "PromptDetail:${selectedPrompt?.number ?: 0}"
                        SettingsSection.SessionDetail -> "SessionDetail"
                        else -> current.name
                    }
                    sectionStateHolder.SaveableStateProvider(stateKey) {
                        // 存储页的顶栏刷新按钮与页面内容要共用同一个 ViewModel，故在此分支创建；
                        // 它的构造即触发一次全盘统计，不能提到 SettingsScreen 顶层（那样每次进设置页都会扫盘）。
                        val storageViewModel: com.aicode.feature.settings.presentation.StorageViewModel? =
                            if (current == SettingsSection.Storage) androidx.hilt.navigation.compose.hiltViewModel() else null
                        val sponsorViewModel: com.aicode.feature.settings.presentation.SponsorViewModel? =
                            if (current == SettingsSection.Sponsor) androidx.hilt.navigation.compose.hiltViewModel() else null
                        val sponsorState = sponsorViewModel?.uiState?.collectAsStateWithLifecycle()?.value
                        val sessionManagementViewModel: com.aicode.feature.settings.presentation.SessionManagementViewModel? =
                            if (current == SettingsSection.SessionManagement || current == SettingsSection.SessionDetail) {
                                androidx.hilt.navigation.compose.hiltViewModel()
                            } else null
                        val sessionDetailState = sessionManagementViewModel?.detailState?.collectAsStateWithLifecycle()?.value
                        val sessionBuckets = sessionManagementViewModel?.allBuckets?.collectAsStateWithLifecycle()?.value.orEmpty()
                        Scaffold(
                            containerColor = settingsPageBackground(),
                            topBar = {
                                SettingsTopBar(
                                    state = SettingsTopBarState(
                                        current = current,
                                        expanded = expanded,
                                        parentSection = parentSection,
                                        selectedPlugin = plugins.firstOrNull { it.id == selectedPluginId },
                                        currentDevProject = pluginDevProjects.firstOrNull {
                                            it.dirName == selectedDevProject?.dirName
                                        } ?: selectedDevProject,
                                        sessionDetailState = sessionDetailState,
                                        providers = providers,
                                        mcpEntries = mcpEntries,
                                        mcpReloading = mcpReloading,
                                        downloadedImages = downloadedImages,
                                        skills = skills,
                                        subAgents = subAgents,
                                        pluginRuntimeStatus = pluginRuntimeStatus,
                                        logViewerState = logViewerState,
                                        sponsorState = sponsorState,
                                        sessionBuckets = sessionBuckets,
                                        pluginLanguageTag = pluginLanguageTag,
                                        storageViewModel = storageViewModel,
                                        sponsorViewModel = sponsorViewModel,
                                        viewModel = viewModel,
                                        pluginsViewModel = pluginsViewModel,
                                        logViewer = logViewer,
                                        pluginZipLauncher = pluginZipLauncher,
                                        onNavigateBack = onNavigateBack
                                    ),
                                    ui = ui
                                )
                            }
                        ) { padding ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(padding)
                            ) {
                                when (current) {
                                    SettingsSection.Menu,
                                    SettingsSection.Appearance,
                                    SettingsSection.ThemePacks ->
                                        SettingsAppearanceGroupBody(current, groups.appearance, ui)
                                    SettingsSection.General,
                                    SettingsSection.BackgroundRun,
                                    SettingsSection.TokenStats,
                                    SettingsSection.About ->
                                        SettingsGeneralGroupBody(current, groups.general, ui)
                                    SettingsSection.Permissions,
                                    SettingsSection.AppPermissions ->
                                        SettingsSystemGroupBody(current, groups.system, ui)
                                    SettingsSection.Providers,
                                    SettingsSection.DefaultModels ->
                                        SettingsProvidersGroupBody(current, groups.providers, ui)
                                    SettingsSection.Mcp,
                                    SettingsSection.Skills,
                                    SettingsSection.Prompts,
                                    SettingsSection.PromptDetail,
                                    SettingsSection.PromptEditor,
                                    SettingsSection.SkillDetail,
                                    SettingsSection.SubAgents,
                                    SettingsSection.SubAgentDetail ->
                                        SettingsAgentsGroupBody(current, groups.agents, ui)
                                    SettingsSection.Plugins,
                                    SettingsSection.PluginDetail,
                                    SettingsSection.PluginStoreDetail,
                                    SettingsSection.PluginDevDetail,
                                    SettingsSection.PluginPage ->
                                        SettingsPluginsGroupBody(current, groups.plugins, ui)
                                    SettingsSection.Container,
                                    SettingsSection.ContainerDownloads,
                                    SettingsSection.Proxy,
                                    SettingsSection.Log ->
                                        SettingsContainerGroupBody(current, groups.container, ui)
                                    SettingsSection.Storage ->
                                        storageViewModel?.let { StorageSectionHost(viewModel = it) }
                                    SettingsSection.SessionManagement ->
                                        sessionManagementViewModel?.let { vm ->
                                            SessionManagementSectionHost(
                                                viewModel = vm,
                                                selection = selectionFor(SettingsSection.SessionManagement),
                                                onOpenDetail = { section = SettingsSection.SessionDetail },
                                                onOpenInChat = onOpenSessionInWorkspace,
                                                onFollowMovedSession = onFollowMovedSession,
                                                onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
                                                onSessionsMutated = onSessionsMutated
                                            )
                                        }
                                    SettingsSection.SessionDetail ->
                                        sessionManagementViewModel?.let { vm ->
                                            SessionDetailSectionHost(
                                                viewModel = vm,
                                                onOpenInChat = onOpenSessionInWorkspace,
                                                onFollowMovedSession = onFollowMovedSession,
                                                onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
                                                onSessionsMutated = onSessionsMutated,
                                                onDeletedNavigateBack = { section = SettingsSection.SessionManagement }
                                            )
                                        }
                                    SettingsSection.Sponsor ->
                                        sponsorViewModel?.let { SponsorSectionHost(viewModel = it) }
                                    SettingsSection.ProviderEditor,
                                    SettingsSection.SkillEditor,
                                    SettingsSection.SubAgentEditor,
                                    SettingsSection.RemoteServers,
                                    SettingsSection.Backup -> {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 大屏右栏未选中分区时的占位提示。 */
@Composable
internal fun SettingsDetailPlaceholder() {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(R.string.settings_select_section_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.semanticColors.subtleText
        )
    }
}
