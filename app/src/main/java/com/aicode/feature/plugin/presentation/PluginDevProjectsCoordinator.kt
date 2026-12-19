package com.aicode.feature.plugin.presentation

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.PluginDevSettingsRepository
import com.aicode.feature.plugin.domain.ManifestParseResult
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import com.aicode.feature.workspace.watch.FileChangeHub
import com.aicode.feature.workspace.watch.WatchFilter
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

/**
 * 开发项目协调器：开发模式开关、开发目录（`~/.aicode/plugin-dev`）的项目扫描与文件监听，
 * 以及已安装开发项目在内容或版本变化后的自动重新打包替换。
 *
 * 不持有协程作用域：开发开关的收集与目录监听由 ViewModel 调用 [observe] 启动；其余动作经 [scope] 参数在调用方作用域执行。
 */
class PluginDevProjectsCoordinator @Inject constructor(
    private val manager: PluginManager,
    private val fileChangeHub: FileChangeHub,
    private val devSettingsRepository: PluginDevSettingsRepository,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val pluginHookDispatcher: PluginHookDispatcher
) {
    private val _devMode = MutableStateFlow(false)
    val devMode: StateFlow<Boolean> = _devMode.asStateFlow()

    /** 开发者目录固定挂在容器 `~/.aicode/plugin-dev`，每个子目录是一个插件项目。 */
    val devRootPath: String = "~/.aicode/plugin-dev"

    private val _devProjects = MutableStateFlow<List<PluginDevProject>>(emptyList())
    val devProjects: StateFlow<List<PluginDevProject>> = _devProjects.asStateFlow()

    private val _devRefreshing = MutableStateFlow(false)
    val devRefreshing: StateFlow<Boolean> = _devRefreshing.asStateFlow()

    private var devWatcherJob: Job? = null
    private val devLastLoaded = mutableMapOf<String, Long>()

    /** 启动开发开关的收集：开启时扫描项目并监听目录，关闭时停止监听并清空列表。 */
    fun observe(scope: CoroutineScope) {
        scope.launch {
            devSettingsRepository.enabled.collect { enabled ->
                _devMode.value = enabled
                if (enabled) {
                    refreshDevProjects(scope)
                    startDevWatcher(scope)
                } else {
                    devWatcherJob?.cancel()
                    devWatcherJob = null
                    _devProjects.value = emptyList()
                }
            }
        }
    }

    fun setDevMode(enabled: Boolean, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) { devSettingsRepository.setEnabled(enabled) }
    }

    fun refreshDevProjects(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            _devRefreshing.value = true
            try {
                _devProjects.value = scanDevProjects()
            } finally {
                _devRefreshing.value = false
            }
        }
    }

    /** 开发侧载安装完成后绑定目录、记录该目录的加载基线并刷新项目列表。 */
    suspend fun onInstalled(pluginId: String, dirName: String, scope: CoroutineScope) {
        if (!manager.bindDevelopment(pluginId, dirName)) {
            FileLogger.w(TAG, "绑定开发插件失败: $dirName")
        }
        devLastLoaded[dirName] = devDirModified(dirName)
        refreshDevProjects(scope)
    }

    /** 扫描开发目录：每个含 plugin.json 的子目录视为一个项目。 */
    private fun scanDevProjects(): List<PluginDevProject> {
        manager.ensureLoaded()
        val installed = manager.plugins.value.associate { it.id to it.record.version }
        return manager.devDir.listFiles().orEmpty()
            .filter { it.isDirectory }
            .map { dir ->
                val manifestFile = File(dir, "plugin.json")
                val parsed = runCatching {
                    if (manifestFile.isFile) PluginManifestParser.parse(manifestFile.readText()) else null
                }.getOrNull()
                val isTheme = (parsed as? ManifestParseResult.Success)?.manifest?.themes?.isNotEmpty() == true
                val lastModified = if (isTheme) manifestFile.lastModified() else {
                    dir.walkTopDown().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: 0L
                }
                when (parsed) {
                    is ManifestParseResult.Success -> PluginDevProject(
                        dirName = dir.name,
                        pluginId = parsed.manifest.id,
                        version = parsed.manifest.version.toString(),
                        installedVersion = installed[parsed.manifest.id],
                        installedDevelopment = manager.plugins.value.any { plugin ->
                            plugin.id == parsed.manifest.id && plugin.record.sourceKind == "development" &&
                                plugin.record.devDirName == dir.name
                        },
                        lastModified = lastModified,
                        error = PluginErrorCode.THEME_DEV_UNSUPPORTED.takeIf { isTheme },
                        name = parsed.manifest.name,
                        description = parsed.manifest.description,
                        publisher = parsed.manifest.publisher
                    )
                    else -> PluginDevProject(
                        dirName = dir.name,
                        pluginId = "",
                        version = "",
                        installedVersion = null,
                        installedDevelopment = false,
                        lastModified = lastModified,
                        error = (parsed as? ManifestParseResult.Failure)?.errors?.firstOrNull()?.code
                            ?: PluginErrorCode.MANIFEST_MISSING
                    )
                }
            }
            .sortedBy { it.dirName }
    }

    /** 开发模式开启期间监听开发目录；事件批次合并后重扫，已安装项目变化时自动重新打包替换。 */
    @OptIn(FlowPreview::class)
    private fun startDevWatcher(scope: CoroutineScope) {
        if (devWatcherJob?.isActive == true) return
        devWatcherJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    scanDevChanges()
                    fileChangeHub.watchHostDir(
                        hostDir = manager.devDir,
                        recursive = true,
                        filter = WatchFilter(ignoredNames = DEV_IGNORED_NAMES, followGitignore = false),
                        fallbackPoll = true
                    )
                        .debounce(DEV_RELOAD_DEBOUNCE_MS)
                        .collect { scanDevChanges() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.w(TAG, "开发插件监听失败，稍后重试", e)
                    delay(DEV_WATCH_RETRY_MS)
                }
            }
        }
    }

    /** 重扫开发目录；已安装项目内容或版本有变化时重新打包替换。 */
    private suspend fun scanDevChanges() {
        val projects = scanDevProjects()
        _devProjects.value = projects
        projects.forEach { project ->
            if (project.error != null) return@forEach
            val baseline = devLastLoaded[project.dirName]
            val versionChanged = project.installedVersion != null &&
                project.installedVersion != project.version
            if (baseline == null && !versionChanged) {
                if (project.installedVersion != null) devLastLoaded[project.dirName] = project.lastModified
                return@forEach
            }
            if (project.installedVersion != null && project.installedDevelopment &&
                (versionChanged || project.lastModified > (baseline ?: 0L))
            ) {
                if (reloadDevProject(project)) {
                    devLastLoaded[project.dirName] = project.lastModified
                    FileLogger.i(TAG, "开发插件已重载: ${project.dirName}")
                }
            }
        }
    }

    private suspend fun reloadDevProject(project: PluginDevProject): Boolean {
        return try {
            if (!manager.reloadDevelopment(project.dirName)) return false
            pluginRuntimeManager.closePlugin(project.pluginId)
            pluginHookDispatcher.dispatchPluginInstalled(project.pluginId, project.installedVersion)
            true
        } catch (e: Exception) {
            FileLogger.w(TAG, "自动重载开发插件失败: ${project.dirName}", e)
            false
        }
    }

    private fun devDirModified(dirName: String): Long =
        File(manager.devDir, dirName).walkTopDown().filter { it.isFile }
            .maxOfOrNull { it.lastModified() } ?: 0L

    private companion object {
        const val TAG = "PluginDevProjectsCoordinator"
        const val DEV_RELOAD_DEBOUNCE_MS = 500L
        const val DEV_WATCH_RETRY_MS = 1_000L

        /** 构建产物类目录不参与开发目录监听，避免一次编译触发整批重扫。 */
        val DEV_IGNORED_NAMES = setOf(".git", "node_modules", ".venv", "__pycache__", ".idea")
    }
}
