package com.aicode.feature.plugin.presentation

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.core.ui.FloatingTabBar
import com.aicode.core.ui.FloatingTabItem
import com.aicode.core.ui.SegmentedTabs
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginMcpServer
import com.aicode.feature.plugin.domain.PluginPage
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.runtime.PluginRuntimeStatus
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
import compose.icons.FeatherIcons
import compose.icons.feathericons.Activity
import compose.icons.feathericons.Book
import compose.icons.feathericons.BookOpen
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Cloud
import compose.icons.feathericons.Code
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Github
import compose.icons.feathericons.Image
import compose.icons.feathericons.MessageSquare
import compose.icons.feathericons.Monitor
import compose.icons.feathericons.Package
import compose.icons.feathericons.Search
import compose.icons.feathericons.Server
import compose.icons.feathericons.Settings
import compose.icons.feathericons.ShoppingBag
import compose.icons.feathericons.Tag
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.Tool
import compose.icons.feathericons.User
import compose.icons.feathericons.Users
import compose.icons.feathericons.Zap

/** 当前界面语言标签，用于挑选插件自带的多语言文本。 */
@Composable
internal fun currentLanguageTag(): String = LocalConfiguration.current.locales[0].toLanguageTag()

/** 展示用名称：清单可读时取本地化名称，否则（文件损坏等）退回插件 ID。 */
internal fun InstalledPlugin.displayName(languageTag: String): String =
    manifest?.name?.resolve(languageTag) ?: id

@Composable
internal fun mcpDescription(server: PluginMcpServer): String {
    val transport = stringResource(
        if (server.config.isStdio) R.string.plugins_mcp_transport_stdio else R.string.plugins_mcp_transport_http
    )
    val target = if (server.config.isStdio) {
        (listOfNotNull(server.config.command) + server.config.args).joinToString(" ")
    } else {
        server.config.url.orEmpty()
    }
    return if (target.isBlank()) transport else "$transport · $target"
}

/**
 * 设置 → 插件：底部 tab 切换「已安装」「开发中」（开启开发者侧载时）与「插件商店」。
 * 已安装列表保留搜索；条目显示名称、图标、版本/作者标签与启停开关，卸载入口在详情页右上角。
 */
