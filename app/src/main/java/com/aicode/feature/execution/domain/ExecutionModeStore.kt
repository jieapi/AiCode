package com.aicode.feature.execution.domain

import kotlinx.coroutines.flow.Flow

/** 执行模式与激活后端的持久化契约；消费方只依赖接口，DataStore 实现在 data 层。 */
interface ExecutionModeStore {
    val executionModeFlow: Flow<ExecutionMode>
    val activeBackendIdFlow: Flow<String>
    suspend fun setExecutionMode(mode: ExecutionMode)
    suspend fun setActiveBackendId(id: String)
}
