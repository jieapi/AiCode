package com.aicode.feature.settings.presentation.section

import com.aicode.feature.agent.domain.model.DayCallStats
import com.aicode.feature.agent.domain.model.ModelCallStats
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import com.aicode.feature.settings.domain.service.ModelCostCalculator
import com.aicode.feature.settings.presentation.TokenStatsPeriod
import com.aicode.feature.settings.presentation.TokenStatsUiState
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TokenStatsStateHolder @Inject constructor(
    private val llmCallRecordRepository: LlmCallRecordRepository,
    private val modelCostCalculator: ModelCostCalculator,
    providerHolder: ProviderSettingsStateHolder
) : SectionStateHolder() {
    private companion object {
        const val CALLS_PAGE_SIZE = 10
        const val STATS_PAGE_SIZE = 5
    }

    private val providers: StateFlow<List<AIProviderConfig>> = providerHolder.providers

    /** Token 统计：当前选中的统计周期。 */
    private val _tokenStatsPeriod = MutableStateFlow(TokenStatsPeriod.LAST_7_DAYS)
    val tokenStatsPeriod: StateFlow<TokenStatsPeriod> = _tokenStatsPeriod.asStateFlow()

    /** Token 统计：周期内汇总、趋势、渠道、模型、明细的组合状态。 */
    private val _tokenStats = MutableStateFlow(TokenStatsUiState())
    val tokenStats: StateFlow<TokenStatsUiState> = _tokenStats.asStateFlow()

    /** Token 统计：调用明细分页页码（0 起）。 */
    private val _tokenStatsPage = MutableStateFlow(0)

    /** Token 统计：渠道分页页码（0 起）。 */
    private val _providerStatsPage = MutableStateFlow(0)

    /** Token 统计：模型分页页码（0 起）。 */
    private val _modelStatsPage = MutableStateFlow(0)

    /** Token 统计：供应商筛选（null 为全部）。 */
    private val _filterProviderId = MutableStateFlow<String?>(null)
    val filterProviderId: StateFlow<String?> = _filterProviderId.asStateFlow()

    /** Token 统计：模型筛选（null 为全部）。 */
    private val _filterModel = MutableStateFlow<String?>(null)
    val filterModel: StateFlow<String?> = _filterModel.asStateFlow()

    private val _filterCallKind = MutableStateFlow<String?>(null)
    private val _filterCallStatus = MutableStateFlow<String?>(null)

    override fun onAttached() {
        viewModelScope.launch {
            combine(
                combine(_tokenStatsPeriod, _filterProviderId, _filterModel) { period, providerId, model ->
                    Triple(period, providerId, model)
                },
                combine(_filterCallKind, _filterCallStatus) { kind, status -> kind to status }
            ) { filters, callFilters ->
                TokenStatsQuery(filters.first, filters.second, filters.third, callFilters.first, callFilters.second)
            }.flatMapLatest { query ->
                val period = query.period
                val filterProviderId = query.providerId
                val filterModel = query.model
                val start = period.startMillis(System.currentTimeMillis())
                val tz = java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()
                combine(
                    combine(
                        if (period == TokenStatsPeriod.TODAY) {
                            llmCallRecordRepository.getHourStats(start, tz, filterProviderId, filterModel)
                        } else {
                            llmCallRecordRepository.getDayStats(start, tz, filterProviderId, filterModel)
                        },
                        llmCallRecordRepository.getSummary(start, filterProviderId, filterModel)
                    ) { rawTrend, summary -> rawTrend to summary },
                    combine(
                        llmCallRecordRepository.getProviderStats(start, filterProviderId, filterModel),
                        _providerStatsPage
                    ) { list, page ->
                        val total = list.size
                        val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
                        val safePage = page.coerceIn(0, lastPage)
                        val paged = list.drop(safePage * STATS_PAGE_SIZE).take(STATS_PAGE_SIZE)
                        Triple(paged, safePage, total)
                    },
                    combine(
                        combine(
                            llmCallRecordRepository.getModelStats(start, filterProviderId, filterModel),
                            _modelStatsPage
                        ) { list, page ->
                            val total = list.size
                            val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
                            val safePage = page.coerceIn(0, lastPage)
                            val paged = list.drop(safePage * STATS_PAGE_SIZE).take(STATS_PAGE_SIZE)
                            ModelStatsPaging(paged, safePage, total)
                        },
                        // 总费用必须带渠道聚合：自定义单价按渠道存储，丢渠道就会取错价。
                        llmCallRecordRepository.getModelProviderCostStats(start, filterProviderId, filterModel)
                    ) { modelPaging, costStats -> modelPaging to costStats },
                    // 明细分页：页号或总数变化时重查当前页，其余聚合不重复计算
                    combine(
                        _tokenStatsPage,
                        llmCallRecordRepository.getCallsCount(
                            start, filterProviderId, filterModel, query.callKind, query.callStatus
                        )
                    ) { page, total -> page to total }
                        .flatMapLatest { (page, total) ->
                            llmCallRecordRepository.getRecentCalls(
                                start, CALLS_PAGE_SIZE, page * CALLS_PAGE_SIZE,
                                filterProviderId, filterModel, query.callKind, query.callStatus
                            ).map { calls -> Triple(calls, total, page) }
                        },
                    // 可选筛选选项列表（全局不限过滤条件时的渠道与模型列表）
                    combine(
                        llmCallRecordRepository.getProviderStats(start),
                        llmCallRecordRepository.getModelStats(start),
                        providers
                    ) { allProviders, allModels, configuredProviders ->
                        val providerList = (allProviders.mapNotNull { p ->
                            val id = p.providerId ?: return@mapNotNull null
                            id to (p.providerName ?: id)
                        } + configuredProviders.map { it.id to it.name }).distinctBy { it.first }
                        val modelList = allModels.mapNotNull { it.model }.distinct()
                        val keyCounts = configuredProviders.associate { it.id to it.apiKeys.size }
                        Triple(providerList, modelList, keyCounts)
                    }
                ) { (rawTrend, summary), (pProviders, pPage, pTotal), (modelPaging, costStats), (calls, total, page), (availableProviders, availableModels, keyCounts) ->
                    val trend = padTrend(period, rawTrend, tz)
                    val costs = withContext(Dispatchers.Default) {
                        val perCall = calls.associate {
                            it.id to callCostUsd(it.providerId, it.model, it.inputTokens.toLong(), it.cachedInputTokens.toLong(), it.outputTokens.toLong(), it.cacheCreationTokens.toLong())
                        }
                        val periodTotal = costStats.sumOf { s ->
                            callCostUsd(s.providerId, s.model, s.inputTokens, s.cachedInputTokens, s.outputTokens, s.cacheCreationTokens) ?: 0.0
                        }
                        perCall to periodTotal
                    }
                    TokenStatsUiState(
                        period = period,
                        summary = summary,
                        trend = trend,
                        providers = pProviders,
                        models = modelPaging.paged,
                        recentCalls = calls,
                        callsPage = page,
                        callsTotal = total,
                        providersPage = pPage,
                        providersTotal = pTotal,
                        modelsPage = modelPaging.page,
                        modelsTotal = modelPaging.total,
                        totalCostUsd = costs.second,
                        recentCallCosts = costs.first,
                        filterProviderId = filterProviderId,
                        filterModel = filterModel,
                        filterCallKind = query.callKind,
                        filterCallStatus = query.callStatus,
                        availableProviders = availableProviders,
                        availableModels = availableModels,
                        providerKeyCounts = keyCounts
                    )
                }
            }.collectLatest { _tokenStats.value = it }
        }
    }

    fun setTokenStatsPeriod(period: TokenStatsPeriod) {
        _tokenStatsPeriod.value = period
        // 切周期后明细与统计切片回到第一页
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** 设置供应商筛选（null 为全部）。 */
    fun setFilterProviderId(providerId: String?) {
        if (_filterProviderId.value == providerId) return
        _filterProviderId.value = providerId
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** 设置模型筛选（null 为全部）。 */
    fun setFilterModel(model: String?) {
        if (_filterModel.value == model) return
        _filterModel.value = model
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /** 清除所有筛选条件。 */
    fun clearTokenStatsFilters() {
        if (_filterProviderId.value == null && _filterModel.value == null &&
            _filterCallKind.value == null && _filterCallStatus.value == null
        ) return
        _filterProviderId.value = null
        _filterModel.value = null
        _filterCallKind.value = null
        _filterCallStatus.value = null
        _tokenStatsPage.value = 0
        _providerStatsPage.value = 0
        _modelStatsPage.value = 0
    }

    /**
     * 单次调用的预估费用（USD）；模型无单价返回 null。
     * 单价解析与缓存价回退统一在 [ModelCostCalculator]。
     */
    private suspend fun callCostUsd(
        providerId: String?,
        model: String?,
        inputTokens: Long,
        cachedInputTokens: Long,
        outputTokens: Long,
        cacheCreationTokens: Long = 0
    ): Double? {
        val modelId = model ?: return null
        val provider = providers.value.firstOrNull { it.id == providerId }
        return modelCostCalculator.costUsd(
            providerId = providerId.orEmpty(),
            providerType = provider?.type ?: ProviderType.OPENAI,
            model = modelId,
            inputTokens = inputTokens,
            cachedInputTokens = cachedInputTokens,
            outputTokens = outputTokens,
            cacheCreationTokens = cacheCreationTokens
        )
    }

    fun setFilterCallKind(kind: String?) {
        if (_filterCallKind.value == kind) return
        _filterCallKind.value = kind
        _tokenStatsPage.value = 0
    }

    fun setFilterCallStatus(status: String?) {
        if (_filterCallStatus.value == status) return
        _filterCallStatus.value = status
        _tokenStatsPage.value = 0
    }

    /** 调用明细翻页；越界时钳制到合法范围。 */
    fun setTokenStatsPage(page: Int) {
        val total = _tokenStats.value.callsTotal
        val lastPage = if (total == 0) 0 else (total - 1) / CALLS_PAGE_SIZE
        _tokenStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** 渠道统计翻页；越界时钳制到合法范围。 */
    fun setProviderStatsPage(page: Int) {
        val total = _tokenStats.value.providersTotal
        val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
        _providerStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** 模型统计翻页；越界时钳制到合法范围。 */
    fun setModelStatsPage(page: Int) {
        val total = _tokenStats.value.modelsTotal
        val lastPage = if (total == 0) 0 else (total - 1) / STATS_PAGE_SIZE
        _modelStatsPage.value = page.coerceIn(0, lastPage)
    }

    /** 清空全部调用记录（Token 统计页右上角重置）；Room Flow 自动把各聚合刷新为空。 */
    fun resetTokenStats() {
        viewModelScope.launch {
            llmCallRecordRepository.deleteAll()
            _filterProviderId.value = null
            _filterModel.value = null
            _filterCallKind.value = null
            _filterCallStatus.value = null
            _tokenStatsPage.value = 0
            _providerStatsPage.value = 0
            _modelStatsPage.value = 0
        }
    }
}

private data class ModelStatsPaging(
    val paged: List<ModelCallStats>,
    val page: Int,
    val total: Int
)

private data class TokenStatsQuery(
    val period: TokenStatsPeriod,
    val providerId: String?,
    val model: String?,
    val callKind: String?,
    val callStatus: String?
)

/**
 * 把趋势聚合补全为周期内的完整时间轴：无记录的天/小时补 0，避免周期内调用集中在同一天时
 * 趋势只有单个点而无法绘制折线图。「全部」周期从最早有记录的那天起补到当天。
 */
private fun padTrend(
    period: TokenStatsPeriod,
    trend: List<DayCallStats>,
    tzOffsetMillis: Long
): List<DayCallStats> {
    if (trend.isEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    val byDay = trend.associateBy { it.day }
    val isHourly = period == TokenStatsPeriod.TODAY
    val bucketMillis = if (isHourly) 3_600_000L else 86_400_000L
    val endIndex = (now + tzOffsetMillis) / bucketMillis
    val startIndex = when (period) {
        TokenStatsPeriod.TODAY -> (period.startMillis(now) + tzOffsetMillis) / bucketMillis
        TokenStatsPeriod.ALL -> trend.first().day
        else -> (period.startMillis(now) + tzOffsetMillis) / bucketMillis
    }
    if (startIndex > endIndex) return trend
    return (startIndex..endIndex).map { index ->
        byDay[index] ?: DayCallStats(index, 0, 0, 0, 0, 0, null, null)
    }
}
