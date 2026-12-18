package com.aicode.feature.workspace.presentation.component

import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.presentation.WorkspaceViewModel

/**
 * 工作区选择面板 + 切换确认弹窗的公共宿主：Chip 与 IconButton 两个入口共用，
 * 有会话运行时切换需先确认（确认回调由调用方执行停止逻辑）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceSelectionHost(
    visible: Boolean,
    onDismiss: () -> Unit,
    viewModel: WorkspaceViewModel,
    hasRunningSessions: () -> Boolean,
    isWorkspaceBusy: (Workspace) -> Boolean,
    onSwitchConfirmed: () -> Unit
) {
    val workspaces by viewModel.workspaces.collectAsStateWithLifecycle()
    val current by viewModel.current.collectAsStateWithLifecycle()
    val isLocalMode by viewModel.isLocalMode.collectAsStateWithLifecycle()
    val sidebarPreferences by viewModel.sidebarPreferences.collectAsStateWithLifecycle()
    val deleteExternalWorkspaceSessions by viewModel.deleteExternalWorkspaceSessions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pendingWorkspaceSelect by remember { mutableStateOf<Workspace?>(null) }
    val displayName: (Workspace) -> String = { ws ->
        ws.displayNameFor(sidebarPreferences.alias(ws.ref))
    }

    fun select(ws: Workspace) {
        if (hasRunningSessions()) {
            pendingWorkspaceSelect = ws
        } else {
            onSwitchConfirmed()
            viewModel.selectWorkspace(ws.ref)
            onDismiss()
        }
    }

    val startAddExternal = rememberExternalWorkspaceAdd(
        viewModel = viewModel,
        active = visible && isLocalMode,
        onAdded = { created ->
            Toast.makeText(
                context,
                context.getString(R.string.workspace_external_added, created.name),
                Toast.LENGTH_LONG
            ).show()
            onDismiss()
            select(created)
        }
    )

    LaunchedEffect(visible) {
        if (visible) viewModel.refreshAvailability()
    }

    if (visible) {
        WorkspaceSheet(
            workspaces = workspaces,
            current = current,
            isLocalMode = isLocalMode,
            displayName = displayName,
            onAddExternal = startAddExternal.start,
            onSelect = ::select,
            onCreate = { name, onResult ->
                viewModel.createWorkspace(name) { created ->
                    if (created != null) select(created)
                    onResult(created != null)
                }
            },
            onDelete = { viewModel.deleteWorkspace(it.ref) },
            deleteExternalWorkspaceSessions = deleteExternalWorkspaceSessions,
            isWorkspaceBusy = isWorkspaceBusy,
            onDismiss = onDismiss
        )
    }

    pendingWorkspaceSelect?.let { ws ->
        AlertDialog(
            onDismissRequest = { pendingWorkspaceSelect = null },
            title = { Text(stringResource(R.string.workspace_switch)) },
            text = { Text(stringResource(R.string.workspace_switch_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    onSwitchConfirmed()
                    viewModel.selectWorkspace(ws.ref)
                    pendingWorkspaceSelect = null
                    onDismiss()
                }) { Text(stringResource(R.string.workspace_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingWorkspaceSelect = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }
}
