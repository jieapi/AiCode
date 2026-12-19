package com.aicode.feature.agent.presentation.run

import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.starprompt.domain.AgentBusySource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AgentRunBusySource @Inject constructor(
    agentRunManager: AgentRunManager
) : AgentBusySource {

    override val agentUiBusy: Flow<Boolean> = combine(
        agentRunManager.agentStates,
        agentRunManager.queuedRequests
    ) { uiStates, queues ->
        uiStates.values.any { it is AgentUIState.Loading || it is AgentUIState.Streaming } ||
            queues.values.any { it.isNotEmpty() }
    }
}
