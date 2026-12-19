package com.aicode.feature.agent.domain.preferences

import kotlinx.coroutines.flow.Flow

/** agent 运行时的通知与提示音开关；由 settings 侧实现并绑定。 */
interface AgentNotificationPreferences {
    val liveNotificationEnabled: Flow<Boolean>
    val approvalNotificationEnabled: Flow<Boolean>
    val soundEnabled: Flow<Boolean>
    suspend fun isSoundEnabled(): Boolean
}
