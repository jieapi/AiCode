package com.aicode.feature.agent.presentation.sessionmgmt.component

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.ListSelectionState
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.sessionmgmt.MoveSessionsOutcome
import com.aicode.feature.agent.presentation.sessionmgmt.SessionManagementViewModel
import com.aicode.feature.agent.presentation.sessionmgmt.WorkspaceBucket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionManagementHostContent(
    viewModel: SessionManagementViewModel,
    selection: ListSelectionState,
    onOpenDetail: (String) -> Unit,
    onOpenInChat: (Workspace, String) -> Unit,
    onFollowMovedSession: (Workspace, String) -> Unit,
    onStopAllAndCloseTerminal: () -> Unit,
    onSessionsMutated: () -> Unit
) {
    val allBuckets by viewModel.allBuckets.collectAsStateWithLifecycle()
    val filteredBuckets by viewModel.filteredBuckets.collectAsStateWithLifecycle()
    val scopeFilter by viewModel.scopeFilter.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val messageHits by viewModel.messageSearchHits.collectAsStateWithLifecycle()
    val messageCounts by viewModel.messageCounts.collectAsStateWithLifecycle()
    val subSessionsByParent by viewModel.subSessionsByParent.collectAsStateWithLifecycle()
    val activeOrQueuedIds by viewModel.activeOrQueuedSessionIds.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runningBlockedText = stringResource(R.string.chat_move_running_blocked)

    var pendingMoveIds by remember { mutableStateOf<Set<String>?>(null) }
    var pendingConfirmMove by remember { mutableStateOf<PendingConfirmMove?>(null) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>?>(null) }
    var pendingRenameSession by remember { mutableStateOf<ChatSession?>(null) }
    var menuSession by remember { mutableStateOf<Pair<ChatSession, WorkspaceBucket>?>(null) }
    var pendingExportSessionId by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri: Uri? ->
        val sid = pendingExportSessionId
        pendingExportSessionId = null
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
                } else {
                    Toast.makeText(context, context.getString(R.string.chat_export_session_failed), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val allRootSessions = remember(allBuckets) {
        allBuckets.flatMap { it.sessions }.associateBy { it.id }
    }
    val bucketKeysBySession = remember(allBuckets) {
        allBuckets.flatMap { bucket -> bucket.sessions.map { it.id to bucket.key } }.toMap()
    }
    val visibleSelectableIds = remember(filteredBuckets) {
        filteredBuckets.flatMap { bucket -> bucket.sessions.map { it.id } }
    }

    LaunchedEffect(visibleSelectableIds, selection.isActive) {
        selection.retainOnly(visibleSelectableIds.toSet())
    }

    fun handleMoveOutcome(outcome: MoveSessionsOutcome, targetBucket: WorkspaceBucket) {
        if (outcome.movedCount == 0 && outcome.skippedRunningCount > 0) {
            Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            return
        }
        if (outcome.movedCount == 0) return
        onSessionsMutated()
        val followedWs = outcome.followedWorkspace
        val followedSid = outcome.followedSessionId
        if (followedWs != null && followedSid != null) {
            onFollowMovedSession(followedWs, followedSid)
        }
        val msg = when {
            followedWs != null ->
                context.getString(R.string.chat_move_done_followed, followedWs.name)
            outcome.skippedRunningCount > 0 ->
                context.getString(
                    R.string.chat_move_done_partial,
                    outcome.movedCount,
                    targetBucket.name,
                    outcome.skippedRunningCount
                )
            outcome.movedCount == 1 ->
                context.getString(R.string.chat_move_done_single, targetBucket.name)
            else ->
                context.getString(R.string.chat_move_done_multiple, outcome.movedCount, targetBucket.name)
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun executeMove(ids: Set<String>, targetBucket: WorkspaceBucket, stopRunningFirst: Boolean) {
        if (stopRunningFirst) onStopAllAndCloseTerminal()
        viewModel.moveSessions(ids, targetBucket) { outcome ->
            handleMoveOutcome(outcome, targetBucket)
        }
    }

    fun requestMove(sessionIds: Set<String>, targetBucket: WorkspaceBucket) {
        val movable = sessionIds.filter { sid ->
            val sourceKey = bucketKeysBySession[sid]
            sourceKey != null && sourceKey != targetBucket.key
        }.toSet()
        if (movable.isEmpty()) return
        val idle = movable.filterNot { it in activeOrQueuedIds }.toSet()
        if (idle.isEmpty()) {
            Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            return
        }
        if (viewModel.isCrossEnvironmentMove(idle, targetBucket)) {
            pendingConfirmMove = PendingConfirmMove.CrossEnv(idle, targetBucket)
            return
        }
        if (viewModel.moveNeedsSwitchConfirmation(idle, targetBucket)) {
            pendingConfirmMove = PendingConfirmMove.SwitchWorkspace(idle, targetBucket)
            return
        }
        executeMove(idle, targetBucket, stopRunningFirst = false)
    }

    SessionManagementContent(
        allBuckets = allBuckets,
        filteredBuckets = filteredBuckets,
        scopeFilter = scopeFilter,
        onScopeFilterChange = viewModel::setScopeFilter,
        searchQuery = searchQuery,
        onSearchQueryChange = viewModel::updateSearchQuery,
        messageHits = messageHits,
        messageCounts = messageCounts,
        subSessionsByParent = subSessionsByParent,
        activeOrQueuedIds = activeOrQueuedIds,
        selection = selection,
        onOpenDetail = { sessionId ->
            viewModel.openSessionDetail(sessionId)
            onOpenDetail(sessionId)
        },
        onLongClickSession = { session, bucket ->
            menuSession = session to bucket
        },
        onBatchMove = { pendingMoveIds = selection.selectedKeys.toSet() },
        onBatchDelete = {
            val deletable = selection.selectedKeys.filterNot { it in activeOrQueuedIds }.toSet()
            if (deletable.isEmpty()) {
                Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
            } else {
                pendingDeleteIds = deletable
            }
        }
    )

    menuSession?.let { (session, bucket) ->
        ManagedSessionActionSheet(
            session = session,
            bucket = bucket,
            isBusy = session.id in activeOrQueuedIds,
            canMove = allBuckets.size > 1,
            onViewContent = {
                menuSession = null
                viewModel.openSessionDetail(session.id)
                onOpenDetail(session.id)
            },
            onOpenInChat = if (bucket.workspace != null && bucket.isAvailable) {
                {
                    val targetWs = bucket.workspace
                    menuSession = null
                    if (viewModel.needsSwitchConfirmation(targetWs)) {
                        pendingConfirmMove = PendingConfirmMove.OpenInChat(targetWs, session.id)
                    } else {
                        onOpenInChat(targetWs, session.id)
                    }
                }
            } else null,
            onMoveToWorkspace = {
                menuSession = null
                if (session.id in activeOrQueuedIds) {
                    Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
                } else {
                    pendingMoveIds = setOf(session.id)
                }
            },
            onTogglePin = {
                menuSession = null
                viewModel.togglePinSession(session)
            },
            onRename = {
                menuSession = null
                pendingRenameSession = session
            },
            onExport = {
                menuSession = null
                pendingExportSessionId = session.id
                val safeTitle = session.title.replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
                exportLauncher.launch("aicode-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
            },
            onBatchSelect = {
                menuSession = null
                selection.enterWith(session.id)
            },
            onDelete = {
                menuSession = null
                if (session.id in activeOrQueuedIds) {
                    Toast.makeText(context, runningBlockedText, Toast.LENGTH_SHORT).show()
                } else {
                    pendingDeleteIds = setOf(session.id)
                }
            },
            onDismiss = { menuSession = null }
        )
    }

    pendingMoveIds?.let { ids ->
        val sourceKeys = ids.mapNotNull(bucketKeysBySession::get).toSet()
        TargetWorkspacePickerSheet(
            buckets = allBuckets,
            disabledKeys = if (sourceKeys.size == 1) sourceKeys else emptySet(),
            onSelectBucket = { targetBucket ->
                pendingMoveIds = null
                if (selection.isActive) selection.exit()
                requestMove(ids, targetBucket)
            },
            onDismiss = { pendingMoveIds = null }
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
                            confirm.sessionIds.size,
                            confirm.targetBucket.name
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingConfirmMove = null
                        if (viewModel.moveNeedsSwitchConfirmation(confirm.sessionIds, confirm.targetBucket)) {
                            pendingConfirmMove = PendingConfirmMove.SwitchWorkspace(confirm.sessionIds, confirm.targetBucket)
                        } else {
                            executeMove(confirm.sessionIds, confirm.targetBucket, stopRunningFirst = false)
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
                        executeMove(confirm.sessionIds, confirm.targetBucket, stopRunningFirst = true)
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

    pendingDeleteIds?.let { ids ->
        val title = if (ids.size == 1) {
            allRootSessions[ids.first()]?.title.orEmpty()
        } else ""
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = null },
            title = {
                Text(
                    stringResource(
                        if (ids.size == 1) R.string.chat_delete_session else R.string.chat_batch_delete_title
                    )
                )
            },
            text = {
                Text(
                    if (ids.size == 1) {
                        stringResource(R.string.chat_delete_session_confirm, title)
                    } else {
                        stringResource(R.string.chat_batch_delete_confirm, ids.size)
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteIds = null
                    if (selection.isActive) selection.exit()
                    viewModel.deleteSessions(ids) {
                        onSessionsMutated()
                    }
                }) {
                    Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteIds = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    pendingRenameSession?.let { session ->
        var renameText by remember(session.id) { mutableStateOf(session.title) }
        AlertDialog(
            onDismissRequest = { pendingRenameSession = null },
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
                        pendingRenameSession = null
                    },
                    enabled = renameText.isNotBlank() && renameText.trim() != session.title
                ) { Text(stringResource(R.string.common_rename)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameSession = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}
