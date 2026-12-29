package com.aicode.feature.plugin.presentation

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.core.ui.LazyGroupItem
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsEmptyState
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Code
import compose.icons.feathericons.Folder
import compose.icons.feathericons.Package
import compose.icons.feathericons.Tag
import com.aicode.core.ui.AppIcon

/** 开发者侧载目录里的插件项目：列表版式与已安装一致，点击进入独立详情页。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevPluginsPage(
    projects: List<PluginDevProject>,
    plugins: List<InstalledPlugin>,
    devRootPath: String,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    listState: LazyListState,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpenDetail: (PluginDevProject) -> Unit,
    onSetEnabled: (PluginDevProject, Boolean) -> Unit,
    pendingToggles: Map<String, Boolean>
) {
    val languageTag = currentLanguageTag()
    var selectedFilter by rememberSaveable { mutableStateOf(InstalledPluginFilter.ALL) }
    val visibleProjects = remember(projects, plugins, searchQuery, selectedFilter, languageTag) {
        val query = searchQuery.trim().lowercase()
        projects.map { project ->
            project to (plugins.firstOrNull { it.id == PluginManifestParser.developmentPluginId(project.pluginId) } ?: project.preview)
        }
            .filter { (project, row) ->
                val matchesFilter = when (selectedFilter) {
                    InstalledPluginFilter.ALL -> true
                    InstalledPluginFilter.ENABLED -> row?.record?.enabled == true
                    InstalledPluginFilter.DISABLED -> row != null && !row.record.enabled
                }
                val matchesQuery = query.isEmpty() || project.dirName.lowercase().contains(query) ||
                    row?.let {
                        it.displayName(languageTag).lowercase().contains(query) ||
                            it.id.lowercase().contains(query) ||
                            it.manifest?.publisher?.lowercase()?.contains(query) == true ||
                            it.manifest?.description?.resolve(languageTag)?.lowercase()?.contains(query) == true
                    } == true
                matchesFilter && matchesQuery
            }
    }
    val navBottom = rememberNavigationBarBottomInset()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.lg, bottom = 112.dp + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (projects.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    SettingsEmptyState(
                        icon = FeatherIcons.Code,
                        title = stringResource(R.string.plugins_dev_empty_title),
                        hint = stringResource(R.string.plugins_dev_empty_hint, devRootPath),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.xl, vertical = 48.dp)
                    )
                }
            } else {
                item(key = "search", contentType = "search") {
                    ModelSearchField(
                        query = searchQuery,
                        onQueryChange = onSearchQueryChange,
                        placeholder = stringResource(R.string.plugins_search_placeholder),
                        modifier = Modifier.padding(bottom = Spacing.xs)
                    )
                }
                item(key = "filter", contentType = "filter") {
                    InstalledPluginFilterRow(
                        selected = selectedFilter,
                        onSelect = { selectedFilter = it },
                        modifier = Modifier.padding(bottom = Spacing.xs)
                    )
                }
                if (visibleProjects.isEmpty()) {
                    item(key = "search-empty", contentType = "empty") {
                        PluginSearchEmptyState()
                    }
                } else {
                itemsIndexed(
                    items = visibleProjects,
                    key = { _, (project) -> project.dirName },
                    contentType = { _, _ -> "dev-row" }
                ) { _, (project, row) ->
                    LazyGroupItem {
                        if (row != null) {
                            PluginRow(
                                plugin = row,
                                languageTag = languageTag,
                                update = null,
                                onToggleEnabled = { onSetEnabled(project, it) },
                                pendingToggle = pendingToggles[PluginManifestParser.developmentPluginId(project.pluginId)],
                                onClick = { onOpenDetail(project) }
                            )
                        } else {
                            DevInvalidProjectRow(project = project, onClick = { onOpenDetail(project) })
                        }
                    }
                }
                }
            }
        }
    }
}

/** 清单无法解析的开发项目行。 */
@Composable
private fun DevInvalidProjectRow(project: PluginDevProject, onClick: () -> Unit) {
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
            AppIcon(
                imageVector = FeatherIcons.Package,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
        }

        Spacer(modifier = Modifier.width(Spacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = project.dirName,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.plugins_dev_invalid),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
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

@Composable
internal fun PluginDevDetailSection(
    project: PluginDevProject
) {
    val languageTag = currentLanguageTag()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = Spacing.lg)
            .padding(top = Spacing.md, bottom = Spacing.xl)
    ) {
        DevHeaderCard(project = project, installed = null, languageTag = languageTag)

        SettingsGroupHeader(text = stringResource(R.string.plugins_section_info))
        SettingsGroup {
            SettingsRow(
                icon = FeatherIcons.Folder,
                title = stringResource(R.string.plugins_dev_detail_dir),
                trailing = { DevInfoValue(project.dirName) }
            )
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Code,
                title = stringResource(R.string.plugins_dev_detail_id),
                trailing = { DevInfoValue(project.pluginId.ifBlank { "—" }) }
            )
            SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Tag,
                title = stringResource(R.string.plugins_dev_detail_version),
                trailing = { DevInfoValue(project.version.takeIf { it.isNotBlank() }?.let { "v$it" } ?: "—") }
            )
            SettingsDivider()
        }

        if (project.error != null) {
            Text(
                text = stringResource(
                    if (project.error == PluginErrorCode.THEME_DEV_UNSUPPORTED) R.string.plugin_theme_dev_unsupported
                    else R.string.plugins_dev_invalid
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = Spacing.md, start = Spacing.xs, end = Spacing.xs)
            )
        }
    }
}

@Composable
private fun DevHeaderCard(
    project: PluginDevProject,
    installed: InstalledPlugin?,
    languageTag: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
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
                    .size(48.dp)
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                PluginIconContent(
                    icon = installed?.content?.icon,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    iconSize = 26.dp,
                    shape = RoundedCornerShape(12.dp)
                )
            }
            Spacer(modifier = Modifier.width(Spacing.lg))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = project.displayName(languageTag),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                project.descriptionText(languageTag)?.takeIf { it.isNotBlank() }?.let { description ->
                    Spacer(modifier = Modifier.height(Spacing.xs))
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                project.publisher?.takeIf { it.isNotBlank() }?.let { publisher ->
                    Text(
                        text = publisher,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DevInfoValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.semanticColors.subtleText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 190.dp)
    )
}

internal fun PluginDevProject.displayName(languageTag: String): String =
    name?.resolve(languageTag) ?: dirName

internal fun PluginDevProject.descriptionText(languageTag: String): String? =
    description?.resolve(languageTag)
