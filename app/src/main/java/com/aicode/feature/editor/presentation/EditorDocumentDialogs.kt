package com.aicode.feature.editor.presentation

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.util.LineDiff

/**
 * 根级编辑器确认与提示。
 *
 * 关闭脏标签、切换工作区前统一保存、保存冲突三件事都挂在 AppNavigation 根节点：即使编辑器
 * 当前没有显示（宿主在聊天页/其他路由），关闭与保存保护仍然可用。只允许挂载一次。
 */
@Composable
fun EditorDocumentDialogs(viewModel: CodeEditorViewModel) {
    val dialog by viewModel.dialog.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val savedText = stringResource(R.string.editor_save_success)
    val saveFailedText = stringResource(R.string.editor_save_failed)
    val unavailableText = stringResource(R.string.editor_file_unavailable)
    val editsChangedText = stringResource(R.string.editor_edits_changed)

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            val message = when (event) {
                EditorEvent.Saved -> savedText
                is EditorEvent.SaveFailed -> event.detail ?: saveFailedText
                EditorEvent.FileUnavailable -> unavailableText
                EditorEvent.EditsChanged -> editsChangedText
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    when (val current = dialog) {
        null -> Unit
        is EditorDialogState.CloseTab -> AlertDialog(
            onDismissRequest = viewModel::dismissDialog,
            title = { Text(stringResource(R.string.editor_unsaved_title)) },
            text = {
                Text(stringResource(R.string.editor_unsaved_file_message, current.fileName))
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmCloseAndSave) {
                    Text(stringResource(R.string.editor_save_and_close))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = viewModel::confirmCloseDiscard) {
                        Text(stringResource(R.string.editor_dont_save))
                    }
                    TextButton(onClick = viewModel::dismissDialog) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        )

        is EditorDialogState.CloseTabs -> AlertDialog(
            onDismissRequest = viewModel::dismissDialog,
            title = { Text(stringResource(R.string.editor_unsaved_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.editor_close_tabs_message,
                        current.dirtyFileNames.joinToString("\n")
                    ),
                    modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmCloseTabsAndSave) {
                    Text(stringResource(R.string.editor_save_all_and_close))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = viewModel::confirmCloseTabsDiscard) {
                        Text(stringResource(R.string.editor_dont_save))
                    }
                    TextButton(onClick = viewModel::dismissDialog) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        )

        is EditorDialogState.WorkspaceSwitch -> AlertDialog(
            onDismissRequest = viewModel::dismissDialog,
            title = { Text(stringResource(R.string.editor_unsaved_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.editor_unsaved_workspace_message,
                        current.dirtyFileNames.joinToString("\n")
                    ),
                    modifier = Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())
                )
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmWorkspaceSwitchAndSave) {
                    Text(stringResource(R.string.editor_save_all_and_switch))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = viewModel::confirmWorkspaceSwitchDiscard) {
                        Text(stringResource(R.string.editor_dont_save))
                    }
                    TextButton(onClick = viewModel::dismissDialog) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            }
        )

        is EditorDialogState.SaveConflict -> AlertDialog(
            onDismissRequest = viewModel::dismissDialog,
            title = { Text(stringResource(R.string.editor_save_conflict_title)) },
            text = {
                Column {
                    Text(
                        text = current.fileName,
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(stringResource(R.string.editor_save_conflict_message))
                    val diff = remember(current.tabId, current.diskContent, current.localContent) {
                        LineDiff.toUnified(current.diskContent, current.localContent)
                    }
                    Text(
                        text = stringResource(R.string.editor_save_conflict_diff, diff),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(top = Spacing.sm)
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::overwriteConflictedSave) {
                    Text(stringResource(R.string.editor_save_conflict_overwrite))
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = viewModel::reloadConflictedDocument) {
                        Text(stringResource(R.string.editor_save_conflict_discard))
                    }
                    TextButton(onClick = viewModel::dismissDialog) {
                        Text(stringResource(R.string.editor_save_conflict_cancel))
                    }
                }
            }
        )
    }
}