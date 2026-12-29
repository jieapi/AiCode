package com.aicode.feature.plugin.presentation.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppIcon
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.LazyGroupItem
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.SettingsEmptyState
import com.aicode.core.ui.SwipeToDeleteRow
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.ui.settingsPageBackground
import com.aicode.feature.plugin.domain.PluginWorkspaceTool
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Search
import compose.icons.feathericons.Tool

/**
 * 界面 ③：全部配置 / 工具库（展示所有可用插件提供的工具，支持添加到当前项目）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AllToolsScreen(
    availableTools: List<PluginWorkspaceTool>,
    enabledToolKeys: Set<String>,
    languageTag: String = "zh-CN",
    onBack: () -> Unit,
    onAddTool: (PluginWorkspaceTool) -> Unit,
    onRemoveTool: (PluginWorkspaceTool) -> Unit,
    onViewDetail: (PluginWorkspaceTool) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredTools = remember(availableTools, searchQuery) {
        if (searchQuery.isBlank()) availableTools
        else availableTools.filter {
            it.title.resolve(languageTag).contains(searchQuery, ignoreCase = true) ||
                it.description.resolve(languageTag).contains(searchQuery, ignoreCase = true) ||
                it.category.contains(searchQuery, ignoreCase = true)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(text = stringResource(R.string.plugins_all_tools))
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        AppIcon(
                            imageVector = FeatherIcons.ArrowLeft,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                )
            )
        },
        containerColor = settingsPageBackground()
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Spacing.lg,
                    end = Spacing.lg,
                    bottom = Spacing.xl + rememberNavigationBarBottomInset()
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                if (availableTools.isNotEmpty()) {
                    item(key = "search", contentType = "search") {
                        ModelSearchField(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            placeholder = stringResource(R.string.plugins_search_tools),
                            modifier = Modifier.padding(bottom = Spacing.xs)
                        )
                    }
                }

                items(items = filteredTools, key = { it.key }) { tool ->
                    AllToolItemRow(
                        tool = tool,
                        isAdded = tool.key in enabledToolKeys,
                        languageTag = languageTag,
                        onToggleAdd = { checked ->
                            if (checked) onAddTool(tool) else onRemoveTool(tool)
                        },
                        onRemove = { onRemoveTool(tool) },
                        onClick = { onViewDetail(tool) }
                    )
                }
            }

            if (filteredTools.isEmpty()) {
                SettingsEmptyState(
                    icon = if (availableTools.isEmpty()) FeatherIcons.Tool else FeatherIcons.Search,
                    title = stringResource(R.string.plugins_no_available_tools),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xl)
                )
            }
        }
    }
}

@Composable
private fun AllToolItemRow(
    tool: PluginWorkspaceTool,
    isAdded: Boolean,
    languageTag: String,
    onToggleAdd: (Boolean) -> Unit,
    onRemove: () -> Unit,
    onClick: () -> Unit
) {
    if (isAdded) {
        LazyGroupItem {
            SwipeToDeleteRow(
                onDelete = onRemove,
                onClick = onClick
            ) {
                AllToolRowContent(
                    tool = tool,
                    isAdded = true,
                    languageTag = languageTag,
                    onToggleAdd = onToggleAdd
                )
            }
        }
    } else {
        LazyGroupItem {
            AllToolRowContent(
                tool = tool,
                isAdded = false,
                languageTag = languageTag,
                onToggleAdd = onToggleAdd,
                modifier = Modifier.clickable(onClick = onClick)
            )
        }
    }
}

@Composable
private fun AllToolRowContent(
    tool: PluginWorkspaceTool,
    isAdded: Boolean,
    languageTag: String,
    onToggleAdd: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(modifier)
            .padding(horizontal = Spacing.lg, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(Radius.sm)
                ),
            contentAlignment = Alignment.Center
        ) {
            AppIcon(
                imageVector = resolveToolIcon(tool.icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(modifier = Modifier.width(Spacing.md))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = tool.title.resolve(languageTag),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val subtitle = listOf(tool.category, tool.description.resolve(languageTag))
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.width(Spacing.sm))

        AppSwitch(
            checked = isAdded,
            onCheckedChange = onToggleAdd
        )

        Spacer(modifier = Modifier.width(Spacing.xs))

        AppIcon(
            imageVector = FeatherIcons.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.semanticColors.subtleText,
            modifier = Modifier.size(18.dp)
        )
    }
}
