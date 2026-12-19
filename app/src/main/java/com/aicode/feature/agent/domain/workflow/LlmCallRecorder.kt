package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.domain.model.AgentContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM 调用统计的落库出口：有本轮持久化端口（插件工作流 / 外部会话）时交给它记录，
 * 否则写入本地 llm_call_records 表；标题生成这类不经本轮端口的调用直接落表。
 */
@Singleton
class LlmCallRecorder @Inject constructor(
    private val llmCallRecordDao: LlmCallRecordDao
) {
    suspend fun record(context: AgentContext, stats: LlmCallStats) {
        val persistence = context.turn?.persistence
        if (persistence != null) persistence.recordLlmCall(stats) else insert(stats, context.sessionId)
    }

    suspend fun recordLocally(stats: LlmCallStats, sessionId: String?) = insert(stats, sessionId)

    private suspend fun insert(stats: LlmCallStats, sessionId: String?) {
        llmCallRecordDao.insert(
            LlmCallRecordEntity(
                sessionId = sessionId,
                providerId = stats.providerId,
                model = stats.model,
                reasoningEffort = stats.reasoningEffort,
                reasoningWire = stats.reasoningWire,
                reasoningClampedFrom = stats.reasoningClampedFrom,
                kind = stats.kind,
                inputTokens = stats.inputTokens,
                outputTokens = stats.outputTokens,
                cachedInputTokens = stats.cachedInputTokens,
                cacheCreationTokens = stats.cacheCreationTokens,
                ttfbMillis = stats.ttfbMillis,
                durationMillis = stats.durationMillis,
                status = stats.status,
                errorMessage = stats.errorMessage,
                stopReason = stats.stopReason,
                retryCount = stats.retryCount,
                tokensEstimated = stats.tokensEstimated,
                createdAt = stats.createdAt
            )
        )
    }
}
