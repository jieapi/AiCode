package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.runtime.Composable
import com.aicode.feature.agent.presentation.component.TurnCollapseHeader
import com.aicode.feature.agent.presentation.component.TurnHeaderState

/** 整轮折叠头项的渲染参数。 */
internal class TurnHeaderItemState(
    val header: TurnHeaderState,
    val host: ChatItemHost,
)

/** 整轮任务折叠头（「执行中 / 已完成 Xs」）。 */
@Composable
internal fun TurnHeaderItem(state: TurnHeaderItemState) {
    val header = state.header
    TurnCollapseHeader(
        running = header.running,
        durationMs = header.endMessageId?.let { state.host.taskDurations[it] },
        expanded = header.expanded,
        onToggle = {
            state.host.expansion.setTurnExpanded(header.key, !header.expanded)
            state.host.onToolItemToggled()
        }
    )
}
