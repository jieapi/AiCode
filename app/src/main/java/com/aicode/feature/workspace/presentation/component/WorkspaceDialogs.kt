package com.aicode.feature.workspace.presentation.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.workspace.presentation.WorkspaceViewModel

@Composable
internal fun RenameWorkspaceDialog(
    workspace: Workspace,
    workspaces: List<Workspace>,
    viewModel: WorkspaceViewModel,
    onDismiss: () -> Unit
) {
    val sidebarPreferences by viewModel.sidebarPreferences.collectAsStateWithLifecycle()
    val initialName = workspace.displayNameFor(sidebarPreferences.alias(workspace.ref))
    var name by remember(workspace.ref, initialName) { mutableStateOf(initialName) }
    var saving by remember(workspace.ref) { mutableStateOf(false) }
    var failed by remember(workspace.ref) { mutableStateOf(false) }
    val trimmed = name.trim()
    val duplicate = trimmed.isNotEmpty() && workspaces.any { other ->
        other.ref != workspace.ref &&
            other.instanceId == workspace.instanceId &&
            other.displayNameFor(sidebarPreferences.alias(other.ref)).equals(trimmed, ignoreCase = true)
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.workspace_rename)) },
        text = {
            Column {
                AppTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        failed = false
                    },
                    singleLine = true,
                    enabled = !saving,
                    label = stringResource(R.string.common_name),
                    isError = duplicate || failed,
                    colors = dialogTextFieldColors(),
                    supportingText = {
                        Column {
                            Text(
                                stringResource(R.string.workspace_rename_display_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (duplicate) {
                                Text(
                                    stringResource(R.string.workspace_name_exists),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            } else if (failed) {
                                Text(
                                    stringResource(R.string.workspace_rename_failed),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = trimmed.isNotEmpty() && !duplicate && !saving,
                onClick = {
                    saving = true
                    failed = false
                    viewModel.renameWorkspace(workspace.ref, trimmed) { success ->
                        saving = false
                        if (success) onDismiss() else failed = true
                    }
                }
            ) { Text(stringResource(R.string.common_rename)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun WorkspaceDeleteConfirmDialog(
    workspace: Workspace,
    displayName: String,
    deleteExternalWorkspaceSessions: Boolean,
    isWorkspaceBusy: (Workspace) -> Boolean,
    onConfirm: (Workspace) -> Unit,
    onDismiss: () -> Unit
) {
    var busyName by remember(workspace.ref) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.workspace_delete)) },
        text = {
            Text(
                when {
                    workspace.isWorktree -> stringResource(R.string.workspace_worktree_delete_confirm, displayName)
                    workspace.type == WorkspaceType.EXTERNAL_LOCAL -> stringResource(
                        if (deleteExternalWorkspaceSessions) R.string.workspace_external_remove_confirm_sessions
                        else R.string.workspace_external_remove_confirm,
                        displayName
                    )
                    else -> stringResource(R.string.workspace_delete_confirm, displayName)
                }
            )
        },
        confirmButton = {
            TextButton(onClick = {
                if (isWorkspaceBusy(workspace)) {
                    busyName = displayName
                } else {
                    onConfirm(workspace)
                    onDismiss()
                }
            }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )

    busyName?.let { name ->
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.workspace_delete)) },
            text = { Text(stringResource(R.string.workspace_delete_busy, name)) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_confirm)) }
            }
        )
    }
}

@Composable
internal fun CreateWorkspaceDialog(
    title: String,
    existingNames: List<String>,
    onConfirm: (String, (Boolean) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val duplicate = trimmed.isNotEmpty() && existingNames.any {
        it.trim().equals(trimmed, ignoreCase = true)
    }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text(title) },
        text = {
            Column {
                AppTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        failed = false
                    },
                    singleLine = true,
                    enabled = !submitting,
                    label = stringResource(R.string.common_name),
                    placeholder = stringResource(R.string.workspace_name_hint),
                    isError = duplicate || failed,
                    colors = dialogTextFieldColors()
                )
                if (duplicate) {
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        stringResource(R.string.workspace_name_exists),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (failed) {
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        stringResource(R.string.workspace_create_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = trimmed.isNotEmpty() && !duplicate && !submitting,
                onClick = {
                    submitting = true
                    failed = false
                    onConfirm(trimmed) { success ->
                        submitting = false
                        if (success) onDismiss() else failed = true
                    }
                }
            ) { Text(stringResource(R.string.common_create)) }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun CreateWorktreeDialog(
    workspace: Workspace,
    viewModel: WorkspaceViewModel,
    onCreated: (Workspace) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(workspace.ref) { mutableStateOf("") }
    var branch by remember(workspace.ref) { mutableStateOf("") }
    var submitting by remember(workspace.ref) { mutableStateOf(false) }
    var error by remember(workspace.ref) { mutableStateOf<String?>(null) }
    val trimmedName = name.trim()
    val trimmedBranch = branch.trim()
    val fallbackError = stringResource(R.string.workspace_worktree_create_failed)

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = { Text(stringResource(R.string.workspace_create_worktree)) },
        text = {
            Column {
                AppTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    singleLine = true,
                    enabled = !submitting,
                    label = stringResource(R.string.workspace_worktree_name),
                    placeholder = stringResource(R.string.workspace_worktree_name_hint),
                    isError = error != null,
                    colors = dialogTextFieldColors()
                )
                Spacer(Modifier.height(Spacing.sm))
                AppTextField(
                    value = branch,
                    onValueChange = {
                        branch = it
                        error = null
                    },
                    singleLine = true,
                    enabled = !submitting,
                    label = stringResource(R.string.workspace_worktree_branch),
                    placeholder = stringResource(R.string.workspace_worktree_branch_hint),
                    colors = dialogTextFieldColors()
                )
                error?.let { message ->
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = trimmedName.isNotEmpty() && !submitting,
                onClick = {
                    submitting = true
                    error = null
                    viewModel.consumeWorktreeError()
                    viewModel.createWorktree(
                        parentRef = workspace.ref,
                        name = trimmedName,
                        branch = trimmedBranch.ifEmpty { trimmedName }
                    ) { created ->
                        submitting = false
                        if (created != null) {
                            onCreated(created)
                        } else {
                            val failure = viewModel.worktreeError.value
                            viewModel.consumeWorktreeError()
                            error = failure ?: fallbackError
                        }
                    }
                }
            ) { Text(stringResource(R.string.common_create)) }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}
