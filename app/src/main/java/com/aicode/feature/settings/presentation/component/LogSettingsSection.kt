package com.aicode.feature.settings.presentation.component

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.LogLevelColors
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.FloatingTabBar
import com.aicode.core.ui.FloatingTabItem
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.LogFileItem
import com.aicode.feature.settings.presentation.LogLevelFilter
import com.aicode.feature.settings.presentation.LogSearchMode
import com.aicode.feature.settings.presentation.LogSourceTab
import com.aicode.feature.settings.presentation.LogViewerUiState
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Search
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.X
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 诊断工作台式日志页：
 * - 顶部紧凑工具栏：文件选择 + 记录等级药丸、搜索栏（过滤/定位切换）、筛选胶囊行 + 右侧固定复制按钮；
 * - 中部圆角卡片视口：主日志与堆栈归并为同一条目共用底色、堆栈默认可折叠隐藏、分段加载更早、折行/横滑切换；
 * - 底部复用 Git 同款 [FloatingTabBar] 悬浮切换三类日志源（应用日志 / AI 请求 / 崩溃追踪）。
 */
@Composable
internal fun LogSection(
    current: LogLevel,
    onOpenLevelSheet: () -> Unit,
    state: LogViewerUiState,
    onSelectSource: (LogSourceTab) -> Unit,
    onSelectFile: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onSelectLevelFilter: (LogLevelFilter) -> Unit,
    onSelectTagFilter: (String?) -> Unit,
    onClearMcpFilter: () -> Unit,
    onLoadEarlier: () -> Unit,
    onLoadAiDetail: (Int) -> Unit,
    onRefresh: () -> Unit
) {
    var showFileSheet by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searchMode by remember { mutableStateOf(LogSearchMode.FILTER) }
    var aiErrorsOnly by remember { mutableStateOf(false) }
    var wrapLines by remember { mutableStateOf(true) }

    val textListState = rememberLazyListState()
    val aiListState = rememberLazyListState()
    val tabsScrolling by remember {
        derivedStateOf {
            when (state.source) {
                LogSourceTab.AI -> aiListState.isScrollInProgress
                LogSourceTab.APP, LogSourceTab.CRASH -> textListState.isScrollInProgress
            }
        }
    }

    val groupedEntries = remember(state.content, state.source) {
        if (state.source == LogSourceTab.AI) emptyList()
        else parseGroupedLogEntries(state.content)
    }

    val filteredEntries = remember(groupedEntries, query, searchMode, state.source) {
        if (state.source == LogSourceTab.AI) emptyList()
        else if (query.isBlank() || searchMode == LogSearchMode.FIND) groupedEntries
        else groupedEntries.filter { it.raw.contains(query, ignoreCase = true) }
    }

    val filteredAiBlocks = remember(state.aiBlocks, query, aiErrorsOnly, state.source) {
        if (state.source != LogSourceTab.AI) emptyList()
        else state.aiBlocks.filter { block ->
            val passErr = !aiErrorsOnly || block.isError
            val passQuery = query.isBlank() ||
                block.providerModel.contains(query, ignoreCase = true) ||
                block.methodUrl.contains(query, ignoreCase = true) ||
                "#${block.seq}".contains(query, ignoreCase = true)
            passErr && passQuery
        }
    }

    val copyPayload = remember(state.source, filteredEntries, filteredAiBlocks, state.aiBlockDetails, query) {
        when (state.source) {
            LogSourceTab.AI -> filteredAiBlocks.joinToString("\n\n") { block ->
                state.aiBlockDetails[block.seq]?.rawText
                    ?: "#${block.seq} [${block.providerModel}] ${block.requestTime} ${block.methodUrl}"
            }
            LogSourceTab.APP, LogSourceTab.CRASH -> {
                val linesToCopy = if (query.isNotBlank() && searchMode == LogSearchMode.FIND) {
                    filteredEntries.filter { it.raw.contains(query, ignoreCase = true) }
                } else {
                    filteredEntries
                }
                linesToCopy.joinToString("\n") { it.raw }
            }
        }
    }

    val selectedFileItem = remember(state.files, state.selectedFileName) {
        state.files.firstOrNull { it.fileName == state.selectedFileName }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            // ── 1. 文件选择 + 记录等级药丸 ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LogFilePickerPill(
                    selected = selectedFileItem,
                    hasFiles = state.files.isNotEmpty(),
                    onClick = { showFileSheet = true },
                    modifier = Modifier.weight(1f)
                )
                LogLevelPill(
                    level = current,
                    onClick = onOpenLevelSheet
                )
            }

            // ── 2. 搜索框 + 过滤/定位切换胶囊 ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                ModelSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.log_search_hint),
                    modifier = Modifier.weight(1f),
                    trailing = if (query.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    FeatherIcons.X,
                                    contentDescription = stringResource(R.string.common_clear),
                                    tint = MaterialTheme.semanticColors.subtleText,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    } else null
                )
                if (state.source != LogSourceTab.AI) {
                    SearchModeTogglePill(
                        mode = searchMode,
                        onToggle = {
                            searchMode = if (searchMode == LogSearchMode.FILTER) {
                                LogSearchMode.FIND
                            } else {
                                LogSearchMode.FILTER
                            }
                        }
                    )
                }
            }

            // ── 3. 筛选胶囊条 + 同行右侧固定复制按钮 ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                when (state.source) {
                    LogSourceTab.APP -> AppFilterChipsRow(
                        levelFilter = state.levelFilter,
                        onSelectLevelFilter = onSelectLevelFilter,
                        mcpServerName = state.filterServerName,
                        onClearMcpFilter = onClearMcpFilter,
                        tagFilter = state.filterTag,
                        onClearTagFilter = { onSelectTagFilter(null) },
                        modifier = Modifier.weight(1f)
                    )

                    LogSourceTab.AI -> {
                        val errCount = remember(state.aiBlocks) { state.aiBlocks.count { it.isError } }
                        AiFilterChipsRow(
                            errorsOnly = aiErrorsOnly,
                            errorCount = errCount,
                            onSelectErrorsOnly = { aiErrorsOnly = it },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    LogSourceTab.CRASH -> Spacer(Modifier.weight(1f))
                }

                CompactCopyButton(
                    text = copyPayload,
                    enabled = copyPayload.isNotEmpty()
                )
            }

            // ── 4. 圆角卡片日志视口 ──
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.semanticColors.cardSurface,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            ) {
                when {
                    state.loading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }

                    state.error != null -> Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(Spacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = state.error,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    state.source == LogSourceTab.AI -> AiLogsViewport(
                        currentLevel = current,
                        onOpenLevelSheet = onOpenLevelSheet,
                        state = state,
                        blocks = filteredAiBlocks,
                        listState = aiListState,
                        query = query,
                        filterActive = query.isNotBlank() || aiErrorsOnly,
                        onLoadEarlier = onLoadEarlier,
                        onLoadDetail = onLoadAiDetail
                    )

                    else -> TextLogsViewport(
                        state = state,
                        entries = filteredEntries,
                        listState = textListState,
                        query = query,
                        searchMode = searchMode,
                        wrapLines = wrapLines,
                        onToggleWrap = { wrapLines = !wrapLines },
                        onTagClick = onSelectTagFilter,
                        onLoadEarlier = onLoadEarlier,
                        onRefresh = onRefresh
                    )
                }
            }
        }

        // ── 5. 底部悬浮液态玻璃 Tab 栏（对齐 GitScreen） ──
        FloatingTabBar(
            selected = state.source.ordinal,
            onSelect = { index -> onSelectSource(LogSourceTab.entries[index]) },
            items = listOf(
                FloatingTabItem(FeatherIcons.FileText, stringResource(R.string.log_source_app)),
                FloatingTabItem(FeatherIcons.Cpu, stringResource(R.string.log_source_ai)),
                FloatingTabItem(FeatherIcons.AlertCircle, stringResource(R.string.log_source_crash))
            ),
            maskColor = settingsPageBackground(),
            isScrolling = tabsScrolling,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (showFileSheet) {
        LogFileSheet(
            files = state.files,
            selectedFileName = state.selectedFileName,
            onSelect = {
                onSelectFile(it)
                showFileSheet = false
            },
            onDelete = onDeleteFile,
            onDismiss = { showFileSheet = false }
        )
    }
}

