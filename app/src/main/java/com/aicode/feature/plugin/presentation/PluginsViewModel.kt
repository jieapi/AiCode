package com.aicode.feature.plugin.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginPage
import com.aicode.core.plugin.PluginUiActionResult
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginPreview
import com.aicode.feature.plugin.data.index.PluginReleaseAsset
import com.aicode.feature.plugin.runtime.PluginDependencyUiState
import com.aicode.feature.plugin.runtime.PluginRuntimeStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * 插件页 ViewModel：把插件列表与加载状态直接暴露，其余状态与动作按职责委托给各协调器
 * （安装、开发项目、授权、商店设置、运行状态、页面桥与槽位动作），本类只做接线。
 */
@HiltViewModel
class PluginsViewModel @Inject constructor(
    private val manager: PluginManager,
    private val installCoordinator: PluginInstallCoordinator,
    private val devProjectsCoordinator: PluginDevProjectsCoordinator,
    private val grants: PluginGrantsState,
    private val indexSettings: PluginIndexSettingsState,
    private val runtimeState: PluginRuntimeStateCoordinator,
    private val bridgeFactory: PluginWebBridgeFactory,
    private val uiActions: PluginUiActionRunner
) : ViewModel() {

    val plugins: StateFlow<List<InstalledPlugin>> = manager.plugins

    val loaded: StateFlow<Boolean> = manager.isLoaded

    val shizukuState: StateFlow<ShizukuState> = grants.shizukuState

    val shizukuGrantedPluginIds: StateFlow<Set<String>> = grants.shizukuGrantedPluginIds

    val overlayGrantedPluginIds: StateFlow<Set<String>> = grants.overlayGrantedPluginIds

    val backupGrantedPluginIds: StateFlow<Set<String>> = grants.backupGrantedPluginIds

    val chatDisplayGrants = grants.chatDisplayGrants

    val importState: StateFlow<PluginImportState> = installCoordinator.importState

    val repositoryResolve: StateFlow<PluginRepositoryResolveState> = installCoordinator.repositoryResolve

    val pendingToggles: StateFlow<Map<String, Boolean>> = installCoordinator.pendingToggles

    val dependencyStates: StateFlow<Map<String, PluginDependencyUiState>> = runtimeState.dependencyStates

    val languageServerInstallStates = runtimeState.languageServerInstallStates

    val devMode: StateFlow<Boolean> = devProjectsCoordinator.devMode

    val indexSourceText: StateFlow<String> = indexSettings.indexSourceText

    val devRootPath: String = devProjectsCoordinator.devRootPath

    val devProjects: StateFlow<List<PluginDevProject>> = devProjectsCoordinator.devProjects

    val devRefreshing: StateFlow<Boolean> = devProjectsCoordinator.devRefreshing

    val refreshing: StateFlow<Boolean> = runtimeState.refreshing

    val runtimeStatus: StateFlow<PluginRuntimeStatus?> = runtimeState.runtimeStatus

    init {
        viewModelScope.launch(Dispatchers.IO) { manager.ensureLoaded() }
        grants.observe(viewModelScope)
        devProjectsCoordinator.observe(viewModelScope)
        indexSettings.observe(viewModelScope)
        runtimeState.refreshRuntimeStatus(viewModelScope)
    }

    fun import(uri: Uri) {
        installCoordinator.import(uri, viewModelScope)
    }

    fun confirmInstall() {
        installCoordinator.confirmInstall(viewModelScope)
    }

    /** 在线商店已完成下载与包校验后，把暂存包交给统一预览/安装弹层。 */
    fun showPreview(storePreview: PluginStorePreview) {
        installCoordinator.showPreview(storePreview, viewModelScope)
    }

    fun showPreview(
        preview: PluginPreview,
        origin: PluginInstallOrigin,
        expectedRepository: String?,
        sourceLabel: String?,
        officialSource: Boolean,
        installImmediately: Boolean = false
    ) {
        installCoordinator.showPreview(
            preview,
            origin,
            expectedRepository,
            sourceLabel,
            officialSource,
            installImmediately
        )
    }

    /** 关闭预览 / 错误提示；预览中的暂存包同时丢弃。 */
    fun dismissImport() {
        installCoordinator.dismissImport(viewModelScope)
    }

    /** 按仓库地址查找可安装的插件包；结果在 [repositoryResolve] 里。 */
    fun resolveRepository(input: String) {
        installCoordinator.resolveRepository(input, viewModelScope)
    }

    /** 下载选定的插件包并进入安装预览。 */
    fun installFromRepository(repository: String, asset: PluginReleaseAsset) {
        installCoordinator.installFromRepository(repository, asset, viewModelScope)
    }

    /** 关闭「添加插件」弹层时清掉上次查询结果。 */
    fun resetRepositoryResolve() {
        installCoordinator.resetRepositoryResolve()
    }

    fun setDevMode(enabled: Boolean) {
        devProjectsCoordinator.setDevMode(enabled, viewModelScope)
    }

    /** 索引仓库按输入行保存；停顿后再落盘，避免每个按键都写一次 DataStore。 */
    fun setIndexSourceText(text: String) {
        indexSettings.setIndexSourceText(text, viewModelScope)
    }

    /** 关闭插件设置弹层时立即落盘，避免刚改完就切走而丢掉暂停写入。 */
    fun savePluginSettings() {
        indexSettings.save(viewModelScope)
    }

    /** 重新检测插件运行时容器状态；进入插件页、回到前台和下拉刷新时调用。 */
    fun refreshRuntimeStatus() {
        runtimeState.refreshRuntimeStatus(viewModelScope)
    }

    /** 重新扫描已安装插件；不重启运行中的插件进程。 */
    fun refresh() {
        runtimeState.refresh(viewModelScope)
    }

    fun refreshDevProjects() {
        devProjectsCoordinator.refreshDevProjects(viewModelScope)
    }

    /** 打开尚未登记的开发项目的开关：直接从开发目录登记并启用。 */
    fun enableDevProject(project: PluginDevProject) {
        installCoordinator.enableDevProject(project, viewModelScope)
    }

    fun reloadDevProject(dirName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            devProjectsCoordinator.reloadDevProject(dirName)?.let { error ->
                installCoordinator.showDevFailure(listOf(error))
            }
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        installCoordinator.setEnabled(id, enabled, viewModelScope)
    }

    fun uninstall(id: String) {
        installCoordinator.uninstall(id, viewModelScope)
    }

    /** 插件级 Shizuku 授权；关闭后该插件无法再通过 Shizuku 执行命令。 */
    fun setShizukuGranted(plugin: InstalledPlugin, granted: Boolean) {
        grants.setShizukuGranted(plugin, granted, viewModelScope)
    }

    /** 插件级悬浮窗授权；撤销时立即关闭该插件已经打开的窗口。 */
    fun setOverlayGranted(plugin: InstalledPlugin, granted: Boolean) {
        grants.setOverlayGranted(plugin, granted, viewModelScope)
    }

    /** 插件级备份事件授权；撤销后宿主不再向该插件下发备份与还原文件。 */
    fun setBackupGranted(plugin: InstalledPlugin, granted: Boolean) {
        grants.setBackupGranted(plugin, granted, viewModelScope)
    }

    /** 聊天显示转化授权；按插件独立启用或撤销，可同时启用多个插件。 */
    fun setChatDisplayGranted(plugin: InstalledPlugin, granted: Boolean) {
        grants.setChatDisplayGranted(plugin, granted, viewModelScope)
    }

    /** 准备依赖：在本地容器、插件安装目录执行；同一插件不并发启动两次。 */
    fun prepareDependencies(id: String) {
        runtimeState.prepareDependencies(id)
    }

    /** 语言服务器安装：命令来自清单，执行前由详情页展示；同一 server 不并发执行。 */
    fun installLanguageServer(pluginId: String, localId: String) {
        runtimeState.installLanguageServer(pluginId, localId)
    }

    /** 插件专属数据目录；槽位入口与桥必须使用同一落点。 */
    fun dataDirFor(pluginId: String): File = runtimeState.dataDirFor(pluginId)

    /**
     * 槽位动作入口：复核插件仍启用后调用 runtime 的 `ui.invoke`。
     * handler 可返回 `{message}` 与可选的 `edits`；edits 交给调用方按编辑器会话校验后应用；
     * 返回 Adaptive Card 时经 [PluginUiActionResult.card] 交给宿主弹层。[extraArgs] 供卡片弹层的 submit 回调传参。
     */
    fun runUiAction(
        entry: PluginUiEntry,
        entryContext: PluginEntryContext,
        extraArgs: JsonObject = JsonObject(emptyMap()),
        onResult: (PluginUiActionResult) -> Unit
    ) {
        uiActions.runAction(entry, entryContext, viewModelScope, extraArgs, onResult)
    }

    /** 为插件设置页构造宿主桥；桥与 WebView 一起缓存，由 [PluginWebViewCache] 统一释放。 */
    fun createWebBridge(
        page: PluginPage,
        pluginVersion: String,
        languageTag: String,
        theme: () -> String,
        onClosePage: () -> Unit,
        post: (String) -> Unit,
        pageContext: () -> PluginEntryContext = { PluginEntryContext() }
    ): PluginWebBridge {
        return bridgeFactory.create(
            page = page,
            pluginVersion = pluginVersion,
            languageTag = languageTag,
            theme = theme,
            onClosePage = onClosePage,
            post = post,
            pageContext = pageContext
        )
    }
}
