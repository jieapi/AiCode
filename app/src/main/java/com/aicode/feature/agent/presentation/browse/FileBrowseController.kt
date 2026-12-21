package com.aicode.feature.agent.presentation.browse

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.aicode.core.util.FileLogger
import com.aicode.core.util.GitIgnoreMatcher
import com.aicode.feature.workspace.watch.FileChangeHub
import com.aicode.feature.workspace.watch.asDirtySignal
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.ContainerOsDetector
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.agent.presentation.BrowseClipboard
import com.aicode.feature.agent.presentation.FileBrowseState
import com.aicode.feature.agent.presentation.FileTreeNode
import com.aicode.feature.agent.presentation.FileTreeRoot
import com.aicode.feature.execution.domain.ContainerSettings
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.core.workspace.FileEntry
import com.aicode.feature.workspace.domain.UriPathResolver
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.core.workspace.isValidFileEntryName
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.FileAlreadyExistsException

@OptIn(FlowPreview::class)
class FileBrowseController(
    private val context: Context,
    private val fileAccess: FileAccessProvider,
    private val fileChangeHub: FileChangeHub,
    private val containerSettingsRepository: ContainerSettings,
    private val executionModeHolder: ExecutionModeHolder,
    private val containerOsDetector: ContainerOsDetector,
    private val currentWorkspaceModel: StateFlow<Workspace?>,
    private val scope: CoroutineScope
) {

    /** 文件树「+」添加的本机文件夹记录：宿主真实路径 + 目录选择器 URI。 */
    @Serializable
    private data class LocalFolderPref(val hostPath: String, val uri: String)

    /** 本机文件夹根的持久化（重启保留）。 */
    private val localFolderPrefs =
        context.getSharedPreferences("file_tree_local_folders", Context.MODE_PRIVATE)

    /** 构造时读到的本机文件夹记录；解析失败为 null，[_localFolders] 先按空列表展示，[addLocalFolder] 不写回。 */
    private val initialLocalFolders: List<LocalFolderPref>? = readLocalFolders()

    /** [initialLocalFolders] 是否读取成功；为 false 时 [addLocalFolder] 中止，不把空列表写回覆盖旧记录。 */
    private val localFoldersReadable = initialLocalFolders != null

    /** 文件树「+」添加的本机文件夹根，按添加顺序排在容器根之后。 */
    private val _localFolders = MutableStateFlow(initialLocalFolders ?: emptyList())

    /** 侧边栏「文件」Tab 已展开的目录集合（容器路径）。含工作区根：根也可折叠，默认展开；按工作区持久化。 */
    private val _expandedPaths = MutableStateFlow(setOf(WorkspacePathMapper.CONTAINER_ROOT))

    /** 文件树展开状态按工作区 ref 持久化（同一 path 跨后端实例隔离）；旧版仅 path 的记录继续读取。 */
    private val expansionPrefs = context.getSharedPreferences("file_tree_expansion", Context.MODE_PRIVATE)

    private fun expansionKey(scope: BrowseScope): String? =
        scope.ref?.stableKey ?: scope.workspace.takeIf { it.isNotBlank() }

    /** 读取某工作区作用域持久化的展开集；无记录时默认只展开工作区根。 */
    private fun loadExpansion(scope: BrowseScope): Set<String> {
        val key = expansionKey(scope) ?: return setOf(WorkspacePathMapper.CONTAINER_ROOT)
        val saved = expansionPrefs.getStringSet(key, null)
            ?: scope.ref?.let { expansionPrefs.getStringSet(scope.workspace, null) }
        return saved?.toSet() ?: setOf(WorkspacePathMapper.CONTAINER_ROOT)
    }

    /** 持久化当前工作区作用域的展开集（传新集合副本，SharedPreferences 禁止复用已存实例）。 */
    private fun saveExpansion(scope: BrowseScope?, paths: Set<String>) {
        val key = scope?.let(::expansionKey)?.takeIf { it.isNotBlank() } ?: return
        expansionPrefs.edit().putStringSet(key, HashSet(paths)).apply()
    }
    val expandedPaths: StateFlow<Set<String>> = _expandedPaths.asStateFlow()

    /** 正在展开、等待列目录返回的目录路径（远程 SSH 下 listFiles 可能耗时数秒）；UI 在该行显示等待动画。 */
    private val _expandingPath = MutableStateFlow<String?>(null)
    val expandingPath: StateFlow<String?> = _expandingPath.asStateFlow()

    /** 正在执行写操作（新建/重命名/删除/复制/移动）的条目路径集合；UI 在对应行与工具栏显示等待动画。 */
    private val _fileOpPaths = MutableStateFlow<Set<String>>(emptySet())
    val fileOpPaths: StateFlow<Set<String>> = _fileOpPaths.asStateFlow()

    /** 当前可见文件树；由 [browseCommands] 串行驱动的增量构建更新，不再随展开/折叠整树重读。 */
    private val _browseState = MutableStateFlow<FileBrowseState>(FileBrowseState.Loading)

    /** UI 是否有人在看文件树（[browseState] 的订阅生命周期）；为假时停掉全部目录监听。 */
    @Volatile
    private var browseSubscribed = false

    /**
     * 扁平化的可见文件树。只在侧边栏有订阅时工作：退到后台 5 秒后停掉 inotify 与兜底轮询，
     * 回到前台整树重读一次（后台期间目录可能已被改过）。
     */
    val browseState: StateFlow<FileBrowseState> = _browseState
        .onStart {
            browseSubscribed = true
            sendBrowse(BrowseReload(full = true))
        }
        .onCompletion {
            browseSubscribed = false
            sendBrowse(BrowseReload())
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), FileBrowseState.Loading)

    /**
     * 文件树目录列表的缓存（容器路径 → 已去重排序的条目）。文件树只在这里读盘/走网络：
     * 展开一个目录只重读它自己，折叠只按缓存重算可见节点，写操作只重读受影响的父目录。
     *
     * 缓存与监听状态只在 [browseCommandLoop] 所在协程里读写；对外方法只投递命令，不直接碰缓存。
     */
    private val browseListings = HashMap<String, List<FileEntry>>()

    /** 最近一次读取失败的目录 → 原因；成功后移除。行内标红用它，工作区根读不到且没有旧列表时整 tab 报错。 */
    private val browseDirErrors = HashMap<String, String?>()

    /** 已失效、下次访问要重读的目录；[browseDirtyAll] 为真时整树重读（手动刷新、切工作区）。 */
    private val browseDirtyDirs = mutableSetOf<String>()
    private var browseDirtyAll = false

    /** 工作区根 .gitignore 的模式缓存：随工作区根目录一起重读，展开子目录时无需再读。 */
    private var browseIgnorePatterns: List<String> = emptyList()

    /** 已展开目录 → 变更监听协程；展开集变化时按需增删，不整体重挂。 */
    private val browseWatchJobs = HashMap<String, Job>()

    /**
     * 文件树作用域：工作区 ref / 路径 / 容器 profile / 执行后端及其环境能力。任一变化，目录内容就是另一批文件，
     * 缓存要丢弃重读（展开集按工作区 ref 各自持久化）。
     */
    private data class BrowseScope(
        val ref: WorkspaceRef?,
        val workspace: String,
        val workspaceModel: Workspace?,
        val backend: ExecutionBackend,
        val profileId: String,
        val environmentCacheKey: String,
        val isRemote: Boolean,
        val fileWatch: Boolean
    ) {
        val backendId: String get() = backend.id
    }

    @Volatile
    private var browseScope: BrowseScope? = null

    /** 容器根行的显示信息（名称、系统图标）；与 [browseScopeFlow] 同步更新，供命令协程组装节点。 */
    @Volatile
    private var browseContainerRoot = FileTreeRoot.Container(label = "", osId = null, remote = false)

    /** 文件树命令：重读 [paths] 或整树（[full]）后重算可见节点；两者皆空时只按缓存重排（折叠）。
     *  命令携带发起时的 [scope]，切区后旧命令直接丢弃，避免把 A 的目录读取结果画到 B。 */
    private data class BrowseReload(
        val paths: Set<String> = emptySet(),
        val full: Boolean = false,
        val scope: BrowseScope? = null
    )

    private val browseCommands = Channel<BrowseReload>(Channel.UNLIMITED)

    private fun sendBrowse(reload: BrowseReload) {
        browseCommands.trySend(reload.copy(scope = browseScope))
    }

    /** 工作区 / 容器 profile / 执行后端，附带容器根节点的显示信息。 */
    private val browseScopeFlow: Flow<Pair<BrowseScope, FileTreeRoot.Container>> = combine(
        currentWorkspaceModel,
        containerSettingsRepository.activeProfileFlow,
        executionModeHolder.activeBackend,
        containerOsDetector.osMap
    ) { workspaceModel, profile, backend, osMap ->
        val isBuiltinBackend = backend.id == ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID ||
            backend.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        val effectiveProfileId = if (isBuiltinBackend) profile.id else backend.id
        BrowseScope(
            ref = workspaceModel?.ref,
            workspace = workspaceModel?.path.orEmpty(),
            workspaceModel = workspaceModel,
            backend = backend,
            profileId = effectiveProfileId,
            environmentCacheKey = backend.environmentCacheKey(),
            isRemote = backend.capabilities.isRemoteEnvironment,
            fileWatch = backend.capabilities.fileWatch
        ) to FileTreeRoot.Container(
            label = if (isBuiltinBackend) profile.name else backend.displayName,
            osId = if (isBuiltinBackend) osMap[profile.id] else null,
            remote = backend.capabilities.isRemoteEnvironment
        )
    }

    /**
     * 串行执行文件树命令。一轮里排队的命令先合并：同一目录的连续事件只重读一次，整树刷新吞掉其余命令。
     * 读目录本地是阻塞 IO、远程是网络调用，整个循环跑 IO 调度器。
     */
    private suspend fun browseCommandLoop() {
        while (true) {
            val first = browseCommands.receive()
            if (first.scope == null || first.scope != browseScope) continue
            var full = first.full
            val paths = first.paths.toMutableSet()
            while (true) {
                val next = browseCommands.tryReceive().getOrNull() ?: break
                if (next.scope != first.scope) continue
                full = full || next.full
                paths += next.paths
            }
            // 作用域/工作区还没就绪：等 browseScopeFlow 自己的整树命令
            val scope = browseScope ?: continue
            if (scope.workspace.isBlank()) continue
            // 无人订阅（退到后台）：停掉目录监听，下次可见时由 onStart 的整树命令重读
            if (!browseSubscribed) {
                syncBrowseWatches()
                continue
            }
            withContext(BackendExecutionContext.bind(scope.backend, scope.workspaceModel)) {
                if (full) {
                    browseListings.clear()
                    browseDirErrors.clear()
                    browseDirtyDirs.clear()
                    browseDirtyAll = true
                    browseIgnorePatterns = emptyList()
                } else {
                    browseDirtyDirs += paths
                }
                publishBrowseNodes()
            }
            val expanding = _expandingPath.value
            if (expanding != null && (full || expanding in paths)) _expandingPath.value = null
        }
    }

    /** 重算一次可见节点并发布；顺带清掉已消失目录的展开状态与监听。 */
    private fun publishBrowseNodes() {
        val scope = browseScope
        var nodes = buildBrowseNodes() ?: return
        if (pruneBrowseExpansion()) nodes = buildBrowseNodes() ?: return
        // 组装期间作用域变了（切工作区/profile）：这批节点对应的是旧范围的目录，丢弃等整树重读
        if (scope != browseScope) return
        _browseState.value = FileBrowseState.Success(nodes)
        pruneBrowseCache()
        syncBrowseWatches()
    }

    /**
     * 按展开集把缓存里的目录条目拼成扁平节点列表，只在缓存缺失或已失效时读目录。
     * 返回 null 表示工作区根没有可用列表（已切到 [FileBrowseState.Error]）。
     */
    private fun buildBrowseNodes(): List<FileTreeNode>? {
        val expanded = _expandedPaths.value
        val workspaceRoot = WorkspacePathMapper.CONTAINER_ROOT
        val rootExpanded = workspaceRoot in expanded
        // 折叠着的工作区根不读目录：只有一行没有内容要显示，展开时才读
        val workspaceEntries = if (rootExpanded) ensureDir(workspaceRoot) else browseListings[workspaceRoot]
        if (rootExpanded && workspaceEntries == null) {
            _browseState.value = FileBrowseState.Error(browseDirErrors[workspaceRoot])
            return null
        }
        val nodes = mutableListOf<FileTreeNode>()
        nodes += rootNode(FileTreeRoot.Workspace, workspaceRoot, expanded, hasError = workspaceRoot in browseDirErrors)
        if (rootExpanded && workspaceEntries != null) {
            appendBrowseChildren(workspaceRoot, workspaceEntries, depth = 1, expanded = expanded, ignorePatterns = browseIgnorePatterns, relParts = emptyList(), out = nodes)
        }
        // 当前容器根：读不到（容器未安装、远程未连接）时只把该行标红，不影响工作区那棵。
        val containerExpanded = CONTAINER_FS_ROOT in expanded
        val containerEntries = if (containerExpanded) ensureDir(CONTAINER_FS_ROOT) else browseListings[CONTAINER_FS_ROOT]
        nodes += rootNode(browseContainerRoot, CONTAINER_FS_ROOT, expanded, hasError = CONTAINER_FS_ROOT in browseDirErrors)
        if (containerExpanded && containerEntries != null) {
            appendBrowseChildren(CONTAINER_FS_ROOT, containerEntries, depth = 1, expanded = expanded, ignorePatterns = emptyList(), relParts = emptyList(), out = nodes)
        }
        // 用户添加的本机文件夹：读不到（目录被删除/未授权）时只把该行标红，不影响其它根。
        for (folder in _localFolders.value) {
            val path = WorkspacePathMapper.toLocalFolderContainerPath(folder.hostPath)
            val open = path in expanded
            val entries = if (open) ensureDir(path) else browseListings[path]
            nodes += rootNode(
                FileTreeRoot.LocalFolder(folder.hostPath), path, expanded,
                hasError = path in browseDirErrors
            )
            if (open && entries != null) {
                appendBrowseChildren(path, entries, depth = 1, expanded = expanded, ignorePatterns = emptyList(), relParts = emptyList(), out = nodes)
            }
        }
        browseDirtyAll = false
        browseDirtyDirs.clear()
        return nodes
    }

    /**
     * 取 [path] 的目录列表：命中缓存且未失效就直接用，否则读一次。
     * 读失败时保留旧列表（若有）并登记原因，返回旧列表；没有旧列表时返回 null。
     */
    private fun ensureDir(path: String): List<FileEntry>? {
        val cached = browseListings[path]
        val dirty = browseDirtyAll || path in browseDirtyDirs
        if (cached != null && !dirty) return cached
        browseDirtyDirs -= path
        runCatching { fileAccess.listFiles(path) }
            .onSuccess { entries ->
                // 按名字去重：文件系统的 readdir 在 FUSE 存储（外部工作区/模拟存储）上可能重复返回同一条目，
                // AOSP 的 ReaddirHelper 亦做同样处理。同名条目会产生重复的节点 path，撞坏 LazyColumn 的 key。
                browseListings[path] = entries.distinctBy { it.name }.sortedWith(BROWSE_ORDER)
                browseDirErrors -= path
                if (path == WorkspacePathMapper.CONTAINER_ROOT) {
                    browseIgnorePatterns = loadRootGitignore(path)
                }
            }
            .onFailure { e ->
                FileLogger.w(TAG, "列目录失败: $path", e)
                browseDirErrors[path] = e.message
            }
        return browseListings[path]
    }

    /** 文件树的一个根节点行；[FileTreeNode.entry] 的 name 同时用作显示名（见 [FileTreeRoot.label]）。 */
    private fun rootNode(root: FileTreeRoot, path: String, expanded: Set<String>, hasError: Boolean = false) = FileTreeNode(
        entry = FileEntry(name = root.label, isDirectory = true, size = 0, lastModified = 0),
        path = path,
        depth = 0,
        root = root,
        isExpanded = path in expanded,
        hasError = hasError
    )

    /** 读工作区根 .gitignore（本地/远程均可）；去空行/注释/否定行，读不到则空。仅根 .gitignore，不处理嵌套。 */
    private fun loadRootGitignore(root: String): List<String> = runCatching {
        val path = "$root/.gitignore"
        if (!fileAccess.exists(path)) return emptyList()
        fileAccess.readFile(path).lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
            .map { it.removeSuffix("/") }
            .toList()
    }.getOrDefault(emptyList())

    /** 按展开集递归展开缓存里的目录条目；不在这里读盘，缺失/失效的目录交给 [ensureDir]。 */
    private fun appendBrowseChildren(
        parent: String,
        entries: List<FileEntry>,
        depth: Int,
        expanded: Set<String>,
        ignorePatterns: List<String>,
        relParts: List<String>,
        out: MutableList<FileTreeNode>
    ) {
        for (entry in entries) {
            val path = childPathPrefix(parent) + entry.name
            val parts = relParts + entry.name
            val ignored = ignorePatterns.isNotEmpty() &&
                GitIgnoreMatcher.isIgnored(ignorePatterns, parts)
            val open = entry.isDirectory && path in expanded
            if (!open) {
                out += FileTreeNode(entry, path, depth, isExpanded = false, ignored = ignored)
                continue
            }
            val children = ensureDir(path)
            out += FileTreeNode(entry, path, depth, isExpanded = true, hasError = path in browseDirErrors, ignored = ignored)
            if (children != null) appendBrowseChildren(path, children, depth + 1, expanded, ignorePatterns, parts, out)
        }
    }

    /** [path] 的父目录容器路径；各根节点返回 null。 */
    private fun parentDirOf(path: String): String? = when {
        isBrowseRoot(path) -> null
        else -> {
            val index = path.lastIndexOf('/')
            if (index <= 0) CONTAINER_FS_ROOT else path.substring(0, index)
        }
    }

    /** [path] 是否是文件树的根节点（工作区 / 容器 / 本机文件夹）。 */
    private fun isBrowseRoot(path: String): Boolean =
        path == WorkspacePathMapper.CONTAINER_ROOT || path == CONTAINER_FS_ROOT ||
            _localFolders.value.any { WorkspacePathMapper.toLocalFolderContainerPath(it.hostPath) == path }

    /**
     * 清掉已不在树上的展开路径（目录被删除/改名），否则会一直给不存在的目录挂监听协程。
     * 只有「父目录列表读到且不报错、父目录里确实没有它」才判定已消失；读不到时保守保留。
     */
    private fun pruneBrowseExpansion(): Boolean {
        val expanded = _expandedPaths.value
        val gone = mutableSetOf<String>()
        // 容器根读出空列表通常意味着容器未安装/rootfs 刚建，不能据此判定其子目录都已消失
        val containerRootEmpty = browseListings[CONTAINER_FS_ROOT].isNullOrEmpty()
        // 按层级由浅到深：父目录已消失时子目录一并算消失，不必再依赖父目录列表
        for (path in expanded.sortedBy { p -> p.count { it == '/' } }) {
            if (isBrowseRoot(path)) continue
            val parent = parentDirOf(path) ?: continue
            if (parent in gone) {
                gone += path
                continue
            }
            if (parent == CONTAINER_FS_ROOT && containerRootEmpty) continue
            val listing = browseListings[parent] ?: continue
            if (parent in browseDirErrors) continue
            if (listing.none { it.isDirectory && childPathPrefix(parent) + it.name == path }) gone += path
        }
        if (gone.isEmpty()) return false
        val remaining = expanded - gone
        _expandedPaths.value = remaining
        saveExpansion(browseScope, remaining)
        return true
    }

    /** 缓存只保留当前展开集与全部根，其余（已折叠/已删除目录）丢弃，避免长期占用内存。 */
    private fun pruneBrowseCache() {
        val keep = _expandedPaths.value + WorkspacePathMapper.CONTAINER_ROOT + CONTAINER_FS_ROOT +
            _localFolders.value.map { WorkspacePathMapper.toLocalFolderContainerPath(it.hostPath) }
        browseListings.keys.retainAll(keep)
        browseDirErrors.keys.retainAll(keep)
    }

    /** 按展开集增删目录监听：只新开/关闭变化的那几个，不重挂全部（否则每次点开都重建所有 inotify）。 */
    private fun syncBrowseWatches() {
        val scope = browseScope ?: return
        // 无人订阅或当前后端不支持本地文件监控：不挂任何监听
        val wanted = if (!browseSubscribed || !scope.fileWatch) {
            emptySet()
        } else {
            _expandedPaths.value + WorkspacePathMapper.CONTAINER_ROOT
        }
        for ((path, job) in browseWatchJobs.toList()) {
            if (path !in wanted || !job.isActive) {
                job.cancel()
                browseWatchJobs.remove(path)
            }
        }
        for (path in wanted) {
            if (path in browseWatchJobs) continue
            browseWatchJobs[path] = this.scope.launch(Dispatchers.IO) {
                withContext(BackendExecutionContext.bind(scope.backend, scope.workspaceModel)) {
                    fileChangeHub.watchWorkspace(path).asDirtySignal()
                        .debounce(BROWSE_DEBOUNCE_MS)
                        .collect { browseCommands.trySend(BrowseReload(paths = setOf(path), scope = scope)) }
                }
            }
        }
    }

    /** 手动刷新：丢弃全部目录缓存后整树重读；远程模式没有 inotify，这是唯一的新鲜度来源。 */
    fun refreshBrowse() {
        sendBrowse(BrowseReload(full = true))
    }

    /** 文件树「+」选择本机文件夹：登记为根并整树重读；重复添加同一目录视为成功。 */
    fun addLocalFolder(uri: Uri, onResult: (Boolean) -> Unit) = scope.launch {
        val added = withContext(Dispatchers.IO) {
            if (!localFoldersReadable) return@withContext false
            val hostPath = UriPathResolver.toFilePath(context, uri) ?: return@withContext false
            val normalized = WorkspacePathMapper.normalizeLocalFolderHostPath(hostPath)
            if (_localFolders.value.any { it.hostPath == normalized }) return@withContext true
            val dir = File(normalized)
            if (!dir.isDirectory || !dir.canRead()) return@withContext false
            val entry = LocalFolderPref(normalized, uri.toString())
            WorkspacePathMapper.registerLocalFolder(normalized)
            saveLocalFolders(_localFolders.value + entry)
            _localFolders.value = _localFolders.value + entry
            true
        }
        if (added) sendBrowse(BrowseReload(full = true))
        onResult(added)
    }

    /** 从文件树移除本机文件夹根：只解除关联，不删除目录内容。 */
    fun removeLocalFolder(hostPath: String) = scope.launch {
        val normalized = WorkspacePathMapper.normalizeLocalFolderHostPath(hostPath)
        val removed = _localFolders.value.firstOrNull { it.hostPath == normalized } ?: return@launch
        val updated = _localFolders.value - removed
        WorkspacePathMapper.unregisterLocalFolder(normalized)
        saveLocalFolders(updated)
        _localFolders.value = updated
        val rootPath = WorkspacePathMapper.toLocalFolderContainerPath(normalized)
        val expanded = _expandedPaths.value
            .filterNot { it == rootPath || it.startsWith("$rootPath/") }
            .toSet()
        _expandedPaths.value = expanded
        saveExpansion(browseScope, expanded)
        sendBrowse(BrowseReload(full = true))
    }

    /** 让指定目录失效并在下一轮重读（写操作后只刷新受影响的父目录）。 */
    private fun refreshBrowseDirs(paths: Set<String>) {
        if (paths.isEmpty()) return
        sendBrowse(BrowseReload(paths = paths))
    }

    /**
     * 展开/折叠目录；折叠时连同其所有后代一并移出展开集，避免残留监听与再展开时意外深开。改变后按工作区持久化。
     * 展开只重读该目录本身（其它已展开目录走缓存），折叠只按缓存重排可见节点、不读盘。
     * 展开需等列目录返回，期间标记 [expandingPath] 让 UI 显示等待动画，并忽略对同一目录的重复点击（否则会把它折回去）。
     */
    fun toggleExpand(path: String) {
        if (path == _expandingPath.value) return
        val current = _expandedPaths.value
        val updated: Set<String>
        if (path in current) {
            updated = current.filterNot { it == path || it.startsWith(childPathPrefix(path)) }.toSet()
        } else {
            _expandingPath.value = path
            updated = current + path
        }
        // 先落展开集再投命令：命令协程按展开集决定要读哪些目录
        _expandedPaths.value = updated
        saveExpansion(browseScope, updated)
        sendBrowse(BrowseReload(paths = setOf(path)))
    }

    /** 重命名/移动目录后把展开状态跟到新路径上，避免已展开的子树莫名收起、旧路径继续挂着监听。 */
    private fun remapExpandedPath(oldPath: String, newPath: String) {
        val current = _expandedPaths.value
        if (current.none { it == oldPath || it.startsWith(childPathPrefix(oldPath)) }) return
        val updated = current.map {
            when {
                it == oldPath -> newPath
                it.startsWith(childPathPrefix(oldPath)) -> newPath + it.removePrefix(oldPath)
                else -> it
            }
        }.toSet()
        _expandedPaths.value = updated
        saveExpansion(browseScope, updated)
    }

    /**
     * 文件浏览的写操作共用包装：跑 IO 调度器，成功后只重读受影响的父目录（远程模式无 inotify）。
     * 操作在发起时捕获工作区作用域并在该作用域执行；若期间已切到其他工作区，涉及工作区路径的写操作直接拒绝，
     * 避免把 A 的待确认操作落到 B。容器/设备根保持原有全局行为。
     * [busyPaths] 为本次操作涉及的条目路径，操作期间加入 [fileOpPaths] 让 UI 显示等待动画。
     * [workspacePaths] 为操作要读写但不显示动画的路径（如粘贴的源）；它与 [busyPaths] 一起决定是否把工作区绑进
     * 执行上下文——绑定缺了工作区时 `currentPath()` 会回退到默认目录，`~/workspace/…` 就会解析到错误位置。
     * [block] 返回 false 表示名称非法或同名已存在，抛异常表示 IO 失败，两者均回报失败。
     */
    private fun mutateBrowse(
        busyPaths: Set<String> = emptySet(),
        expectedScope: BrowseScope? = browseScope,
        workspacePaths: Set<String> = emptySet(),
        onResult: (Boolean) -> Unit,
        block: () -> Boolean
    ) = scope.launch {
        if (busyPaths.isNotEmpty()) _fileOpPaths.value = _fileOpPaths.value + busyPaths
        try {
            val scopeAtStart = expectedScope
            val success = withContext(Dispatchers.IO) io@{
                val scope = scopeAtStart ?: return@io false
                val touchesWorkspace = (busyPaths + workspacePaths).any(::isWorkspaceBrowsePath)
                if (touchesWorkspace && !sameBrowseScope(scope, browseScope)) return@io false
                withContext(
                    BackendExecutionContext.bind(
                        scope.backend,
                        if (touchesWorkspace) scope.workspaceModel else null
                    )
                ) {
                    runCatching(block)
                        .onFailure { FileLogger.w(TAG, "文件操作失败", it) }
                        .getOrDefault(false)
                }
            }
            if (success) refreshBrowseDirs(busyPaths.mapNotNull { parentDirOf(it) }.toSet())
            onResult(success)
        } finally {
            if (busyPaths.isNotEmpty()) _fileOpPaths.value = _fileOpPaths.value - busyPaths
        }
    }

    private fun isWorkspaceBrowsePath(path: String): Boolean =
        path == WorkspacePathMapper.CONTAINER_ROOT || path.startsWith("${WorkspacePathMapper.CONTAINER_ROOT}/")

    private fun sameBrowseScope(a: BrowseScope?, b: BrowseScope?): Boolean =
        a != null && b != null && a.ref == b.ref && a.workspace == b.workspace &&
            a.backend.id == b.backend.id && a.backend.instanceId == b.backend.instanceId

    /** [parent] 目录下的子路径；名称非法时返回 null。 */
    private fun browseChildPath(parent: String, name: String): String? =
        if (isValidFileEntryName(name)) childPathPrefix(parent) + name.trim() else null

    /** 容器路径下的子路径前缀：容器根 `/` 下为 `/`，其余为 `<path>/`。拼接子路径与折叠时连带删后代都用它，避免出现 `//name`。 */
    private fun childPathPrefix(path: String): String = if (path.endsWith("/")) path else "$path/"

    /** 在 [parent] 目录新建空文件。 */
    fun createBrowseFile(parent: String, name: String, onResult: (Boolean) -> Unit) {
        val target = browseChildPath(parent, name)
        mutateBrowse(busyPaths = target?.let { setOf(it) } ?: emptySet(), onResult = onResult) {
            if (target == null || fileAccess.exists(target)) {
                false
            } else {
                fileAccess.writeFile(target, "", overwrite = false)
                true
            }
        }
    }

    /** 在 [parent] 目录新建文件夹。 */
    fun createBrowseFolder(parent: String, name: String, onResult: (Boolean) -> Unit) {
        val target = browseChildPath(parent, name)
        mutateBrowse(busyPaths = target?.let { setOf(it) } ?: emptySet(), onResult = onResult) {
            if (target == null || fileAccess.exists(target)) {
                false
            } else {
                fileAccess.mkdirs(target)
                fileAccess.isDirectory(target)
            }
        }
    }

    /** 重命名条目（仅同目录内改名，不跨目录移动）。 */
    fun renameBrowseEntry(path: String, newName: String, onResult: (Boolean) -> Unit) {
        val scope = browseScope
        mutateBrowse(busyPaths = setOf(path), expectedScope = scope, onResult = onResult) {
            val parent = path.substringBeforeLast('/', "")
            if (parent.isEmpty() || !isValidFileEntryName(newName)) {
                false
            } else {
                val target = "$parent/${newName.trim()}"
                fileAccess.rename(path, target)
                if (sameBrowseScope(scope, browseScope)) remapExpandedPath(path, target)
                true
            }
        }
    }

    /** 删除条目；目录连同内容递归删除。 */
    fun deleteBrowseEntry(path: String, onResult: (Boolean) -> Unit) =
        mutateBrowse(busyPaths = setOf(path), onResult = onResult) {
            fileAccess.deleteRecursively(path)
            true
        }

    // region 文件复制 / 剪切 / 粘贴

    /** 文件浏览剪切板：复制或剪切后暂存源条目，供粘贴到其它目录。 */
    private val _browseClipboard = MutableStateFlow<BrowseClipboard?>(null)
    val browseClipboard: StateFlow<BrowseClipboard?> = _browseClipboard.asStateFlow()

    /** 复制条目进剪切板（剪切板只能存一项，直接覆盖旧的）。 */
    fun copyBrowseEntry(path: String, name: String) {
        val scope = browseScope
        _browseClipboard.value = BrowseClipboard(
            sourcePath = path,
            sourceName = name,
            isCut = false,
            workspaceRef = scope?.ref,
            workspacePath = scope?.workspace.orEmpty()
        )
    }

    /** 剪切条目进剪切板（粘贴成功后删除源，且只允许粘贴一次）。 */
    fun cutBrowseEntry(path: String, name: String) {
        val scope = browseScope
        _browseClipboard.value = BrowseClipboard(
            sourcePath = path,
            sourceName = name,
            isCut = true,
            workspaceRef = scope?.ref,
            workspacePath = scope?.workspace.orEmpty()
        )
    }

    /** 清空剪切板。 */
    fun clearBrowseClipboard() {
        _browseClipboard.value = null
    }

    /** 粘贴冲突（目标已存在同名项）待用户确认覆盖。持有源路径与目标目录，确认后调 [pasteBrowseEntryOverwrite]。 */
    private val _pasteConflict = MutableStateFlow<Pair<String, String>?>(null)
    val pasteConflict: StateFlow<Pair<String, String>?> = _pasteConflict.asStateFlow()

    /** 把剪切板内容粘贴到 [targetDir]。目标已存在同名项时，发 [pasteConflict] 让 UI 弹窗询问是否覆盖，
     *  不执行粘贴；否则直接粘贴。粘贴成功即清空剪切板（无论复制/剪切，一次粘贴后失效），失败保留供重试。 */
    fun pasteBrowseEntry(targetDir: String, onResult: (Boolean) -> Unit) = scope.launch {
        val clip = _browseClipboard.value ?: return@launch onResult(false)
        if (!clipMatchesCurrentWorkspace(clip)) {
            _browseClipboard.value = null
            return@launch onResult(false)
        }
        if (clip.sourcePath == targetDir) return@launch onResult(false)
        val name = clip.sourceName
        if (!isValidFileEntryName(name)) return@launch onResult(false)
        val target = "$targetDir/$name"
        if (target == clip.sourcePath || target.startsWith("${clip.sourcePath.trimEnd('/')}/")) {
            return@launch onResult(false)
        }
        if (withContext(Dispatchers.IO) { fileAccess.exists(target) }) {
            _pasteConflict.value = clip.sourcePath to target
            return@launch
        }
        if (!clipMatchesCurrentWorkspace(clip)) {
            _browseClipboard.value = null
            return@launch onResult(false)
        }
        performPaste(clip, target, overwrite = false, onResult)
    }

    /** 用户确认覆盖后强制粘贴（目标已存在同名项也会覆盖）；若当前待确认的是上传，则执行上传。 */
    fun pasteBrowseEntryOverwrite() {
        pendingUploadAction?.let { upload ->
            pendingUploadAction = null
            _pasteConflict.value = null
            upload(true)
            return
        }
        val conflict = _pasteConflict.value ?: return
        val clip = _browseClipboard.value ?: return
        if (!clipMatchesCurrentWorkspace(clip)) {
            _pasteConflict.value = null
            _browseClipboard.value = null
            return
        }
        _pasteConflict.value = null
        performPaste(clip, conflict.second, overwrite = true) {}
    }

    private fun clipMatchesCurrentWorkspace(clip: BrowseClipboard): Boolean {
        if (!isWorkspaceBrowsePath(clip.sourcePath)) return true
        val currentRef = browseScope?.ref
        return currentRef != null && clip.workspaceRef == currentRef
    }

    /** 清空粘贴/上传的覆盖待确认状态（用户点了「取消」时）。 */
    fun clearPasteConflict() {
        pendingUploadAction = null
        _pasteConflict.value = null
    }

    private fun performPaste(clip: BrowseClipboard, target: String, overwrite: Boolean, onResult: (Boolean) -> Unit) {
        val busyPaths = if (clip.isCut) setOf(clip.sourcePath, target) else setOf(target)
        val scope = browseScope
        mutateBrowse(
            busyPaths = busyPaths,
            expectedScope = scope,
            workspacePaths = setOf(clip.sourcePath),
            onResult = { success ->
                // 无论复制还是剪切，粘贴成功即清空剪切板，避免重复粘贴；失败保留，允许重试。
                if (success) _browseClipboard.value = null
                onResult(success)
            }
        ) {
            val sourceAccess = fileAccess.backendFor(clip.sourcePath)
            val targetAccess = fileAccess.backendFor(target)
            if (sourceAccess === targetAccess) {
                if (clip.isCut) {
                    sourceAccess.move(clip.sourcePath, target, overwrite)
                    if (sameBrowseScope(scope, browseScope)) remapExpandedPath(clip.sourcePath, target)
                } else {
                    sourceAccess.copy(clip.sourcePath, target, overwrite)
                }
            } else {
                // 本机文件夹 ↔ 容器/远程：两端不是同一个文件系统，逐项读写中转。
                copyAcrossBackends(sourceAccess, clip.sourcePath, targetAccess, target, overwrite)
                if (clip.isCut) {
                    sourceAccess.deleteRecursively(clip.sourcePath)
                    if (sameBrowseScope(scope, browseScope)) remapExpandedPath(clip.sourcePath, target)
                }
            }
            true
        }
    }

    /**
     * 跨后端复制（本机文件夹 ↔ 容器/远程）：目录递归，文件经本地临时文件中转——
     * [FileAccessProvider.copyToLocal] 在本地返回宿主文件、在远程下载到缓存，两端都不用整份进内存。
     */
    private fun copyAcrossBackends(
        source: FileAccessProvider,
        sourcePath: String,
        target: FileAccessProvider,
        targetPath: String,
        overwrite: Boolean
    ) {
        if (source.isDirectory(sourcePath)) {
            if (target.exists(targetPath)) {
                if (!overwrite) throw FileAlreadyExistsException(File(targetPath))
                target.deleteRecursively(targetPath)
            }
            target.mkdirs(targetPath)
            for (entry in source.listFiles(sourcePath)) {
                copyAcrossBackends(
                    source, childPathPrefix(sourcePath) + entry.name,
                    target, childPathPrefix(targetPath) + entry.name,
                    overwrite
                )
            }
        } else {
            val local = source.copyToLocal(sourcePath)
            local.inputStream().use { target.writeStream(targetPath, it, overwrite) }
        }
    }

    // endregion

    // region 上传（系统选择器 → 当前目录）

    /** 待上传的单个文件：URI 已解析出显示名。 */
    private data class UploadFile(val uri: Uri, val name: String)

    /** 覆盖确认后要执行的上传动作；与粘贴冲突共用同一个确认弹窗。只在主线程读写。 */
    private var pendingUploadAction: ((Boolean) -> Unit)? = null

    /** 上传本机文件（系统文件选择器多选）到 [targetDir]；同名项已存在时先弹覆盖确认。 */
    fun uploadBrowseFiles(targetDir: String, uris: List<Uri>, onResult: (Boolean) -> Unit) = scope.launch {
        if (uris.isEmpty()) return@launch onResult(false)
        val files = withContext(Dispatchers.IO) {
            uris.mapNotNull { uri ->
                displayNameOf(uri)?.takeIf { isValidFileEntryName(it) }?.let { UploadFile(uri, it) }
            }
        }
        if (files.isEmpty()) return@launch onResult(false)
        val conflict = withContext(Dispatchers.IO) {
            files.firstOrNull { fileAccess.exists(childPathPrefix(targetDir) + it.name) }
        }
        val upload: (Boolean) -> Unit = { overwrite ->
            performUpload(targetDir, files, folder = null, overwrite = overwrite, onResult = onResult)
        }
        if (conflict != null) {
            pendingUploadAction = upload
            _pasteConflict.value = conflict.name to childPathPrefix(targetDir) + conflict.name
        } else {
            upload(false)
        }
    }

    /** 上传本机文件夹（系统目录选择器）到 [targetDir]；同名目录已存在时先弹覆盖确认。 */
    fun uploadBrowseFolder(targetDir: String, treeUri: Uri, onResult: (Boolean) -> Unit) = scope.launch {
        val folder = withContext(Dispatchers.IO) {
            UriPathResolver.toFilePath(context, treeUri)
                ?.let { File(it) }
                ?.takeIf { it.isDirectory && it.canRead() }
        }
        if (folder == null || folder.name.isBlank()) return@launch onResult(false)
        val target = childPathPrefix(targetDir) + folder.name
        val exists = withContext(Dispatchers.IO) { fileAccess.exists(target) }
        val upload: (Boolean) -> Unit = { overwrite ->
            performUpload(targetDir, emptyList(), folder, overwrite, onResult)
        }
        if (exists) {
            pendingUploadAction = upload
            _pasteConflict.value = folder.name to target
        } else {
            upload(false)
        }
    }

    private fun performUpload(
        targetDir: String,
        files: List<UploadFile>,
        folder: File?,
        overwrite: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        val busyPaths = files.map { childPathPrefix(targetDir) + it.name }.toSet() +
            listOfNotNull(folder?.let { childPathPrefix(targetDir) + it.name })
        mutateBrowse(busyPaths = busyPaths, onResult = onResult) {
            for (file in files) {
                val target = childPathPrefix(targetDir) + file.name
                val input = context.contentResolver.openInputStream(file.uri) ?: return@mutateBrowse false
                input.use { fileAccess.writeStream(target, it, overwrite) }
            }
            if (folder != null) uploadHostDirectory(folder, childPathPrefix(targetDir) + folder.name, overwrite)
            true
        }
    }

    /** 递归把宿主目录写到 [targetDir]；目标在远程模式下经 SFTP 上传。 */
    private fun uploadHostDirectory(source: File, targetDir: String, overwrite: Boolean) {
        fileAccess.mkdirs(targetDir)
        source.listFiles().orEmpty().forEach { child ->
            val target = childPathPrefix(targetDir) + child.name
            if (child.isDirectory) {
                uploadHostDirectory(child, target, overwrite)
            } else {
                child.inputStream().use { fileAccess.writeStream(target, it, overwrite) }
            }
        }
    }

    /** 系统选择器 URI 的显示名；取不到时回退到路径末段。 */
    private fun displayNameOf(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) return cursor.getString(0)
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    // endregion

    private companion object {
        const val TAG = "FileBrowseController"

        /** 文件浏览排序：目录在前，同类按名称不区分大小写。 */
        val BROWSE_ORDER: Comparator<FileEntry> =
            compareByDescending<FileEntry> { it.isDirectory }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }

        /** 写文件会连珠触发多个 inotify 事件，合并后再重读目录。 */
        const val BROWSE_DEBOUNCE_MS = 300L

        /** 当前容器在容器内的根路径，对应宿主上的 rootfs 目录（随当前 profile 变化）。 */
        const val CONTAINER_FS_ROOT = "/"

        /** 文件树本机文件夹根的持久化 key 与编解码器。 */
        const val LOCAL_FOLDERS_KEY = "folders"
        val localFolderJson = Json { ignoreUnknownKeys = true }
    }

    /** 键不存在视为空列表；解析失败返回 null，调用方不得据此写回。 */
    private fun readLocalFolders(): List<LocalFolderPref>? {
        val raw = localFolderPrefs.getString(LOCAL_FOLDERS_KEY, null) ?: return emptyList()
        return runCatching { localFolderJson.decodeFromString<List<LocalFolderPref>>(raw) }
            .getOrElse {
                FileLogger.w(TAG, "本机文件夹记录解析失败", it)
                null
            }
    }

    private fun saveLocalFolders(folders: List<LocalFolderPref>) {
        localFolderPrefs.edit()
            .putString(LOCAL_FOLDERS_KEY, localFolderJson.encodeToString(folders))
            .apply()
    }

    init {
        // 恢复文件树添加的本机文件夹映射（宿主路径 → 显示路径的反向还原用）
        _localFolders.value.forEach { WorkspacePathMapper.registerLocalFolder(it.hostPath) }

        // 文件树：命令串行执行（读目录 + 拼节点）；作用域变化时整树重读，只变容器名/图标时仅重排行。
        scope.launch(Dispatchers.IO) { browseCommandLoop() }
        scope.launch(Dispatchers.IO) {
            browseScopeFlow.collect { (scope, root) ->
                val rootChanged = root != browseContainerRoot
                browseContainerRoot = root
                if (scope == browseScope) {
                    // 只有容器名/图标变了：重排行即可，不重读目录
                    if (rootChanged) sendBrowse(BrowseReload())
                    return@collect
                }
                browseScope = scope
                // 切到新工作区：取消旧作用域的目录监听，恢复该工作区上次持久化的展开状态（无记录则只展开根），旧缓存整体作废。
                // 未确认的剪贴板/覆盖确认属于旧作用域，清掉以防写进另一个工作区。
                browseWatchJobs.values.forEach { it.cancel() }
                browseWatchJobs.clear()
                _expandingPath.value = null
                _fileOpPaths.value = emptySet()
                _browseClipboard.value = null
                _pasteConflict.value = null
                pendingUploadAction = null
                _expandedPaths.value = loadExpansion(scope)
                _browseState.value = FileBrowseState.Loading
                sendBrowse(BrowseReload(full = true))
            }
        }
    }
}
