package com.aicode.feature.plugin.presentation

import android.content.Context
import android.net.Uri
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.index.NoMatchingReleaseException
import com.aicode.feature.plugin.data.index.PluginIndexClient
import com.aicode.feature.plugin.data.index.PluginOfficialRepositories
import com.aicode.feature.plugin.data.index.PluginReleaseAsset
import com.aicode.feature.plugin.data.index.parseGitHubRepository
import com.aicode.feature.plugin.domain.DevRegistrationResult
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginErrorCode
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginInstallResult
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.PluginPreview
import com.aicode.feature.plugin.domain.PluginPreviewResult
import com.aicode.feature.plugin.overlay.PluginOverlayManager
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import com.aicode.feature.plugin.runtime.PluginProviderRegistrar
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import com.aicode.feature.plugin.runtime.PluginTerminalRunner
import com.aicode.feature.plugin.runtime.PluginTipManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RepositoryResolveRequestGeneration {
    private var current = 0L

    @Synchronized
    fun next(): Long = ++current

    @Synchronized
    fun runIfCurrent(request: Long, action: () -> Unit): Boolean {
        if (request != current) return false
        action()
        return true
    }
}

internal fun repositoryAssetIdentityMatches(
    manifest: PluginManifest,
    asset: PluginReleaseAsset,
    repository: String
): Boolean {
    val manifestRepository = parseGitHubRepository(normalizeRepositoryInput(manifest.repository)) ?: return false
    val selectedRepository = parseGitHubRepository(normalizeRepositoryInput(repository)) ?: return false
    return manifest.id == asset.pluginId &&
        manifest.version.toString() == asset.version &&
        manifestRepository.first.equals(selectedRepository.first, ignoreCase = true) &&
        manifestRepository.second.equals(selectedRepository.second, ignoreCase = true)
}

/**
 * 插件安装协调器：本地导入、在线预览、确认安装、启停与卸载，以及这些流程对运行时资源
 * （进程、终端、浮层、提示、提供商）与旧授权的收尾。
 *
 * 不持有协程作用域：所有动作经 [scope] 参数在调用方作用域执行。
 */
