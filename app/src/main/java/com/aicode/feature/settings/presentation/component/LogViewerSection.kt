package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.FloatingTabBar
import com.aicode.core.ui.FloatingTabItem
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.LogLevelFilter
import com.aicode.feature.settings.presentation.LogSearchMode
import com.aicode.feature.settings.presentation.LogSourceTab
import com.aicode.feature.settings.presentation.LogViewerUiState
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.FileText
import compose.icons.feathericons.X
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.settingsPageBackground

/**
 * 诊断工作台式日志页：
 * - 顶部紧凑工具栏：文件选择 + 记录等级药丸、搜索栏（过滤/定位切换）、筛选胶囊行 + 右侧固定复制按钮；
 * - 中部圆角卡片视口：主日志与堆栈归并为同一条目共用底色、堆栈默认可折叠隐藏、分段加载更早、折行/横滑切换；
 * - 底部复用 Git 同款 [FloatingTabBar] 悬浮切换三类日志源（应用日志 / AI 请求 / 崩溃追踪）。
 */
@Composable
internal fun LogViewerSection(
    current: LogLevel,
    onOpenLevelSheet: () -> Unit,
    state: LogViewerUiState,
    onSelectSource: (LogSourceTab) -> Unit,
    onSelectFile: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onSelectLevelFilter: (LogLevelFilter) -> Unit,
    onSelectTagFilter: (String?) -> Unit,
    onClearSourceFilter: () -> Unit,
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
                        sourceFilter = state.sourceFilter,
                        onClearSourceFilter = onClearSourceFilter,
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
