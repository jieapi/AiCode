package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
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
    val assistants: List<StreamingAssistantMessage>,
    val last: StreamingAssistantMessage?,
    val typewriterRenderText: String,
    val typewriterReasoningText: String,
    val showStreaming: Boolean,
    val showReasoning: Boolean,
    val renderedItemCount: Int
)

/** 忙碌状态提示的当次组合快照。 */
internal class ChatTailState(
    val kind: TailKind,
    val thinkingLabel: String,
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
    var retainedAssistants by remember(state.session.sessionId) {
        mutableStateOf<List<StreamingAssistantMessage>>(emptyList())
    }
    // 后台列表尚未提交时继续承载原响应，不能拿更新更早到达的数据库快照撤走流式内容。
    val streamingAssistants = remember(
        retainedAssistants,
        state.run.streamingAssistant,
        renderedMessages,
        state.session.sessionId
    ) {
        reconcileStreamingAssistants(
            retainedAssistants,
            state.run.streamingAssistant,
            renderedMessages,
            state.session.sessionId
        )
    }
    SideEffect { retainedAssistants = streamingAssistants }
    LaunchedEffect(
        state.run.streamingAssistant,
        renderedMessages,
        state.session.sessionId,
        state.session.messagesReady,
        streamingAssistants
    ) {
        val assistant = state.run.streamingAssistant
        if (assistant != null && canAcknowledgeStreamingAssistant(
                assistant, streamingAssistants, renderedMessages, state.session.sessionId, state.session.messagesReady
            )
        ) {
            viewModel.acknowledgeRenderedAssistant(assistant.sessionId, assistant.messageId)
        }
    }
    val lastStreamingAssistant = streamingAssistants.lastOrNull()
    val displayStreamingText = lastStreamingAssistant?.content
    val displayStreamingReasoning = lastStreamingAssistant?.reasoning
    val showStreaming = streamingAssistants.any { it.content.hasVisibleContent() }
    val showReasoning = streamingAssistants.any { it.reasoning.hasVisibleContent() }
    val renderedItemCount = chatItemCount + 1 + streamingAssistants.sumOf {
        (if (it.content.hasVisibleContent()) 1 else 0) +
            (if (it.reasoning.hasVisibleContent()) 1 else 0)
    }

    // 打字机渲染进度：持有在 LazyColumn 之外，尾巴 item 滚出视口被 dispose 后进度不丢。
    val typewriter = rememberTypewriterStreamingText(
        text = displayStreamingText ?: "",
        active = lastStreamingAssistant?.settled == false,
        sessionKey = lastStreamingAssistant?.messageId,
    )
    // 思考过程同样走打字机：与回复文本共用同一速率自适应逻辑。
    // 正文开始输出或思考计时结束时，思考打字机立即收尾，
    // 避免思考还没打完、正文已开始导致两者叠着慢慢打。
    val typewriterReasoningText = rememberTypewriterStreamingText(
        text = displayStreamingReasoning ?: "",
        active = lastStreamingAssistant?.settled == false &&
            lastStreamingAssistant.reasoningEndMs == null && displayStreamingText.isNullOrEmpty(),
        sessionKey = lastStreamingAssistant?.messageId,
    ).text
    return StreamingTailState(
        assistants = streamingAssistants,
        last = lastStreamingAssistant,
        typewriterRenderText = typewriter.text,
        typewriterReasoningText = typewriterReasoningText,
        showStreaming = showStreaming,
        showReasoning = showReasoning,
        renderedItemCount = renderedItemCount
    )
}

/** 计算列表尾部的状态提示（思考/排队/压缩/重试/Key 切换）。 */
@Composable
internal fun rememberChatTailState(
    state: ChatPanelState,
    streaming: StreamingTailState,
    thinkingLabel: String
): ChatTailState {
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
    for (assistant in streaming.assistants) {
        if (assistant.reasoning.hasVisibleContent()) {
            item(key = "${assistant.messageId}#reasoning", contentType = REASONING_CONTENT_TYPE) {
                val reasoningLive = !assistant.settled && assistant.reasoningEndMs == null &&
                    assistant.content.isEmpty() && preparingTool == null
                ReasoningBubble(
                    text = if (assistant == streaming.last) streaming.typewriterReasoningText else assistant.reasoning,
                    cache = markdownCache,
                    showTimer = reasoningLive,
                    durationMs = assistant.reasoningEndMs?.let { end ->
                        assistant.reasoningStartMs?.let { end - it }
                    },
                    timerStartMs = assistant.reasoningStartMs,
                    preRendered = true,
                    streamingCacheKey = "${assistant.messageId}:reasoning",
                    sessionKey = assistant.messageId,
                    live = reasoningLive,
                    expandedOverride = expansion.reasoningExpansionOverrides[assistant.messageId],
                    defaultExpanded = autoExpandReasoning,
                    onExpandedChange = { expanded ->
                        expansion.setReasoningExpanded(assistant.messageId, expanded)
                        scrollFollow.onToolItemToggled()
                    },
                    scrollState = expansion.reasoningScrollStates.getOrPut(assistant.messageId) { newReasoningScrollState() },
                )
            }
        }
        if (assistant.content.hasVisibleContent()) {
            item(key = assistant.messageId, contentType = MessageRole.ASSISTANT.name) {
                StreamingBubble(
                    text = if (assistant == streaming.last) streaming.typewriterRenderText else assistant.content,
                    cache = markdownCache,
                    streamingCacheKey = "${assistant.messageId}:content",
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
        Column {
            when (tail.kind) {
                TailKind.THINKING -> ThinkingBubble(label = tail.thinkingLabel)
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
                ThinkingBubble(label = tail.thinkingLabel)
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
            if (appendedAtTail && message.role == MessageRole.TOOL) {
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
