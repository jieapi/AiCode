package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.agent.data.local.dao.DayCallStats
import com.aicode.feature.agent.presentation.component.formatTokenCount
import com.aicode.feature.settings.presentation.TokenStatsPeriod
import java.util.Locale
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader

@Composable
internal fun SummaryCard(label: String, value: String, sub: String? = null, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Column(modifier = Modifier.padding(horizontal = Spacing.md, vertical = 12.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (sub != null) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            } else {
                // 无副文本时占位，保持四张卡片等高
                Spacer(Modifier.height(2.dp + 16.dp))
            }
        }
    }
}

@Composable
internal fun RecentActivityHeatmap(trend: List<DayCallStats>, period: TokenStatsPeriod) {
    val isHourly = period == TokenStatsPeriod.TODAY
    val placeholderCount = when (period) {
        TokenStatsPeriod.TODAY -> 24
        TokenStatsPeriod.LAST_7_DAYS -> 7
        TokenStatsPeriod.LAST_30_DAYS -> 30
        TokenStatsPeriod.ALL -> 364
    }
    val hasData = trend.isNotEmpty()
    val points = trend.takeLast(placeholderCount).ifEmpty {
        List(placeholderCount) { DayCallStats(0, 0, 0, 0, 0, 0, null, null) }
    }
    val totalInputTokens = points.sumOf { it.inputTokens }
    val totalOutputTokens = points.sumOf { it.outputTokens }
    val maxTokens = points.maxOfOrNull { it.inputTokens + it.outputTokens }?.coerceAtLeast(1L) ?: 1L
    SettingsGroupHeader(text = stringResource(R.string.settings_token_stats_recent_activity))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md)) {
            Text(
                text = if (hasData) formatTokenCount(totalInputTokens + totalOutputTokens) else "-",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (hasData) stringResource(
                    R.string.settings_token_stats_activity_breakdown,
                    formatTokenCount(totalInputTokens),
                    formatTokenCount(totalOutputTokens)
                ) else stringResource(R.string.settings_token_stats_no_data),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
            val weeks = points.chunked(7)
            val horizontal = isHourly || points.size <= 30
            val rowCount = if (horizontal) 1 else 7
            val columnCount = if (horizontal) points.size.coerceAtLeast(1) else weeks.size.coerceAtLeast(1)
            val gap = 2.dp
            val dotSize = ((maxWidth - gap * (columnCount - 1)) / columnCount).coerceAtMost(8.dp)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                repeat(rowCount) { rowIndex ->
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        if (horizontal) {
                            points.forEach { point -> ActivityDot(point, maxTokens, dotSize) }
                        } else {
                            weeks.forEach { week ->
                                week.getOrNull(rowIndex)?.let { ActivityDot(it, maxTokens, dotSize) }
                            }
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.settings_token_stats_activity_empty), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(Spacing.xs))
            listOf(0.15f, 0.35f, 0.6f, 0.85f, 1f).forEach { fraction ->
                Box(
                    Modifier
                        .padding(horizontal = 1.dp)
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(lerp(MaterialTheme.semanticColors.subtleBorder, INPUT_COLOR, fraction))
                )
            }
            Spacer(Modifier.width(Spacing.xs))
            Text(stringResource(R.string.settings_token_stats_activity_busy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ActivityDot(point: DayCallStats, maxTokens: Long, size: androidx.compose.ui.unit.Dp) {
    val tokens = point.inputTokens + point.outputTokens
    val fraction = if (tokens > 0) (tokens.toFloat() / maxTokens).coerceIn(0f, 1f) else 0f
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                if (tokens == 0L) MaterialTheme.semanticColors.subtleBorder
                else lerp(MaterialTheme.semanticColors.subtleBorder, INPUT_COLOR, fraction)
            )
    )
}

@Composable
internal fun RequestHealthTimeline(trend: List<DayCallStats>, period: TokenStatsPeriod) {
    val isHourly = period == TokenStatsPeriod.TODAY
    val placeholderCount = when (period) {
        TokenStatsPeriod.TODAY -> 24
        TokenStatsPeriod.LAST_7_DAYS -> 7
        TokenStatsPeriod.LAST_30_DAYS -> 30
        TokenStatsPeriod.ALL -> 364
    }
    val hasData = trend.isNotEmpty()
    val points = trend.takeLast(placeholderCount).ifEmpty {
        List(placeholderCount) { DayCallStats(0, 0, 0, 0, 0, 0, null, null) }
    }
    val totalCancelled = points.sumOf { it.cancelled }
    val completedCalls = points.sumOf { it.calls - it.cancelled }
    val totalErrors = points.sumOf { it.errors }
    val totalSuccesses = (completedCalls - totalErrors).coerceAtLeast(0)
    SettingsGroupHeader(text = stringResource(R.string.settings_token_stats_health_timeline))
    SettingsGroup {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = Spacing.md)) {
            Text(
                text = if (hasData && completedCalls > 0) String.format(Locale.getDefault(), "%.1f%%", totalSuccesses * 100.0 / completedCalls) else "-",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = when {
                    completedCalls == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
                    totalErrors == 0 -> SUCCESS_COLOR
                    else -> WARNING_COLOR
                }
            )
            Text(
                text = stringResource(R.string.settings_token_stats_health_counts, totalSuccesses, totalErrors, totalCancelled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(Spacing.sm))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val weeks = points.chunked(7)
                val horizontal = isHourly || points.size <= 30
                val rowCount = if (horizontal) 1 else 7
                val columnCount = if (horizontal) points.size.coerceAtLeast(1) else weeks.size.coerceAtLeast(1)
                val gap = 2.dp
                val dotSize = ((maxWidth - gap * (columnCount - 1)) / columnCount).coerceAtMost(8.dp)
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    repeat(rowCount) { rowIndex ->
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            val rowPoints = if (horizontal) points else weeks.mapNotNull { it.getOrNull(rowIndex) }
                            rowPoints.forEach { point -> HealthDot(point, dotSize) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.settings_token_stats_health_unhealthy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(Spacing.xs))
                listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f).forEach { fraction ->
                    Box(
                        Modifier
                            .padding(horizontal = 1.dp)
                            .size(9.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(lerp(ERROR_COLOR, SUCCESS_COLOR, fraction))
                    )
                }
                Spacer(Modifier.width(Spacing.xs))
                Text(stringResource(R.string.settings_token_stats_health_healthy), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun HealthDot(point: DayCallStats, size: androidx.compose.ui.unit.Dp) {
    val measuredCalls = point.calls - point.cancelled
    val successRate = if (measuredCalls > 0) {
        ((measuredCalls - point.errors).toFloat() / measuredCalls).coerceIn(0f, 1f)
    } else null
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                successRate?.let { lerp(ERROR_COLOR, SUCCESS_COLOR, it) }
                    ?: MaterialTheme.semanticColors.subtleBorder
            )
    )
}
