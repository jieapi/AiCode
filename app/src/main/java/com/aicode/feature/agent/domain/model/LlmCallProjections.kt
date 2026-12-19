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

/** 当前周期的整体汇总，供概览卡片使用。 */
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
    val outputTokensPerSecond: Double? = null
)
