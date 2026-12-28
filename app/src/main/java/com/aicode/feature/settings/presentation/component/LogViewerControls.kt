package com.aicode.feature.settings.presentation.component

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.LogLevelColors
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.util.LogLevel
import com.aicode.feature.settings.presentation.LogFileItem
import com.aicode.feature.settings.presentation.LogLevelFilter
import com.aicode.feature.settings.presentation.LogSearchMode
import com.aicode.feature.settings.presentation.LogSourceFilter
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Copy
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Search
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.X
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aicode.core.ui.AppIcon

/** 当前文件下拉胶囊：展示文件名与体积。 */
@Composable
internal fun LogFilePickerPill(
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
            AppIcon(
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
            AppIcon(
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
internal fun LogLevelPill(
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
internal fun SearchModeTogglePill(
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
            AppIcon(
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

/** 应用日志筛选胶囊行：等级快捷过滤 + 动态来源（MCP / 插件）/ Tag 过滤徽章。 */
@Composable
internal fun AppFilterChipsRow(
    levelFilter: LogLevelFilter,
    onSelectLevelFilter: (LogLevelFilter) -> Unit,
    sourceFilter: LogSourceFilter?,
    onClearSourceFilter: () -> Unit,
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
        if (sourceFilter != null) {
            RemovableFilterChip(
                label = sourceFilter.label(),
                onClear = onClearSourceFilter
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

@Composable
private fun LogSourceFilter.label(): String = when (this) {
    is LogSourceFilter.Mcp -> stringResource(R.string.log_mcp_prefix, serverName)
    is LogSourceFilter.Plugin -> stringResource(R.string.log_plugin_prefix, pluginId)
}

/** AI 请求日志筛选胶囊行：全部 / 仅失败。 */
@Composable
internal fun AiFilterChipsRow(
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
internal fun FilterPillChip(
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
internal fun RemovableFilterChip(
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
            AppIcon(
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
internal fun CompactCopyButton(text: String, enabled: Boolean) {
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
            AppIcon(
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
