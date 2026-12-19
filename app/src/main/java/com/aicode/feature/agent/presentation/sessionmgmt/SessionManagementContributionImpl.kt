package com.aicode.feature.agent.presentation.sessionmgmt

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.ui.ListSelectionState
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.presentation.sessionmgmt.component.SessionDetailSectionHost
import com.aicode.feature.agent.presentation.sessionmgmt.component.SessionManagementSectionHost
import com.aicode.feature.settings.plugin.SessionManagementContribution
import com.aicode.feature.settings.plugin.SessionManagementController
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionManagementContributionImpl @Inject constructor() : SessionManagementContribution {

    @Composable
    override fun rememberController(): SessionManagementController {
        val viewModel: SessionManagementViewModel = hiltViewModel()
        return remember(viewModel) { SessionManagementControllerImpl(viewModel) }
    }
}

private class SessionManagementControllerImpl(
    private val viewModel: SessionManagementViewModel
) : SessionManagementController {

    @Composable
    override fun detailSessionTitle(): String? {
        val detail by viewModel.detailState.collectAsStateWithLifecycle()
        return detail.session?.title
    }

    @Composable
    override fun hasSessions(): Boolean {
        val buckets by viewModel.allBuckets.collectAsStateWithLifecycle()
        return buckets.any { it.sessions.isNotEmpty() }
    }

    @Composable
    override fun ManagementSection(
        selection: ListSelectionState,
        onOpenDetail: (String) -> Unit,
        onOpenInChat: (Workspace, String) -> Unit,
        onFollowMovedSession: (Workspace, String) -> Unit,
        onStopAllAndCloseTerminal: () -> Unit,
        onSessionsMutated: () -> Unit
    ) {
        SessionManagementSectionHost(
            viewModel = viewModel,
            selection = selection,
            onOpenDetail = onOpenDetail,
            onOpenInChat = onOpenInChat,
            onFollowMovedSession = onFollowMovedSession,
            onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
            onSessionsMutated = onSessionsMutated
        )
    }

    @Composable
    override fun DetailSection(
        onOpenInChat: (Workspace, String) -> Unit,
        onFollowMovedSession: (Workspace, String) -> Unit,
        onStopAllAndCloseTerminal: () -> Unit,
        onSessionsMutated: () -> Unit,
        onDeletedNavigateBack: () -> Unit
    ) {
        SessionDetailSectionHost(
            viewModel = viewModel,
            onOpenInChat = onOpenInChat,
            onFollowMovedSession = onFollowMovedSession,
            onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
            onSessionsMutated = onSessionsMutated,
            onDeletedNavigateBack = onDeletedNavigateBack
        )
    }
}
