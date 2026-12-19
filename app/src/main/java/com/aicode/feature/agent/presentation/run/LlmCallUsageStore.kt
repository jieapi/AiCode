package com.aicode.feature.agent.presentation.run

import com.aicode.core.util.formatCostUsd
import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.workflow.LlmCallStats
import com.aicode.feature.agent.presentation.MessageRole
import com.aicode.feature.agent.presentation.component.formatTokenCount
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.settings.domain.service.ModelCostCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM 调用记录：每次调用落一条记录（token/耗时/重试等），并据此汇总 /usage 的今日与累计用量。
 */
@Singleton
class LlmCallUsageStore @Inject constructor(
    private val llmCallRecordDao: LlmCallRecordDao,
    private val aiProviderRepository: AIProviderRepository,
    private val modelCostCalculator: ModelCostCalculator,
    private val sessionUseCase: SessionUseCase,
    private val messagePersistenceUseCase: MessagePersistenceUseCase
) {
    suspend fun record(sessionId: String, stats: LlmCallStats) {
        llmCallRecordDao.insert(
            LlmCallRecordEntity(
                sessionId = sessionId,
                providerId = stats.providerId,
                model = stats.model,
                kind = stats.kind,
                inputTokens = stats.inputTokens,
                outputTokens = stats.outputTokens,
                cachedInputTokens = stats.cachedInputTokens,
                cacheCreationTokens = stats.cacheCreationTokens,
                reasoningEffort = stats.reasoningEffort,
                reasoningWire = stats.reasoningWire,
                reasoningClampedFrom = stats.reasoningClampedFrom,
                ttfbMillis = stats.ttfbMillis,
                retryCount = stats.retryCount,
                durationMillis = stats.durationMillis,
                status = stats.status,
                errorMessage = stats.errorMessage,
                stopReason = stats.stopReason,
                tokensEstimated = stats.tokensEstimated,
                createdAt = stats.createdAt
            )
        )
    }

    /** /usage：汇总今日与累计的调用次数、token 用量与预估费用，落库为 Markdown 表格消息。 */
    suspend fun persistReport(sessionId: String) {
        val now = System.currentTimeMillis()
        val todayStart = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val today = loadUsageSummary(todayStart)
        val allTime = loadUsageSummary(0L)
        val table = buildString {
            appendLine("| 项目 | 今日 | 累计 |")
            appendLine("|---|---|---|")
            appendLine("| 调用次数 | ${today.calls} | ${allTime.calls} |")
            appendLine("| 输入 tokens | ${formatTokenCount(today.inputTokens)} | ${formatTokenCount(allTime.inputTokens)} |")
            appendLine("| 输出 tokens | ${formatTokenCount(today.outputTokens)} | ${formatTokenCount(allTime.outputTokens)} |")
            appendLine("| 缓存命中 tokens | ${formatTokenCount(today.cachedInputTokens)} | ${formatTokenCount(allTime.cachedInputTokens)} |")
            appendLine("| 预估费用 | ${formatCostUsd(today.costUsd)} | ${formatCostUsd(allTime.costUsd)} |")
        }
        sessionUseCase.touch(sessionId, messagePersistenceUseCase.nextTimestamp())
        messagePersistenceUseCase.persist(sessionId, MessageRole.ASSISTANT, table.trimEnd(), isContextExcluded = true)
    }

    private suspend fun loadUsageSummary(start: Long): UsageSummary = withContext(Dispatchers.IO) {
        val summary = llmCallRecordDao.getSummary(start).first()
        val providerTypes = aiProviderRepository.getAllProviders().first().associate { it.id to it.type }
        val cost = llmCallRecordDao.getModelProviderCostStats(start).first().sumOf { stat ->
            val model = stat.model ?: return@sumOf 0.0
            modelCostCalculator.costUsd(
                providerId = stat.providerId.orEmpty(),
                providerType = stat.providerId?.let { providerTypes[it] } ?: ProviderType.OPENAI,
                model = model,
                inputTokens = stat.inputTokens,
                cachedInputTokens = stat.cachedInputTokens,
                outputTokens = stat.outputTokens,
                cacheCreationTokens = stat.cacheCreationTokens
            ) ?: 0.0
        }
        UsageSummary(summary.calls, summary.inputTokens, summary.outputTokens, summary.cachedInputTokens, cost)
    }

    private data class UsageSummary(
        val calls: Int,
        val inputTokens: Long,
        val outputTokens: Long,
        val cachedInputTokens: Long,
        val costUsd: Double
    )
}
