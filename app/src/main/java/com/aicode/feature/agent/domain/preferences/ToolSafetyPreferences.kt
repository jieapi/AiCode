package com.aicode.feature.agent.domain.preferences

/** 工具安全拦截总开关；由 settings 侧实现并绑定。 */
interface ToolSafetyPreferences {
    suspend fun isSafetyInterceptionDisabled(): Boolean
}
