package com.aicode.feature.plugin.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.util.FileLogger
import com.aicode.feature.plugin.data.index.DownloadedPluginPackage
import com.aicode.feature.plugin.data.index.NoMatchingReleaseException
import com.aicode.feature.plugin.data.index.PluginIndexClient
import com.aicode.feature.plugin.data.index.PluginIndexException
import com.aicode.feature.plugin.data.index.PluginIndexPlugin
import com.aicode.feature.plugin.data.index.PluginIndexSource
import com.aicode.feature.plugin.data.index.PluginIndexSourceRepository
import com.aicode.feature.plugin.data.index.PluginLogoCacheEntry
import com.aicode.feature.plugin.data.index.PluginOfficialRepositories
import com.aicode.feature.plugin.data.index.PluginRepoStats
import com.aicode.feature.plugin.data.index.PluginStoreRankSlot
import com.aicode.feature.plugin.data.index.PluginStoreRanking
import com.aicode.feature.plugin.data.index.isPluginIndexCacheFresh
import com.aicode.feature.plugin.data.index.isPluginRepoStatsCacheFresh
import com.aicode.feature.plugin.data.index.periodIndexAt
import com.aicode.feature.plugin.data.index.periodIndexAtOrFallback
import com.aicode.feature.plugin.data.index.pluginStorePeriodStart
import com.aicode.feature.plugin.data.index.rankPluginStore
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginInstallOrigin
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginPreview
import com.aicode.feature.plugin.domain.PluginPreviewResult
import com.aicode.feature.plugin.domain.SemVer
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class PluginStoreItem(
    val plugin: PluginIndexPlugin,
    val source: PluginIndexSource,
    val installedVersion: String?,
    val updateAvailable: Boolean,
    val compatible: Boolean,
    /** 插件源码仓库是否归属 AiCode 官方账号。 */
    val official: Boolean
)

/** 商店内同一插件 ID 可能来自不同索引源，安装状态按「来源 + 插件」隔离。 */
internal fun PluginStoreItem.storeItemKey(): String = "${source.id}:${plugin.id}"

internal class PluginStoreInstallJobIdentity internal constructor(
    val generation: Long,
    val itemKey: String
)

internal fun isCurrentPluginStoreInstallJob(
    identity: PluginStoreInstallJobIdentity,
    activeIdentity: PluginStoreInstallJobIdentity?
): Boolean = identity === activeIdentity && identity.generation == activeIdentity?.generation

internal fun PluginStoreItem.repoStatsKey(): String =
    "${storeItemKey()}:${plugin.repository.lowercase()}"

private fun PluginStoreItem.matchesStoreRanking(ranking: PluginStoreRanking): Boolean {
    if (plugin.id !in ranking.scores) return false
    val repository = ranking.repositories.getValue(plugin.id)
    return repository.equals(
        normalizeRepositoryInput(plugin.repository).removePrefix("https://github.com/"),
        ignoreCase = true
    )
}

internal fun rankedStoreCatalog(
    items: List<PluginStoreItem>,
    rankings: Map<String, PluginStoreRanking>
): List<PluginStoreItem> = items.distinctBy { it.plugin.id }.filter { item ->
    rankings[item.source.id]?.let(item::matchesStoreRanking) == true
}

data class PluginStoreTrendingEntry internal constructor(
    val itemKey: String,
    /** 热榜名次，从 1 开始。 */
    val rank: Int,
    internal val slot: PluginStoreRankSlot? = null
)