@Composable
internal fun PluginsSection(
    plugins: List<InstalledPlugin>,
    loaded: Boolean,
    devMode: Boolean,
    devProjects: List<PluginDevProject>,
    devRootPath: String,
    refreshing: Boolean,
    devRefreshing: Boolean,
    onRefresh: () -> Unit,
    onRefreshRuntimeStatus: () -> Unit,
    onRefreshDevProjects: () -> Unit,
    onOpenDevDetail: (PluginDevProject) -> Unit,
    onSetDevEnabled: (PluginDevProject, Boolean) -> Unit,
    onOpenDetail: (InstalledPlugin) -> Unit,
    onToggleEnabled: (InstalledPlugin, Boolean) -> Unit,
    onShowStorePreview: (PluginStorePreview) -> Unit,
    onOpenStoreDetail: (PluginStoreItem) -> Unit
) {
    if (!loaded) return

    val languageTag = currentLanguageTag()
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val storeViewModel: PluginStoreViewModel = hiltViewModel()
    val storeState by storeViewModel.state.collectAsStateWithLifecycle()
    val pageCount = if (devMode) 3 else 2
    val installedListState = rememberLazyListState()
    val devListState = rememberLazyListState()
    val lifecycleOwner = LocalLifecycleOwner.current

    // 运行时状态取决于容器 rootfs 与初始化标记，从终端返回或切换回前台后需要重新检测。
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onRefreshRuntimeStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 开发者侧载开关会改变 tab 数量；连同底栏一起重建，避免底栏内部缓存的 tab 位置残留。
        key(pageCount) {
            val pagerState = rememberPagerState { pageCount }
            LaunchedEffect(pagerState.currentPage) {
                if (pagerState.currentPage == pageCount - 1) storeViewModel.openStore()
            }
            val listScrolling by remember {
                derivedStateOf {
                    when {
                        pagerState.currentPage == 0 -> installedListState.isScrollInProgress
                        pageCount == 3 && pagerState.currentPage == 1 -> devListState.isScrollInProgress
                        else -> false
                    }
                }
            }

            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when {
                    page == 0 -> InstalledPluginsPage(
                        plugins = plugins,
                        languageTag = languageTag,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        listState = installedListState,
                        updates = storeState.updatesByPluginId,
                        refreshing = refreshing,
                        onRefresh = {
                            onRefresh()
                            storeViewModel.refresh()
                        },
                        onOpenDetail = onOpenDetail,
                        onToggleEnabled = onToggleEnabled
                    )
                    pageCount == 3 && page == 1 -> DevPluginsPage(
                        projects = devProjects,
                        plugins = plugins,
                        devRootPath = devRootPath,
                        listState = devListState,
                        refreshing = devRefreshing,
                        onRefresh = onRefreshDevProjects,
                        onOpenDetail = onOpenDevDetail,
                        onSetEnabled = onSetDevEnabled
                    )
                    else -> PluginStorePage(
                        onShowPreview = onShowStorePreview,
                        onOpenDetail = onOpenStoreDetail,
                        viewModel = storeViewModel
                    )
                }
            }

            FloatingTabBar(
                pagerState = pagerState,
                items = buildList {
                    add(FloatingTabItem(FeatherIcons.Package, stringResource(R.string.plugins_tab_installed)))
                    if (devMode) {
                        add(FloatingTabItem(FeatherIcons.Code, stringResource(R.string.plugins_tab_dev)))
                    }
                    add(FloatingTabItem(FeatherIcons.ShoppingBag, stringResource(R.string.plugins_tab_store)))
                },
                maskColor = settingsPageBackground(),
                isScrolling = listScrolling,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstalledPluginsPage(
    plugins: List<InstalledPlugin>,
    languageTag: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    listState: LazyListState,
    updates: Map<String, PluginStoreItem>,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenDetail: (InstalledPlugin) -> Unit,
    onToggleEnabled: (InstalledPlugin, Boolean) -> Unit
) {
    var selectedFilter by rememberSaveable { mutableStateOf(InstalledPluginFilter.ALL) }
    val filteredPlugins = remember(plugins, searchQuery, selectedFilter, languageTag) {
        val query = searchQuery.trim().lowercase()
        plugins.filter { plugin ->
            val matchesFilter = when (selectedFilter) {
                InstalledPluginFilter.ALL -> true
                InstalledPluginFilter.ENABLED -> plugin.record.enabled
                InstalledPluginFilter.DISABLED -> !plugin.record.enabled
            }
            val matchesQuery = query.isEmpty() ||
                plugin.displayName(languageTag).lowercase().contains(query) ||
                plugin.id.lowercase().contains(query) ||
                plugin.manifest?.publisher?.lowercase()?.contains(query) == true ||
                plugin.manifest?.description?.resolve(languageTag)?.lowercase()?.contains(query) == true
            matchesFilter && matchesQuery
        }
    }

    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (plugins.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    SettingsEmptyState(
                        icon = FeatherIcons.Package,
                        title = stringResource(R.string.plugins_empty_title),
                        hint = stringResource(R.string.plugins_empty_hint),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl, vertical = 48.dp)
                    )
                }
            }
            if (plugins.isNotEmpty()) {
                item(key = "search", contentType = "search") {
                    ModelSearchField(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        placeholder = stringResource(R.string.plugins_search_placeholder),
                        modifier = Modifier.padding(bottom = Spacing.xs)
                    )
                }
            }
            if (plugins.isNotEmpty()) {
                item(key = "filter", contentType = "filter") {
                    InstalledPluginFilterRow(
                        selected = selectedFilter,
                        onSelect = { selectedFilter = it },
                        modifier = Modifier.padding(bottom = Spacing.xs)
                    )
                }
            }

            if (filteredPlugins.isEmpty() && plugins.isNotEmpty()) {
                item(key = "search-empty", contentType = "empty") {
                    PluginSearchEmptyState()
                }
            } else {
                itemsIndexed(
                    items = filteredPlugins,
                    key = { _, plugin -> plugin.id },
                    contentType = { _, _ -> "plugin-row" }
                ) { index, plugin ->
                    LazyGroupItem(index = index, lastIndex = filteredPlugins.lastIndex) {
                        PluginRow(
                            plugin = plugin,
                            languageTag = languageTag,
                            update = updates[plugin.id],
                            onToggleEnabled = { onToggleEnabled(plugin, it) },
                            onClick = { onOpenDetail(plugin) }
                        )
                    }
                }
            }
        }
    }
}

/** 已安装列表的启停状态筛选。 */
private enum class InstalledPluginFilter { ALL, ENABLED, DISABLED }

@Composable
private fun InstalledPluginFilterRow(
    selected: InstalledPluginFilter,
    onSelect: (InstalledPluginFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        item(key = "all") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_filter_all),
                selected = selected == InstalledPluginFilter.ALL,
                onClick = { onSelect(InstalledPluginFilter.ALL) }
            )
        }
        item(key = "enabled") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_status_active),
                selected = selected == InstalledPluginFilter.ENABLED,
                onClick = { onSelect(InstalledPluginFilter.ENABLED) }
            )
        }
        item(key = "disabled") {
            PluginFilterChip(
                text = stringResource(R.string.plugins_status_disabled),
                selected = selected == InstalledPluginFilter.DISABLED,
                onClick = { onSelect(InstalledPluginFilter.DISABLED) }
            )
        }
    }
}

@Composable
private fun PluginStorePage(
    onShowPreview: (PluginStorePreview) -> Unit,
    onOpenDetail: (PluginStoreItem) -> Unit,
    viewModel: PluginStoreViewModel
) {
    PluginStoreSection(
        onShowPreview = onShowPreview,
        onOpenDetail = onOpenDetail,
        viewModel = viewModel
    )
}

