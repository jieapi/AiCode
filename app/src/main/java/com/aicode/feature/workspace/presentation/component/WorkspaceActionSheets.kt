package com.aicode.feature.workspace.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import compose.icons.FeatherIcons
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.GitBranch
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Trash2

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceMoreSheet(
    displayName: String,
    canDelete: Boolean,
    onCreateWorktree: (() -> Unit)?,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        alwaysBottom = true,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )
            onCreateWorktree?.let { onClick ->
                WorkspaceAddActionRow(
                    icon = FeatherIcons.GitBranch,
                    label = stringResource(R.string.workspace_create_worktree),
                    onClick = onClick
                )
            }
            WorkspaceAddActionRow(
                icon = FeatherIcons.Edit2,
                label = stringResource(R.string.workspace_rename),
                onClick = onRename
            )
            WorkspaceAddActionRow(
                icon = FeatherIcons.Trash2,
                label = stringResource(R.string.workspace_delete),
                onClick = onDelete,
                enabled = canDelete,
                destructive = true
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceAddSheet(
    isLocalMode: Boolean,
    createTitle: String,
    existingNames: List<String>,
    onCreate: (String, (Boolean) -> Unit) -> Unit,
    onAddExternal: () -> Unit,
    onDismiss: () -> Unit
) {
    var showCreate by remember(isLocalMode) { mutableStateOf(!isLocalMode) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        alwaysBottom = true,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        if (isLocalMode && !showCreate) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = stringResource(R.string.workspace_add),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = Spacing.sm)
                )
                WorkspaceAddActionRow(
                    icon = FeatherIcons.Plus,
                    label = stringResource(R.string.workspace_new_internal),
                    onClick = { showCreate = true }
                )
                WorkspaceAddActionRow(
                    icon = FeatherIcons.HardDrive,
                    label = stringResource(R.string.workspace_add_external),
                    onClick = onAddExternal
                )
            }
        } else {
            WorkspaceCreateSheetContent(
                title = createTitle,
                existingNames = existingNames,
                onConfirm = onCreate,
                onCancel = {
                    if (isLocalMode) showCreate = false else onDismiss()
                },
                onCreated = onDismiss
            )
        }
    }
}

@Composable
private fun WorkspaceCreateSheetContent(
    title: String,
    existingNames: List<String>,
    onConfirm: (String, (Boolean) -> Unit) -> Unit,
    onCancel: () -> Unit,
    onCreated: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val trimmed = name.trim()
    val duplicate = trimmed.isNotEmpty() && existingNames.any {
        it.trim().equals(trimmed, ignoreCase = true)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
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
            Text(
                stringResource(R.string.workspace_name_exists),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        } else if (failed) {
            Text(
                stringResource(R.string.workspace_create_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(enabled = !submitting, onClick = onCancel) {
                Text(stringResource(R.string.common_cancel))
            }
            TextButton(
                enabled = trimmed.isNotEmpty() && !duplicate && !submitting,
                onClick = {
                    submitting = true
                    failed = false
                    onConfirm(trimmed) { success ->
                        submitting = false
                        if (success) onCreated() else failed = true
                    }
                }
            ) { Text(stringResource(R.string.common_create)) }
        }
    }
}

@Composable
private fun WorkspaceAddActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false
) {
    val disabledColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.sm))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Spacing.xs, vertical = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = when {
                !enabled -> disabledColor
                destructive -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = when {
                !enabled -> disabledColor
                destructive -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurface
            }
        )
    }
}
