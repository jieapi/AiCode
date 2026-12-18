package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.SegmentedTabs
import com.aicode.feature.settings.presentation.component.SettingsDivider
import com.aicode.feature.settings.presentation.component.SettingsGroup
import com.aicode.feature.settings.presentation.component.SettingsGroupHeader
import com.aicode.feature.settings.presentation.component.SettingsRow
import com.aicode.feature.settings.presentation.component.openUrl
import com.aicode.feature.settings.presentation.component.settingsPageBackground
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Book
import compose.icons.feathericons.Github
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Package
import compose.icons.feathericons.Server

@Composable
internal fun PluginStoreDetailSection(
    item: PluginStoreItem,
    installState: PluginImportState? = null,
    onShowPreview: (PluginStorePreview) -> Unit,
    viewModel: PluginStoreViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val latest = state.items.firstOrNull {
        it.source.id == item.source.id && it.plugin.id == item.plugin.id
    } ?: item
    val languageTag = currentLanguageTag()
    val installing = state.installingItemKey == latest.storeItemKey()
    val packageInstalling = (installState as? PluginImportState.Preview)?.let { preview ->
        preview.installing &&
            preview.installImmediately &&
            preview.origin.sourceId == latest.source.id &&
            preview.preview.manifest.id == latest.plugin.id
    } == true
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

    val contentBottomPadding = if (installError != null) 160.dp else 104.dp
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
            packageInstalling = packageInstalling,
            progress = state.downloadProgress,
            error = installError,
            onInstall = {
                if (latest.official) viewModel.install(latest)
                else confirmingUnofficialInstall = true
            },
            onCancel = viewModel::cancelInstall,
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
        val tags = item.plugin.tags
        val license = item.plugin.license
        val homepage = item.plugin.homepage
        if (tags.isNotEmpty()) {
            SettingsRow(
                icon = FeatherIcons.Package,
                title = stringResource(R.string.plugins_store_detail_tags),
                trailing = { StoreInfoValue(pluginTagText(tags)) }
            )
        }
        if (license != null) {
            if (tags.isNotEmpty()) SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Book,
                title = stringResource(R.string.plugins_store_detail_license),
                trailing = { StoreInfoValue(license) }
            )
        }
        if (homepage != null) {
            if (tags.isNotEmpty() || license != null) SettingsDivider()
            SettingsRow(
                icon = FeatherIcons.Globe,
                title = stringResource(R.string.plugins_store_detail_homepage),
                onClick = { openUrl(context, homepage) }
            )
        }
        if (tags.isNotEmpty() || license != null || homepage != null) SettingsDivider()
        SettingsRow(
            icon = FeatherIcons.Server,
            title = stringResource(R.string.plugins_store_detail_index_source),
            trailing = { StoreInfoValue(item.source.name) }
        )
        SettingsDivider()
        SettingsRow(
            icon = FeatherIcons.Github,
            title = stringResource(R.string.plugins_store_detail_source),
            onClick = { openUrl(context, item.plugin.repository) }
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
private fun StoreInstallBar(
    item: PluginStoreItem,
    installing: Boolean,
    packageInstalling: Boolean,
    progress: Float?,
    error: PluginStoreError?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val busy = installing || packageInstalling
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
                }
            }
            Button(
                onClick = if (installing) onCancel else onInstall,
                enabled = when {
                    packageInstalling -> false
                    installing -> true
                    else -> item.compatible &&
                        (item.installedVersion == null || item.updateAvailable)
                },
                colors = if (busy) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        contentColor = MaterialTheme.colorScheme.primary,
                        disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        disabledContentColor = MaterialTheme.colorScheme.primary
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val filled = when {
                        packageInstalling -> 1f
                        installing -> progress ?: 0f
                        else -> 0f
                    }
                    if (busy && filled > 0f) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .fillMaxWidth(filled.coerceIn(0f, 1f))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                        )
                    }
                    Text(
                        text = when {
                            installing && progress != null -> stringResource(
                                R.string.plugins_store_download_progress,
                                (progress * 100).toInt()
                            )
                            installing -> stringResource(R.string.plugins_store_download_preparing)
                            packageInstalling -> stringResource(R.string.plugins_installing)
                            error != null -> stringResource(R.string.plugins_store_retry)
                            else -> installButtonLabel(item)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = Spacing.lg)
                    )
                }
            }
        }
    }
}

@Composable
private fun installButtonLabel(item: PluginStoreItem): String = when {
    !item.compatible -> item.plugin.minPluginApiVersion?.let { minimum ->
        stringResource(R.string.plugins_store_requires_min_version, minimum)
    } ?: stringResource(R.string.plugins_store_incompatible)
    item.installedVersion != null && !item.updateAvailable -> stringResource(R.string.plugins_store_installed)
    item.updateAvailable -> stringResource(R.string.plugins_store_update)
    else -> stringResource(R.string.plugins_store_install)
}