/** 列表搜索无结果时的共用占位。 */
@Composable
internal fun PluginSearchEmptyState() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                FeatherIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
            Text(
                text = stringResource(R.string.plugins_search_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 插件页顶栏的运行时状态入口：胶囊显示当前容器状态，点开查看支持的运行时与状态说明。
 * 插件进程跑在本地容器里，因此状态按运行容器的 rootfs 与初始化标记判定。
 */
@Composable
internal fun PluginRuntimeStatusAction(status: PluginRuntimeStatus?, onRefresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val accent = pluginRuntimeStatusColor(status)

    Box {
        Row(
            modifier = Modifier
                .padding(end = Spacing.xs)
                .clip(RoundedCornerShape(Radius.pill))
                .background(accent.copy(alpha = 0.12f))
                .clickable {
                    onRefresh()
                    expanded = true
                }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = FeatherIcons.Terminal,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = pluginRuntimeStatusLabel(status),
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 132.dp)
            )
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = FeatherIcons.ChevronDown,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            PluginRuntimeStatusMenu(status)
        }
    }
}

@Composable
private fun PluginRuntimeStatusMenu(status: PluginRuntimeStatus?) {
    val accent = pluginRuntimeStatusColor(status)
    Column(
        modifier = Modifier
            .width(244.dp)
            .padding(vertical = Spacing.xs)
    ) {
        PluginRuntimeMenuLabel(stringResource(R.string.plugins_runtime_support_title))
        PluginRuntimeSupportRow(FeatherIcons.Code, stringResource(R.string.plugins_runtime_support_node))
        PluginRuntimeSupportRow(FeatherIcons.Terminal, stringResource(R.string.plugins_runtime_support_python))
        SettingsDivider()
        Spacer(modifier = Modifier.height(Spacing.xs))
        PluginRuntimeMenuLabel(stringResource(R.string.plugins_runtime_current_title))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(accent, CircleShape)
            )
            Spacer(modifier = Modifier.width(Spacing.sm))
            Text(
                text = pluginRuntimeStatusLabel(status),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = accent
            )
        }
        Text(
            text = pluginRuntimeStatusHint(status),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.md)
        )
    }
}

@Composable
private fun PluginRuntimeMenuLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.semanticColors.subtleText,
        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
    )
}

