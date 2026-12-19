package com.aicode.feature.agent.domain.workflow

import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * LLM 调用统计的落库出口：有本轮持久化端口（插件工作流 / 外部会话）时交给它记录，
 * 否则经仓储写入本地调用记录；标题生成这类不经本轮端口的调用直接落库。
 */
@Singleton
class LlmCallRecorder @Inject constructor(
    private val llmCallRecordRepository: LlmCallRecordRepository
) {
    suspend fun record(context: AgentContext, stats: LlmCallStats) {
        val persistence = context.turn?.persistence
        if (persistence != null) persistence.recordLlmCall(stats) else llmCallRecordRepository.record(context.sessionId, stats)
    }

    suspend fun recordLocally(stats: LlmCallStats, sessionId: String?) =
        llmCallRecordRepository.record(sessionId, stats)
}
