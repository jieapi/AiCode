package com.aicode.feature.agent.presentation.dashboard

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.feature.agent.domain.dashboard.DashboardRefreshReason
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.presentation.component.ChatPanelState

/**
 * 插件面板的刷新时机，与供应商面板对齐：会话就绪、每次 LLM 请求返回、一轮任务结束；
 * 是否响应由各面板的 refreshOn 决定。同时把最新上下文回填给 ViewModel，供面板内按钮使用。
 */
@Composable
internal fun ChatPluginDashboardEffects(state: ChatPanelState, viewModel: ChatPluginDashboardsViewModel) {
    val definitions by viewModel.definitions.collectAsStateWithLifecycle()
    val definitionKeys = definitions.map { it.key }
    val sessionReady = state.sessionReady

    SideEffect { viewModel.updateContext(state.buildDashboardContext()) }

    LaunchedEffect(definitionKeys, state.session.sessionId, sessionReady) {
        if (!sessionReady || definitions.isEmpty()) return@LaunchedEffect
        viewModel.refresh(DashboardRefreshReason.SESSION, state.buildDashboardContext(refreshReason = "session"))
    }

    val latestState by rememberUpdatedState(state)
    LaunchedEffect(Unit) {
        state.llmCallEvents.collect { callEvent ->
            val current = latestState
            viewModel.refresh(
                DashboardRefreshReason.LLM,
                current.buildDashboardContext(callEvent.inputTokens, callEvent.outputTokens, callEvent.cachedTokens, "llm")
            )
        }
    }

    var lastAgentState by remember { mutableStateOf<AgentUIState?>(null) }
    LaunchedEffect(state.run.agentState) {
        val prev = lastAgentState
        lastAgentState = state.run.agentState
        val wasBusy = prev is AgentUIState.Loading || prev is AgentUIState.Streaming
        val nowDone = state.run.agentState !is AgentUIState.Loading && state.run.agentState !is AgentUIState.Streaming
        if (wasBusy && nowDone) {
            viewModel.refresh(DashboardRefreshReason.DONE, latestState.buildDashboardContext(0, 0, 0, "done"))
        }
    }
}
