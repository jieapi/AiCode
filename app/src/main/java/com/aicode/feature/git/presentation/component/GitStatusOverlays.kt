package com.aicode.feature.git.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.feature.git.domain.model.GitStash
import compose.icons.FeatherIcons
import compose.icons.feathericons.Archive
import compose.icons.feathericons.Trash2
import com.aicode.core.ui.AppIcon

/** 状态页所有弹层共用的开关与待确认目标。 */
internal class StatusOverlayState {
    var showUnstageAllConfirm by mutableStateOf(false)
    var showRevertAllConfirm by mutableStateOf(false)
    var showStashSheet by mutableStateOf(false)
    var showAbortMergeConfirm by mutableStateOf(false)
    var pendingDropStash by mutableStateOf<String?>(null)
    var showClearStashConfirm by mutableStateOf(false)
    // 长按文件行弹出的操作菜单；null 表示未打开。
    var actionSheet by mutableStateOf<FileMenu?>(null)
    // 回退与删除都会丢数据，先经确认弹窗再执行。
    var pendingRevert by mutableStateOf<RevertTarget?>(null)
    var pendingDelete by mutableStateOf<String?>(null)
}

/** 弹层确认后执行的 git 操作。 */
internal class StatusOverlayActions(
    val onUnstageAll: () -> Unit,
    val onRevertAll: () -> Unit,
    val onAbortMerge: () -> Unit,
    val onRevert: (String, Boolean) -> Unit,
    val onDeleteUntracked: (String) -> Unit,
    val onStashSave: (String?, Boolean) -> Unit,
    val onStashPop: (String) -> Unit,
    val onStashApply: (String) -> Unit,
    val onStashDrop: (String) -> Unit,
    val onStashClear: () -> Unit
)

/** 储藏弹层展示所需的数据。 */
internal data class StashSheetData(
    val stashes: List<GitStash>,
    val loading: Boolean,
    val hasChanges: Boolean,
    val busy: Boolean
)

