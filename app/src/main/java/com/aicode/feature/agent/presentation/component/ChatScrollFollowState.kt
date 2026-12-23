package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.ChatMessagesState
import com.aicode.feature.agent.presentation.StreamingAssistantMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** 内容底部驱动校准的容差（px）：最后内容底部超出安全区超过该值才向下校准，避免亚像素抖动。 */
private const val AUTO_SCROLL_TOLERANCE_PX = 2

/** AI 收工后继续逐帧校准的时长（ms）：md 异步解析仍可能改高度，不能一停就收手。 */
private const val CALIBRATE_TAIL_MS = 1_200L

/**
 * 聊天列表的贴底跟随状态：跟随开关、手势/嵌套滚动识别、到底判定与锚点校准。
 *
 * 两个持久状态都必须 saveable：窄窗打开编辑器 / 终端 / Git / 设置都是全屏路由，聊天页整棵组合
 * 被 dispose。用普通 remember 的话返回时 positionedSession 归 null（当成换了会话重新贴底）、
 * followBottom 归 true（校准循环把恢复出的位置拉回底部），浏览历史的位置就丢了。
 */
internal class ChatScrollFollowState(
    val listState: LazyListState,
    val scope: CoroutineScope,
    private val followBottomState: MutableState<Boolean>,
    private val positionedSessionState: MutableState<String?>,
    val reservePx: State<Int>,
    val isBusy: State<Boolean>,
    val messagesReady: State<Boolean>,
    val messageCount: State<Int>,
    val renderedItemCount: State<Int>,
) {
    var followBottom: Boolean
        get() = followBottomState.value
        set(value) {
            followBottomState.value = value
        }

    var positionedSession: String?
        get() = positionedSessionState.value
        set(value) {
            positionedSessionState.value = value
        }

    var userScrollGesture by mutableStateOf(false)
    var pointerDown by mutableStateOf(false)
    var nestedFling by mutableStateOf(false)

    val userScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available.y != 0f) {
                userScrollGesture = true
                followBottom = false
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            nestedFling = true
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            nestedFling = false
            return Velocity.Zero
        }
    }

    // 列表还没测量（首帧、或消息未就绪期间 LazyColumn 未挂载）时 layoutInfo 为空、
    // canScrollForward 恒 false。此时不能判「在底部」——从别的页面返回的首帧会因此
    // 恢复跟随，把 listState 刚恢复出的滚动位置拉回底部。
    // 到底 = 最后内容底部停在安全区（悬浮层上沿）附近，而非视口底：
    // 判定更严格，避免用户拖走一小段后仍被判「在底部」而恢复跟随、立即被拉回。
    // reserve 经 State 读取：悬浮层高度变化后按新安全区计算，不会停在首帧的兜底留白上。
    val isAtBottom: State<Boolean> = derivedStateOf {
        val layout = listState.layoutInfo
        val lastVisible = layout.visibleItemsInfo.lastOrNull()
            ?: return@derivedStateOf false
        if (!listState.canScrollForward) return@derivedStateOf true
        val lastIndex = layout.totalItemsCount - 1
        val safeBottom = layout.viewportEndOffset - reservePx.value
        lastVisible.index >= lastIndex &&
            (lastVisible.offset + lastVisible.size) <= safeBottom + AUTO_SCROLL_TOLERANCE_PX
    }

    // 回底按钮的显示门槛：只用「不在底部」会让流式增长的那一两帧（校准循环还没把视口拉回）
    // 也算离底，按钮跟着闪。要求离底超过半个视口，用户真的翻上去看历史时才出现。
    // messagesReady / 消息为空 与 totalItemsCount 是同一枚硬币的两面：layoutInfo 是
    // 「最后一次布局 pass」的产物，LazyColumn 卸载（空会话 WelcomeState、加载占位）后不会自动
    // 清空——旧会话翻历史后切到空会话，残留布局会让按钮悬在新会话上。totalItemsCount 再拦截
    // 「新列表尚未按当前消息重测」（layout 开始前 layoutInfo 仍是旧会话的）那一帧。
    val isFarFromBottom: State<Boolean> = derivedStateOf {
        if (!messagesReady.value || messageCount.value == 0) return@derivedStateOf false
        if (!listState.canScrollForward) return@derivedStateOf false
        val layout = listState.layoutInfo
        val lastVisible = layout.visibleItemsInfo.lastOrNull()
            ?: return@derivedStateOf false
        if (layout.totalItemsCount != renderedItemCount.value) return@derivedStateOf false
        if (lastVisible.index < layout.totalItemsCount - 1) return@derivedStateOf true
        val safeBottom = layout.viewportEndOffset - reservePx.value
        (lastVisible.offset + lastVisible.size) - safeBottom > layout.viewportEndOffset / 2
    }

    /**
     * 贴底定位（发送消息、切换会话）：直接滚到锚点——scrollToItem 的目标 offset 使
     * 最后一项底部恰好停在悬浮层上方（contentPadding 预留 reserve，滚到该位置即列表
     * 可滚的最底部，无需依赖动画与逐步对齐）。
     */
    suspend fun snapToBottom() {
        val lastIndex = listState.layoutInfo.totalItemsCount - 1
        if (lastIndex >= 0) {
            // 滚到列表可滚最底部：scrollToItem 的 offset 会被 clamp 到 maxScroll，
            // 最后一项底部恰好停在 contentPadding 底部（= 悬浮层上沿预留），无需手算项高度。
            listState.scrollToItem(lastIndex, Int.MAX_VALUE)
        }
    }

    /**
     * 锚点式常驻校准：锚点 = 最后内容底部恰好停在悬浮层（输入框）上沿。
     * 每帧检查最后可见项：最后内容被增长推下（底部超安全区）或有内容被推出视口下方
     * （最后可见项不是最后一项，即跟丢）时，滚回锚点；md 异步解析的高度跳变也会在
     * 下一帧被检测到，不存在信号与渲染错位。
     * 只向下校准：内容变矮（流式结束、折叠）时保持当前位置，避免「往回滚」与拉锯。
     */
    suspend fun calibrateToAnchor() {
        // 无向下滚动空间（内容不满屏或已滚到锚点）：最后内容必然在安全区上方，无需校准。
        if (followBottom && !pointerDown && !userScrollGesture && !nestedFling && listState.canScrollForward) {
            val layout = listState.layoutInfo
            val lastIndex = layout.totalItemsCount - 1
            if (lastIndex >= 0) {
                val lastVisible = layout.visibleItemsInfo.lastOrNull()
                val safeBottom = layout.viewportEndOffset - reservePx.value
                // 最后一项被推出视口下方（跟丢）或最后内容底部越过安全区：滚回锚点。
                // 用户在别处浏览时 followBottom 已为 false，不会走到这里。
                val lost = lastVisible == null || lastVisible.index < lastIndex
                val pushedDown = lastVisible != null &&
                    lastVisible.offset + lastVisible.size > safeBottom + AUTO_SCROLL_TOLERANCE_PX
                if (lost || pushedDown) listState.scrollToItem(lastIndex, Int.MAX_VALUE)
            }
        }
    }

    /**
     * 展开/收起一条 item（工具卡片、工具分组头）之后**不做任何主动滚动**：就地展开、就地收起，
     * 视口一动不动；只暂停贴底跟随（用户滚回底部时由 [isAtBottom] 监测自动恢复）。
     */
    fun onToolItemToggled() {
        followBottom = false
        userScrollGesture = true
    }
}

