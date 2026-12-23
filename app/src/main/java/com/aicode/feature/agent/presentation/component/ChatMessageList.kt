package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import com.aicode.core.theme.Motion
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.ui.MarkdownRenderCache
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.model.UserMessageAnchor
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.ChatMessagesState
import com.aicode.feature.agent.presentation.KeySwitchState
import com.aicode.feature.agent.presentation.RetryState
import com.aicode.feature.agent.presentation.StreamingAssistantMessage
import com.aicode.feature.agent.presentation.component.chatitem.ChatItemHost
import com.aicode.feature.agent.presentation.component.chatitem.RenderChatItem
import com.aicode.feature.agent.presentation.hasVisibleContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * 流式尾部状态，用于 [when] 分支分发。
 *
 * 早先用 [androidx.compose.animation.Crossfade] 做淡入，但 Crossfade 按 targetState
 * 缓存 content 子组合——流式期间 targetState 一直不变，文本增长时不会重新调用 content，
 * 导致 [StreamingBubble] 收不到后续文本、停在首句。故改用枚举 + 直接 [when] 分发。
 */
internal enum class TailKind { THINKING, QUEUED, COMPACTING, RETRYING, KEY_SWITCHED, NONE }

internal fun shouldShowToolPreparation(
    preparingTool: String?,
    isBusy: Boolean,
    isCompacting: Boolean,
    awaitingUserInput: Boolean,
): Boolean = preparingTool != null && isBusy && !isCompacting && !awaitingUserInput

internal fun reconcileStreamingAssistants(
    previous: List<StreamingAssistantMessage>,
    current: StreamingAssistantMessage?,
    renderedMessages: List<AgentUIMessage>,
    sessionId: String?,
): List<StreamingAssistantMessage> {
    if (current == null || current.sessionId != sessionId) return emptyList()
    val renderedIds = renderedMessages.mapTo(HashSet()) { it.id }
    val pending = previous.filter {
        it.sessionId == sessionId && it.messageId !in renderedIds
    }.associateTo(LinkedHashMap()) {
        it.messageId to if (it.messageId == current.messageId) it else it.copy(settled = true)
    }
    if (current.messageId !in renderedIds) pending[current.messageId] = current
    return pending.values.toList()
}

internal fun canAcknowledgeStreamingAssistant(
    current: StreamingAssistantMessage?,
    previous: List<StreamingAssistantMessage>,
    renderedMessages: List<AgentUIMessage>,
    sessionId: String?,
    messagesReady: Boolean,
): Boolean {
    if (!messagesReady || current == null || current.sessionId != sessionId ||
        !current.settled || !current.persisted) return false
    val renderedIds = renderedMessages.mapTo(HashSet()) { it.id }
    if (previous.any { it.sessionId == sessionId && it.messageId != current.messageId && it.messageId !in renderedIds }) {
        return false
    }
    return current.messageId in renderedIds ||
        (!current.content.hasVisibleContent() && !current.reasoning.hasVisibleContent())
}

/** 连续新消息的入场错开间隔（ms）与总上限：一次插入很多卡片时不能让最后一张等好几秒。 */
private const val MESSAGE_ENTRY_STAGGER_MS = 90L
private const val MESSAGE_ENTRY_MAX_STAGGER_MS = 360L

/** 尾部状态切换时的上浮幅度：比消息入场小，只提示「换了一种状态」。 */
private val TailEntryRise = 4.dp

/** 播放入场的消息类型：用户发送与助手落库的新消息，以及工具卡片。 */
private val MESSAGE_ENTRY_ROLES = setOf(MessageRole.USER, MessageRole.ASSISTANT, MessageRole.TOOL)

/** 消息条数超过此值后，渲染项列表改在后台线程重建。 */
private const val ASYNC_CHAT_ITEMS_THRESHOLD = 120

private class AsyncChatItems(
    val sessionId: String?,
    val messages: List<AgentUIMessage>,
    val items: List<ChatRenderItem>,
)

/** 聊天列表当次组合需要的渲染项与派生元数据。 */
internal class ChatRenderItemsState(
    val chatItems: List<ChatRenderItem>,
    val renderedMessages: List<AgentUIMessage>
)

