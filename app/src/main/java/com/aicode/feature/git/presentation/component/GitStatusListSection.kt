package com.aicode.feature.git.presentation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.core.ui.SectionHeader
import com.aicode.feature.git.domain.model.GitFileChange
import com.aicode.feature.git.domain.model.GitStatus
import com.aicode.core.ui.SettingsDivider
import compose.icons.FeatherIcons
import compose.icons.feathericons.GitBranch
import compose.icons.feathericons.Minus
import compose.icons.feathericons.Plus
import com.aicode.core.ui.AppIcon

/** 状态列表区域的 git 操作回调。 */
internal class StatusListActions(
    val onStage: (String) -> Unit,
    val onUnstage: (String) -> Unit,
    val onStageAll: () -> Unit,
    val onCommit: () -> Unit,
    val onPull: () -> Unit,
    val onPush: () -> Unit,
    val onStashOpen: () -> Unit,
    val onFileDiff: (String) -> Unit,
    val onStagedFileDiff: (String) -> Unit,
    val onUntrackedDiff: (String) -> Unit,
    val onToggleUntrackedDir: (String) -> Unit
)

/** 状态列表区域向外抛出的 UI 事件：打开文件菜单、请求确认弹窗。 */
internal class StatusListEvents(
    val onLongPressConflicted: (GitFileChange) -> Unit,
    val onLongPressStaged: (GitFileChange) -> Unit,
    val onLongPressUnstaged: (GitFileChange) -> Unit,
    val onLongPressUntrackedFile: (String) -> Unit,
    val onLongPressUntrackedDir: (String) -> Unit,
    val onRequestUnstageAll: () -> Unit,
    val onRequestRevertAll: () -> Unit,
    val onRequestAbortMerge: () -> Unit
)