@Composable
private fun PluginRuntimeSupportRow(icon: ImageVector, name: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(Radius.sm)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun pluginRuntimeStatusLabel(status: PluginRuntimeStatus?): String = when (status) {
    PluginRuntimeStatus.READY -> stringResource(R.string.plugins_runtime_status_ready)
    PluginRuntimeStatus.NOT_INITIALIZED -> stringResource(R.string.plugins_runtime_status_uninitialized)
    PluginRuntimeStatus.NOT_INSTALLED -> stringResource(R.string.plugins_runtime_status_not_installed)
    null -> stringResource(R.string.plugins_runtime_status_checking)
}

@Composable
private fun pluginRuntimeStatusHint(status: PluginRuntimeStatus?): String = when (status) {
    PluginRuntimeStatus.READY -> stringResource(R.string.plugins_runtime_hint_ready)
    PluginRuntimeStatus.NOT_INITIALIZED -> stringResource(R.string.plugins_runtime_hint_uninitialized)
    PluginRuntimeStatus.NOT_INSTALLED -> stringResource(R.string.plugins_runtime_hint_not_installed)
    null -> stringResource(R.string.plugins_runtime_hint_checking)
}

@Composable
private fun pluginRuntimeStatusColor(status: PluginRuntimeStatus?): Color = when (status) {
    PluginRuntimeStatus.READY -> MaterialTheme.semanticColors.success
    PluginRuntimeStatus.NOT_INITIALIZED -> MaterialTheme.semanticColors.warning
    PluginRuntimeStatus.NOT_INSTALLED, null -> MaterialTheme.colorScheme.onSurfaceVariant
}

/**
 * 单个插件列表行：名称独占一行；下一行是图标、版本/作者标签、启停开关与详情箭头，支持左滑卸载。
 */
@Composable
private fun PluginRow(
    plugin: InstalledPlugin,
    languageTag: String,
    update: PluginStoreItem?,
    onToggleEnabled: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    val version = plugin.manifest?.version?.toString() ?: plugin.record.version
    val publisher = plugin.manifest?.publisher?.takeIf { it.isNotBlank() }
    val themeCategory = if (plugin.record.hasThemes) stringResource(R.string.plugin_theme_contribution_title) else null
    val switchEnabled = plugin.status == PluginStatus.OK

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
            PluginIconContent(
                icon = plugin.content.icon,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                iconSize = 24.dp,
                shape = RoundedCornerShape(Radius.mdLarge)
            )
        }

        Spacer(modifier = Modifier.width(Spacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = plugin.displayName(languageTag),
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (update != null) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            R.string.plugins_update_version_transition,
                            plugin.record.version,
                            update.plugin.version.orEmpty()
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (publisher != null) {
                    val (publisherBackground, publisherContent) = plugin.publisherBadgeColors()
                    McpPill(
                        text = publisher,
                        textColor = publisherContent,
                        backgroundColor = publisherBackground,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = listOfNotNull("v$version", themeCategory).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val description = plugin.manifest?.description?.resolve(languageTag)
            if (!description.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.semanticColors.subtleText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        AppSwitch(
            checked = plugin.record.enabled && switchEnabled,
            onCheckedChange = onToggleEnabled,
            enabled = switchEnabled
        )

        Spacer(modifier = Modifier.width(Spacing.xs))

        Icon(
            imageVector = FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.semanticColors.subtleText,
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * 插件详情与配置页面：
 * 采用 SegmentedTabs 分段控件，将【插件管理（AiCode 固定配置）】与【插件配置（WebView 专属配置页面）】清晰分离，
 * 若插件未声明专属配置页面（configPage）则直接全屏展示原生管理页面，无缝融入 App 主题。
 */
@Composable
internal fun PluginDetailSection(
    plugin: InstalledPlugin,
    onToggleEnabled: (Boolean) -> Unit,
    bridgeFactory: ((page: PluginPage, post: (String) -> Unit, onClosePage: () -> Unit) -> PluginWebBridge)? = null,
    onClosePage: () -> Unit = {},
    dependencyState: PluginDependencyUiState? = null,
    onPrepareDependencies: () -> Unit = {},
    shizukuGranted: Boolean = false,
    shizukuState: ShizukuState = ShizukuState.NOT_INSTALLED,
    onSetShizukuGranted: (Boolean) -> Unit = {},
    overlayGranted: Boolean = false,
    onSetOverlayGranted: (Boolean) -> Unit = {},
    backupGranted: Boolean = false,
    onSetBackupGranted: (Boolean) -> Unit = {},
    chatDisplayGrants: Map<String, PluginChatDisplayGrant> = emptyMap(),
    onSetChatDisplayGranted: (Boolean) -> Unit = {}
) {
    val languageTag = currentLanguageTag()
    val configPage = plugin.content.configPage
    val hasConfigPage = plugin.isActive && configPage != null && bridgeFactory != null
    var selectedTab by remember(plugin.id, plugin.isActive) { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize()) {
        if (hasConfigPage) {
            SegmentedTabs(
                selected = selectedTab,
                labels = listOf(
                    stringResource(R.string.plugins_tab_manage),
                    stringResource(R.string.plugins_tab_config)
                ),
                onSelect = { selectedTab = it },
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(top = Spacing.sm, bottom = Spacing.sm)
            )
        }

        if (!hasConfigPage || selectedTab == 0) {
            // Tab 0: AiCode 固定配置与管理页面
            PluginNativeConfigContent(
                plugin = plugin,
                languageTag = languageTag,
                onToggleEnabled = onToggleEnabled,
                dependencyState = dependencyState,
                onPrepareDependencies = onPrepareDependencies,
                shizukuGranted = shizukuGranted,
                shizukuState = shizukuState,
                onSetShizukuGranted = onSetShizukuGranted,
                overlayGranted = overlayGranted,
                onSetOverlayGranted = onSetOverlayGranted,
                backupGranted = backupGranted,
                onSetBackupGranted = onSetBackupGranted,
                chatDisplayGrants = chatDisplayGrants,
                onSetChatDisplayGranted = onSetChatDisplayGranted
            )
        } else {
            // Tab 1: 插件自己的专属 WebView 配置页面
            PluginWebPanelScreen(
                page = configPage,
                onClosePage = onClosePage,
                bridgeFactory = { post, onClose ->
                    bridgeFactory(configPage, post, onClose)
                },
                modifier = Modifier.fillMaxSize(),
                applySystemBarInsets = false
            )
        }
    }
}

/** 插件原生的固定配置列表。 */
@Composable
private fun PluginNativeConfigContent(
    plugin: InstalledPlugin,
    languageTag: String,
    onToggleEnabled: (Boolean) -> Unit,
    dependencyState: PluginDependencyUiState? = null,
    onPrepareDependencies: () -> Unit = {},
    shizukuGranted: Boolean = false,
    shizukuState: ShizukuState = ShizukuState.NOT_INSTALLED,
    onSetShizukuGranted: (Boolean) -> Unit = {},
    overlayGranted: Boolean = false,
    onSetOverlayGranted: (Boolean) -> Unit = {},
    backupGranted: Boolean = false,
    onSetBackupGranted: (Boolean) -> Unit = {},
    chatDisplayGrants: Map<String, PluginChatDisplayGrant> = emptyMap(),
    onSetChatDisplayGranted: (Boolean) -> Unit = {}
) {
    val manifest = plugin.manifest
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val chatDisplayState = chatDisplayPermissionUiState(
        plugin = plugin,
        grants = chatDisplayGrants
    )
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Spacer(Modifier.height(Spacing.xs))

        PluginHeaderCard(
            plugin = plugin,
            languageTag = languageTag,
            onToggleEnabled = onToggleEnabled
        )

        if (plugin.content.shizuku != null || plugin.content.overlay != null ||
            plugin.content.backup != null || plugin.content.modelAccess != null ||
            chatDisplayState.visible
        ) {
            SettingsGroupHeader(text = stringResource(R.string.plugins_permissions_section))
            SettingsGroup {
                plugin.content.modelAccess?.let { declaration ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.plugins_model_access_section),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = listOf(
                                    declaration.purpose,
                                    stringResource(R.string.plugins_model_access_desc)
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (plugin.content.modelAccess != null && (plugin.content.shizuku != null ||
                        plugin.content.overlay != null || plugin.content.backup != null)
                ) {
                    SettingsDivider()
                }

                plugin.content.shizuku?.let { declaration ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.plugins_shizuku_section),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = declaration.purpose,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (shizukuState != ShizukuState.READY) {
                                Text(
                                    text = stringResource(
                                        R.string.plugins_shizuku_system_state,
                                        stringResource(shizukuState.statusLabelRes())
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        AppSwitch(
                            checked = shizukuGranted,
                            onCheckedChange = onSetShizukuGranted,
                            enabled = plugin.isActive
                        )
                    }
                }

                if (plugin.content.shizuku != null && (plugin.content.overlay != null || plugin.content.backup != null)) {
                    SettingsDivider()
                }

                plugin.content.overlay?.let { declaration ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.plugins_overlay_section),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = declaration.purpose,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!canDrawOverlays) {
                                Text(
                                    text = stringResource(R.string.plugins_overlay_system_missing),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        AppSwitch(
                            checked = overlayGranted,
                            onCheckedChange = onSetOverlayGranted,
                            enabled = plugin.isActive && canDrawOverlays
                        )
                    }
                }

                if (plugin.content.overlay != null && plugin.content.backup != null) {
                    SettingsDivider()
                }

                plugin.content.backup?.let { declaration ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.plugins_backup_section),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = declaration.purpose,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AppSwitch(
                            checked = backupGranted,
                            onCheckedChange = onSetBackupGranted,
                            enabled = plugin.isActive
                        )
                    }
                }

                if (chatDisplayState.visible &&
                    (plugin.content.modelAccess != null || plugin.content.shizuku != null ||
                        plugin.content.overlay != null || plugin.content.backup != null)
                ) {
                    SettingsDivider()
                }
                PluginChatDisplayPermissionRow(
                    state = chatDisplayState,
                    onSetGranted = onSetChatDisplayGranted
                )
            }
        }

        if (manifest != null) {
            SettingsGroupHeader(text = stringResource(R.string.plugins_section_info))
            SettingsGroup {
                SettingsRow(
                    icon = FeatherIcons.Tag,
                    title = stringResource(R.string.plugins_info_version),
                    trailing = { PluginInfoValue("v${manifest.version}") }
                )
                SettingsDivider()
                SettingsRow(
                    icon = FeatherIcons.User,
                    title = stringResource(R.string.plugins_info_publisher),
                    trailing = { PluginInfoValue(manifest.publisher) }
                )
                SettingsDivider()
                SettingsRow(
                    icon = FeatherIcons.Book,
                    title = stringResource(R.string.plugins_info_license),
                    trailing = { PluginInfoValue(manifest.license) }
                )
                SettingsDivider()
                SettingsRow(
                    icon = FeatherIcons.Package,
                    title = stringResource(R.string.plugins_info_origin),
                    trailing = { PluginInfoValue(pluginOriginText(plugin)) }
                )
                SettingsDivider()
                SettingsRow(
                    icon = FeatherIcons.Code,
                    title = stringResource(R.string.plugins_info_plugin_api),
                    trailing = { PluginInfoValue("v${manifest.pluginApi}") }
                )
                SettingsDivider()
                SettingsRow(
                    icon = FeatherIcons.Github,
                    title = stringResource(R.string.plugins_info_repository),
                    onClick = { openUrl(context, manifest.repository) }
                )
            }
        }

        val capabilityGroups = pluginCapabilityGroups(plugin.content, languageTag)
        if (capabilityGroups.isNotEmpty()) {
            SettingsGroupHeader(text = stringResource(R.string.plugins_section_capabilities))
            SettingsGroup {
                capabilityGroups.forEachIndexed { index, group ->
                    if (index > 0) SettingsDivider()
                    CapabilityGroupRow(group = group, active = plugin.isActive)
                }
            }
        }

        val dependency = plugin.content.runtime?.dependencies
        if (dependency != null) {
            SettingsGroupHeader(text = stringResource(R.string.plugins_section_dependencies))
            SettingsGroup {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.lg, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val ready = dependencyState?.ready ?: plugin.record.dependenciesReady
                        Text(
                            text = stringResource(
                                if (ready) R.string.plugins_dependencies_ready
                                else R.string.plugins_dependencies_missing
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = dependency.file.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        dependencyState?.message?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    TextButton(
                        onClick = onPrepareDependencies,
                        enabled = dependencyState?.running != true
                    ) {
                        Text(
                            stringResource(
                                if (dependencyState?.running == true) R.string.plugins_dependencies_preparing
                                else R.string.plugins_dependencies_prepare
                            )
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginHeaderCard(
    plugin: InstalledPlugin,
    languageTag: String,
    onToggleEnabled: (Boolean) -> Unit
) {
    val manifest = plugin.manifest
    val groups = pluginCapabilityGroups(plugin.content, languageTag)
    val (statusBackground, statusForeground) = when {
        plugin.status != PluginStatus.OK ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        plugin.record.enabled ->
            MaterialTheme.semanticColors.successContainer to MaterialTheme.semanticColors.onSuccessContainer
        else ->
            MaterialTheme.semanticColors.capsuleSurface to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val version = manifest?.version?.toString() ?: plugin.record.version
    val publisher = manifest?.publisher?.takeIf { it.isNotBlank() }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.semanticColors.cardSurface,
        shadowElevation = 0.dp
    ) {
        Column {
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
                    PluginIconContent(
                        icon = plugin.content.icon,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        iconSize = 30.dp,
                        shape = RoundedCornerShape(Radius.lg)
                    )
                }
                Spacer(modifier = Modifier.width(Spacing.lg))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = plugin.displayName(languageTag),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        McpPill(
                            text = pluginStatusText(plugin),
                            textColor = statusForeground,
                            backgroundColor = statusBackground
                        )
                        if (publisher != null) {
                            val (publisherBackground, publisherContent) =
                                plugin.publisherBadgeColors()
                            McpPill(
                                text = publisher,
                                textColor = publisherContent,
                                backgroundColor = publisherBackground,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                        Text(
                            text = "v$version",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val description = manifest?.description?.resolve(languageTag)
                    if (!description.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (groups.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(Spacing.xs))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            groups.take(4).forEach { group ->
                                McpPill(
                                    text = stringResource(
                                        R.string.plugins_capability_pill,
                                        group.title,
                                        group.items.size
                                    ),
                                    textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    backgroundColor = MaterialTheme.semanticColors.capsuleSurface
                                )
                            }
                            if (groups.size > 4) {
                                McpPill(
                                    text = stringResource(
                                        R.string.plugins_capability_more,
                                        groups.size - 4
                                    ),
                                    textColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    backgroundColor = MaterialTheme.semanticColors.capsuleSurface
                                )
                            }
                        }
                    }
                }
            }
            SettingsDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.plugins_enable),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.plugins_enable_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AppSwitch(
                    checked = plugin.record.enabled && plugin.status == PluginStatus.OK,
                    onCheckedChange = onToggleEnabled,
                    enabled = plugin.status == PluginStatus.OK
                )
            }
        }
    }
}

@Composable
private fun InstalledPlugin.publisherBadgeColors(): Pair<Color, Color> = when {
    record.origin != PluginInstallOrigin.KIND_INDEX ->
        MaterialTheme.semanticColors.capsuleSurface to MaterialTheme.colorScheme.onSurfaceVariant
    record.official ->
        MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    else ->
        MaterialTheme.semanticColors.warningContainer to MaterialTheme.semanticColors.onWarningContainer
}

@Composable
private fun pluginStatusText(plugin: InstalledPlugin): String = when {
    plugin.status == PluginStatus.MISSING || plugin.status == PluginStatus.CORRUPTED ->
        stringResource(R.string.plugins_status_damaged)
    plugin.status == PluginStatus.INVALID -> stringResource(R.string.plugins_status_incompatible)
    plugin.record.enabled -> stringResource(R.string.plugins_status_active)
    else -> stringResource(R.string.plugins_status_disabled)
}

@Composable
private fun pluginOriginText(plugin: InstalledPlugin): String {
    val record = plugin.record
    return when {
        record.origin == PluginInstallOrigin.KIND_INDEX -> {
            val source = record.sourceName?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.plugins_tab_store)
            if (record.official) {
                stringResource(R.string.plugins_origin_index_official, source)
            } else {
                stringResource(R.string.plugins_origin_index_community, source)
            }
        }
        record.sourceKind == SOURCE_DEVELOPMENT -> stringResource(R.string.plugins_origin_dev)
        else -> stringResource(R.string.plugins_origin_local)
    }
}

@Composable
private fun CapabilityGroupRow(group: PluginCapabilityGroup, active: Boolean) {
    var expanded by rememberSaveable(group.category.name) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (active) 1f else 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = Spacing.lg, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = group.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(17.dp)
                )
            }
            Spacer(modifier = Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.plugins_capability_count,
                        group.items.size,
                        group.items.size,
                        group.description
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ExpandableChevronIcon(
                expanded = expanded,
                style = ChevronRotationStyle.RIGHT_DOWN,
                size = 16.dp,
                tint = MaterialTheme.semanticColors.subtleText
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                group.items.forEach { item ->
                    ContentRow(
                        icon = item.icon,
                        title = item.title,
                        description = item.description,
                        active = active,
                        modifier = Modifier.padding(start = 44.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginInfoValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.semanticColors.subtleText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 190.dp)
    )
}

internal enum class PluginContentCategory(val titleRes: Int, val descriptionRes: Int) {
    SKILLS(R.string.plugins_capability_skills, R.string.plugins_capability_skills_desc),
    AGENTS(R.string.plugins_capability_agents, R.string.plugins_capability_agents_desc),
    WORKSPACE_TOOLS(
        R.string.plugins_capability_workspace_tools,
        R.string.plugins_capability_workspace_tools_desc
    ),
    UI_ENTRIES(R.string.plugins_capability_ui_entries, R.string.plugins_capability_ui_entries_desc),
    TOOLS(R.string.plugins_capability_tools, R.string.plugins_capability_tools_desc),
    HOOKS(R.string.plugins_capability_hooks, R.string.plugins_capability_hooks_desc),
    MCP(R.string.plugins_capability_mcp, R.string.plugins_capability_mcp_desc),
    PROVIDERS(R.string.plugins_capability_providers, R.string.plugins_capability_providers_desc),
    BACKENDS(R.string.plugins_capability_backends, R.string.plugins_capability_backends_desc),
    WORKFLOWS(R.string.plugins_capability_workflows, R.string.plugins_capability_workflows_desc),
    SESSIONS(R.string.plugins_capability_sessions, R.string.plugins_capability_sessions_desc),
    THEMES(R.string.plugin_theme_contribution_title, R.string.plugin_theme_contribution_description),
    MODEL_ACCESS(
        R.string.plugins_capability_model_access,
        R.string.plugins_capability_model_access_desc
    ),
    SHIZUKU(R.string.plugins_capability_shizuku, R.string.plugins_capability_shizuku_desc),
    OVERLAY(R.string.plugins_capability_overlay, R.string.plugins_capability_overlay_desc)
}

internal data class PluginContentItem(
    val icon: ImageVector,
    val title: String,
    val description: String,
    val category: PluginContentCategory
)

internal data class PluginCapabilityGroup(
    val category: PluginContentCategory,
    val icon: ImageVector,
    val title: String,
    val description: String,
    val items: List<PluginContentItem>
)

/** 插件能力按类别聚合；模型调用、Shizuku 与悬浮窗属于权限，不重复列在能力组里。 */
@Composable
internal fun pluginCapabilityGroups(content: PluginContent, languageTag: String): List<PluginCapabilityGroup> {
    val permissionCategories = setOf(
        PluginContentCategory.MODEL_ACCESS,
        PluginContentCategory.SHIZUKU,
        PluginContentCategory.OVERLAY
    )
    return pluginContentItems(content, languageTag)
        .filterNot { it.category in permissionCategories }
        .groupBy { it.category }
        .map { (category, items) ->
            PluginCapabilityGroup(
                category = category,
                icon = items.first().icon,
                title = stringResource(category.titleRes),
                description = stringResource(category.descriptionRes),
                items = items
            )
        }
        .sortedBy { it.category.ordinal }
}

/** 插件贡献逐项：(图标, 标题, 描述, 类别)。详情页与安装预览共用同一套条目。 */
@Composable
internal fun pluginContentItems(content: PluginContent, languageTag: String): List<PluginContentItem> {
    val items = mutableListOf<PluginContentItem>()
    content.skills.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.BookOpen,
            entry.localId,
            entry.skill.description,
            PluginContentCategory.SKILLS
        )
    }
    content.agents.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Users,
            entry.localId,
            entry.definition.description,
            PluginContentCategory.AGENTS
        )
    }
    content.workspaceTools.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Tool,
            entry.title.resolve(languageTag),
            entry.description.resolve(languageTag),
            PluginContentCategory.WORKSPACE_TOOLS
        )
    }
    content.uiEntries.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Settings,
            entry.title.resolve(languageTag),
            entry.slot.orEmpty(),
            PluginContentCategory.UI_ENTRIES
        )
    }
    content.tools.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Zap,
            entry.title.resolve(languageTag),
            entry.description.resolve(languageTag),
            PluginContentCategory.TOOLS
        )
    }
    content.hooks.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Activity,
            entry.event,
            entry.handler,
            PluginContentCategory.HOOKS
        )
    }
    content.mcp.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Server,
            entry.originalName,
            mcpDescription(entry),
            PluginContentCategory.MCP
        )
    }
    content.providers.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Cloud,
            entry.name.resolve(languageTag),
            entry.baseUrl,
            PluginContentCategory.PROVIDERS
        )
    }
    content.executionBackends.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                if (entry.capabilities.filesystem) stringResource(R.string.plugins_backend_cap_fs) else null,
                if (entry.capabilities.command) stringResource(R.string.plugins_backend_cap_command) else null,
                if (entry.capabilities.terminal) stringResource(R.string.plugins_backend_cap_terminal) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.Server,
            entry.name.resolve(languageTag),
            desc,
            PluginContentCategory.BACKENDS
        )
    }
    content.workflows.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                if (entry.capabilities.streaming) stringResource(R.string.plugins_workflow_cap_streaming) else null,
                if (entry.capabilities.tools) stringResource(R.string.plugins_workflow_cap_tools) else null,
                if (entry.capabilities.compaction) stringResource(R.string.plugins_workflow_cap_compaction) else null,
                if (entry.capabilities.titleGeneration) stringResource(R.string.plugins_workflow_cap_title_gen) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.Cpu,
            entry.title.resolve(languageTag),
            desc,
            PluginContentCategory.WORKFLOWS
        )
    }
    content.sessions.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                stringResource(R.string.plugins_session_cap_read),
                if (entry.handlers.createSession != null) stringResource(R.string.plugins_session_cap_create) else null,
                if (entry.handlers.renameSession != null) stringResource(R.string.plugins_session_cap_rename) else null,
                if (entry.handlers.pinSession != null) stringResource(R.string.plugins_session_cap_pin) else null,
                if (entry.handlers.deleteSession != null) stringResource(R.string.plugins_session_cap_delete) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.MessageSquare,
            entry.title.resolve(languageTag),
            desc,
            PluginContentCategory.SESSIONS
        )
    }
    content.themes.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Image,
            entry.spec.name,
            entry.localId,
            PluginContentCategory.THEMES
        )
    }
    content.modelAccess?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Server,
            stringResource(R.string.plugins_model_access_section),
            "${declaration.purpose} · ${stringResource(R.string.plugins_model_access_desc)}",
            PluginContentCategory.MODEL_ACCESS
        )
    }
    content.shizuku?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Terminal,
            stringResource(R.string.plugins_shizuku_section),
            declaration.purpose,
            PluginContentCategory.SHIZUKU
        )
    }
    content.overlay?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Monitor,
            stringResource(R.string.plugins_overlay_section),
            declaration.purpose,
            PluginContentCategory.OVERLAY
        )
    }
    return items
}

