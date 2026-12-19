package com.aicode.feature.agent.presentation.sessionmgmt.component

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import com.aicode.core.ui.ListSelectionState
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.presentation.sessionmgmt.SessionManagementViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionManagementSectionHost(
    viewModel: SessionManagementViewModel,
    selection: ListSelectionState,
    onOpenDetail: (String) -> Unit,
    onOpenInChat: (Workspace, String) -> Unit,
    onFollowMovedSession: (Workspace, String) -> Unit,
    onStopAllAndCloseTerminal: () -> Unit,
    onSessionsMutated: () -> Unit
) {
    SessionManagementHostContent(
        viewModel = viewModel,
        selection = selection,
        onOpenDetail = onOpenDetail,
        onOpenInChat = onOpenInChat,
        onFollowMovedSession = onFollowMovedSession,
        onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
        onSessionsMutated = onSessionsMutated
    )
}
