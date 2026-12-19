package com.aicode.feature.agent.presentation.component

import android.content.ClipData
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.LocalMarkdownImageTransformer
import com.aicode.core.ui.MarkdownImageTransformer
import com.aicode.core.ui.MarkdownRenderCache
import com.aicode.core.util.FileLogger
import com.aicode.core.ui.ImageViewerHost
import com.aicode.core.ui.LocalImageViewer
import com.aicode.core.ui.readableContentMaxWidth
import com.aicode.core.ui.rememberImageViewerState
import com.aicode.core.ui.rememberViewerDecodeSpec
import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.ChatDisplayViewModel
import com.aicode.feature.agent.presentation.EnqueueAgentRequestResult
import com.aicode.feature.agent.presentation.run.RewindContextUsage
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.presentation.QueuedRequest
import com.aicode.feature.agent.presentation.StreamingAssistantMessage
import com.aicode.feature.agent.presentation.component.chatitem.ChatItemHost
import com.aicode.feature.agent.presentation.component.chatitem.RenderChatItem
import com.aicode.feature.agent.presentation.hasVisibleContent
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import com.aicode.feature.agent.domain.provider.model.modelMetadataKey
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowDown
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 流式尾部状态，用于 [when] 分支分发。
 *
 * 早先用 [androidx.compose.animation.Crossfade] 做淡入，但 Crossfade 按 targetState
 * 缓存 content 子组合——流式期间 targetState 一直不变，文本增长时不会重新调用 content，
 * 导致 [StreamingBubble] 收不到后续文本、停在首句。故改用枚举 + 直接 [when] 分发。
 */
private enum class TailKind { THINKING, QUEUED, COMPACTING, RETRYING, KEY_SWITCHED, NONE }

internal fun shouldShowToolPreparation(
    preparingTool: String?,
    isBusy: Boolean,
    isCompacting: Boolean,
    awaitingUserInput: Boolean,
): Boolean = preparingTool != null && isBusy && !isCompacting && !awaitingUserInput

/** 悬浮层（横幅/面板/输入框）与最后一条消息的间距。 */
private val FLOATING_LAYER_GAP_DP = 8.dp

/** 滚动到底部按钮直径（dp）。 */
private const val SCROLL_TO_BOTTOM_BTN_SIZE = 34

private const val ATTACHMENT_LOG_TAG = "AIChatPanelAttachment"

/** 连续新消息的入场错开间隔（ms）与总上限：一次插入很多卡片时不能让最后一张等好几秒。 */
private const val MESSAGE_ENTRY_STAGGER_MS = 90L
private const val MESSAGE_ENTRY_MAX_STAGGER_MS = 360L

/** 消息未就绪时延迟多久才显示加载提示（ms）：本地读库很快，立即显示反而闪。 */
private const val MESSAGES_LOADING_HINT_DELAY_MS = 220L

/** 消息条数超过此值后，渲染项列表改在后台线程重建。 */
private const val ASYNC_CHAT_ITEMS_THRESHOLD = 120

private class AsyncChatItems(
    val sessionId: String?,
    val messages: List<AgentUIMessage>,
    val items: List<ChatRenderItem>,
)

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

/**
 * 回滚冲突提示里最多列出几个文件路径。Toast 空间有限，超出部分折叠成「另有 N 个」，
 * 完整清单仍可从日志查看。
 */
private const val MAX_REWIND_CONFLICT_LINES = 3

