package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.runtime.Composable
import com.aicode.feature.agent.presentation.AgentUIMessage
import com.aicode.feature.agent.presentation.component.ReasoningBubble
import com.aicode.feature.agent.presentation.component.newReasoningScrollState

/** 助手思考独立过程项的渲染参数。 */
internal class ReasoningItemState(
    val message: AgentUIMessage,
    val host: ChatItemHost,
)

@Composable
internal fun ReasoningItem(state: ReasoningItemState) {
    val message = state.message
    val host = state.host
    ReasoningBubble(
        text = message.reasoning.orEmpty(),
        cache = host.markdownCache,
        durationMs = host.reasoningDurations[message.id],
        expandedOverride = host.reasoningOverrides[message.id],
        defaultExpanded = host.autoExpandReasoning,
        onExpandedChange = {
            host.viewModel.setReasoningExpanded(message.id, it)
            host.onToolItemToggled()
        },
        scrollState = host.viewModel.reasoningScrollStates.getOrPut(message.id) { newReasoningScrollState() },
    )
}
