package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.ImageViewerHost
import com.aicode.core.ui.LocalImageViewer
import com.aicode.core.ui.LocalMarkdownImageTransformer
import com.aicode.core.ui.MarkdownImageTransformer
import com.aicode.core.ui.MarkdownRenderCache
import com.aicode.core.ui.readableContentMaxWidth
import com.aicode.core.ui.rememberImageViewerState
import com.aicode.core.ui.rememberViewerDecodeSpec
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.component.chatitem.ChatItemHost
import com.aicode.feature.execution.domain.ConnectionState
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.workspace.presentation.WorkspaceViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIChatPanel(
    viewModel: AIAgentViewModel,
    onNavigateToTerminal: () -> Unit = {},
    onNavigateToGit: () -> Unit = {},
    onEnterTouchLock: () -> Unit = {},
    pluginEntries: List<PluginUiEntry> = emptyList(),
    pluginLanguageTag: String = "zh-CN",
    onPluginEntry: (PluginUiEntry, PluginEntryContext) -> Unit = { _, _ -> },
    welcomePluginEntries: List<PluginUiEntry> = emptyList(),
    toolbarPluginEntries: List<PluginUiEntry> = emptyList(),
    pluginTipBanner: @Composable (Modifier) -> Unit = { _ -> },
    settingsViewModel: SettingsViewModel? = null,
    workspaceViewModel: WorkspaceViewModel? = null,
    onOpenDrawer: () -> Unit,
    showMenuButton: Boolean = true,
    /** 大屏右栏当前开的是终端 / Git 时，顶栏对应入口高亮。 */
    terminalActive: Boolean = false,
    gitActive: Boolean = false,
    currentFile: String? = null,
    selectedCode: String? = null,
    onboardingStep: OnboardingStep? = null,
    onSelectModelInOnboarding: (() -> Unit)? = null,
    onDismissModelSheetInOnboarding: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val state = rememberChatPanelState(viewModel, settingsViewModel, workspaceViewModel)
    // 聊天页的入口统一带上当前会话与用量上下文，工具栏卡片弹层等 handler 以 `context` 收到。
    val dispatchPluginEntry: (PluginUiEntry) -> Unit = { entry ->
        onPluginEntry(
            entry,
            PluginEntryContext(sessionId = state.session.sessionId, dashboardContext = state.buildDashboardContext().toPluginArgs())
        )
    }
    val attachmentState = rememberAttachmentUploadState(
        viewModel = viewModel,
        projectRoot = state.connection.projectRoot,
        pendingAttachments = state.input.attachments,
        currentSessionId = state.session.sessionId
    )
    val overlayState = rememberChatOverlayState()
    val chatExpansion = viewModel.chatExpansion
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    // 工具调用（分组头 / 单条工具行）的手动展开态快照：读一次 map 让组合订阅到它的变化，
    // 同时给下面的 remember 一个可比较的 key。
    val toolGroupOverrideSnapshot = chatExpansion.toolExpansionOverrides.toMap()
    val turnOverrideSnapshot = chatExpansion.turnExpansionOverrides.toMap()
    val reasoningOverrideSnapshot = chatExpansion.reasoningExpansionOverrides.toMap()
    val items = rememberChatRenderItems(
        messages = state.session.messages.messages,
        messagesReady = state.session.messagesReady,
        currentSessionId = state.session.sessionId,
        isBusy = state.run.isBusy,
        expansion = chatExpansion,
        toolOverrides = toolGroupOverrideSnapshot,
        turnOverrides = turnOverrideSnapshot
    )
    val meta = rememberChatMessageMeta(
        messages = state.session.messages.messages,
        isBusy = state.run.isBusy,
        currentSessionId = state.session.sessionId
    )
    val streaming = rememberStreamingTail(
        viewModel = viewModel,
        state = state,
        renderedMessages = items.renderedMessages,
        chatItemCount = items.chatItems.size
    )
    // 等待模型或工具执行时的状态文案：
    // 1. 若当前有正在执行的工具（runningTool）或模型正在准备的工具（preparingTool，工具名先到参数还在流式），
    //    直接说清在做什么（「正在读取文件」、「正在给子代理发消息」等，见 toolRunningLabelRes）；
    // 2. 否则（如等待模型首字吐出、纯思考间隙）兜底显示「正在思考」。
    // 运行中的工具带参数，可据此区分同一工具的不同动作；参数还在流式时只有工具名，用名称级默认文案。
    val activeTool = state.run.runningTool.lastOrNull()?.takeIf { it.toolName.isNotBlank() }
    val activeToolLabelRes = remember(activeTool?.toolName, activeTool?.toolArgs) {
        activeTool?.let { toolRunningLabelRes(it.toolName, it.toolArgs) }
    }
    val thinkingLabel = state.run.pluginThinkingLabel
        ?: activeToolLabelRes?.let { stringResource(it) }
        ?: state.run.preparingTool?.let { stringResource(toolRunningLabelRes(it)) }
        ?: stringResource(R.string.chat_status_thinking)
    val tail = rememberChatTailState(state, streaming, thinkingLabel)
    // 正在执行的工具 id 集合：只让集合内容参与 remember key，避免实时输出逐字刷新导致整表重建。
    val runningToolIds by remember { derivedStateOf { state.run.runningTool.mapTo(HashSet()) { it.messageId } } }

    // 贴底滚动留白：首帧测量前用兜底值（约输入框 + 间距），实测悬浮层高度后改为动态值，
    // 横幅/面板/输入框任何形态下最后一条消息都停在悬浮层上方不被遮挡。
    val inputBarBottomReserveDp = 156.dp
    val floatingLayerHeightPx = remember { mutableStateOf(0) }
    val inputBarReservePx = with(LocalDensity.current) {
        (if (floatingLayerHeightPx.value > 0) floatingLayerHeightPx.value + FLOATING_LAYER_GAP_DP.toPx()
        else inputBarBottomReserveDp.toPx()).toInt()
    }
    val markdownCache = remember(state.session.sessionId) { MarkdownRenderCache() }

    val scrollFollow = rememberChatScrollFollowState(
        listState = listState,
        scope = scope,
        inputBarReservePx = inputBarReservePx,
        isBusy = state.run.isBusy,
        messagesReady = state.session.messagesReady,
        messageCount = state.session.messages.messages.size,
        renderedItemCount = streaming.renderedItemCount,
    )
    val latestIsAtBottom = rememberUpdatedState(scrollFollow.isAtBottom.value)
    ChatScrollFollowEffect(
        state = scrollFollow,
        latestIsAtBottom = latestIsAtBottom,
        messagesReady = state.session.messagesReady,
        streamingAssistant = state.run.streamingAssistant,
        currentSessionId = state.session.sessionId,
        pendingScroll = state.run.pendingScroll,
        chatItems = items.chatItems,
        messagesState = state.session.messages,
        viewModel = viewModel,
    )

    ChatLoadMoreEffect(
        listState = listState,
        messagesState = state.session.messages,
        messagesReady = state.session.messagesReady,
        viewModel = viewModel
    )

    val markdownImageTransformer = remember(viewModel.fileAccess) {
        MarkdownImageTransformer(viewModel.fileAccess)
    }
    val imageViewerState = rememberImageViewerState()
    val viewerDecodeSpec = rememberViewerDecodeSpec()
    val chatImageLoad = remember(viewModel.fileAccess, viewerDecodeSpec) {
        chatImageLoader(viewModel.fileAccess, viewerDecodeSpec.maxEdge, viewerDecodeSpec.maxPixels)
    }

    val attachmentOpener = rememberAttachmentOpener(viewModel = viewModel, scope = scope)

    // 各列表项共享的宿主状态：展开态、耗时/用量、工具运行态与显示投影都在这里取。
    val chatItemHost = ChatItemHost(
        viewModel = viewModel,
        expansion = chatExpansion,
        markdownCache = markdownCache,
        taskDurations = meta.taskDurations,
        turnUsages = meta.turnUsages,
        reasoningDurations = chatExpansion.reasoningDurations,
        reasoningOverrides = reasoningOverrideSnapshot,
        toolOverrides = toolGroupOverrideSnapshot,
        autoExpandReasoning = state.session.autoExpandReasoning,
        runningTool = state.run.runningTool,
        runningToolIds = runningToolIds,
        actionableMessageIds = meta.actionableMessageIds,
        entryDelays = meta.entryDelays,
        chatDisplayActive = state.display.active,
        displayExternalSession = state.run.activeExternalSession,
        chatDisplays = state.display.displays,
        currentSessionId = state.session.sessionId,
        chatDisplayRevision = state.display.revision,
        chatDisplayViewModel = state.display.viewModel,
        onToolItemToggled = scrollFollow::onToolItemToggled,
        onMessageMenu = { overlayState.messageForMenu = it },
    )

    val navigation = rememberChatNavigation(
        anchors = state.session.navigationAnchors,
        chatItems = items.chatItems,
        listState = listState
    )

    // 键盘弹出时收起面板，避免输入框被挤压
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val imeVisible = imeBottomPx > 0

    // 余额/待办面板展开状态：展开时叠加面板联动折叠，避免输入框被双重顶开
    var dashboardExpanded by rememberSaveable { mutableStateOf(false) }
    var todoExpanded by rememberSaveable { mutableStateOf(false) }
    // ProviderDashboardBar 仅在有面板脚本的 provider 下渲染（见 ChatInputBar）。无该栏时
    // dashboardExpanded 可能残留 true：面板曾展开后随 provider 切换/脚本移除而卸载，LaunchedEffect
    // 上报链路中断无法复位，直接拿它做 forceCollapse 会把授权/询问/计划面板永久压成收起态。
    // 故叠加可见性，只在面板当前可见且展开时才折叠叠加面板。
    val dashboardCollapseActive = (dashboardExpanded && state.provider.dashboardBarVisible) ||
        (todoExpanded && state.session.todoItems.isNotEmpty())

    CompositionLocalProvider(
        LocalMarkdownImageTransformer provides markdownImageTransformer,
        LocalImageViewer provides imageViewerState,
        LocalAttachmentOpener provides attachmentOpener,
        LocalSubAgentCardHost provides SubAgentCardHost(
            states = state.run.subAgentCards,
            onOpen = { id -> viewModel.selectSession(id) },
            onStop = { id -> viewModel.stopAgentSession(id) }
        )
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                ChatHeader(
                    sessionTitle = state.session.title,
                    modelName = state.provider.activeProvider?.effectiveModel,
                    inputTokens = state.session.inputTokens,
                    outputTokens = state.session.outputTokens,
                    onOpenDrawer = {
                        keyboardController?.hide()
                        onOpenDrawer()
                    },
                    onNewChat = { viewModel.newSession() },
                    onNavigateToTerminal = onNavigateToTerminal,
                    onNavigateToGit = onNavigateToGit,
                    onEnterTouchLock = onEnterTouchLock,
                    currentMode = state.session.mode,
                    onToggleMode = { viewModel.setSessionMode(it) },
                    connectionState = state.connection.connectionState?.takeIf {
                        state.connection.isRemote && state.connection.isBuiltinRemoteSsh
                    },
                    onReconnect = settingsViewModel?.let { vm -> { vm.reconnectSsh() } },
                    showMenuButton = showMenuButton,
                    terminalActive = terminalActive,
                    gitActive = gitActive,
                    pluginEntries = pluginEntries,
                    pluginLanguageTag = pluginLanguageTag,
                    onPluginEntry = dispatchPluginEntry
                )
            }
        ) { padding ->
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                // 大屏正文列限宽居中：铺满整个平板宽度会让一行文字过长、气泡横跨全屏，读起来很累。
                // 窄窗下 readableContentMaxWidth() 返回 Dp.Unspecified，widthIn 不产生任何约束。
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .widthIn(max = readableContentMaxWidth())
                        .fillMaxSize()
                ) {
                    // 内容层：消息列表延伸到屏幕底部，输入框悬浮其上，滚动时卡片可滑入输入框后面
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (!state.session.messagesReady) {
                                val connectionState = state.connection.connectionState
                                // 远程模式连接未就绪时显示连接状态占位，避免空白或旧工作区记录闪烁
                                if (state.connection.isRemote && state.connection.isBuiltinRemoteSsh &&
                                    connectionState != null && connectionState != ConnectionState.CONNECTED
                                ) {
                                    RemoteConnectingPlaceholder(state = connectionState)
                                } else if (state.session.messagesLoading) {
                                    // 本地模式读库偏慢时的占位：以前这里什么都不画，切会话会先闪一下空白。
                                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        androidx.compose.material3.CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            } else if (state.session.messages.messages.isEmpty()) {
                                WelcomeState(
                                    bottomReserve = with(LocalDensity.current) { inputBarReservePx.toDp() },
                                    pluginEntries = welcomePluginEntries,
                                    languageTag = pluginLanguageTag,
                                    onPluginEntry = dispatchPluginEntry,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .chatScrollFollowGestures(scrollFollow),
                                    contentPadding = PaddingValues(
                                        start = Spacing.lg,
                                        // 右侧留白避开导航条：导航条常驻右缘，用同一宽度预留，气泡与按钮行不被横条压住。
                                        // 轮数不够不显示导航条时不预留，免得白缩一截。
                                        end = if (navigation.markers.size >= CHAT_NAVIGATOR_MIN_MARKERS) {
                                            CHAT_NAVIGATOR_WIDTH
                                        } else {
                                            Spacing.lg
                                        },
                                        top = Spacing.md,
                                        bottom = with(LocalDensity.current) { inputBarReservePx.toDp() }
                                    )
                                ) {
                                    chatMessageItems(
                                        chatItems = items.chatItems,
                                        chatItemHost = chatItemHost,
                                        streaming = streaming,
                                        markdownCache = markdownCache,
                                        expansion = chatExpansion,
                                        autoExpandReasoning = state.session.autoExpandReasoning,
                                        preparingTool = state.run.preparingTool,
                                        scrollFollow = scrollFollow,
                                        tail = tail
                                    )
                                }
                            }
                            ChatMessageNavigator(
                                markers = navigation.markers,
                                currentIndex = navigation.currentIndex,
                                onSeek = { marker ->
                                    // 跳走即退出贴底跟随，否则运行中的校准循环会把视口拉回底部。
                                    scrollFollow.followBottom = false
                                    viewModel.openNavigationAnchor(marker.messageId, marker.timestamp)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    } // 内容层结束

                    // 悬浮层：错误气泡 / 面板 / 输入框（蒙版在 ChatInputBar 内部，跟随键盘上移）
                    ChatFloatingLayer(
                        state = state,
                        viewModel = viewModel,
                        settingsViewModel = settingsViewModel,
                        attachments = attachmentState,
                        overlayState = overlayState,
                        listState = listState,
                        heightPx = floatingLayerHeightPx,
                        currentFile = currentFile,
                        selectedCode = selectedCode,
                        scrollFollow = scrollFollow,
                        dashboardCollapseActive = dashboardCollapseActive,
                        imeVisible = imeVisible,
                        onDashboardExpandedChange = { dashboardExpanded = it },
                        onTodoExpandedChange = { todoExpanded = it },
                        pluginTipBanner = pluginTipBanner,
                        onboardingStep = onboardingStep,
                        pluginToolbarEntries = toolbarPluginEntries,
                        pluginLanguageTag = pluginLanguageTag,
                        onPluginEntry = dispatchPluginEntry,
                        onSelectModelInOnboarding = onSelectModelInOnboarding,
                        onDismissModelSheetInOnboarding = onDismissModelSheetInOnboarding,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )

                    // 悬浮授权弹窗与滚动到底部按钮：独立于底栏排版流，悬浮于输入框上方，
                    // 避免撑大底栏高度导致消息列表被顶上去；用户上下滑动消息列表时跟随透明弱化。
                    ChatBottomOverlays(
                        state = state,
                        viewModel = viewModel,
                        floatingLayerHeightPx = floatingLayerHeightPx.value,
                        dashboardCollapseActive = dashboardCollapseActive,
                        listState = listState,
                        scrollFollow = scrollFollow,
                        scope = scope
                    )

                    // 回滚选项、消息操作与编辑消息等弹层。
                    ChatDialogOverlays(
                        state = state,
                        overlayState = overlayState,
                        viewModel = viewModel,
                        messages = state.session.messages.messages
                    )
                }
            }

            // Dialog 是独立 window、不占父布局尺寸，挂在 Scaffold 之后即可覆盖整屏 ——
            // 平板双栏下不会只盖住聊天列，也不会被 MainActivity 画在最上层的全局背景水印压住。
            ImageViewerHost(state = imageViewerState, load = chatImageLoad)
        }
    }
}
