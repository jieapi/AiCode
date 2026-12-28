package com.aicode.feature.editor.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.feature.editor.domain.lsp.LspDiagnostic
import com.aicode.feature.editor.domain.lsp.LspDocumentState
import com.aicode.feature.editor.domain.lsp.LspNavigationTarget
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import com.aicode.feature.editor.domain.lsp.LspStatus
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.CheckCircle
import compose.icons.feathericons.Download
import compose.icons.feathericons.PlayCircle
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Zap
import com.aicode.core.ui.AppIcon

/**
 * 编辑器底部状态条中的 LSP 部分。
 *
 * 未配置/不可用/全局关闭时不占位置；只有用户能采取动作或需要理解当前状态时才出现。
 */
@Composable
internal fun LspStatusBar(
    state: LspDocumentState?,
    diagnosticsCount: Int,
    onChooseServer: () -> Unit,
    onRetry: () -> Unit,
    onInstall: () -> Unit,
    onPrepareContainer: () -> Unit,
    onProblemsClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val current = state ?: return
    val status = current.status
    if (!lspStatusPresentation(status, current.candidates.size, current.canPrepareContainer).visible) return
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (status) {
            LspStatus.STARTING -> {
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                Spacer(Modifier.width(Spacing.xs))
                StatusText(stringResource(R.string.editor_lsp_starting))
            }
            LspStatus.READY -> {
                AppIcon(
                    FeatherIcons.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
                StatusText(
                    stringResource(
                        R.string.editor_lsp_ready,
                        current.server?.name?.let {
                            sanitizeLspText(it, MAX_STATUS_SERVER_NAME_CHARS, singleLine = true)
                        } ?: "LSP"
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            LspStatus.NEEDS_CONTAINER -> {
                AppIcon(
                    FeatherIcons.PlayCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
                StatusText(
                    stringResource(R.string.editor_lsp_needs_container),
                    modifier = if (current.canPrepareContainer) {
                        Modifier
                            .clip(RoundedCornerShape(Spacing.xs))
                            .clickable(onClick = onPrepareContainer)
                            .padding(horizontal = 2.dp, vertical = 2.dp)
                    } else {
                        Modifier
                    },
                    color = MaterialTheme.colorScheme.primary
                )
            }
            LspStatus.FAILED -> RetryStatus(
                text = stringResource(R.string.editor_lsp_failed_retry),
                onRetry = onRetry,
                color = MaterialTheme.colorScheme.error
            )
            LspStatus.PAUSED -> RetryStatus(
                text = stringResource(R.string.editor_lsp_paused_retry),
                onRetry = onRetry,
                color = MaterialTheme.colorScheme.tertiary
            )
            LspStatus.MISSING_COMMAND -> when {
                current.installingServer -> {
                    CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
                    Spacer(Modifier.width(Spacing.xs))
                    StatusText(stringResource(R.string.editor_lsp_installing_server))
                }
                current.canInstallServer -> {
                    val failed = current.installServerFailed
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(Spacing.xs))
                            .clickable(onClick = onInstall)
                            .padding(horizontal = 2.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AppIcon(
                            FeatherIcons.Download,
                            contentDescription = null,
                            tint = if (failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        StatusText(
                            stringResource(
                                if (failed) {
                                    R.string.editor_lsp_install_failed_retry
                                } else {
                                    R.string.editor_lsp_install_server
                                }
                            ),
                            color = if (failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.primary
                            }
                        )
                    }
                }
                else -> RetryStatus(
                    text = stringResource(R.string.editor_lsp_missing_command),
                    onRetry = onRetry,
                    color = MaterialTheme.colorScheme.error
                )
            }
            LspStatus.TOO_LARGE -> StatusText(
                stringResource(R.string.editor_lsp_too_large),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LspStatus.CHOOSE_SERVER -> {
                AppIcon(
                    FeatherIcons.Zap,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(Spacing.xs))
                StatusText(
                    stringResource(R.string.editor_lsp_choose_server),
                    modifier = Modifier
                        .clip(RoundedCornerShape(Spacing.xs))
                        .clickable(onClick = onChooseServer)
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            else -> Unit
        }
        Spacer(Modifier.weight(1f))
        if (status == LspStatus.READY && diagnosticsCount > 0) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(Spacing.xs))
                    .clickable(onClick = onProblemsClick)
                    .padding(horizontal = Spacing.xs, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppIcon(
                    FeatherIcons.AlertCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(2.dp))
                Text(
                    text = stringResource(R.string.editor_lsp_problems_count, diagnosticsCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun RetryStatus(text: String, onRetry: () -> Unit, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(Spacing.xs))
            .clickable(onClick = onRetry)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AppIcon(
            FeatherIcons.RefreshCw,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(14.dp)
        )
        Spacer(Modifier.width(Spacing.xs))
        StatusText(text, color = color)
    }
}

@Composable
private fun StatusText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

/** 当前文件诊断列表；每行是纯文本，路径/消息都不做 Markdown 或 URI 解析。 */
@Composable
internal fun LspProblemsDialog(
    diagnostics: List<LspDiagnostic>,
    editorText: String,
    onDismiss: () -> Unit,
    onNavigate: (line: Int, column: Int) -> Unit
) {
    val markers = remember(diagnostics, editorText) {
        lspDiagnosticMarkers(editorText, diagnostics)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_lsp_problems_title)) },
        text = {
            if (markers.isEmpty()) {
                Text(stringResource(R.string.editor_lsp_no_problems))
            } else {
                LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                    itemsIndexed(markers) { index, marker ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(Spacing.xs))
                                .clickable {
                                    onDismiss()
                                    onNavigate(marker.line, marker.column)
                                }
                                .padding(vertical = Spacing.sm, horizontal = Spacing.xs)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = severityLabel(marker.severity),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = severityColor(marker.severity)
                                )
                                Spacer(Modifier.width(Spacing.sm))
                                Text(
                                    text = stringResource(
                                        R.string.editor_lsp_problem_location,
                                        marker.line + 1,
                                        marker.column + 1
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = marker.message,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 2.dp),
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                            val origin = listOfNotNull(marker.source, marker.code).joinToString(" · ")
                            if (origin.isNotBlank()) {
                                Text(
                                    text = origin,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (index != markers.lastIndex) {
                            androidx.compose.material3.HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_close))
            }
        }
    )
}

@Composable
internal fun LspHoverDialog(text: String, onDismiss: () -> Unit) {
    val safe = remember(text) { sanitizeLspText(text, MAX_HOVER_CHARS) }
    val emptyText = stringResource(R.string.editor_lsp_hover_empty)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_lsp_hover_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = safe.ifBlank { emptyText },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

/** 多目标定义选择；路径仅作为一行纯文本展示，点击才交给宿主打开。 */
@Composable
internal fun LspDefinitionDialog(
    targets: List<LspNavigationTarget>,
    onDismiss: () -> Unit,
    onSelect: (LspNavigationTarget) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_lsp_definition_title)) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
                itemsIndexed(targets) { index, target ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(Spacing.xs))
                            .clickable {
                                onDismiss()
                                onSelect(target)
                            }
                            .padding(vertical = Spacing.sm, horizontal = Spacing.xs)
                    ) {
                        Text(
                            text = sanitizeLspPath(target.path),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(
                                R.string.editor_lsp_definition_location,
                                target.position.line + 1,
                                target.position.character + 1
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (index != targets.lastIndex) {
                        androidx.compose.material3.HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) }
        }
    )
}

/**
 * 安装确认：执行前展示 server 与完整命令，用户确认后才在本地容器里运行。
 */
@Composable
internal fun LspInstallDialog(
    server: LspServerSpec,
    message: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val command = server.install.orEmpty().joinToString(" ")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_lsp_install_dialog_title)) },
        text = {
            Column {
                Text(
                    text = stringResource(R.string.editor_lsp_install_dialog_message, server.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = command,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.sm)
                )
                message?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.sm)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                }
            ) { Text(stringResource(R.string.editor_lsp_install_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_lsp_server_cancel)) }
        }
    )
}

