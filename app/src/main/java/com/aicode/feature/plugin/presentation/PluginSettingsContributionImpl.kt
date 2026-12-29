package com.aicode.feature.plugin.presentation

import android.net.Uri
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.plugin.PluginPage
import com.aicode.core.theme.semanticColors
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.settings.plugin.PluginDevProjectRef
import com.aicode.feature.settings.plugin.PluginSettingsContribution
import com.aicode.feature.settings.plugin.PluginSettingsController
import com.aicode.feature.settings.plugin.PluginStoreItemRef
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Singleton
class PluginSettingsContributionImpl @Inject constructor() : PluginSettingsContribution {

    @Composable
    override fun rememberController(): PluginSettingsController {
        val viewModel: PluginsViewModel = hiltViewModel<PluginsViewModel>()
        return remember(viewModel) { PluginSettingsControllerImpl(viewModel) }
    }
}

private class PluginSettingsControllerImpl(
    private val viewModel: PluginsViewModel
) : PluginSettingsController {

    // 详情页依赖内存里的选中项：条目从列表消失后仍按打开时的数据渲染，直到设置页退回列表。
    private var openedDevProject: PluginDevProject? = null
    private var openedStoreItem: PluginStoreItem? = null

    override val plugins = viewModel.plugins

    override val loaded = viewModel.loaded

    override val backupGrantedPluginIds = viewModel.backupGrantedPluginIds

    @Composable
    override fun devProjects(): List<PluginDevProjectRef> {
        val projects by viewModel.devProjects.collectAsStateWithLifecycle()
        return projects.map { it.toRef() }
    }

    override fun import(uri: Uri) = viewModel.import(uri)

    override fun uninstall(id: String) = viewModel.uninstall(id)

    override fun reloadDevelopment(dirName: String) = viewModel.reloadDevProject(dirName)

    override fun displayName(plugin: InstalledPlugin, languageTag: String): String =
        plugin.displayName(languageTag)

    @Composable
    override fun RuntimeStatusAction() {
        val status by viewModel.runtimeStatus.collectAsStateWithLifecycle()
        PluginRuntimeStatusAction(status = status, onRefresh = viewModel::refreshRuntimeStatus)
    }

    @Composable
    override fun PageHost(page: PluginPage, onClose: () -> Unit, modifier: Modifier) {
        PluginPageHost(
            page = page,
            languageTag = currentLanguageTag(),
            pluginsViewModel = viewModel,
            onClose = onClose,
            modifier = modifier
        )
    }

    @Composable
    override fun ImportHost() {
        PluginImportHost(viewModel = viewModel)
    }

    @Composable
    override fun AddSheet(onImportFile: () -> Unit, onDismiss: () -> Unit) {
        PluginAddSheet(
            viewModel = viewModel,
            onImportFile = onImportFile,
            onDismiss = {
                viewModel.resetRepositoryResolve()
                onDismiss()
            }
        )
    }

    @Composable
    override fun SettingsSheet(onDismiss: () -> Unit) {
        val devMode by viewModel.devMode.collectAsStateWithLifecycle()
        val indexSourceText by viewModel.indexSourceText.collectAsStateWithLifecycle()
        PluginSettingsSheet(
            devMode = devMode,
            devRootPath = viewModel.devRootPath,
            indexSourceText = indexSourceText,
            onSetIndexSourceText = viewModel::setIndexSourceText,
            onSetDevMode = viewModel::setDevMode,
            onDismiss = {
                viewModel.savePluginSettings()
                onDismiss()
            }
        )
    }

    @Composable
    override fun Section(
        onOpenDevDetail: (PluginDevProjectRef) -> Unit,
        onOpenDetail: (InstalledPlugin) -> Unit,
        onOpenStoreDetail: (PluginStoreItemRef) -> Unit
    ) {
        val plugins by viewModel.plugins.collectAsStateWithLifecycle()
        val loaded by viewModel.loaded.collectAsStateWithLifecycle()
        val devMode by viewModel.devMode.collectAsStateWithLifecycle()
        val devProjects by viewModel.devProjects.collectAsStateWithLifecycle()
        val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
        val devRefreshing by viewModel.devRefreshing.collectAsStateWithLifecycle()
        val pendingToggles by viewModel.pendingToggles.collectAsStateWithLifecycle()
        PluginsSection(
            plugins = plugins,
            loaded = loaded,
            devMode = devMode,
            devProjects = devProjects,
            devRootPath = viewModel.devRootPath,
            refreshing = refreshing,
            devRefreshing = devRefreshing,
            onRefresh = {
                viewModel.refresh()
                viewModel.refreshRuntimeStatus()
            },
            onRefreshRuntimeStatus = viewModel::refreshRuntimeStatus,
            onRefreshDevProjects = viewModel::refreshDevProjects,
            onOpenDevDetail = { project ->
                plugins.firstOrNull { it.id == PluginManifestParser.developmentPluginId(project.pluginId) }
                    ?.let(onOpenDetail)
                    ?: run {
                        openedDevProject = project
                        onOpenDevDetail(project.toRef())
                    }
            },
            onSetDevEnabled = { project, enabled ->
                val installed = plugins.firstOrNull { it.id == PluginManifestParser.developmentPluginId(project.pluginId) }
                when {
                    installed != null -> if (installed.status == PluginStatus.OK) {
                        viewModel.setEnabled(installed.id, enabled)
                    }
                    enabled && project.error == null -> viewModel.enableDevProject(project)
                }
            },
            onOpenDetail = onOpenDetail,
            onToggleEnabled = { plugin, enabled -> viewModel.setEnabled(plugin.id, enabled) },
            pendingToggles = pendingToggles,
            onShowStorePreview = viewModel::showPreview,
            onOpenStoreDetail = { item ->
                openedStoreItem = item
                onOpenStoreDetail(item.toRef())
            }
        )
    }

    @Composable
    override fun DetailSection(plugin: InstalledPlugin, onClosePage: () -> Unit) {
        val languageTag = currentLanguageTag()
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val dependencyStates by viewModel.dependencyStates.collectAsStateWithLifecycle()
        val languageServerInstallStates by viewModel.languageServerInstallStates.collectAsStateWithLifecycle()
        val shizukuGrantedPluginIds by viewModel.shizukuGrantedPluginIds.collectAsStateWithLifecycle()
        val overlayGrantedPluginIds by viewModel.overlayGrantedPluginIds.collectAsStateWithLifecycle()
        val backupGrantedPluginIds by viewModel.backupGrantedPluginIds.collectAsStateWithLifecycle()
        val chatDisplayGrants by viewModel.chatDisplayGrants.collectAsStateWithLifecycle()
        val shizukuState by viewModel.shizukuState.collectAsStateWithLifecycle()
        val pendingToggles by viewModel.pendingToggles.collectAsStateWithLifecycle()
        PluginDetailSection(
            plugin = plugin,
            onToggleEnabled = { viewModel.setEnabled(plugin.id, it) },
            pendingToggle = pendingToggles[plugin.id],
            bridgeFactory = { page, post, onClosePage ->
                viewModel.createWebBridge(
                    page = page,
                    pluginVersion = page.pluginVersion,
                    languageTag = languageTag,
                    theme = { if (isDark) "dark" else "light" },
                    onClosePage = onClosePage,
                    post = post
                )
            },
            onClosePage = onClosePage,
            dependencyState = dependencyStates[plugin.id],
            onPrepareDependencies = { viewModel.prepareDependencies(plugin.id) },
            languageServerInstallStates = languageServerInstallStates,
            onInstallLanguageServer = { localId -> viewModel.installLanguageServer(plugin.id, localId) },
            shizukuGranted = plugin.id in shizukuGrantedPluginIds,
            shizukuState = shizukuState,
            onSetShizukuGranted = { viewModel.setShizukuGranted(plugin, it) },
            overlayGranted = plugin.id in overlayGrantedPluginIds,
            onSetOverlayGranted = { viewModel.setOverlayGranted(plugin, it) },
            backupGranted = plugin.id in backupGrantedPluginIds,
            onSetBackupGranted = { viewModel.setBackupGranted(plugin, it) },
            chatDisplayGrants = chatDisplayGrants,
            onSetChatDisplayGranted = { viewModel.setChatDisplayGranted(plugin, it) }
        )
    }

    @Composable
    override fun StoreDetailSection(item: PluginStoreItemRef) {
        val opened = openedStoreItem
            ?.takeIf { it.source.id == item.sourceId && it.plugin.id == item.pluginId }
            ?: return
        val importState by viewModel.importState.collectAsStateWithLifecycle()
        PluginStoreDetailSection(
            item = opened,
            installState = importState,
            onShowPreview = viewModel::showPreview
        )
    }

    @Composable
    override fun DevDetailSection(project: PluginDevProjectRef) {
        val devProjects by viewModel.devProjects.collectAsStateWithLifecycle()
        val current = devProjects.firstOrNull { it.dirName == project.dirName }
            ?: openedDevProject?.takeIf { it.dirName == project.dirName }
            ?: return
        PluginDevDetailSection(project = current)
    }

    @Composable
    override fun PrewarmLastPage(loaded: Boolean, pages: List<PluginPage>) {
        val context = LocalContext.current
        val languageTag = currentLanguageTag()
        // 进入设置后预热最近打开的插件页：提前创建 WebView，打开入口时直接 attach。
        // 设置页首帧之后再执行，避免 Chromium 拉起阻塞进入动画。
        // 不在这里加载页面：此时 WebView 还没挂到窗口，0×0 视口会让页面按错误尺寸完成首次布局
        // （vh 等视口单位会被固定成 0），加载交给页面挂载后的 PluginPageHost。
        val themeDark = PluginThemeTokens.isDark(MaterialTheme.colorScheme)
        val themeFontScale = LocalConfiguration.current.fontScale
        val colorScheme = MaterialTheme.colorScheme
        val semanticColors = MaterialTheme.semanticColors
        val density = LocalDensity.current
        val safeAreaBottom = (WindowInsets.navigationBars.getBottom(density) / density.density).roundToInt()
        val themeVariables = remember(colorScheme, semanticColors, themeFontScale, safeAreaBottom) {
            PluginThemeTokens.variables(colorScheme, semanticColors, themeFontScale, safeAreaBottom)
        }
        val themeBackground = MaterialTheme.semanticColors.pageBackground.toArgb()
        // 仅当本次会话实际打开过插件页（lastPageKey 非空）且缓存因内存回收被清空时才按需预热，
        // 避免用户每次仅进设置改开关或看日志就白白拉起 Chromium WebView 进程。
        LaunchedEffect(loaded, pages) {
            val lastKey = PluginWebViewCache.lastPageKey ?: return@LaunchedEffect
            if (!loaded || pages.isEmpty() || PluginWebViewCache.hasCachedWebView) return@LaunchedEffect
            val target = pages.firstOrNull { it.cacheKey == lastKey } ?: return@LaunchedEffect
            delay(200)
            // 预热等待期间用户可能已打开插件页，此时不要再替换掉正在显示的实例。
            if (PluginWebViewCache.hasCachedWebView) return@LaunchedEffect
            runCatching {
                val webView = PluginWebViewFactory.create(
                    context = context,
                    page = target,
                    dark = themeDark,
                    backgroundColor = themeBackground,
                    themeVariables = { themeVariables },
                    onPageFinished = { view ->
                        PluginWebViewCache.markLoaded(target.cacheKey, PluginWebViewFactory.pageUrl(target), view)
                        view.evaluateJavascript(PluginThemeTokens.applyScript(themeVariables), null)
                    },
                    onMainFrameError = {},
                    onRenderProcessGone = { dead -> PluginWebViewCache.evictView(dead) }
                )
                val bridge = viewModel.createWebBridge(
                    page = target,
                    pluginVersion = target.pluginVersion,
                    languageTag = languageTag,
                    theme = { if (themeDark) "dark" else "light" },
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
        DisposableEffect(Unit) {
            onDispose { PluginWebViewCache.trimIdle() }
        }
    }

    private fun PluginDevProject.toRef() = PluginDevProjectRef(dirName = dirName, name = name)

    private fun PluginStoreItem.toRef() = PluginStoreItemRef(
        sourceId = source.id,
        pluginId = plugin.id,
        name = plugin.name
    )
}
