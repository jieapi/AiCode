package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    // 只有分组头订阅工具进度流：分组里的成员是否在运行，决定头部的「执行中」样式。
    val runningTool by state.host.runningTool.collectAsStateWithLifecycle()
    val runningIds = remember(runningTool) { runningTool.mapTo(HashSet()) { it.messageId } }
    ToolCallGroupHeader(
        count = state.group.size,
        running = state.group.any { it.id in runningIds || it.isToolRunning(null) },
        expanded = state.expanded,
        onToggle = {
            state.host.expansion.setToolExpanded(state.itemKey, !state.expanded)
            state.host.onToolItemToggled()
        }
    )
}