/** 状态页的弹层：储藏面板、文件操作菜单与各类确认弹窗。 */
@Composable
internal fun StatusOverlays(
    state: StatusOverlayState,
    actions: StatusOverlayActions,
    stash: StashSheetData,
    unstagedCount: Int
) {
    if (state.showStashSheet) {
        StashBottomSheet(
            stashes = stash.stashes,
            loading = stash.loading,
            hasChanges = stash.hasChanges,
            busy = stash.busy,
            onDismiss = { state.showStashSheet = false },
            onSave = actions.onStashSave,
            onPop = actions.onStashPop,
            onApply = actions.onStashApply,
            onDrop = { state.pendingDropStash = it },
            onClear = { state.showClearStashConfirm = true }
        )
    }

    if (state.showAbortMergeConfirm) {
        AlertDialog(
            onDismissRequest = { state.showAbortMergeConfirm = false },
            title = { Text(stringResource(R.string.git_action_abort_merge)) },
            text = { Text(stringResource(R.string.git_abort_merge_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    state.showAbortMergeConfirm = false
                    actions.onAbortMerge()
                }) { Text(stringResource(R.string.git_action_abort_merge), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { state.showAbortMergeConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    state.pendingDropStash?.let { index ->
        AlertDialog(
            onDismissRequest = { state.pendingDropStash = null },
            title = { Text(stringResource(R.string.git_stash_drop)) },
            text = { Text(stringResource(R.string.git_stash_drop_confirm, index)) },
            confirmButton = {
                TextButton(onClick = {
                    state.pendingDropStash = null
                    actions.onStashDrop(index)
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { state.pendingDropStash = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (state.showClearStashConfirm) {
        AlertDialog(
            onDismissRequest = { state.showClearStashConfirm = false },
            title = { Text(stringResource(R.string.git_stash_clear)) },
            text = { Text(stringResource(R.string.git_stash_clear_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    state.showClearStashConfirm = false
                    actions.onStashClear()
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { state.showClearStashConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    state.actionSheet?.let { menu ->
        FileActionSheet(menu = menu, onDismiss = { state.actionSheet = null })
    }

    state.pendingRevert?.let { target ->
        val titleRes = if (target.deleted) R.string.git_action_restore_file else R.string.git_action_revert
        AlertDialog(
            onDismissRequest = { state.pendingRevert = null },
            title = { Text(stringResource(titleRes)) },
            text = {
                Text(
                    when {
                        target.deleted -> stringResource(R.string.git_restore_file_confirm, target.path)
                        target.staged -> stringResource(R.string.git_revert_confirm_head, target.path)
                        else -> stringResource(R.string.git_revert_confirm_worktree, target.path)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    state.pendingRevert = null
                    actions.onRevert(target.path, target.staged)
                }) {
                    Text(
                        text = stringResource(titleRes),
                        color = if (target.deleted) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { state.pendingRevert = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    state.pendingDelete?.let { path ->
        AlertDialog(
            onDismissRequest = { state.pendingDelete = null },
            title = {
                Text(
                    stringResource(
                        if (path.endsWith("/")) R.string.git_action_delete_dir else R.string.git_action_delete_file
                    )
                )
            },
            text = { Text(stringResource(R.string.git_delete_untracked_confirm, path)) },
            confirmButton = {
                TextButton(onClick = {
                    state.pendingDelete = null
                    actions.onDeleteUntracked(path)
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { state.pendingDelete = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (state.showRevertAllConfirm) {
        AlertDialog(
            onDismissRequest = { state.showRevertAllConfirm = false },
            title = { Text(stringResource(R.string.git_action_revert_all)) },
            text = { Text(stringResource(R.string.git_revert_all_confirm, unstagedCount)) },
            confirmButton = {
                TextButton(onClick = {
                    state.showRevertAllConfirm = false
                    actions.onRevertAll()
                }) {
                    Text(stringResource(R.string.git_action_revert_all), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { state.showRevertAllConfirm = false }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (state.showUnstageAllConfirm) {
        AlertDialog(
            onDismissRequest = { state.showUnstageAllConfirm = false },
            title = { Text(stringResource(R.string.git_action_unstage_all)) },
            text = { Text(stringResource(R.string.git_unstage_all_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    state.showUnstageAllConfirm = false
                    actions.onUnstageAll()
                }) { Text(stringResource(R.string.git_action_unstage_all)) }
            },
            dismissButton = {
                TextButton(onClick = { state.showUnstageAllConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StashBottomSheet(
    stashes: List<GitStash>,
    loading: Boolean,
    hasChanges: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String?, Boolean) -> Unit,
    onPop: (String) -> Unit,
    onApply: (String) -> Unit,
    onDrop: (String) -> Unit,
    onClear: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    var message by remember { mutableStateOf("") }
    var includeUntracked by remember { mutableStateOf(false) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.git_stash_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (stashes.isNotEmpty()) {
                    TextButton(onClick = onClear, enabled = !busy) {
                        Text(
                            stringResource(R.string.git_stash_clear),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            Surface(
                color = MaterialTheme.semanticColors.mutedSurface,
                shape = RoundedCornerShape(Radius.mdLarge),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    AppTextField(
                        value = message,
                        onValueChange = { message = it },
                        label = stringResource(R.string.git_stash_message_hint),
                        singleLine = true,
                        colors = dialogTextFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { includeUntracked = !includeUntracked },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.git_stash_include_untracked),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        AppSwitch(
                            checked = includeUntracked,
                            onCheckedChange = { includeUntracked = it }
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            val msg = message.trim().ifBlank { null }
                            message = ""
                            onSave(msg, includeUntracked)
                        },
                        enabled = !busy && hasChanges,
                        modifier = Modifier.fillMaxWidth().height(40.dp),
                        shape = RoundedCornerShape(Radius.md)
                    ) {
                        AppIcon(FeatherIcons.Archive, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text(stringResource(R.string.git_action_stash))
                    }
                }
            }

            Text(
                text = stringResource(R.string.git_stash_count, stashes.size),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
                color = MaterialTheme.semanticColors.subtleText
            )

            if (stashes.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xl),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(R.string.git_stash_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    items(stashes, key = { it.index }) { item ->
                        StashItemRow(
                            stash = item,
                            busy = busy,
                            onPop = { onPop(item.index) },
                            onApply = { onApply(item.index) },
                            onDrop = { onDrop(item.index) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StashItemRow(
    stash: GitStash,
    busy: Boolean,
    onPop: () -> Unit,
    onApply: () -> Unit,
    onDrop: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(Radius.md),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stash.message.ifBlank { stash.index },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = stash.date,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stash.index,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onPop,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 2.dp)
                ) {
                    Text(stringResource(R.string.git_stash_pop), style = MaterialTheme.typography.labelSmall)
                }
                TextButton(
                    onClick = onApply,
                    enabled = !busy,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 2.dp)
                ) {
                    Text(stringResource(R.string.git_stash_apply), style = MaterialTheme.typography.labelSmall)
                }
                IconButton(
                    onClick = onDrop,
                    enabled = !busy,
                    modifier = Modifier.size(28.dp)
                ) {
                    AppIcon(
                        FeatherIcons.Trash2,
                        contentDescription = stringResource(R.string.git_stash_drop),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}
