package com.aicode.feature.editor.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.feature.editor.domain.model.EditorShortcutAction
import com.aicode.feature.editor.domain.model.EditorShortcutActionKind
import com.aicode.feature.editor.domain.model.EditorShortcutBarItem
import com.aicode.feature.settings.presentation.component.SettingsGroup
import com.aicode.feature.settings.presentation.component.SettingsRow
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import java.util.UUID

/** 新增/编辑一个快捷栏按键：标题、主功能、长按功能与删除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShortcutItemEditorSheet(
    state: ShortcutItemEditorState,
    onDismiss: () -> Unit,
    onSave: (EditorShortcutBarItem) -> Unit,
    onDelete: (() -> Unit)?
) {
    val initial = state.item
    var title by remember(state) { mutableStateOf(initial?.title.orEmpty()) }
    var action by remember(state) {
        mutableStateOf(initial?.action ?: EditorShortcutAction(EditorShortcutActionKind.INSERT_TEXT))
    }
    var longPressAction by remember(state) { mutableStateOf(initial?.longPressAction) }

    val primaryTextValid = action.kind != EditorShortcutActionKind.INSERT_TEXT ||
        action.text.isNotEmpty()
    val longPressTextValid = longPressAction?.let {
        it.kind != EditorShortcutActionKind.INSERT_TEXT || it.text.isNotEmpty()
    } ?: true
    val canSave = primaryTextValid && longPressTextValid

    AdaptiveModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(
                    if (initial == null) R.string.editor_shortcut_item_new
                    else R.string.editor_shortcut_item_edit
                ),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = Spacing.md)
            )
            AppTextField(
                value = title,
                onValueChange = { title = it.take(MAX_TITLE_LENGTH) },
                label = stringResource(R.string.editor_shortcut_item_title),
                placeholder = stringResource(action.kind.labelRes()),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)
            )

            SettingsGroup(modifier = Modifier.padding(top = Spacing.md)) {
                ShortcutActionPickerRow(
                    label = stringResource(R.string.editor_shortcut_item_action),
                    action = action,
                    allowNone = false,
                    onSelect = { selected -> if (selected != null) action = selected }
                )
            }
            if (action.kind == EditorShortcutActionKind.INSERT_TEXT) {
                AppTextField(
                    value = action.text,
                    onValueChange = { action = action.copy(text = it.take(MAX_ACTION_TEXT_LENGTH)) },
                    label = stringResource(R.string.editor_shortcut_item_text),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.sm),
                    isError = action.text.isEmpty()
                )
            }

            SettingsGroup(modifier = Modifier.padding(top = Spacing.md)) {
                ShortcutActionPickerRow(
                    label = stringResource(R.string.editor_shortcut_item_long_press),
                    action = longPressAction,
                    allowNone = true,
                    onSelect = { longPressAction = it }
                )
            }
            if (longPressAction?.kind == EditorShortcutActionKind.INSERT_TEXT) {
                AppTextField(
                    value = longPressAction?.text.orEmpty(),
                    onValueChange = { text ->
                        longPressAction = longPressAction?.copy(
                            text = text.take(MAX_ACTION_TEXT_LENGTH)
                        )
                    },
                    label = stringResource(R.string.editor_shortcut_item_text),
                    singleLine = false,
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.sm),
                    isError = longPressAction?.text.isNullOrEmpty()
                )
            }

            if (onDelete != null) {
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.padding(top = Spacing.md)
                ) {
                    Text(
                        text = stringResource(R.string.editor_shortcut_item_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.md),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = {
                        onSave(
                            EditorShortcutBarItem(
                                id = initial?.id ?: UUID.randomUUID().toString(),
                                title = title.trim().takeIf { it.isNotEmpty() },
                                action = action,
                                longPressAction = longPressAction
                            )
                        )
                    },
                    enabled = canSave,
                    modifier = Modifier.padding(start = Spacing.sm)
                ) {
                    Text(stringResource(R.string.common_save))
                }
            }
        }
    }
}

/** 功能选择行：点开下拉菜单，可选「无」或一个动作。 */
@Composable
private fun ShortcutActionPickerRow(
    label: String,
    action: EditorShortcutAction?,
    allowNone: Boolean,
    onSelect: (EditorShortcutAction?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = action?.let { stringResource(it.kind.labelRes()) }
        ?: stringResource(R.string.editor_shortcut_item_long_press_none)
    Box {
        SettingsRow(
            title = label,
            subtitle = selectedLabel,
            onClick = { expanded = true }
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            if (allowNone) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.editor_shortcut_item_long_press_none)) },
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                    trailingIcon = {
                        if (action == null) {
                            Icon(
                                FeatherIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            }
            EditorShortcutActionKind.entries.forEach { kind ->
                val selected = action?.kind == kind
                DropdownMenuItem(
                    text = { Text(stringResource(kind.labelRes())) },
                    leadingIcon = kind.icon()?.let { icon ->
                        {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(
                            EditorShortcutAction(
                                kind = kind,
                                text = if (kind == EditorShortcutActionKind.INSERT_TEXT) {
                                    action?.text.orEmpty()
                                } else {
                                    ""
                                }
                            )
                        )
                    },
                    trailingIcon = {
                        if (selected) {
                            Icon(
                                FeatherIcons.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                )
            }
        }
    }
}

private const val MAX_TITLE_LENGTH = 40
private const val MAX_ACTION_TEXT_LENGTH = 2000
