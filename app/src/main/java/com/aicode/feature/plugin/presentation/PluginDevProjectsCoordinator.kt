package com.aicode.feature.plugin.presentation

import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.PluginDevSettingsRepository
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import com.aicode.feature.plugin.domain.ContentLoadResult
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.ManifestParseResult
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginContentLoader
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.runtime.PluginDevCommandResult
import com.aicode.feature.plugin.runtime.PluginDevCommandRunner
import com.aicode.feature.plugin.runtime.PluginDevPageServer
import com.aicode.feature.plugin.runtime.PluginDevPageServerState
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
 * 以及已登记开发项目在内容或版本变化后的自动重载。
 *
 * 不持有协程作用域：开发开关的收集与目录监听由 ViewModel 调用 [observe] 启动；其余动作经 [scope] 参数在调用方作用域执行。
 */
class PluginDevProjectsCoordinator @Inject constructor(
    private val manager: PluginManager,
    private val fileChangeHub: FileChangeHub,
    private val devSettingsRepository: PluginDevSettingsRepository,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val pluginHookDispatcher: PluginHookDispatcher,
    private val commandRunner: PluginDevCommandRunner,
    private val pageServer: PluginDevPageServer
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
    private val devLastBuilt = mutableMapOf<String, Long>()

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
                    pageServer.stopAll()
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

    /** 开发项目登记完成后记录该目录的加载基线并刷新项目列表。 */
    suspend fun onInstalled(dirName: String, scope: CoroutineScope) {
        devLastLoaded[dirName] = devDirModified(dirName)
        refreshDevProjects(scope)
    }

    /** 扫描开发目录：每个含 plugin.json 的子目录视为一个项目。 */
    private fun scanDevProjects(): List<PluginDevProject> {
        manager.ensureLoaded()
        return manager.devDir.listFiles().orEmpty()
            .filter { it.isDirectory }
            .map { dir ->
                val manifestFile = File(dir, "plugin.json")
                val parsed = runCatching {
                    if (manifestFile.isFile) PluginManifestParser.parse(manifestFile.readText()) else null
                }.getOrNull()
                val isTheme = (parsed as? ManifestParseResult.Success)?.manifest?.themes?.isNotEmpty() == true
                val lastModified = if (isTheme) manifestFile.lastModified() else sourceFiles(dir).maxOfOrNull { it.lastModified() } ?: 0L
                val development = (parsed as? ManifestParseResult.Success)?.manifest?.let { manifest ->
                    manager.plugins.value.firstOrNull { plugin ->
                        plugin.id == PluginManifestParser.developmentPluginId(manifest.id) &&
                            plugin.record.sourceKind == "development" && plugin.record.devDirName == dir.name
                    }
                }
                when (parsed) {
                    is ManifestParseResult.Success -> PluginDevProject(
                        dirName = dir.name,
                        pluginId = parsed.manifest.id,
                        version = parsed.manifest.version.toString(),
                        installedVersion = development?.record?.version,
                        installedDevelopment = development != null,
                        lastModified = lastModified,
                        error = PluginErrorCode.THEME_DEV_UNSUPPORTED.takeIf { isTheme },
                        preview = if (development != null) null else previewPlugin(dir, parsed.manifest, isTheme),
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

    /** 未注册项目的列表条目：仅用于展示，不写入安装记录。 */
    private fun previewPlugin(dir: File, manifest: PluginManifest, isTheme: Boolean): InstalledPlugin {
        val record = PluginRecord(
            id = PluginManifestParser.developmentPluginId(manifest.id),
            version = manifest.version.toString(),
            enabled = false,
            installedAt = 0L,
            origin = PluginInstallOrigin.KIND_LOCAL,
            archiveSha256 = "",
            manifestSha256 = "",
            sourceKind = SOURCE_DEVELOPMENT,
            devDirName = dir.name
        )
        if (isTheme) {
            return InstalledPlugin(
                record, PluginStatus.INVALID, manifest, PluginContent(),
                listOf(PluginError(PluginErrorCode.THEME_DEV_UNSUPPORTED))
            )
        }
        return when (val content = PluginContentLoader.load(dir, manifest, pluginId = record.id)) {
            is ContentLoadResult.Failed -> InstalledPlugin(record, PluginStatus.OK, manifest, PluginContent())
            is ContentLoadResult.Ok -> InstalledPlugin(record, PluginStatus.OK, manifest, content.content)
        }
    }

    /** 开发模式开启期间监听开发目录；事件批次合并后重扫，已登记项目变化时自动重载。 */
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

    /** 重扫开发目录；已登记项目内容或版本有变化时重新读取开发目录。 */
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
                    devLastLoaded[project.dirName] = devDirModified(project.dirName)
                    FileLogger.i(TAG, "开发插件已重载: ${project.dirName}")
                }
            }
        }
        reconcilePageServers(projects)
    }

    /** 启用中的开发插件有页面源码时启动页面开发服务器，不再符合条件时停止。 */
    private fun reconcilePageServers(projects: List<PluginDevProject>) {
        val wanted = projects.filter { project ->
            project.installedDevelopment && project.error == null &&
                manager.plugins.value.any {
                    it.id == PluginManifestParser.developmentPluginId(project.pluginId) && it.isActive
                }
        }.map { PluginManifestParser.developmentPluginId(it.pluginId) to it }.toMap()
        wanted.forEach { (id, project) ->
            val dir = File(manager.devDir, project.dirName)
            if (pageServer.supports(dir) && !pageServer.isRunning(id)) pageServer.start(id, dir)
        }
        runningPageServerIds().filter { it !in wanted }.forEach(pageServer::stop)
    }

    private fun runningPageServerIds(): Set<String> = PluginDevPageServerState.ids()

    /** 登记前准备开发项目：缺少依赖时安装，登记了 build 脚本时构建。 */
    suspend fun prepare(project: PluginDevProject): Boolean {
        if (!buildIfNeeded(project, PluginManifestParser.developmentPluginId(project.pluginId))) return false
        devLastLoaded[project.dirName] = devDirModified(project.dirName)
        return true
    }

    /** 重新读取已登记的开发项目并重启其运行时；未登记时返回 false。 */
    suspend fun reloadDevProject(dirName: String): Boolean {
        val project = _devProjects.value.firstOrNull { it.dirName == dirName && it.installedDevelopment }
            ?: return false
        if (!reloadDevProject(project)) return false
        devLastLoaded[dirName] = devDirModified(dirName)
        return true
    }

    private suspend fun buildIfNeeded(project: PluginDevProject, id: String): Boolean {
        val dir = File(manager.devDir, project.dirName)
        if (!commandRunner.needsBuild(dir)) return true
        if (!File(dir, "node_modules").isDirectory) {
            val result = commandRunner.installDependencies(dir, id)
            if (result is PluginDevCommandResult.Failed) {
                FileLogger.w(TAG, "开发插件依赖安装失败: ${project.dirName}\n${result.message}")
                return false
            }
        }
        val result = commandRunner.build(dir, id, skipPages = pageServer.isRunning(id))
        if (result is PluginDevCommandResult.Failed) {
            FileLogger.w(TAG, "开发插件构建失败: ${project.dirName}\n${result.message}")
            return false
        }
        devLastBuilt[project.dirName] = runtimeModified(dir)
        return true
    }

    /** 页面源码以外文件的最新修改时间。 */
    private fun runtimeModified(dir: File): Long = sourceFiles(dir)
        .filter { !it.relativeTo(dir).invariantSeparatorsPath.startsWith("src/pages/") }
        .maxOfOrNull { it.lastModified() } ?: 0L

    private suspend fun reloadDevProject(project: PluginDevProject): Boolean {
        val id = PluginManifestParser.developmentPluginId(project.pluginId)
        val dir = File(manager.devDir, project.dirName)
        return try {
            // 页面开发服务器运行时，页面源码由它即时编译；只有页面以外的源码变化才需要重新构建并重载运行时。
            val pagesOnly = pageServer.isRunning(id) && commandRunner.needsBuild(dir) &&
                runtimeModified(dir) <= (devLastBuilt[project.dirName] ?: 0L)
            if (pagesOnly) return true
            if (!buildIfNeeded(project, id)) return false
            if (!manager.reloadDevelopment(project.dirName)) return false
            pluginRuntimeManager.closePlugin(id)
            pluginHookDispatcher.dispatchPluginInstalled(id, project.installedVersion)
            true
        } catch (e: Exception) {
            FileLogger.w(TAG, "自动重载开发插件失败: ${project.dirName}", e)
            false
        }
    }

    /** 源码文件的最新修改时间；依赖与构建产物目录不计入。 */
    private fun devDirModified(dirName: String): Long = sourceFiles(File(manager.devDir, dirName))
        .maxOfOrNull { it.lastModified() } ?: 0L

    private fun sourceFiles(dir: File) = dir.walkTopDown().filter {
        it.isFile && it.relativeTo(dir).invariantSeparatorsPath.split('/').none { part -> part in DEV_IGNORED_NAMES }
    }

    private companion object {
        const val TAG = "PluginDevProjectsCoordinator"
        const val DEV_RELOAD_DEBOUNCE_MS = 500L
        const val DEV_WATCH_RETRY_MS = 1_000L

        /** 构建产物类目录不参与开发目录监听，避免一次编译触发整批重扫。 */
        val DEV_IGNORED_NAMES = setOf(".git", "node_modules", ".venv", "__pycache__", ".idea", "dist")
    }
}
