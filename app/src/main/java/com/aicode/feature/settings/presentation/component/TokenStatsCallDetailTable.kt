package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.util.formatCostUsd
import com.aicode.feature.agent.data.local.dao.RecentCallRecord
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.presentation.component.formatTokenCount
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min
import com.aicode.core.ui.SettingsDivider

private fun LlmCallRecordEntity.outputTokensPerSecond(): Double? {
    val ttfb = ttfbMillis ?: return null
    val duration = durationMillis ?: return null
    val generationMillis = duration - ttfb
    if (kind != "chat" || status != "success" || outputTokens <= 0 || generationMillis <= 0) return null
    return outputTokens * 1000.0 / generationMillis
}

private const val CALLS_PAGE_SIZE = 10

@Composable
internal fun CallRecordsTable(
    calls: List<RecentCallRecord>,
    costs: Map<Long, Double?>,
    page: Int,
    total: Int,
    onSelectPage: (Int) -> Unit
) {
    Column {
        calls.forEachIndexed { index, call ->
            if (index > 0) SettingsDivider()
            CallRecordRow(call, costs[call.record.id])
        }
        StatsPaginationBar(
            page = page,
            total = total,
            pageSize = CALLS_PAGE_SIZE,
            onSelectPage = onSelectPage
        )
    }
}

@Composable
private fun CallRecordRow(call: RecentCallRecord, cost: Double?) {
    val record = call.record
    val statusColor = when (record.status) {
        "error" -> ERROR_COLOR
        "cancelled" -> CANCELLED_COLOR
        else -> SUCCESS_COLOR
    }
    val statusLabel = when (record.status) {
        "error" -> stringResource(R.string.settings_token_stats_status_error)
        "cancelled" -> stringResource(R.string.settings_token_stats_status_cancelled)
        else -> stringResource(R.string.settings_token_stats_status_success)
    }
    val kindLabel = when (record.kind) {
        "compaction" -> stringResource(R.string.settings_token_stats_kind_compaction)
        "title" -> stringResource(R.string.settings_token_stats_kind_title)
        "vision" -> stringResource(R.string.settings_token_stats_kind_vision)
        else -> stringResource(R.string.settings_token_stats_kind_chat)
    }
    val sourceLabel = when {
        record.tokensEstimated -> stringResource(R.string.settings_token_stats_source_estimated)
        record.inputTokens > 0 || record.outputTokens > 0 -> stringResource(R.string.settings_token_stats_source_upstream)
        else -> stringResource(R.string.settings_token_stats_source_none)
    }
    val provider = call.providerName ?: record.providerId ?: stringResource(R.string.settings_token_stats_unknown)
    val rate = record.outputTokensPerSecond()
    var expanded by rememberSaveable(record.id) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(horizontal = Spacing.lg, vertical = Spacing.md)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = record.model ?: stringResource(R.string.settings_token_stats_unknown),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(statusLabel, style = MaterialTheme.typography.labelMedium, color = statusColor, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "$provider · $kindLabel · $sourceLabel · ${formatCallTime(record.createdAt)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Text("↑${formatTokenCount(record.inputTokens.toLong())} ↓${formatTokenCount(record.outputTokens.toLong())}", style = MaterialTheme.typography.bodySmall)
            rate?.let { Text(formatRate(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            Text(formatDuration(record.durationMillis?.toDouble()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (expanded) {
            Spacer(Modifier.height(Spacing.sm))
            SettingsDivider()
            Spacer(Modifier.height(Spacing.sm))
            CallDetailLine(stringResource(R.string.settings_token_stats_col_reasoning_effort), record.reasoningEffort ?: "-")
            val reasoningWire = record.reasoningClampedFrom?.let { "$it → ${record.reasoningWire}" } ?: record.reasoningWire
            CallDetailLine(stringResource(R.string.settings_token_stats_col_reasoning_wire), reasoningWire ?: "-")
            CallDetailLine(stringResource(R.string.settings_token_stats_col_cached_read), record.cachedInputTokens.toString())
            CallDetailLine(stringResource(R.string.settings_token_stats_col_cached_write), record.cacheCreationTokens.toString())
            CallDetailLine(stringResource(R.string.settings_token_stats_col_cache_hit_rate), formatRecordCacheHitRate(record))
            CallDetailLine(stringResource(R.string.settings_token_stats_col_ttfb), formatDuration(record.ttfbMillis?.toDouble()))
            CallDetailLine(stringResource(R.string.settings_token_stats_col_cost), cost?.let(::formatCostUsd) ?: "-")
            if (record.retryCount > 0) {
                CallDetailLine(stringResource(R.string.settings_token_stats_retries, record.retryCount), "")
            }
            record.stopReason?.let { CallDetailLine(stringResource(R.string.settings_token_stats_stop_reason), it) }
            record.errorMessage?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun CallDetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (value.isNotEmpty()) Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

private fun formatCallTime(epochMillis: Long): String =
    SimpleDateFormat("yyyy/M/d HH:mm", Locale.getDefault()).format(Date(epochMillis))

/** 单次调用缓存命中率：缓存输入 / 总输入（inputTokens 含缓存命中部分，各 provider 适配器已统一该口径）。 */
private fun formatRecordCacheHitRate(call: LlmCallRecordEntity): String {
    if (call.inputTokens <= 0) return "-"
    val rate = min(call.cachedInputTokens * 100.0 / call.inputTokens, 100.0)
    return String.format(Locale.getDefault(), "%.1f%%", rate)
}
