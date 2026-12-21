package com.aicode.feature.agent.domain.model

/**
 * 按「渠道 + 模型」聚合的用量，专供周期总费用估算。
 * 单价由渠道（自定义元数据以「提供商ID:模型名」为键）与模型共同决定，
 * 只按模型聚合会丢掉渠道维度、算不到自定义单价。
 */
data class ModelProviderCostStats(
    val providerId: String?,
    val model: String?,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val cacheCreationTokens: Long
)

/** 当前周期的整体汇总，供概览卡片使用；[totalDurationMillis] 为成功调用耗时之和（模型用时）。 */
data class CallSummary(
    val calls: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    val cacheCreationTokens: Long,
    val errors: Int,
    val avgTtfbMillis: Double?,
    val avgDurationMillis: Double?,
    val retryCount: Long = 0,
    val outputTokensPerSecond: Double? = null,
    val totalDurationMillis: Long = 0
)

/** 按天（本地时区）聚合的单日调用统计，供趋势图使用。day 为本地时区下的 epoch 天序号（按小时聚合时为小时序号）。 */
data class DayCallStats(
    val day: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    val calls: Int,
    val errors: Int,
    val avgTtfbMillis: Double?,
    val avgDurationMillis: Double?,
    val retryCount: Long = 0,
    val cancelled: Int = 0
)

/** 按渠道（provider）聚合的调用统计，供渠道排行使用。 */
data class ProviderCallStats(
    val providerId: String?,
    val providerName: String?,
    val calls: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    val errors: Int,
    val retryCount: Long = 0
)

/** 按模型聚合的调用统计，供模型排行使用。 */
data class ModelCallStats(
    val model: String?,
    val calls: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedInputTokens: Long,
    /** 写入缓存的 token 数之和（Anthropic cache_creation），按单独单价计入费用估算。 */
    val cacheCreationTokens: Long,
    val avgTtfbMillis: Double?,
    val avgDurationMillis: Double?,
    val errors: Int,
    val retryCount: Long = 0
)

/** 调用明细分页记录：单次调用的全部列 + 渠道名（LEFT JOIN ai_providers 取，渠道被删除后仍显示）。 */
data class RecentCallRecord(
    val id: Long,
    val sessionId: String?,
    val providerId: String?,
    val model: String?,
    val reasoningEffort: String?,
    val reasoningWire: String?,
    val reasoningClampedFrom: String?,
    val kind: String,
    val inputTokens: Int,
    val outputTokens: Int,
    val cachedInputTokens: Int,
    val cacheCreationTokens: Int,
    val ttfbMillis: Int?,
    val durationMillis: Int?,
    val status: String,
    val errorMessage: String?,
    val stopReason: String?,
    val retryCount: Int,
    val createdAt: Long,
    val tokensEstimated: Boolean,
    val providerName: String?
)