/**
 * 插件 server 选择。选中候选前必须看到“进程可读取工作区、会接收未保存全文”的说明。
 */
@Composable
internal fun LspServerChooserDialog(
    candidates: List<LspServerSpec>,
    onDismiss: () -> Unit,
    onChoose: (LspServerSpec) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_lsp_server_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = stringResource(R.string.editor_lsp_server_dialog_message),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                candidates.take(MAX_SERVER_CANDIDATES).forEach { candidate ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.sm)
                            .clip(RoundedCornerShape(Spacing.xs))
                            .clickable {
                                onDismiss()
                                onChoose(candidate)
                            }
                            .padding(vertical = Spacing.sm, horizontal = Spacing.xs)
                    ) {
                        Text(
                            text = sanitizeLspText(
                                candidate.name,
                                MAX_STATUS_SERVER_NAME_CHARS,
                                singleLine = true
                            ),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        val identity = buildString {
                            append(
                                sanitizeLspText(
                                    candidate.id,
                                    MAX_SERVER_ID_CHARS,
                                    singleLine = true
                                )
                            )
                            candidate.pluginRevision?.let {
                                append(" · ")
                                append(sanitizeLspText(it, MAX_SERVER_ID_CHARS, singleLine = true))
                            }
                        }
                        Text(
                            text = identity,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_lsp_server_cancel)) }
        }
    )
}

@Composable
private fun severityLabel(severity: Int): String = when (severity) {
    LSP_SEVERITY_ERROR -> stringResource(R.string.editor_lsp_severity_error)
    LSP_SEVERITY_WARNING -> stringResource(R.string.editor_lsp_severity_warning)
    LSP_SEVERITY_INFO -> stringResource(R.string.editor_lsp_severity_info)
    else -> stringResource(R.string.editor_lsp_severity_hint)
}

@Composable
private fun severityColor(severity: Int): Color = when (severity) {
    LSP_SEVERITY_ERROR -> MaterialTheme.colorScheme.error
    LSP_SEVERITY_WARNING -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

private const val MAX_STATUS_SERVER_NAME_CHARS = 64
private const val MAX_SERVER_ID_CHARS = 128
private const val MAX_SERVER_CANDIDATES = 20