package com.aicode.feature.plugin.presentation

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.SegmentedTabs
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.core.ui.THUMBNAIL_MAX_EDGE
import com.aicode.core.ui.decodeSampledBitmap
import com.aicode.feature.agent.presentation.component.MarkdownContent
import com.aicode.feature.plugin.data.index.PluginReleaseNote
import com.aicode.feature.plugin.data.index.PluginTags
import com.aicode.feature.settings.presentation.component.LazyGroupItem
import com.aicode.feature.settings.presentation.component.McpPill
import com.aicode.feature.settings.presentation.component.ModelSearchField
import com.aicode.feature.settings.presentation.component.SettingsDivider
import com.aicode.feature.settings.presentation.component.SettingsEmptyState
import com.aicode.feature.settings.presentation.component.SettingsGroup
import com.aicode.feature.settings.presentation.component.SettingsGroupHeader
import com.aicode.feature.settings.presentation.component.SettingsRow
import com.aicode.feature.settings.presentation.component.openUrl
import com.aicode.feature.settings.presentation.component.settingsPageBackground
import java.net.URI
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Book
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.CloudOff
import compose.icons.feathericons.Code
import compose.icons.feathericons.Download
import compose.icons.feathericons.Github
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Package
import compose.icons.feathericons.Server
import compose.icons.feathericons.ShoppingBag
import compose.icons.feathericons.Star
import compose.icons.feathericons.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 非官方徽标固定用黄色，与主题主色区分开。 */
private val UnofficialBadgeBackground = Color(0xFFFFE082)
private val UnofficialBadgeText = Color(0xFF5C4300)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginStoreSection(
    onShowPreview: (PluginStorePreview) -> Unit,
    onOpenDetail: (PluginStoreItem) -> Unit,
    viewModel: PluginStoreViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val languageTag = currentLanguageTag()
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.preview) {
        state.preview?.let { preview ->
            onShowPreview(preview)
            viewModel.consumePreview()
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.refreshResult.collect { failed ->
            val message = if (failed > 0) {
                context.getString(R.string.plugins_store_refresh_done_failed, failed)
            } else {
                context.getString(R.string.plugins_store_refresh_done)
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val availableTags = remember(state.items) {
        val present = state.items.flatMap { it.plugin.tags }.toSet()
        PluginTags.ORDER.filter { it in present }
    }
    LaunchedEffect(availableTags, selectedTag) {
        val activeTag = selectedTag
        if (activeTag != null && activeTag !in availableTags) selectedTag = null
    }

    val activeTag = selectedTag
    val filteredItems = remember(state.items, searchQuery, activeTag, languageTag) {
        val query = searchQuery.trim().lowercase()
        state.items.filter { item ->
            val matchesQuery = query.isEmpty() ||
                item.plugin.name.resolve(languageTag).lowercase().contains(query) ||
                item.plugin.id.lowercase().contains(query) ||
                item.plugin.author.lowercase().contains(query) ||
                item.plugin.description.resolve(languageTag).lowercase().contains(query)
            val matchesTag = activeTag == null || activeTag in item.plugin.tags
            matchesQuery && matchesTag
        }
    }
    // 安装/下载错误归属具体插件，只在该插件详情页展示；整页错误只处理索引错误。
    val indexError = state.error?.takeIf { it.itemKey == null }

    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            when {
                state.loading && state.items.isEmpty() -> item(key = "loading", contentType = "loading") {
                    Box(
                        modifier = Modifier.fillParentMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    }
                }
                indexError != null && state.items.isEmpty() -> item(key = "error", contentType = "empty") {
                    StoreErrorState(
                        error = indexError,
                        onRetry = viewModel::refresh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl, vertical = 48.dp)
                    )
                }
                state.items.isEmpty() -> item(key = "empty", contentType = "empty") {
                    SettingsEmptyState(
                        icon = FeatherIcons.ShoppingBag,
                        title = stringResource(R.string.plugins_store_empty_title),
                        hint = stringResource(R.string.plugins_store_empty_hint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl, vertical = 48.dp)
                    )
                }
                else -> {
                    if (state.items.size >= 3) {
                        item(key = "search", contentType = "search") {
                            ModelSearchField(
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                placeholder = stringResource(R.string.plugins_search_placeholder),
                                modifier = Modifier.padding(bottom = Spacing.xs)
                            )
                        }
                    }
                    if (availableTags.isNotEmpty()) {
                        item(key = "tags", contentType = "tags") {
                            PluginTagFilterRow(
                                tags = availableTags,
                                selected = selectedTag,
                                onSelect = { selectedTag = it },
                                modifier = Modifier.padding(bottom = Spacing.xs)
                            )
                        }
                    }
                    if (filteredItems.isEmpty()) {
                        item(key = "search-empty", contentType = "empty") {
                            PluginSearchEmptyState()
                        }
                    } else {
                        itemsIndexed(
                            items = filteredItems,
                            key = { _, item -> "${item.source.id}:${item.plugin.id}" },
                            contentType = { _, _ -> "store-row" }
                        ) { index, item ->
                            LazyGroupItem(index = index, lastIndex = filteredItems.lastIndex) {
                                StorePluginRow(
                                    item = item,
                                    languageTag = languageTag,
                                    viewModel = viewModel,
                                    refreshVersion = state.logoRefreshVersion,
                                    onClick = { onOpenDetail(item) }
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
private fun pluginVersionText(version: String?): String =
    version?.let { "v$it" } ?: stringResource(R.string.plugins_store_version_latest)

@Composable
private fun StorePluginLogo(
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
        Icon(
            imageVector = FeatherIcons.Package,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** 商店顶部的横向分类筛选：固定顺序展示存在的标签，选中项用主题色胶囊区分。 */
@Composable
private fun PluginTagFilterRow(
    tags: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        item(key = "all") {
            PluginTagChip(
                text = stringResource(R.string.plugins_store_tag_all),
                selected = selected == null,
                onClick = { onSelect(null) }
            )
        }
        items(tags, key = { it }) { tag ->
            PluginTagChip(
                text = pluginTagLabel(tag),
                selected = selected == tag,
                onClick = { onSelect(if (selected == tag) null else tag) }
            )
        }
    }
}

@Composable
private fun PluginTagChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(Radius.pill),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.semanticColors.capsuleSurface,
        contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
        else MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun pluginTagLabel(tag: String): String = when (tag) {
    PluginTags.PROVIDER -> stringResource(R.string.plugins_store_tag_provider)
    PluginTags.TOOL -> stringResource(R.string.plugins_store_tag_tool)
    PluginTags.SKILL -> stringResource(R.string.plugins_store_tag_skill)
    PluginTags.AGENT -> stringResource(R.string.plugins_store_tag_agent)
    PluginTags.MCP -> stringResource(R.string.plugins_store_tag_mcp)
    PluginTags.UI -> stringResource(R.string.plugins_store_tag_ui)
    PluginTags.INTEGRATION -> stringResource(R.string.plugins_store_tag_integration)
    PluginTags.EDITOR -> stringResource(R.string.plugins_store_tag_editor)
    PluginTags.OTHER -> stringResource(R.string.plugins_store_tag_other)
    else -> tag
}

@Composable
private fun pluginTagText(tags: List<String>): String {
    val labels = mutableListOf<String>()
    for (tag in tags) labels += pluginTagLabel(tag)
    return labels.joinToString(" · ")
}

/** 商店列表与已安装列表同版式：图标 + 名称 + 作者/版本 + 简介；商店不需要开关。 */
@Composable
private fun StorePluginRow(
    item: PluginStoreItem,
    languageTag: String,
    viewModel: PluginStoreViewModel,
    refreshVersion: Long,
    onClick: () -> Unit
) {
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.plugin.name.resolve(languageTag),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!item.official) {
                    Spacer(modifier = Modifier.width(6.dp))
                    McpPill(
                        text = stringResource(R.string.plugins_store_badge_unofficial),
                        textColor = UnofficialBadgeText,
                        backgroundColor = UnofficialBadgeBackground
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = listOf(item.plugin.author, pluginVersionText(item.plugin.version))
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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

        Icon(
            imageVector = FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.semanticColors.subtleText,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
internal fun PluginStoreDetailSection(
    item: PluginStoreItem,
    onShowPreview: (PluginStorePreview) -> Unit,
    viewModel: PluginStoreViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val latest = state.items.firstOrNull {
        it.source.id == item.source.id && it.plugin.id == item.plugin.id
    } ?: item
    val languageTag = currentLanguageTag()
    val installing = state.installingItemKey == latest.storeItemKey()
    var confirmingUnofficialInstall by rememberSaveable(latest.source.id, latest.plugin.id) {
        mutableStateOf(false)
    }
    var selectedTab by rememberSaveable(latest.source.id, latest.plugin.id) { mutableIntStateOf(0) }
    val repoStatsState = state.repoStatsByItemKey[latest.repoStatsKey()]
    // 安装/下载错误归属具体插件，只在该插件详情页展示；整页错误只处理索引错误。
    val installError = state.error?.takeIf {
        it.itemKey == latest.storeItemKey() &&
            (it.code == PluginStoreErrorCode.DOWNLOAD_FAILED ||
                it.code == PluginStoreErrorCode.NO_COMPATIBLE_RELEASE ||
                it.code == PluginStoreErrorCode.PREVIEW_FAILED)
    }

    LaunchedEffect(state.preview) {
        // 预览是全局单槽状态；只弹出当前插件的预览，避免 A 的安装结果覆盖到 B 的详情页。
        val preview = state.preview?.takeIf {
            it.preview.manifest.id == latest.plugin.id && it.origin.sourceId == latest.source.id
        }
            ?: return@LaunchedEffect
        onShowPreview(preview)
        viewModel.consumePreview()
    }

    // 进入详情页按需拉取一次仓库信息；同一插件在 1 小时缓存内不会重复请求。
    LaunchedEffect(latest.source.id, latest.plugin.id, latest.plugin.repository) {
        viewModel.loadRepoStats(latest)
    }

    val contentBottomPadding = if (installing || installError != null) 160.dp else 104.dp
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg)
                .padding(top = Spacing.md, bottom = contentBottomPadding)
        ) {
            StoreHeaderCard(
                item = latest,
                languageTag = languageTag,
                viewModel = viewModel,
                refreshVersion = state.logoRefreshVersion
            )

            Spacer(modifier = Modifier.height(Spacing.sm))
            StoreMetricsCard(item = latest, statsState = repoStatsState)

            Spacer(modifier = Modifier.height(Spacing.md))
            SegmentedTabs(
                selected = selectedTab,
                labels = listOf(
                    stringResource(R.string.plugins_store_tab_overview),
                    stringResource(R.string.plugins_store_tab_changelog)
                ),
                onSelect = { selectedTab = it }
            )
            Spacer(modifier = Modifier.height(Spacing.sm))

            if (selectedTab == 0) {
                StoreOverviewContent(item = latest, languageTag = languageTag)
            } else {
                StoreChangelogContent(
                    state = repoStatsState,
                    onRetry = { viewModel.loadRepoStats(latest, forceRefresh = true) }
                )
            }
        }

        StoreInstallBar(
            item = latest,
            installing = installing,
            progress = state.downloadProgress,
            error = installError,
            onInstall = {
                if (latest.official) viewModel.install(latest)
                else confirmingUnofficialInstall = true
            },
            onCancel = viewModel::cancelInstall,
            onRetry = {
                if (latest.official) viewModel.install(latest)
                else confirmingUnofficialInstall = true
            },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (confirmingUnofficialInstall) {
        UnofficialPluginInstallSheet(
            item = latest,
            viewModel = viewModel,
            refreshVersion = state.logoRefreshVersion,
            onInstall = {
                confirmingUnofficialInstall = false
                viewModel.install(latest, confirmedUnofficial = true)
            },
            onDismiss = { confirmingUnofficialInstall = false }
        )
    }
}

/** 商店详情顶部指标：下载量、星标、版本与最低插件接口版本；仓库信息拉取期间只给占位与转圈。 */
@Composable
private fun StoreMetricsCard(item: PluginStoreItem, statsState: PluginRepoStatsUiState?) {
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
                icon = FeatherIcons.Package,
                value = pluginVersionText(item.plugin.version),
                label = stringResource(R.string.plugins_store_metric_version),
                loading = false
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
            Icon(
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
private fun StoreOverviewContent(item: PluginStoreItem, languageTag: String) {
    val context = LocalContext.current
    SettingsGroupHeader(text = stringResource(R.string.plugins_section_summary))
    SettingsGroup {
        Text(
            text = item.plugin.description.resolve(languageTag),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.lg)
        )
    }

    SettingsGroupHeader(text = stringResource(R.string.plugins_section_info))
    SettingsGroup {
        SettingsRow(
            icon = FeatherIcons.Tag,
            title = stringResource(R.string.plugins_store_detail_version),
            trailing = { StoreInfoValue(pluginVersionText(item.plugin.version)) }
        )
        if (item.plugin.tags.isNotEmpty()) {
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Package,
                title = stringResource(R.string.plugins_store_detail_tags),
                trailing = { StoreInfoValue(pluginTagText(item.plugin.tags)) }
            )
        }
        SettingsDivider()
        SettingsRow(
            icon = FeatherIcons.Github,
            title = stringResource(R.string.plugins_store_detail_source),
            onClick = { openUrl(context, item.plugin.repository) }
        )
        item.plugin.license?.let { license ->
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Book,
                title = stringResource(R.string.plugins_store_detail_license),
                trailing = { StoreInfoValue(license) }
            )
        }
        item.plugin.homepage?.let { homepage ->
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Globe,
                title = stringResource(R.string.plugins_store_detail_homepage),
                onClick = { openUrl(context, homepage) }
            )
        }
        SettingsDivider()
        SettingsRow(
            icon = FeatherIcons.Server,
            title = stringResource(R.string.plugins_store_detail_index_source),
            trailing = { StoreInfoValue(item.source.name) }
        )
    }
}

@Composable
private fun StoreChangelogContent(state: PluginRepoStatsUiState?, onRetry: () -> Unit) {
    val stats = state?.stats
    val releases = stats?.releases.orEmpty()
    when {
        state == null || (state.loading && stats == null) -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 48.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        releases.isEmpty() && state?.failed == true -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = stringResource(R.string.plugins_store_changelog_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = onRetry) {
                    Text(stringResource(R.string.plugins_store_retry))
                }
            }
        }
        releases.isEmpty() -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 40.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(R.string.plugins_store_changelog_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        else -> {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                releases.forEach { release ->
                    PluginReleaseCard(release)
                }
                if (stats?.stale == true) {
                    Text(
                        text = stringResource(R.string.plugins_store_changelog_cached),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.semanticColors.subtleText,
                        modifier = Modifier.padding(start = Spacing.xs)
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginReleaseCard(release: PluginReleaseNote) {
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

@Composable
private fun StoreInstallBar(
    item: PluginStoreItem,
    installing: Boolean,
    progress: Float?,
    error: PluginStoreError?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = settingsPageBackground()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            if (installing) {
                if (progress == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = stringResource(R.string.plugins_store_download_preparing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = stringResource(R.string.plugins_store_download_progress, (progress * 100).toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (error != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Icon(
                        imageVector = FeatherIcons.AlertCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = storeErrorMessage(error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onRetry) {
                        Text(stringResource(R.string.plugins_store_retry))
                    }
                }
            }
            Button(
                onClick = onInstall,
                enabled = item.compatible && !installing &&
                    (item.installedVersion == null || item.updateAvailable),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(installButtonLabel(item = item, installing = installing))
            }
            if (installing) {
                TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.plugins_store_download_cancel))
                }
            }
        }
    }
}

@Composable
private fun installButtonLabel(item: PluginStoreItem, installing: Boolean): String = when {
    installing -> stringResource(R.string.plugins_installing)
    !item.compatible -> item.plugin.minPluginApiVersion?.let { minimum ->
        stringResource(R.string.plugins_store_requires_min_version, minimum)
    } ?: stringResource(R.string.plugins_store_incompatible)
    item.installedVersion != null && !item.updateAvailable -> stringResource(R.string.plugins_store_installed)
    item.updateAvailable -> stringResource(R.string.plugins_store_update)
    else -> stringResource(R.string.plugins_store_install)
}

private fun formatPluginCount(value: Long): String = when {
    value >= 1_000_000L -> "%.1fM".format(value / 1_000_000.0)
    value >= 1_000L -> "%.1fk".format(value / 1_000.0)
    else -> value.toString()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UnofficialPluginInstallSheet(
    item: PluginStoreItem,
    viewModel: PluginStoreViewModel,
    refreshVersion: Long,
    onInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    var step by rememberSaveable(item.source.id, item.plugin.id) { mutableStateOf(0) }
    var repositoryInput by rememberSaveable(item.source.id, item.plugin.id) { mutableStateOf("") }
    val repositoryValue = repositoryConfirmationValue(item.plugin.repository)
    val repositoryMatches = normalizeRepositoryInput(repositoryInput) ==
        normalizeRepositoryInput(item.plugin.repository)
    val languageTag = currentLanguageTag()
    val context = LocalContext.current
    val lastStep = 2

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.82f).dp)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                Text(
                    text = stringResource(R.string.plugins_unofficial_install_title, item.plugin.name.resolve(languageTag)),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.plugins_unofficial_install_step, step + 1),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                when (step) {
                    0 -> {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(64.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(Radius.mdLarge)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            StorePluginLogo(
                                url = item.plugin.logo,
                                viewModel = viewModel,
                                iconSize = 30.dp,
                                shape = RoundedCornerShape(Radius.mdLarge),
                                refreshVersion = refreshVersion
                            )
                        }
                        Text(
                            text = item.plugin.name.resolve(languageTag),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${pluginVersionText(item.plugin.version)} · ${item.plugin.author}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = item.plugin.description.resolve(languageTag),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.plugins_store_detail_source),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = repositoryValue,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    1 -> {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.semanticColors.warningContainer,
                            contentColor = MaterialTheme.semanticColors.onWarningContainer,
                            shape = RoundedCornerShape(Radius.mdLarge)
                        ) {
                            Row(
                                modifier = Modifier.padding(Spacing.md),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                verticalAlignment = Alignment.Top
                            ) {
                                Icon(FeatherIcons.AlertCircle, contentDescription = null)
                                Text(
                                    text = stringResource(R.string.plugins_unofficial_risk_notice),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Text(
                            text = stringResource(R.string.plugins_unofficial_risk_execution),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.plugins_unofficial_risk_source),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.plugins_unofficial_risk_files),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = RoundedCornerShape(Radius.mdLarge)
                        ) {
                            Column(
                                modifier = Modifier.padding(Spacing.md),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                            ) {
                                Text(
                                    text = stringResource(R.string.plugins_unofficial_risk_footer),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.plugins_store_detail_source) + "  " + item.plugin.repository,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    else -> {
                        Text(
                            text = stringResource(R.string.plugins_unofficial_repository_prompt),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        SelectionContainer {
                            Text(
                                text = repositoryValue,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        AppTextField(
                            value = repositoryInput,
                            onValueChange = { repositoryInput = it },
                            label = stringResource(R.string.plugins_install_repository_label),
                            placeholder = stringResource(R.string.plugins_repository_short_hint),
                            colors = dialogTextFieldColors(),
                            isError = repositoryInput.isNotBlank() && !repositoryMatches,
                            supportingText = {
                                if (repositoryInput.isNotBlank() && !repositoryMatches) {
                                    Text(stringResource(R.string.plugins_install_repository_mismatch))
                                }
                            }
                        )
                    }
                }
            }
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md)
            ) {
                Button(
                    onClick = { if (step == lastStep) onInstall() else step++ },
                    enabled = step != lastStep || repositoryMatches,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(
                            when {
                                step == lastStep -> R.string.plugins_install
                                step == 1 -> R.string.plugins_unofficial_acknowledge
                                else -> R.string.plugins_unofficial_continue
                            }
                        )
                    )
                }
            }
        }
    }
}

private fun repositoryConfirmationValue(repository: String): String {
    val uri = runCatching { URI(repository) }.getOrNull() ?: return repository
    if (!uri.host.equals("github.com", ignoreCase = true)) return repository
    return uri.path.trim('/').removeSuffix(".git")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StoreHeaderCard(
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
                            textColor = UnofficialBadgeText,
                            backgroundColor = UnofficialBadgeBackground
                        )
                    }
                }
                Text(
                    text = listOf(item.plugin.author, pluginVersionText(item.plugin.version))
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val description = item.plugin.description.resolve(languageTag)
                if (description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (item.plugin.tags.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        item.plugin.tags.take(4).forEach { tag ->
                            McpPill(
                                text = pluginTagLabel(tag),
                                textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                backgroundColor = MaterialTheme.semanticColors.capsuleSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreInfoValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.semanticColors.subtleText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 190.dp)
    )
}

/** 索引读取失败时的整页占位，与商店空态用同一套版式。 */
@Composable
private fun StoreErrorState(
    error: PluginStoreError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    SettingsEmptyState(
        icon = FeatherIcons.CloudOff,
        title = storeErrorMessage(error),
        actions = {
            TextButton(onClick = onRetry) {
                Text(stringResource(R.string.plugins_store_retry))
            }
        },
        modifier = modifier
    )
}

@Composable
private fun storeErrorMessage(error: PluginStoreError): String = when (error.code) {
    PluginStoreErrorCode.NETWORK -> stringResource(R.string.plugins_store_error_network)
    PluginStoreErrorCode.INVALID_INDEX -> stringResource(R.string.plugins_store_error_invalid)
    PluginStoreErrorCode.NO_COMPATIBLE_RELEASE -> stringResource(R.string.plugins_store_error_no_release)
    PluginStoreErrorCode.DOWNLOAD_FAILED -> stringResource(R.string.plugins_store_error_download)
    PluginStoreErrorCode.PREVIEW_FAILED -> error.pluginError?.let { pluginErrorMessage(it) }
        ?: stringResource(R.string.plugins_store_error_preview)
}
