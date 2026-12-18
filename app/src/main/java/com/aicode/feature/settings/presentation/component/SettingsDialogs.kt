package com.aicode.feature.settings.presentation.component

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.aicode.core.theme.Spacing
import com.aicode.core.util.LogLevel
import com.aicode.R
import com.aicode.feature.agent.domain.mcp.McpServerStatus
import com.aicode.feature.agent.presentation.component.MarkdownContent
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.SkillImportState
import com.aicode.feature.agent.domain.skill.SkillImportError
import com.aicode.feature.plugin.presentation.PluginSettingsSheet
import com.aicode.feature.plugin.presentation.PluginImportHost
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.plugin.presentation.displayName
import compose.icons.feathericons.Info
import androidx.activity.result.ActivityResultLauncher
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.terminal.data.repository.TerminalSettings
import com.aicode.feature.terminal.presentation.component.TerminalSettingsSheet
import com.aicode.feature.settings.presentation.McpAuthUiState
import com.aicode.feature.settings.presentation.McpImportUiState
import com.aicode.feature.settings.presentation.SettingsLogViewer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** 根级弹层 / 底部弹层渲染所需的只读数据。 */
internal data class SettingsDialogsState(
    val viewModel: SettingsViewModel,
    val pluginsViewModel: PluginsViewModel,
    val logViewer: SettingsLogViewer,
    val mcpAuthState: McpAuthUiState,
    val mcpImportState: McpImportUiState,
    val mcpStatuses: List<McpServerStatus>,
    val skillImportState: SkillImportState,
    val skillDeleting: Set<String>,
    val subAgentDeleting: Set<String>,
    val terminalSettings: TerminalSettings,
    val backgroundImagePath: String?,
    val backgroundAlpha: Float,
    val languageTag: String?,
    val imageSourceOptions: List<String>,
    val selectedImageSource: String,
    val pluginDevMode: Boolean,
    val pluginIndexSourceText: String,
    val pluginDownloadMirror: String,
    val containerAnnouncementText: String,
    val promptsAnnouncementText: String,
    val skillFileLauncher: ActivityResultLauncher<Array<String>>,
    val skillZipLauncher: ActivityResultLauncher<Array<String>>,
    val logLevel: LogLevel,
    val selectedPlugin: InstalledPlugin?,
    val pluginLanguageTag: String
)