/** 当前文件下拉胶囊：展示文件名与体积。 */
@Composable
private fun LogFilePickerPill(
    selected: LogFileItem?,
    hasFiles: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = hasFiles,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                FeatherIcons.FileText,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = selected?.displayName ?: stringResource(R.string.settings_log_no_files),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (selected != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = formatLogSize(selected.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                FeatherIcons.ChevronDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

/** 右侧紧凑的「记录等级」药丸（全页唯一等级入口）。 */
@Composable
private fun LogLevelPill(
    level: LogLevel,
    onClick: () -> Unit
) {
    val color = logLevelColor(level)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.semanticColors.cardSurface,
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(color, CircleShape)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = level.name,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1
            )
        }
    }
}

/** 搜索模式切换胶囊（带图标，语义更直观）：过滤（只看匹配）vs 定位（保留上下文跳转）。 */
@Composable
private fun SearchModeTogglePill(
    mode: LogSearchMode,
    onToggle: () -> Unit
) {
    val isFind = mode == LogSearchMode.FIND
    val accent = if (isFind) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(50),
        color = if (isFind) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.semanticColors.capsuleSurface
        },
        border = BorderStroke(
            0.5.dp,
            if (isFind) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isFind) FeatherIcons.Search else FeatherIcons.Sliders,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = stringResource(
                    if (isFind) R.string.log_search_mode_find else R.string.log_search_mode_filter
                ),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = accent,
                maxLines = 1
            )
        }
    }
}

