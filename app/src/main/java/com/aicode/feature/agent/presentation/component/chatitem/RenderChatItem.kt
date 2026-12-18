package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.runtime.Composable
import com.aicode.feature.agent.presentation.component.ChatRenderItem
import com.aicode.feature.agent.presentation.component.REASONING_CONTENT_TYPE

/** 过程始终按独立列表项组合，追加工具时不切换布局结构。 */
@Composable
internal fun RenderChatItem(item: ChatRenderItem, host: ChatItemHost) {
    val header = item.turnHeader
    val group = item.toolGroup
    when {
        header != null -> TurnHeaderItem(TurnHeaderItemState(header, host))
        item.contentType == REASONING_CONTENT_TYPE -> ReasoningItem(ReasoningItemState(item.message, host))
        group != null -> ToolGroupItem(ToolGroupItemState(item.key, group, item.groupExpanded, host))
        else -> MessageItem(MessageItemState(item, host))
    }
}
