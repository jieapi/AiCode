package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.SettingsDivider
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.ExternalSessionUiMapper
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.domain.session.external.ExternalSessionGroup
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.presentation.ChatSearchHit
import com.aicode.feature.agent.presentation.ChatSearchState
import com.aicode.feature.agent.presentation.WorkspaceSessionGroup
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.workspace.domain.model.WorkspaceSidebarPreferences
import com.aicode.feature.workspace.presentation.component.WorkspaceSidebarDialog
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import androidx.compose.ui.res.stringResource
import com.aicode.R
import compose.icons.FeatherIcons
import compose.icons.feathericons.MessageSquare
import kotlinx.coroutines.CancellationException
import sh.calvin.reorderable.DragGestureDetector
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** Tab0 会话列表的渲染参数：工作区分组、外部会话源、选择态、滚动状态与回调。 */
internal class SessionListTabState(
    val workspaceGroups: List<WorkspaceSessionGroup>,
    val sidebarPreferences: WorkspaceSidebarPreferences,
    val currentWorkspaceRef: WorkspaceRef?,
    val sessionsLoading: Boolean,
    val externalSessionGroups: List<ExternalSessionGroup>,
    val currentExternalSessionId: String?,
    val onSelectExternalSession: (ExternalSessionSummary) -> Unit,
    val onLongClickExternalSession: (ExternalSessionSummary) -> Unit,
    val currentSessionId: String?,
    val agentStates: Map<String, AgentUIState>,
    val awaitingPermissionSessionIds: Set<String>,
    val subSessionsByParent: Map<String, List<ChatSession>>,
    val listState: LazyListState,
    val searchQuery: String,
    val searchState: ChatSearchState,
    val selectionMode: Boolean,
    val selectedSessionIds: List<String>,
    val onToggleSelectSession: (ChatSession) -> Unit,
    val onSelect: (ChatSession) -> Unit,
    val onNewSessionInWorkspace: (WorkspaceSessionGroup) -> Unit,
    val onWorkspaceDialog: (WorkspaceSidebarDialog) -> Unit,
    val onWorkspacesCollapsedChange: (List<WorkspaceRef>, Boolean) -> Unit,
    val onWorkspaceOrderChange: (List<WorkspaceRef>) -> Unit,
    val onLongClick: (ChatSession) -> Unit,
    val onOpenSearchHit: (ChatSearchHit) -> Unit,
)

/**
 * Tab0：会话列表。搜索词非空时列表区切换为跨会话搜索结果。
 */
@Composable
internal fun SessionListTab(state: SessionListTabState) {
    if (state.searchQuery.isBlank()) {
        SessionListContent(state)
    } else {
        ChatSearchResults(state = state.searchState, onOpenHit = state.onOpenSearchHit)
    }
}

/**
 * Tab0 的会话列表本体：按当前执行后端的工作区分组，组头可折叠；展开/折叠不切区。
 */