/** 在 [SettingsGroup] 内绘制插件贡献列表；空列表时显示无内容提示。 */
@Composable
internal fun PluginContentRows(content: PluginContent, languageTag: String, active: Boolean) {
    val items = pluginContentItems(content, languageTag)
    if (items.isEmpty()) {
        Text(
            text = stringResource(R.string.plugins_no_contents),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = 12.dp)
        )
    } else {
        items.forEachIndexed { index, item ->
            if (index > 0) SettingsDivider()
            ContentRow(
                icon = item.icon,
                title = item.title,
                description = item.description,
                active = active
            )
        }
    }
}

@Composable
internal fun ContentRow(
    icon: ImageVector,
    title: String,
    description: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (active) 1f else 0.5f)
            .padding(horizontal = Spacing.lg, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(modifier = Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginSettingsSheet(
    devMode: Boolean,
    devRootPath: String,
    indexSourceText: String,
    downloadMirror: String,
    onSetIndexSourceText: (String) -> Unit,
    onSetDownloadMirror: (String) -> Unit,
    onSetDevMode: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = stringResource(R.string.plugins_settings_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = Spacing.md)
            )
            PluginIndexSettingsSection(
                indexSourceText = indexSourceText,
                downloadMirror = downloadMirror,
                onSetIndexSourceText = onSetIndexSourceText,
                onSetDownloadMirror = onSetDownloadMirror
            )
            Spacer(modifier = Modifier.height(Spacing.md))
            PluginDeveloperSection(
                devMode = devMode,
                devRootPath = devRootPath,
                onSetDevMode = onSetDevMode
            )
        }
    }
}