/** 状态列表区域：概览、提交入口、次级操作与三个文件分组。 */
@Composable
internal fun StatusListSection(
    status: GitStatus?,
    clean: Boolean,
    busy: Boolean,
    hasRemote: Boolean,
    hasIdentity: Boolean,
    untrackedDirFiles: Map<String, List<String>>,
    untrackedDirLoading: String?,
    listState: LazyListState,
    actions: StatusListActions,
    events: StatusListEvents
) {
    val s = status
    val hasChanges = !clean

    // 状态页可能包含上千个文件行：外层必须是懒加载列表，否则首帧会一次性组合全部行把主线程卡死。
    // 分组卡片外观靠逐行拼接实现（见 [FileGroupRow]），未跟踪目录的子文件展平进主列表——
    // LazyColumn 内嵌纵向 LazyColumn 会因无限高约束直接抛异常。
    val navBottom = rememberNavigationBarBottomInset()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = 70.dp + navBottom)
    ) {
        item(key = "overview") { StatusOverview(status = s, clean = clean) }

        // 主操作：提交。有已暂存改动且已配置署名才可用。
        val commitEnabled = !busy && (s?.staged?.isNotEmpty() == true) && hasIdentity
        item(key = "commit") {
            CommitPanel(commitEnabled = commitEnabled, hasIdentity = hasIdentity, onCommit = actions.onCommit)
        }

        // 次级操作：暂存全部 / 储藏 / 拉取 / 推送。
        item(key = "actions") {
            StatusActionsRow(
                busy = busy,
                hasRemote = hasRemote,
                hasChanges = hasChanges,
                onStageAll = actions.onStageAll,
                onStashOpen = actions.onStashOpen,
                onPull = actions.onPull,
                onPush = actions.onPush
            )
        }

        val ss = s
        if (ss == null || clean) {
            item(key = "clean") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 96.dp, bottom = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.git_status_clean),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            // 存在冲突时高亮提示并列出冲突文件
            if (ss.conflicted.isNotEmpty()) {
                item(key = "conflicted-header") {
                    GroupHeaderWithAction(
                        title = stringResource(R.string.git_conflicted_count, ss.conflicted.size),
                        actionLabel = if (ss.isMerging) stringResource(R.string.git_action_abort_merge) else "",
                        actionEnabled = !busy,
                        onAction = { events.onRequestAbortMerge() }
                    )
                }
                itemsIndexed(ss.conflicted, key = { _, f -> "conflicted:${f.path}" }) { index, f ->
                    FileGroupRow(index = index, count = ss.conflicted.size) {
                        FileRow(
                            file = f,
                            actionIcon = FeatherIcons.Plus,
                            actionDesc = stringResource(R.string.git_stage),
                            onAction = { actions.onStage(f.path) },
                            enabled = !busy,
                            onClick = { actions.onFileDiff(f.path) },
                            onLongClick = { events.onLongPressConflicted(f) }
                        )
                    }
                }
            } else if (ss.isMerging) {
                item(key = "merging-banner") {
                    Surface(
                        color = MaterialTheme.semanticColors.warning.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(Radius.mdLarge),
                        border = BorderStroke(1.dp, MaterialTheme.semanticColors.warning.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth().padding(top = Spacing.md)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.git_merge_pending_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.semanticColors.warning
                                )
                                Text(
                                    stringResource(R.string.git_merge_pending_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = { events.onRequestAbortMerge() }, enabled = !busy) {
                                Text(stringResource(R.string.git_action_abort_merge), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            if (ss.staged.isNotEmpty()) {
                item(key = "staged-header") {
                    GroupHeaderWithAction(
                        title = stringResource(R.string.git_staged_count, ss.staged.size),
                        actionLabel = stringResource(R.string.git_action_unstage_all),
                        actionEnabled = !busy,
                        onAction = { events.onRequestUnstageAll() }
                    )
                }
                itemsIndexed(ss.staged, key = { _, f -> "staged:${f.path}" }) { index, f ->
                    FileGroupRow(index = index, count = ss.staged.size) {
                        FileRow(
                            file = f,
                            actionIcon = FeatherIcons.Minus,
                            actionDesc = stringResource(R.string.git_unstage),
                            onAction = { actions.onUnstage(f.path) },
                            enabled = !busy,
                            onClick = { actions.onStagedFileDiff(f.path) },
                            onLongClick = { events.onLongPressStaged(f) }
                        )
                    }
                }
            }
            if (ss.unstaged.isNotEmpty()) {
                item(key = "unstaged-header") {
                    GroupHeaderWithAction(
                        title = stringResource(R.string.git_modified_count, ss.unstaged.size),
                        actionLabel = stringResource(R.string.git_action_revert_all),
                        actionEnabled = !busy,
                        onAction = { events.onRequestRevertAll() }
                    )
                }
                itemsIndexed(ss.unstaged, key = { _, f -> "unstaged:${f.path}" }) { index, f ->
                    FileGroupRow(index = index, count = ss.unstaged.size) {
                        FileRow(
                            file = f,
                            actionIcon = FeatherIcons.Plus,
                            actionDesc = stringResource(R.string.git_stage),
                            onAction = { actions.onStage(f.path) },
                            enabled = !busy,
                            onClick = { actions.onFileDiff(f.path) },
                            onLongClick = { events.onLongPressUnstaged(f) }
                        )
                    }
                }
            }
            if (ss.untracked.isNotEmpty()) {
                // 未跟踪项展平：目录行 + 展开后的子文件行，整组共用一张卡片（按首/中/末行取圆角）。
                val untrackedItems = buildList {
                    ss.untracked.forEach { path ->
                        if (path.endsWith("/")) {
                            add(UntrackedItem.Dir(path))
                            untrackedDirFiles[path]?.forEach { child -> add(UntrackedItem.Child(child, indent = true)) }
                        } else {
                            add(UntrackedItem.Child(path, indent = false))
                        }
                    }
                }
                item(key = "untracked-header") {
                    SectionHeader(stringResource(R.string.git_untracked_count, ss.untracked.size))
                }
                itemsIndexed(
                    untrackedItems,
                    key = { _, item ->
                        when (item) {
                            is UntrackedItem.Dir -> "untracked-dir:${item.path}"
                            is UntrackedItem.Child -> "untracked-file:${item.path}"
                        }
                    }
                ) { index, item ->
                    FileGroupRow(index = index, count = untrackedItems.size) {
                        when (item) {
                            is UntrackedItem.Dir -> {
                                val children = untrackedDirFiles[item.path]
                                UntrackedDirRow(
                                    path = item.path,
                                    childCount = children?.size,
                                    expanded = children != null,
                                    loading = untrackedDirLoading == item.path,
                                    enabled = !busy,
                                    onClick = { actions.onToggleUntrackedDir(item.path) },
                                    onLongClick = { events.onLongPressUntrackedDir(item.path) },
                                    onStage = { actions.onStage(item.path) }
                                )
                            }
                            is UntrackedItem.Child -> FileRow(
                                file = GitFileChange(item.path, "?", staged = false),
                                actionIcon = FeatherIcons.Plus,
                                actionDesc = stringResource(R.string.git_stage),
                                onAction = { actions.onStage(item.path) },
                                enabled = !busy,
                                indent = if (item.indent) Spacing.lg else 0.dp,
                                onClick = { actions.onUntrackedDiff(item.path) },
                                onLongClick = { events.onLongPressUntrackedFile(item.path) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusOverview(status: GitStatus?, clean: Boolean) {
    val staged = status?.staged?.size ?: 0
    val modified = status?.unstaged?.size ?: 0
    val untracked = status?.untracked?.size ?: 0

    Surface(
        color = MaterialTheme.semanticColors.cardSurface,
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(
                    FeatherIcons.GitBranch,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(Spacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (clean) stringResource(R.string.git_clean) else stringResource(R.string.git_has_changes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = status?.branch ?: stringResource(R.string.git_no_branch),
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (status?.isDetached == true) {
                        Text(
                            text = stringResource(R.string.git_detached_head_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (status?.upstream != null) {
                        Text(
                            text = stringResource(R.string.git_tracking_branch, status.upstream),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (status != null) {
                        Text(
                            text = stringResource(R.string.git_no_upstream),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (status != null && (status.ahead > 0 || status.behind > 0)) {
                    Spacer(Modifier.width(Spacing.sm))
                    SyncPill(ahead = status.ahead, behind = status.behind)
                }
            }

            Spacer(Modifier.height(Spacing.md))

            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (status != null && status.conflicted.isNotEmpty()) {
                    StatusMetric(stringResource(R.string.git_conflicted_count, "").trim(), status.conflicted.size, MaterialTheme.colorScheme.error, Modifier.weight(1f))
                }
                StatusMetric(stringResource(R.string.git_staged_label), staged, MaterialTheme.semanticColors.success, Modifier.weight(1f))
                StatusMetric(stringResource(R.string.git_modified_label), modified, MaterialTheme.semanticColors.warning, Modifier.weight(1f))
                StatusMetric(stringResource(R.string.git_untracked_label), untracked, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
            }
        }
    }
}

/** 领先/落后远程的同步状态胶囊。 */
@Composable
private fun SyncPill(ahead: Int, behind: Int) {
    Surface(
        color = MaterialTheme.semanticColors.mutedSurface,
        shape = RoundedCornerShape(Radius.pill)
    ) {
        Text(
            text = buildString {
                if (ahead > 0) append(stringResource(R.string.git_ahead_count, ahead))
                if (behind > 0) {
                    if (isNotEmpty()) append("  ")
                    append(stringResource(R.string.git_behind_count, behind))
                }
            },
            style = MaterialTheme.typography.labelMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs)
        )
    }
}

/** 分组小标题 + 右侧操作（已暂存组的「全部取消暂存」）。 */
@Composable
private fun GroupHeaderWithAction(
    title: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.md, top = Spacing.lg, end = Spacing.sm, bottom = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            fontWeight = FontWeight.Normal,
            color = MaterialTheme.semanticColors.subtleText,
            modifier = Modifier.weight(1f)
        )
        TextButton(
            onClick = onAction,
            enabled = actionEnabled,
            contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 4.dp)
        ) {
            Text(actionLabel, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/**
 * 懒加载列表中的分组行：把多行拼成一张卡片——首/末行保留圆角、中间行直角，非首行顶部补分隔线。
 * 观感与 [com.aicode.core.ui.SettingsGroup] 一致，但每行是独立
 * LazyColumn item，组内上千行时也只组合可见部分。
 */
@Composable
private fun FileGroupRow(
    index: Int,
    count: Int,
    content: @Composable () -> Unit
) {
    val shape = when {
        count <= 1 -> RoundedCornerShape(Radius.lg)
        index == 0 -> RoundedCornerShape(topStart = Radius.lg, topEnd = Radius.lg)
        index == count - 1 -> RoundedCornerShape(bottomStart = Radius.lg, bottomEnd = Radius.lg)
        else -> RectangleShape
    }
    Surface(
        color = MaterialTheme.semanticColors.cardSurface,
        shape = shape,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            if (index > 0) SettingsDivider()
            content()
        }
    }
}

/** 分组内文件行：状态徽标 + 文件名/目录 + 行尾暂存操作；点击看差异，长按开操作菜单。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    file: GitFileChange,
    actionIcon: ImageVector,
    actionDesc: String,
    onAction: () -> Unit,
    enabled: Boolean,
    indent: Dp = 0.dp,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null
) {
    val fileName = file.path.substringAfterLast('/')
    val directory = file.path.substringBeforeLast('/', missingDelimiterValue = "")

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let {
                if (onClick == null && onLongClick == null) it
                else it.combinedClickable(
                    onClick = { onClick?.invoke() },
                    onLongClick = onLongClick
                )
            }
            .padding(start = Spacing.lg + indent, end = Spacing.lg, top = Spacing.sm, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusChip(file.statusCode)
        Spacer(Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (directory.isNotEmpty()) {
                Text(
                    text = directory,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(Spacing.sm))
        IconButton(onClick = onAction, enabled = enabled) {
            AppIcon(
                actionIcon,
                contentDescription = actionDesc,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 未跟踪目录行（`git status` 把新目录折叠成 `dir/` 一行）：点击展开/收起其中的未跟踪文件，
 * 长按开操作菜单，行尾「+」暂存整个目录。[childCount] 为 null 表示尚未展开，此时箭头左侧不显示数量。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UntrackedDirRow(
    path: String,
    childCount: Int?,
    expanded: Boolean,
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onStage: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusChip("?")
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = path,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(Spacing.sm))
        if (loading) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        } else {
            if (childCount != null) {
                Text(
                    text = childCount.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            ExpandableChevronIcon(
                expanded = expanded,
                style = ChevronRotationStyle.RIGHT_DOWN,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                size = 16.dp
            )
        }
        IconButton(onClick = onStage, enabled = enabled) {
            AppIcon(
                FeatherIcons.Plus,
                contentDescription = stringResource(R.string.git_stage),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 状态页未跟踪分组的展平项：目录行，或（展开目录后的）子文件行。[indent] 控制子文件缩进。 */
private sealed interface UntrackedItem {
    val path: String
    data class Dir(override val path: String) : UntrackedItem
    data class Child(override val path: String, val indent: Boolean) : UntrackedItem
}
