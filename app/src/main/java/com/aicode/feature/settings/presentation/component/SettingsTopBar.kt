package com.aicode.feature.settings.presentation.component

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.ui.SelectionToggleAction
import com.aicode.R
import com.aicode.feature.agent.domain.mcp.McpServerEntry
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.SkillUiEntry
import com.aicode.feature.agent.domain.skill.SkillScope
import com.aicode.feature.agent.domain.subagent.AgentDefinitionScope
import com.aicode.feature.settings.presentation.SubAgentUiEntry
import com.aicode.feature.settings.plugin.PluginDevProjectRef
import com.aicode.feature.settings.plugin.PluginSettingsController
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Download
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Info
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Package
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.Plus
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.RotateCcw
import compose.icons.feathericons.Settings
import compose.icons.feathericons.Share2
import compose.icons.feathericons.Trash2
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import androidx.activity.result.ActivityResultLauncher
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.execution.domain.DownloadedImageRecord
import com.aicode.feature.settings.presentation.LogViewerUiState
import com.aicode.feature.settings.presentation.LogSourceFilter
import com.aicode.feature.settings.presentation.SettingsLogViewer
import com.aicode.feature.settings.presentation.SponsorUiState
import com.aicode.feature.settings.presentation.SponsorViewModel
import com.aicode.feature.settings.presentation.StorageViewModel
import androidx.compose.runtime.getValue
import com.aicode.core.ui.settingsPageBackground

/** 插件包选择器接受的类型：部分文件管理器会把 .zip 报成 octet-stream。 */
private val PluginPackageMimeTypes = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")