@Composable
private fun SessionListContent(state: SessionListTabState) {
    if (state.sessionsLoading && state.workspaceGroups.isEmpty() && state.externalSessionGroups.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(24.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    if (state.workspaceGroups.isEmpty() && state.externalSessionGroups.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                stringResource(R.string.chat_no_sessions_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.md)
            )
        }
        return
    }
    var expandedIds by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet<String>()) }
    var collapsedExternalGroups by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet<String>()) }
    val groupsByRef = remember(state.workspaceGroups) { state.workspaceGroups.associateBy { it.ref } }
    val rowsByRef = remember(state.workspaceGroups) {
        state.workspaceGroups.associate { group -> group.ref to mergedSessionRows(group) }
    }
    val refs = remember(groupsByRef) { groupsByRef.keys.toList() }
    val headerRefs = remember(refs) { refs.associateBy(::workspaceHeaderKey) }
    val savedOrder = remember(refs, state.sidebarPreferences.order, state.sidebarPreferences.backendInstanceId) {
        state.sidebarPreferences.orderedRefs(refs)
    }
    var dragOrder by remember(refs) { mutableStateOf<List<WorkspaceRef>?>(null) }
    var pendingOrder by remember(refs) { mutableStateOf<List<WorkspaceRef>?>(null) }
    var locallyCollapsed by remember { mutableStateOf(emptySet<WorkspaceRef>()) }
    val shownOrder = pendingOrder ?: savedOrder
    val orderedRefs = dragOrder ?: shownOrder
    val expandedRefs = refs.filterNot { it in locallyCollapsed || state.sidebarPreferences.isCollapsed(it) }
    LaunchedEffect(savedOrder, pendingOrder) {
        if (pendingOrder == savedOrder) pendingOrder = null
    }
    LaunchedEffect(refs, state.sidebarPreferences, locallyCollapsed) {
        locallyCollapsed = locallyCollapsed.filterTo(mutableSetOf()) {
            it in refs && !state.sidebarPreferences.isCollapsed(it)
        }
    }
    val reorderableState = rememberReorderableLazyListState(state.listState) { from, to ->
        val order = dragOrder ?: return@rememberReorderableLazyListState
        val source = (from.key as? String)?.let(headerRefs::get) ?: return@rememberReorderableLazyListState
        val target = (to.key as? String)?.let(headerRefs::get) ?: return@rememberReorderableLazyListState
        val fromIndex = order.indexOf(source)
        val toIndex = order.indexOf(target)
        if (fromIndex >= 0 && toIndex >= 0 && fromIndex != toIndex) {
            dragOrder = order.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        }
    }
    val haptics = LocalHapticFeedback.current
    val externalRowCount = state.externalSessionGroups.sumOf { group ->
        1 + if ("external:${group.pluginId}" in collapsedExternalGroups) 0 else group.sessions.size
    }
    val latestCollapse by rememberUpdatedState<(WorkspaceRef) -> Boolean> { ref ->
        val key = workspaceHeaderKey(ref)
        val item = state.listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        val index = shownOrder.indexOf(ref)
        if (item == null || index < 0 || state.selectionMode) {
            false
        } else {
            if (expandedRefs.isNotEmpty()) {
                locallyCollapsed = locallyCollapsed + expandedRefs
                state.listState.requestScrollToItem(externalRowCount + index, -item.offset)
                state.onWorkspacesCollapsedChange(expandedRefs, true)
            }
            true
        }
    }
    val latestCollapsedItemCount by rememberUpdatedState(refs.size + externalRowCount)

    LazyColumn(
        state = state.listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = if (state.selectionMode) 80.dp else 0.dp)
    ) {
        state.externalSessionGroups.forEach { extGroup ->
            val groupKey = "external:${extGroup.pluginId}"
            val expanded = groupKey !in collapsedExternalGroups
            item(key = "group-$groupKey", contentType = "group-header") {
                ExternalSessionGroupHeader(
                    text = extGroup.pluginName.ifBlank { extGroup.pluginId },
                    count = extGroup.sessions.size,
                    expanded = expanded,
                    loading = extGroup.loading,
                    onClick = {
                        collapsedExternalGroups = if (expanded) collapsedExternalGroups + groupKey
                        else collapsedExternalGroups - groupKey
                    }
                )
            }
            if (expanded) {
                itemsIndexed(
                    items = extGroup.sessions,
                    key = { _, extSession -> "ext-${extSession.id}" },
                    contentType = { _, _ -> "session" }
                ) { index, extSession ->
                    Column(modifier = Modifier.padding(start = Spacing.md)) {
                        if (index > 0) SettingsDivider()
                        val extState = state.agentStates[extSession.id]
                        val isExecuting = extSession.running ||
                            extState is AgentUIState.Loading ||
                            extState is AgentUIState.Streaming
                        ChatSessionRow(
                            session = ExternalSessionUiMapper.toChatSession(extSession, stringResource(R.string.storage_untitled_session)),
                            selected = !state.selectionMode && state.currentExternalSessionId == extSession.id,
                            isExecuting = isExecuting,
                            awaitingPermission = extSession.id in state.awaitingPermissionSessionIds,
                            pinned = extSession.isPinned,
                            selectionMode = false,
                            checked = false,
                            onCheckedChange = {},
                            onClick = { state.onSelectExternalSession(extSession) },
                            onLongClick = { state.onLongClickExternalSession(extSession) }
                        )
                    }
                }
            }
        }
        orderedRefs.forEach { ref ->
            val group = groupsByRef.getValue(ref)
            val headerKey = workspaceHeaderKey(ref)
            val collapsed = state.sidebarPreferences.isCollapsed(ref) || ref in locallyCollapsed
            item(key = headerKey, contentType = "workspace-header") {
                ReorderableItem(
                    state = reorderableState,
                    key = headerKey,
                    animateItemModifier = Modifier
                ) { isDragging ->
                    WorkspaceSessionGroupHeader(
                        group = group,
                        displayName = state.sidebarPreferences.alias(ref) ?: group.name,
                        isCurrent = ref == state.currentWorkspaceRef,
                        expanded = !collapsed,
                        modifier = if (isDragging) {
                            val shape = RoundedCornerShape(Radius.mdLarge)
                            Modifier
                                .shadow(Spacing.sm, shape)
                                .background(MaterialTheme.semanticColors.cardSurface, shape)
                        } else Modifier,
                        dragModifier = Modifier.draggableHandle(
                            enabled = !state.selectionMode,
                            dragGestureDetector = remember(headerKey, state.listState) {
                                WorkspaceLongPressDragGestureDetector(
                                    beforeDrag = { latestCollapse(ref) },
                                    layoutReady = {
                                        state.listState.layoutInfo.hasCollapsedWorkspaceLayout(headerKey, latestCollapsedItemCount)
                                    }
                                )
                            },
                            onDragStarted = {
                                dragOrder = shownOrder
                                haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            },
                            onDragStopped = {
                                val dropped = dragOrder
                                if (dropped != null && dropped != shownOrder) {
                                    pendingOrder = dropped
                                    state.onWorkspaceOrderChange(dropped)
                                }
                                dragOrder = null
                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                            }
                        ),
                        onToggle = { state.onWorkspacesCollapsedChange(listOf(ref), !collapsed) },
                        onNewSession = { state.onNewSessionInWorkspace(group) },
                        onMore = { state.onWorkspaceDialog(WorkspaceSidebarDialog.More(ref)) }
                    )
                }
            }
            if (!collapsed) {
                val rows = rowsByRef[group.ref].orEmpty()
                if (rows.isEmpty()) {
                    item(key = "empty-$headerKey", contentType = "group-empty") {
                        Text(
                            text = stringResource(R.string.chat_no_sessions_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.padding(start = Spacing.xl, end = Spacing.lg, bottom = Spacing.sm)
                        )
                    }
                }
                itemsIndexed(
                    items = rows,
                    key = { _, row -> row.listKey },
                    contentType = { _, _ -> "session" }
                ) { index, row ->
                    Column(modifier = Modifier.padding(start = Spacing.md)) {
                        if (index > 0) SettingsDivider()
                        when (row) {
                            is WorkspaceSessionRow.Local -> {
                                val session = row.session
                                val sessionState = state.agentStates[session.id]
                                val isExecuting = sessionState is AgentUIState.Loading || sessionState is AgentUIState.Streaming
                                val subSessions = state.subSessionsByParent[session.id].orEmpty()
                                val expanded = session.id in expandedIds
                                ChatSessionRow(
                                    session = session,
                                    selected = !state.selectionMode && state.currentExternalSessionId == null && session.id == state.currentSessionId,
                                    isExecuting = isExecuting,
                                    awaitingPermission = session.id in state.awaitingPermissionSessionIds,
                                    pinned = session.isPinned,
                                    selectionMode = state.selectionMode,
                                    checked = session.id in state.selectedSessionIds,
                                    onCheckedChange = { state.onToggleSelectSession(session) },
                                    onClick = {
                                        if (state.selectionMode) {
                                            state.onToggleSelectSession(session)
                                        } else {
                                            state.onSelect(session)
                                        }
                                    },
                                    onLongClick = {
                                        if (state.selectionMode) {
                                            state.onToggleSelectSession(session)
                                        } else {
                                            state.onLongClick(session)
                                        }
                                    },
                                    trailing = if (subSessions.isEmpty()) null else {
                                        {
                                            SubAgentExpandToggle(
                                                expanded = expanded,
                                                count = subSessions.size,
                                                onToggle = {
                                                    expandedIds = if (expanded) {
                                                        expandedIds - session.id
                                                    } else {
                                                        expandedIds + session.id
                                                    }
                                                }
                                            )
                                        }
                                    }
                                )
                                AnimatedVisibility(
                                    visible = expanded,
                                    enter = expandVertically(expandFrom = androidx.compose.ui.Alignment.Top) + fadeIn(),
                                    exit = shrinkVertically(shrinkTowards = androidx.compose.ui.Alignment.Top) + fadeOut()
                                ) {
                                    Column {
                                        subSessions.forEach { sub ->
                                            val subState = state.agentStates[sub.id]
                                            Row(modifier = Modifier.padding(start = Spacing.lg)) {
                                                ChatSessionRow(
                                                    session = sub,
                                                    selected = !state.selectionMode && state.currentExternalSessionId == null && sub.id == state.currentSessionId,
                                                    isExecuting = subState is AgentUIState.Loading ||
                                                        subState is AgentUIState.Streaming,
                                                    awaitingPermission = sub.id in state.awaitingPermissionSessionIds,
                                                    pinned = false,
                                                    selectionMode = state.selectionMode,
                                                    checked = sub.id in state.selectedSessionIds,
                                                    onCheckedChange = { state.onToggleSelectSession(sub) },
                                                    onClick = {
                                                        if (state.selectionMode) {
                                                            state.onToggleSelectSession(sub)
                                                        } else {
                                                            state.onSelect(sub)
                                                        }
                                                    },
                                                    onLongClick = {
                                                        if (state.selectionMode) {
                                                            state.onToggleSelectSession(sub)
                                                        } else {
                                                            state.onLongClick(sub)
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            is WorkspaceSessionRow.External -> {
                                val extSession = row.session
                                val extState = state.agentStates[extSession.id]
                                val isExecuting = extSession.running ||
                                    extState is AgentUIState.Loading ||
                                    extState is AgentUIState.Streaming
                                ChatSessionRow(
                                    session = ExternalSessionUiMapper.toChatSession(extSession, stringResource(R.string.storage_untitled_session)),
                                    selected = !state.selectionMode && state.currentExternalSessionId == extSession.id,
                                    isExecuting = isExecuting,
                                    awaitingPermission = extSession.id in state.awaitingPermissionSessionIds,
                                    pinned = extSession.isPinned,
                                    selectionMode = false,
                                    checked = false,
                                    onCheckedChange = {},
                                    onClick = { state.onSelectExternalSession(extSession) },
                                    onLongClick = { state.onLongClickExternalSession(extSession) },
                                    trailing = {
                                        Icon(
                                            FeatherIcons.MessageSquare,
                                            contentDescription = extSession.pluginName,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun workspaceHeaderKey(ref: WorkspaceRef): String = "workspace:${ref.stableKey}"

/** 工作区组内的一行：本地根会话或归属到该工作区的外部会话。 */
private sealed interface WorkspaceSessionRow {
    val pinned: Boolean
    val updatedAt: Long
    val listKey: String

    data class Local(val session: ChatSession) : WorkspaceSessionRow {
        override val pinned get() = session.isPinned
        override val updatedAt get() = session.updatedAt
        override val listKey get() = session.id
    }

    data class External(val session: ExternalSessionSummary) : WorkspaceSessionRow {
        override val pinned get() = session.isPinned
        override val updatedAt get() = session.updatedAt
        override val listKey get() = "ext-${session.id}"
    }
}

/** 工作区组内的行序：两类会话按置顶、更新时间混排，与它们各自既有的排序规则一致。 */
private fun mergedSessionRows(group: WorkspaceSessionGroup): List<WorkspaceSessionRow> =
    (
        group.sessions.map<ChatSession, WorkspaceSessionRow> { WorkspaceSessionRow.Local(it) } +
            group.externalSessions.map<ExternalSessionSummary, WorkspaceSessionRow> { WorkspaceSessionRow.External(it) }
        ).sortedWith(
            compareByDescending<WorkspaceSessionRow> { it.pinned }.thenByDescending { it.updatedAt }
        )

internal fun LazyListLayoutInfo.hasCollapsedWorkspaceLayout(headerKey: String, collapsedItemCount: Int): Boolean =
    totalItemsCount == collapsedItemCount && visibleItemsInfo.any { it.key == headerKey }

private class WorkspaceLongPressDragGestureDetector(
    private val beforeDrag: () -> Boolean,
    private val layoutReady: () -> Boolean
) : DragGestureDetector {
    override suspend fun PointerInputScope.detect(
        onDragStart: (Offset) -> Unit,
        onDragEnd: () -> Unit,
        onDragCancel: () -> Unit,
        onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit
    ) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            if (!beforeDrag()) return@awaitEachGesture
            // 拖拽库会抓取组头的起始坐标，必须等收起后的 LazyColumn 布局生效后才交出手势。
            var started = layoutReady()
            if (started) onDragStart(pressed.position)
            val finished = try {
                drag(pressed.id) { change ->
                    if (started) {
                        onDrag(change, change.positionChange())
                    } else if (layoutReady()) {
                        onDragStart(change.position)
                        started = true
                    }
                    change.consume()
                }
            } catch (e: CancellationException) {
                if (started) onDragCancel()
                throw e
            }
            if (finished) currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
            if (started) {
                if (finished) onDragEnd() else onDragCancel()
            }
        }
    }
}

/** 会话行尾的子代理展开开关：显示数量与箭头，自己消费点击，不触发整行选中。 */
@Composable
private fun SubAgentExpandToggle(
    expanded: Boolean,
    count: Int,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(Radius.pill))
            .clickable(onClick = onToggle)
            .padding(horizontal = Spacing.sm, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ExpandableChevronIcon(
            expanded = expanded,
            style = ChevronRotationStyle.RIGHT_DOWN,
            contentDescription = stringResource(
                if (expanded) R.string.drawer_collapse_subagents else R.string.drawer_expand_subagents
            ),
            size = 16.dp,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
