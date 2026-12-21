package com.aicode.feature.agent.data.repository

import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.LlmCallRecordEntity
import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.DayCallStats
import com.aicode.feature.agent.domain.model.ModelCallStats
import com.aicode.feature.agent.domain.model.ModelProviderCostStats
import com.aicode.feature.agent.domain.model.ProviderCallStats
import com.aicode.feature.agent.domain.model.RecentCallRecord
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

    override fun getSummary(start: Long, providerId: String?, model: String?): Flow<CallSummary> =
        dao.getSummary(start, providerId, model)

    override fun getSessionSummary(sessionId: String): Flow<CallSummary> = dao.getSessionSummary(sessionId)

    override fun getModelProviderCostStats(
        start: Long,
        providerId: String?,
        model: String?
    ): Flow<List<ModelProviderCostStats>> = dao.getModelProviderCostStats(start, providerId, model)

    override fun getDayStats(
        start: Long,
        tzOffsetMillis: Long,
        providerId: String?,
        model: String?
    ): Flow<List<DayCallStats>> = dao.getDayStats(start, tzOffsetMillis, providerId, model)

    override fun getHourStats(
        start: Long,
        tzOffsetMillis: Long,
        providerId: String?,
        model: String?
    ): Flow<List<DayCallStats>> = dao.getHourStats(start, tzOffsetMillis, providerId, model)

    override fun getProviderStats(
        start: Long,
        providerId: String?,
        model: String?
    ): Flow<List<ProviderCallStats>> = dao.getProviderStats(start, providerId, model)

    override fun getModelStats(
        start: Long,
        providerId: String?,
        model: String?
    ): Flow<List<ModelCallStats>> = dao.getModelStats(start, providerId, model)

    override fun getCallsCount(
        start: Long,
        providerId: String?,
        model: String?,
        kind: String?,
        status: String?
    ): Flow<Int> = dao.getCallsCount(start, providerId, model, kind, status)

    override fun getRecentCalls(
        start: Long,
        limit: Int,
        offset: Int,
        providerId: String?,
        model: String?,
        kind: String?,
        status: String?
    ): Flow<List<RecentCallRecord>> =
        dao.getRecentCalls(start, limit, offset, providerId, model, kind, status)

    override suspend fun deleteAll() = dao.deleteAll()
}