/** 应用日志筛选胶囊行：等级快捷过滤 + 动态 MCP / Tag 过滤徽章。 */
@Composable
private fun AppFilterChipsRow(
    levelFilter: LogLevelFilter,
    onSelectLevelFilter: (LogLevelFilter) -> Unit,
    mcpServerName: String?,
    onClearMcpFilter: () -> Unit,
    tagFilter: String?,
    onClearTagFilter: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterPillChip(
            label = stringResource(R.string.log_filter_all),
            selected = levelFilter == LogLevelFilter.ALL,
            accentColor = MaterialTheme.colorScheme.primary,
            onClick = { onSelectLevelFilter(LogLevelFilter.ALL) }
        )
        FilterPillChip(
            label = stringResource(R.string.log_filter_error),
            selected = levelFilter == LogLevelFilter.ERROR,
            accentColor = LogLevelColors.Error,
            onClick = { onSelectLevelFilter(LogLevelFilter.ERROR) }
        )
        FilterPillChip(
            label = stringResource(R.string.log_filter_warn_plus),
            selected = levelFilter == LogLevelFilter.WARN_PLUS,
            accentColor = LogLevelColors.Warn,
            onClick = { onSelectLevelFilter(LogLevelFilter.WARN_PLUS) }
        )
        FilterPillChip(
            label = stringResource(R.string.log_filter_info_plus),
            selected = levelFilter == LogLevelFilter.INFO_PLUS,
            accentColor = LogLevelColors.Info,
            onClick = { onSelectLevelFilter(LogLevelFilter.INFO_PLUS) }
        )
        if (!mcpServerName.isNullOrBlank()) {
            RemovableFilterChip(
                label = stringResource(R.string.log_mcp_prefix, mcpServerName),
                onClear = onClearMcpFilter
            )
        }
        if (!tagFilter.isNullOrBlank()) {
            RemovableFilterChip(
                label = stringResource(R.string.log_tag_prefix, tagFilter),
                onClear = onClearTagFilter
            )
        }
    }
}

/** AI 请求日志筛选胶囊行：全部 / 仅失败。 */
@Composable
private fun AiFilterChipsRow(
    errorsOnly: Boolean,
    errorCount: Int,
    onSelectErrorsOnly: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterPillChip(
            label = stringResource(R.string.log_filter_all),
            selected = !errorsOnly,
            accentColor = MaterialTheme.colorScheme.primary,
            onClick = { onSelectErrorsOnly(false) }
        )
        FilterPillChip(
            label = if (errorCount > 0) {
                "${stringResource(R.string.log_filter_errors_only)} ($errorCount)"
            } else {
                stringResource(R.string.log_filter_errors_only)
            },
            selected = errorsOnly,
            accentColor = LogLevelColors.Error,
            onClick = { onSelectErrorsOnly(true) }
        )
    }
}

@Composable
private fun FilterPillChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(Radius.pill),
        color = if (selected) accentColor.copy(alpha = 0.16f) else MaterialTheme.semanticColors.cardSurface,
        border = if (selected) BorderStroke(0.5.dp, accentColor.copy(alpha = 0.4f)) else null
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun RemovableFilterChip(
    label: String,
    onClear: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(Radius.pill),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
            Spacer(Modifier.width(2.dp))
            Icon(
                FeatherIcons.X,
                contentDescription = stringResource(R.string.log_clear_filter),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onClear)
                    .padding(2.dp)
            )
        }
    }
}