@Composable
private fun PluginIndexSettingsSection(
    indexSourceText: String,
    downloadMirror: String,
    onSetIndexSourceText: (String) -> Unit,
    onSetDownloadMirror: (String) -> Unit
) {
    SettingsGroup {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            AppTextField(
                value = indexSourceText,
                onValueChange = onSetIndexSourceText,
                label = stringResource(R.string.plugins_store_sources_label),
                placeholder = "https://example.com/index.json",
                supportingText = { Text(stringResource(R.string.plugins_store_sources_hint)) },
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
            val mirrorInvalid = downloadMirror.isNotBlank() &&
                !downloadMirror.trim().let { it.startsWith("http://") || it.startsWith("https://") }
            AppTextField(
                value = downloadMirror,
                onValueChange = onSetDownloadMirror,
                label = stringResource(R.string.plugins_store_mirror_label),
                placeholder = "https://gh-proxy.com/",
                supportingText = {
                    Text(
                        stringResource(
                            if (mirrorInvalid) R.string.plugins_store_mirror_invalid
                            else R.string.plugins_store_mirror_hint
                        )
                    )
                },
                isError = mirrorInvalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
            )
        }
    }
}

@Composable
private fun PluginDeveloperSection(
    devMode: Boolean,
    devRootPath: String,
    onSetDevMode: (Boolean) -> Unit
) {
    SettingsGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.plugins_dev_mode),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.plugins_dev_mode_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AppSwitch(checked = devMode, onCheckedChange = onSetDevMode)
        }
        if (devMode) {
            SettingsDivider()
            Text(
                text = stringResource(R.string.plugins_dev_root, devRootPath),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md)
            )
        }
    }
}

private fun ShizukuState.statusLabelRes(): Int = when (this) {
    ShizukuState.NOT_INSTALLED -> R.string.settings_shizuku_status_not_installed
    ShizukuState.NOT_RUNNING -> R.string.settings_shizuku_status_not_running
    ShizukuState.PERMISSION_DENIED -> R.string.settings_shizuku_status_denied
    ShizukuState.READY -> R.string.settings_shizuku_status_ready
}