/** 消息级派生数据：任务耗时、轮次用量、可操作消息与工具卡片入场延迟。 */
internal class ChatMessageMetaState(
    val taskDurations: Map<String, Long>,
    val turnUsages: Map<String, TurnUsage>,
    val actionableMessageIds: Set<String>,
    val entryDelays: Map<String, Long>
)

/** 流式尾部（思考/正文气泡）的当次组合快照。 */
internal class StreamingTailState(
    val slots: List<StreamingAssistantSlot>,
    val last: StreamingAssistantSlot?,
    /** 最后一条流式回复的打字进度，只在渲染它的列表项里读取。 */
    val typewriterRenderText: State<String>,
    val typewriterReasoningText: State<String>,
    val showStreaming: Boolean,
    val showReasoning: Boolean,
    val renderedItemCount: Int
)

/**
 * 尾部流式条目的结构信息：条目增减、可见性或收尾状态变化时才更新，不含逐字增长的文字。
 * 仍在流式的最后一条条目里正文与思考为空串，其文字由打字机在列表项里提供。
 */
internal data class StreamingAssistantSlot(
    val messageId: String,
    val contentVisible: Boolean,
    val reasoningVisible: Boolean,
    val contentEmpty: Boolean,
    val settled: Boolean,
    val reasoningStartMs: Long?,
    val reasoningEndMs: Long?,
    val content: String,
    val reasoning: String
)

/** 流式尾部的结构快照；与 [StreamingAssistantSlot] 一样不随每个 delta 变化。 */
internal data class StreamingTailStructure(
    val slots: List<StreamingAssistantSlot>,
    val showStreaming: Boolean,
    val showReasoning: Boolean
) {
    companion object {
        val EMPTY = StreamingTailStructure(slots = emptyList(), showStreaming = false, showReasoning = false)
    }
}

private fun StreamingAssistantMessage.toSlot(): StreamingAssistantSlot {
    val live = !settled
    return StreamingAssistantSlot(
        messageId = messageId,
        contentVisible = content.hasVisibleContent(),
        reasoningVisible = reasoning.hasVisibleContent(),
        contentEmpty = content.isEmpty(),
        settled = settled,
        reasoningStartMs = reasoningStartMs,
        reasoningEndMs = reasoningEndMs,
        content = if (live) "" else content,
        reasoning = if (live && reasoningEndMs == null) "" else reasoning,
    )
}

/** 忙碌状态提示的当次组合快照。 */
internal class ChatTailState(
    val kind: TailKind,
    /** 当前忙碌场景的文案；工具实时输出期间可能变化，只在状态提示项里读取。 */
    val thinkingLabel: State<String>,
    val requestsAhead: Int,
    val retry: RetryState?,
    val keySwitch: KeySwitchState?,
    val showToolPreparation: Boolean
)

/** 右侧消息导航条的标记与当前选中轮次。 */
internal class ChatNavigationState(
    val markers: List<ChatNavigationMarker>,
    val currentIndex: Int
)