class PluginInstallCoordinator @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val manager: PluginManager,
    private val client: PluginIndexClient,
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val pluginHookDispatcher: PluginHookDispatcher,
    private val overlayManager: PluginOverlayManager,
    private val pluginTerminalRunner: PluginTerminalRunner,
    private val pluginProviderRegistrar: PluginProviderRegistrar,
    private val tipManager: PluginTipManager,
    private val grants: PluginGrantsState,
    private val devProjects: PluginDevProjectsCoordinator
) {
    private val _importState = MutableStateFlow<PluginImportState>(PluginImportState.Idle)
    val importState: StateFlow<PluginImportState> = _importState.asStateFlow()

    private val _repositoryResolve = MutableStateFlow<PluginRepositoryResolveState>(PluginRepositoryResolveState.Idle)
    val repositoryResolve: StateFlow<PluginRepositoryResolveState> = _repositoryResolve.asStateFlow()
    private val repositoryResolveGeneration = RepositoryResolveRequestGeneration()

    private val pendingEnabled = ConcurrentHashMap<String, Boolean>()
    private val _pendingToggles = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** 正在切换启停的插件及其目标状态；同一插件切换完成前再次点击会被忽略。 */
    val pendingToggles: StateFlow<Map<String, Boolean>> = _pendingToggles.asStateFlow()

    private fun beginToggle(id: String, enabled: Boolean): Boolean {
        if (pendingEnabled.putIfAbsent(id, enabled) != null) return false
        _pendingToggles.value = pendingEnabled.toMap()
        return true
    }

    private fun endToggle(id: String) {
        pendingEnabled.remove(id)
        _pendingToggles.value = pendingEnabled.toMap()
    }

    fun import(uri: Uri, scope: CoroutineScope) {
        if (!acceptsImport()) return
        _importState.value = PluginImportState.Reading
        scope.launch(Dispatchers.IO) {
            val result = try {
                context.contentResolver.openInputStream(uri)?.use { manager.preview(it) }
                    ?: PluginPreviewResult.Failed(listOf(PluginError(PluginErrorCode.ARCHIVE_UNREADABLE)))
            } catch (e: IOException) {
                FileLogger.w(TAG, "打开插件包失败", e)
                PluginPreviewResult.Failed(listOf(PluginError(PluginErrorCode.ARCHIVE_UNREADABLE)))
            } catch (e: SecurityException) {
                FileLogger.w(TAG, "没有读取插件包的权限", e)
                PluginPreviewResult.Failed(listOf(PluginError(PluginErrorCode.ARCHIVE_UNREADABLE)))
            }
            _importState.value = when (result) {
                is PluginPreviewResult.Ready -> PluginImportState.Preview(
                    preview = result.preview
                )
                is PluginPreviewResult.Failed -> PluginImportState.Failed(result.errors)
            }
        }
    }

    fun confirmInstall(scope: CoroutineScope) {
        val state = _importState.value as? PluginImportState.Preview ?: return
        if (state.installing) return
        _importState.value = state.copy(installing = true, error = null)
        scope.launch(Dispatchers.IO) {
            when (val result = manager.install(state.preview.token, state.origin)) {
                is PluginInstallResult.Installed -> {
                    pluginRuntimeManager.closePlugin(result.pluginId)
                    grants.revokeChatDisplayIfGranted(result.pluginId)
                    if (installSourceChanged(state.preview, state.origin)) {
                        grants.revokeHighRisk(result.pluginId)
                    }
                    pluginHookDispatcher.dispatchPluginInstalled(
                        result.pluginId,
                        state.preview.installedVersion
                    )
                    _importState.value = PluginImportState.Idle
                }
                is PluginInstallResult.Failed -> _importState.update { current ->
                    (current as? PluginImportState.Preview)?.copy(installing = false, error = result.error) ?: current
                }
            }
        }
    }

    /** 在线商店已完成下载与包校验后，把暂存包交给统一预览/安装弹层。 */
    fun showPreview(storePreview: PluginStorePreview, scope: CoroutineScope) {
        if (!acceptsImport()) {
            scope.launch { manager.discard(storePreview.preview.token) }
            return
        }
        showPreview(
            preview = storePreview.preview,
            origin = storePreview.origin,
            expectedRepository = storePreview.expectedRepository,
            sourceLabel = storePreview.sourceLabel,
            officialSource = storePreview.officialSource,
            installImmediately = storePreview.installImmediately
        )
        if (storePreview.installImmediately) confirmInstall(scope)
    }

    fun showPreview(
        preview: PluginPreview,
        origin: PluginInstallOrigin,
        expectedRepository: String?,
        sourceLabel: String?,
        officialSource: Boolean,
        installImmediately: Boolean = false
    ) {
        if (!acceptsImport()) return
        _importState.value = PluginImportState.Preview(
            preview = preview,
            origin = origin,
            expectedRepository = expectedRepository,
            sourceLabel = sourceLabel,
            officialSource = officialSource,
            installImmediately = installImmediately
        )
    }

    /** 按仓库地址查找 Release 里的插件包，交给安装弹层选择并确认后再下载。 */
    fun resolveRepository(input: String, scope: CoroutineScope) {
        if (!acceptsImport()) return
        val request = repositoryResolveGeneration.next()
        val repository = normalizeRepositoryInput(input)
        if (parseGitHubRepository(repository) == null) {
            repositoryResolveGeneration.runIfCurrent(request) {
                _repositoryResolve.value = PluginRepositoryResolveState.Failed(
                    PluginError(PluginErrorCode.REPOSITORY_INVALID)
                )
            }
            return
        }
        repositoryResolveGeneration.runIfCurrent(request) {
            _repositoryResolve.value = PluginRepositoryResolveState.Resolving
        }
        scope.launch(Dispatchers.IO) {
            val state = try {
                val assets = try {
                    client.resolveRepositoryReleases(repository)
                } catch (_: NoMatchingReleaseException) {
                    emptyList()
                }
                if (assets.isEmpty()) {
                    PluginRepositoryResolveState.Failed(PluginError(PluginErrorCode.RELEASE_NOT_FOUND))
                } else {
                    PluginRepositoryResolveState.Choose(repository, assets)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                FileLogger.w(TAG, "读取插件仓库 Release 失败: $repository", e)
                PluginRepositoryResolveState.Failed(PluginError(PluginErrorCode.REPOSITORY_UNREACHABLE))
            }
            repositoryResolveGeneration.runIfCurrent(request) {
                _repositoryResolve.value = state
            }
        }
    }

    /** 下载仓库里选定的插件包并进入统一预览；来源只记仓库地址，官方标记按仓库归属判定。 */
    fun installFromRepository(repository: String, asset: PluginReleaseAsset, scope: CoroutineScope) {
        if (!acceptsImport()) return
        repositoryResolveGeneration.next()
        _repositoryResolve.value = PluginRepositoryResolveState.Idle
        _importState.value = PluginImportState.Reading
        val normalizedRepository = normalizeRepositoryInput(repository)
        val official = PluginOfficialRepositories.isOfficial(normalizedRepository)
        scope.launch(Dispatchers.IO) {
            var stagedToken: String? = null
            var terminalState: PluginImportState? = null
            try {
                val operationContext = currentCoroutineContext()
                val packageFile = client.download(asset)
                val result = try {
                    withContext(NonCancellable) {
                        operationContext.ensureActive()
                        packageFile.file.inputStream().use { input ->
                            manager.preview(input).also { previewResult ->
                                if (previewResult is PluginPreviewResult.Ready) {
                                    stagedToken = previewResult.preview.token
                                }
                            }
                        }
                    }
                } finally {
                    if (!packageFile.file.delete() && packageFile.file.exists()) {
                        FileLogger.w(TAG, "删除已读取的插件包失败: ${packageFile.file.name}")
                    }
                }
                operationContext.ensureActive()
                when (result) {
                    is PluginPreviewResult.Ready -> {
                        if (!repositoryAssetIdentityMatches(result.preview.manifest, asset, normalizedRepository)) {
                            terminalState = PluginImportState.Failed(
                                listOf(PluginError(PluginErrorCode.CONTENT_INVALID, asset.name))
                            )
                        } else {
                            terminalState = PluginImportState.Preview(
                                preview = result.preview,
                                origin = PluginInstallOrigin(
                                    kind = PluginInstallOrigin.KIND_REPOSITORY,
                                    repository = normalizedRepository,
                                    official = official
                                ),
                                sourceLabel = repositoryDisplayName(normalizedRepository),
                                officialSource = official
                            )
                            stagedToken = null
                        }
                    }
                    is PluginPreviewResult.Failed -> terminalState = PluginImportState.Failed(result.errors)
                }
            } catch (e: CancellationException) {
                if (_importState.value is PluginImportState.Reading) {
                    _importState.value = PluginImportState.Idle
                }
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                FileLogger.w(TAG, "下载或预览插件包失败: ${asset.name}", e)
                terminalState = PluginImportState.Failed(
                    listOf(PluginError(PluginErrorCode.DOWNLOAD_FAILED))
                )
            } finally {
                stagedToken?.let { token ->
                    withContext(NonCancellable) {
                        try {
                            if (!manager.discard(token)) {
                                FileLogger.w(TAG, "丢弃插件暂存包失败: ${asset.name}")
                            }
                        } catch (e: Exception) {
                            FileLogger.w(TAG, "丢弃插件暂存包失败: ${asset.name}", e)
                        }
                    }
                }
            }
            // 终态在清理完成后再发布：调用方看到 Failed/Preview 时安装包与暂存预览已处理完。
            terminalState?.let { _importState.value = it }
        }
    }

    fun resetRepositoryResolve() {
        repositoryResolveGeneration.next()
        _repositoryResolve.value = PluginRepositoryResolveState.Idle
    }

    /** 关闭预览 / 错误提示；预览中的暂存包同时丢弃。 */
    fun dismissImport(scope: CoroutineScope) {
        val state = _importState.value
        if (state is PluginImportState.Preview && state.installing) return
        _importState.value = PluginImportState.Idle
        if (state is PluginImportState.Preview) {
            scope.launch { manager.discard(state.preview.token) }
        }
    }

    /** 打开尚未登记的开发项目的开关：直接从开发目录登记并启用；失败原因以对话框展示。 */
    fun enableDevProject(project: PluginDevProject, scope: CoroutineScope) {
        val id = PluginManifestParser.developmentPluginId(project.pluginId)
        if (!beginToggle(id, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                val failure: List<PluginError>? = run {
                    devProjects.prepare(project)?.let { return@run listOf(it) }
                    when (val result = manager.registerDevelopment(project.dirName)) {
                        is DevRegistrationResult.Registered -> {
                            devProjects.onInstalled(project.dirName, scope)
                            applyEnabled(result.plugin.id, true)
                            null
                        }
                        is DevRegistrationResult.Failed -> result.errors
                    }
                }
                if (failure != null) showDevFailure(failure)
            } finally {
                endToggle(id)
            }
        }
    }

    /** 开发插件登记 / 重载失败：复用导入失败对话框，标题换成开发场景。 */
    fun showDevFailure(errors: List<PluginError>) {
        _importState.value = PluginImportState.Failed(errors, devProject = true)
    }

    fun setEnabled(id: String, enabled: Boolean, scope: CoroutineScope) {
        if (!beginToggle(id, enabled)) return
        scope.launch(Dispatchers.IO) {
            try {
                applyEnabled(id, enabled)
            } finally {
                endToggle(id)
            }
        }
    }

    private suspend fun applyEnabled(id: String, enabled: Boolean) {
        if (!enabled) pluginHookDispatcher.dispatchPluginDisabled(id)
        if (manager.setEnabled(id, enabled)) {
            if (enabled) {
                pluginHookDispatcher.dispatchPluginEnabled(id)
            } else {
                removeProviders(id)
            }
        }
        if (!enabled) {
            pluginTerminalRunner.closePlugin(id)
            tipManager.dismissPlugin(id)
            overlayManager.closePlugin(id)
        }
    }

    fun uninstall(id: String, scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            pluginHookDispatcher.dispatchPluginUninstalled(id)
            manager.uninstall(id)
            if (manager.plugins.value.none { it.id == id }) {
                removeProviders(id)
                grants.revokeAll(id)
            } else {
                overlayManager.closePlugin(id)
            }
            pluginTerminalRunner.closePlugin(id)
            tipManager.dismissPlugin(id)
        }
    }

    /** 插件停用或卸载时移除它运行时注册的提供商。 */
    private suspend fun removeProviders(pluginId: String) {
        try {
            pluginProviderRegistrar.removeAll(pluginId)
        } catch (e: Exception) {
            FileLogger.e(TAG, "移除插件提供商失败: $pluginId", e)
        }
    }

    /** 只有空闲或上次失败时才接受新的导入 / 预览。 */
    private fun acceptsImport(): Boolean =
        _importState.value is PluginImportState.Idle || _importState.value is PluginImportState.Failed

    private companion object {
        const val TAG = "PluginInstallCoordinator"
    }
}
