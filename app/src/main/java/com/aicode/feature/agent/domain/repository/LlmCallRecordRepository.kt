package com.aicode.feature.agent.domain.repository

import com.aicode.feature.agent.domain.model.CallSummary
import com.aicode.feature.agent.domain.model.ModelProviderCostStats
import com.aicode.feature.agent.domain.workflow.LlmCallStats
import kotlinx.coroutines.flow.Flow

/** LLM 调用记录的 domain 端口：写入接收 [LlmCallStats]，聚合统计以投影类返回。 */
interface LlmCallRecordRepository {

    /** 落一条调用记录；[sessionId] 为空表示不归属任何会话（如标题生成）。 */
    suspend fun record(sessionId: String?, stats: LlmCallStats)

    /** 自 [start] 起的周期整体汇总（无 GROUP BY，恒返回一行）。 */
    fun getSummary(start: Long): Flow<CallSummary>

    /** 自 [start] 起「渠道 + 模型」聚合的 token 用量，供周期总费用估算。 */
    fun getModelProviderCostStats(start: Long): Flow<List<ModelProviderCostStats>>
}
