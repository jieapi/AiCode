package com.aicode.feature.editor.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import compose.icons.FeatherIcons
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Save
import compose.icons.feathericons.X
import com.aicode.core.ui.AppIcon

/** 顶栏需要的展示状态；由屏幕从 ViewModel 与本地 UI 状态汇总。 */
internal data class EditorTopBarState(
    val embedded: Boolean,
    val compactToolbar: Boolean,
    val editable: Boolean,
    val dirty: Boolean,
    val saving: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val isMarkdown: Boolean,
    val previewMode: Boolean,
    val completionEnabled: Boolean,
    val lspReady: Boolean,
    val hoverEnabled: Boolean,
    val definitionEnabled: Boolean,
    val canReturnToSource: Boolean,
    val lspBusy: Boolean,
    val showLspMenu: Boolean,
    val fileUnavailable: Boolean,
    val tabs: List<EditorTabUiState>,
    val activeTabId: String?
)

/** 顶栏触发的事件；回调全部由屏幕提供。 */
internal class EditorTopBarActions(
    val onBack: () -> Unit,
    val onOpenDrawer: () -> Unit,
    val onShowLspMenuChange: (Boolean) -> Unit,
    val onUndo: () -> Unit,
    val onRedo: () -> Unit,
    val onSave: () -> Unit,
    val onTogglePreview: () -> Unit,
    val onTriggerCompletion: () -> Unit,
    val onHover: () -> Unit,
    val onDefinition: () -> Unit,
    val onReturnToSource: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onSelectTab: (String) -> Unit,
    val onCloseTab: (String) -> Unit,
    val onTabMenuAction: (tabId: String, action: EditorTabMenuAction) -> Unit
)

/** 编辑器顶部区域：工具栏、文件标签与文件不可用提示。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorTopBar(
    state: EditorTopBarState,
    actions: EditorTopBarActions
) {
    Column {
        TopAppBar(
            title = {},
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onBackground
            ),
            navigationIcon = {
                IconButton(onClick = if (state.embedded) actions.onBack else actions.onOpenDrawer) {
                    AppIcon(
                        if (state.embedded) FeatherIcons.X else FeatherIcons.Menu,
                        contentDescription = stringResource(
                            if (state.embedded) R.string.common_close else R.string.drawer_tab_files
                        )
                    )
                }
            },
            actions = {
                if (!state.compactToolbar) {
                    IconButton(
                        onClick = actions.onUndo,
                        enabled = state.editable && state.canUndo
                    ) {
                        AppIcon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.editor_undo)
                        )
                    }
                    IconButton(
                        onClick = actions.onRedo,
                        enabled = state.editable && state.canRedo
                    ) {
                        AppIcon(
                            Icons.AutoMirrored.Filled.Redo,
                            contentDescription = stringResource(R.string.editor_redo)
                        )
                    }
                }
                IconButton(
                    onClick = actions.onSave,
                    enabled = state.editable && state.dirty && !state.saving
                ) {
                    if (state.saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        AppIcon(
                            FeatherIcons.Save,
                            contentDescription = stringResource(R.string.common_save)
                        )
                    }
                }
                Box {
                    IconButton(onClick = { actions.onShowLspMenuChange(true) }) {
                        AppIcon(
                            FeatherIcons.MoreVertical,
                            contentDescription = stringResource(R.string.editor_lsp_more)
                        )
                    }
                    DropdownMenu(
                        expanded = state.showLspMenu,
                        onDismissRequest = { actions.onShowLspMenuChange(false) }
                    ) {
                        if (state.compactToolbar && state.editable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_undo)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onUndo()
                                },
                                enabled = state.canUndo
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_redo)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onRedo()
                                },
                                enabled = state.canRedo
                            )
                        }
                        if (state.isMarkdown && state.editable) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (state.previewMode) R.string.editor_md_show_source
                                            else R.string.editor_md_preview
                                        )
                                    )
                                },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onTogglePreview()
                                }
                            )
                        }
                        if (state.completionEnabled && state.editable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_lsp_trigger_completion)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onTriggerCompletion()
                                },
                                enabled = !state.lspBusy
                            )
                        }
                        if (state.lspReady && state.hoverEnabled) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_lsp_symbol_info)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onHover()
                                },
                                enabled = !state.lspBusy
                            )
                        }
                        if (state.lspReady && state.definitionEnabled) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_lsp_go_definition)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onDefinition()
                                },
                                enabled = !state.lspBusy
                            )
                        }
                        if (state.canReturnToSource) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_lsp_return_source)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onReturnToSource()
                                },
                                enabled = !state.lspBusy
                            )
                        }
                        if (state.editable) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_settings)) },
                                onClick = {
                                    actions.onShowLspMenuChange(false)
                                    actions.onOpenSettings()
                                }
                            )
                        }
                    }
                }
            }
        )
        HorizontalDivider(thickness = 0.5.dp)
        // 文件标签独占整行（原 FileTitleBar 位置），手机/窄右栏都不会被工具栏图标挤没。
        if (state.tabs.isNotEmpty()) {
            EditorFileTabBar(
                tabs = state.tabs.map { tab ->
                    EditorFileTabItem(
                        id = tab.id,
                        path = tab.path,
                        dirty = tab.dirty,
                        closingEnabled = !tab.saving
                    )
                },
                activeId = state.activeTabId,
                onSelect = actions.onSelectTab,
                onClose = actions.onCloseTab,
                onMenuAction = actions.onTabMenuAction
            )
        } else {
            Text(
                text = stringResource(R.string.editor_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)
            )
        }
        if (state.fileUnavailable) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = Spacing.sm, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.editor_file_unavailable),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider()
    }
}
