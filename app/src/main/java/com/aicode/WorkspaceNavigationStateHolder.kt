package com.aicode

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.WorkspaceSessionGroup
import com.aicode.feature.editor.presentation.CodeEditorViewModel
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import com.aicode.feature.workspace.presentation.component.WorkspaceSidebarDialog

/** 左侧工作区/会话跳转的统一意图：组内新建、打开会话与打开外部会话都先切到目标 ref，再落到目标会话。 */
internal data class WorkspaceNavigation(
    val ref: WorkspaceRef?,
    val path: String,
    val sessionId: String? = null,
    val newSession: Boolean = false,
    val messageId: String? = null,
    val externalSession: ExternalSessionSummary? = null
)

/**
 * 工作区切换与会话跳转的状态持有者。
 *
 * 切工作区前统一确认打开的文件，再选中目标会话；需要先停止运行中会话的切换
 * 挂起为待确认意图，由确认弹窗放行。
 */
@Stable
internal class WorkspaceNavigationStateHolder(
    private val agentViewModel: AIAgentViewModel,
    private val workspaceViewModel: WorkspaceViewModel,
    private val codeEditorViewModel: CodeEditorViewModel,
    private val context: Context,
    private val currentWorkspace: () -> Workspace?,
    private val workspaceGroups: () -> List<WorkspaceSessionGroup>,
    private val revealChatOnPhone: () -> Unit
) {
    var pendingWorkspaceNavigation by mutableStateOf<WorkspaceNavigation?>(null)
    var workspaceSidebarDialog by mutableStateOf<WorkspaceSidebarDialog?>(null)

    fun groupForSession(session: ChatSession): WorkspaceSessionGroup? {
        val ref = session.workspaceRef
        if (ref != null) return workspaceGroups().firstOrNull { it.ref == ref }
        return workspaceGroups().filter { it.path == session.workspacePath }.singleOrNull()
    }

    fun applyWorkspaceNavigation(nav: WorkspaceNavigation, stopBeforeSwitch: Boolean = false) {
        val targetRef = nav.ref ?: return
        if (workspaceViewModel.workspaces.value.none { it.ref == targetRef && it.available }) {
            Toast.makeText(context, R.string.chat_workspace_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val switching = currentWorkspace()?.ref != targetRef
        val apply = {
            if (stopBeforeSwitch) agentViewModel.stopForWorkspaceSwitchIfNeeded()
            if (nav.sessionId != null) {
                revealChatOnPhone()
                agentViewModel.prepareFollowSession(targetRef, nav.path, nav.sessionId, nav.messageId)
            }
            if (nav.newSession) {
                revealChatOnPhone()
                agentViewModel.prepareNewSessionInWorkspace(targetRef, nav.path)
            }
            if (nav.externalSession != null) {
                revealChatOnPhone()
                agentViewModel.prepareOpenExternalSession(targetRef, nav.path, nav.externalSession)
            }
            if (switching) workspaceViewModel.selectWorkspace(targetRef)
        }
        if (switching) codeEditorViewModel.requestWorkspaceChange(apply) else apply()
    }

    fun requestWorkspaceNavigation(nav: WorkspaceNavigation) {
        val targetRef = nav.ref ?: return
        val switching = currentWorkspace()?.ref != targetRef
        if (switching && agentViewModel.requiresWorkspaceSwitchStop()) {
            pendingWorkspaceNavigation = nav
        } else {
            applyWorkspaceNavigation(nav)
        }
    }
}

/** 切换工作区前需要先停止当前会话时的确认弹窗。 */
@Composable
internal fun WorkspaceSwitchConfirmDialog(workspaceNavigation: WorkspaceNavigationStateHolder) {
    workspaceNavigation.pendingWorkspaceNavigation?.let { nav ->
        AlertDialog(
            onDismissRequest = { workspaceNavigation.pendingWorkspaceNavigation = null },
            title = { Text(stringResource(R.string.workspace_switch)) },
            text = { Text(stringResource(R.string.workspace_switch_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    workspaceNavigation.pendingWorkspaceNavigation = null
                    workspaceNavigation.applyWorkspaceNavigation(nav, stopBeforeSwitch = true)
                }) { Text(stringResource(R.string.workspace_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { workspaceNavigation.pendingWorkspaceNavigation = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
