package com.aicode.feature.settings.presentation.component

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.LogLevelColors
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.AiLogBlock
import com.aicode.feature.settings.presentation.AiLogDetail
import com.aicode.feature.settings.presentation.LogViewerUiState
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Copy
import compose.icons.feathericons.FileText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aicode.core.ui.AppIcon

/**
 * AI 请求日志卡片视口：
 * 列表仅渲染轻量索引头，点开卡片按需从磁盘读取单次交互正文；等级高于 DEBUG 时提示可点击开启记录。
 */
@Composable
internal fun AiLogsViewport(
    currentLevel: LogLevel,
    onOpenLevelSheet: () -> Unit,
    state: LogViewerUiState,
    blocks: List<AiLogBlock>,
    listState: LazyListState,
    query: String,
    filterActive: Boolean,
    onLoadEarlier: () -> Unit,
    onLoadDetail: (Int) -> Unit
) {
    val recordingDisabled = currentLevel.ordinal > LogLevel.DEBUG.ordinal

    if (blocks.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = 72.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(
                    if (filterActive) R.string.log_no_match else R.string.log_ai_empty
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!filterActive && recordingDisabled) {
                Spacer(Modifier.height(Spacing.sm))
                Surface(
                    onClick = onOpenLevelSheet,
                    shape = RoundedCornerShape(Radius.pill),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = stringResource(R.string.log_ai_level_hint, currentLevel.name),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }
        return
    }

    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var expandedSeqs by remember(state.selectedFileName) { mutableStateOf(setOf<Int>()) }
    var detailSeq by remember { mutableStateOf<Int?>(null) }

    fun copyText(text: String) {
        scope.launch {
            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("ai-log", text)))
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            val countText = if (state.totalLines > state.shownLines) {
                stringResource(R.string.log_show_last_lines, blocks.size, state.totalLines)
            } else {
                stringResource(R.string.log_ai_calls_count, blocks.size)
            }
            Text(
                text = countText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (state.hasMoreEarlier) {
                CompactToggleChip(
                    label = "+ ${stringResource(R.string.log_load_earlier)}",
                    active = false,
                    onClick = onLoadEarlier
                )
            }
        }
        if (recordingDisabled) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(LogLevelColors.Warn.copy(alpha = 0.10f))
                    .clickable(onClick = onOpenLevelSheet)
                    .padding(horizontal = Spacing.md, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.log_ai_level_hint, currentLevel.name),
                    style = MaterialTheme.typography.labelSmall,
                    color = LogLevelColors.Warn
                )
            }
        }
        HorizontalDivider(
            thickness = 0.5.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        val navBottom = rememberNavigationBarBottomInset()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.sm, end = Spacing.sm, top = Spacing.sm, bottom = 76.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            items(blocks.reversed(), key = { it.seq }) { block ->
                val expanded = block.seq in expandedSeqs
                val detail = state.aiBlockDetails[block.seq]
                AiLogBlockCard(
                    block = block,
                    detail = detail,
                    query = query,
                    expanded = expanded,
                    onToggleExpand = {
                        val next = !expanded
                        expandedSeqs = if (next) expandedSeqs + block.seq else expandedSeqs - block.seq
                        if (next && detail == null) {
                            onLoadDetail(block.seq)
                        }
                    },
                    onCopy = { copyText(it) },
                    onOpenDetail = {
                        if (detail == null) onLoadDetail(block.seq)
                        detailSeq = block.seq
                    }
                )
            }
        }
    }

    detailSeq?.let { seq ->
        val detail = state.aiBlockDetails[seq]
        if (detail != null) {
            LogDetailDialog(
                text = detail.rawText,
                onCopy = { copyText(detail.rawText) },
                onDismiss = { detailSeq = null }
            )
        } else {
            AlertDialog(
                onDismissRequest = { detailSeq = null },
                title = { Text(stringResource(R.string.log_detail_title)) },
                text = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(100.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                },
                confirmButton = {
                    TextButton(onClick = { detailSeq = null }) {
                        Text(stringResource(R.string.common_close))
                    }
                }
            )
        }
    }
}

@Composable
private fun AiLogBlockCard(
    block: AiLogBlock,
    detail: AiLogDetail?,
    query: String,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenDetail: () -> Unit
) {
    val statusColor = when {
        block.isError -> LogLevelColors.Error
        block.isStream -> LogLevelColors.Debug
        block.responseHeader != null -> LogLevelColors.Info
        else -> LogLevelColors.Warn
    }
    val statusText = when {
        block.isError -> "ERROR"
        block.isStream -> stringResource(R.string.log_ai_stream_badge)
        block.responseHeader != null -> "OK"
        else -> "..."
    }
    val shortTime = block.requestTime.substringAfter(' ', block.requestTime)
    val highlightColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)

    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.semanticColors.capsuleSurface.copy(alpha = 0.65f),
        border = BorderStroke(
            width = if (block.isError) 1.dp else 0.5.dp,
            color = if (block.isError) LogLevelColors.Error.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = "#${block.seq}",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = highlightQueryText(AnnotatedString(block.providerModel), query, highlightColor),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (block.approxBytes > 0) {
                    Text(
                        text = formatLogSize(block.approxBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = shortTime,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = statusColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                AppIcon(
                    imageVector = if (expanded) FeatherIcons.ChevronUp else FeatherIcons.ChevronDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }

            if (block.methodUrl.isNotEmpty()) {
                Text(
                    text = highlightQueryText(AnnotatedString(block.methodUrl), query, highlightColor),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.sm)
                )
            }

            if (expanded) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                if (detail == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        AiLogSectionBlock(
                            title = stringResource(R.string.log_ai_request_body),
                            body = detail.requestBody.ifEmpty { stringResource(R.string.log_ai_empty_body) },
                            query = query,
                            highlightColor = highlightColor,
                            onCopy = { onCopy(detail.requestBody) }
                        )
                        detail.responseBody?.let { resp ->
                            AiLogSectionBlock(
                                title = stringResource(
                                    if (block.isError) R.string.log_ai_error_body else R.string.log_ai_response_body
                                ),
                                body = resp.ifEmpty { stringResource(R.string.log_ai_empty_body) },
                                query = query,
                                highlightColor = highlightColor,
                                accentError = block.isError,
                                onCopy = { onCopy(resp) }
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = onOpenDetail) {
                                AppIcon(FeatherIcons.FileText, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.log_view_detail),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiLogSectionBlock(
    title: String,
    body: String,
    query: String,
    highlightColor: Color,
    accentError: Boolean = false,
    onCopy: () -> Unit
) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (accentError) LogLevelColors.Error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = {
                    onCopy()
                    copied = true
                },
                shape = RoundedCornerShape(4.dp),
                color = MaterialTheme.semanticColors.cardSurface
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AppIcon(
                        if (copied) FeatherIcons.Check else FeatherIcons.Copy,
                        contentDescription = null,
                        tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(if (copied) R.string.log_copied else R.string.log_copy),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(Radius.sm),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        ) {
            val preview = remember(body) {
                if (body.length > 12000) body.take(12000) + "\n… (${body.length} chars)" else body
            }
            SelectionContainer {
                Text(
                    text = highlightQueryText(AnnotatedString(preview), query, highlightColor),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(Spacing.sm)
                )
            }
        }
    }
}