internal fun computeTrendingEntries(
    items: List<PluginStoreItem>,
    rankings: Map<String, PluginStoreRanking>,
    now: Long
): List<PluginStoreTrendingEntry> {
    if (rankings.isEmpty()) return emptyList()
    val catalog = rankedStoreCatalog(items, rankings)
    if (catalog.isEmpty()) return emptyList()
    val sourceIds = catalog.map { it.source.id }.distinct()
    val activePeriods = sourceIds.associateWith { sourceId ->
        rankings.getValue(sourceId).periodIndexAtOrFallback(now)
    }
    val recommendations = sourceIds.singleOrNull()?.let { sourceId ->
        rankings.getValue(sourceId).periods.getOrNull(activePeriods.getValue(sourceId))?.recommendations
    }
    val scores = mutableMapOf<String, Double?>()
    val priorities = mutableMapOf<String, Long>()
    val itemKeys = mutableMapOf<String, String>()
    catalog.forEach { item ->
        val id = item.plugin.id
        val source = item.source.id
        val ranking = rankings.getValue(source)
        val period = activePeriods.getValue(source)
        itemKeys[id] = item.storeItemKey()
        scores[id] = ranking.scores.getValue(id)
        if (period >= 0) priorities[id] = ranking.recommendationPriorities.getValue(id)[period]
    }
    return rankPluginStore(scores, priorities, recommendations).mapIndexed { index, entry ->
        PluginStoreTrendingEntry(itemKeys.getValue(entry.pluginId), index + 1, entry.slot)
    }
}

data class PluginStorePreview(
    val preview: PluginPreview,
    val origin: PluginInstallOrigin,
    val expectedRepository: String?,
    val sourceLabel: String,
    val officialSource: Boolean,
    val installImmediately: Boolean
)

enum class PluginStoreErrorCode {
    NETWORK,
    INVALID_INDEX,
    NO_COMPATIBLE_RELEASE,
    DOWNLOAD_FAILED,
    PREVIEW_FAILED
}

data class PluginStoreError(
    val code: PluginStoreErrorCode,
    val detail: String? = null,
    val pluginError: PluginError? = null,
    /** 失败所属的商店条目（来源 + 插件）；索引错误为 null。 */
    val itemKey: String? = null
)

/** 商店详情页的 GitHub 仓库信息加载态；按来源 + 插件隔离。 */
data class PluginRepoStatsUiState(
    val loading: Boolean = false,
    val stats: PluginRepoStats? = null,
    /** 非 GitHub 仓库或网络失败且没有可用缓存。 */
    val failed: Boolean = false
)

data class PluginStoreUiState(
    /** 首次读取来源前就显示加载态，避免先闪一下空列表。 */
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val logoRefreshVersion: Long = 0,
    val sources: List<PluginIndexSource> = emptyList(),
    val items: List<PluginStoreItem> = emptyList(),
    val trendingEntries: List<PluginStoreTrendingEntry> = emptyList(),
    val trendingLoading: Boolean = false,
    /** 每个已安装插件可用的最高版本更新条目；供已安装页展示「可更新」。 */
    val updatesByPluginId: Map<String, PluginStoreItem> = emptyMap(),
    val error: PluginStoreError? = null,
    val installingItemKey: String? = null,
    val downloadProgress: Float? = null,
    val preview: PluginStorePreview? = null,
    /** 商店详情页的仓库指标；进入详情时按需拉取，避免列表预取耗尽 GitHub 匿名限额。 */
    val repoStatsByItemKey: Map<String, PluginRepoStatsUiState> = emptyMap()
) {
    val trendingItems: List<PluginStoreItem>
        get() {
            if (trendingEntries.isEmpty()) return emptyList()
            val byKey = items.associateBy { it.storeItemKey() }
            return trendingEntries.mapNotNull { byKey[it.itemKey] }
        }
}

