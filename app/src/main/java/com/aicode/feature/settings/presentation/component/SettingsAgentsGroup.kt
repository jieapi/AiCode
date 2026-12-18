package com.aicode.feature.settings.presentation.component

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.feature.agent.domain.mcp.McpServerEntry
import com.aicode.feature.agent.domain.mcp.McpServerStatus
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.SkillUiEntry
import com.aicode.feature.settings.presentation.SubAgentUiEntry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** MCP / 技能 / 提示词 / 子代理分区渲染所需的只读数据。 */
internal data class SettingsAgentsState(
    val viewModel: SettingsViewModel,
    val mcpEntries: List<McpServerEntry>,
    val mcpStatuses: List<McpServerStatus>,
    val mcpReloading: Boolean,
    val skills: List<SkillUiEntry>,
    val currentProjectName: String?,
    val skillDeleting: Set<String>,
    val subAgents: List<SubAgentUiEntry>,
    val subAgentDeleting: Set<String>
)

@Composable
internal fun SettingsAgentsGroupBody(
    current: SettingsSection,
    state: SettingsAgentsState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.Mcp -> McpSection(
                    entries = mcpEntries,
                    statuses = mcpStatuses,
                    reloading = mcpReloading,
                    selection = selectionFor(SettingsSection.Mcp),
                    onReload = { viewModel.reloadMcp() },
                    onToggle = { name, enabled, scope -> viewModel.setMcpServerEnabled(name, enabled, scope) },
                    onEdit = {
                        editingMcp = it
                        showMcpDialog = true
                    },
                    onDelete = { name, scope -> viewModel.deleteMcpServer(name, scope) },
                    onBatchDelete = { targets -> viewModel.deleteMcpServers(targets) },
                    onBatchSetEnabled = { targets, enabled -> viewModel.setMcpServersEnabled(targets, enabled) },
                    onBatchReconnect = { names -> viewModel.reconnectMcpServers(names) }
                )
                SettingsSection.Skills -> SkillsSection(
                    projectName = currentProjectName,
                    entries = skills,
                    selection = selectionFor(SettingsSection.Skills),
                    deletingInProgress = skillDeleting.isNotEmpty(),
                    onDelete = { skillToDelete = it },
                    onOpenDetail = {
                        selectionFor(SettingsSection.Skills).exit()
                        selectedSkill = it
                        section = SettingsSection.SkillDetail
                    },
                    onBatchDelete = { targets ->
                        viewModel.deleteSkills(targets.map { it.name to it.scope })
                    },
                    onBatchSetEnabled = { targets, enabled ->
                        viewModel.setSkillsEnabled(targets.map { it.name to it.scope }, enabled)
                    }
                )
                SettingsSection.Prompts -> {
                    val promptsViewModel: com.aicode.feature.settings.presentation.PromptsViewModel =
                        androidx.hilt.navigation.compose.hiltViewModel()
                    val promptsState by promptsViewModel.state.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { promptsViewModel.refresh() }
                    PromptsSection(
                        state = promptsState,
                        selection = selectionFor(SettingsSection.Prompts),
                        onOpenFragment = { fragment ->
                            selectionFor(SettingsSection.Prompts).exit()
                            selectedPrompt = fragment
                            section = SettingsSection.PromptDetail
                        },
                        onDeleteFragment = promptsViewModel::deleteFragment,
                        onReorder = promptsViewModel::reorderFragments,
                        onToggleBuiltinDisabled = promptsViewModel::setBuiltinDisabled,
                        onBatchDeleteFragments = promptsViewModel::deleteFragments
                    )
                    if (showResetPrompts) {
                        AlertDialog(
                            onDismissRequest = { showResetPrompts = false },
                            title = { Text(stringResource(R.string.prompts_reset_custom)) },
                            text = { Text(stringResource(R.string.prompts_reset_confirm)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    promptsViewModel.resetCustomFragments()
                                    showResetPrompts = false
                                }) { Text(stringResource(R.string.common_reset)) }
                            },
                            dismissButton = {
                                TextButton(onClick = { showResetPrompts = false }) {
                                    Text(stringResource(R.string.common_cancel))
                                }
                            }
                        )
                    }
                }
                SettingsSection.PromptDetail -> {
                    val promptsViewModel: com.aicode.feature.settings.presentation.PromptsViewModel =
                        androidx.hilt.navigation.compose.hiltViewModel()
                    val promptsState by promptsViewModel.state.collectAsStateWithLifecycle()
                    selectedPrompt?.let { sel ->
                        promptsState.fragments.firstOrNull { it.number == sel.number }?.let { fragment ->
                            PromptDetailSection(fragment = fragment)
                        }
                    }
                }
                SettingsSection.PromptEditor -> Unit
                SettingsSection.SkillDetail -> selectedSkill?.let { entry ->
                    SkillDetailSection(
                        entry = entry,
                        cache = skillMarkdownCache,
                        onToggle = { enabled ->
                            viewModel.setSkillEnabled(entry.name, enabled, entry.scope)
                            // 同步更新详情页快照，开关立即响应
                            selectedSkill = selectedSkill?.copy(disabled = !enabled)
                        }
                    )
                }
                SettingsSection.SubAgents -> SubAgentsSection(
                    projectName = currentProjectName,
                    entries = subAgents,
                    selection = selectionFor(SettingsSection.SubAgents),
                    deletingInProgress = subAgentDeleting.isNotEmpty(),
                    onDelete = { subAgentToDelete = it },
                    onOpenDetail = {
                        selectionFor(SettingsSection.SubAgents).exit()
                        selectedSubAgent = it
                        section = SettingsSection.SubAgentDetail
                    },
                    onBatchDelete = { targets ->
                        viewModel.deleteSubAgents(targets.map { it.name to it.scope })
                    },
                    onBatchSetEnabled = { targets, enabled ->
                        viewModel.setSubAgentsEnabled(targets.map { it.name to it.scope }, enabled)
                    }
                )
                SettingsSection.SubAgentDetail -> selectedSubAgent?.let { entry ->
                    SubAgentDetailSection(
                        entry = entry,
                        cache = subAgentMarkdownCache,
                        onToggle = { enabled ->
                            viewModel.setSubAgentEnabled(entry.name, enabled, entry.scope)
                            // 同步更新详情页快照，开关立即响应
                            selectedSubAgent = selectedSubAgent?.copy(disabled = !enabled)
                        }
                    )
                }
                else -> {}
            }
        }
    }
}