@Composable
internal fun rememberChatScrollFollowState(
    listState: LazyListState,
    scope: CoroutineScope,
    inputBarReservePx: Int,
    isBusy: Boolean,
    messagesReady: Boolean,
    messageCount: Int,
    renderedItemCount: Int,
): ChatScrollFollowState {
    val followBottom = rememberSaveable { mutableStateOf(true) }
    val positionedSession = rememberSaveable { mutableStateOf<String?>(null) }
    val reservePx = rememberUpdatedState(inputBarReservePx)
    val busy = rememberUpdatedState(isBusy)
    val ready = rememberUpdatedState(messagesReady)
    val count = rememberUpdatedState(messageCount)
    val rendered = rememberUpdatedState(renderedItemCount)
    return remember(listState, scope) {
        ChatScrollFollowState(
            listState = listState,
            scope = scope,
            followBottomState = followBottom,
            positionedSessionState = positionedSession,
            reservePx = reservePx,
            isBusy = busy,
            messagesReady = ready,
            messageCount = count,
            renderedItemCount = rendered,
        )
    }
}

/**
 * [ChatScrollFollowState] 的副作用入口：手势收尾、拖拽跟随、到底监测、锚点校准与会话切换定位。
 * 与状态一起在聊天页组合体内调用一次。
 */
