package com.aicode.feature.plugin.presentation

import com.aicode.core.util.FileLogger
import com.aicode.feature.editor.data.lsp.LanguageServerInstaller
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginDependencyCoordinator
import com.aicode.feature.plugin.runtime.PluginDependencyUiState
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import com.aicode.feature.plugin.runtime.PluginRuntimeStatus
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 插件运行状态协调器：运行时容器状态检测、插件列表重扫、依赖准备与语言服务器安装。
 *
 * 不持有协程作用域：容器状态检测与列表刷新经 [scope] 参数在调用方作用域执行；
 * 依赖与语言服务器的安装由应用级单例执行，这里只透传其状态。
 */
class PluginRuntimeStateCoordinator @Inject constructor(
    private val manager: PluginManager,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val dependencyCoordinator: PluginDependencyCoordinator,
    private val languageServerInstaller: LanguageServerInstaller
) {
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    /** 插件运行时容器状态；null 表示尚未检测完成。 */
    private val _runtimeStatus = MutableStateFlow<PluginRuntimeStatus?>(null)
    val runtimeStatus: StateFlow<PluginRuntimeStatus?> = _runtimeStatus.asStateFlow()
    private var runtimeStatusJob: Job? = null

    /** 依赖准备由应用级单例执行，离开插件页/设置页后状态仍然存在。 */
    val dependencyStates: StateFlow<Map<String, PluginDependencyUiState>> = dependencyCoordinator.states

    /** 安装由应用级单例执行，离开插件页/设置页后状态仍然存在。 */
    val languageServerInstallStates = languageServerInstaller.states

    /** 重新检测插件运行时容器状态；进入插件页、回到前台和下拉刷新时调用。 */
    fun refreshRuntimeStatus(scope: CoroutineScope) {
        runtimeStatusJob?.cancel()
        runtimeStatusJob = scope.launch(Dispatchers.IO) {
            runCatching { pluginRuntimeManager.runtimeStatus() }
                .onSuccess { _runtimeStatus.value = it }
                .onFailure { FileLogger.w(TAG, "读取插件运行时状态失败", it) }
        }
    }

    /** 重新扫描已安装插件；不重启运行中的插件进程。 */
    fun refresh(scope: CoroutineScope) {
        if (_refreshing.value) return
        _refreshing.value = true
        scope.launch(Dispatchers.IO) {
            runCatching { manager.refresh() }
                .onFailure { FileLogger.w(TAG, "刷新插件失败", it) }
            _refreshing.value = false
        }
    }

    /** 准备依赖：在本地容器、插件安装目录执行；同一插件不并发启动两次。 */
    fun prepareDependencies(id: String) {
        dependencyCoordinator.start(id)
    }

    /** 语言服务器安装：命令来自清单，执行前由详情页展示；同一 server 不并发执行。 */
    fun installLanguageServer(pluginId: String, localId: String) {
        val server = manager.plugins.value.firstOrNull { it.id == pluginId }
            ?.content?.languageServers?.firstOrNull { it.localId == localId }
            ?: return
        val title = server.name.resolve(Locale.getDefault().toLanguageTag())
        languageServerInstaller.start("$pluginId:$localId", pluginId, server.install, title)
    }

    /** 插件专属数据目录；槽位入口与桥必须使用同一落点。 */
    fun dataDirFor(pluginId: String): File = manager.dataDirFor(pluginId)

    private companion object {
        const val TAG = "PluginRuntimeStateCoordinator"
    }
}
