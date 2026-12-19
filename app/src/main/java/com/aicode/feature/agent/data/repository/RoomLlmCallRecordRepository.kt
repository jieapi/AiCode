package com.aicode.feature.agent.data.repository

import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.ModelProviderCostStats
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import com.aicode.feature.agent.domain.workflow.LlmCallStats
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomLlmCallRecordRepository @Inject constructor(
    private val dao: LlmCallRecordDao
) : LlmCallRecordRepository {

    override suspend fun record(sessionId: String?, stats: LlmCallStats) =
        dao.insert(LlmCallRecordEntity.fromDomain(sessionId, stats))

    override fun getSummary(start: Long): Flow<CallSummary> = dao.getSummary(start)

    override fun getModelProviderCostStats(start: Long): Flow<List<ModelProviderCostStats>> =
        dao.getModelProviderCostStats(start)
}
