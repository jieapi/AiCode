package com.aicode.feature.plugin.presentation

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.plugin.data.index.PluginTags
import com.aicode.feature.plugin.data.index.nextPluginStorePeriod
import com.aicode.core.ui.PluginStoreSkeleton
import com.aicode.core.ui.settingsPageBackground
import com.aicode.core.ui.LazyGroupItem
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.SettingsEmptyState
import compose.icons.FeatherIcons
import compose.icons.feathericons.CloudOff
import compose.icons.feathericons.ShoppingBag
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.aicode.core.ui.AppIcon
import com.aicode.core.ui.rememberNavigationBarBottomInset

/** 商店列表在分类标签之外的快捷筛选。 */
private enum class StoreQuickFilter { OFFICIAL, UPDATABLE, TRENDING }

/** 列表没有可显示的行时替代列表的状态。 */
private enum class StoreListState { Loading, IndexError, Empty, SearchEmpty }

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
    var selectedQuickFilter by rememberSaveable { mutableStateOf<StoreQuickFilter?>(null) }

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
    val trendingSelected = selectedQuickFilter == StoreQuickFilter.TRENDING
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(trendingSelected, viewModel, lifecycle) {
        if (trendingSelected) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                viewModel.onTrendingPeriodChanged()
                val now = System.currentTimeMillis()
                delay(nextPluginStorePeriod(now) - now)
            }
        }
    }
    val visibleItems = remember(state.items, state.trendingEntries, trendingSelected) {
        if (trendingSelected) state.trendingItems else state.items
    }
    val trendingRanks = remember(trendingSelected, state.trendingEntries) {
        if (trendingSelected) {
            state.trendingEntries.associateBy { it.itemKey }
        } else {
            emptyMap()
        }
    }
    val filteredItems = remember(visibleItems, searchQuery, activeTag, selectedQuickFilter, languageTag) {
        val query = searchQuery.trim().lowercase()
        visibleItems.filter { item ->
            val matchesQuery = query.isEmpty() ||
                item.plugin.name.resolve(languageTag).lowercase().contains(query) ||
                item.plugin.id.lowercase().contains(query) ||
                item.plugin.author.lowercase().contains(query) ||
                item.plugin.description.resolve(languageTag).lowercase().contains(query)
            val matchesFilter = when (selectedQuickFilter) {
                StoreQuickFilter.OFFICIAL -> item.official
                StoreQuickFilter.UPDATABLE -> item.updateAvailable && item.compatible
                StoreQuickFilter.TRENDING -> true
                null -> activeTag == null || activeTag in item.plugin.tags
            }
            matchesQuery && matchesFilter
        }
    }
    // 安装/下载错误归属具体插件，只在该插件详情页展示；整页错误只处理索引错误。
    val indexError = state.error?.takeIf { it.itemKey == null }

    // 吸顶表头（搜索框 + 分类栏）的实际高度：没有可显示的行时，状态内容要在表头与底部悬浮栏
    // 之间的空白区域里居中，需要把它们从可居中区域里扣掉。
    var searchHeaderPx by remember { mutableIntStateOf(0) }
    var filterHeaderPx by remember { mutableIntStateOf(0) }
    val headerReserve = with(LocalDensity.current) { (searchHeaderPx + filterHeaderPx).toDp() }
    val storeState = when {
        state.loading && state.items.isEmpty() -> StoreListState.Loading
        indexError != null && state.items.isEmpty() -> StoreListState.IndexError
        state.items.isEmpty() -> StoreListState.Empty
        filteredItems.isEmpty() -> StoreListState.SearchEmpty
        else -> null
    }
    val navBottom = rememberNavigationBarBottomInset()

    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = viewModel::refresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = PLUGIN_LIST_BOTTOM_RESERVE + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            // 搜索框与分类栏在首次加载期间就显示：用户可以提前输入关键词，页面结构也不会在加载
            // 完成后突然多出一块。分类中的插件标签要等索引到了才知道有哪些，加载期间先只显示固定项。
            stickyHeader(key = "search", contentType = "search") {
                ModelSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = stringResource(R.string.plugins_search_placeholder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(settingsPageBackground())
                        .onSizeChanged { searchHeaderPx = it.height }
                        .padding(bottom = Spacing.xs)
                )
            }
            stickyHeader(key = "tags", contentType = "tags") {
                PluginFilterRow(
                    tags = availableTags,
                    selectedTag = selectedTag,
                    selectedQuickFilter = selectedQuickFilter,
                    onSelectAll = {
                        selectedTag = null
                        selectedQuickFilter = null
                    },
                    onSelectQuickFilter = { filter ->
                        selectedQuickFilter =
                            if (selectedQuickFilter == filter) null else filter
                        selectedTag = null
                    },
                    onSelectTag = { tag ->
                        selectedTag = tag
                        selectedQuickFilter = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(settingsPageBackground())
                        .onSizeChanged { filterHeaderPx = it.height }
                        .padding(bottom = Spacing.xs)
                )
            }
            if (storeState == null) {
                items(
                    items = filteredItems,
                    key = { it.storeItemKey() },
                    contentType = { "store-row" }
                ) { item ->
                    LazyGroupItem {
                        StorePluginRow(
                            item = item,
                            rankEntry = trendingRanks[item.storeItemKey()],
                            languageTag = languageTag,
                            viewModel = viewModel,
                            refreshVersion = state.logoRefreshVersion,
                            onClick = { onOpenDetail(item) }
                        )
                    }
                }
            }
        }
        // 没有可显示的行时，状态内容叠在列表之上、在表头与底部悬浮栏之间的空白区域居中，
        // 不作为列表项排在表头正下方。
        when (storeState) {
            StoreListState.Loading -> PluginListStateContainer(top = headerReserve) {
                // 首次加载用与真实行同构的骨架屏占位，比居中转圈更能预示即将出现的内容。
                PluginStoreSkeleton(rows = 9, modifier = Modifier.fillMaxSize(), fillHeight = true)
            }
            StoreListState.IndexError -> indexError?.let { error ->
                PluginListStateContainer(top = headerReserve) {
                    // 索引加载失败不放单独的重试按钮，下拉刷新即可重试。
                    SettingsEmptyState(
                        icon = FeatherIcons.CloudOff,
                        title = storeErrorTitle(error),
                        hint = storeErrorHint(error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl)
                    )
                }
            }
            StoreListState.Empty -> PluginListStateContainer(top = headerReserve) {
                SettingsEmptyState(
                    icon = FeatherIcons.ShoppingBag,
                    title = stringResource(R.string.plugins_store_empty_title),
                    hint = stringResource(R.string.plugins_store_empty_hint),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xl)
                )
            }
            StoreListState.SearchEmpty -> PluginListStateContainer(top = headerReserve) {
                when {
                    !trendingSelected || visibleItems.isNotEmpty() -> PluginSearchEmptyState()
                    state.trendingLoading -> CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                    else -> SettingsEmptyState(
                        icon = FeatherIcons.ShoppingBag,
                        title = stringResource(R.string.plugins_store_trending_empty_title),
                        hint = stringResource(R.string.plugins_store_trending_empty_hint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl)
                    )
                }
            }
            null -> Unit
        }
    }
}

