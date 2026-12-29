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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.core.ui.McpPill
import com.aicode.core.ui.SegmentedTabs
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.editor.data.lsp.LanguageServerInstallState
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.core.plugin.PluginPage
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.runtime.PluginDependencyUiState
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.openUrl
import compose.icons.FeatherIcons
import compose.icons.feathericons.Book
import compose.icons.feathericons.Code
import compose.icons.feathericons.Github
import compose.icons.feathericons.Package
import compose.icons.feathericons.Tag
import compose.icons.feathericons.User
import com.aicode.core.ui.AppIcon

/**
 * 插件详情与配置页面：
 * 采用 SegmentedTabs 分段控件，将【插件管理（AiCode 固定配置）】与【插件配置（WebView 专属配置页面）】清晰分离，
 * 若插件未声明专属配置页面（configPage）则直接全屏展示原生管理页面，无缝融入 App 主题。
 */
@Composable
internal fun PluginDetailSection(
    plugin: InstalledPlugin,
    onToggleEnabled: (Boolean) -> Unit,
    pendingToggle: Boolean? = null,
    bridgeFactory: ((page: PluginPage, post: (String) -> Unit, onClosePage: () -> Unit) -> PluginWebBridge)? = null,
    onClosePage: () -> Unit = {},
    dependencyState: PluginDependencyUiState? = null,
    onPrepareDependencies: () -> Unit = {},
    languageServerInstallStates: Map<String, LanguageServerInstallState> = emptyMap(),
    onInstallLanguageServer: (String) -> Unit = {},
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
                pendingToggle = pendingToggle,
                dependencyState = dependencyState,
                onPrepareDependencies = onPrepareDependencies,
                languageServerInstallStates = languageServerInstallStates,
                onInstallLanguageServer = onInstallLanguageServer,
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
    pendingToggle: Boolean? = null,
    dependencyState: PluginDependencyUiState? = null,
    onPrepareDependencies: () -> Unit = {},
    languageServerInstallStates: Map<String, LanguageServerInstallState> = emptyMap(),
    onInstallLanguageServer: (String) -> Unit = {},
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
            .navigationBarsPadding()
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Spacer(Modifier.height(Spacing.xs))

        PluginHeaderCard(
            plugin = plugin,
            languageTag = languageTag,
            onToggleEnabled = onToggleEnabled,
            pendingToggle = pendingToggle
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

        val languageServers = plugin.content.languageServers.filter { !it.install.isNullOrEmpty() }
        if (languageServers.isNotEmpty()) {
            SettingsGroupHeader(text = stringResource(R.string.plugins_section_language_servers))
            SettingsGroup {
                languageServers.forEachIndexed { index, server ->
                    if (index > 0) SettingsDivider()
                    val installState = languageServerInstallStates["${plugin.id}:${server.localId}"]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = server.name.resolve(languageTag),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = server.install.orEmpty().joinToString(" "),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            installState?.message?.let { message ->
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    maxLines = 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        TextButton(
                            onClick = { onInstallLanguageServer(server.localId) },
                            enabled = plugin.isActive && installState?.running != true
                        ) {
                            Text(
                                stringResource(
                                    when {
                                        installState?.running == true ->
                                            R.string.plugins_language_server_installing
                                        installState?.ready == true ->
                                            R.string.plugins_language_server_reinstall
                                        else -> R.string.plugins_language_server_install
                                    }
                                )
                            )
                        }
                    }
                }
            }
        }

        val dependency = plugin.content.runtime?.dependencies
        val development = plugin.record.sourceKind == SOURCE_DEVELOPMENT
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
                        if (development) {
                            Text(
                                text = stringResource(R.string.plugins_dependencies_dev_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        dependencyState?.message?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    if (!development) {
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginHeaderCard(
    plugin: InstalledPlugin,
    languageTag: String,
    onToggleEnabled: (Boolean) -> Unit,
    pendingToggle: Boolean? = null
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
                    checked = (pendingToggle ?: plugin.record.enabled) && plugin.status == PluginStatus.OK,
                    onCheckedChange = onToggleEnabled,
                    enabled = plugin.status == PluginStatus.OK && pendingToggle == null
                )
            }
        }
    }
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
        record.origin == PluginInstallOrigin.KIND_REPOSITORY -> stringResource(
            R.string.plugins_origin_repository,
            repositoryDisplayName(record.repository.orEmpty())
        )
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
                AppIcon(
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

private fun ShizukuState.statusLabelRes(): Int = when (this) {
    ShizukuState.NOT_INSTALLED -> R.string.settings_shizuku_status_not_installed
    ShizukuState.NOT_RUNNING -> R.string.settings_shizuku_status_not_running
    ShizukuState.PERMISSION_DENIED -> R.string.settings_shizuku_status_denied
    ShizukuState.READY -> R.string.settings_shizuku_status_ready
}