/** 放在筛选行最右侧的紧凑复制按钮。 */
@Composable
private fun CompactCopyButton(text: String, enabled: Boolean) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Surface(
        onClick = {
            if (enabled) {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("log", text)))
                    copied = true
                }
            }
        },
        shape = RoundedCornerShape(Radius.pill),
        color = if (copied) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        } else {
            MaterialTheme.semanticColors.cardSurface
        },
        border = BorderStroke(
            0.5.dp,
            if (copied) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (copied) FeatherIcons.Check else FeatherIcons.Copy,
                contentDescription = stringResource(if (copied) R.string.log_copied else R.string.log_copy),
                tint = when {
                    copied -> MaterialTheme.colorScheme.primary
                    enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = stringResource(if (copied) R.string.log_copied else R.string.log_copy),
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    copied -> MaterialTheme.colorScheme.primary
                    enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun CompactToggleChip(
    label: String,
    active: Boolean,
    dotColor: Color? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(Radius.pill),
        color = if (active) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.semanticColors.capsuleSurface
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .background(dotColor, CircleShape)
                )
                Spacer(Modifier.width(4.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1
            )
        }
    }
}

/** 精简版日志等级底部面板：仅保留标题与 6 级单选列表（移除冗长说明与底部路径）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LogLevelSheet(
    current: LogLevel,
    onSelect: (LogLevel) -> Unit,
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
                text = stringResource(R.string.log_level),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(Spacing.sm))
            LogLevel.entries.forEach { level ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(level) }
                        .padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(logLevelColor(level), RoundedCornerShape(Radius.pill))
                    )
                    Spacer(Modifier.width(Spacing.md))
                    Text(
                        text = level.name,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    if (level == current) {
                        Icon(
                            FeatherIcons.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** 升级版日志文件底部面板：显示文件体积、副标题与内嵌二次确认的单文件删除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogFileSheet(
    files: List<LogFileItem>,
    selectedFileName: String?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pendingDeleteFile by remember { mutableStateOf<String?>(null) }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                text = stringResource(R.string.log_files),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(Spacing.sm))
            files.forEach { item ->
                val selected = item.fileName == selectedFileName
                val confirming = pendingDeleteFile == item.fileName
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            pendingDeleteFile = null
                            onSelect(item.fileName)
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.displayName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val meta = buildString {
                            append(formatLogSize(item.sizeBytes))
                            item.subLabel?.let { append(" · ").append(it) }
                        }
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (selected) {
                        Icon(
                            FeatherIcons.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(horizontal = Spacing.xs)
                                .size(18.dp)
                        )
                    }
                    if (confirming) {
                        Surface(
                            onClick = {
                                pendingDeleteFile = null
                                onDelete(item.fileName)
                            },
                            shape = RoundedCornerShape(Radius.pill),
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = stringResource(R.string.log_delete_file_confirm),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { pendingDeleteFile = item.fileName },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                FeatherIcons.Trash2,
                                contentDescription = stringResource(R.string.log_delete_file),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

/** 可自由框选的日志完整详情弹窗。 */
@Composable
internal fun LogDetailDialog(
    text: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(R.string.log_detail_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                SelectionContainer {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onCopy()
                onDismiss()
            }) {
                Text(stringResource(R.string.log_copy))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

/** 等级主题色：统一使用 LogLevelColors 调色板。 */
internal fun logLevelColor(level: LogLevel): Color = when (level) {
    LogLevel.VERBOSE -> LogLevelColors.Verbose
    LogLevel.DEBUG -> LogLevelColors.Debug
    LogLevel.INFO -> LogLevelColors.Info
    LogLevel.WARN -> LogLevelColors.Warn
    LogLevel.ERROR -> LogLevelColors.Error
    LogLevel.NONE -> LogLevelColors.None
}

/** 把关键字所有忽略大小写匹配的高亮样式叠加到已有 [AnnotatedString] 上。 */
internal fun highlightQueryText(
    source: AnnotatedString,
    query: String,
    highlightColor: Color
): AnnotatedString {
    if (query.isBlank()) return source
    val text = source.text
    var idx = text.indexOf(query, ignoreCase = true)
    if (idx < 0) return source
    return buildAnnotatedString {
        append(source)
        while (idx >= 0) {
            addStyle(
                style = SpanStyle(
                    background = highlightColor,
                    fontWeight = FontWeight.SemiBold
                ),
                start = idx,
                end = idx + query.length
            )
            idx = text.indexOf(query, startIndex = idx + query.length, ignoreCase = true)
        }
    }
}

internal fun formatLogSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> "${bytes / 1024L}KB"
    else -> String.format(java.util.Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}