/** 根级弹层集合：MCP / 供应商 / 技能 / 外观 / 日志 / 插件 / 子代理 / 公告等。 */
@Composable
internal fun SettingsRootDialogs(state: SettingsDialogsState, ui: SettingsUiState) {
    val context = LocalContext.current
    with(state) {
        with(ui) {
            if (showMcpAddSheet) {
                McpAddSheet(
                    scope = mcpAddScope,
                    onScopeChange = { mcpAddScope = it },
                    onManual = {
                        showMcpAddSheet = false
                        editingMcp = null
                        showMcpDialog = true
                    },
                    onImportJson = {
                        showMcpAddSheet = false
                        showMcpJsonImport = true
                    },
                    onDismiss = { showMcpAddSheet = false }
                )
            }

            if (showMcpJsonImport) {
                LaunchedEffect(mcpImportState.importedCount) {
                    if (mcpImportState.importedCount != null) {
                        showMcpJsonImport = false
                        viewModel.clearMcpImportState()
                    }
                }
                McpJsonImportDialog(
                    inProgress = mcpImportState.inProgress,
                    error = mcpImportState.error,
                    onDismiss = {
                        showMcpJsonImport = false
                        viewModel.clearMcpImportState()
                    },
                    onConfirm = { json -> viewModel.importMcpServersFromJson(json, mcpAddScope) }
                )
            }

            if (showMcpDialog) {
                McpServerEditDialog(
                    initial = editingMcp?.server,
                    initialScope = editingMcp?.scope,
                    tools = viewModel.getMcpServerTools(editingMcp?.server?.name),
                    authState = mcpAuthState,
                    needsAuth = mcpStatuses.firstOrNull { it.name == editingMcp?.server?.name }
                        ?.state == McpServerStatus.State.NEEDS_AUTH,
                    connected = mcpStatuses.firstOrNull { it.name == editingMcp?.server?.name }
                        ?.state == McpServerStatus.State.CONNECTED,
                    onRefreshTools = { editingMcp?.let { viewModel.reloadMcpServer(it.server.name) } },
                    onOpenLogs = editingMcp?.let { existing ->
                        {
                            showMcpDialog = false
                            logReturnSection = SettingsSection.Mcp
                            logViewer.refreshLogs(filterServerName = existing.server.name)
                            section = SettingsSection.Log
                        }
                    },
                    onAuthorize = { config, scope ->
                        viewModel.saveAndAuthorizeMcpServer(editingMcp?.server?.name, editingMcp?.scope, config, scope)
                    },
                    onLogout = { viewModel.logoutMcpServer(it) },
                    onCancel = { viewModel.cancelMcpAuthorize(it) },
                    onDismiss = {
                        showMcpDialog = false
                        viewModel.clearMcpAuthState()
                    },
                    onSave = { config, scope ->
                        viewModel.upsertMcpServer(editingMcp?.server?.name, editingMcp?.scope, config, scope)
                        showMcpDialog = false
                    }
                )
            }

            if (showAddProviderSheet) {
                ProviderPresetSheet(
                    onDismiss = { showAddProviderSheet = false },
                    onSelectCustom = {
                        showAddProviderSheet = false
                        editingProvider = null
                        providerPresetPrefill = null
                        section = SettingsSection.ProviderEditor
                    },
                    onSelectOfficial = { preset ->
                        showAddProviderSheet = false
                        editingProvider = null
                        providerPresetPrefill = preset
                        section = SettingsSection.ProviderEditor
                    }
                )
            }

            if (showSkillAddSheet) {
                SkillAddSheet(
                    scope = skillImportScope,
                    onScopeChange = { skillImportScope = it },
                    onManual = {
                        showSkillAddSheet = false
                        editingSkill = null
                        skillEditorReturn = SettingsSection.Skills
                        section = SettingsSection.SkillEditor
                    },
                    onPickFile = {
                        showSkillAddSheet = false
                        skillFileLauncher.launch(arrayOf("text/*", "application/octet-stream"))
                    },
                    onPickZip = {
                        showSkillAddSheet = false
                        skillZipLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"))
                    },
                    onDismiss = { showSkillAddSheet = false }
                )
            }

            if (showTerminalSettingsSheet) {
                TerminalSettingsSheet(
                    settings = terminalSettings,
                    onDismiss = { showTerminalSettingsSheet = false },
                    onSelectTheme = { viewModel.setTerminalTheme(it) },
                    onChangeFontSize = { viewModel.setTerminalFontSize(it) },
                    onChangeCursorStyle = { viewModel.setTerminalCursorStyle(it) },
                    onChangeFontPath = { viewModel.setTerminalFontPath(it) },
                    onChangeShowPluginTabs = { viewModel.setTerminalShowPluginTabs(it) }
                )
            }

            if (showBackgroundSheet) {
                BackgroundImageSheet(
                    imagePath = backgroundImagePath,
                    alpha = backgroundAlpha,
                    onPickImage = { viewModel.setBackgroundImage(it) },
                    onAlphaChange = { viewModel.setBackgroundAlpha(it) },
                    onRemove = { viewModel.clearBackgroundImage() },
                    onDismiss = { showBackgroundSheet = false }
                )
            }

            if (showLanguageSheet) {
                LanguageSelectionSheet(
                    currentTag = languageTag,
                    onSelect = { viewModel.setLanguage(it) },
                    onDismiss = { showLanguageSheet = false }
                )
            }

            if (showImageSourceSheet) {
                SourceSelectionSheet(
                    options = imageSourceOptions.map { it to viewModel.sourceDisplayName(it, languageTag) },
                    selected = selectedImageSource,
                    onSelected = { viewModel.setImageSource(it) },
                    onDismiss = { showImageSourceSheet = false }
                )
            }

            if (showResetAppearance && section == SettingsSection.ThemePacks) {
                AlertDialog(
                    onDismissRequest = { showResetAppearance = false },
                    title = { Text(stringResource(R.string.appearance_pack_reset_title)) },
                    text = { Text(stringResource(R.string.appearance_pack_reset_confirm)) },
                    confirmButton = {
                        TextButton(onClick = {
                            showResetAppearance = false
                            updateAppearance(R.string.appearance_pack_reset_failed) { viewModel.resetAppearanceSources() }
                        }) { Text(stringResource(R.string.common_reset)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetAppearance = false }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }

            if (showResetTokenStats) {
                AlertDialog(
                    onDismissRequest = { showResetTokenStats = false },
                    title = { Text(stringResource(R.string.settings_token_stats_reset_title)) },
                    text = { Text(stringResource(R.string.settings_token_stats_reset_confirm)) },
                    confirmButton = {
                        TextButton(onClick = {
                            viewModel.resetTokenStats()
                            showResetTokenStats = false
                        }) { Text(stringResource(R.string.settings_token_stats_reset)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showResetTokenStats = false }) { Text(stringResource(R.string.common_cancel)) }
                    }
                )
            }

            if (showLogLevelSheet) {
                LogLevelSheet(
                    current = logLevel,
                    onSelect = {
                        viewModel.setLogLevel(it)
                        showLogLevelSheet = false
                    },
                    onDismiss = { showLogLevelSheet = false }
                )
            }

            if (showLogPathDialog) {
                AlertDialog(
                    onDismissRequest = { showLogPathDialog = false },
                    title = { Text(stringResource(R.string.log_path_info)) },
                    text = { Text(stringResource(R.string.log_path_info_body, context.packageName)) },
                    confirmButton = {
                        TextButton(onClick = { showLogPathDialog = false }) {
                            Text(stringResource(R.string.common_got_it))
                        }
                    }
                )
            }

            clearLogsConfirmCurrentOnly?.let { currentOnly ->
                AlertDialog(
                    onDismissRequest = { clearLogsConfirmCurrentOnly = null },
                    title = {
                        Text(
                            stringResource(
                                if (currentOnly) R.string.log_clear_current else R.string.log_clear_all
                            )
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                if (currentOnly) R.string.log_clear_current_confirm else R.string.log_clear_all_confirm
                            )
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            logViewer.clearLogs(currentSourceOnly = currentOnly)
                            clearLogsConfirmCurrentOnly = null
                            Toast.makeText(context, R.string.log_cleared, Toast.LENGTH_SHORT).show()
                        }) {
                            Text(
                                text = stringResource(R.string.common_delete),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { clearLogsConfirmCurrentOnly = null }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                )
            }

            skillToDelete?.let { target ->
                val deleting = target.name in skillDeleting
                // 删除进行中保持弹窗（转圈），完成后才关闭，避免无反馈地“突然消失”。
                var deleteStarted by remember(target) { mutableStateOf(false) }
                LaunchedEffect(deleteStarted, deleting) {
                    if (deleteStarted && !deleting) skillToDelete = null
                }
                AlertDialog(
                    onDismissRequest = { if (!deleting) skillToDelete = null },
                    title = { Text(stringResource(R.string.skills_delete_confirm_title)) },
                    text = { Text(stringResource(R.string.skills_delete_confirm_message, target.name)) },
                    confirmButton = {
                        TextButton(
                            enabled = !deleting,
                            onClick = {
                                deleteStarted = true
                                viewModel.deleteSkill(target.name, target.scope)
                            }
                        ) {
                            if (deleting) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Text(stringResource(R.string.common_delete))
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(enabled = !deleting, onClick = { skillToDelete = null }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                )
            }

            SkillImportResultDialog(state = skillImportState, onDismiss = { viewModel.clearSkillImportState() })

            PluginImportHost(viewModel = pluginsViewModel)

            if (showPluginUninstallConfirm) {
                selectedPlugin?.let { plugin ->
                    AlertDialog(
                        onDismissRequest = { showPluginUninstallConfirm = false },
                        title = { Text(stringResource(R.string.plugins_uninstall_confirm_title)) },
                        text = {
                            Text(stringResource(R.string.plugins_uninstall_confirm_message, plugin.displayName(pluginLanguageTag)))
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showPluginUninstallConfirm = false
                                    pluginsViewModel.uninstall(plugin.id)
                                }
                            ) { Text(stringResource(R.string.common_delete)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPluginUninstallConfirm = false }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        }
                    )
                }
            }

            if (showPluginSettingsSheet && section == SettingsSection.Plugins) {
                PluginSettingsSheet(
                    devMode = pluginDevMode,
                    devRootPath = pluginsViewModel.devRootPath,
                    indexSourceText = pluginIndexSourceText,
                    downloadMirror = pluginDownloadMirror,
                    onSetIndexSourceText = pluginsViewModel::setIndexSourceText,
                    onSetDownloadMirror = pluginsViewModel::setDownloadMirror,
                    onSetDevMode = pluginsViewModel::setDevMode,
                    onDismiss = {
                        pluginsViewModel.savePluginSettings()
                        showPluginSettingsSheet = false
                    }
                )
            }

            subAgentToDelete?.let { target ->
                val deleting = target.name in subAgentDeleting
                var deleteStarted by remember(target) { mutableStateOf(false) }
                LaunchedEffect(deleteStarted, deleting) {
                    if (deleteStarted && !deleting) subAgentToDelete = null
                }
                AlertDialog(
                    onDismissRequest = { if (!deleting) subAgentToDelete = null },
                    title = { Text(stringResource(R.string.subagents_delete_confirm_title)) },
                    text = { Text(stringResource(R.string.subagents_delete_confirm_message, target.name)) },
                    confirmButton = {
                        TextButton(
                            enabled = !deleting,
                            onClick = {
                                deleteStarted = true
                                viewModel.deleteSubAgent(target.name, target.scope)
                            }
                        ) {
                            if (deleting) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            } else {
                                Text(stringResource(R.string.common_delete))
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(enabled = !deleting, onClick = { subAgentToDelete = null }) {
                            Text(stringResource(R.string.common_cancel))
                        }
                    }
                )
            }

            // 「容器与镜像」使用说明公告：首次进入（或内容更新后）自动弹出，右上角 Info 按钮可随时重看。
            if (showContainerAnnouncement) {
                val dismiss = {
                    showContainerAnnouncement = false
                    viewModel.markContainerAnnouncementShown()
                }
                Dialog(onDismissRequest = dismiss) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.72f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(20.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.container_announcement_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (containerAnnouncementText.isNotBlank()) {
                                // mikepenz Markdown 内部是 Column（非 LazyColumn），本身不可滚动，
                                // 必须由外层提供滚动容器，否则超出弹窗高度的内容被直接裁剪。
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState())
                                        .padding(top = 8.dp, bottom = Spacing.lg)
                                ) {
                                    MarkdownContent(
                                        text = containerAnnouncementText,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.fillMaxWidth(),
                                        loading = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 24.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator()
                                            }
                                        }
                                    )
                                }
                            }
                            Button(
                                onClick = dismiss,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .padding(top = 4.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(stringResource(R.string.container_announcement_got_it))
                            }
                        }
                    }
                }
            }

            // 提示词使用说明公告：首次进入（或内容更新后）自动弹出，右上角 Info 按钮可随时重看。
            if (showPromptsAnnouncement) {
                val dismiss = {
                    showPromptsAnnouncement = false
                    viewModel.markPromptsAnnouncementShown()
                }
                Dialog(onDismissRequest = dismiss) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.72f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxHeight()
                                .padding(20.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.prompts_help),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            if (promptsAnnouncementText.isNotBlank()) {
                                // mikepenz Markdown 内部是 Column（非 LazyColumn），本身不可滚动，
                                // 必须由外层提供滚动容器，否则超出弹窗高度的内容被直接裁剪。
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .verticalScroll(rememberScrollState())
                                        .padding(top = 8.dp, bottom = Spacing.lg)
                                ) {
                                    MarkdownContent(
                                        text = promptsAnnouncementText,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.fillMaxWidth(),
                                        loading = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(vertical = 24.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                CircularProgressIndicator()
                                            }
                                        }
                                    )
                                }
                            }
                            Button(
                                onClick = dismiss,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .padding(top = 4.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(stringResource(R.string.common_got_it))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 导入结果弹窗：导入中显示转圈；完成时展示成功数量与逐个跳过原因（整体失败则直接报错误）。 */
@Composable
private fun SkillImportResultDialog(state: SkillImportState, onDismiss: () -> Unit) {
    when (state) {
        SkillImportState.Idle -> Unit
        SkillImportState.Running -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.skills_import_running)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                }
            },
            confirmButton = {}
        )
        is SkillImportState.Done -> {
            val report = state.report
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.skills_import_result_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        val fatal = report.fatal
                        if (fatal != null) {
                            Text(stringResource(fatal.messageRes()))
                        } else {
                            Text(
                                stringResource(
                                    if (report.failures.isEmpty()) R.string.skills_import_success
                                    else R.string.skills_import_partial,
                                    report.imported.size,
                                    report.failures.size
                                )
                            )
                            report.failures.forEach { failure ->
                                Text(
                                    text = stringResource(
                                        R.string.skills_import_failure_line,
                                        failure.name,
                                        stringResource(failure.error.messageRes())
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_got_it)) }
                }
            )
        }
    }
}

private fun SkillImportError.messageRes(): Int = when (this) {
    SkillImportError.INVALID_NAME -> R.string.skills_import_error_invalid_name
    SkillImportError.NAME_CONFLICT -> R.string.skills_import_error_name_conflict
    SkillImportError.EMPTY_CONTENT -> R.string.skills_import_error_empty_content
    SkillImportError.NO_SKILL_FOUND -> R.string.skills_import_error_no_skill
    SkillImportError.INVALID_ARCHIVE -> R.string.skills_import_error_invalid_archive
    SkillImportError.UNSUPPORTED_FILE -> R.string.skills_import_error_unsupported_file
    SkillImportError.IO_FAILED -> R.string.skills_import_error_io
}
