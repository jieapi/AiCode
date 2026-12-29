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
import com.aicode.feature.plugin.domain.PluginDevSourceFiles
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
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 一次重载的判定结果。 */
private enum class ReloadDecision {
    /** 没有变化，不做任何事。 */
    NONE,

    /** 只有页面源码变化且页面开发服务器在运行，由它即时编译，不重启运行时。 */
    PAGES_ONLY,

    /** 需要重新构建并重载运行时。 */
    RELOAD
}

/**
 * 开发项目协调器：开发模式开关、开发目录（`~/.aicode/plugin-dev`）的项目扫描与文件监听，
 * 以及已登记开发项目在内容或版本变化后的自动重载。
 *
 * 每个项目持有独立的重载锁：同一项目内保存事件串行处理，不同项目之间并行，
 * 一个项目安装依赖时不会阻塞其他项目的重载。
 *
 * 不持有协程作用域：开发开关的收集与目录监听由 ViewModel 调用 [observe] 启动；其余动作经 [scope] 参数在调用方作用域执行。
 */
@Singleton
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

    /** [observe] 传入的作用域，自动重载在其中执行，不阻塞文件监听。 */
    private var reloadScope: CoroutineScope? = null

    /** 每个项目的重载锁；按目录名索引，项目移除后由 [scanDevChanges] 清理。 */
    private val reloadLocks = ConcurrentHashMap<String, Mutex>()

    /** 最近一次成功加载时的源码时间戳基线。 */
    private val devLastLoaded = ConcurrentHashMap<String, Long>()

    /** 最近一次成功构建时，页面源码以外文件的最新修改时间。 */
    private val devLastBuilt = ConcurrentHashMap<String, Long>()

    /** 启动开发开关的收集：开启时扫描项目并监听目录，关闭时停止监听并清空列表。 */
    fun observe(scope: CoroutineScope) {
        reloadScope = scope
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
                scanDevChanges()
            } finally {
                _devRefreshing.value = false
            }
        }
    }

    /** 开发项目登记完成后记录该目录的加载基线并刷新项目列表。 */
    suspend fun onInstalled(dirName: String, scope: CoroutineScope) {
        markLoaded(dirName)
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
                val lastModified = if (isTheme) manifestFile.lastModified() else PluginDevSourceFiles.lastModified(dir)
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
                        filter = WatchFilter(ignoredNames = PluginDevSourceFiles.IGNORED_DIR_NAMES, followGitignore = false),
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

    /**
     * 重扫开发目录；已登记项目内容或版本有变化时重新读取开发目录。
     * 变化的项目各自在自己的协程里重载，不同项目互不阻塞，也不阻塞监听本身。
     */
    private suspend fun scanDevChanges() {
        val projects = scanDevProjects()
        _devProjects.value = projects
        val live = projects.map { it.dirName }.toSet()
        listOf(devLastLoaded, devLastBuilt, reloadLocks).forEach { it.keys.retainAll(live) }
        val scope = reloadScope ?: return
        projects.filter { it.error == null }.forEach { project ->
            scope.launch(Dispatchers.IO) { reloadIfChanged(project) }
        }
        reconcilePageServers(projects)
    }

    /** 对照基线判断项目是否需要重载；需要时在该项目的锁内执行。 */
    private suspend fun reloadIfChanged(project: PluginDevProject) {
        if (!project.installedDevelopment || project.installedVersion == null) return
        val versionChanged = project.installedVersion != project.version
        val baseline = devLastLoaded[project.dirName]
        // 首次看到已登记的项目（例如应用启动后）只记录基线，不重载；
        // 但构建产物缺失（如手动删除 dist）时记录会显示损坏，直接重建而不是等源码变化。
        if (baseline == null && !versionChanged) {
            if (devPluginBroken(project)) {
                val error = reloadDevProject(project)
                if (error == null) markLoaded(project.dirName)
                else FileLogger.w(TAG, "开发插件产物缺失，自动重建失败: ${project.dirName}")
                return
            }
            devLastLoaded[project.dirName] = project.lastModified
            return
        }
        if (!versionChanged && baseline != null && project.lastModified <= baseline) return
        reloadLocks.getOrPut(project.dirName) { Mutex() }.withLock {
            // 等锁期间可能已被上一轮重载更新基线。
            val current = _devProjects.value.firstOrNull { it.dirName == project.dirName } ?: return@withLock
            if (!versionChanged && devLastLoaded[project.dirName]?.let { current.lastModified <= it } == true) return@withLock
            val decision = decideReload(current)
            val error = when (decision) {
                ReloadDecision.NONE, ReloadDecision.PAGES_ONLY -> null
                ReloadDecision.RELOAD -> reloadDevProject(current)
            }
            if (error == null) {
                markLoaded(project.dirName)
                if (decision == ReloadDecision.RELOAD) {
                    FileLogger.i(TAG, "开发插件已重载: ${project.dirName}")
                }
            }
        }
    }

    /** 已登记的开发插件当前是否未能正常加载（如构建产物被删）。 */
    private fun devPluginBroken(project: PluginDevProject): Boolean {
        val id = PluginManifestParser.developmentPluginId(project.pluginId)
        val installed = manager.plugins.value.firstOrNull { it.id == id } ?: return false
        return installed.status != PluginStatus.OK
    }

    /**
     * 记录加载基线。插件进程在重载后启动时可能向项目目录写入文件，基线取「当前时间 + 宽限期」，
     * 避免这类写入立刻再触发一轮重载；宽限期之后的保存照常触发。
     */
    private fun markLoaded(dirName: String) {
        devLastLoaded[dirName] = maxOf(devDirModified(dirName), System.currentTimeMillis() + RELOAD_SETTLE_GRACE_MS)
    }

    /**
     * 页面开发服务器运行时，页面源码由它即时编译；只有页面以外的源码变化才需要重新构建并重载运行时。
     * 没有构建脚本的项目不做页面分流，任何源码变化都重载运行时。
     */
    private fun decideReload(project: PluginDevProject): ReloadDecision {
        val id = PluginManifestParser.developmentPluginId(project.pluginId)
        val dir = File(manager.devDir, project.dirName)
        val pageServerRunning = pageServer.isReady(id)
        val hasBuild = commandRunner.needsBuild(dir)
        val runtimeTouched = devLastBuilt[project.dirName]?.let { runtimeModified(dir) > it } ?: false
        return when {
            pageServerRunning && hasBuild && !runtimeTouched -> ReloadDecision.PAGES_ONLY
            else -> ReloadDecision.RELOAD
        }
    }

    /** 立即重扫开发目录并刷新列表；供调试桥在未开始监听时补齐状态。 */
    suspend fun refreshNow() {
        scanDevChanges()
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
        PluginDevPageServerState.ids().filter { it !in wanted }.forEach(pageServer::stop)
    }

    /**
     * 登记前准备开发项目：依赖由开发者自行安装，这里只检查声明了依赖却未安装的情况；
     * 登记了 build 脚本时构建。返回 null 表示可以登记，否则返回要展示给使用者的错误。
     */
    suspend fun prepare(project: PluginDevProject): PluginError? {
        val dir = File(manager.devDir, project.dirName)
        val manifest = runCatching {
            (PluginManifestParser.parse(File(dir, "plugin.json").readText()) as? ManifestParseResult.Success)?.manifest
        }.getOrNull()
        val missing = PluginDevSourceFiles.missingDependencyCommand(dir, manifest?.runtime?.dependencies)
        if (missing != null) {
            FileLogger.w(TAG, "开发插件依赖未安装: ${project.dirName}，建议执行: $missing")
            return PluginError(PluginErrorCode.DEV_DEPENDENCIES_MISSING, missing)
        }
        val error = buildIfNeeded(project, PluginManifestParser.developmentPluginId(project.pluginId))
        if (error != null) return error
        markLoaded(project.dirName)
        return null
    }

    /** 重新读取已登记的开发项目并重启其运行时；未登记或失败时返回错误。 */
    suspend fun reloadDevProject(dirName: String): PluginError? {
        val project = _devProjects.value.firstOrNull { it.dirName == dirName && it.installedDevelopment }
            ?: return PluginError(PluginErrorCode.FILE_MISSING, dirName)
        return reloadLocks.getOrPut(dirName) { Mutex() }.withLock {
            val error = reloadDevProject(project)
            if (error == null) markLoaded(dirName)
            error
        }
    }

    /** 登记了 build 脚本时构建；返回 null 表示无需构建或构建成功。 */
    private suspend fun buildIfNeeded(project: PluginDevProject, id: String): PluginError? {
        val dir = File(manager.devDir, project.dirName)
        if (!commandRunner.needsBuild(dir)) return null
        val result = commandRunner.build(dir, id, skipPages = pageServer.isReady(id))
        if (result is PluginDevCommandResult.Failed) {
            FileLogger.w(TAG, "开发插件构建失败: ${project.dirName}\n${result.message}")
            return PluginError(PluginErrorCode.DEV_BUILD_FAILED, result.message.take(MAX_ERROR_DETAIL_CHARS))
        }
        devLastBuilt[project.dirName] = runtimeModified(dir)
        return null
    }

    /** 页面源码以外文件的最新修改时间。 */
    private fun runtimeModified(dir: File): Long = PluginDevSourceFiles.of(dir)
        .filter { !it.relativeTo(dir).invariantSeparatorsPath.startsWith("src/pages/") }
        .maxOfOrNull { it.lastModified() } ?: 0L

    private suspend fun reloadDevProject(project: PluginDevProject): PluginError? {
        val id = PluginManifestParser.developmentPluginId(project.pluginId)
        return try {
            buildIfNeeded(project, id)?.let { return it }
            if (!manager.reloadDevelopment(project.dirName)) {
                return PluginError(PluginErrorCode.CONTENT_INVALID, project.dirName)
            }
            pluginRuntimeManager.closePlugin(id)
            pluginHookDispatcher.dispatchPluginInstalled(id, project.installedVersion)
            null
        } catch (e: Exception) {
            FileLogger.w(TAG, "自动重载开发插件失败: ${project.dirName}", e)
            PluginError(PluginErrorCode.CONTENT_INVALID, e.message ?: e.javaClass.simpleName)
        }
    }

    /** 源码文件的最新修改时间；依赖与构建产物目录不计入。 */
    private fun devDirModified(dirName: String): Long = PluginDevSourceFiles.lastModified(File(manager.devDir, dirName))

    private companion object {
        const val TAG = "PluginDevProjectsCoordinator"
        const val DEV_RELOAD_DEBOUNCE_MS = 500L
        const val DEV_WATCH_RETRY_MS = 1_000L

        /** 弹窗里展示的构建输出上限；完整输出在对应的终端标签里。 */
        const val MAX_ERROR_DETAIL_CHARS = 600

        /** 重载完成后忽略项目目录写入的时间，覆盖插件进程启动时的落盘。 */
        const val RELOAD_SETTLE_GRACE_MS = 2_000L
    }
}
