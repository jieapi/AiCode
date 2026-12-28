package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.MarkdownContent
import com.aicode.core.ui.McpPill
import com.aicode.core.ui.THUMBNAIL_MAX_EDGE
import com.aicode.core.ui.decodeSampledBitmap
import com.aicode.feature.plugin.data.index.PluginReleaseNote
import com.aicode.feature.plugin.data.index.PluginStoreRankSlot
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Code
import compose.icons.feathericons.Download
import compose.icons.feathericons.Package
import compose.icons.feathericons.Star
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.aicode.core.ui.AppIcon

@Composable
internal fun pluginVersionText(version: String?): String =
    version?.let { "v$it" } ?: stringResource(R.string.plugins_store_version_latest)

/** 已安装且商店有新版本时的版本变化提示；无更新时返回 null。 */
@Composable
internal fun PluginStoreItem.updateVersionTransition(): String? =
    if (updateAvailable && installedVersion != null) {
        stringResource(
            R.string.plugins_update_version_transition,
            installedVersion.orEmpty(),
            plugin.version.orEmpty()
        )
    } else {
        null
    }

@Composable
internal fun StorePluginLogo(
    url: String?,
    viewModel: PluginStoreViewModel,
    iconSize: Dp,
    shape: Shape,
    refreshVersion: Long
) {
    val bitmap = remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url, refreshVersion) {
        val imageUrl = url?.takeIf { it.startsWith("https://", ignoreCase = true) }
            ?: return@LaunchedEffect
        val cached = viewModel.readPluginLogoCache(imageUrl)
        val cachedBitmap = cached?.let { entry ->
            withContext(Dispatchers.IO) { decodeSampledBitmap(entry.file.absolutePath, THUMBNAIL_MAX_EDGE) }
        }
        bitmap.value = cachedBitmap
        if (cached?.isFresh == true) return@LaunchedEffect

        val refreshed = viewModel.refreshPluginLogo(imageUrl) ?: return@LaunchedEffect
        if (cachedBitmap == null || refreshed.lastModified != cached.lastModified) {
            bitmap.value = withContext(Dispatchers.IO) {
                decodeSampledBitmap(refreshed.file.absolutePath, THUMBNAIL_MAX_EDGE)
            }
        }
    }
    val loaded = bitmap.value
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().clip(shape)
        )
    } else {
        AppIcon(
            imageVector = FeatherIcons.Package,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** 商店列表与已安装列表同版式：图标 + 名称 + 作者/版本 + 简介；商店不需要开关。 */
@Composable
internal fun StorePluginRow(
    item: PluginStoreItem,
    rankEntry: PluginStoreTrendingEntry?,
    languageTag: String,
    viewModel: PluginStoreViewModel,
    refreshVersion: Long,
    onClick: () -> Unit
) {
    val versionTransition = item.updateVersionTransition()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = Spacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(Radius.mdLarge)
                ),
            contentAlignment = Alignment.Center
        ) {
            StorePluginLogo(
                url = item.plugin.logo,
                viewModel = viewModel,
                iconSize = 24.dp,
                shape = RoundedCornerShape(Radius.mdLarge),
                refreshVersion = refreshVersion
            )
        }

        Spacer(modifier = Modifier.width(Spacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.plugin.name.resolve(languageTag),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                rankEntry?.let { entry ->
                    TrendRankMedal(entry = entry)
                    Spacer(modifier = Modifier.width(Spacing.xs))
                }
                McpPill(
                    text = item.plugin.author,
                    textColor = if (item.official) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.semanticColors.onWarningContainer,
                    backgroundColor = if (item.official) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.semanticColors.warningContainer,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (versionTransition != null) "· $versionTransition"
                    else "· ${pluginVersionText(item.plugin.version)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (versionTransition != null) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = item.plugin.description.resolve(languageTag),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.semanticColors.subtleText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        AppIcon(
            imageVector = FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.semanticColors.subtleText,
            modifier = Modifier.size(18.dp)
        )
    }
}

/** 热榜名次勋章：统一 `#名次` 编号；前 10 名按趋势位 / 推荐位着色，其余用中性色。 */
@Composable
private fun TrendRankMedal(entry: PluginStoreTrendingEntry, modifier: Modifier = Modifier) {
    val container: Color
    val content: Color
    when (entry.slot) {
        PluginStoreRankSlot.RECOMMENDATION -> {
            container = MaterialTheme.colorScheme.tertiaryContainer
            content = MaterialTheme.colorScheme.onTertiaryContainer
        }
        PluginStoreRankSlot.TREND -> {
            container = MaterialTheme.colorScheme.primaryContainer
            content = MaterialTheme.colorScheme.onPrimaryContainer
        }
        null -> {
            container = MaterialTheme.semanticColors.capsuleSurface
            content = MaterialTheme.colorScheme.onSurfaceVariant
        }
    }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 24.dp)
            .background(container, RoundedCornerShape(Radius.pill))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "#${entry.rank}",
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = content,
            maxLines = 1
        )
    }
}