/** 按展开覆盖与轮次 key 构建渲染项；长会话超过阈值后改在后台线程重建。 */
@Composable
internal fun rememberChatRenderItems(
    messages: List<AgentUIMessage>,
    messagesReady: Boolean,
    currentSessionId: String?,
    isBusy: Boolean,
    expansion: ChatExpansionState,
    toolOverrides: Map<String, Boolean>,
    turnOverrides: Map<String, Boolean>
): ChatRenderItemsState {
    // 拆块 + 工具分组：超长助手消息展开成多条有界 item（单条滚动轴、外观连续），
    // 连续的工具调用折成一个「N 次工具调用」分组；chatItems 的顺序即 LazyColumn item 顺序。
    // 末轮且 agent 忙 = 当前正在跑的那一轮：它的折叠头默认展开（显示「执行中」），收工后自动收起。
    val turnKeyHistory = remember(currentSessionId) {
        currentSessionId?.let { expansion.turnMessageKeys.getOrPut(it) { mutableMapOf() } }
            ?: mutableMapOf()
    }
    val stableTurnKeys = remember(messages, currentSessionId, messagesReady) {
        if (messagesReady) {
            reconcileTurnKeys(messages, turnKeyHistory, currentSessionId)
        } else {
            emptyMap()
        }
    }
    SideEffect { turnKeyHistory.putAll(stableTurnKeys) }
    val activeTurnKey = if (isBusy) messages.lastOrNull()?.let { stableTurnKeys[it.id] } else null
    // 长会话里重建整张列表要遍历全部消息（拆轮、分组、拆块），在主线程上做会卡住每次落库与补载历史。
    // 超过阈值后改在后台算，算完前继续显示上一版（LazyColumn 与它的条数一直自洽）；
    // 切换会话后的首版仍同步算，避免短暂显示上一个会话的内容。
    val chatItemsKey = remember(messages, toolOverrides, turnOverrides, activeTurnKey, currentSessionId, stableTurnKeys) { Any() }
    val buildItems = {
        flattenChatProcesses(buildChatItems(
            messages = messages,
            groupOverrides = toolOverrides,
            turnOverrides = turnOverrides,
            activeTurnKey = activeTurnKey,
            sessionId = currentSessionId,
            turnKeys = stableTurnKeys,
        ))
    }
    val useAsyncItems = messages.size > ASYNC_CHAT_ITEMS_THRESHOLD
    var asyncItems by remember { mutableStateOf<AsyncChatItems?>(null) }
    LaunchedEffect(chatItemsKey, useAsyncItems) {
        if (!useAsyncItems) return@LaunchedEffect
        val sessionId = currentSessionId
        val built = withContext(Dispatchers.Default) { buildItems() }
        asyncItems = AsyncChatItems(sessionId, messages, built)
    }
    val readyAsyncItems = asyncItems?.takeIf { useAsyncItems && it.sessionId == currentSessionId }
    val chatItems = readyAsyncItems?.items ?: remember(chatItemsKey) { buildItems() }
    val renderedMessages = readyAsyncItems?.messages ?: messages
    return ChatRenderItemsState(chatItems = chatItems, renderedMessages = renderedMessages)
}

/** 从消息列表派生耗时、用量、可操作消息与工具卡片入场延迟。 */
@Composable
internal fun rememberChatMessageMeta(
    messages: List<AgentUIMessage>,
    isBusy: Boolean,
    currentSessionId: String?
): ChatMessageMetaState {
    // 工具卡片入场调度：只排本次浏览期间新追加到尾部的 TOOL 消息，逐个错开淡入。
    // 换会话时调度器重建，新会话的存量消息不入场。
    val entryScheduler = remember(currentSessionId) { MessageEntryScheduler() }
    val entryDelays = remember(messages, entryScheduler) { entryScheduler.schedule(messages) }
    // 每轮任务的总耗时（用户发送 → 本轮 AI 收工）与 token 合计，都只挂在轮末助手气泡下方
    val taskDurations = remember(messages, isBusy) {
        computeTaskDurations(messages, lastTurnFinished = !isBusy)
    }
    val turnUsages = remember(messages, isBusy) {
        computeTurnUsage(messages, lastTurnFinished = !isBusy)
    }
    // 方案 A：每轮正常收尾的最终回复（包括历史所有轮次的回复）均挂操作行（复制/更多），
    // 彻底解决依赖内存集合导致重启 App 后历史消息丢失操作按钮的 Bug。
    // 仅在最新一轮正在生成（isBusy == true）时暂不挂出，避免生成中途按钮乱跳。
    val actionableMessageIds = remember(messages, isBusy) {
        val (leading, turns) = splitChatTurns(messages)
        val ids = mutableSetOf<String>()
        leading.filter { it.rendersActionRow() }.forEach { ids += it.id }
        for (i in turns.indices) {
            val turn = turns[i]
            val isLastTurn = i == turns.lastIndex
            val turnFinished = !isLastTurn || !isBusy
            if (turnFinished) {
                val resultMsg = turn.messages.lastOrNull { it.isResultCandidate() && it.rendersActionRow() }
                    ?: turn.messages.lastOrNull { it.rendersActionRow() }
                if (resultMsg != null) {
                    ids += resultMsg.id
                }
            }
        }
        ids
    }
    return ChatMessageMetaState(
        taskDurations = taskDurations,
        turnUsages = turnUsages,
        actionableMessageIds = actionableMessageIds,
        entryDelays = entryDelays
    )
}

