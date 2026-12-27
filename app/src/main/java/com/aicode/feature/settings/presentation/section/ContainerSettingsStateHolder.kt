package com.aicode.feature.settings.presentation.section

import android.content.Context
import android.net.Uri
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ConnectionState
import com.aicode.feature.execution.domain.ContainerImageCatalog
import com.aicode.feature.execution.domain.ContainerImageEntry
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ContainerOsDetector
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.execution.domain.RootfsSource
import com.aicode.feature.execution.domain.displayLabel
import com.aicode.feature.agent.presentation.run.ExecutionBackendSwitchCoordinator
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.settings.data.remote.ContainerImageDownloader
import com.aicode.feature.settings.data.remote.ContainerImageVersionProbe
import com.aicode.feature.execution.domain.ContainerSettings
import com.aicode.feature.execution.domain.DownloadedImageRecord
import com.aicode.feature.execution.domain.ExecutionMode
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.execution.domain.ExecutionModeStore
import com.aicode.feature.execution.domain.effectiveVersion
import com.aicode.feature.settings.presentation.ContainerImageDownloadUiState
import com.aicode.feature.settings.presentation.ContainerResetUiState
import com.aicode.feature.workspace.domain.model.RemoteConnection
import com.aicode.feature.workspace.domain.repository.RemoteRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ContainerSettingsStateHolder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val containerSettingsRepository: ContainerSettings,
    private val containerImageCatalog: ContainerImageCatalog,
    private val containerImageDownloader: ContainerImageDownloader,
    private val containerImageVersionProbe: ContainerImageVersionProbe,
    private val containerInstaller: ContainerInstaller,
    private val containerOsDetector: ContainerOsDetector,
    private val executionModeRepository: ExecutionModeStore,
    private val executionModeHolder: ExecutionModeHolder,
    private val executionBackendRegistry: ExecutionBackendRegistry,
    private val executionBackendSwitchCoordinator: ExecutionBackendSwitchCoordinator,
    private val remoteSshConnection: RemoteSshConnection,
    private val remoteRepository: RemoteRepository,
    private val lspLocalRuntime: LspLocalRuntime,
    generalHolder: GeneralSettingsStateHolder
) : SectionStateHolder() {
    private val languageTag: StateFlow<String?> = generalHolder.languageTag

    private val _activeProfileId = MutableStateFlow(ContainerProfile.BUILTIN_ID)
    val activeProfileId: StateFlow<String> = _activeProfileId.asStateFlow()

    private val _defaultContainerId = MutableStateFlow(ContainerProfile.BUILTIN_ID)
    val defaultContainerId: StateFlow<String> = _defaultContainerId.asStateFlow()

    private val _customProfiles = MutableStateFlow<List<ContainerProfile>>(emptyList())
    val customProfiles: StateFlow<List<ContainerProfile>> = _customProfiles.asStateFlow()

    /** 全部 profile（内置 Alpine 也作为普通一项持久化在列表里，首次启动自动写入）。 */
    lateinit var profiles: StateFlow<List<ContainerProfile>>
        private set

    /** 各容器已识别的系统类型（profile id → os id），UI 据此显示对应系统图标。 */
    val containerOsMap: StateFlow<Map<String, String>> = containerOsDetector.osMap

    /** 公告内容（跟随界面语言），与 [containerAnnouncementOutdated] 配套供弹窗渲染。 */
    private val _containerAnnouncementText = MutableStateFlow("")
    val containerAnnouncementText: StateFlow<String> = _containerAnnouncementText.asStateFlow()

    /** 公告是否需要弹出：本地未存哈希或与当前内容哈希不一致（内容更新过）时为 true。 */
    private val _containerAnnouncementOutdated = MutableStateFlow(false)
    val containerAnnouncementOutdated: StateFlow<Boolean> = _containerAnnouncementOutdated.asStateFlow()

    private val _imageCatalog = MutableStateFlow<List<ContainerImageEntry>>(emptyList())
    val imageCatalog: StateFlow<List<ContainerImageEntry>> = _imageCatalog.asStateFlow()

    /** 全局下载源 id 列表（来自目录 JSON 的 sources 键，保持顺序），供右上角切换。 */
    private val _imageSourceOptions = MutableStateFlow<List<String>>(emptyList())
    val imageSourceOptions: StateFlow<List<String>> = _imageSourceOptions.asStateFlow()

    /** 当前选中的下载源（默认官方）。 */
    private val _selectedImageSource = MutableStateFlow("official")
    val selectedImageSource: StateFlow<String> = _selectedImageSource.asStateFlow()

    /** 已下载/已安装的镜像记录（entryId → 记录），跨重启保留。 */
    private val _downloadedImages = MutableStateFlow<Map<String, DownloadedImageRecord>>(emptyMap())
    val downloadedImages: StateFlow<Map<String, DownloadedImageRecord>> = _downloadedImages.asStateFlow()

    /** 已下载且文件仍在磁盘上的条目 id；文件被手动清掉的记录不参与删除与多选。 */
    lateinit var downloadedIdsWithFile: StateFlow<Set<String>>
        private set

    /** 当前选中源下无下载 URL 的镜像 id（如腾讯云不提供 Ubuntu），UI 据此禁用下载按钮。 */
    private val _sourceUnavailableIds = MutableStateFlow<Set<String>>(emptySet())
    val sourceUnavailableIds: StateFlow<Set<String>> = _sourceUnavailableIds.asStateFlow()

    /**
     * 运行时探测到的精确版本（entryId → 版本号，如 Debian 的 `12.15`）。
     * 只有配了 versionPath 且探测成功的条目会出现在表中；其余条目 UI 回退到内置版本号。
     */
    private val _imageVersions = MutableStateFlow<Map<String, String>>(emptyMap())
    val imageVersions: StateFlow<Map<String, String>> = _imageVersions.asStateFlow()

    private val _containerImageDownload = MutableStateFlow<ContainerImageDownloadUiState>(ContainerImageDownloadUiState.Idle)
    val containerImageDownload: StateFlow<ContainerImageDownloadUiState> = _containerImageDownload.asStateFlow()

    /** 保存 / 编辑容器时正在把所选镜像文件复制进私有目录；弹窗据此禁用确认按钮并显示进度文案。 */
    private val _imageImporting = MutableStateFlow(false)
    val imageImporting: StateFlow<Boolean> = _imageImporting.asStateFlow()

    /** 正在重置的容器（含已删条目数），为 null 说明不在重置。UI 据此弹进度框。 */
    private val _containerReset = MutableStateFlow<ContainerResetUiState?>(null)
    val containerReset: StateFlow<ContainerResetUiState?> = _containerReset.asStateFlow()

    /** 当前下载任务句柄，取消下载时 cancel 它（底层 OkHttp call 同步中断）。 */
    private var downloadJob: kotlinx.coroutines.Job? = null

    /** 当前执行模式（本地 PRoot / 远程 SSH），供 UI 判断是否显示远程连接指示器。 */
    val executionMode: StateFlow<ExecutionMode> = executionModeHolder.mode

    /** 当前激活的执行后端（内置 PRoot / 内置 SSH / 插件执行后端）。 */
    val activeBackend: StateFlow<ExecutionBackend> = executionBackendRegistry.activeBackend

    /** 当前激活的执行后端 ID。 */
    val activeBackendId: StateFlow<String> = executionBackendRegistry.activeBackendId

    /** 插件注册的非内置执行后端列表。 */
    lateinit var pluginExecutionBackends: StateFlow<List<ExecutionBackend>>
        private set

    /** 远程 SSH 连接状态，供 UI 显示指示器。 */
    val connectionState: StateFlow<ConnectionState> = remoteSshConnection.connectionState

    /** 顶栏连接失败时的「重连」：立即尝试一次，失败后保持 FAILED 供再次点击。 */
    fun reconnectSsh() {
        remoteSshConnection.clearHostKeyDismissal()
        viewModelScope.launch {
            try {
                remoteSshConnection.tryReconnectIfDisconnected()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w("SettingsViewModel", "手动重连 SSH 失败", e)
            }
        }
    }

    /** 工作区已配置的远程连接通道，供容器镜像 SSH 模式下拉复用。 */
    lateinit var remoteConnections: StateFlow<List<RemoteConnection>>
        private set

    override fun onAttached() {
        profiles = customProfiles
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, listOf(ContainerProfile.BUILTIN_ALPINE))
        pluginExecutionBackends = executionBackendRegistry.backends
            .map { backends ->
                backends.filter {
                    it.id != ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID &&
                        it.id != ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
                }
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
        remoteConnections = remoteRepository.getConnections()
            .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

        // 先同步拿本地目录（内存 → 磁盘缓存 → 内置 assets），保证首帧就有列表、断网也不为空
        containerImageCatalog.load()
        // 目录快照变化时同步刷新列表与源选项：启动预热从仓库拉到最新版本号后会在这里反映出来
        viewModelScope.launch {
            containerImageCatalog.catalog.collect { data ->
                _imageCatalog.value = data.images
                _imageSourceOptions.value = data.sources.keys.toList()
                // 仅在当前选中源已不存在时才回退（否则会把用户刚切的源重置掉）
                if (_selectedImageSource.value !in data.sources) {
                    _selectedImageSource.value = data.sources.keys.firstOrNull { it == "official" }
                        ?: data.sources.keys.firstOrNull() ?: "official"
                }
            }
        }
        // 已下载/已安装记录跨重启保留
        viewModelScope.launch {
            containerSettingsRepository.downloadedImagesFlow.collect { records ->
                _downloadedImages.value = records.associateBy { it.entryId }
            }
        }
        // 文件存在性要走磁盘，放到 IO 线程算；Composable 只读结果，不在主线程查文件。
        downloadedIdsWithFile = _downloadedImages
            .map { records ->
                records.values.filter { record ->
                    Uri.parse(record.fileUri).path?.let { java.io.File(it).exists() } == true
                }.map { it.entryId }.toSet()
            }
            .flowOn(Dispatchers.IO)
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())
        // 当前源下不可用的镜像集合（源切换后自动更新）
        viewModelScope.launch {
            combine(_imageCatalog, _selectedImageSource) { entries, sourceId ->
                entries.filter { containerImageCatalog.urlFor(it, sourceId, ContainerImageCatalog.CURRENT_ABI) == null }
                    .map { it.id }.toSet()
            }.collect { _sourceUnavailableIds.value = it }
        }
        // 精确版本探测：Debian 之类的条目内置值只有主版本，而 rootfs 内容随上游滚动，
        // 故按「当前源 + 当前架构」读版本文件补上补丁号。失败静默保留内置版本；
        // 切源后重探（版本文件 URL 随源变化），collectLatest 顺带取消上一轮未完成的探测。
        viewModelScope.launch {
            combine(_imageCatalog, _selectedImageSource) { entries, sourceId -> entries to sourceId }
                .collectLatest { (entries, sourceId) ->
                    _imageVersions.value = entries.mapNotNull { entry ->
                        val url = containerImageCatalog.versionUrlFor(
                            entry, sourceId, ContainerImageCatalog.CURRENT_ABI
                        ) ?: return@mapNotNull null
                        containerImageVersionProbe.probe(url)?.let { entry.id to it }
                    }.toMap()
                }
        }
        // 公告按「内容哈希比对」判断是否弹出：首次（无哈希）或内容更新（哈希不一致）即弹。
        viewModelScope.launch {
            combine(languageTag, containerSettingsRepository.announcementShownHashFlow) { tag, storedHash ->
                val text = loadContainerAnnouncement(context, tag)
                _containerAnnouncementText.value = text
                _containerAnnouncementOutdated.value = storedHash != sha256(text)
            }.collect {}
        }

        viewModelScope.launch {
            containerSettingsRepository.activeProfileIdFlow.collectLatest {
                _activeProfileId.value = it
            }
        }

        viewModelScope.launch {
            containerSettingsRepository.defaultContainerIdFlow.collectLatest {
                _defaultContainerId.value = it
            }
        }

        viewModelScope.launch {
            // 先做存量数据归一，再开始收集，避免升级后的第一帧闪出旧顺序：
            // 1) 首次启动写入内置 Alpine 默认项（置位标记后不再自动补回）；
            // 2) 把存量列表顺序归一为「新建在前」的显示序（此后顺序由用户拖拽决定，不再实时排序）。
            containerSettingsRepository.ensureBuiltinDefault()
            containerSettingsRepository.ensureProfileDisplayOrder()
            containerSettingsRepository.customProfilesFlow.collectLatest {
                // 存储顺序即显示顺序：新增插到最前、编辑不动位置、拖拽重排由 reorderCustomProfiles 落库
                _customProfiles.value = it
            }
        }
    }

    /**
     * 切换当前选中的容器 profile，并按其 [ContainerProfile.mode] 同步切全局执行模式。
     *
     * 本地镜像 → [ExecutionMode.LOCAL_PROOT]；远程 SSH 镜像 → [ExecutionMode.REMOTE_SSH]，
     * 连接参数由 ActiveRemoteConnectionResolver 按激活 profile 实时解析，AIEditorApp 的常驻订阅据此重连。
     * 委托层每次调用读 holder，切换即时生效，无需重启。
     */
    fun setActiveContainerProfile(id: String) {
        viewModelScope.launch {
            applyProfile(id)
        }
    }

    /** 设置远程工作区模式下的默认容器（仅本地 PRoot 容器可选）。 */
    fun setDefaultContainerId(id: String) {
        viewModelScope.launch {
            containerSettingsRepository.setDefaultContainerId(id)
        }
    }

    /** 切换到指定执行后端（内置或插件后端），并持久化 activeBackendId。 */
    fun setActiveExecutionBackend(id: String) {
        viewModelScope.launch {
            if (executionBackendRegistry.currentBackend().id != id) {
                executionBackendSwitchCoordinator.cleanup(executionBackendRegistry.currentBackend())
            }
            executionBackendRegistry.setActiveBackend(id)
            executionModeRepository.setActiveBackendId(executionBackendRegistry.currentBackend().id)
        }
    }

    /** 把 [id] 应用为当前激活 profile：持久化 + 按 mode 切执行模式。找不到时回退列表第一个，再兜底内置。 */
    private suspend fun applyProfile(id: String) {
        val profile = _customProfiles.value.firstOrNull { it.id == id }
            ?: ContainerProfile.BUILTIN_ALPINE.takeIf { it.id == id }
            ?: _customProfiles.value.firstOrNull()
            ?: return
        if (profile.mode == ExecutionMode.REMOTE_SSH && profile.rootfsSource !is RootfsSource.RemoteSsh) return
        val targetBackendId = when (profile.mode) {
            ExecutionMode.LOCAL_PROOT -> ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
            ExecutionMode.REMOTE_SSH -> ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        }
        if (_activeProfileId.value != profile.id || executionBackendRegistry.currentBackend().id != targetBackendId) {
            executionBackendSwitchCoordinator.cleanup(executionBackendRegistry.currentBackend())
        }
        containerSettingsRepository.setActiveProfile(profile.id)
        when (profile.mode) {
            ExecutionMode.LOCAL_PROOT -> {
                executionModeRepository.setActiveBackendId(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
                executionBackendRegistry.setActiveBackend(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
            }

            ExecutionMode.REMOTE_SSH -> {
                // 连接参数由 ActiveRemoteConnectionResolver 按激活 profile 实时解析，AIEditorApp 的常驻订阅据此重连。
                executionModeRepository.setActiveBackendId(ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID)
                executionBackendRegistry.setActiveBackend(ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID)
            }
        }
    }

    /** 重置容器：内置恢复出厂（清覆盖配置 + 删 rootfs），自定义本地镜像删 rootfs 下次重新解压。远程 SSH 无本地数据，UI 不提供入口。 */
    fun resetContainer(profile: ContainerProfile) {
        if (_containerReset.value != null) return
        viewModelScope.launch {
            // 与 LSP 启动共享维护门控：先终止旧进程并拒绝新进程，再删除 rootfs。
            withLspMaintenance {
                if (profile.isBuiltin) {
                    containerSettingsRepository.upsertCustomProfile(ContainerProfile.BUILTIN_ALPINE)
                }
                withResetProgress(profile) { onProgress ->
                    containerInstaller.resetRootfs(profile, onProgress)
                }
            }
        }
    }

    /** 删 profile 附带的 rootfs 清理，带进度；内置与远程 SSH 没本地 rootfs 可删，不弹进度框。 */
    private suspend fun cleanRootfsWithProgress(profile: ContainerProfile) {
        if (profile.isBuiltin || profile.rootfsSource is RootfsSource.RemoteSsh) {
            containerInstaller.deleteCustomRootfs(profile)
            return
        }
        withResetProgress(profile) { onProgress ->
            containerInstaller.deleteCustomRootfs(profile, onProgress)
        }
    }

    /** LSP 维护门控失败时中止容器操作（fail closed），不把异常抛到 viewModelScope 造成崩溃。 */
    private suspend fun withLspMaintenance(block: suspend () -> Unit) {
        try {
            lspLocalRuntime.withMaintenance(block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w("SettingsViewModel", "LSP 维护门控失败，已中止容器操作: ${e.javaClass.simpleName}")
        }
    }

    /**
     * 包住一次 rootfs 删除：期间把已删条目数写进 [_containerReset] 驱动进度框，结束后清掉。
     * 大容器删一遍要几十秒，删除本体在 IO 线程跑，界面只等不卡。
     */
    private suspend fun withResetProgress(
        profile: ContainerProfile,
        block: suspend ((Int) -> Unit) -> Unit
    ) {
        _containerReset.value = ContainerResetUiState(profile.name, 0)
        try {
            block { deleted -> _containerReset.value = ContainerResetUiState(profile.name, deleted) }
        } finally {
            _containerReset.value = null
        }
    }

    /** 空态恢复：把内置 Alpine 默认配置重新加回列表。 */
    fun restoreBuiltinAlpine() {
        viewModelScope.launch {
            containerSettingsRepository.upsertCustomProfile(ContainerProfile.BUILTIN_ALPINE)
        }
    }

    /** 保存（新增/覆盖）自定义容器 profile：content uri 的镜像先复制进私有目录，落库的是副本 file uri。 */
    fun saveCustomContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            _imageImporting.value = true
            try {
                containerSettingsRepository.upsertCustomProfile(withPrivateImageCopy(profile, null))
            } finally {
                _imageImporting.value = false
            }
        }
    }

    /**
     * 把 content uri 的镜像文件复制进私有目录（rootfs_images/），返回 rootfsSource 换成副本 file uri 的 profile；
     * 已是 file uri 或复制失败时原样返回。
     */
    private suspend fun withPrivateImageCopy(profile: ContainerProfile, profileId: String?): ContainerProfile {
        val source = profile.rootfsSource as? RootfsSource.LocalFile ?: return profile
        val copied = withContext(Dispatchers.IO) { copyImageToPrivate(source.uri, profileId) }
        return if (copied == null) profile else profile.copy(rootfsSource = RootfsSource.LocalFile(copied))
    }

    /**
     * 把所选镜像文件复制一份到 App 私有目录（rootfs_images/）保存副本，返回副本 file uri；
     * 已是 file uri（私有副本或历史数据）时不复制直接返回原值；复制失败返回 null（调用方回退原 uri）。
     */
    private fun copyImageToPrivate(uriString: String, profileId: String?): String? {
        if (uriString.startsWith("file://")) return uriString
        val uri = Uri.parse(uriString)
        return runCatching {
            val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.let { ".$it" } ?: ""
            val destDir = java.io.File(context.filesDir, "rootfs_images").apply { mkdirs() }
            val dest = java.io.File(destDir, "import_${profileId ?: System.currentTimeMillis()}$ext")
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            Uri.fromFile(dest).toString()
        }.getOrNull()
    }

    /**
     * 容器列表长按拖拽排序：同步更新内存顺序（列表已重排 UI 才重绘，避免松手瞬间回跳），
     * 再异步持久化新顺序（存储顺序即显示顺序）。
     */
    fun reorderContainerProfiles(fromIndex: Int, toIndex: Int) {
        if (fromIndex == toIndex) return
        val current = _customProfiles.value
        if (fromIndex !in current.indices || toIndex !in current.indices) return
        val reordered = current.toMutableList().apply {
            add(toIndex, removeAt(fromIndex))
        }
        _customProfiles.value = reordered
        viewModelScope.launch {
            containerSettingsRepository.reorderCustomProfiles(reordered.map { it.id })
        }
    }

    /** 编辑自定义 profile：覆盖配置；若镜像来源变了则删旧 rootfs 触发重新解压。 */
    fun editCustomContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            _imageImporting.value = true
            try {
                editCustomContainerProfileLocked(profile)
            } finally {
                _imageImporting.value = false
            }
        }
    }

    private suspend fun editCustomContainerProfileLocked(profile: ContainerProfile) {
        // 镜像来源变化 = reimport：整个清理+保存过程都挡住 LSP 新进程，避免旧 ty 进程钉在旧 rootfs。
        withLspMaintenance {
            val imported = withPrivateImageCopy(profile, profile.id)
            val old = _customProfiles.value.firstOrNull { it.id == profile.id }
            if (_activeProfileId.value == profile.id && old != imported) {
                executionBackendSwitchCoordinator.cleanup(executionBackendRegistry.currentBackend())
            }
            val oldUri = (old?.rootfsSource as? RootfsSource.LocalFile)?.uri
            val newUri = (imported.rootfsSource as? RootfsSource.LocalFile)?.uri
            if (old != null && oldUri != newUri) {
                cleanRootfsWithProgress(imported)
            }
            containerSettingsRepository.upsertCustomProfile(imported)
        }
    }

    /** 删除容器 profile（内置 Alpine 也可删，删光后由空态恢复），连带清理本地 rootfs。 */
    fun deleteContainerProfile(profile: ContainerProfile) {
        viewModelScope.launch {
            // 删除 profile/rootfs 期间终止并挡住 LSP，防止旧进程在目录删除后继续持有 fd。
            withLspMaintenance {
                withContext(Dispatchers.IO) { deleteImageCopy(profile) }
                if (_activeProfileId.value == profile.id) {
                    executionBackendSwitchCoordinator.cleanup(executionBackendRegistry.currentBackend())
                }
                containerSettingsRepository.deleteCustomProfile(profile.id)
                if (_defaultContainerId.value == profile.id) {
                    val next = _customProfiles.value
                        .firstOrNull { it.id != profile.id && it.mode == ExecutionMode.LOCAL_PROOT }
                    containerSettingsRepository.setDefaultContainerId(next?.id ?: ContainerProfile.BUILTIN_ID)
                }
                cleanRootfsWithProgress(profile)
                if (_activeProfileId.value == profile.id) {
                    // 删除的是当前激活项：切到剩余第一个；列表空则回退内置 id（引擎 Alpine 兜底）
                    val remaining = _customProfiles.value.filterNot { it.id == profile.id }
                    applyProfile(remaining.firstOrNull()?.id ?: ContainerProfile.BUILTIN_ID)
                }
            }
        }
    }

    /**
     * 删除 profile 时清理其私有目录镜像副本（仅清理 rootfs_images/ 下的 file uri 副本）。
     * 下载页记录仍在时保留文件（记录仍指向它，删了会变成「记录在、文件没」）；
     * 记录已删（如下载记录早被删除）则一并清掉，避免遗留孤儿文件。
     */
    private fun deleteImageCopy(profile: ContainerProfile) {
        val src = profile.rootfsSource as? RootfsSource.LocalFile ?: return
        if (!src.uri.startsWith("file://")) return
        runCatching {
            val file = java.io.File(Uri.parse(src.uri).path ?: return)
            if (file.parentFile?.name != "rootfs_images") return
            val stillDownloaded = _downloadedImages.value.values.any { it.fileUri == src.uri }
            if (!stillDownloaded) file.delete()
        }
    }

    /** 标记公告已展示：把当前内容哈希写入存储，下次内容不变则不再弹；内容更新哈希变自然重新弹。 */
    fun markContainerAnnouncementShown() {
        viewModelScope.launch {
            containerSettingsRepository.markAnnouncementShown(sha256(_containerAnnouncementText.value))
        }
    }

    /** 切换全局下载源（官方/华为云/阿里云/腾讯云等）。 */
    fun setImageSource(sourceId: String) {
        _selectedImageSource.value = sourceId
    }

    /** 源显示名：按界面语言取目录 JSON 里定义的 name，跟随系统语言时按系统语言。 */
    fun sourceDisplayName(sourceId: String, languageTag: String?): String {
        val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
        val key = if (lang.startsWith("zh", ignoreCase = true)) "zh" else "en"
        return containerImageCatalog.sourceName(sourceId, key) ?: sourceId
    }

    /** 开始下载镜像：按当前架构与全局源拼 URL，进度实时写入 [_containerImageDownload]。 */
    fun startContainerImageDownload(entry: ContainerImageEntry, sourceId: String) {
        if (_containerImageDownload.value is ContainerImageDownloadUiState.Downloading) return
        val url = containerImageCatalog.urlFor(entry, sourceId, ContainerImageCatalog.CURRENT_ABI) ?: return
        val suffix = when {
            url.endsWith(".tar.gz") -> "tar.gz"
            url.endsWith(".tar.xz") || url.endsWith(".txz") -> "tar.xz"
            url.endsWith(".tgz") -> "tgz"
            else -> "tar.gz"
        }
        // 记录里存「探测到的精确版本」（如 Debian 的 12.15），文件名与后续展示都以此为准，
        // 避免用户下载到 12.15 却在文件名/容器名里看到 12。
        val version = _imageVersions.value[entry.id] ?: entry.version
        val fileName = "download_${entry.id}_${version}_${System.currentTimeMillis()}.$suffix"
        // 目录里带了官方校验和就校验（Alpine/Ubuntu 有，Debian 没有 → 传 null 跳过）
        val expectedSha256 = containerImageCatalog.sha256For(entry, ContainerImageCatalog.CURRENT_ABI)
        downloadJob = viewModelScope.launch {
            _containerImageDownload.value =
                ContainerImageDownloadUiState.Downloading(entry.id, entry.name, version, sourceId, 0, 0)
            try {
                val uri = containerImageDownloader.download(url, fileName, expectedSha256) { read, total ->
                    _containerImageDownload.value = ContainerImageDownloadUiState.Downloading(
                        entry.id, entry.name, version, sourceId, read, total
                    )
                }
                // 下载完成即持久化记录，安装与否都保留，跨重启可见。版本一并记下，
                // 之后上游发新补丁时列表才能提示「有新版」而不是一直显示「已下载」。
                containerSettingsRepository.upsertDownloadedImage(DownloadedImageRecord(entry.id, uri, version = version))
                _containerImageDownload.value =
                    ContainerImageDownloadUiState.Done(entry.id, entry.name, version, uri)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _containerImageDownload.value = ContainerImageDownloadUiState.Idle
                throw e
            } catch (e: Exception) {
                _containerImageDownload.value =
                    ContainerImageDownloadUiState.Error(entry.id, e.message ?: context.getString(R.string.container_download_failed, ""))
            }
        }
    }

    /** 取消正在进行的下载（半成品文件由下载器清理）。 */
    fun cancelContainerImageDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    /**
     * 把已下载的镜像作为自定义 profile 导入容器列表（可重复导入，每次新建 profile），后续流程与手动导入一致。
     */
    fun importDownloadedImage(entryId: String, fileUri: String) {
        val entry = _imageCatalog.value.firstOrNull { it.id == entryId } ?: return
        val record = _downloadedImages.value[entryId]
        viewModelScope.launch {
            val profile = ContainerProfile(
                id = "custom-${System.currentTimeMillis()}",
                // 用**磁盘上这份文件的实际版本**命名：记录字段优先，升级前的旧记录退回文件名解析，
                // 都拿不到才用目录当前版本。否则会出现「名字写着 3.21.8、实际解压的是 3.21.7」。
                name = entry.displayLabel(
                    record?.effectiveVersion()?.takeIf { it.isNotBlank() } ?: _imageVersions.value[entry.id]
                ),
                rootfsSource = RootfsSource.LocalFile(fileUri),
                shellPath = null,
                extraArgs = ContainerProfile.DEFAULT_PROOT_ARGS,
                isBuiltin = false
            )
            containerSettingsRepository.upsertCustomProfile(profile)
            // 保留已下载记录（含下载时的版本号，供「有新版」判定），仅标记已导入；UI 状态不消失。
            // 旧记录在这里顺带把文件名解析出的版本回写进去，下次就不必再解析。
            containerSettingsRepository.upsertDownloadedImage(
                DownloadedImageRecord(
                    entryId = entryId,
                    fileUri = fileUri,
                    version = record?.effectiveVersion().orEmpty(),
                    installed = true
                )
            )
            _containerImageDownload.value = ContainerImageDownloadUiState.Idle
        }
    }

    /** 删除已下载的镜像：清记录 + 删下载文件（仅限 rootfs_images 目录，防误删）；若正在下载该条目先取消。 */
    fun deleteDownloadedImage(entryId: String) = deleteDownloadedImages(setOf(entryId))

    /**
     * 批量删除已下载镜像（列表多选批量操作）。逐条清记录 + 删文件；
     * 正在下载的条目若在选中集合里，先取消下载再删。
     */
    fun deleteDownloadedImages(entryIds: Set<String>) {
        if (entryIds.isEmpty()) return
        val downloadingEntryId = (_containerImageDownload.value as? ContainerImageDownloadUiState.Downloading)?.entryId
        if (downloadingEntryId != null && downloadingEntryId in entryIds) {
            cancelContainerImageDownload()
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                entryIds.forEach { entryId ->
                    val record = _downloadedImages.value[entryId] ?: return@forEach
                    runCatching {
                        val file = java.io.File(Uri.parse(record.fileUri).path ?: return@runCatching)
                        // 已导入的容器 profile 直接引用这份下载文件（不是拷贝），删了它下次初始化该容器
                        // 会因镜像文件缺失而失败；仍被引用时只清记录、保留文件。
                        val referenced = _customProfiles.value.any {
                            (it.rootfsSource as? RootfsSource.LocalFile)?.uri == record.fileUri
                        }
                        if (!referenced && file.parentFile?.name == "rootfs_images") file.delete()
                    }
                    containerSettingsRepository.removeDownloadedImage(entryId)
                }
            }
        }
    }
}

/** 读取公告 md（zh 用中文版，其余英文版）；跟随系统语言时按系统语言判断。读取失败返回空串（空内容不弹窗）。 */
private fun loadContainerAnnouncement(context: Context, languageTag: String?): String {
    val lang = languageTag?.takeIf { it.isNotBlank() } ?: java.util.Locale.getDefault().language
    val zh = lang.startsWith("zh", ignoreCase = true)
    return runCatching {
        context.assets.open("announcements/container-guide.${if (zh) "zh" else "en"}.md")
            .bufferedReader().use { it.readText() }
    }.getOrDefault("")
}
