package com.aicode.feature.terminal.domain

import kotlinx.coroutines.flow.Flow

/** 前台保活开关；保活 Service / Worker 在 terminal，agent 运行保活共用同一偏好。由 settings 侧实现并绑定。 */
interface KeepalivePreferences {
    val enabledFlow: Flow<Boolean>
    suspend fun isEnabled(): Boolean
}
