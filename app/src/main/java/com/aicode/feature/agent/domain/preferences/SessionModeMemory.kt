package com.aicode.feature.agent.domain.preferences

import com.aicode.feature.agent.domain.model.AgentMode

/** 用户在聊天里手动切换模式后的记忆端口；由 settings 侧实现并绑定，供「记住上次选择」的新会话沿用。 */
interface SessionModeMemory {
    suspend fun rememberUserMode(mode: AgentMode)
}
