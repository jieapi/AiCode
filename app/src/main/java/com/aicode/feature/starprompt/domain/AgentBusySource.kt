package com.aicode.feature.starprompt.domain

import kotlinx.coroutines.flow.Flow

/** agent 运行态忙闲（UI 状态机 Loading/Streaming 或有排队请求）；由 agent 侧实现并绑定，starprompt 不直接依赖 agent 的运行时类型。 */
interface AgentBusySource {
    val agentUiBusy: Flow<Boolean>
}