/** 顶栏渲染所需的只读数据。 */
internal data class SettingsTopBarState(
    val current: SettingsSection,
    val expanded: Boolean,
    val parentSection: SettingsSection?,
    val selectedPlugin: InstalledPlugin?,
    val currentDevProject: PluginDevProjectRef?,
    val sessionDetailTitle: String?,
    val providers: List<AIProviderConfig>,
    val mcpEntries: List<McpServerEntry>,
    val mcpReloading: Boolean,
    val downloadedImages: Map<String, DownloadedImageRecord>,
    val skills: List<SkillUiEntry>,
    val subAgents: List<SubAgentUiEntry>,
    val logViewerState: LogViewerUiState,
    val sponsorState: SponsorUiState?,
    val sessionSelectAllEnabled: Boolean,
    val pluginLanguageTag: String,
    val storageViewModel: StorageViewModel?,
    val sponsorViewModel: SponsorViewModel?,
    val viewModel: SettingsViewModel,
    val pluginController: PluginSettingsController,
    val logViewer: SettingsLogViewer,
    val pluginZipLauncher: ActivityResultLauncher<Array<String>>,
    val onNavigateBack: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsTopBar(state: SettingsTopBarState, ui: SettingsUiState) {
    val context = LocalContext.current
    with(state) {
        with(ui) {
            TopAppBar(
                title = {
                    Text(
                        text = if (current == SettingsSection.SkillDetail) {
                            selectedSkill?.name ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.SubAgentDetail) {
                            selectedSubAgent?.name ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.PluginDetail) {
                            selectedPlugin?.let { pluginController.displayName(it, pluginLanguageTag) }
                                ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.PluginStoreDetail) {
                            selectedStoreItem?.name?.resolve(pluginLanguageTag)
                                ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.PluginDevDetail) {
                            currentDevProject?.let { it.name?.resolve(pluginLanguageTag) ?: it.dirName }
                                ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.PluginPage) {
                            activePluginPage?.title?.resolve(pluginLanguageTag) ?: stringResource(current.titleRes)
                        } else if (current == SettingsSection.SessionDetail) {
                            sessionDetailTitle ?: stringResource(current.titleRes)
                        } else if (expanded && current == SettingsSection.Menu) {
                            // 大屏左栏顶部已经写着「设置」，右栏空态不再重复
                            ""
                        } else {
                            stringResource(current.titleRes)
                        }
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    // 大屏一级分区页不给返回箭头：左栏菜单随时可切，退出设置的入口在左栏顶部。
                    if (!expanded || parentSection != null) {
                        IconButton(
                            enabled = !appearanceBusy,
                            onClick = {
                                val parent = parentSection
                                if (parent != null) section = parent else onNavigateBack()
                            }
                        ) {
                            Icon(FeatherIcons.ArrowLeft, contentDescription = stringResource(R.string.common_back))
                        }
                    }
                },
                actions = {
                    when (current) {
                        SettingsSection.ThemePacks -> {
                            IconButton(onClick = { showResetAppearance = true }, enabled = !appearanceBusy) {
                                Icon(
                                    FeatherIcons.RotateCcw,
                                    contentDescription = stringResource(R.string.appearance_pack_reset_title),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Providers -> {
                            if (providers.isNotEmpty()) {
                                SelectionToggleAction(selectionFor(SettingsSection.Providers))
                            }
                            IconButton(
                                onClick = {
                                    providerPresetPrefill = null
                                    showAddProviderSheet = true
                                },
                                modifier = Modifier.onboardingTarget(OnboardingStep.PROVIDER_ADD)
                            ) {
                                Icon(FeatherIcons.Plus, contentDescription = stringResource(R.string.settings_add_provider))
                            }
                        }
                        SettingsSection.Mcp -> {
                            if (mcpEntries.isNotEmpty()) {
                                SelectionToggleAction(selectionFor(SettingsSection.Mcp))
                            }
                            IconButton(onClick = { viewModel.reloadMcp() }) {
                                if (mcpReloading) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        FeatherIcons.RefreshCw,
                                        contentDescription = stringResource(R.string.settings_reconnect),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            IconButton(onClick = { showMcpAddSheet = true }) {
                                Icon(
                                    FeatherIcons.Plus,
                                    contentDescription = stringResource(R.string.settings_add_mcp_server),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Container -> {
                            IconButton(onClick = { showContainerAnnouncement = true }) {
                                Icon(
                                    FeatherIcons.Info,
                                    contentDescription = stringResource(R.string.container_announcement_title),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(onClick = { section = SettingsSection.ContainerDownloads }) {
                                Icon(
                                    FeatherIcons.Download,
                                    contentDescription = stringResource(R.string.container_download_image),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(onClick = { showContainerAddSheet = true }) {
                                Icon(FeatherIcons.Plus, contentDescription = stringResource(R.string.container_add_image))
                            }
                        }
                        SettingsSection.ContainerDownloads -> {
                            if (downloadedImages.isNotEmpty()) {
                                SelectionToggleAction(selectionFor(SettingsSection.ContainerDownloads))
                            }
                            IconButton(onClick = { showImageSourceSheet = true }) {
                                Icon(
                                    FeatherIcons.Globe,
                                    contentDescription = stringResource(R.string.container_download_current_source_title),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Skills -> {
                            if (skills.isNotEmpty()) {
                                SelectionToggleAction(selectionFor(SettingsSection.Skills))
                            }
                            IconButton(onClick = {
                                showSkillAddSheet = true
                            }) {
                                Icon(
                                    FeatherIcons.Plus,
                                    contentDescription = stringResource(R.string.skills_add),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.SkillDetail -> selectedSkill?.let { entry ->
                            if (entry.scope != SkillScope.PLUGIN) {
                                IconButton(onClick = {
                                    editingSkill = entry
                                    skillEditorReturn = SettingsSection.SkillDetail
                                    section = SettingsSection.SkillEditor
                                }) {
                                    Icon(
                                        FeatherIcons.Edit2,
                                        contentDescription = stringResource(R.string.skills_edit),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        SettingsSection.SubAgents -> {
                            if (subAgents.isNotEmpty()) {
                                SelectionToggleAction(selectionFor(SettingsSection.SubAgents))
                            }
                            IconButton(onClick = {
                                editingSubAgent = null
                                subAgentEditorReturn = SettingsSection.SubAgents
                                section = SettingsSection.SubAgentEditor
                            }) {
                                Icon(
                                    FeatherIcons.Plus,
                                    contentDescription = stringResource(R.string.subagent_add),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.SubAgentDetail -> selectedSubAgent?.let { entry ->
                            if (entry.scope != AgentDefinitionScope.PLUGIN) {
                                IconButton(onClick = {
                                    editingSubAgent = entry
                                    subAgentEditorReturn = SettingsSection.SubAgentDetail
                                    section = SettingsSection.SubAgentEditor
                                }) {
                                    Icon(
                                        FeatherIcons.Edit2,
                                        contentDescription = stringResource(R.string.subagent_edit),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                        SettingsSection.Plugins -> {
                            pluginController.RuntimeStatusAction()
                            IconButton(onClick = { showPluginSettingsSheet = true }) {
                                Icon(
                                    FeatherIcons.Settings,
                                    contentDescription = stringResource(R.string.plugins_settings_title),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(onClick = { pluginZipLauncher.launch(PluginPackageMimeTypes) }) {
                                Icon(
                                    FeatherIcons.Plus,
                                    contentDescription = stringResource(R.string.plugins_import),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.PluginDetail -> selectedPlugin?.let { plugin ->
                            plugin.record.devDirName?.let { dirName ->
                                IconButton(onClick = { pluginController.reloadDevelopment(dirName) }) {
                                    Icon(
                                        FeatherIcons.RefreshCw,
                                        contentDescription = stringResource(R.string.plugins_dev_reload),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    logReturnSection = SettingsSection.PluginDetail
                                    logViewer.refreshLogs(sourceFilter = LogSourceFilter.Plugin(plugin.id))
                                    section = SettingsSection.Log
                                }
                            ) {
                                Icon(
                                    FeatherIcons.FileText,
                                    contentDescription = stringResource(R.string.plugins_view_logs),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            IconButton(onClick = { showPluginUninstallConfirm = true }) {
                                Icon(
                                    FeatherIcons.Trash2,
                                    contentDescription = stringResource(R.string.plugins_uninstall),
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Log -> {
                            Box {
                                IconButton(onClick = { showLogShareMenu = true }) {
                                    Icon(
                                        FeatherIcons.Share2,
                                        contentDescription = stringResource(R.string.log_share),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showLogShareMenu,
                                    onDismissRequest = { showLogShareMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.log_share_current)) },
                                        leadingIcon = {
                                            Icon(FeatherIcons.FileText, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        enabled = logViewerState.selectedFileName != null,
                                        onClick = {
                                            showLogShareMenu = false
                                            logViewer.prepareShareCurrentLog(
                                                onReady = { intent ->
                                                    context.startActivity(
                                                        Intent.createChooser(intent, context.getString(R.string.log_share_chooser))
                                                    )
                                                },
                                                onError = { msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            )
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.log_share_all_zip)) },
                                        leadingIcon = {
                                            Icon(FeatherIcons.Package, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        onClick = {
                                            showLogShareMenu = false
                                            logViewer.prepareShareAllLogs(
                                                onReady = { intent ->
                                                    context.startActivity(
                                                        Intent.createChooser(intent, context.getString(R.string.log_share_chooser))
                                                    )
                                                },
                                                onError = { msg ->
                                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                                }
                                            )
                                        }
                                    )
                                }
                            }
                            IconButton(onClick = { logViewer.refreshLogs() }) {
                                Icon(
                                    FeatherIcons.RefreshCw,
                                    contentDescription = stringResource(R.string.settings_refresh_logs),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box {
                                IconButton(onClick = { showLogMoreMenu = true }) {
                                    Icon(
                                        FeatherIcons.MoreVertical,
                                        contentDescription = stringResource(R.string.log_more_actions),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showLogMoreMenu,
                                    onDismissRequest = { showLogMoreMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.log_path_info)) },
                                        leadingIcon = {
                                            Icon(FeatherIcons.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        onClick = {
                                            showLogMoreMenu = false
                                            showLogPathDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.log_clear_current)) },
                                        leadingIcon = {
                                            Icon(FeatherIcons.Trash2, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        enabled = logViewerState.files.isNotEmpty(),
                                        onClick = {
                                            showLogMoreMenu = false
                                            clearLogsConfirmCurrentOnly = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = stringResource(R.string.log_clear_all),
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                FeatherIcons.Trash2,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        },
                                        onClick = {
                                            showLogMoreMenu = false
                                            clearLogsConfirmCurrentOnly = false
                                        }
                                    )
                                }
                            }
                        }
                        SettingsSection.TokenStats -> {
                            IconButton(onClick = { showResetTokenStats = true }) {
                                Icon(
                                    FeatherIcons.Trash2,
                                    contentDescription = stringResource(R.string.settings_token_stats_reset),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Prompts -> {
                            // 多选：批量删除自定义提示词（本地/内置来源只读、不可勾选）。
                            // 片段全部来自只读层（如未自定义时的全「本地」）时置灰开关——进多选也无项可勾。
                            val promptsViewModel: com.aicode.feature.settings.presentation.PromptsViewModel =
                                androidx.hilt.navigation.compose.hiltViewModel()
                            val promptsState by promptsViewModel.state.collectAsStateWithLifecycle()
                            SelectionToggleAction(
                                selectionFor(SettingsSection.Prompts),
                                enabled = promptsState.fragments.any { it.editable }
                            )
                            // 帮助入口只保留这一个：原来「+」弹层里的帮助项与它重复，弹层已去掉。
                            IconButton(onClick = { showPromptsAnnouncement = true }) {
                                Icon(
                                    FeatherIcons.Info,
                                    contentDescription = stringResource(R.string.prompts_help),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            // 重置：清空自定义提示词，各编号回落到内置（排在「+」左侧）。
                            IconButton(onClick = { showResetPrompts = true }) {
                                Icon(
                                    FeatherIcons.RotateCcw,
                                    contentDescription = stringResource(R.string.prompts_reset_custom),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            // 「+」直接进新建页，不再弹方式选择。
                            IconButton(onClick = {
                                promptEditTarget = PromptEditTarget(null)
                                promptEditorReturn = SettingsSection.Prompts
                                section = SettingsSection.PromptEditor
                            }) {
                                Icon(
                                    FeatherIcons.Plus,
                                    contentDescription = stringResource(R.string.prompts_add_prompt),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.PromptDetail -> selectedPrompt?.let { fragment ->
                            IconButton(onClick = {
                                promptEditTarget = PromptEditTarget(fragment.number)
                                promptEditorReturn = SettingsSection.PromptDetail
                                section = SettingsSection.PromptEditor
                            }) {
                                Icon(
                                    FeatherIcons.Edit2,
                                    contentDescription = stringResource(R.string.subagent_edit),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        SettingsSection.Storage -> {
                            IconButton(onClick = { storageViewModel?.refresh() }) {
                                Icon(
                                    FeatherIcons.RefreshCw,
                                    contentDescription = stringResource(R.string.storage_refresh),
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                        SettingsSection.Sponsor -> {
                            IconButton(
                                onClick = { sponsorViewModel?.refresh() },
                                enabled = sponsorState?.isRefreshing != true
                            ) {
                                if (sponsorState?.isRefreshing == true) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(
                                        FeatherIcons.RefreshCw,
                                        contentDescription = stringResource(R.string.sponsor_refresh),
                                        tint = MaterialTheme.colorScheme.onBackground,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                        }
                        SettingsSection.SessionManagement -> {
                            SelectionToggleAction(
                                selectionFor(SettingsSection.SessionManagement),
                                enabled = sessionSelectAllEnabled
                            )
                        }
                        else -> {}
                    }
                }
            )
        }
    }
}
