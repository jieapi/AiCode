package com.aicode.feature.workspace.presentation.component

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.Folder
import compose.icons.feathericons.MoreHorizontal
import com.aicode.core.ui.AppIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceChip(
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean = { false },
    isWorkspaceBusy: (Workspace) -> Boolean = { false },
    onSwitchConfirmed: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val current by viewModel.current.collectAsStateWithLifecycle()
    val sidebarPreferences by viewModel.sidebarPreferences.collectAsStateWithLifecycle()
    var showSheet by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(Radius.pill))
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable { showSheet = true }
            .padding(horizontal = Spacing.md, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(
            FeatherIcons.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = current?.let { it.displayNameFor(sidebarPreferences.alias(it.ref)) }
                ?: stringResource(R.string.workspace_select),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        AppIcon(
            FeatherIcons.MoreHorizontal,
            contentDescription = stringResource(R.string.workspace_switch),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }

    WorkspaceSelectionHost(
        visible = showSheet,
        onDismiss = { showSheet = false },
        viewModel = viewModel,
        hasRunningSessions = hasRunningSessions,
        isWorkspaceBusy = isWorkspaceBusy,
        onSwitchConfirmed = onSwitchConfirmed
    )
}

/**
 * 顶栏的工作区选择图标按钮：点击弹出选择/新建/删除面板。
 */
@Composable
fun WorkspaceIconButton(
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean = { false },
    isWorkspaceBusy: (Workspace) -> Boolean = { false },
    onSwitchConfirmed: () -> Unit = {},
    modifier: Modifier = Modifier,
    iconSize: Dp = 24.dp
) {
    var showSheet by remember { mutableStateOf(false) }

    IconButton(
        onClick = { showSheet = true },
        modifier = modifier
    ) {
        AppIcon(
            FeatherIcons.Folder,
            contentDescription = stringResource(R.string.workspace_open),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize)
        )
    }

    // 远程工作区路径/默认工作区创建失败提示：消费后清除，避免重复弹 Toast
    val initError by viewModel.initError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(initError) {
        if (initError != null) {
            Toast.makeText(context, initError, Toast.LENGTH_LONG).show()
            viewModel.consumeInitError()
        }
    }

    WorkspaceSelectionHost(
        visible = showSheet,
        onDismiss = { showSheet = false },
        viewModel = viewModel,
        hasRunningSessions = hasRunningSessions,
        isWorkspaceBusy = isWorkspaceBusy,
        onSwitchConfirmed = onSwitchConfirmed
    )
}

sealed interface WorkspaceSidebarDialog {
    data object Add : WorkspaceSidebarDialog
    data class More(val ref: WorkspaceRef) : WorkspaceSidebarDialog
    data class CreateWorktree(val ref: WorkspaceRef) : WorkspaceSidebarDialog
    data class Rename(val ref: WorkspaceRef) : WorkspaceSidebarDialog
    data class Delete(val ref: WorkspaceRef) : WorkspaceSidebarDialog
}

/**
 * 侧边栏工作区管理弹窗宿主：Add / More / Rename / Delete 都由这里承接。
 *
 * 调用方应在页面顶层常驻组合本函数，只通过可空的 [dialog] 控制显示。
 * 外部目录选择器的 launcher 不能随 Add 弹窗的显示状态一起被移除；选择系统目录期间
 * 会临时隐藏 Add 弹窗，回调返回后由调用方统一处理新增工作区。
 *
 * More 中点击重命名/删除时通过 [onDialogChange] 切到对应弹窗，由调用方更新 [dialog]。
 */
