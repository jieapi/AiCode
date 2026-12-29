package com.aicode.feature.agent.presentation.sessionmgmt.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.sessionmgmt.SessionDetailState
import com.aicode.feature.agent.presentation.sessionmgmt.SessionManagementViewModel
import com.aicode.feature.agent.presentation.sessionmgmt.WorkspaceBucket
import compose.icons.FeatherIcons
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Download
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.ExternalLink
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Trash2
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.aicode.core.ui.AppIcon

/** 会话内容详情页：展示本地/远程会话的完整聊天记录，支持只读查看、复制、切换打开及移动到其他工作区。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionDetailSectionHost(
    viewModel: SessionManagementViewModel,
    onOpenInChat: (Workspace, String) -> Unit,
    onFollowMovedSession: (Workspace, String) -> Unit,
    onStopAllAndCloseTerminal: () -> Unit,
    onSessionsMutated: () -> Unit,
    onDeletedNavigateBack: () -> Unit
) {
    val detailState by viewModel.detailState.collectAsStateWithLifecycle()
    val allBuckets by viewModel.allBuckets.collectAsStateWithLifecycle()
    val activeOrQueuedIds by viewModel.activeOrQueuedSessionIds.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runningBlockedText = stringResource(R.string.chat_move_running_blocked)

    var showMoveSheet by remember { mutableStateOf(false) }
    var pendingConfirmMove by remember { mutableStateOf<PendingConfirmMove?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var pendingExportId by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val sid = pendingExportId
        pendingExportId = null
        if (uri != null && sid != null) {
            scope.launch {
                val os = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                if (os != null) {
                    viewModel.exportSession(sid, os) { ok ->
                        Toast.makeText(
                            context,
                            context.getString(
                                if (ok) R.string.chat_export_session_done else R.string.chat_export_session_failed
                            ),
                            if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    val session = detailState.session
    val bucket = detailState.bucket
    if (session == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = stringResource(R.string.session_mgmt_not_found),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    val isBusy = session.id in activeOrQueuedIds

    fun executeMove(targetBucket: WorkspaceBucket, stopRunningFirst: Boolean) {
        if (stopRunningFirst) onStopAllAndCloseTerminal()
        viewModel.moveSessions(setOf(session.id), targetBucket) { outcome ->
            if (outcome.movedCount == 0 && outcome.skippedRunningCount > 0) {
                Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            } else if (outcome.movedCount > 0) {
                onSessionsMutated()
                val followedWs = outcome.followedWorkspace
                val followedSid = outcome.followedSessionId
                if (followedWs != null && followedSid != null) {
                    onFollowMovedSession(followedWs, followedSid)
                }
                Toast.makeText(
                    context,
                    if (followedWs != null) context.getString(R.string.chat_move_done_followed, followedWs.name)
                    else context.getString(R.string.chat_move_done_single, targetBucket.name),
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    SessionDetailContent(
        state = detailState,
        isBusy = isBusy,
        canMove = allBuckets.size > 1,
        onOpenInChat = if (bucket?.workspace != null && bucket.isAvailable) {
            {
                if (viewModel.needsSwitchConfirmation(bucket.workspace)) {
                    pendingConfirmMove = PendingConfirmMove.OpenInChat(bucket.workspace, session.id)
                } else {
                    onOpenInChat(bucket.workspace, session.id)
                }
            }
        } else null,
        onMove = {
            if (isBusy) Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            else showMoveSheet = true
        },
        onRename = { showRenameDialog = true },
        onExport = {
            pendingExportId = session.id
            val safeTitle = session.title.replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
            exportLauncher.launch("aicode-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
        },
        onDelete = {
            if (isBusy) Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            else showDeleteConfirm = true
        },
        onCopyMessage = { text ->
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("message", text))
            Toast.makeText(context, context.getString(R.string.chat_copied), Toast.LENGTH_SHORT).show()
        }
    )

    if (showMoveSheet) {
        TargetWorkspacePickerSheet(
            buckets = allBuckets,
            disabledKeys = setOfNotNull(bucket?.key),
            onSelectBucket = { targetBucket ->
                showMoveSheet = false
                if (viewModel.isCrossEnvironmentMove(setOf(session.id), targetBucket)) {
                    pendingConfirmMove = PendingConfirmMove.CrossEnv(setOf(session.id), targetBucket)
                } else if (viewModel.moveNeedsSwitchConfirmation(setOf(session.id), targetBucket)) {
                    pendingConfirmMove = PendingConfirmMove.SwitchWorkspace(setOf(session.id), targetBucket)
                } else {
                    executeMove(targetBucket, stopRunningFirst = false)
                }
            },
            onDismiss = { showMoveSheet = false }
        )
    }

    pendingConfirmMove?.let { confirm ->
        when (confirm) {
            is PendingConfirmMove.CrossEnv -> AlertDialog(
                onDismissRequest = { pendingConfirmMove = null },
                title = { Text(stringResource(R.string.session_mgmt_cross_env_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.session_mgmt_cross_env_confirm,
                            1,
                            confirm.targetBucket.name
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingConfirmMove = null
                        if (viewModel.moveNeedsSwitchConfirmation(setOf(session.id), confirm.targetBucket)) {
                            pendingConfirmMove = PendingConfirmMove.SwitchWorkspace(setOf(session.id), confirm.targetBucket)
                        } else {
                            executeMove(confirm.targetBucket, stopRunningFirst = false)
                        }
                    }) { Text(stringResource(R.string.workspace_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingConfirmMove = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            )
            is PendingConfirmMove.SwitchWorkspace -> AlertDialog(
                onDismissRequest = { pendingConfirmMove = null },
                title = { Text(stringResource(R.string.workspace_switch)) },
                text = { Text(stringResource(R.string.workspace_switch_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingConfirmMove = null
                        executeMove(confirm.targetBucket, stopRunningFirst = true)
                    }) { Text(stringResource(R.string.workspace_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingConfirmMove = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            )
            is PendingConfirmMove.OpenInChat -> AlertDialog(
                onDismissRequest = { pendingConfirmMove = null },
                title = { Text(stringResource(R.string.workspace_switch)) },
                text = { Text(stringResource(R.string.workspace_switch_confirm)) },
                confirmButton = {
                    TextButton(onClick = {
                        pendingConfirmMove = null
                        onStopAllAndCloseTerminal()
                        onOpenInChat(confirm.workspace, confirm.sessionId)
                    }) { Text(stringResource(R.string.workspace_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { pendingConfirmMove = null }) {
                        Text(stringResource(R.string.common_cancel))
                    }
                }
            )
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.chat_delete_session)) },
            text = { Text(stringResource(R.string.chat_delete_session_confirm, session.title)) },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteConfirm = false
                    viewModel.deleteSessions(setOf(session.id)) {
                        onSessionsMutated()
                        onDeletedNavigateBack()
                    }
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    if (showRenameDialog) {
        var renameText by remember(session.id) { mutableStateOf(session.title) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(stringResource(R.string.chat_rename_session)) },
            text = {
                AppTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = stringResource(R.string.chat_session_name),
                    modifier = Modifier.fillMaxWidth(),
                    colors = dialogTextFieldColors()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameSession(session.id, renameText)
                        showRenameDialog = false
                    },
                    enabled = renameText.isNotBlank() && renameText.trim() != session.title
                ) { Text(stringResource(R.string.common_rename)) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun SessionDetailContent(
    state: SessionDetailState,
    isBusy: Boolean,
    canMove: Boolean,
    onOpenInChat: (() -> Unit)?,
    onMove: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    onCopyMessage: (String) -> Unit
) {
    val session = state.session ?: return
    val bucket = state.bucket
    val dateFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val navBottom = rememberNavigationBarBottomInset()

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg),
            contentPadding = PaddingValues(top = Spacing.sm, bottom = Spacing.xl + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item(key = "meta-card") {
                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.semanticColors.cardSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                        ) {
                            Text(
                                text = session.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            if (bucket != null) {
                                SourceTagChip(bucket = bucket)
                            }
                        }
                        Text(
                            text = session.workspacePath,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val metaLine = buildString {
                            append(stringResource(R.string.session_mgmt_msg_count, state.messages.size))
                            append(" · ")
                            append(dateFormat.format(Date(session.updatedAt)))
                            if (!session.model.isNullOrBlank()) {
                                append(" · ")
                                append(session.model)
                            }
                            if (isBusy) {
                                append(" · ")
                                append(stringResource(R.string.session_mgmt_running_tag))
                            }
                        }
                        Text(
                            text = metaLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(Spacing.xs))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            if (onOpenInChat != null) {
                                item {
                                    DetailActionPill(
                                        icon = FeatherIcons.ExternalLink,
                                        label = stringResource(R.string.session_mgmt_open_in_chat),
                                        emphasized = true,
                                        onClick = onOpenInChat
                                    )
                                }
                            }
                            if (canMove) {
                                item {
                                    DetailActionPill(
                                        icon = FeatherIcons.Folder,
                                        label = stringResource(R.string.chat_move_to_workspace),
                                        onClick = onMove
                                    )
                                }
                            }
                            item {
                                DetailActionPill(
                                    icon = FeatherIcons.Edit2,
                                    label = stringResource(R.string.common_rename),
                                    onClick = onRename
                                )
                            }
                            item {
                                DetailActionPill(
                                    icon = FeatherIcons.Download,
                                    label = stringResource(R.string.chat_export_session),
                                    onClick = onExport
                                )
                            }
                            item {
                                DetailActionPill(
                                    icon = FeatherIcons.Trash2,
                                    label = stringResource(R.string.common_delete),
                                    danger = true,
                                    onClick = onDelete
                                )
                            }
                        }
                        if (onOpenInChat == null) {
                            Text(
                                text = stringResource(R.string.session_mgmt_offline_readonly_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (state.messages.isEmpty()) {
                item(key = "empty-msgs") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.xl),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.session_mgmt_empty_messages),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.messages, key = { it.id }) { msg ->
                    SessionDetailMessageCard(
                        message = msg,
                        onCopy = { onCopyMessage(msg.content) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailActionPill(
    icon: ImageVector,
    label: String,
    emphasized: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        emphasized -> MaterialTheme.colorScheme.primaryContainer
        danger -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
        else -> MaterialTheme.semanticColors.capsuleSurface
    }
    val fgColor = when {
        emphasized -> MaterialTheme.colorScheme.primary
        danger -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(Radius.pill),
        color = bgColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            AppIcon(imageVector = icon, contentDescription = null, tint = fgColor, modifier = Modifier.size(14.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = fgColor,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun SessionDetailMessageCard(
    message: AgentUIMessage,
    onCopy: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var reasoningExpanded by remember { mutableStateOf(false) }

    val roleLabel = when (message.role) {
        MessageRole.USER -> stringResource(R.string.session_mgmt_role_user)
        MessageRole.ASSISTANT -> stringResource(R.string.session_mgmt_role_assistant)
        MessageRole.TOOL -> message.toolName?.takeIf { it.isNotBlank() }
            ?: stringResource(R.string.session_mgmt_role_tool)
    }
    val cardColor = when (message.role) {
        MessageRole.USER -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        MessageRole.TOOL -> MaterialTheme.semanticColors.mutedSurface
        else -> MaterialTheme.semanticColors.cardSurface
    }
    val roleColor = when (message.role) {
        MessageRole.USER -> MaterialTheme.colorScheme.primary
        MessageRole.TOOL -> if (message.isError) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurface
    }

    Surface(
        shape = RoundedCornerShape(Radius.mdLarge),
        color = cardColor,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = roleLabel,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = roleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = timeFormat.format(Date(message.timestamp)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (message.content.isNotBlank()) {
                    Spacer(Modifier.width(Spacing.xs))
                    IconButton(onClick = onCopy, modifier = Modifier.size(24.dp)) {
                        AppIcon(
                            imageVector = FeatherIcons.Copy,
                            contentDescription = stringResource(R.string.common_copy),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
            if (!message.toolArgs.isNullOrBlank()) {
                Text(
                    text = message.toolArgs,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!message.reasoning.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(Radius.sm))
                        .clickable { reasoningExpanded = !reasoningExpanded }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(
                            if (reasoningExpanded) R.string.session_mgmt_hide_reasoning
                            else R.string.session_mgmt_show_reasoning
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                AnimatedVisibility(
                    visible = reasoningExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Text(
                        text = message.reasoning,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }
            }
            if (message.content.isNotBlank()) {
                Text(
                    text = message.content,
                    style = if (message.role == MessageRole.TOOL) {
                        MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp
                        )
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (message.role == MessageRole.TOOL) 12 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