@HiltViewModel
class PluginStoreViewModel @Inject constructor(
    private val client: PluginIndexClient,
    private val sourceRepository: PluginIndexSourceRepository,
    private val manager: PluginManager
) : ViewModel() {

    private val _state = MutableStateFlow(PluginStoreUiState())
    val state: StateFlow<PluginStoreUiState> = _state.asStateFlow()

    /** 一次加载结束后要提示的失败来源数；仅在用户下拉刷新或确实有来源失败时发送。 */
    private val _refreshResult = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val refreshResult: SharedFlow<Int> = _refreshResult.asSharedFlow()

    /** 来源地址列表变化时才重新拉取；markFetched 等只改时间戳的写入不会触发加载。 */
    private var loadedUrls: List<String>? = null
    private var lastRankingProbePeriod: Long? = null
    private var rankingsBySource: Map<String, PluginStoreRanking> = emptyMap()
    private var loadJob: Job? = null
    private val installLock = Any()
    private val installMutex = Mutex()
    private var installGeneration = 0L
    private var activeInstallIdentity: PluginStoreInstallJobIdentity? = null
    private var installJob: Job? = null

    init {
        viewModelScope.launch {
            sourceRepository.sources.collect { sources ->
                _state.update { it.copy(sources = sources) }
                val urls = sources.map { it.indexUrl }
                if (urls != loadedUrls) {
                    loadedUrls = urls
                    loadAll(force = false)
                }
            }
        }
        viewModelScope.launch {
            manager.plugins.collect { installed ->
                val versions = installed.associate { it.id to it.record.version }
                _state.update { current ->
                    val updatedItems = current.items.map { item ->
                        val version = versions[item.plugin.id]
                        item.copy(
                            installedVersion = version,
                            updateAvailable = isNewer(item.plugin.version, version)
                        )
                    }
                    current.copy(
                        items = updatedItems,
                        updatesByPluginId = updatesOf(updatedItems)
                    )
                }
            }
        }
    }

    fun refresh() {
        _state.update { it.copy(logoRefreshVersion = it.logoRefreshVersion + 1) }
        loadAll(force = true)
    }

    fun openStore() {
        if (loadJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (_state.value.sources.any { !isPluginIndexCacheFresh(it.lastFetchedAt, now) }) {
            loadAll(force = false)
        }
    }

    fun onTrendingPeriodChanged() {
        val now = System.currentTimeMillis()
        _state.update { it.copy(trendingEntries = computeTrendingEntries(it.items, rankingsBySource, now)) }
        if (loadJob?.isActive == true || lastRankingProbePeriod == pluginStorePeriodStart(now)) return
        val sources = _state.value.sources
        if (sources.isEmpty()) return
        _state.update { it.copy(trendingLoading = true) }
        loadJob = viewModelScope.launch {
            val rankings = fetchStoreRankings(sources, force = false)
            currentCoroutineContext().ensureActive()
            rankingsBySource = rankings
            _state.update {
                it.copy(
                    trendingEntries = computeTrendingEntries(it.items, rankings, System.currentTimeMillis()),
                    trendingLoading = false
                )
            }
        }
    }

    suspend fun readPluginLogoCache(url: String): PluginLogoCacheEntry? =
        client.readPluginLogoCache(url)

    /**
     * 进入商店详情页时拉取仓库星标、插件下载量与更新日志。
     * 已有数据时默认复用；[forceRefresh] 用于「更新日志」加载失败后的重试。
     */
    fun loadRepoStats(item: PluginStoreItem, forceRefresh: Boolean = false) {
        val key = item.repoStatsKey()
        val current = _state.value.repoStatsByItemKey[key]
        val previousStats = current?.stats
        if (current?.loading == true) return
        val fresh = previousStats != null &&
            isPluginRepoStatsCacheFresh(previousStats.fetchedAt, System.currentTimeMillis())
        if (!forceRefresh && fresh) return
        _state.update { state ->
            state.copy(
                repoStatsByItemKey = state.repoStatsByItemKey + (
                    key to (current ?: PluginRepoStatsUiState()).copy(
                        loading = true,
                        failed = false
                    )
                )
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val stats = try {
                client.fetchRepoStats(item.plugin, forceRefresh)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            _state.update { state ->
                val resolvedStats = stats ?: previousStats
                state.copy(
                    repoStatsByItemKey = state.repoStatsByItemKey + (
                        key to PluginRepoStatsUiState(
                            loading = false,
                            stats = resolvedStats,
                            failed = resolvedStats == null
                        )
                    )
                )
            }
        }
    }

    suspend fun refreshPluginLogo(url: String): PluginLogoCacheEntry? =
        client.refreshPluginLogo(url)

    /** 按来源顺序先展示磁盘缓存，再拉取网络索引并叠加结果。 */
    private fun loadAll(force: Boolean) {
        val sources = _state.value.sources
        if (sources.isEmpty()) return
        loadJob?.cancel()
        _state.update { it.copy(loading = true, refreshing = it.items.isNotEmpty(), trendingLoading = true, error = null) }
        loadJob = viewModelScope.launch {
            val previous = _state.value.items.groupBy { it.source.id }
            val cachedItems = mutableListOf<PluginStoreItem>()
            val cachedRankings = mutableMapOf<String, PluginStoreRanking>()
            sources.forEach { source ->
                val cached = client.readCachedIndex(source)
                if (cached != null) {
                    cachedItems += storeItems(source, cached.index.plugins)
                } else {
                    cachedItems += previous[source.id].orEmpty()
                }
                client.readCachedStoreRanking(source)?.let { cachedRankings[source.id] = it }
            }
            currentCoroutineContext().ensureActive()
            rankingsBySource = cachedRankings
            val cachedTrendingEntries = computeTrendingEntries(cachedItems, cachedRankings, System.currentTimeMillis())
            publishStoreItems(cachedItems) {
                it.copy(refreshing = cachedItems.isNotEmpty(), trendingEntries = cachedTrendingEntries)
            }
            val cachedItemsBySource = cachedItems.groupBy { it.source.id }
            val rankingsRequest = async { fetchStoreRankings(sources, force) }

            val items = mutableListOf<PluginStoreItem>()
            var firstError: PluginStoreError? = null
            var failureCount = 0
            sources.forEach { source ->
                val snapshot = try {
                    client.fetchIndex(source, forceRefresh = force)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.w(TAG, "读取插件索引失败: ${source.id}", e)
                    failureCount++
                    if (firstError == null) {
                        firstError = PluginStoreError(
                            code = if (e is PluginIndexException) {
                                PluginStoreErrorCode.INVALID_INDEX
                            } else {
                                PluginStoreErrorCode.NETWORK
                            },
                            detail = e.message
                        )
                    }
                    items += cachedItemsBySource[source.id].orEmpty()
                    return@forEach
                }
                items += storeItems(source, snapshot.index.plugins)
                if (!snapshot.stale) {
                    try {
                        sourceRepository.markFetched(source.id, snapshot.fetchedAt)
                    } catch (e: IOException) {
                        FileLogger.w(TAG, "无法保存插件索引刷新时间: ${source.id}", e)
                    }
                }
            }
            val rankingsReady = rankingsRequest.isCompleted
            val firstRankings = if (rankingsReady) rankingsRequest.await() else cachedRankings
            currentCoroutineContext().ensureActive()
            rankingsBySource = firstRankings
            val firstTrendingEntries = computeTrendingEntries(items, firstRankings, System.currentTimeMillis())
            publishStoreItems(items) {
                it.copy(
                    loading = false,
                    refreshing = false,
                    trendingEntries = firstTrendingEntries,
                    trendingLoading = !rankingsReady,
                    error = firstError
                )
            }
            if (force || failureCount > 0) {
                _refreshResult.tryEmit(failureCount)
            }

            val rankings = rankingsRequest.await()
            if (!rankingsReady) {
                currentCoroutineContext().ensureActive()
                rankingsBySource = rankings
                val trendingEntries = computeTrendingEntries(items, rankings, System.currentTimeMillis())
                _state.update { it.copy(trendingEntries = trendingEntries, trendingLoading = false) }
            }
        }
    }

    private suspend fun fetchStoreRankings(
        sources: List<PluginIndexSource>,
        force: Boolean
    ): Map<String, PluginStoreRanking> = coroutineScope {
        lastRankingProbePeriod = pluginStorePeriodStart(System.currentTimeMillis())
        val requests = sources.associate { source ->
            source.id to async { client.fetchStoreRanking(source, forceRefresh = force) }
        }
        buildMap {
            requests.forEach { (sourceId, request) -> request.await()?.let { put(sourceId, it) } }
        }
    }

    private fun publishStoreItems(
        items: List<PluginStoreItem>,
        updateState: (PluginStoreUiState) -> PluginStoreUiState = { it }
    ) {
        _state.update { current ->
            val installed = manager.plugins.value.associate { it.id to it.record.version }
            val updated = items.map { item ->
                val version = installed[item.plugin.id]
                item.copy(installedVersion = version, updateAvailable = isNewer(item.plugin.version, version))
            }
            updateState(current).copy(items = updated, updatesByPluginId = updatesOf(updated))
        }
    }

    private fun storeItems(
        source: PluginIndexSource,
        plugins: List<PluginIndexPlugin>
    ): List<PluginStoreItem> = plugins.map { plugin ->
        PluginStoreItem(
            plugin = plugin,
            source = source,
            installedVersion = null,
            updateAvailable = false,
            compatible = client.isCompatible(plugin),
            official = PluginOfficialRepositories.isOfficial(plugin.repository)
        )
    }

    fun install(item: PluginStoreItem, confirmedUnofficial: Boolean = false) {
        if (!item.compatible) return
        val job = synchronized(installLock) {
            if (activeInstallIdentity != null) return
            val identity = PluginStoreInstallJobIdentity(++installGeneration, item.storeItemKey())
            activeInstallIdentity = identity
            _state.update {
                it.copy(installingItemKey = identity.itemKey, downloadProgress = null, error = null)
            }
            viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                runInstall(identity, item, confirmedUnofficial)
            }.also { installJob = it }
        }
        job.start()
    }

    private suspend fun runInstall(
        identity: PluginStoreInstallJobIdentity,
        item: PluginStoreItem,
        confirmedUnofficial: Boolean
    ) = installMutex.withLock {
        if (!isCurrentInstall(identity)) return@withLock
        var packageFile: DownloadedPluginPackage? = null
        var stagedPreviewToken: String? = null
        try {
            val asset = client.resolveRelease(item.plugin)
            val downloadedPackage = client.download(asset) { downloadedBytes, totalBytes ->
                val progress = (downloadedBytes.toFloat() / totalBytes.coerceAtLeast(1L)).coerceIn(0f, 1f)
                updateInstallState(identity) { current -> current.copy(downloadProgress = progress) }
            }
            packageFile = downloadedPackage
            currentCoroutineContext().ensureActive()
            val result = withContext(NonCancellable) {
                downloadedPackage.file.inputStream().use { input ->
                    manager.preview(input).also { previewResult ->
                        if (previewResult is PluginPreviewResult.Ready) {
                            stagedPreviewToken = previewResult.preview.token
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            when (result) {
                is PluginPreviewResult.Ready -> {
                    val preview = result.preview
                    val manifestVersion = preview.manifest.version.toString()
                    if (preview.manifest.id != item.plugin.id ||
                        preview.manifest.publisher != item.plugin.author ||
                        preview.manifest.repository != item.plugin.repository ||
                        asset.version != manifestVersion
                    ) {
                        completeInstall(identity) {
                            it.copy(
                                installingItemKey = null,
                                downloadProgress = null,
                                error = PluginStoreError(
                                    code = PluginStoreErrorCode.PREVIEW_FAILED,
                                    itemKey = item.storeItemKey()
                                )
                            )
                        }
                        return@withLock
                    }
                    val official = item.official
                    val published = completeInstall(identity) {
                        it.copy(
                            installingItemKey = null,
                            downloadProgress = null,
                            preview = PluginStorePreview(
                                preview = preview,
                                origin = PluginInstallOrigin(
                                    kind = PluginInstallOrigin.KIND_INDEX,
                                    sourceId = item.source.id,
                                    sourceName = item.source.name,
                                    indexUrl = item.source.indexUrl,
                                    repository = item.plugin.repository,
                                    official = official
                                ),
                                expectedRepository = if (official) null else item.plugin.repository,
                                sourceLabel = item.source.name,
                                officialSource = official,
                                installImmediately = official || confirmedUnofficial
                            )
                        )
                    }
                    if (published) stagedPreviewToken = null
                }
                is PluginPreviewResult.Failed -> completeInstall(identity) {
                    it.copy(
                        installingItemKey = null,
                        downloadProgress = null,
                        error = PluginStoreError(
                            code = PluginStoreErrorCode.PREVIEW_FAILED,
                            pluginError = result.errors.firstOrNull(),
                            itemKey = item.storeItemKey()
                        )
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoMatchingReleaseException) {
            FileLogger.w(TAG, "解析插件版本失败: ${item.plugin.id}", e)
            completeInstall(identity) {
                it.copy(
                    installingItemKey = null,
                    downloadProgress = null,
                    error = PluginStoreError(
                        code = PluginStoreErrorCode.NO_COMPATIBLE_RELEASE,
                        detail = e.message,
                        itemKey = item.storeItemKey()
                    )
                )
            }
        } catch (e: Exception) {
            FileLogger.w(TAG, "下载插件失败: ${item.plugin.id}", e)
            completeInstall(identity) {
                it.copy(
                    installingItemKey = null,
                    downloadProgress = null,
                    error = PluginStoreError(
                        code = PluginStoreErrorCode.DOWNLOAD_FAILED,
                        detail = e.message,
                        itemKey = item.storeItemKey()
                    )
                )
            }
        } finally {
            withContext(NonCancellable) {
                packageFile?.file?.let { file ->
                    runCatching { file.delete() }
                        .onFailure { FileLogger.w(TAG, "删除插件下载缓存失败: ${item.plugin.id}", it) }
                }
                stagedPreviewToken?.let { token ->
                    try {
                        manager.discard(token)
                    } catch (e: Exception) {
                        FileLogger.w(TAG, "清理插件预览暂存失败: ${item.plugin.id}", e)
                    }
                }
            }
            clearInstallIfCurrent(identity)
        }
    }

    private fun isCurrentInstall(identity: PluginStoreInstallJobIdentity): Boolean = synchronized(installLock) {
        isCurrentPluginStoreInstallJob(identity, activeInstallIdentity)
    }

    private fun updateInstallState(
        identity: PluginStoreInstallJobIdentity,
        update: (PluginStoreUiState) -> PluginStoreUiState
    ) {
        synchronized(installLock) {
            if (isCurrentPluginStoreInstallJob(identity, activeInstallIdentity)) {
                _state.update(update)
            }
        }
    }

    private fun completeInstall(
        identity: PluginStoreInstallJobIdentity,
        update: (PluginStoreUiState) -> PluginStoreUiState
    ): Boolean = synchronized(installLock) {
        if (!isCurrentPluginStoreInstallJob(identity, activeInstallIdentity)) return@synchronized false
        _state.update(update)
        activeInstallIdentity = null
        installJob = null
        true
    }

    private fun clearInstallIfCurrent(identity: PluginStoreInstallJobIdentity) {
        synchronized(installLock) {
            if (isCurrentPluginStoreInstallJob(identity, activeInstallIdentity)) {
                activeInstallIdentity = null
                installJob = null
            }
        }
    }

    fun cancelInstall() {
        val job = synchronized(installLock) {
            val identity = activeInstallIdentity ?: return
            activeInstallIdentity = null
            val currentJob = installJob
            installJob = null
            _state.update { current ->
                if (current.installingItemKey == identity.itemKey) {
                    current.copy(installingItemKey = null, downloadProgress = null, error = null)
                } else {
                    current
                }
            }
            currentJob
        }
        job?.cancel()
    }

    fun consumePreview() {
        _state.update { it.copy(preview = null) }
    }

    private fun isNewer(candidate: String?, installed: String?): Boolean {
        if (candidate == null || installed == null) return false
        val left = SemVer.parse(candidate) ?: return false
        val right = SemVer.parse(installed) ?: return false
        return left > right
    }

    private fun updatesOf(items: List<PluginStoreItem>): Map<String, PluginStoreItem> =
        items.asSequence()
            .filter { it.updateAvailable && it.compatible }
            .groupBy { it.plugin.id }
            .mapValues { (_, candidates) ->
                candidates.maxByOrNull { item ->
                    item.plugin.version?.let(SemVer::parse) ?: SemVer(0, 0, 0)
                }!!
            }

    private companion object {
        const val TAG = "PluginStoreViewModel"
    }
}
