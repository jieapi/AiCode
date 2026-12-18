package com.aicode.feature.settings.presentation.component

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.pageEnter
import com.aicode.core.ui.pageExit
import com.aicode.R
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.PluginUiEntry
import com.aicode.feature.plugin.domain.PluginUiSlots
import com.aicode.feature.plugin.presentation.PluginThemeTokens
import com.aicode.feature.plugin.presentation.PluginWebBridgeInstaller
import com.aicode.feature.plugin.presentation.PluginWebViewCache
import com.aicode.feature.plugin.presentation.PluginWebViewFactory
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.plugin.presentation.currentLanguageTag
import com.aicode.feature.plugin.presentation.displayName
import kotlinx.coroutines.delay
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.settings.data.local.ProviderPreset
import com.aicode.feature.workspace.domain.model.Workspace
import androidx.compose.runtime.getValue
import com.aicode.core.ui.settingsPageBackground

/** 使用手册在线文档站地址。 */
private const val USER_GUIDE_DOCS_URL = "https://aicode.murk.top"

/** 大屏设置页左侧常驻菜单宽度。 */
private val SettingsMenuWidth = 320.dp

/**
 * 设置页走双栏所需的**自身**最小宽度。
 *
 * 不能直接拿窗口宽度判定：大屏下设置页左边还有常驻会话侧栏，按窗口算的话
 * 小平板（约 840dp）上扇出三栏，详情区只剩 200dp 不到，根本没法用。
 */