@Composable
fun WorkspaceSidebarDialogHost(
    dialog: WorkspaceSidebarDialog?,
    viewModel: WorkspaceViewModel,
    isWorkspaceBusy: (Workspace) -> Boolean,
    onWorkspaceAdded: (Workspace) -> Unit,
    onDialogChange: (WorkspaceSidebarDialog) -> Unit,
    onDismiss: () -> Unit
) {
    val workspaces by viewModel.workspaces.collectAsStateWithLifecycle()
    val isLocalMode by viewModel.isLocalMode.collectAsStateWithLifecycle()
    val sidebarPreferences by viewModel.sidebarPreferences.collectAsStateWithLifecycle()
    val deleteExternalWorkspaceSessions by viewModel.deleteExternalWorkspaceSessions.collectAsStateWithLifecycle()
    val displayName: (Workspace) -> String = { ws ->
        ws.displayNameFor(sidebarPreferences.alias(ws.ref))
    }
    val startAddExternal = rememberExternalWorkspaceAdd(
        viewModel = viewModel,
        active = dialog is WorkspaceSidebarDialog.Add && isLocalMode,
        onAdded = { created ->
            onWorkspaceAdded(created)
            onDismiss()
        }
    )
    val existingNames = workspaces.flatMap { ws -> listOf(ws.name, displayName(ws)) }
    val createWorkspace: (String, (Boolean) -> Unit) -> Unit = { name, onResult ->
        viewModel.createWorkspace(name) { created ->
            if (created != null) onWorkspaceAdded(created)
            onResult(created != null)
        }
    }

    LaunchedEffect(dialog) {
        if (dialog != null) viewModel.refreshAvailability()
    }

    when (val currentDialog = dialog) {
        null -> Unit
        WorkspaceSidebarDialog.Add -> {
            if (!startAddExternal.prompting.value) {
                WorkspaceAddSheet(
                    isLocalMode = isLocalMode,
                    createTitle = stringResource(
                        if (isLocalMode) R.string.workspace_new_internal else R.string.workspace_new_workspace
                    ),
                    existingNames = existingNames,
                    onCreate = createWorkspace,
                    onAddExternal = startAddExternal.start,
                    onDismiss = onDismiss
                )
            }
        }
        is WorkspaceSidebarDialog.More -> {
            val workspace = workspaces.firstOrNull { it.ref == currentDialog.ref }
            if (workspace != null) {
                WorkspaceMoreSheet(
                    displayName = displayName(workspace),
                    canDelete = workspace.canDelete && workspaces.size > 1,
                    onCreateWorktree = if (
                        workspace.available && !workspace.isWorktree &&
                        workspace.type != WorkspaceType.EXTERNAL_LOCAL
                    ) {
                        { onDialogChange(WorkspaceSidebarDialog.CreateWorktree(workspace.ref)) }
                    } else null,
                    onRename = { onDialogChange(WorkspaceSidebarDialog.Rename(workspace.ref)) },
                    onDelete = { onDialogChange(WorkspaceSidebarDialog.Delete(workspace.ref)) },
                    onDismiss = onDismiss
                )
            } else {
                LaunchedEffect(currentDialog.ref) { onDismiss() }
            }
        }
        is WorkspaceSidebarDialog.CreateWorktree -> {
            val workspace = workspaces.firstOrNull { it.ref == currentDialog.ref }
            if (workspace != null) {
                CreateWorktreeDialog(
                    workspace = workspace,
                    viewModel = viewModel,
                    onCreated = { created ->
                        onWorkspaceAdded(created)
                        onDismiss()
                    },
                    onDismiss = onDismiss
                )
            } else {
                LaunchedEffect(currentDialog.ref) { onDismiss() }
            }
        }
        is WorkspaceSidebarDialog.Rename -> {
            val workspace = workspaces.firstOrNull { it.ref == currentDialog.ref }
            if (workspace != null) {
                RenameWorkspaceDialog(
                    workspace = workspace,
                    workspaces = workspaces,
                    viewModel = viewModel,
                    onDismiss = onDismiss
                )
            } else {
                LaunchedEffect(currentDialog.ref) { onDismiss() }
            }
        }
        is WorkspaceSidebarDialog.Delete -> {
            val workspace = workspaces.firstOrNull { it.ref == currentDialog.ref }
            if (workspace != null && workspace.canDelete && workspaces.size > 1) {
                WorkspaceDeleteConfirmDialog(
                    workspace = workspace,
                    displayName = displayName(workspace),
                    deleteExternalWorkspaceSessions = deleteExternalWorkspaceSessions,
                    isWorkspaceBusy = isWorkspaceBusy,
                    onConfirm = { viewModel.deleteWorkspace(it.ref) },
                    onDismiss = onDismiss
                )
            } else {
                LaunchedEffect(currentDialog.ref) { onDismiss() }
            }
        }
    }
}