/** 保留上一条未落库的流式响应，并在数据库快照尚未提交时继续承载原响应。 */
@Composable
internal fun rememberStreamingTail(
    viewModel: AIAgentViewModel,
    state: ChatPanelState,
    renderedMessages: List<AgentUIMessage>,
    chatItemCount: Int
): StreamingTailState {
    val sessionId = state.session.sessionId
    val messagesReady = state.session.messagesReady
    // 流式尾部拆成「结构」与「文字」两部分：条目的增减、可见性与收尾状态进入组合，
    // 只在这些状态翻转时变化；逐字增长的正文 / 思考与打字进度只在下方协程和列表项里读取。
    // 模型每个 delta 都会发射一次，若在面板作用域里取值，整个聊天面板会跟着每秒重组几十次，
    // 所有可见消息项都跟着重跑。
    var structure by remember(sessionId) { mutableStateOf(StreamingTailStructure.EMPTY) }
    // 交棒判定需要上一轮各条目的全文，完整列表只在协程里维护，不进入组合。
    val retained = remember(sessionId) { mutableListOf<StreamingAssistantMessage>() }
    val liveReasoning = remember(sessionId) { mutableStateOf("") }
    val liveContent = remember(sessionId) { mutableStateOf("") }
    LaunchedEffect(state.run.streamingAssistant, sessionId, renderedMessages, messagesReady) {
        state.run.streamingAssistant.collect { current ->
            val reconciled = reconcileStreamingAssistants(retained, current, renderedMessages, sessionId)
            retained.clear()
            retained.addAll(reconciled)
            // 保留多条未落库回复时，尾部打字机只跟最后一条。
            val last = reconciled.lastOrNull()
            liveReasoning.value = last?.reasoning.orEmpty()
            liveContent.value = last?.content.orEmpty()
            val next = StreamingTailStructure(
                slots = reconciled.map { it.toSlot() },
                showStreaming = reconciled.any { it.content.hasVisibleContent() },
                showReasoning = reconciled.any { it.reasoning.hasVisibleContent() }
            )
            if (next != structure) structure = next
            if (current != null && canAcknowledgeStreamingAssistant(
                    current, reconciled, renderedMessages, sessionId, messagesReady
                )
            ) {
                viewModel.acknowledgeRenderedAssistant(current.sessionId, current.messageId)
            }
        }
    }
    val current = structure
    val last = current.slots.lastOrNull()

    // 打字机渲染进度：持有在 LazyColumn 之外，尾巴 item 滚出视口被 dispose 后进度不丢。
    val typewriter = rememberTypewriterStreamingText(
        text = liveContent,
        active = last != null && !last.settled,
        sessionKey = last?.messageId,
    )
    // 思考过程同样走打字机：与回复文本共用同一速率自适应逻辑。
    // 正文开始输出或思考计时结束时，思考打字机立即收尾，
    // 避免思考还没打完、正文已开始导致两者叠着慢慢打。
    val typewriterReasoning = rememberTypewriterStreamingText(
        text = liveReasoning,
        active = last != null && !last.settled && last.reasoningEndMs == null && last.contentEmpty,
        sessionKey = last?.messageId,
    )
    return StreamingTailState(
        slots = current.slots,
        last = last,
        typewriterRenderText = typewriter.text,
        typewriterReasoningText = typewriterReasoning.text,
        showStreaming = current.showStreaming,
        showReasoning = current.showReasoning,
        renderedItemCount = chatItemCount + 1 + current.slots.sumOf {
            (if (it.contentVisible) 1 else 0) + (if (it.reasoningVisible) 1 else 0)
        }
    )
}

