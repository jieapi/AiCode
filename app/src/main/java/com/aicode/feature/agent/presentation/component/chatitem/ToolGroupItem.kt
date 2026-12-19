package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.runtime.Composable
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.presentation.component.ToolCallGroupHeader
import com.aicode.feature.agent.presentation.component.isToolRunning

/** 「N 次工具调用」分组头的渲染参数。 */
internal class ToolGroupItemState(
    val itemKey: String,
    val group: List<AgentUIMessage>,
    val expanded: Boolean,
    val host: ChatItemHost,
)

@Composable
internal fun ToolGroupItem(state: ToolGroupItemState) {
    ToolCallGroupHeader(
        count = state.group.size,
        running = state.group.any { it.id in state.host.runningToolIds || it.isToolRunning(null) },
        expanded = state.expanded,
        onToggle = {
            state.host.expansion.setToolExpanded(state.itemKey, !state.expanded)
            state.host.onToolItemToggled()
        }
    )
}
