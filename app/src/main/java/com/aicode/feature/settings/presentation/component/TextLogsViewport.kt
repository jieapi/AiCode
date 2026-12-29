package com.aicode.feature.settings.presentation.component

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.LogLevelColors
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.LogLevelFilter
import com.aicode.feature.settings.presentation.LogSearchMode
import com.aicode.feature.settings.presentation.LogSourceTab
import com.aicode.feature.settings.presentation.LogViewerUiState
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowDown
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.FileText
import compose.icons.feathericons.MessageSquare
import compose.icons.feathericons.Tag
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aicode.core.ui.AppIcon

/** 文本型日志视口（应用日志 & 崩溃追踪共用）。 */
@Composable
internal fun TextLogsViewport(
    state: LogViewerUiState,
    entries: List<GroupedLogEntry>,
    listState: LazyListState,
    query: String,
    searchMode: LogSearchMode,
    wrapLines: Boolean,
    onToggleWrap: () -> Unit,
    onTagClick: (String) -> Unit,
    onLoadEarlier: () -> Unit,
    onRefresh: () -> Unit
) {
    val isAppSource = state.source == LogSourceTab.APP
    val hasActiveFilter = query.isNotBlank() ||
        state.sourceFilter != null ||
        state.filterTag != null ||
        state.levelFilter != LogLevelFilter.ALL
    val navBottom = rememberNavigationBarBottomInset()

    if (entries.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = 72.dp + navBottom),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stringResource(
                    when {
                        hasActiveFilter -> R.string.log_no_match
                        state.source == LogSourceTab.CRASH -> R.string.log_crash_empty
                        else -> R.string.settings_log_no_files
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    val horizontalScrollState = rememberScrollState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copiedIndex by remember { mutableStateOf<Int?>(null) }
    var menuIndex by remember { mutableStateOf<Int?>(null) }
    var detailText by remember { mutableStateOf<String?>(null) }
    var expandedStacks by remember(state.selectedFileName, state.source) { mutableStateOf(setOf<Int>()) }
    var followLatest by remember(state.source) { mutableStateOf(isAppSource) }

    val matchIndices = remember(entries, query, searchMode) {
        if (query.isBlank() || searchMode != LogSearchMode.FIND) emptyList()
        else entries.indices.filter { entries[it].raw.contains(query, ignoreCase = true) }
    }
    var activeMatchPos by remember(matchIndices) {
        mutableIntStateOf((matchIndices.size - 1).coerceAtLeast(0))
    }
    val activeMatchEntryIndex = matchIndices.getOrNull(activeMatchPos)

    LaunchedEffect(activeMatchEntryIndex) {
        if (activeMatchEntryIndex != null) {
            followLatest = false
            listState.animateScrollToItem(activeMatchEntryIndex)
        }
    }

    LaunchedEffect(followLatest, isAppSource, state.selectedFileName, state.sourceFilter, state.filterTag, state.levelFilter) {
        if (followLatest && isAppSource) {
            while (true) {
                delay(3000)
                onRefresh()
            }
        }
    }

    LaunchedEffect(entries.size, state.selectedFileName, state.sourceFilter, state.filterTag, state.levelFilter, followLatest) {
        if (followLatest && entries.isNotEmpty() && searchMode != LogSearchMode.FIND) {
            listState.scrollToItem(entries.lastIndex)
        }
    }

    LaunchedEffect(copiedIndex) {
        if (copiedIndex != null) {
            delay(1500)
            copiedIndex = null
        }
    }

    fun copyLog(text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("log", text)))
        }
    }

    val showScrollTop by remember { derivedStateOf { listState.canScrollBackward } }
    val showScrollBottom by remember { derivedStateOf { listState.canScrollForward } }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ── 卡片内顶部信息栏 ──
            val context = LocalContext.current
            val summary = when {
                query.isNotBlank() && searchMode == LogSearchMode.FILTER ->
                    context.getString(R.string.log_search_results, entries.size)
                state.totalLines > state.shownLines ->
                    context.getString(R.string.log_show_last_lines, state.shownLines, state.totalLines)
                else ->
                    context.getString(R.string.log_show_lines, state.shownLines)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                if (query.isNotBlank() && searchMode == LogSearchMode.FIND) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (matchIndices.isEmpty()) {
                                stringResource(R.string.log_find_no_match)
                            } else {
                                stringResource(R.string.log_find_counter, activeMatchPos + 1, matchIndices.size)
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        IconButton(
                            onClick = {
                                if (matchIndices.isNotEmpty()) {
                                    activeMatchPos = if (activeMatchPos > 0) activeMatchPos - 1 else matchIndices.lastIndex
                                }
                            },
                            enabled = matchIndices.isNotEmpty(),
                            modifier = Modifier.size(24.dp)
                        ) {
                            AppIcon(FeatherIcons.ChevronUp, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                        IconButton(
                            onClick = {
                                if (matchIndices.isNotEmpty()) {
                                    activeMatchPos = if (activeMatchPos < matchIndices.lastIndex) activeMatchPos + 1 else 0
                                }
                            },
                            enabled = matchIndices.isNotEmpty(),
                            modifier = Modifier.size(24.dp)
                        ) {
                            AppIcon(FeatherIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(14.dp))
                        }
                    }
                } else if (state.hasMoreEarlier) {
                    CompactToggleChip(
                        label = "+ ${stringResource(R.string.log_load_earlier)}",
                        active = false,
                        onClick = onLoadEarlier
                    )
                }

                CompactToggleChip(
                    label = stringResource(R.string.log_wrap_lines),
                    active = wrapLines,
                    onClick = onToggleWrap
                )

                if (isAppSource) {
                    CompactToggleChip(
                        label = stringResource(R.string.log_follow_latest),
                        active = followLatest,
                        dotColor = if (followLatest) LogLevelColors.Info else null,
                        onClick = { followLatest = !followLatest }
                    )
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = Spacing.xs, bottom = 76.dp + navBottom)
            ) {
                itemsIndexed(entries) { index, entry ->
                    if (index > 0) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                            modifier = Modifier.padding(horizontal = Spacing.md)
                        )
                    }
                    // 若搜索命中了堆栈内容，自动展开方便定位，否则由用户点开
                    val stackMatched = query.isNotBlank() && entry.stackLines.any {
                        it.contains(query, ignoreCase = true)
                    }
                    val stackExpanded = (entry.id in expandedStacks) || stackMatched
                    GroupedLogItemView(
                        entry = entry,
                        query = query,
                        isActiveFindMatch = index == activeMatchEntryIndex,
                        copied = copiedIndex == index,
                        wrapLines = wrapLines,
                        stackExpanded = stackExpanded,
                        horizontalScrollState = horizontalScrollState,
                        onToggleStack = {
                            expandedStacks = if (entry.id in expandedStacks) {
                                expandedStacks - entry.id
                            } else {
                                expandedStacks + entry.id
                            }
                        },
                        onTagClick = if (isAppSource) onTagClick else null,
                        onClick = {
                            copyLog(entry.raw)
                            copiedIndex = index
                        },
                        onLongClick = { menuIndex = index }
                    )
                }
            }
        }

        // 悬浮置顶 / 置底：抬高避开底部 FloatingTabBar
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = Spacing.md, bottom = 76.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            AnimatedVisibility(visible = showScrollTop, enter = fadeIn(), exit = fadeOut()) {
                FloatingJumpButton(
                    icon = FeatherIcons.ArrowUp,
                    contentDescription = stringResource(R.string.log_scroll_top),
                    onClick = {
                        followLatest = false
                        scope.launch { listState.animateScrollToItem(0) }
                    }
                )
            }
            AnimatedVisibility(visible = showScrollBottom, enter = fadeIn(), exit = fadeOut()) {
                FloatingJumpButton(
                    icon = FeatherIcons.ArrowDown,
                    contentDescription = stringResource(R.string.log_scroll_bottom),
                    onClick = {
                        if (isAppSource) followLatest = true
                        if (entries.isNotEmpty()) {
                            scope.launch { listState.animateScrollToItem(entries.lastIndex) }
                        }
                    }
                )
            }
        }
    }

    menuIndex?.let { index ->
        val entry = entries.getOrNull(index) ?: return@let
        LogLineActionsSheet(
            tag = entry.tag.takeIf { isAppSource },
            hasStack = entry.stackLines.isNotEmpty(),
            onCopyLine = {
                copyLog(entry.firstLineRaw)
                copiedIndex = index
                menuIndex = null
            },
            onCopyWithStack = {
                copyLog(entry.raw)
                copiedIndex = index
                menuIndex = null
            },
            onCopyMessage = {
                copyLog(entry.message)
                copiedIndex = index
                menuIndex = null
            },
            onFilterByTag = entry.tag?.takeIf { isAppSource }?.let { tag ->
                {
                    onTagClick(tag)
                    menuIndex = null
                }
            },
            onViewDetail = {
                detailText = entry.raw
                menuIndex = null
            },
            onDismiss = { menuIndex = null }
        )
    }

    detailText?.let { text ->
        LogDetailDialog(
            text = text,
            onCopy = { copyLog(text) },
            onDismiss = { detailText = null }
        )
    }
}

