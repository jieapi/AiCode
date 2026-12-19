package com.aicode.feature.agent.presentation.component.chatitem

import com.aicode.core.ui.MarkdownRenderCache
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.presentation.ChatDisplayViewModel
import com.aicode.feature.agent.presentation.RunningToolOutput
import com.aicode.feature.agent.presentation.component.ChatExpansionState
import com.aicode.feature.agent.presentation.component.TurnUsage
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.agent.domain.model.ChatDisplayText

/**
 * 渲染聊天列表项时共享的宿主状态：一次重组内各 item 需要的值都在这里取，避免逐层散参透传。
 * 每次重组新建，字段即当次组合的快照。
 */
internal class ChatItemHost(
    val viewModel: AIAgentViewModel,
    val expansion: ChatExpansionState,
    val markdownCache: MarkdownRenderCache,
    val taskDurations: Map<String, Long>,
    val turnUsages: Map<String, TurnUsage>,
    val reasoningDurations: Map<String, Long>,
    val reasoningOverrides: Map<String, Boolean>,
    val toolOverrides: Map<String, Boolean>,
    val autoExpandReasoning: Boolean,
    val runningTool: List<RunningToolOutput>,
    val runningToolIds: Set<String>,
    val actionableMessageIds: Set<String>,
    val entryDelays: Map<String, Long>,
    val chatDisplayActive: Boolean,
    val displayExternalSession: ExternalSessionSummary?,
    val chatDisplays: Map<String, ChatDisplayText>,
    val currentSessionId: String?,
    val chatDisplayRevision: Long,
    val chatDisplayViewModel: ChatDisplayViewModel,
    val onToolItemToggled: () -> Unit,
    val onMessageMenu: (AgentUIMessage) -> Unit,
)