@Composable
internal fun ChatScrollFollowEffect(
    state: ChatScrollFollowState,
    latestIsAtBottom: State<Boolean>,
    messagesReady: Boolean,
    streamingAssistant: StateFlow<StreamingAssistantMessage?>,
    currentSessionId: String?,
    pendingScroll: Pair<String, String>?,
    chatItems: List<ChatRenderItem>,
    messagesState: ChatMessagesState,
    viewModel: AIAgentViewModel,
) {
    val listState = state.listState

    LaunchedEffect(state.pointerDown, state.userScrollGesture, state.nestedFling, listState.isScrollInProgress) {
        if (!state.pointerDown && state.userScrollGesture && !state.nestedFling && !listState.isScrollInProgress) {
            delay(150)
            state.userScrollGesture = false
            state.followBottom = state.isAtBottom.value
        }
    }

    // 用户开始拖拽：停止跟随。松手时若已到底则恢复跟随。
    // 额外：流式输出时内容持续增长，用户可能松手后又被「顶」离底部——
    // 用 snapshotFlow { isAtBottom } 持续监测，只要滑到底部就恢复跟随，
    // 满足「流式中滚到底部自动继续跟随」。
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> state.followBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    // 松手后延迟判定是否恢复跟随：等惯性滚动稳定，
                    // 避免「松手在底部但惯性上滑」被立即拉回。
                    state.scope.launch {
                        delay(150)
                        if (!state.pointerDown && !state.userScrollGesture && !state.nestedFling && !listState.isScrollInProgress) {
                            state.followBottom = latestIsAtBottom.value
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            latestIsAtBottom.value && !state.pointerDown && !state.userScrollGesture && !state.nestedFling &&
                !listState.isScrollInProgress
        }.collect { atBottom ->
            if (atBottom) state.followBottom = true
        }
    }

    // 只在「跟随中且内容可能还在动」时逐帧校准。原来是无条件 while(true)，followBottom
    // 为 false 也只 continue、帧回调照旧注册，等于让主线程全程每帧醒一次（空闲也在耗电）。
    LaunchedEffect(listState, messagesReady) {
        if (!messagesReady) return@LaunchedEffect
        snapshotFlow { state.followBottom && (state.isBusy.value || listState.isScrollInProgress) }
            .collectLatest { active ->
                if (active) {
                    while (true) {
                        withFrameNanos { }
                        state.calibrateToAnchor()
                    }
                } else {
                    // 收工那一刻内容未必已稳定（md 异步解析往往落在后面），再兜一小段再收手。
                    val deadline = System.nanoTime() + CALIBRATE_TAIL_MS * 1_000_000L
                    while (System.nanoTime() < deadline) {
                        withFrameNanos { }
                        state.calibrateToAnchor()
                    }
                }
            }
    }

    // 内容变化信号旁路：文本/思考/消息条数变化时立即校准一次，不等下一帧——
    // 与常驻校准循环互为补充，覆盖「无动画帧」的间隙，杜绝跟丢窗口。
    // 长度从流上直接读：这个效果只认「变长了没有」，不需要面板跟着每个 delta 重组。
    LaunchedEffect(listState, messagesReady, streamingAssistant) {
        if (!messagesReady) return@LaunchedEffect
        merge(
            streamingAssistant
                .map { Triple(it?.content?.length, it?.reasoning?.length, 0) }
                .distinctUntilChanged(),
            snapshotFlow { Triple(0, 0, state.messageCount.value) }.distinctUntilChanged()
        ).collect { state.calibrateToAnchor() }
    }

    // 切换会话 / 打开搜索命中：优先定位到目标消息，否则贴底并恢复跟随。
    LaunchedEffect(currentSessionId, messagesReady, pendingScroll, chatItems) {
        if (!messagesReady) return@LaunchedEffect
        val pending = pendingScroll
        if (pending != null && pending.first == currentSessionId) {
            val index = findChatMessageIndex(chatItems, pending.second)
            if (index >= 0) {
                // 等一帧让 LazyColumn 按新会话完成重组，再瞬移到目标消息。
                withFrameNanos { }
                state.followBottom = false
                listState.scrollToItem(index)
                state.positionedSession = currentSessionId
                viewModel.consumePendingScroll()
            } else if (!messagesState.hasMore) {
                // 全部消息已加载仍找不到（消息可能已被删除）：放弃，避免卡在待定位态。
                viewModel.consumePendingScroll()
            }
            return@LaunchedEffect
        }
        if (state.positionedSession != currentSessionId) {
            // 等一帧让 LazyColumn 按新会话完成重组，再滚到锚点（maxScroll）。
            withFrameNanos { }
            state.snapToBottom()
            state.positionedSession = currentSessionId
            state.followBottom = true
        }
    }
}

/** 把贴底跟随的手势/嵌套滚动识别挂到消息列表上。 */
internal fun Modifier.chatScrollFollowGestures(state: ChatScrollFollowState): Modifier =
    nestedScroll(state.userScrollConnection)
        .pointerInput(state.listState) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                state.pointerDown = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed })
                } finally {
                    state.pointerDown = false
                }
            }
        }
