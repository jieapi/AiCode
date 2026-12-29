package com.aicode.feature.agent.presentation.sessionmgmt.component

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.FloatingSelectionBar
import com.aicode.core.ui.ListSelectionState
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.SegmentedTabs
import com.aicode.core.ui.SelectionActionButton
import com.aicode.core.ui.SelectionActionDangerButton
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.sessionmgmt.SessionMessageSearchHit
import com.aicode.feature.agent.presentation.sessionmgmt.SessionScopeFilter
import com.aicode.feature.agent.presentation.sessionmgmt.WorkspaceBucket
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.X
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.aicode.core.ui.AppIcon

@Composable
internal fun SessionManagementContent(
    allBuckets: List<WorkspaceBucket>,
    filteredBuckets: List<WorkspaceBucket>,
    scopeFilter: SessionScopeFilter,
    onScopeFilterChange: (SessionScopeFilter) -> Unit,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    messageHits: List<SessionMessageSearchHit>,
    messageCounts: Map<String, Int>,
    subSessionsByParent: Map<String, List<ChatSession>>,
    activeOrQueuedIds: Set<String>,
    selection: ListSelectionState,
    onOpenDetail: (String) -> Unit,
    onLongClickSession: (ChatSession, WorkspaceBucket) -> Unit,
    onBatchMove: () -> Unit,
    onBatchDelete: () -> Unit
) {
    var collapsedKeys by rememberSaveable(
        stateSaver = listSaver<Set<String>, String>(
            save = { it.toList() },
            restore = { it.toSet() }
        )
    ) { mutableStateOf(emptySet<String>()) }
    val navBottom = rememberNavigationBarBottomInset()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.lg)
    ) {
        Spacer(Modifier.height(Spacing.xs))
        ModelSearchField(
            query = searchQuery,
            onQueryChange = onSearchQueryChange,
            placeholder = stringResource(R.string.session_mgmt_search_hint),
            trailing = if (searchQuery.isEmpty()) null else {
                {
                    IconButton(onClick = { onSearchQueryChange("") }, modifier = Modifier.size(24.dp)) {
                        AppIcon(
                            imageVector = FeatherIcons.X,
                            contentDescription = stringResource(R.string.chat_search_clear),
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        )
        Spacer(Modifier.height(Spacing.sm))
        SegmentedTabs(
            selected = scopeFilter.ordinal,
            labels = listOf(
                stringResource(R.string.session_mgmt_filter_all),
                stringResource(R.string.session_mgmt_filter_current_env),
                stringResource(R.string.session_mgmt_filter_remote_offline)
            ),
            onSelect = { index ->
                onScopeFilterChange(SessionScopeFilter.entries[index])
            }
        )
        Spacer(Modifier.height(Spacing.xs))

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val hasResults = filteredBuckets.isNotEmpty() || (searchQuery.isNotBlank() && messageHits.isNotEmpty())
            if (!hasResults) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(
                            if (searchQuery.isNotBlank()) R.string.chat_search_no_result
                            else R.string.session_mgmt_empty
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = Spacing.xs,
                        bottom = (if (selection.isActive) 88.dp else Spacing.xl) + navBottom
                    )
                ) {
                    filteredBuckets.forEach { bucket ->
                        val expanded = bucket.key !in collapsedKeys
                        item(key = "mgmt-hdr-${bucket.key}", contentType = "bucket-header") {
                            WorkspaceBucketHeader(
                                bucket = bucket,
                                expanded = expanded,
                                onToggleExpand = {
                                    collapsedKeys = if (expanded) collapsedKeys + bucket.key else collapsedKeys - bucket.key
                                }
                            )
                        }

                        if (expanded) {
                            if (bucket.sessions.isEmpty()) {
                                item(key = "mgmt-empty-${bucket.key}", contentType = "bucket-empty") {
                                    Surface(
                                        shape = RoundedCornerShape(Radius.mdLarge),
                                        color = MaterialTheme.semanticColors.cardSurface.copy(alpha = 0.6f),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.chat_no_sessions_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.md)
                                        )
                                    }
                                }
                            } else {
                                itemsIndexed(
                                    items = bucket.sessions,
                                    key = { _, s -> s.id },
                                    contentType = { _, _ -> "session" }
                                ) { _, session ->
                                    val isBusy = session.id in activeOrQueuedIds
                                    val subCount = subSessionsByParent[session.id]?.size ?: 0
                                    val msgCount = messageCounts[session.id] ?: 0
                                    Box(modifier = Modifier.padding(top = Spacing.xs)) {
                                        ManagedSessionCard(
                                            session = session,
                                            messageCount = msgCount,
                                            subAgentCount = subCount,
                                            isBusy = isBusy,
                                            selectionMode = selection.isActive,
                                            checked = selection.isSelected(session.id),
                                            onClick = {
                                                if (selection.isActive) selection.toggle(session.id)
                                                else onOpenDetail(session.id)
                                            },
                                            onLongClick = {
                                                if (selection.isActive) selection.toggle(session.id)
                                                else onLongClickSession(session, bucket)
                                            },
                                            onCheckedChange = { selection.toggle(session.id) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (searchQuery.isNotBlank() && messageHits.isNotEmpty()) {
                        item(key = "msg-hits-header") {
                            SettingsGroupHeader(text = stringResource(R.string.session_mgmt_message_hits_header))
                        }
                        items(messageHits, key = { "hit-${it.messageId}" }) { hit ->
                            MessageSearchHitCard(
                                hit = hit,
                                query = searchQuery,
                                onClick = { onOpenDetail(hit.sessionId) }
                            )
                            Spacer(Modifier.height(Spacing.xs))
                        }
                    }
                }
            }

            val selectableSet = remember(filteredBuckets, activeOrQueuedIds) {
                filteredBuckets.flatMap { it.sessions }.filterNot { it.id in activeOrQueuedIds }.map { it.id }
            }
            val allSelected = selectableSet.isNotEmpty() && selectableSet.all { selection.isSelected(it) }
            FloatingSelectionBar(
                visible = selection.isActive,
                selectedCount = selection.selectedCount,
                allSelected = allSelected,
                onToggleSelectAll = {
                    if (allSelected) selection.clear() else selection.replaceAll(selectableSet)
                },
                onExit = { selection.exit() },
                showCloseButton = true,
                selectedCountText = stringResource(R.string.chat_sessions_selected_count, selection.selectedCount),
                selectAllText = stringResource(
                    if (allSelected) R.string.provider_models_deselect_all else R.string.provider_models_select_all
                ),
                outerPadding = PaddingValues(bottom = Spacing.xs),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                if (allBuckets.size > 1) {
                    SelectionActionButton(
                        text = stringResource(R.string.chat_batch_move),
                        enabled = selection.selectedCount > 0,
                        onClick = onBatchMove
                    )
                }
                SelectionActionDangerButton(
                    text = stringResource(R.string.common_batch_delete),
                    enabled = selection.selectedCount > 0,
                    onClick = onBatchDelete
                )
            }
        }
    }
}

@Composable
private fun WorkspaceBucketHeader(
    bucket: WorkspaceBucket,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(Radius.mdLarge)
    val bgColor = if (bucket.isCurrent) MaterialTheme.semanticColors.mutedSurface else Color.Transparent
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = Spacing.md, bottom = 2.dp)
            .clip(shape)
            .background(bgColor)
            .clickable(onClick = onToggleExpand)
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIcon(
                imageVector = iconForBucketSource(bucket.source),
                contentDescription = null,
                tint = if (bucket.isCurrent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = bucket.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (bucket.isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(Spacing.xs))
            SourceTagChip(bucket = bucket)
            Spacer(Modifier.width(Spacing.xs))
            Text(
                text = bucket.sessions.size.toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(4.dp))
            AppIcon(
                imageVector = if (expanded) FeatherIcons.ChevronDown else FeatherIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
        }
        Text(
            text = bucket.path,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 24.dp, top = 2.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ManagedSessionCard(
    session: ChatSession,
    messageCount: Int,
    subAgentCount: Int,
    isBusy: Boolean,
    selectionMode: Boolean,
    checked: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCheckedChange: () -> Unit
) {
    val dateFormat = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    Surface(
        shape = RoundedCornerShape(Radius.mdLarge),
        color = if (session.isPinned) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        } else {
            MaterialTheme.semanticColors.cardSurface
        },
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.mdLarge))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = Spacing.md, vertical = Spacing.sm + 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                    Checkbox(
                        checked = checked,
                        enabled = !isBusy,
                        onCheckedChange = { onCheckedChange() },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MaterialTheme.colorScheme.primary,
                            uncheckedColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    )
                }
                Spacer(Modifier.width(Spacing.sm))
            }
            if (isBusy) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.semanticColors.success)
                )
                Spacer(Modifier.width(Spacing.sm))
            } else if (session.isPinned) {
                AppIcon(
                    imageVector = Icons.Outlined.PushPin,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val meta = buildString {
                    append(stringResource(R.string.session_mgmt_msg_count, messageCount))
                    if (subAgentCount > 0) {
                        append(" · ")
                        append(stringResource(R.string.session_mgmt_subagent_count, subAgentCount))
                    }
                    append(" · ")
                    append(dateFormat.format(Date(session.updatedAt)))
                    if (isBusy) {
                        append(" · ")
                        append(stringResource(R.string.session_mgmt_running_tag))
                    }
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = if (isBusy) MaterialTheme.semanticColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun MessageSearchHitCard(
    hit: SessionMessageSearchHit,
    query: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(Radius.mdLarge),
        color = MaterialTheme.semanticColors.cardSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.mdLarge))
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = hit.workspaceName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 110.dp)
                )
                Text(
                    text = "·",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = hit.sessionTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = highlightSearchSnippet(
                    snippet = hit.snippet,
                    query = query,
                    highlight = SpanStyle(
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun highlightSearchSnippet(snippet: String, query: String, highlight: SpanStyle): AnnotatedString =
    buildAnnotatedString {
        append(snippet)
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@buildAnnotatedString
        var start = 0
        while (true) {
            val index = snippet.indexOf(trimmed, start, ignoreCase = true)
            if (index < 0) break
            addStyle(highlight, index, index + trimmed.length)
            start = index + trimmed.length
        }
    }
