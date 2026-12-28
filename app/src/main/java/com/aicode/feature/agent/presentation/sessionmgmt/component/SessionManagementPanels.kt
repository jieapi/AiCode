package com.aicode.feature.agent.presentation.sessionmgmt.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.sessionmgmt.WorkspaceBucket
import com.aicode.feature.agent.presentation.sessionmgmt.WorkspaceBucketSource
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowRight
import compose.icons.feathericons.Check
import compose.icons.feathericons.Download
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.ExternalLink
import compose.icons.feathericons.Eye
import compose.icons.feathericons.Folder
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.Server
import compose.icons.feathericons.Trash2
import com.aicode.core.ui.AppIcon

internal sealed interface PendingConfirmMove {
    data class CrossEnv(
        val sessionIds: Set<String>,
        val targetBucket: WorkspaceBucket
    ) : PendingConfirmMove

    data class SwitchWorkspace(
        val sessionIds: Set<String>,
        val targetBucket: WorkspaceBucket
    ) : PendingConfirmMove

    data class OpenInChat(
        val workspace: Workspace,
        val sessionId: String
    ) : PendingConfirmMove
}

@Composable
internal fun SourceTagChip(bucket: WorkspaceBucket) {
    val label = when {
        bucket.isCurrent -> stringResource(R.string.chat_drawer_current_workspace_badge)
        bucket.source == WorkspaceBucketSource.CURRENT_REMOTE -> stringResource(R.string.session_mgmt_tag_remote_connected)
        bucket.source == WorkspaceBucketSource.CURRENT_EXTERNAL -> stringResource(R.string.session_mgmt_tag_external)
        bucket.source == WorkspaceBucketSource.CURRENT_INTERNAL -> stringResource(R.string.session_mgmt_tag_local)
        bucket.source == WorkspaceBucketSource.LOCAL_OFFLINE -> stringResource(R.string.session_mgmt_tag_local_offline)
        bucket.source == WorkspaceBucketSource.EXTERNAL_OFFLINE -> stringResource(R.string.session_mgmt_tag_external_offline)
        else -> stringResource(R.string.session_mgmt_tag_remote_offline)
    }
    val containerColor = when {
        bucket.isCurrent -> MaterialTheme.colorScheme.primaryContainer
        bucket.source.isRemoteLike -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.semanticColors.capsuleSurface
    }
    val contentColor = when {
        bucket.isCurrent -> MaterialTheme.colorScheme.primary
        bucket.source.isRemoteLike -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(Radius.pill),
        color = containerColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManagedSessionActionSheet(
    session: ChatSession,
    bucket: WorkspaceBucket,
    isBusy: Boolean,
    canMove: Boolean,
    onViewContent: () -> Unit,
    onOpenInChat: (() -> Unit)?,
    onMoveToWorkspace: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
    onBatchSelect: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = session.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = 2.dp)
            )
            Text(
                text = bucket.path,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )
            ManagedSheetActionRow(
                icon = FeatherIcons.Eye,
                label = stringResource(R.string.session_mgmt_view_content),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onViewContent
            )
            if (onOpenInChat != null) {
                ManagedSheetActionRow(
                    icon = FeatherIcons.ExternalLink,
                    label = stringResource(R.string.session_mgmt_open_in_chat),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onOpenInChat
                )
            }
            if (canMove) {
                ManagedSheetActionRow(
                    icon = FeatherIcons.Folder,
                    label = stringResource(R.string.chat_move_to_workspace),
                    tint = if (isBusy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    onClick = onMoveToWorkspace
                )
            }
            ManagedSheetActionRow(
                icon = Icons.Outlined.PushPin,
                label = stringResource(if (session.isPinned) R.string.chat_unpin_session else R.string.chat_pin_session),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onTogglePin
            )
            ManagedSheetActionRow(
                icon = FeatherIcons.Edit2,
                label = stringResource(R.string.common_rename),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onRename
            )
            ManagedSheetActionRow(
                icon = FeatherIcons.Download,
                label = stringResource(R.string.chat_export_session),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onExport
            )
            ManagedSheetActionRow(
                icon = FeatherIcons.ArrowRight,
                label = stringResource(R.string.chat_batch_select),
                tint = MaterialTheme.colorScheme.onSurface,
                onClick = onBatchSelect
            )
            ManagedSheetActionRow(
                icon = FeatherIcons.Trash2,
                label = stringResource(R.string.common_delete),
                tint = MaterialTheme.colorScheme.error,
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun ManagedSheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Surface(onClick = onClick, color = Color.Transparent) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AppIcon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = tint)
            Spacer(Modifier.width(Spacing.lg))
            Text(text = label, style = MaterialTheme.typography.bodyLarge, color = tint)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TargetWorkspacePickerSheet(
    buckets: List<WorkspaceBucket>,
    disabledKeys: Set<String>,
    onSelectBucket: (WorkspaceBucket) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.chat_move_workspace_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )
            Text(
                text = stringResource(R.string.chat_move_workspace_sheet_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = Spacing.md)
            )
            LazyColumn(
                modifier = Modifier.heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                items(buckets, key = { it.key }) { bucket ->
                    val isSource = bucket.key in disabledKeys
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(Radius.sm))
                            .clickable(enabled = !isSource) { onSelectBucket(bucket) }
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppIcon(
                            imageVector = iconForBucketSource(bucket.source),
                            contentDescription = null,
                            tint = if (isSource) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(Spacing.md))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                Text(
                                    text = bucket.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = if (isSource) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                SourceTagChip(bucket = bucket)
                            }
                            Text(
                                text = bucket.path,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isSource) 0.5f else 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isSource) {
                            Spacer(Modifier.width(Spacing.xs))
                            AppIcon(
                                imageVector = FeatherIcons.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun iconForBucketSource(source: WorkspaceBucketSource): ImageVector = when (source) {
    WorkspaceBucketSource.CURRENT_REMOTE,
    WorkspaceBucketSource.REMOTE_OR_OTHER -> FeatherIcons.Server
    WorkspaceBucketSource.CURRENT_EXTERNAL,
    WorkspaceBucketSource.EXTERNAL_OFFLINE -> FeatherIcons.HardDrive
    WorkspaceBucketSource.CURRENT_INTERNAL,
    WorkspaceBucketSource.LOCAL_OFFLINE -> FeatherIcons.Folder
}