/** 计算列表尾部的状态提示（思考/排队/压缩/重试/Key 切换）。 */
@Composable
internal fun rememberChatTailState(
    state: ChatPanelState,
    streaming: StreamingTailState
): ChatTailState {
    val context = LocalContext.current
    // 文案跟随运行中的工具（含流式参数）变化：在协程里从流取值并只在字符串变化时写入 State，
    // 面板作用域不订阅工具的每次进度；读取发生在状态提示项里。
    val thinkingLabel = produceState(
        initialValue = context.getString(R.string.chat_status_thinking),
        state.run.runningTool,
        state.run.pluginThinkingLabel,
        state.run.preparingTool
    ) {
        val pluginLabel = state.run.pluginThinkingLabel
        val preparing = state.run.preparingTool
        state.run.runningTool.collect { tools ->
            val activeTool = tools.lastOrNull()?.takeIf { it.toolName.isNotBlank() }
            value = pluginLabel
                ?: activeTool?.let { context.getString(toolRunningLabelRes(it.toolName, it.toolArgs)) }
                ?: preparing?.let { context.getString(toolRunningLabelRes(it)) }
                ?: context.getString(R.string.chat_status_thinking)
        }
    }
    // 忙碌状态指示器：在没有正文/思考流式输出、未在压缩、未被权限弹窗或询问挂起时展示。
    // 工具正在执行或模型正在准备工具时，文案会由 thinkingLabel 动态呈现为对应场景（如「正在读取文件」）；
    // 既无流式又无具体工具时兜底显示「正在思考」。
    val showToolPreparation = shouldShowToolPreparation(
        preparingTool = state.run.preparingTool,
        isBusy = state.run.isBusy,
        isCompacting = state.run.isCompacting,
        awaitingUserInput = state.run.pendingPermission != null || state.run.hasPendingUserQuestion,
    )
    val showThinking = !streaming.showReasoning && !streaming.showStreaming && !state.run.isCompacting &&
        (state.run.isBusy || state.run.pluginThinkingLabel != null) &&
        state.run.pendingPermission == null && !state.run.hasPendingUserQuestion
    val showQueued = state.run.requestQueueState != null && state.run.isBusy && !state.run.isCompacting &&
        !streaming.showStreaming && !streaming.showReasoning
    val showRetrying = state.run.retryState != null && state.run.isBusy && !state.run.isCompacting &&
        !streaming.showStreaming && !streaming.showReasoning
    val showKeySwitched = state.run.keySwitchState != null && state.run.isBusy && !state.run.isCompacting &&
        !streaming.showStreaming && !streaming.showReasoning
    val kind = when {
        state.run.isCompacting -> TailKind.COMPACTING
        showQueued -> TailKind.QUEUED
        showKeySwitched -> TailKind.KEY_SWITCHED
        showRetrying -> TailKind.RETRYING
        showThinking -> TailKind.THINKING
        else -> TailKind.NONE
    }
    return ChatTailState(
        kind = kind,
        thinkingLabel = thinkingLabel,
        requestsAhead = state.run.requestQueueState?.requestsAhead ?: 1,
        retry = state.run.retryState,
        keySwitch = state.run.keySwitchState,
        showToolPreparation = showToolPreparation
    )
}

/** 右侧消息导航条：用库里的全量用户消息（不是当前分页），刚打开会话就能覆盖全部轮次。 */
@Composable
internal fun rememberChatNavigation(
    anchors: List<UserMessageAnchor>,
    chatItems: List<ChatRenderItem>,
    listState: LazyListState
): ChatNavigationState {
    val markers = remember(anchors) {
        anchors.map { anchor ->
            ChatNavigationMarker(
                messageId = anchor.id,
                timestamp = anchor.timestamp,
                preview = navigationMarkerPreview(anchor.content),
            )
        }
    }
    // 当前读到的那一轮 = 首个可见项之前最近的一条用户消息；只用于高亮与轮盘初始选中项。
    val currentIndex by remember(chatItems, listState, markers) {
        derivedStateOf {
            val lastVisibleIndex = listState.firstVisibleItemIndex.coerceAtMost(chatItems.lastIndex)
            var currentId: String? = null
            for (index in lastVisibleIndex downTo 0) {
                val item = chatItems[index]
                if (item.contentType == MessageRole.USER.name) {
                    currentId = item.message.id
                    break
                }
            }
            markers.indexOfFirst { it.messageId == currentId }.takeIf { it >= 0 } ?: 0
        }
    }
    return ChatNavigationState(markers = markers, currentIndex = currentIndex)
}

