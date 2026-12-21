package com.aicode.feature.agent.domain.repository

import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.DayCallStats
import com.aicode.feature.agent.domain.model.ModelCallStats
import com.aicode.feature.agent.domain.model.ModelProviderCostStats
import com.aicode.feature.agent.domain.model.ProviderCallStats
import com.aicode.feature.agent.domain.model.RecentCallRecord
import com.aicode.feature.agent.domain.workflow.LlmCallStats
import kotlinx.coroutines.flow.Flow

/**
 * LLM 调用记录的 domain 端口：写入接收 [LlmCallStats]，聚合统计以投影类返回。
 * 各查询以 [start] 为周期起点，[providerId] / [model] 为空表示不限。
 */
interface LlmCallRecordRepository {

    /** 落一条调用记录；[sessionId] 为空表示不归属任何会话（如标题生成）。 */
    suspend fun record(sessionId: String?, stats: LlmCallStats)

    /** 周期整体汇总（无 GROUP BY，恒返回一行）。 */
    fun getSummary(start: Long, providerId: String? = null, model: String? = null): Flow<CallSummary>

    /** 单个会话的整体汇总（不限时间与渠道），供自定义面板与脚本面板展示会话用量。 */
    fun getSessionSummary(sessionId: String): Flow<CallSummary>

    /** 自 [start] 起「渠道 + 模型」聚合的 token 用量，供周期总费用估算。 */
    fun getModelProviderCostStats(
        start: Long,
        providerId: String? = null,
        model: String? = null
    ): Flow<List<ModelProviderCostStats>>

    /**
     * 按天聚合（本地时区：把 createdAt 平移 [tzOffsetMillis] 后再按 86400000 取整切天）。
     * [tzOffsetMillis] 由调用方按当前系统时区提供（TimeZone.getDefault().getOffset(now)）。
     */
    fun getDayStats(
        start: Long,
        tzOffsetMillis: Long,
        providerId: String? = null,
        model: String? = null
    ): Flow<List<DayCallStats>>

    /** 按小时聚合（本地时区），「今天」周期用小时粒度展示趋势。 */
    fun getHourStats(
        start: Long,
        tzOffsetMillis: Long,
        providerId: String? = null,
        model: String? = null
    ): Flow<List<DayCallStats>>

    /** 按渠道聚合（LEFT JOIN 渠道名，渠道被删除后记录仍显示）。 */
    fun getProviderStats(
        start: Long,
        providerId: String? = null,
        model: String? = null
    ): Flow<List<ProviderCallStats>>

    /** 按模型聚合，按总消耗倒序。 */
    fun getModelStats(
        start: Long,
        providerId: String? = null,
        model: String? = null
    ): Flow<List<ModelCallStats>>

    /** 当前周期调用总数，供分页显示总页数；[kind] / [status] 为空表示不限。 */
    fun getCallsCount(
        start: Long,
        providerId: String? = null,
        model: String? = null,
        kind: String? = null,
        status: String? = null
    ): Flow<Int>

    /** 调用明细分页（倒序，[offset] 起取 [limit] 条），带渠道名。 */
    fun getRecentCalls(
        start: Long,
        limit: Int,
        offset: Int,
        providerId: String? = null,
        model: String? = null,
        kind: String? = null,
        status: String? = null
    ): Flow<List<RecentCallRecord>>

    /** 清空全部调用记录；Room Flow 自动把各聚合刷新为空。 */
    suspend fun deleteAll()
}