@Composable
private fun FloatingJumpButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        shadowElevation = 3.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Box(
            modifier = Modifier.size(34.dp),
            contentAlignment = Alignment.Center
        ) {
            AppIcon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * 合并后的完整日志条：
 * - 错误与堆栈共用同一段背景色（无割裂）；
 * - 去掉栈前空占位/细竖线；
 * - 堆栈默认折叠，点击「N 行堆栈」可原地展开/收起。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupedLogItemView(
    entry: GroupedLogEntry,
    query: String,
    isActiveFindMatch: Boolean,
    copied: Boolean,
    wrapLines: Boolean,
    stackExpanded: Boolean,
    horizontalScrollState: ScrollState,
    onToggleStack: () -> Unit,
    onTagClick: ((String) -> Unit)?,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
    val rowBg = when {
        isActiveFindMatch -> MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        entry.level == LogLevel.ERROR -> LogLevelColors.Error.copy(alpha = 0.06f)
        entry.level == LogLevel.WARN -> LogLevelColors.Warn.copy(alpha = 0.04f)
        else -> Color.Transparent
    }
    val stackAccentColor = when (entry.level) {
        LogLevel.ERROR -> LogLevelColors.Error
        LogLevel.WARN -> LogLevelColors.Warn
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = Spacing.md, vertical = 6.dp)
    ) {
        if (entry.level != null) {
            // 头行：等级方标 + 时间 + Tag + 已复制图标
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LogLetterBadge(level = entry.level)
                Spacer(Modifier.width(6.dp))
                if (entry.shortTime != null) {
                    Text(
                        text = entry.shortTime,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                if (entry.tag != null) {
                    Spacer(Modifier.width(6.dp))
                    val tag = entry.tag
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(4.dp))
                            .then(
                                if (onTagClick != null) Modifier.clickable { onTagClick(tag) }
                                else Modifier
                            )
                    ) {
                        Text(
                            text = highlightQueryText(AnnotatedString(tag), query, highlightColor),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (copied) {
                    Spacer(Modifier.width(6.dp))
                    AppIcon(
                        FeatherIcons.Check,
                        contentDescription = stringResource(R.string.log_copied),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        // 正文（标准日志从 24dp 缩进起始；无头续行整段对齐）
        if (entry.message.isNotEmpty()) {
            val startPad = if (entry.level != null) 24.dp else 0.dp
            val msgModifier = Modifier
                .fillMaxWidth()
                .padding(start = startPad, top = if (entry.level != null) 2.dp else 0.dp)
                .then(if (wrapLines) Modifier else Modifier.horizontalScroll(horizontalScrollState))
            Box(modifier = msgModifier) {
                Text(
                    text = highlightQueryText(AnnotatedString(entry.message), query, highlightColor),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = wrapLines,
                    maxLines = if (wrapLines) Int.MAX_VALUE else 1
                )
            }
        }

        // 堆栈折叠切换 + 展开内容（与正文同一底色、同左对齐、无左侧空占位/竖线）
        if (entry.stackLines.isNotEmpty()) {
            val startPad = if (entry.level != null) 24.dp else 0.dp
            Spacer(Modifier.height(4.dp))
            Surface(
                onClick = onToggleStack,
                shape = RoundedCornerShape(6.dp),
                color = stackAccentColor.copy(alpha = 0.10f),
                modifier = Modifier.padding(start = startPad)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    AppIcon(
                        imageVector = if (stackExpanded) FeatherIcons.ChevronDown else FeatherIcons.ChevronRight,
                        contentDescription = null,
                        tint = stackAccentColor,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = stringResource(R.string.log_stack_lines, entry.stackLines.size),
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.Medium,
                        color = stackAccentColor
                    )
                }
            }

            if (stackExpanded) {
                val stackText = remember(entry.stackLines) { entry.stackLines.joinToString("\n") }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = startPad, top = 4.dp)
                        .then(if (wrapLines) Modifier else Modifier.horizontalScroll(horizontalScrollState))
                ) {
                    Text(
                        text = highlightQueryText(AnnotatedString(stackText), query, highlightColor),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 15.5.sp
                        ),
                        color = if (entry.level == LogLevel.ERROR) {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        softWrap = wrapLines,
                        maxLines = if (wrapLines) Int.MAX_VALUE else Int.MAX_VALUE
                    )
                }
            }
        }
    }
}

/** 单字母等级徽章（18dp × 16dp）。 */
@Composable
private fun LogLetterBadge(level: LogLevel) {
    val color = logLevelColor(level)
    Box(
        modifier = Modifier
            .size(width = 18.dp, height = 16.dp)
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(4.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = level.name.first().toString(),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            ),
            color = color,
            maxLines = 1
        )
    }
}

/** 日志行长按操作面板：复制本条 / 含堆栈 / 仅消息 / 按 Tag 过滤 / 查看完整详情。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogLineActionsSheet(
    tag: String?,
    hasStack: Boolean,
    onCopyLine: () -> Unit,
    onCopyWithStack: () -> Unit,
    onCopyMessage: () -> Unit,
    onFilterByTag: (() -> Unit)?,
    onViewDetail: () -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
        ) {
            Text(
                text = stringResource(R.string.log_copy_menu_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(Spacing.sm))
            LogActionRow(
                icon = FeatherIcons.Copy,
                title = stringResource(R.string.log_copy_line),
                onClick = onCopyLine
            )
            if (hasStack) {
                LogActionRow(
                    icon = FeatherIcons.FileText,
                    title = stringResource(R.string.log_copy_with_stack),
                    onClick = onCopyWithStack
                )
            }
            LogActionRow(
                icon = FeatherIcons.MessageSquare,
                title = stringResource(R.string.log_copy_message),
                onClick = onCopyMessage
            )
            if (tag != null && onFilterByTag != null) {
                LogActionRow(
                    icon = FeatherIcons.Tag,
                    title = stringResource(R.string.log_filter_this_tag, tag),
                    onClick = onFilterByTag
                )
            }
            LogActionRow(
                icon = FeatherIcons.Cpu,
                title = stringResource(R.string.log_view_detail),
                onClick = onViewDetail
            )
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** 操作面板行：左侧图标 + 标题，整行可点击。 */
@Composable
private fun LogActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(Modifier.width(Spacing.md))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * 合并后的完整日志条：主日志行与紧随其后的堆栈/续行归为同一条。
 */
internal data class GroupedLogEntry(
    val id: Int,
    val level: LogLevel?,
    val shortTime: String?,
    val tag: String?,
    val message: String,
    val stackLines: List<String>,
    val firstLineRaw: String,
    val raw: String
)

/** 与 [com.aicode.core.util.FileLogger] 落盘格式匹配：`yyyy-MM-dd HH:mm:ss.SSS LEVEL [TAG] message`。 */
private val LOG_LINE_REGEX = Regex(
    """^(\d{4}-\d{2}-\d{2} (\d{2}:\d{2}:\d{2}\.\d{3})) (VERBOSE|DEBUG|INFO|WARN|ERROR)(?: \[([^\]]*)\])? (.*)$"""
)

/** 把日志文本解析并归并为 [GroupedLogEntry] 列表：主日志行与随后的堆栈续行合并为一条。 */
internal fun parseGroupedLogEntries(content: String): List<GroupedLogEntry> {
    if (content.isEmpty()) return emptyList()
    val result = ArrayList<GroupedLogEntry>()
    var curLevel: LogLevel? = null
    var curShortTime: String? = null
    var curTag: String? = null
    var curMessage: String? = null
    var curFirstLineRaw: String? = null
    val curStacks = ArrayList<String>()
    val orphanLines = ArrayList<String>()

    fun flushCurrent() {
        val firstRaw = curFirstLineRaw ?: return
        val fullRaw = if (curStacks.isEmpty()) firstRaw else "$firstRaw\n${curStacks.joinToString("\n")}"
        result.add(
            GroupedLogEntry(
                id = result.size,
                level = curLevel,
                shortTime = curShortTime,
                tag = curTag,
                message = curMessage.orEmpty(),
                stackLines = curStacks.toList(),
                firstLineRaw = firstRaw,
                raw = fullRaw
            )
        )
        curLevel = null
        curShortTime = null
        curTag = null
        curMessage = null
        curFirstLineRaw = null
        curStacks.clear()
    }

    fun flushOrphans() {
        if (orphanLines.isEmpty()) return
        val text = orphanLines.joinToString("\n")
        result.add(
            GroupedLogEntry(
                id = result.size,
                level = null,
                shortTime = null,
                tag = null,
                message = text,
                stackLines = emptyList(),
                firstLineRaw = text,
                raw = text
            )
        )
        orphanLines.clear()
    }

    for (line in content.lineSequence()) {
        val match = LOG_LINE_REGEX.matchEntire(line)
        if (match != null) {
            flushOrphans()
            flushCurrent()
            curLevel = LogLevel.valueOf(match.groupValues[3])
            curShortTime = match.groupValues[2]
            curTag = match.groupValues[4].takeIf { it.isNotEmpty() }
            curMessage = match.groupValues[5]
            curFirstLineRaw = line
        } else if (curFirstLineRaw != null) {
            curStacks.add(line)
        } else {
            orphanLines.add(line)
        }
    }
    flushOrphans()
    flushCurrent()
    return result
}