/**
 * 顶部快到头时加载更多历史。绝不能把 firstVisibleItemIndex 作为组合期读取的 effect key：
 * fling 中 index 每跨一个 item 就变一次，会让整个聊天页随之重组、连带全部可见 item 重组，
 * 是快速滚动掉帧（进而 fling 补偿跳变、抽搐）的主要放大器。改为在协程内用 snapshotFlow 观察 index。
 * 触发信号里带上分页上限：消息按条数分页，一轮长过程折叠后整页补载可能一个可见项都不增加，
 * index 不再变化；只监听 index 会卡在这里，要用户上下晃动才能再触发一页。
 * 上限纳入信号后，每页补载完成都会重新判断，仍在顶部就连续补载。
 */
@Composable
internal fun ChatLoadMoreEffect(
    listState: LazyListState,
    messagesState: ChatMessagesState,
    messagesReady: Boolean,
    viewModel: AIAgentViewModel
) {
    val latestMessagesState = rememberUpdatedState(messagesState)
    LaunchedEffect(listState, messagesReady) {
        if (!messagesReady) return@LaunchedEffect
        snapshotFlow {
            val ms = latestMessagesState.value
            Triple(listState.firstVisibleItemIndex <= 3 && ms.hasMore && !ms.isLoadingMore, ms.sessionId, ms.limit)
        }
            .distinctUntilChanged()
            .collect { (shouldLoad, _, _) ->
                if (shouldLoad) viewModel.loadMoreMessages()
            }
    }
}

/** 把渲染项、流式气泡与尾部状态提示填进 LazyColumn。 */
internal fun LazyListScope.chatMessageItems(
    chatItems: List<ChatRenderItem>,
    chatItemHost: ChatItemHost,
    streaming: StreamingTailState,
    markdownCache: MarkdownRenderCache,
    expansion: ChatExpansionState,
    autoExpandReasoning: Boolean,
    preparingTool: String?,
    scrollFollow: ChatScrollFollowState,
    tail: ChatTailState
) {
    itemsIndexed(chatItems, key = { _, item -> item.key }, contentType = { _, item -> item.contentType }) { _, item ->
        RenderChatItem(item, chatItemHost)
    }
    for (slot in streaming.slots) {
        if (slot.reasoningVisible) {
            item(key = "${slot.messageId}#reasoning", contentType = REASONING_CONTENT_TYPE) {
                val reasoningLive = !slot.settled && slot.reasoningEndMs == null &&
                    slot.contentEmpty && preparingTool == null
                ReasoningBubble(
                    text = if (slot == streaming.last) streaming.typewriterReasoningText.value else slot.reasoning,
                    cache = markdownCache,
                    showTimer = reasoningLive,
                    durationMs = slot.reasoningEndMs?.let { end ->
                        slot.reasoningStartMs?.let { end - it }
                    },
                    timerStartMs = slot.reasoningStartMs,
                    preRendered = true,
                    streamingCacheKey = "${slot.messageId}:reasoning",
                    sessionKey = slot.messageId,
                    live = reasoningLive,
                    expandedOverride = expansion.reasoningExpansionOverrides[slot.messageId],
                    defaultExpanded = autoExpandReasoning,
                    onExpandedChange = { expanded ->
                        expansion.setReasoningExpanded(slot.messageId, expanded)
                        scrollFollow.onToolItemToggled()
                    },
                    scrollState = expansion.reasoningScrollStates.getOrPut(slot.messageId) { newReasoningScrollState() },
                )
            }
        }
        if (slot.contentVisible) {
            item(key = slot.messageId, contentType = MessageRole.ASSISTANT.name) {
                StreamingBubble(
                    text = if (slot == streaming.last) streaming.typewriterRenderText.value else slot.content,
                    cache = markdownCache,
                    streamingCacheKey = "${slot.messageId}:content",
                )
            }
        }
    }
    // 状态提示单独承载，不与交接前后的思考共用列表锚点。
    // key 必须带 tailKind：固定 key + 固定 contentType 时，Compose 会把这一个
    // item 当成「没变」而复用旧的测量结果。上下文超限触发自动压缩恢复时，
    // 流式思考项的 messageId 会被换新（StreamingAssistantStore 单槽位覆盖），
    // 旧思考项消失、新项在它位置插入，此时沿用旧测量会把这条状态提示永久卡在
    // 列表底部，后续工具调用与思考都跑到它上方，直到页面重建才恢复。
    // 把 tailKind 编进 key/contentType，状态一变就重建该节点，避免错误复用。
    item(key = "__active__:${tail.kind}", contentType = "tail:${tail.kind}") {
        // 状态切换会重建本节点，这里给新状态一个短淡入；进度只在 graphicsLayer 里读取。
        val entry = remember { Animatable(0f) }
        val animate = chatAnimationsEnabled()
        LaunchedEffect(entry) {
            if (animate) entry.animateTo(1f, tween(Motion.DURATION_SHORT_MS)) else entry.snapTo(1f)
        }
        Column(
            modifier = Modifier.graphicsLayer {
                alpha = entry.value
                translationY = (1f - entry.value) * TailEntryRise.toPx()
            }
        ) {
            when (tail.kind) {
                TailKind.THINKING -> ThinkingBubble(label = tail.thinkingLabel.value)
                TailKind.QUEUED -> ThinkingBubble(
                    label = stringResource(R.string.chat_status_request_queued, tail.requestsAhead)
                )
                TailKind.COMPACTING -> CompactionProgressBubble()
                TailKind.RETRYING -> {
                    val rs = tail.retry
                    if (rs != null) RetryingBubble(rs.attempt, rs.maxRetries, rs.error) else Box(Modifier)
                }
                TailKind.KEY_SWITCHED -> {
                    val ks = tail.keySwitch
                    if (ks != null) KeySwitchedBubble(ks.newIndex, ks.total) else Box(Modifier)
                }
                TailKind.NONE -> Box(Modifier)
            }
            // 工具参数仍在生成时，保留的思考或正文不能遮掉进度反馈。
            if (tail.showToolPreparation && tail.kind == TailKind.NONE) {
                ThinkingBubble(label = tail.thinkingLabel.value)
            }
        }
    }
}

