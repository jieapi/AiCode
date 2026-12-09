package com.aicode.feature.editor.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.feature.editor.domain.model.EditorShortcutBarGroup
import com.aicode.feature.settings.presentation.component.SettingsDivider
import com.aicode.feature.settings.presentation.component.SettingsGroup
import com.aicode.feature.settings.presentation.component.SettingsRow
import compose.icons.FeatherIcons
import compose.icons.feathericons.Edit3
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Trash2

/** 分组管理：选择、重命名、删除分组，以及新建分组。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortcutGroupManagerSheet(
    groups: List<EditorShortcutBarGroup>,
    activeGroupId: String,
    onSelectGroup: (String) -> Unit,
    onAddGroup: () -> Unit,
    onRenameGroup: (EditorShortcutBarGroup) -> Unit,
    onDeleteGroup: (EditorShortcutBarGroup) -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.editor_shortcut_manage_groups),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = Spacing.md)
            )
            SettingsGroup {
                groups.forEachIndexed { index, group ->
                    val label = group.name.ifBlank {
                        stringResource(R.string.editor_shortcut_default_group)
                    }
                    SettingsRow(
                        title = label,
                        subtitle = stringResource(
                            R.string.editor_shortcut_item_count,
                            group.items.size
                        ),
                        modifier = Modifier.clickable { onSelectGroup(group.id) },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { onRenameGroup(group) }) {
                                    Icon(
                                        FeatherIcons.Edit3,
                                        contentDescription = stringResource(
                                            R.string.editor_shortcut_group_rename
                                        ),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                if (groups.size > 1) {
                                    IconButton(onClick = { onDeleteGroup(group) }) {
                                        Icon(
                                            FeatherIcons.Trash2,
                                            contentDescription = stringResource(
                                                R.string.editor_shortcut_group_delete
                                            ),
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    )
                    if (index < groups.lastIndex) SettingsDivider()
                }
            }
            SettingsGroup(modifier = Modifier.padding(top = Spacing.sm)) {
                SettingsRow(
                    title = stringResource(R.string.editor_shortcut_group_new),
                    modifier = Modifier.clickable(onClick = onAddGroup),
                    trailing = {
                        Icon(
                            FeatherIcons.Plus,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }
        }
    }
}

@Composable
internal fun ShortcutGroupNameDialog(
    initialName: String,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text(
                stringResource(
                    if (isNew) R.string.editor_shortcut_group_new
                    else R.string.editor_shortcut_group_rename
                )
            )
        },
        text = {
            AppTextField(
                value = name,
                onValueChange = { name = it.take(MAX_GROUP_NAME_LENGTH) },
                label = stringResource(R.string.editor_shortcut_group_name),
                placeholder = stringResource(R.string.editor_shortcut_default_group),
                colors = dialogTextFieldColors()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun ShortcutGroupDeleteDialog(
    groupName: String,
    canDelete: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.editor_shortcut_group_delete)) },
        text = {
            Text(
                if (canDelete) {
                    stringResource(R.string.editor_shortcut_group_delete_message, groupName)
                } else {
                    stringResource(R.string.editor_shortcut_group_delete_last)
                }
            )
        },
        confirmButton = {
            if (canDelete) {
                TextButton(onClick = onConfirm) {
                    Text(
                        text = stringResource(R.string.editor_shortcut_group_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@Composable
internal fun ShortcutResetDialog(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(stringResource(R.string.editor_shortcut_reset)) },
        text = { Text(stringResource(R.string.editor_shortcut_reset_message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.editor_shortcut_reset),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

private const val MAX_GROUP_NAME_LENGTH = 40