private data class QuestionPanelState(
    val question: PendingUserQuestion,
    val sourceLabel: String?,
    val external: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIChatPanel(
    viewModel: AIAgentViewModel,
    onNavigateToTerminal: () -> Unit = {},
    onNavigateToGit: () -> Unit = {},
    onEnterTouchLock: () -> Unit = {},
    pluginEntries: List<PluginUiEntry> = emptyList(),
    pluginLanguageTag: String = "zh-CN",
    onPluginEntry: (PluginUiEntry) -> Unit = {},
    welcomePluginEntries: List<PluginUiEntry> = emptyList(),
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
    val agentState by viewModel.agentState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val messages = messagesState.messages
    val pendingScroll by viewModel.pendingScrollMessage.collectAsStateWithLifecycle()
    // 子代理卡片：状态与动作经 CompositionLocal 下发给 task 工具行，避免逐层透传。
    val subAgentCards by viewModel.subAgentCards.collectAsStateWithLifecycle()

    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()
    // 显示投影只服务本机会话；单独 collect 一份避免与下方外部会话问答状态的作用域交叉。
    val displayExternalSession by viewModel.activeExternalSession.collectAsStateWithLifecycle()
    // 插件聊天显示转化：只在当前本机会话的已完成助手消息上做纯文本投影，不写回消息本身。
    val chatDisplayViewModel: ChatDisplayViewModel = hiltViewModel()
    val chatDisplays by chatDisplayViewModel.displays.collectAsStateWithLifecycle()
    val chatDisplayActive by chatDisplayViewModel.active.collectAsStateWithLifecycle()
    val chatDisplayRevision by chatDisplayViewModel.revision.collectAsStateWithLifecycle()
    LaunchedEffect(currentSessionId) { chatDisplayViewModel.setSession(currentSessionId) }
    // 工具卡片入场调度：只排本次浏览期间新追加到尾部的 TOOL 消息，逐个错开淡入。
    // 换会话时调度器重建，新会话的存量消息不入场。
    val entryScheduler = remember(currentSessionId) { MessageEntryScheduler() }
    val messageEntryDelays = remember(messages, entryScheduler) { entryScheduler.schedule(messages) }
    val currentSessionState by viewModel.currentSessionState.collectAsStateWithLifecycle()
    val currentSession = currentSessionState
    val sessionTitle = currentSession?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.chat_new_session_btn)
    val sessionInputTokens = currentSession?.totalInputTokens ?: 0
    val sessionOutputTokens = currentSession?.totalOutputTokens ?: 0
    val sessionLastInputTokens = currentSession?.lastInputTokens ?: 0
    val contextUsages by viewModel.contextUsages.collectAsStateWithLifecycle()
    val rewindContextUsages by viewModel.rewindContextUsages.collectAsStateWithLifecycle()
    val rewindContextUsage = rewindContextUsages[currentSessionId]
    val messagesReady = messagesState.loaded && messagesState.sessionId == currentSessionId
    val runningTool by viewModel.runningTool.collectAsStateWithLifecycle()
    val isCompacting by viewModel.isCompacting.collectAsStateWithLifecycle()
    val retryState by viewModel.retryState.collectAsStateWithLifecycle()
    val requestQueueState by viewModel.requestQueueState.collectAsStateWithLifecycle()
    val keySwitchState by viewModel.keySwitchState.collectAsStateWithLifecycle()
    val streamingAssistant by viewModel.streamingAssistant.collectAsStateWithLifecycle()
    val pluginThinkingLabel by viewModel.pluginThinkingLabel.collectAsStateWithLifecycle()
    val preparingTool by viewModel.preparingTool.collectAsStateWithLifecycle()
    // 等待模型或工具执行时的状态文案：
    // 1. 若当前有正在执行的工具（runningTool）或模型正在准备的工具（preparingTool，工具名先到参数还在流式），
    //    直接说清在做什么（「正在读取文件」、「正在给子代理发消息」等，见 toolRunningLabelRes）；
    // 2. 否则（如等待模型首字吐出、纯思考间隙）兜底显示「正在思考」。
    // 运行中的工具带参数，可据此区分同一工具的不同动作；参数还在流式时只有工具名，用名称级默认文案。
    val activeTool = runningTool.lastOrNull()?.takeIf { it.toolName.isNotBlank() }
    val activeToolLabelRes = remember(activeTool?.toolName, activeTool?.toolArgs) {
        activeTool?.let { toolRunningLabelRes(it.toolName, it.toolArgs) }
    }
    val thinkingLabel = pluginThinkingLabel
        ?: activeToolLabelRes?.let { stringResource(it) }
        ?: preparingTool?.let { stringResource(toolRunningLabelRes(it)) }
        ?: stringResource(R.string.chat_status_thinking)
    val pendingPermission by viewModel.pendingToolPermission.collectAsStateWithLifecycle()
    val pendingPermissionSessionTitle by viewModel.pendingToolPermissionSessionTitle.collectAsStateWithLifecycle()
    val pendingQuestion by viewModel.pendingUserQuestion.collectAsStateWithLifecycle()
    val activeExternalSession by viewModel.activeExternalSession.collectAsStateWithLifecycle()
    val externalPendingQuestions by viewModel.externalPendingQuestions.collectAsStateWithLifecycle()
    val activeExternalPendingQuestion = activeExternalSession?.let { session ->
        externalPendingQuestions.firstOrNull { it.sessionId == session.id }
    }
    val hasPendingUserQuestion = pendingQuestion != null || activeExternalPendingQuestion != null
    val currentTodoItems by viewModel.currentSessionTodoItems.collectAsStateWithLifecycle()
    val queuedRequests by viewModel.queuedRequests.collectAsStateWithLifecycle()
    val isCancelling by viewModel.isCancelling.collectAsStateWithLifecycle()
    val targetRewindMessageId by viewModel.targetRewindMessageId.collectAsStateWithLifecycle()
    val rewindConflicts by viewModel.rewindConflicts.collectAsStateWithLifecycle()
    val providers = (settingsViewModel?.providers?.collectAsStateWithLifecycle()?.value ?: emptyList()).filter { it.isEnabled }
    val modelMetadata = settingsViewModel?.modelMetadata?.collectAsStateWithLifecycle()?.value.orEmpty()
    val sessionProviderModel by viewModel.currentSessionProviderModel.collectAsStateWithLifecycle()
    val defaultProviderId = settingsViewModel?.defaultModelProviderId?.collectAsStateWithLifecycle()?.value ?: ""
    val defaultModelName = settingsViewModel?.defaultModel?.collectAsStateWithLifecycle()?.value ?: ""
    // 未绑定会话回退：新会话默认模型（主页空会话中选择后记忆），未设置则为 null（UI 显示默认图标/顶栏模型名留空）。
    val defaultFallbackProvider = providers
        .find { it.id == defaultProviderId }
        ?.takeIf { it.hasUsableApiKey }
        ?.let { if (defaultModelName.isNotBlank() && defaultModelName in it.models) it.copy(selectedModel = defaultModelName) else it }
    val activeProvider = run {
        val (boundProviderId, boundModel) = sessionProviderModel
        if (!boundProviderId.isNullOrBlank()) {
            // 与 workflow.resolveProviderConfig 保持一致：绑定 provider 须启用且已填 apiKey，否则回退默认模型
            providers.find { it.id == boundProviderId }
                ?.takeIf { it.hasUsableApiKey }
                // 绑定模型已被移出列表时绑定失效，回退默认模型（与 workflow.resolveProviderConfig 一致）
                ?.takeIf { boundModel.isNullOrBlank() || boundModel in it.models }
                ?.let {
                    if (!boundModel.isNullOrBlank()) it.copy(selectedModel = boundModel) else it
                } ?: defaultFallbackProvider
        } else {
            defaultFallbackProvider
        }
    }
    val currentWorkspace = workspaceViewModel?.current?.collectAsStateWithLifecycle()?.value
    val workspaceInitError = workspaceViewModel?.initError?.collectAsStateWithLifecycle()?.value
    val projectRoot = currentWorkspace?.path ?: ""
    val currentMode by viewModel.currentSessionMode.collectAsStateWithLifecycle()
    val currentGoal by viewModel.currentSessionGoal.collectAsStateWithLifecycle()
    val slashCommands by viewModel.slashCommands.collectAsStateWithLifecycle()
    val fileMentionState by viewModel.fileMentionState.collectAsStateWithLifecycle()

    val inputText by viewModel.inputDraft.collectAsStateWithLifecycle()
    // 输入 "/" 打开命令菜单时重扫技能，反映磁盘上技能的增删改。
    LaunchedEffect(inputText) {
        if (inputText == "/") viewModel.refreshSlashCommands()
    }
    val pendingAttachments by viewModel.attachmentDraft.collectAsStateWithLifecycle()
    var uploadingCount by remember { mutableStateOf(0) }
    var messageForMenu by remember { mutableStateOf<AgentUIMessage?>(null) }
    var editingMessage by remember { mutableStateOf<AgentUIMessage?>(null) }
    var queuedEditing by remember { mutableStateOf<QueuedRequest?>(null) }
    val listState = rememberLazyListState()
    // 消息未就绪时的加载提示：本地读库通常几十毫秒，立刻显示反而闪一下，等一小会儿还没就绪才提示。
    var showMessagesLoading by remember(currentSessionId) { mutableStateOf(false) }
    LaunchedEffect(currentSessionId, messagesReady) {
        if (messagesReady) {
            showMessagesLoading = false
            return@LaunchedEffect
        }
        delay(MESSAGES_LOADING_HINT_DELAY_MS)
        showMessagesLoading = true
    }
    // 贴底滚动留白：首帧测量前用兜底值（约输入框 + 间距），实测悬浮层高度后改为动态值，
    // 横幅/面板/输入框任何形态下最后一条消息都停在悬浮层上方不被遮挡。
    val inputBarBottomReserveDp = 156.dp
    var floatingLayerHeightPx by remember { mutableStateOf(0) }
    val inputBarReservePx = with(LocalDensity.current) {
        (if (floatingLayerHeightPx > 0) floatingLayerHeightPx + FLOATING_LAYER_GAP_DP.toPx()
        else inputBarBottomReserveDp.toPx()).toInt()
    }
    val markdownCache = remember(currentSessionId) { MarkdownRenderCache() }
    // 工具调用（分组头 / 单条工具行）的手动展开态：放在 ViewModel 里，切页、滚出视口回收后仍保留。
    // key = 分组 key（`toolgroup:<组内首条消息 id>`）或单条消息 id。
    val toolExpansionOverrides = viewModel.toolExpansionOverrides
    // 快照：读一次 map 让组合订阅到它的变化，同时给下面的 remember 一个可比较的 key。
    val toolGroupOverrideSnapshot = toolExpansionOverrides.toMap()
    // 整轮折叠的手动展开态，同款快照。
    val turnExpansionOverrides = viewModel.turnExpansionOverrides
    val turnOverrideSnapshot = turnExpansionOverrides.toMap()
    // 思考卡片的展开态，同款快照。
    val reasoningExpansionOverrides = viewModel.reasoningExpansionOverrides
    val reasoningOverrideSnapshot = reasoningExpansionOverrides.toMap()
    // 「思考自动展开」偏好：没有手动展开/收起记录的思考卡片默认展开。
    val autoExpandReasoning by viewModel.autoExpandReasoning.collectAsStateWithLifecycle()
    // 正在执行的工具 id 集合：只让集合内容参与 remember key，避免实时输出逐字刷新导致整表重建。
    val runningToolIds by remember { derivedStateOf { runningTool.mapTo(HashSet()) { it.messageId } } }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current

    LaunchedEffect(workspaceInitError) {
        if (workspaceInitError != null) {
            Toast.makeText(context, workspaceInitError, Toast.LENGTH_LONG).show()
            workspaceViewModel?.consumeInitError()
        }
    }

    // 回滚代码时若有文件因「快照后被改过」被跳过，必须告知用户——静默跳过等于把数据丢失
    // 换成了无声的失败。展示后立即清空状态，避免重组时重复弹。
    LaunchedEffect(rewindConflicts) {
        val skipped = rewindConflicts
        if (skipped.isEmpty()) return@LaunchedEffect
        val shown = skipped.take(MAX_REWIND_CONFLICT_LINES)
        val more = skipped.size - shown.size
        val listText = shown.joinToString("\n") + if (more > 0) "\n…另有 $more 个" else ""
        val message = if (skipped.size == 1) {
            context.getString(R.string.checkpoint_skipped_single, listText)
        } else {
            context.getString(R.string.checkpoint_skipped_multiple, skipped.size, listText)
        }
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.clearRewindConflicts()
    }

    val isBusy = agentState is AgentUIState.Loading || agentState is AgentUIState.Streaming
    val rewindUsage = (rewindContextUsage as? RewindContextUsage.Ready)?.takeIf {
        it.workspaceRef == currentSession?.workspaceRef && it.workspacePath == currentSession?.workspacePath &&
            activeProvider != null && it.estimate.providerId == activeProvider.id && it.estimate.model == activeProvider.effectiveModel
    }?.estimate?.usage
    val contextUsage = rewindUsage ?: contextUsages[currentSessionId]?.takeIf {
        it.inputTokens > 0 || sessionLastInputTokens > 0 || isBusy
    }
    // 拆块 + 工具分组：超长助手消息展开成多条有界 item（单条滚动轴、外观连续），
    // 连续的工具调用折成一个「N 次工具调用」分组；chatItems 的顺序即 LazyColumn item 顺序。
    // 提到这里（而不是 LazyColumn 分支内）是因为 isFarFromBottom 的「布局是否对应当前消息」判定
    // 需要它：分组会让 item 数 ≠ 消息数 + 1，不能再拿消息数当期望值。
    // 末轮且 agent 忙 = 当前正在跑的那一轮：它的折叠头默认展开（显示「执行中」），收工后自动收起。
    val turnKeyHistory = remember(currentSessionId) {
        currentSessionId?.let { viewModel.turnMessageKeys.getOrPut(it) { mutableMapOf() } }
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
    val chatItemsKey = remember(messages, toolGroupOverrideSnapshot, turnOverrideSnapshot, activeTurnKey, currentSessionId, stableTurnKeys) { Any() }
    val buildItems = {
        flattenChatProcesses(buildChatItems(
            messages = messages,
            groupOverrides = toolGroupOverrideSnapshot,
            turnOverrides = turnOverrideSnapshot,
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
        val built = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { buildItems() }
        asyncItems = AsyncChatItems(sessionId, messages, built)
    }
    val readyAsyncItems = asyncItems?.takeIf { useAsyncItems && it.sessionId == currentSessionId }
    val chatItems = readyAsyncItems?.items ?: remember(chatItemsKey) { buildItems() }
    val renderedMessages = readyAsyncItems?.messages ?: messages
    // 右侧消息导航条：用库里的全量用户消息（不是当前分页），刚打开会话就能覆盖全部轮次。
    val navigationAnchors by viewModel.navigationAnchors.collectAsStateWithLifecycle()
    val navigationMarkers = remember(navigationAnchors) {
        navigationAnchors.map { anchor ->
            ChatNavigationMarker(
                messageId = anchor.id,
                timestamp = anchor.timestamp,
                preview = navigationMarkerPreview(anchor.content),
            )
        }
    }
    // 当前读到的那一轮 = 首个可见项之前最近的一条用户消息；只用于高亮与轮盘初始选中项。
    val navigationCurrentIndex by remember(chatItems, listState, navigationMarkers) {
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
            navigationMarkers.indexOfFirst { it.messageId == currentId }.takeIf { it >= 0 } ?: 0
        }
    }
    // 每轮任务的总耗时（用户发送 → 本轮 AI 收工）与 token 合计，都只挂在轮末助手气泡下方
    val taskDurations = remember(messages, isBusy) {
        computeTaskDurations(messages, lastTurnFinished = !isBusy)
    }
    val turnUsages = remember(messages, isBusy) {
        computeTurnUsage(messages, lastTurnFinished = !isBusy)
    }
    val reasoningDurations = viewModel.reasoningDurations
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
    val activeModel = activeProvider?.effectiveModel.orEmpty()
    val activeModelMetadata = activeProvider?.let { modelMetadata[modelMetadataKey(it.id, activeModel)] }
    val canUploadFiles = projectRoot.isNotBlank() && activeModelMetadata?.supportsTools == true
    val canUploadImages = projectRoot.isNotBlank()
    val reasoningEffort by viewModel.currentSessionReasoningEffort.collectAsStateWithLifecycle()
    val fastMode by viewModel.currentSessionFastMode.collectAsStateWithLifecycle()

    val providerDashboards by (settingsViewModel?.providerDashboards?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(emptyMap()) })
    val currentDashboardState = activeProvider?.let { providerDashboards[it.id] } ?: ProviderDashboardState.Idle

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
    val dashboardBarVisible = activeProvider?.dashboardScriptPath?.isNotBlank() == true
    val dashboardCollapseActive = (dashboardExpanded && dashboardBarVisible) || (todoExpanded && currentTodoItems.isNotEmpty())

    fun buildDashboardContext(
        lastInput: Int = 0,
        lastOutput: Int = 0,
        lastCached: Int = 0,
        refreshReason: String = ""
    ): DashboardContext {
        val curSessionId = currentSessionId.orEmpty()
        val agentStateStr = when (agentState) {
            is AgentUIState.Idle -> "idle"
            is AgentUIState.Loading -> "loading"
            is AgentUIState.Streaming -> "streaming"
            is AgentUIState.Result -> "result"
            is AgentUIState.Error -> "error"
        }
        // 未显式传最近 token（切会话/任务完成/手动刷新等场景）时，从最后一条含 token 的助手消息兜底：
        // 否则面板的「最近输入/输出/缓存」会显示 0。llm 事件触发的刷新仍用事件带的实时值（更及时）。
        val lastTokenMsg = messages.asReversed().firstOrNull {
            it.role == MessageRole.ASSISTANT && (it.inputTokens > 0 || it.outputTokens > 0)
        }
        val effLastInput = if (lastInput > 0) lastInput else (lastTokenMsg?.inputTokens ?: 0)
        val effLastOutput = if (lastOutput > 0) lastOutput else (lastTokenMsg?.outputTokens ?: 0)
        val effLastCached = if (lastCached > 0) lastCached else (lastTokenMsg?.cachedInputTokens ?: 0)
        return DashboardContext(
            model = activeModel,
            // 面板脚本在容器内执行，工作区路径必须是容器视角（~/workspace）；宿主真实路径在容器内不存在
            workspacePath = WorkspacePathMapper.CONTAINER_ROOT,
            workspaceName = if (projectRoot.isNotBlank()) File(projectRoot).name else "",
            sessionId = curSessionId,
            lastInputTokens = effLastInput,
            lastOutputTokens = effLastOutput,
            lastCachedTokens = effLastCached,
            totalInputTokens = currentSession?.totalInputTokens ?: 0,
            totalOutputTokens = currentSession?.totalOutputTokens ?: 0,
            modelContextTokens = activeModelMetadata?.contextTokens ?: 0,
            modelMaxInputTokens = activeModelMetadata?.inputTokens ?: 0,
            modelMaxOutputTokens = activeModelMetadata?.outputTokens ?: 0,
            modelInputCostUsdPerM = activeModelMetadata?.inputCostUsdPerM ?: 0.0,
            modelOutputCostUsdPerM = activeModelMetadata?.outputCostUsdPerM ?: 0.0,
            modelCacheReadCostUsdPerM = activeModelMetadata?.cacheReadCostUsdPerM ?: 0.0,
            modelSupportsTools = activeModelMetadata?.supportsTools ?: false,
            modelSupportsVision = activeModelMetadata?.supportsVision ?: false,
            modelSupportsReasoning = activeModelMetadata?.supportsReasoning ?: false,
            messageCount = messages.size,
            agentState = agentStateStr,
            sessionMode = currentMode.name.lowercase(),
            reasoningEffort = reasoningEffort.apiValue,
            refreshReason = refreshReason
        )
    }

    // 首次进入、切换提供商、切换脚本路径或切换会话时拉取一次面板。
    // 会话切换时等 currentSession / messages 都落到新会话（sessionReady）再刷新：
    // 否则 buildDashboardContext 读到的是切换瞬间的旧会话快照，面板会显示旧数据或空 token。
    val sessionReady = currentSession?.id == currentSessionId && messagesReady
    LaunchedEffect(activeProvider?.id, activeProvider?.dashboardScriptPath, currentSessionId, sessionReady) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
        if (!sessionReady) return@LaunchedEffect
        val context = buildDashboardContext(refreshReason = "session")
        settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
    }

    // 每次单次 LLM 请求返回时，立即带上最新 Token 与上下文实时刷新面板
    // 注意：LaunchedEffect(Unit) 只启动一次，collect 闭包会捕获首次组合时的变量快照，
    // 必须用 rememberUpdatedState 取最新值，否则会话累计 Token/消息数等永远停留在旧值。
    val latestBuildDashboardContext by rememberUpdatedState(
        { lastInput: Int, lastOutput: Int, lastCached: Int, refreshReason: String ->
            buildDashboardContext(lastInput, lastOutput, lastCached, refreshReason)
        }
    )
    val latestActiveProvider by rememberUpdatedState(activeProvider)
    LaunchedEffect(Unit) {
        viewModel.llmCallEvents.collect { callEvent ->
            val provider = latestActiveProvider ?: return@collect
            if (provider.dashboardScriptPath.isBlank()) return@collect
            val context = latestBuildDashboardContext(
                callEvent.inputTokens,
                callEvent.outputTokens,
                callEvent.cachedTokens,
                "llm"
            )
            settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
        }
    }

    // AI 一轮任务完成后刷新面板：让脚本拿到最终 agentState（result/idle/error），
    // 否则面板状态会一直停在「生成中」。busy→非busy 每轮只发生一次（Result 后再置 Idle 属
    // 非busy→非busy，不会重复触发），故这里触发的刷新恰好落在最终状态上。
    var lastAgentStateForPanel by remember { mutableStateOf<AgentUIState?>(null) }
    LaunchedEffect(agentState) {
        val prev = lastAgentStateForPanel
        lastAgentStateForPanel = agentState
        val wasBusy = prev is AgentUIState.Loading || prev is AgentUIState.Streaming
        val nowDone = agentState !is AgentUIState.Loading && agentState !is AgentUIState.Streaming
        if (wasBusy && nowDone) {
            val provider = latestActiveProvider ?: return@LaunchedEffect
            if (provider.dashboardScriptPath.isBlank()) return@LaunchedEffect
            val context = latestBuildDashboardContext(0, 0, 0, "done")
            settingsViewModel?.refreshProviderDashboard(provider, context = context, force = true)
        }
    }

    LaunchedEffect(activeProvider?.type, activeModel) {
        val provider = activeProvider ?: return@LaunchedEffect
        if (activeModel.isNotBlank()) {
            settingsViewModel?.resolveModelMetadata(provider.id, provider.type, listOf(activeModel))
        }
    }

    // 主页模型选择面板复用 ModelSelectionSheet，能力 Tag 依赖全量模型元数据；
    // 仅 resolve 当前激活模型会导致未选过的模型无 Tag（设置页进入时已全量加载，主页补齐）。
    // providers 异步加载，首次组合时为空，需等非空后再解析（providers 后续变化也会触发，成本低有缓存）。
    LaunchedEffect(providers) {
        if (providers.isNotEmpty()) {
            settingsViewModel?.loadAllModelMetadata()
        }
    }

    fun removePendingAttachment(index: Int) {
        viewModel.removeAttachmentDraft(index)
    }

    fun handlePickedAttachments(uris: List<Uri>, images: Boolean) {
        if (uris.isEmpty()) return
        val useDraftCache = viewModel.currentSessionUsesPluginAttachmentWorkflow()
        if (projectRoot.isBlank() && !useDraftCache) {
            Toast.makeText(context, emptyWorkspaceMessage(context), Toast.LENGTH_SHORT).show()
            return
        }
        if (!hasAttachmentSlots(pendingAttachments.size)) {
            Toast.makeText(context, maxAttachmentMessage(context, MAX_PENDING_ATTACHMENTS), Toast.LENGTH_SHORT).show()
            return
        }
        val selected = selectedAttachments(uris, pendingAttachments.size)
        val targetSessionId = currentSessionId
        scope.launch {
            var successCount = 0
            val failures = mutableListOf<String>()
            uploadingCount = selected.size
            try {
                selected.forEach { uri ->
                    runCatching {
                        if (useDraftCache) {
                            copyUriToDraftAttachment(context, uri, includeImageData = images)
                        } else {
                            copyUriToWorkspace(context, uri, viewModel.fileAccess, includeImageData = images)
                                .toPendingAttachment()
                        }
                    }.onSuccess { uploaded ->
                        viewModel.addAttachmentDraft(uploaded, targetSessionId)
                        successCount += 1
                    }.onFailure { error ->
                        FileLogger.w(
                            ATTACHMENT_LOG_TAG,
                            "读取选中文件失败 uri=$uri scheme=${uri.scheme} " +
                                "authority=${uri.authority} mime=${runCatching { context.contentResolver.getType(uri) }.getOrNull()}",
                            error
                        )
                        failures += (error.message ?: uploadFallbackError(context))
                    }
                }
            } finally {
                uploadingCount = 0
            }
            // 结果提示：全失败展示首个错误；有文件被上限截断或上传失败时用 partial 文案；全成功用 success 文案。
            val skipped = uris.size - selected.size
            when {
                successCount == 0 && failures.isNotEmpty() ->
                    Toast.makeText(context, failures.first(), Toast.LENGTH_LONG).show()
                skipped > 0 || failures.isNotEmpty() ->
                    Toast.makeText(context, partialUploadMessage(context, successCount), Toast.LENGTH_LONG).show()
                else ->
                    Toast.makeText(context, uploadSuccessMessage(context, successCount), Toast.LENGTH_SHORT).show()
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        handlePickedAttachments(uris, images = false)
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        handlePickedAttachments(uris, images = true)
    }

    // 拍照：输出到 cache 临时文件（FileProvider 授权 uri），拍完按图片附件处理。
    var cameraPhotoUri by remember { mutableStateOf<Uri?>(null) }
    val takePictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = cameraPhotoUri
        cameraPhotoUri = null
        if (success && uri != null) {
            handlePickedAttachments(listOf(uri), images = true)
        }
    }
    fun takePhoto() {
        val photoFile = File(context.cacheDir, "camera_${System.currentTimeMillis()}.jpg")
        val uri = runCatching {
            androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
        }.getOrNull()
        if (uri == null) {
            Toast.makeText(context, context.getString(R.string.chat_camera_file_failed), Toast.LENGTH_SHORT).show()
            return
        }
        cameraPhotoUri = uri
        takePictureLauncher.launch(uri)
    }

    var retainedAssistants by remember(currentSessionId) {
        mutableStateOf<List<StreamingAssistantMessage>>(emptyList())
    }
    // 后台列表尚未提交时继续承载原响应，不能拿更新更早到达的数据库快照撤走流式内容。
    val streamingAssistants = remember(retainedAssistants, streamingAssistant, renderedMessages, currentSessionId) {
        reconcileStreamingAssistants(retainedAssistants, streamingAssistant, renderedMessages, currentSessionId)
    }
    SideEffect { retainedAssistants = streamingAssistants }
    LaunchedEffect(streamingAssistant, renderedMessages, currentSessionId, messagesReady, streamingAssistants) {
        val assistant = streamingAssistant
        if (assistant != null && canAcknowledgeStreamingAssistant(
                assistant, streamingAssistants, renderedMessages, currentSessionId, messagesReady
            )) {
            viewModel.acknowledgeRenderedAssistant(assistant.sessionId, assistant.messageId)
        }
    }
    val lastStreamingAssistant = streamingAssistants.lastOrNull()
    val displayStreamingText = lastStreamingAssistant?.content
    val displayStreamingReasoning = lastStreamingAssistant?.reasoning
    val showStreaming = streamingAssistants.any { it.content.hasVisibleContent() }
    val showReasoning = streamingAssistants.any { it.reasoning.hasVisibleContent() }
    val renderedItemCount = chatItems.size + 1 + streamingAssistants.sumOf {
        (if (it.content.hasVisibleContent()) 1 else 0) +
            (if (it.reasoning.hasVisibleContent()) 1 else 0)
    }

    // 打字机渲染进度：持有在 LazyColumn 之外，尾巴 item 滚出视口被 dispose 后进度不丢。
    val typewriter = rememberTypewriterStreamingText(
        text = displayStreamingText ?: "",
        active = lastStreamingAssistant?.settled == false,
        sessionKey = lastStreamingAssistant?.messageId,
    )
    val typewriterRenderText = typewriter.text
    // 思考过程同样走打字机：与回复文本共用同一速率自适应逻辑。
    // 正文开始输出或思考计时结束时，思考打字机立即收尾，
    // 避免思考还没打完、正文已开始导致两者叠着慢慢打。
    val typewriterReasoningText = rememberTypewriterStreamingText(
        text = displayStreamingReasoning ?: "",
        active = lastStreamingAssistant?.settled == false &&
            lastStreamingAssistant.reasoningEndMs == null && displayStreamingText.isNullOrEmpty(),
        sessionKey = lastStreamingAssistant?.messageId,
    ).text

    // 自动滚动跟随
    val scrollFollow = rememberChatScrollFollowState(
        listState = listState,
        scope = scope,
        inputBarReservePx = inputBarReservePx,
        isBusy = isBusy,
        messagesReady = messagesReady,
        messageCount = messages.size,
        renderedItemCount = renderedItemCount,
    )
    val latestIsAtBottom = rememberUpdatedState(scrollFollow.isAtBottom.value)
    ChatScrollFollowEffect(
        state = scrollFollow,
        latestIsAtBottom = latestIsAtBottom,
        messagesReady = messagesReady,
        streamingAssistant = streamingAssistant,
        currentSessionId = currentSessionId,
        pendingScroll = pendingScroll,
        chatItems = chatItems,
        messagesState = messagesState,
        viewModel = viewModel,
    )

    val sendMessage: () -> Unit = {
        val text = inputText.trim()
        if (text.isNotEmpty() || pendingAttachments.isNotEmpty()) {
            val attachments = pendingAttachments
            val modelSupportsVision = activeModelMetadata?.supportsVision == true
            val usesPluginAttachmentWorkflow = viewModel.currentSessionUsesPluginAttachmentWorkflow()
            val promptAttachments = if (modelSupportsVision) attachments.filterNot { it.isImage } else attachments
            val modelRequest = appendAttachmentsToRequest(context, text, promptAttachments)
            // 插件工作流只从附件列表建立句柄；同一张图不再同时塞进 images，避免重复下发。
            val images = if (modelSupportsVision && !usesPluginAttachmentWorkflow) {
                attachments.toAgentImages()
            } else {
                emptyList()
            }
            // 统一走队列：AI 忙时入队（等本轮结束后自动发送下一条），空闲时直接发送。
            // 斜杠命令在 ViewModel 内（agent workflow 之前）分流执行，无需在此区分。
            val result = viewModel.enqueueAgentRequest(
                request = text,
                modelRequest = modelRequest,
                currentFile = currentFile,
                selectedCode = selectedCode,
                projectRoot = projectRoot,
                inputImages = images,
                inputAttachments = attachments.toAgentAttachments()
            )
            when (result) {
                EnqueueAgentRequestResult.Accepted -> {
                    viewModel.clearInputDraft()
                    scrollFollow.followBottom = true
                    scope.launch {
                        kotlinx.coroutines.delay(0)
                        scrollFollow.snapToBottom()
                    }
                }
                EnqueueAgentRequestResult.ExternalSessionBusy -> Toast.makeText(
                    context,
                    context.getString(R.string.chat_external_session_busy),
                    Toast.LENGTH_LONG
                ).show()
                EnqueueAgentRequestResult.AttachmentsUnsupported -> Toast.makeText(
                    context,
                    context.getString(R.string.chat_attachment_workflow_unsupported),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // 顶部快到头时加载更多历史。绝不能把 firstVisibleItemIndex 作为组合期读取的 effect key：
    // fling 中 index 每跨一个 item 就变一次，会让整个 AIChatPanel 大函数随之重组、连带全部可见
    // item 重组，是快速滚动掉帧（进而 fling 补偿跳变、抽搐）的主要放大器。改为在协程内用
    // snapshotFlow 观察 index，组合体完全不读它。
    // 触发信号里带上分页上限：消息按条数分页，一轮长过程折叠后整页补载可能一个可见项都不增加，
    // index 不再变化；只监听 index 会卡在这里，要用户上下晃动才能再触发一页。
    // 上限纳入信号后，每页补载完成都会重新判断，仍在顶部就连续补载。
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

    val activeBackend = settingsViewModel?.activeBackend?.collectAsStateWithLifecycle()?.value
    val connectionState = settingsViewModel?.connectionState?.collectAsStateWithLifecycle()?.value
    val isRemote = activeBackend?.capabilities?.isRemoteEnvironment == true
    val isBuiltinRemoteSsh =
        activeBackend?.id == com.aicode.feature.execution.domain.ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID

    val markdownImageTransformer = remember(viewModel.fileAccess) {
        MarkdownImageTransformer(viewModel.fileAccess)
    }
    val imageViewerState = rememberImageViewerState()
    val viewerDecodeSpec = rememberViewerDecodeSpec()
    val chatImageLoad = remember(viewModel.fileAccess, viewerDecodeSpec) {
        chatImageLoader(viewModel.fileAccess, viewerDecodeSpec.maxEdge, viewerDecodeSpec.maxPixels)
    }

    // 文件卡片点击用系统 app 打开：重取/拷贝需要在 IO 线程跑（远程模式要下载），故由这里注入协程。
    // 外部会话历史附件先按来源身份回读，失败只提示，不写进历史。
    val attachmentOpener = remember(viewModel.fileAccess, context) {
        AttachmentOpener { attachment ->
            if (attachment.hasExternalSource) {
                scope.launch {
                    val file = viewModel.loadExternalAttachment(attachment)
                    if (file == null || !viewModel.isExternalAttachmentCurrent(attachment)) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.chat_attachment_load_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        openSentAttachment(
                            context,
                            attachment.copy(localPath = file.absolutePath, containerPath = ""),
                            viewModel.fileAccess
                        )
                    }
                }
            } else {
                scope.launch { openSentAttachment(context, attachment, viewModel.fileAccess) }
            }
        }
    }

    // 各列表项共享的宿主状态：展开态、耗时/用量、工具运行态与显示投影都在这里取。
    val chatItemHost = ChatItemHost(
        viewModel = viewModel,
        markdownCache = markdownCache,
        taskDurations = taskDurations,
        turnUsages = turnUsages,
        reasoningDurations = reasoningDurations,
        reasoningOverrides = reasoningOverrideSnapshot,
        toolOverrides = toolGroupOverrideSnapshot,
        autoExpandReasoning = autoExpandReasoning,
        runningTool = runningTool,
        runningToolIds = runningToolIds,
        actionableMessageIds = actionableMessageIds,
        entryDelays = messageEntryDelays,
        chatDisplayActive = chatDisplayActive,
        displayExternalSession = displayExternalSession,
        chatDisplays = chatDisplays,
        currentSessionId = currentSessionId,
        chatDisplayRevision = chatDisplayRevision,
        chatDisplayViewModel = chatDisplayViewModel,
        onToolItemToggled = scrollFollow::onToolItemToggled,
        onMessageMenu = { messageForMenu = it },
    )

    CompositionLocalProvider(
        LocalMarkdownImageTransformer provides markdownImageTransformer,
        LocalImageViewer provides imageViewerState,
        LocalAttachmentOpener provides attachmentOpener,
        LocalSubAgentCardHost provides SubAgentCardHost(
            states = subAgentCards,
            onOpen = { id -> viewModel.selectSession(id) },
            onStop = { id -> viewModel.stopAgentSession(id) }
        )
    ) {
        Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            ChatHeader(
                sessionTitle = sessionTitle,
                modelName = activeProvider?.effectiveModel,
                inputTokens = sessionInputTokens,
                outputTokens = sessionOutputTokens,
                onOpenDrawer = {
                    keyboardController?.hide()
                    onOpenDrawer()
                },
                onNewChat = { viewModel.newSession() },
                onNavigateToTerminal = onNavigateToTerminal,
                onNavigateToGit = onNavigateToGit,
                onEnterTouchLock = onEnterTouchLock,
                currentMode = currentMode,
                onToggleMode = { viewModel.setSessionMode(it) },
                connectionState = connectionState?.takeIf { isRemote && isBuiltinRemoteSsh },
                onReconnect = settingsViewModel?.let { vm -> { vm.reconnectSsh() } },
                showMenuButton = showMenuButton,
                terminalActive = terminalActive,
                gitActive = gitActive,
                pluginEntries = pluginEntries,
                pluginLanguageTag = pluginLanguageTag,
                onPluginEntry = onPluginEntry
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
                if (!messagesReady) {
                    // 远程模式连接未就绪时显示连接状态占位，避免空白或旧工作区记录闪烁
                    if (isRemote && isBuiltinRemoteSsh && connectionState != null && connectionState != com.aicode.feature.execution.domain.ConnectionState.CONNECTED) {
                        RemoteConnectingPlaceholder(state = connectionState)
                    } else if (showMessagesLoading) {
                        // 本地模式读库偏慢时的占位：以前这里什么都不画，切会话会先闪一下空白。
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (messages.isEmpty()) {
                    WelcomeState(
                        bottomReserve = with(LocalDensity.current) { inputBarReservePx.toDp() },
                        pluginEntries = welcomePluginEntries,
                        languageTag = pluginLanguageTag,
                        onPluginEntry = onPluginEntry,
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
                            end = if (navigationMarkers.size >= CHAT_NAVIGATOR_MIN_MARKERS) {
                                CHAT_NAVIGATOR_WIDTH
                            } else {
                                Spacing.lg
                            },
                            top = Spacing.md,
                            bottom = with(LocalDensity.current) { inputBarReservePx.toDp() }
                        )
                    ) {
                        itemsIndexed(chatItems, key = { _, item -> item.key }, contentType = { _, item -> item.contentType }) { _, item ->
                            RenderChatItem(item, chatItemHost)
                        }
                        for (assistant in streamingAssistants) {
                            if (assistant.reasoning.hasVisibleContent()) {
                                item(key = "${assistant.messageId}#reasoning", contentType = REASONING_CONTENT_TYPE) {
                                    val reasoningLive = !assistant.settled && assistant.reasoningEndMs == null &&
                                        assistant.content.isEmpty() && preparingTool == null
                                    ReasoningBubble(
                                        text = if (assistant == lastStreamingAssistant) typewriterReasoningText else assistant.reasoning,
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
                                        expandedOverride = reasoningOverrideSnapshot[assistant.messageId],
                                        defaultExpanded = autoExpandReasoning,
                                        onExpandedChange = { expanded ->
                                            viewModel.setReasoningExpanded(assistant.messageId, expanded)
                                            scrollFollow.onToolItemToggled()
                                        },
                                        scrollState = viewModel.reasoningScrollStates.getOrPut(assistant.messageId) { newReasoningScrollState() },
                                    )
                                }
                            }
                            if (assistant.content.hasVisibleContent()) {
                                item(key = assistant.messageId, contentType = MessageRole.ASSISTANT.name) {
                                    StreamingBubble(
                                        text = if (assistant == lastStreamingAssistant) typewriterRenderText else assistant.content,
                                        cache = markdownCache,
                                        streamingCacheKey = "${assistant.messageId}:content",
                                    )
                                }
                            }
                        }
                        // 忙碌状态指示器：在没有正文/思考流式输出、未在压缩、未被权限弹窗或询问挂起时展示。
                        // 工具正在执行或模型正在准备工具时，文案会由 thinkingLabel 动态呈现为对应场景（如「正在读取文件」）；
                        // 既无流式又无具体工具时兜底显示「正在思考」。
                        val showToolPreparation = shouldShowToolPreparation(
                            preparingTool = preparingTool,
                            isBusy = isBusy,
                            isCompacting = isCompacting,
                            awaitingUserInput = pendingPermission != null || hasPendingUserQuestion,
                        )
                        val showThinking = !showReasoning && !showStreaming && !isCompacting &&
                            (isBusy || pluginThinkingLabel != null) &&
                            pendingPermission == null && !hasPendingUserQuestion
                        val showQueued = requestQueueState != null && isBusy && !isCompacting && !showStreaming && !showReasoning
                        val showRetrying = retryState != null && isBusy && !isCompacting && !showStreaming && !showReasoning
                        val showKeySwitched = keySwitchState != null && isBusy && !isCompacting && !showStreaming && !showReasoning
                        val tailKind = when {
                            isCompacting -> TailKind.COMPACTING
                            showQueued -> TailKind.QUEUED
                            showKeySwitched -> TailKind.KEY_SWITCHED
                            showRetrying -> TailKind.RETRYING
                            showThinking -> TailKind.THINKING
                            else -> TailKind.NONE
                        }
                        // 状态提示单独承载，不与交接前后的思考共用列表锚点。
                        // key 必须带 tailKind：固定 key + 固定 contentType 时，Compose 会把这一个
                        // item 当成「没变」而复用旧的测量结果。上下文超限触发自动压缩恢复时，
                        // 流式思考项的 messageId 会被换新（StreamingAssistantStore 单槽位覆盖），
                        // 旧思考项消失、新项在它位置插入，此时沿用旧测量会把这条状态提示永久卡在
                        // 列表底部，后续工具调用与思考都跑到它上方，直到页面重建才恢复。
                        // 把 tailKind 编进 key/contentType，状态一变就重建该节点，避免错误复用。
                        item(key = "__active__:$tailKind", contentType = "tail:$tailKind") {
                            Column {
                                when (tailKind) {
                                    TailKind.THINKING -> ThinkingBubble(label = thinkingLabel)
                                    TailKind.QUEUED -> ThinkingBubble(
                                        label = stringResource(R.string.chat_status_request_queued, requestQueueState?.requestsAhead ?: 1)
                                    )
                                    TailKind.COMPACTING -> CompactionProgressBubble()
                                    TailKind.RETRYING -> {
                                        val rs = retryState
                                        if (rs != null) RetryingBubble(rs.attempt, rs.maxRetries, rs.error) else Box(Modifier)
                                    }
                                    TailKind.KEY_SWITCHED -> {
                                        val ks = keySwitchState
                                        if (ks != null) KeySwitchedBubble(ks.newIndex, ks.total) else Box(Modifier)
                                    }
                                    TailKind.NONE -> Box(Modifier)
                                }
                                // 工具参数仍在生成时，保留的思考或正文不能遮掉进度反馈。
                                if (showToolPreparation && tailKind == TailKind.NONE) {
                                    ThinkingBubble(label = thinkingLabel)
                                }
                            }
                        }
                    }
                }
                ChatMessageNavigator(
                    markers = navigationMarkers,
                    currentIndex = navigationCurrentIndex,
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
            val floatingPanelAlpha by animateFloatAsState(
                targetValue = if (listState.isScrollInProgress) 0.4f else 1f,
                animationSpec = tween(200),
                label = "floating-panel-alpha"
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    // 实测悬浮层实际高度作为滚动留白，横幅/面板/输入框任何形态都不遮挡最后一条
                    .onGloballyPositioned { if (it.size.height > 0) floatingLayerHeightPx = it.size.height }
            ) {
            pluginTipBanner(Modifier.graphicsLayer { alpha = floatingPanelAlpha })
            Box(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = floatingPanelAlpha }) {
                StatusBanner(state = agentState)
            }

            // 退场动画期间 uploadingCount 已归零，直接读会淡出一个「正在上传 0 个文件」，
            // 与 StatusBanner 同样用非空记忆值兜住退场。
            val lastUploadingCount = rememberLastNonNull(uploadingCount.takeIf { it > 0 })
            AnimatedVisibility(
                visible = uploadingCount > 0,
                modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                lastUploadingCount?.let { UploadingBanner(count = it) }
            }

            val questionPanelState = activeExternalPendingQuestion?.let { pending ->
                QuestionPanelState(
                    question = pending.toPendingUserQuestion(),
                    sourceLabel = pending.pluginName,
                    external = true
                )
            } ?: pendingQuestion?.let { question ->
                QuestionPanelState(question = question, sourceLabel = null, external = false)
            }
            val questionForPanel = rememberLastNonNull(questionPanelState)
            AnimatedVisibility(
                visible = questionPanelState != null,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                questionForPanel?.let { state ->
                    AskUserQuestionPanel(
                        question = state.question,
                        sourceLabel = state.sourceLabel,
                        onConfirm = { answer ->
                            if (state.external) {
                                viewModel.resolveExternalQuestion(state.question.id, answer)
                            } else {
                                viewModel.resolveUserQuestion(state.question.id, answer)
                            }
                            Unit
                        },
                        onSkip = {
                            val answer = UserQuestionAnswer(emptyList())
                            if (state.external) {
                                viewModel.resolveExternalQuestion(state.question.id, answer)
                            } else {
                                viewModel.resolveUserQuestion(state.question.id, answer)
                            }
                            Unit
                        },
                        forceCollapse = dashboardCollapseActive
                    )
                }
            }

            val planApproval by viewModel.pendingPlanApproval.collectAsStateWithLifecycle()
            val planForPanel = rememberLastNonNull(planApproval)
            AnimatedVisibility(
                visible = planApproval != null,
                modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                planForPanel?.let { state ->
                    val planApprovalSessionTitle by viewModel.pendingPlanApprovalSessionTitle
                        .collectAsStateWithLifecycle()
                    PlanApprovalPanel(
                        state = state,
                        onApprove = { viewModel.approvePlanAndBuild(state.id) },
                        onRefine = { viewModel.refinePlan(state.id) },
                        forceCollapse = dashboardCollapseActive,
                        sessionTitle = planApprovalSessionTitle
                    )
                }
            }

            ChatInputBar(
                value = inputText,
                onValueChange = viewModel::updateInputDraft,
                onSend = sendMessage,
                enterToSend = settingsViewModel?.enterToSend?.collectAsStateWithLifecycle()?.value ?: false,
                onStop = { viewModel.stopAgent() },
                isBusy = isBusy,
                activeProvider = activeProvider,
                providers = providers,
                modelMetadata = modelMetadata,
                onSelectModel = { p, m ->
                    viewModel.setSessionProviderModel(p, m)
                },
                currentMode = currentMode,
                onToggleMode = { viewModel.setSessionMode(it) },
                currentGoal = currentGoal,
                onSetGoalPaused = { viewModel.setGoalPaused(it) },
                onClearGoal = { viewModel.clearGoal() },
                reasoningEffort = reasoningEffort,
                onReasoningEffortChange = { viewModel.setSessionReasoningEffort(it) },
                fastMode = fastMode,
                onFastModeChange = { viewModel.setSessionFastMode(it) },
                pendingAttachments = pendingAttachments,
                onRemoveAttachment = ::removePendingAttachment,
                canUploadFiles = canUploadFiles,
                canUploadImages = canUploadImages,
                onUploadFile = { filePicker.launch(arrayOf("*/*")) },
                onUploadImage = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onTakePhoto = ::takePhoto,
                slashCommands = slashCommands,
                fileMentionState = fileMentionState,
                onFileMentionOpen = viewModel::requestFileMention,
                onFileMentionDismiss = viewModel::dismissFileMention,
                matchFileMentions = viewModel::matchFileMentions,
                queuedRequests = queuedRequests,
                isStoppingPreviousRun = isCancelling,
                onRemoveQueued = { viewModel.removeQueuedRequest(it) },
                onMoveQueued = { from, to -> viewModel.moveQueuedRequest(from, to) },
                onEditQueued = { queuedEditing = it },
                onInterjectQueued = { viewModel.interjectQueuedRequest(it) },
                dashboardState = currentDashboardState,
                todoItems = currentTodoItems,
                sessionId = currentSessionId.orEmpty(),
                onTodoExpandedChange = { todoExpanded = it },
                forceCollapseDashboard = pendingPermission != null || hasPendingUserQuestion || planApproval != null || imeVisible,
                onDashboardExpandedChange = { dashboardExpanded = it },
                onRefreshDashboard = {
                    activeProvider?.let {
                        val context = buildDashboardContext(refreshReason = "manual")
                        settingsViewModel?.refreshProviderDashboard(it, context = context, force = true)
                    }
                },
                onRefreshDashboardByButton = {
                    activeProvider?.let {
                        val context = buildDashboardContext(refreshReason = "button")
                        settingsViewModel?.refreshProviderDashboard(it, context = context, force = true)
                    }
                },
                tokenEstimatePending = rewindContextUsage is RewindContextUsage.Calculating,
                tokenEstimated = contextUsage?.estimated ?: false,
                tokenProgress = run {
                    val contextLimit = contextUsage?.inputBudget?.takeIf { it > 0 } ?: activeModelMetadata?.let {
                        com.aicode.feature.agent.domain.provider.model.ModelContextPolicy.effectiveInputBudget(it)
                    } ?: 0
                    if (contextLimit > 0) {
                        (contextUsage?.inputTokens ?: sessionLastInputTokens).toFloat() / contextLimit
                    } else 0f
                },
                isScrolling = listState.isScrollInProgress,
                forceOpenModelSheet = onboardingStep == OnboardingStep.SIMULATE_CHOOSE_MODEL,
                onSelectModelInOnboarding = onSelectModelInOnboarding,
                onModelSheetDismiss = onDismissModelSheetInOnboarding,
                // 主页模型弹层的「测试」按钮：直接复用设置页的连通性测试链路，状态由弹层自己持有。
                onRunModelTest = settingsViewModel?.let { svm -> { p, m -> svm.runModelTest(p, m) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .onboardingTarget(OnboardingStep.SEND_MESSAGE)
            )
            } // 悬浮层结束

            // 悬浮授权弹窗：独立于底栏排版流，悬浮于输入框上方，避免撑大底栏高度导致消息列表被顶上去。
            // 用户上下滑动消息列表时跟随透明弱化，不遮挡阅读视线。
            val permissionForPanel = rememberLastNonNull(pendingPermission)
            var permissionPanelHeightPx by remember { mutableStateOf(0) }
            AnimatedVisibility(
                visible = pendingPermission != null,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = with(LocalDensity.current) { floatingLayerHeightPx.toDp() } + Spacing.xs)
                    .onGloballyPositioned { permissionPanelHeightPx = if (pendingPermission != null) it.size.height else 0 },
                enter = fadeIn(tween(220)) +
                        slideInVertically(tween(220)) { it / 3 } +
                        scaleIn(initialScale = 0.96f, animationSpec = tween(220)),
                exit = fadeOut(tween(160)) +
                       slideOutVertically(tween(160)) { it / 3 } +
                       scaleOut(targetScale = 0.96f, animationSpec = tween(160))
            ) {
                permissionForPanel?.let { request ->
                    ToolPermissionPanel(
                        request = request,
                        onChoice = { choice -> viewModel.resolveToolPermission(request.id, choice) },
                        sessionTitle = pendingPermissionSessionTitle,
                        forceCollapse = dashboardCollapseActive,
                        isScrolling = listState.isScrollInProgress
                    )
                }
            }

            // 滚动到底部按钮：悬浮在输入框右上角上方（避让底栏及可能悬浮的授权弹窗），离底超过半屏时
            // 显示，不看滚动方向——往上翻历史后停住恰恰是最需要一键回底的时刻；滚动时跟随输入框淡出。
            val permissionOffsetPx = with(LocalDensity.current) {
                if (pendingPermission != null) permissionPanelHeightPx + Spacing.xs.toPx() else 0f
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = scrollFollow.isFarFromBottom.value,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = Spacing.lg)
                    .padding(bottom = with(LocalDensity.current) { (floatingLayerHeightPx + permissionOffsetPx + FLOATING_LAYER_GAP_DP.toPx()).toDp() })
                    .graphicsLayer { alpha = if (listState.isScrollInProgress) 0.4f else 1f },
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut()
            ) {
                ScrollToBottomButton(
                    onClick = {
                        scrollFollow.followBottom = true
                        scope.launch { scrollFollow.snapToBottom() }
                    }
                )
            }

            targetRewindMessageId?.let { targetId ->
                val targetMsg = messages.find { it.id == targetId }
                RewindOptionsBottomSheet(
                    promptSnippet = targetMsg?.content ?: "",
                    onOptionSelected = { option ->
                        viewModel.executeRewindOption(targetId, option) { text, attachments ->
                            viewModel.updateInputDraft(text)
                            viewModel.updateAttachmentDraft(attachments.map { it.toPendingAttachment() })
                        }
                    },
                    onDismissRequest = { viewModel.dismissRewindMenu() }
                )
            }

            messageForMenu?.let { message ->
                val clipboard = LocalClipboard.current
                val copyScope = rememberCoroutineScope()
                MessageActionsBottomSheet(
                    message = message,
                    onDismiss = { messageForMenu = null },
                    onEditClick = { editingMessage = message },
                    onCopyClick = {
                        copyScope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("message", message.content)))
                        }
                    },
                    onForkClick = { viewModel.forkFromMessage(message.id) },
                    onDeleteClick = { viewModel.deleteMessage(message.id) }
                )
            }

            editingMessage?.let { message ->
                EditMessageDialog(
                    initialText = message.content,
                    onDismiss = { editingMessage = null },
                    onConfirm = { newContent ->
                        viewModel.updateMessageContent(message.id, newContent)
                        editingMessage = null
                    }
                )
            }

            queuedEditing?.let { req ->
                EditMessageDialog(
                    initialText = req.request,
                    onDismiss = { queuedEditing = null },
                    onConfirm = { newContent ->
                        viewModel.updateQueuedRequest(req.id, newContent)
                        queuedEditing = null
                    }
                )
            }
        }
        }
    }

        // Dialog 是独立 window、不占父布局尺寸，挂在 Scaffold 之后即可覆盖整屏 ——
        // 平板双栏下不会只盖住聊天列，也不会被 MainActivity 画在最上层的全局背景水印压住。
        ImageViewerHost(state = imageViewerState, load = chatImageLoad)
    }
}

/**
 * 记住最后一个非空值，供 [AnimatedVisibility] 的退出动画继续渲染旧内容。
 *
 * 用普通对象而不是 [androidx.compose.runtime.MutableState] 持有：这里只需要跨重组留住上一个值，
 * 不需要它自己触发重组（源值变化本身就会重组读取点），进快照系统反而会多引发一次无效重组。
 */
@Composable
internal fun <T : Any> rememberLastNonNull(value: T?): T? {
    val holder = remember { LastNonNullHolder<T>() }
    if (value != null) holder.value = value
    return holder.value
}

private class LastNonNullHolder<T : Any>(var value: T? = null)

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

/** 滚动到底部按钮：圆形，悬浮在输入框右上角，不在底部时显示。 */
@Composable
private fun ScrollToBottomButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 6.dp,
        modifier = modifier
            .size(SCROLL_TO_BOTTOM_BTN_SIZE.dp)
            .clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = FeatherIcons.ArrowDown,
                contentDescription = stringResource(R.string.common_scroll_to_bottom),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