/**
 * 工具卡片入场动画的调度器：决定哪些消息该播入场、以及各自错开多久。
 *
 * 判据是「本调度器存续期间新追加到尾部」，而不是「timestamp 距今 N 秒内」——
 * 后者在切页返回时会把仍在时间窗内的那批消息再判成新消息，动画重播一遍。
 * 首次调用时列表里已有的消息一律记为存量；向上翻页加载进来的历史比已见最大时间戳更旧，
 * 同样不入场。会话切换时整个调度器重建，新会话的存量消息也不入场。
 */
private class MessageEntryScheduler {
    private val seen = mutableSetOf<String>()
    private val delays = mutableMapOf<String, Long>()
    private var initialized = false
    private var maxSeenTimestamp = Long.MIN_VALUE

    /** 返回「消息 id → 入场延迟（ms）」；不在表内的消息直接显示。 */
    fun schedule(messages: List<AgentUIMessage>): Map<String, Long> {
        if (!initialized) {
            initialized = true
            messages.forEach { seen += it.id }
            maxSeenTimestamp = messages.maxOfOrNull { it.timestamp } ?: Long.MIN_VALUE
            return emptyMap()
        }
        var consecutive = 0
        for (message in messages) {
            if (message.id in seen) {
                consecutive = 0
                continue
            }
            seen += message.id
            val appendedAtTail = message.timestamp >= maxSeenTimestamp
            maxSeenTimestamp = maxOf(maxSeenTimestamp, message.timestamp)
            if (appendedAtTail && message.role in MESSAGE_ENTRY_ROLES) {
                delays[message.id] = (consecutive * MESSAGE_ENTRY_STAGGER_MS)
                    .coerceAtMost(MESSAGE_ENTRY_MAX_STAGGER_MS)
                consecutive++
            } else {
                consecutive = 0
            }
        }
        return delays.toMap()
    }
}