/** 商店与已安装页共用的横向筛选：固定顺序展示存在的标签，选中项用主题色胶囊区分。 */
@Composable
private fun PluginFilterRow(
    tags: List<String>,
    selectedTag: String?,
    selectedQuickFilter: StoreQuickFilter?,
    onSelectAll: () -> Unit,
    onSelectQuickFilter: (StoreQuickFilter) -> Unit,
    onSelectTag: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        item(key = "all") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_filter_all),
                selected = selectedTag == null && selectedQuickFilter == null,
                onClick = onSelectAll
            )
        }
        item(key = "official") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_store_tag_official),
                selected = selectedQuickFilter == StoreQuickFilter.OFFICIAL,
                onClick = { onSelectQuickFilter(StoreQuickFilter.OFFICIAL) }
            )
        }
        item(key = "updatable") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_store_tag_updatable),
                selected = selectedQuickFilter == StoreQuickFilter.UPDATABLE,
                onClick = { onSelectQuickFilter(StoreQuickFilter.UPDATABLE) }
            )
        }
        item(key = "trending") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_store_tag_trending),
                selected = selectedQuickFilter == StoreQuickFilter.TRENDING,
                onClick = { onSelectQuickFilter(StoreQuickFilter.TRENDING) }
            )
        }
        items(tags, key = { it }) { tag ->
            PluginFilterChip(
                text = pluginTagLabel(tag),
                selected = selectedQuickFilter == null && selectedTag == tag,
                onClick = { onSelectTag(if (selectedTag == tag) null else tag) }
            )
        }
    }
}

@Composable
internal fun PluginFilterChip(text: String, selected: Boolean, onClick: () -> Unit) {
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
internal fun pluginTagText(tags: List<String>): String {
    val labels = mutableListOf<String>()
    for (tag in tags) labels += pluginTagLabel(tag)
    return labels.joinToString(" · ")
}

/** 索引读取失败时的整页占位，与商店空态用同一套版式。 */
/** 列表页的索引错误标题：网络错误只说现象，原因放到 [storeErrorHint]。 */
@Composable
internal fun storeErrorTitle(error: PluginStoreError): String = when (error.code) {
    PluginStoreErrorCode.NETWORK -> stringResource(R.string.plugins_store_error_network_title)
    else -> storeErrorMessage(error)
}

/** 列表页索引错误的补充提示；只有网络错误需要提示用户排查方向。 */
@Composable
internal fun storeErrorHint(error: PluginStoreError): String? = when (error.code) {
    PluginStoreErrorCode.NETWORK -> stringResource(R.string.plugins_store_error_network_hint)
    else -> null
}

@Composable
internal fun storeErrorMessage(error: PluginStoreError): String = when (error.code) {
    PluginStoreErrorCode.NETWORK -> stringResource(R.string.plugins_store_error_network)
    PluginStoreErrorCode.INVALID_INDEX -> stringResource(R.string.plugins_store_error_invalid)
    PluginStoreErrorCode.NO_COMPATIBLE_RELEASE -> stringResource(R.string.plugins_store_error_no_release)
    PluginStoreErrorCode.DOWNLOAD_FAILED -> stringResource(R.string.plugins_store_error_download)
    PluginStoreErrorCode.PREVIEW_FAILED -> error.pluginError?.let { pluginErrorMessage(it) }
        ?: stringResource(R.string.plugins_store_error_preview)
}
