package com.aicode.feature.agent.domain.preferences

import com.aicode.feature.agent.domain.provider.RetryBackoff
import com.aicode.feature.settings.domain.model.StartupSessionMode
import kotlinx.coroutines.flow.Flow

/** agent 运行时读取的用户参数（超时、重试、预算、子代理上限等）；由 settings 侧实现并绑定，写入只在设置页。 */
interface AgentRuntimeSettings {
    suspend fun startupSessionMode(): StartupSessionMode
    val autoExpandReasoningFlow: Flow<Boolean>
    suspend fun goalMaxTurns(): Int
    suspend fun goalMaxTokens(): Int
    suspend fun subagentMaxRunning(): Int
    suspend fun firstByteTimeoutMs(): Long
    suspend fun streamIdleTimeoutMs(): Long
    suspend fun maxNetworkRetries(): Int
    suspend fun retryBackoff(): RetryBackoff
    val sendFileMaxSizeMbFlow: Flow<Int>
    suspend fun sendFileMaxSizeMb(): Int
    suspend fun compactionThresholdPercent(): Int
}