/** 商店详情顶部指标：下载量、星标与最低插件接口版本；仓库信息拉取期间只给占位与转圈。 */
@Composable
internal fun StoreMetricsCard(item: PluginStoreItem, statsState: PluginRepoStatsUiState?) {
    val stats = statsState?.stats
    val loading = statsState == null || (statsState.loading && stats == null)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StoreMetricCell(
                icon = FeatherIcons.Download,
                value = stats?.downloads?.let(::formatPluginCount),
                label = stringResource(R.string.plugins_store_metric_downloads),
                loading = loading
            )
            StoreMetricDivider()
            StoreMetricCell(
                icon = FeatherIcons.Star,
                value = stats?.stars?.toLong()?.let(::formatPluginCount),
                label = stringResource(R.string.plugins_store_metric_stars),
                loading = loading
            )
            StoreMetricDivider()
            StoreMetricCell(
                icon = FeatherIcons.Code,
                value = item.plugin.minPluginApiVersion?.let { "≥ $it" },
                label = stringResource(R.string.plugins_store_metric_plugin_api),
                loading = false
            )
        }
    }
}

@Composable
private fun RowScope.StoreMetricCell(
    icon: ImageVector,
    value: String?,
    label: String,
    loading: Boolean
) {
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (loading) {
            Box(modifier = Modifier.height(18.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.5.dp)
            }
        } else {
            AppIcon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.height(Spacing.xs))
        Text(
            text = value ?: "—",
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun StoreMetricDivider() {
    VerticalDivider(
        modifier = Modifier.height(36.dp),
        color = MaterialTheme.semanticColors.subtleBorder
    )
}

@Composable
internal fun PluginReleaseCard(release: PluginReleaseNote) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                McpPill(
                    text = release.tag.ifBlank { "—" },
                    textColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    backgroundColor = MaterialTheme.colorScheme.secondaryContainer
                )
                if (release.prerelease) {
                    Spacer(modifier = Modifier.width(6.dp))
                    McpPill(
                        text = stringResource(R.string.plugins_store_changelog_prerelease),
                        textColor = MaterialTheme.semanticColors.onWarningContainer,
                        backgroundColor = MaterialTheme.semanticColors.warningContainer
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                releaseDateText(release.publishedAt)?.let { date ->
                    Text(
                        text = date,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            }
            release.title?.takeIf { it.isNotBlank() && it != release.tag }?.let { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (release.body.isNotBlank()) {
                MarkdownContent(
                    text = release.body,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                    compact = true
                )
            }
        }
    }
}

private fun releaseDateText(value: String?): String? = value?.let {
    runCatching { java.time.OffsetDateTime.parse(it).toLocalDate().toString() }.getOrNull()
}

private fun formatPluginCount(value: Long): String = when {
    value >= 1_000_000L -> formatCountUnit(value, 1_000_000.0, "M")
    value >= 1_000L -> formatCountUnit(value, 1_000.0, "k")
    else -> value.toString()
}

private fun formatCountUnit(value: Long, divisor: Double, unit: String): String =
    "%.1f".format(value / divisor).removeSuffix(".0") + unit

@Composable
internal fun StoreHeaderCard(
    item: PluginStoreItem,
    languageTag: String,
    viewModel: PluginStoreViewModel,
    refreshVersion: Long
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.semanticColors.cardSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(Radius.lg)
                    ),
                contentAlignment = Alignment.Center
            ) {
                StorePluginLogo(
                    url = item.plugin.logo,
                    viewModel = viewModel,
                    iconSize = 30.dp,
                    shape = RoundedCornerShape(Radius.lg),
                    refreshVersion = refreshVersion
                )
            }
            Spacer(modifier = Modifier.width(Spacing.lg))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.plugin.name.resolve(languageTag),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!item.official) {
                        Spacer(modifier = Modifier.width(6.dp))
                        McpPill(
                            text = stringResource(R.string.plugins_store_badge_unofficial),
                            textColor = MaterialTheme.semanticColors.onWarningContainer,
                            backgroundColor = MaterialTheme.semanticColors.warningContainer
                        )
                    }
                }
                Spacer(modifier = Modifier.height(Spacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StoreHeaderMeta(
                        value = item.plugin.author,
                        label = stringResource(R.string.plugins_store_developer_label),
                        modifier = Modifier.weight(1f)
                    )
                    VerticalDivider(
                        modifier = Modifier
                            .height(30.dp)
                            .padding(horizontal = Spacing.md),
                        color = MaterialTheme.semanticColors.subtleBorder
                    )
                    StoreHeaderMeta(
                        value = item.updateVersionTransition()
                            ?: pluginVersionText(item.plugin.version),
                        label = stringResource(R.string.plugins_store_version_label),
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun StoreHeaderMeta(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun StoreInfoValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.semanticColors.subtleText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 190.dp)
    )
}