private val SettingsTwoPaneMinWidth = 840.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateBack: () -> Unit,
    onStopAllAndCloseTerminal: () -> Unit = {},
    onOpenSessionInWorkspace: (com.aicode.feature.workspace.domain.model.Workspace, String) -> Unit = { _, _ -> },
    onFollowMovedSession: (com.aicode.feature.workspace.domain.model.Workspace, String) -> Unit = { _, _ -> },
    onSessionsMutated: () -> Unit = {},
    onRerunOnboarding: () -> Unit = {},
    onShowStarPrompt: () -> Unit = {},
    onboardingStep: OnboardingStep? = null,
    onOnboardingModelAdded: (() -> Unit)? = null,
    onOnboardingDismissFetchDialog: (() -> Unit)? = null
) {
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val logLevel by viewModel.logLevel.collectAsStateWithLifecycle()
    val logViewer = viewModel.logViewer
    val logViewerState by logViewer.state.collectAsStateWithLifecycle()
    val mcpAuthState by viewModel.mcpAuthState.collectAsStateWithLifecycle()
    val mcpImportState by viewModel.mcpImportState.collectAsStateWithLifecycle()
    val mcpEntries by viewModel.mcpEntries.collectAsStateWithLifecycle()
    val mcpStatuses by viewModel.mcpStatuses.collectAsStateWithLifecycle()
    val mcpReloading by viewModel.mcpReloading.collectAsStateWithLifecycle()
    val skills by viewModel.skills.collectAsStateWithLifecycle()
    val skillSaveState by viewModel.skillSaveState.collectAsStateWithLifecycle()
    val skillImportState by viewModel.skillImportState.collectAsStateWithLifecycle()
    val skillDeleting by viewModel.skillDeleting.collectAsStateWithLifecycle()
    val subAgents by viewModel.subAgents.collectAsStateWithLifecycle()
    val subAgentSaveState by viewModel.subAgentSaveState.collectAsStateWithLifecycle()
    val subAgentDeleting by viewModel.subAgentDeleting.collectAsStateWithLifecycle()
    val globalRules by viewModel.globalRules.collectAsStateWithLifecycle()
    val projectRules by viewModel.projectRules.collectAsStateWithLifecycle()
    val currentProjectName by viewModel.currentProjectName.collectAsStateWithLifecycle()
    val disableSafetyInterception by viewModel.disableSafetyInterception.collectAsStateWithLifecycle()
    val keepaliveEnabled by viewModel.keepaliveEnabled.collectAsStateWithLifecycle()
    val screenOnEnabled by viewModel.screenOnEnabled.collectAsStateWithLifecycle()
    val agentSoundEnabled by viewModel.agentSoundEnabled.collectAsStateWithLifecycle()
    val liveNotificationEnabled by viewModel.liveNotificationEnabled.collectAsStateWithLifecycle()
    val approvalNotificationEnabled by viewModel.approvalNotificationEnabled.collectAsStateWithLifecycle()
    val autoRemoveStaleModels by viewModel.autoRemoveStaleModels.collectAsStateWithLifecycle()
    val startupSessionMode by viewModel.startupSessionMode.collectAsStateWithLifecycle()
    val firstByteTimeoutSec by viewModel.firstByteTimeoutSec.collectAsStateWithLifecycle()
    val streamIdleTimeoutSec by viewModel.streamIdleTimeoutSec.collectAsStateWithLifecycle()
    val maxNetworkRetries by viewModel.maxNetworkRetries.collectAsStateWithLifecycle()
    val sftpChannelLimit by viewModel.sftpChannelLimit.collectAsStateWithLifecycle()
    val subagentMaxRunning by viewModel.subagentMaxRunning.collectAsStateWithLifecycle()
    val enterToSend by viewModel.enterToSend.collectAsStateWithLifecycle()
    val autoExpandReasoning by viewModel.autoExpandReasoning.collectAsStateWithLifecycle()
    val compactionThresholdPercent by viewModel.compactionThresholdPercent.collectAsStateWithLifecycle()
    val sendFileMaxSizeMb by viewModel.sendFileMaxSizeMb.collectAsStateWithLifecycle()
    val goalMaxTurns by viewModel.goalMaxTurns.collectAsStateWithLifecycle()
    val goalMaxTokens by viewModel.goalMaxTokens.collectAsStateWithLifecycle()
    val deleteExternalWorkspaceSessions by viewModel.deleteExternalWorkspaceSessions.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val themePresetId by viewModel.themePresetId.collectAsStateWithLifecycle()
    val appearance by viewModel.appearance.collectAsStateWithLifecycle()
    val themePackSelection = appearance.selection
    val appThemePackName = themePackSelection.packs[ThemePackSlot.APP]?.spec?.name
    val dynamicColorEnabled by viewModel.dynamicColorEnabled.collectAsStateWithLifecycle()
    val backgroundImagePath by viewModel.backgroundImagePath.collectAsStateWithLifecycle()
    val backgroundAlpha by viewModel.backgroundAlpha.collectAsStateWithLifecycle()
    val languageTag by viewModel.languageTag.collectAsStateWithLifecycle()
    val visionProviderId by viewModel.visionProviderId.collectAsStateWithLifecycle()
    val visionModel by viewModel.visionModel.collectAsStateWithLifecycle()
    val compactionProviderId by viewModel.compactionProviderId.collectAsStateWithLifecycle()
    val compactionModel by viewModel.compactionModel.collectAsStateWithLifecycle()
    val titleProviderId by viewModel.titleProviderId.collectAsStateWithLifecycle()
    val titleModel by viewModel.titleModel.collectAsStateWithLifecycle()
    val subagentTierSelections by viewModel.subagentTierSelections.collectAsStateWithLifecycle()
    val imageGenProviderId by viewModel.imageGenProviderId.collectAsStateWithLifecycle()
    val imageGenModel by viewModel.imageGenModel.collectAsStateWithLifecycle()
    val modelMetadata by viewModel.modelMetadata.collectAsStateWithLifecycle()
    val containerProfiles by viewModel.profiles.collectAsStateWithLifecycle()
    val activeProfileId by viewModel.activeProfileId.collectAsStateWithLifecycle()
    val pluginExecutionBackends by viewModel.pluginExecutionBackends.collectAsStateWithLifecycle()
    val activeBackendId by viewModel.activeBackendId.collectAsStateWithLifecycle()
    val defaultContainerId by viewModel.defaultContainerId.collectAsStateWithLifecycle()
    val containerOsMap by viewModel.containerOsMap.collectAsStateWithLifecycle()
    val remoteConnections by viewModel.remoteConnections.collectAsStateWithLifecycle()
    val tokenStats by viewModel.tokenStats.collectAsStateWithLifecycle()
    val updateCheckEnabled by viewModel.updateCheckEnabled.collectAsStateWithLifecycle()
    val updateCheckChannel by viewModel.updateCheckChannel.collectAsStateWithLifecycle()
    val updateCheckMirror by viewModel.updateCheckMirror.collectAsStateWithLifecycle()
    val containerAnnouncementText by viewModel.containerAnnouncementText.collectAsStateWithLifecycle()
    val containerAnnouncementOutdated by viewModel.containerAnnouncementOutdated.collectAsStateWithLifecycle()
    val promptsAnnouncementText by viewModel.promptsAnnouncementText.collectAsStateWithLifecycle()
    val promptsAnnouncementOutdated by viewModel.promptsAnnouncementOutdated.collectAsStateWithLifecycle()
    val imageCatalog by viewModel.imageCatalog.collectAsStateWithLifecycle()
    val imageVersions by viewModel.imageVersions.collectAsStateWithLifecycle()
    val imageDownload by viewModel.containerImageDownload.collectAsStateWithLifecycle()
    val containerReset by viewModel.containerReset.collectAsStateWithLifecycle()
    val imageSourceOptions by viewModel.imageSourceOptions.collectAsStateWithLifecycle()
    val selectedImageSource by viewModel.selectedImageSource.collectAsStateWithLifecycle()
    val downloadedImages by viewModel.downloadedImages.collectAsStateWithLifecycle()
    val sourceUnavailableIds by viewModel.sourceUnavailableIds.collectAsStateWithLifecycle()
    val terminalSettings by viewModel.terminalSettings.collectAsStateWithLifecycle()
    val proxyConfig by viewModel.proxyConfig.collectAsStateWithLifecycle()
    val proxyTestState by viewModel.proxyTestState.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val currentLanguageDisplayName = if (languageTag.isNullOrBlank()) {
        stringResource(R.string.language_follow_system)
    } else {
        com.aicode.core.util.LanguageRegistry.languages.firstOrNull { it.tag == languageTag }?.displayName
            ?: stringResource(R.string.language_follow_system)
    }
    val resetAppearanceState = rememberSaveable { mutableStateOf(false) }
    val appearanceScope = rememberCoroutineScope()
    val ui = remember(context, appearanceScope) {
        SettingsUiState(context, appearanceScope, resetAppearanceState)
    }
    LaunchedEffect(onboardingStep) {
        when (onboardingStep) {
            OnboardingStep.CONFIG_PROVIDER -> {
                ui.section = SettingsSection.Menu
            }
            OnboardingStep.PROVIDER_ADD -> {
                ui.section = SettingsSection.Providers
            }
            OnboardingStep.PROVIDER_CONFIG_INFO -> {
                if (ui.section != SettingsSection.ProviderEditor) {
                    val deepseek = providers.firstOrNull { it.name.contains("deepseek", ignoreCase = true) }
                        ?: providers.firstOrNull()
                    ui.editingProvider = deepseek
                    if (deepseek == null && ui.providerPresetPrefill == null) {
                        ui.providerPresetPrefill = ProviderPreset(
                            id = "deepseek",
                            name = "DeepSeek",
                            type = "DEEPSEEK",
                            baseUrl = "https://api.deepseek.com",
                            models = emptyList<String>()
                        )
                    }
                    ui.section = SettingsSection.ProviderEditor
                }
            }
            OnboardingStep.PROVIDER_FETCH_MODELS,
            OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                if (ui.section != SettingsSection.ProviderEditor) {
                    val deepseek = providers.firstOrNull { it.name.contains("deepseek", ignoreCase = true) }
                        ?: providers.firstOrNull()
                    ui.editingProvider = deepseek
                    if (deepseek == null && ui.providerPresetPrefill == null) {
                        ui.providerPresetPrefill = ProviderPreset(
                            id = "deepseek",
                            name = "DeepSeek",
                            type = "DEEPSEEK",
                            baseUrl = "https://api.deepseek.com",
                            models = emptyList<String>()
                        )
                    }
                    ui.section = SettingsSection.ProviderEditor
                }
            }
            else -> {}
        }
    }
    // 技能文件 / 压缩包选择器：结果交给 ViewModel 读取并落盘到所选作用域。
    val skillFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importSkillFromMarkdown(uri, ui.skillImportScope)
    }
    val skillZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importSkillsFromZip(uri, ui.skillImportScope)
    }
    // 插件的导入流程状态都在 PluginsViewModel 里；这里只记当前打开详情的插件。
    val pluginsViewModel: PluginsViewModel = androidx.hilt.navigation.compose.hiltViewModel()
    val plugins by pluginsViewModel.plugins.collectAsStateWithLifecycle()
    val pluginsLoaded by pluginsViewModel.loaded.collectAsStateWithLifecycle()
    val pluginsRefreshing by pluginsViewModel.refreshing.collectAsStateWithLifecycle()
    val pluginDependencyStates by pluginsViewModel.dependencyStates.collectAsStateWithLifecycle()
    val pluginLanguageServerInstallStates by
        pluginsViewModel.languageServerInstallStates.collectAsStateWithLifecycle()
    val shizukuGrantedPluginIds by pluginsViewModel.shizukuGrantedPluginIds.collectAsStateWithLifecycle()
    val overlayGrantedPluginIds by pluginsViewModel.overlayGrantedPluginIds.collectAsStateWithLifecycle()
    val backupGrantedPluginIds by pluginsViewModel.backupGrantedPluginIds.collectAsStateWithLifecycle()
    val chatDisplayGrants by pluginsViewModel.chatDisplayGrants.collectAsStateWithLifecycle()
    val shizukuState by pluginsViewModel.shizukuState.collectAsStateWithLifecycle()
    val pluginDevMode by pluginsViewModel.devMode.collectAsStateWithLifecycle()
    val pluginDevProjects by pluginsViewModel.devProjects.collectAsStateWithLifecycle()
    val pluginDevRefreshing by pluginsViewModel.devRefreshing.collectAsStateWithLifecycle()
    val pluginIndexSourceText by pluginsViewModel.indexSourceText.collectAsStateWithLifecycle()
    val pluginDownloadMirror by pluginsViewModel.downloadMirror.collectAsStateWithLifecycle()
    val pluginImportState by pluginsViewModel.importState.collectAsStateWithLifecycle()
    val pluginRuntimeStatus by pluginsViewModel.runtimeStatus.collectAsStateWithLifecycle()
    val currentDevProject = pluginDevProjects.firstOrNull { it.dirName == ui.selectedDevProject?.dirName }
        ?: ui.selectedDevProject
    val selectedPlugin = plugins.firstOrNull { it.id == ui.selectedPluginId }
    val pluginLanguageTag = currentLanguageTag()
    // 直接从插件快照算入口，不走 PluginManager.ensureLoaded：组合期间不能同步读盘。
    val pluginPages = remember(plugins, pluginLanguageTag) {
        plugins.filter { it.isActive }
            .sortedBy { it.displayName(pluginLanguageTag) }
            .flatMap { plugin ->
                plugin.content.uiEntries.mapNotNull { entry ->
                    entry.page?.copy(pluginVersion = plugin.record.version)
                }
            }
    }
    // 备份页「选择导出数据」组末尾的插件数据选项。
    val backupDataEntries: List<PluginUiEntry> = remember(plugins, pluginLanguageTag) {
        plugins.filter { it.isActive }
            .sortedBy { it.displayName(pluginLanguageTag) }
            .flatMap { plugin ->
                plugin.content.uiEntries.filter { it.slot == PluginUiSlots.BACKUP_DATA }
            }
    }
    val pluginZipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pluginsViewModel.import(uri)
    }
    // 进入设置后预热最近打开的插件页：提前创建 WebView，打开入口时直接 attach。
    // 设置页首帧之后再执行，避免 Chromium 拉起阻塞进入动画。
    // 不在这里加载页面：此时 WebView 还没挂到窗口，0×0 视口会让页面按错误尺寸完成首次布局
    // （vh 等视口单位会被固定成 0），加载交给页面挂载后的 PluginPageHost。
    val pluginThemeDark = PluginThemeTokens.isDark(MaterialTheme.colorScheme)
    val pluginThemeFontScale = LocalConfiguration.current.fontScale
    val pluginColorScheme = MaterialTheme.colorScheme
    val pluginSemanticColors = MaterialTheme.semanticColors
    val pluginThemeVariables = remember(pluginColorScheme, pluginSemanticColors, pluginThemeFontScale) {
        PluginThemeTokens.variables(pluginColorScheme, pluginSemanticColors, pluginThemeFontScale)
    }
    val pluginThemeBackground = MaterialTheme.semanticColors.pageBackground.toArgb()
    // 仅当本次会话实际打开过插件页（lastPageKey 非空）且缓存因内存回收被清空时才按需预热，
    // 避免用户每次仅进设置改开关或看日志就白白拉起 Chromium WebView 进程。
    LaunchedEffect(pluginsLoaded, pluginPages) {
        val lastKey = PluginWebViewCache.lastPageKey ?: return@LaunchedEffect
        if (!pluginsLoaded || pluginPages.isEmpty() || PluginWebViewCache.hasCachedWebView) return@LaunchedEffect
        val target = pluginPages.firstOrNull { it.cacheKey == lastKey } ?: return@LaunchedEffect
        delay(200)
        // 预热等待期间用户可能已打开插件页，此时不要再替换掉正在显示的实例。
        if (PluginWebViewCache.hasCachedWebView) return@LaunchedEffect
        runCatching {
            val webView = PluginWebViewFactory.create(
                context = context,
                page = target,
                dark = pluginThemeDark,
                backgroundColor = pluginThemeBackground,
                themeVariables = { pluginThemeVariables },
                onPageFinished = { view ->
                    PluginWebViewCache.markLoaded(target.cacheKey, PluginWebViewFactory.pageUrl(target), view)
                    view.evaluateJavascript(PluginThemeTokens.applyScript(pluginThemeVariables), null)
                },
                onMainFrameError = {},
                onRenderProcessGone = { dead -> PluginWebViewCache.evictView(dead) }
            )
            val bridge = pluginsViewModel.createWebBridge(
                page = target,
                pluginVersion = target.pluginVersion,
                languageTag = pluginLanguageTag,
                theme = { if (pluginThemeDark) "dark" else "light" },
                onClosePage = {},
                post = { script ->
                    runCatching { webView.evaluateJavascript(script, null) }
                }
            )
            PluginWebBridgeInstaller.install(webView, bridge) { message ->
                bridge.postMessage(message)
            }
            PluginWebViewCache.put(target.cacheKey, webView)
            PluginWebViewCache.putBridge(target.cacheKey, bridge)
        }.onFailure { e ->
            FileLogger.w("SettingsScreen", "插件页预热失败", e)
        }
    }
    // 离开设置页时及时释放未挂载的插件页缓存，降低回到对话页后后台 Chromium 内存常驻。
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { PluginWebViewCache.trimIdle() }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val expanded = maxWidth >= SettingsTwoPaneMinWidth

    // 返回目标：null 表示没有上一层，返回动作交还上层导航（退出设置页）。
    // 大屏左菜单常驻，一级分区页没有「上一层」——回菜单只会得到一个空占位。
    // 返回键与顶栏返回箭头共用这一份判定，不再各写一套（之前两处不一致，镜像下载页返回会直接跳回菜单）。
    val parentSection: SettingsSection? = when (ui.section) {
        SettingsSection.Menu -> null
        SettingsSection.ProviderEditor -> SettingsSection.Providers
        SettingsSection.Log -> ui.logReturnSection.takeUnless { expanded && it == SettingsSection.Menu }
        SettingsSection.SkillDetail -> SettingsSection.Skills
        SettingsSection.PromptEditor -> ui.promptEditorReturn
        SettingsSection.PromptDetail -> SettingsSection.Prompts
        SettingsSection.SkillEditor -> ui.skillEditorReturn
        SettingsSection.SubAgentDetail -> SettingsSection.SubAgents
        SettingsSection.SubAgentEditor -> ui.subAgentEditorReturn
        SettingsSection.ThemePacks -> SettingsSection.Appearance
        SettingsSection.PluginDetail -> SettingsSection.Plugins
        SettingsSection.PluginStoreDetail -> SettingsSection.Plugins
        SettingsSection.PluginDevDetail -> SettingsSection.Plugins
        SettingsSection.SessionDetail -> SettingsSection.SessionManagement
        SettingsSection.PluginPage -> if (expanded) null else SettingsSection.Menu
        SettingsSection.ContainerDownloads -> SettingsSection.Container
        else -> if (expanded) null else SettingsSection.Menu
    }

    // 有上一层时系统返回键先回上一层；没有则交还给上层导航。
    BackHandler(enabled = parentSection != null || ui.appearanceBusy) {
        if (!ui.appearanceBusy) parentSection?.let { ui.section = it }
    }

    // settingsViewModel 为 Activity 级共享实例，每次进入设置页重新扫描技能，反映磁盘增删改。
    LaunchedEffect(Unit) {
        viewModel.refreshSkills()
        viewModel.refreshSubAgents()
    }

    // 编辑保存后回详情页：等列表刷新出新快照再换，避免详情页停在保存前的旧值（改名时按新名找）。
    LaunchedEffect(skills, ui.pendingSkillName) {
        val target = ui.pendingSkillName ?: return@LaunchedEffect
        skills.firstOrNull { it.name.equals(target, ignoreCase = true) }?.let { fresh ->
            ui.selectedSkill = fresh
            ui.pendingSkillName = null
        }
    }

    // 编辑保存后回详情页：等列表刷新出新快照再换，避免详情页停在保存前的旧值（改名时按新名找）。
    LaunchedEffect(subAgents, ui.pendingSubAgentName) {
        val target = ui.pendingSubAgentName ?: return@LaunchedEffect
        subAgents.firstOrNull { it.name.equals(target, ignoreCase = true) }?.let { fresh ->
            ui.selectedSubAgent = fresh
            ui.pendingSubAgentName = null
        }
    }

    // 在详情页卸载插件（或记录消失）后回到列表，别停在一个空页面。
    LaunchedEffect(selectedPlugin, ui.section) {
        if (ui.section == SettingsSection.PluginDetail && selectedPlugin == null) ui.section = SettingsSection.Plugins
    }

    // 商店 / 开发中详情依赖内存里的选中项；没有选中项时退回插件列表。
    LaunchedEffect(ui.selectedStoreItem, ui.section) {
        if (ui.section == SettingsSection.PluginStoreDetail && ui.selectedStoreItem == null) {
            ui.section = SettingsSection.Plugins
        }
    }
    LaunchedEffect(ui.selectedDevProject, ui.section) {
        if (ui.section == SettingsSection.PluginDevDetail && ui.selectedDevProject == null) {
            ui.section = SettingsSection.Plugins
        }
    }

    // 离开插件列表 / 详情时收起对应弹层，避免返回时意外重新弹出。
    LaunchedEffect(ui.section) {
        if (ui.section != SettingsSection.Plugins) ui.showPluginSettingsSheet = false
        if (ui.section != SettingsSection.PluginDetail) ui.showPluginUninstallConfirm = false
    }

    // 插件停用 / 卸载后入口消失，当前停留的插件页要退回菜单。
    LaunchedEffect(pluginPages, ui.section) {
        if (ui.section == SettingsSection.PluginPage) {
            val active = ui.activePluginPage
            if (active == null || pluginPages.none { it.key == active.key && it.cacheKey == active.cacheKey }) {
                ui.activePluginPage = null
                ui.section = SettingsSection.Menu
            }
        }
    }

    // 首次（或公告内容更新后）进入「容器与镜像」页自动弹出使用说明；哈希比对在 ViewModel 完成。
    LaunchedEffect(ui.section, containerAnnouncementOutdated) {
        if (ui.section == SettingsSection.Container && containerAnnouncementOutdated && containerAnnouncementText.isNotBlank()) {
            ui.showContainerAnnouncement = true
        }
    }

    // 首次（或公告内容更新后）进入「提示词」页自动弹出使用说明公告；哈希比对在 ViewModel 完成。
    LaunchedEffect(ui.section, promptsAnnouncementOutdated) {
        if (ui.section == SettingsSection.Prompts && promptsAnnouncementOutdated && promptsAnnouncementText.isNotBlank()) {
            ui.showPromptsAnnouncement = true
        }
    }

    // 菜单内容：窄窗当首页用，大屏当常驻左栏用，共用同一份。
    // 滚动位置必须提到 AnimatedContent 之外持有：菜单页作为分区分支被切走时会被 dispose，
    // 内部 rememberScrollState 一并丢弃，从二级页返回就跳回顶部。
    val menuScrollState = rememberScrollState()
    // 同理：一级 / 详情页整块内容切走后会被 AnimatedContent dispose，内部 rememberScrollState、
    // rememberLazyListState 一并丢失，从下一级页面返回就跳回顶部（供应商、技能、MCP 等所有列表都中招）。
    // 用 SaveableStateHolder 按分区名接住这些 rememberSaveable 状态；编辑类页面不走这一步
    // （它们在 AnimatedContent 里是独立分支），否则每次进编辑器会把上次的输入恢复出来。
    val sectionStateHolder = rememberSaveableStateHolder()
    val menuBody: @Composable () -> Unit = {
        SettingsMenu(
            scrollState = menuScrollState,
            themeMode = themeMode,
            themePresetId = themePresetId,
            appThemePackName = appThemePackName,
            dynamicColorEnabled = dynamicColorEnabled,
            terminalSettings = terminalSettings,
            currentLanguageDisplayName = currentLanguageDisplayName,
            backgroundImagePath = backgroundImagePath,
            backgroundAlpha = backgroundAlpha,
            onOpenTerminalSettingsSheet = { if (!ui.appearanceBusy) ui.showTerminalSettingsSheet = true },
            onOpenBackgroundSheet = { if (!ui.appearanceBusy) ui.showBackgroundSheet = true },
            onOpenLanguageSheet = { if (!ui.appearanceBusy) ui.showLanguageSheet = true },
            onOpenManual = {
                if (!ui.appearanceBusy) context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(USER_GUIDE_DOCS_URL)))
            },
            onRerunOnboarding = { if (!ui.appearanceBusy) onRerunOnboarding() },
            pluginPages = pluginPages,
            onOpenPluginPage = { page ->
                if (!ui.appearanceBusy) {
                    ui.activePluginPage = page
                    ui.section = SettingsSection.PluginPage
                }
            },
            onOpen = open@{
                if (ui.appearanceBusy) return@open
                if (it == SettingsSection.Log) {
                    ui.logReturnSection = SettingsSection.Menu
                    logViewer.refreshLogs(filterServerName = null)
                }
                ui.section = it
            }
        )
    }
    val routerState = SettingsRouterState(
        viewModel = viewModel,
        pluginsViewModel = pluginsViewModel,
        logViewer = logViewer,
        pluginZipLauncher = pluginZipLauncher,
        onNavigateBack = onNavigateBack,
        pluginLanguageTag = pluginLanguageTag,
        onboardingStep = onboardingStep,
        onOnboardingModelAdded = onOnboardingModelAdded,
        onOnboardingDismissFetchDialog = onOnboardingDismissFetchDialog,
        providers = providers,
        modelMetadata = modelMetadata,
        backupDataEntries = backupDataEntries,
        backupGrantedPluginIds = backupGrantedPluginIds,
        mcpEntries = mcpEntries,
        mcpReloading = mcpReloading,
        downloadedImages = downloadedImages,
        skills = skills,
        subAgents = subAgents,
        skillSaveState = skillSaveState,
        subAgentSaveState = subAgentSaveState,
        pluginRuntimeStatus = pluginRuntimeStatus,
        logViewerState = logViewerState,
        plugins = plugins,
        pluginDevProjects = pluginDevProjects,
        onStopAllAndCloseTerminal = onStopAllAndCloseTerminal,
        onOpenSessionInWorkspace = onOpenSessionInWorkspace,
        onFollowMovedSession = onFollowMovedSession,
        onSessionsMutated = onSessionsMutated
    )

    val bodyState = SettingsBodyState(
        appearance = SettingsAppearanceState(
            expanded = expanded,
            menuBody = menuBody,
            viewModel = viewModel,
            themeMode = themeMode,
            themePresetId = themePresetId,
            appThemePackName = appThemePackName,
            dynamicColorEnabled = dynamicColorEnabled,
            themePackSelection = themePackSelection,
            appearance = appearance,
            plugins = plugins,
            pluginLanguageTag = pluginLanguageTag,
            terminalSettings = terminalSettings
        ),
        general = SettingsGeneralState(
            viewModel = viewModel,
            autoRemoveStaleModels = autoRemoveStaleModels,
            startupSessionMode = startupSessionMode,
            firstByteTimeoutSec = firstByteTimeoutSec,
            streamIdleTimeoutSec = streamIdleTimeoutSec,
            maxNetworkRetries = maxNetworkRetries,
            sftpChannelLimit = sftpChannelLimit,
            subagentMaxRunning = subagentMaxRunning,
            enterToSend = enterToSend,
            autoExpandReasoning = autoExpandReasoning,
            compactionThresholdPercent = compactionThresholdPercent,
            sendFileMaxSizeMb = sendFileMaxSizeMb,
            goalMaxTurns = goalMaxTurns,
            goalMaxTokens = goalMaxTokens,
            deleteExternalWorkspaceSessions = deleteExternalWorkspaceSessions,
            keepaliveEnabled = keepaliveEnabled,
            screenOnEnabled = screenOnEnabled,
            agentSoundEnabled = agentSoundEnabled,
            liveNotificationEnabled = liveNotificationEnabled,
            approvalNotificationEnabled = approvalNotificationEnabled,
            tokenStats = tokenStats,
            updateCheckEnabled = updateCheckEnabled,
            updateCheckChannel = updateCheckChannel,
            updateCheckMirror = updateCheckMirror,
            onShowStarPrompt = onShowStarPrompt
        ),
        system = SettingsSystemState(
            viewModel = viewModel,
            currentProjectName = currentProjectName,
            globalRules = globalRules,
            projectRules = projectRules,
            disableSafetyInterception = disableSafetyInterception
        ),
        providers = SettingsProvidersState(
            viewModel = viewModel,
            providers = providers,
            modelMetadata = modelMetadata,
            visionProviderId = visionProviderId,
            visionModel = visionModel,
            compactionProviderId = compactionProviderId,
            compactionModel = compactionModel,
            titleProviderId = titleProviderId,
            titleModel = titleModel,
            imageGenProviderId = imageGenProviderId,
            imageGenModel = imageGenModel,
            subagentTierSelections = subagentTierSelections
        ),
        agents = SettingsAgentsState(
            viewModel = viewModel,
            mcpEntries = mcpEntries,
            mcpStatuses = mcpStatuses,
            mcpReloading = mcpReloading,
            skills = skills,
            currentProjectName = currentProjectName,
            skillDeleting = skillDeleting,
            subAgents = subAgents,
            subAgentDeleting = subAgentDeleting
        ),
        plugins = SettingsPluginsState(
            pluginsViewModel = pluginsViewModel,
            plugins = plugins,
            pluginsLoaded = pluginsLoaded,
            pluginDevMode = pluginDevMode,
            pluginDevProjects = pluginDevProjects,
            pluginDevRefreshing = pluginDevRefreshing,
            pluginsRefreshing = pluginsRefreshing,
            pluginDependencyStates = pluginDependencyStates,
            pluginLanguageServerInstallStates = pluginLanguageServerInstallStates,
            shizukuGrantedPluginIds = shizukuGrantedPluginIds,
            shizukuState = shizukuState,
            overlayGrantedPluginIds = overlayGrantedPluginIds,
            backupGrantedPluginIds = backupGrantedPluginIds,
            chatDisplayGrants = chatDisplayGrants,
            pluginImportState = pluginImportState,
            pluginLanguageTag = pluginLanguageTag,
            selectedPlugin = selectedPlugin,
            currentDevProject = currentDevProject
        ),
        container = SettingsContainerState(
            viewModel = viewModel,
            logViewer = logViewer,
            containerProfiles = containerProfiles,
            activeProfileId = activeProfileId,
            defaultContainerId = defaultContainerId,
            containerOsMap = containerOsMap,
            pluginExecutionBackends = pluginExecutionBackends,
            activeBackendId = activeBackendId,
            containerReset = containerReset,
            remoteConnections = remoteConnections,
            imageCatalog = imageCatalog,
            imageVersions = imageVersions,
            imageDownload = imageDownload,
            downloadedImages = downloadedImages,
            sourceUnavailableIds = sourceUnavailableIds,
            selectedImageSource = selectedImageSource,
            languageTag = languageTag,
            proxyConfig = proxyConfig,
            proxyTestState = proxyTestState,
            logLevel = logLevel,
            logViewerState = logViewerState,
            onStopAllAndCloseTerminal = onStopAllAndCloseTerminal
        )
    )

    Row(modifier = Modifier.fillMaxSize()) {
        // 大屏：菜单常驻左栏，右栏只换详情，不再整页来回切。
        if (expanded) {
            Column(
                modifier = Modifier
                    .width(SettingsMenuWidth)
                    .fillMaxHeight()
                    .background(settingsPageBackground())
            ) {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings_title)) },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = settingsPageBackground(),
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    ),
                    navigationIcon = {
                        IconButton(onClick = onNavigateBack, enabled = !ui.appearanceBusy) {
                            Icon(
                                FeatherIcons.ArrowLeft,
                                contentDescription = stringResource(R.string.common_back)
                            )
                        }
                    }
                )
                menuBody()
            }
            VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }

        // 过渡期间退场页会向左移出自身区域（sizeTransform 为 null 时 AnimatedContent 不裁剪），
        // 不夹住就会画到大屏左侧常驻菜单上。
        Box(modifier = Modifier.weight(1f).clipToBounds()) {
        // 分区切换走整页过渡（顶栏一起滑），而不是瞬切；方向按层级深度定：进更深一层从右来，返回从左来。
        AnimatedContent(
            targetState = ui.section,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val forward = targetState.depth() >= initialState.depth()
                // sizeTransform 必须给 null：新旧内容尺寸本就一样，默认的尺寸补间只会让容器裁剪拖影。
                ContentTransform(pageEnter(forward), pageExit(forward), sizeTransform = null)
            },
            label = "settings-section"
        ) { current ->
            SettingsSectionContent(
                current = current,
                expanded = expanded,
                parentSection = parentSection,
                sectionStateHolder = sectionStateHolder,
                ui = ui,
                state = routerState,
                groups = bodyState
            )
        }
        } // 右栏结束
    } // Row 结束

    SettingsRootDialogs(
        state = SettingsDialogsState(
            viewModel = viewModel,
            pluginsViewModel = pluginsViewModel,
            logViewer = logViewer,
            mcpAuthState = mcpAuthState,
            mcpImportState = mcpImportState,
            mcpStatuses = mcpStatuses,
            skillImportState = skillImportState,
            skillDeleting = skillDeleting,
            subAgentDeleting = subAgentDeleting,
            terminalSettings = terminalSettings,
            backgroundImagePath = backgroundImagePath,
            backgroundAlpha = backgroundAlpha,
            languageTag = languageTag,
            imageSourceOptions = imageSourceOptions,
            selectedImageSource = selectedImageSource,
            pluginDevMode = pluginDevMode,
            pluginIndexSourceText = pluginIndexSourceText,
            pluginDownloadMirror = pluginDownloadMirror,
            containerAnnouncementText = containerAnnouncementText,
            promptsAnnouncementText = promptsAnnouncementText,
            skillFileLauncher = skillFileLauncher,
            skillZipLauncher = skillZipLauncher,
            logLevel = logLevel,
            selectedPlugin = selectedPlugin,
            pluginLanguageTag = pluginLanguageTag
        ),
        ui = ui
    )
    } // BoxWithConstraints 结束
}
