package com.aicode.feature.agent.presentation.component.chatitem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.dp
import com.aicode.feature.agent.presentation.component.AgentMessageItem
import com.aicode.feature.agent.presentation.component.ChatRenderItem
import com.aicode.feature.agent.presentation.component.isChatDisplayCandidate

/**
 * 分组展开时成员行的左缩进：分组头与成员行行首元素原本左右完全对齐（同一格 16dp 图标 + 同一间距），
 * 看不出从属关系；给成员整行缩进一级，分组头是父、成员行是子，层级一眼可辨。
 * 固定取 16dp（不用 [com.aicode.core.theme.Spacing.lg]：紧凑密度下它只有 14dp，缩进会随屏幕形态忽大忽小）。
 */
private val ToolGroupMemberPadding = PaddingValues(start = 16.dp)

/** 普通消息项（用户 / 助手 / 工具行）的渲染参数。 */
internal class MessageItemState(
    val item: ChatRenderItem,
    val host: ChatItemHost,
)

@Composable
internal fun MessageItem(state: MessageItemState) {
    val item = state.item
    val host = state.host
    val message = item.message
    val live = host.runningTool.firstOrNull { it.messageId == message.id }?.text
    val displayText = if (
        host.chatDisplayActive &&
        host.displayExternalSession == null &&
        message.isChatDisplayCandidate(item.slice)
    ) {
        host.chatDisplays[message.id]
            ?.takeIf {
                it.sessionId == host.currentSessionId && it.sourceText == message.content
            }
            ?.text
    } else {
        null
    }
    LaunchedEffect(
        host.currentSessionId,
        host.displayExternalSession,
        host.chatDisplayActive,
        host.chatDisplayRevision,
        message.id,
        message.content,
        item.slice
    ) {
        if (host.chatDisplayActive &&
            host.displayExternalSession == null &&
            message.isChatDisplayCandidate(item.slice)
        ) {
            host.chatDisplayViewModel.request(host.currentSessionId, message.id, message.content)
        }
    }
    AgentMessageItem(
        message = message,
        displayText = displayText,
        showActions = message.id in host.actionableMessageIds,
        liveOutput = live,
        markdownCache = host.markdownCache,
        contentSlice = item.slice,
        isChunkHeader = item.isChunkHeader,
        isChunkFooter = item.isChunkFooter,
        reasoningVisible = item.reasoningVisible,
        contentPadding = if (item.groupMember) ToolGroupMemberPadding else PaddingValues(0.dp),
        onRewindClick = { host.viewModel.openRewindMenu(it) },
        onMoreClick = { host.onMessageMenu(it) },
        toolExpandedOverride = host.toolOverrides[message.id],
        onToolExpandedChange = { isExpanded -> host.viewModel.setToolExpanded(message.id, isExpanded) },
        onToolToggle = host.onToolItemToggled,
        reasoningExpandedOverride = host.reasoningOverrides[message.id],
        reasoningDefaultExpanded = host.autoExpandReasoning,
        onReasoningExpandedChange = {
            host.viewModel.setReasoningExpanded(message.id, it)
            host.onToolItemToggled()
        },
        reasoningDurationMs = host.reasoningDurations[message.id],
        taskDurationMs = host.taskDurations[message.id],
        turnUsage = host.turnUsages[message.id],
        entryDelayMs = host.entryDelays[message.id]
    )
}
