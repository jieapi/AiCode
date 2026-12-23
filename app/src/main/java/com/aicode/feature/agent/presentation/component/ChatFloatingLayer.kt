package com.aicode.feature.agent.presentation.component

import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import com.aicode.R
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.feature.agent.domain.provider.model.ModelContextPolicy
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.EnqueueAgentRequestResult
import com.aicode.core.theme.Motion
import com.aicode.feature.agent.presentation.run.RewindContextUsage
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import com.aicode.feature.settings.presentation.SettingsViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 悬浮在消息列表下方的输入区：插件提示条、状态横幅、上传/提问/计划面板与输入框。
 *
 * 实测悬浮层实际高度作为滚动留白，横幅/面板/输入框任何形态都不遮挡最后一条消息。
 */
@Composable
internal fun ChatFloatingLayer(
    state: ChatPanelState,
    viewModel: AIAgentViewModel,
    settingsViewModel: SettingsViewModel?,
    attachments: AttachmentUploadState,
    overlayState: ChatOverlayState,
    listState: LazyListState,
    heightPx: MutableState<Int>,
    currentFile: String?,
    selectedCode: String?,
    scrollFollow: ChatScrollFollowState,
    dashboardCollapseActive: Boolean,
    imeVisible: Boolean,
    onDashboardExpandedChange: (Boolean) -> Unit,
    onTodoExpandedChange: (Boolean) -> Unit,
    pluginTipBanner: @Composable (Modifier) -> Unit,
    onboardingStep: OnboardingStep?,
    pluginToolbarEntries: List<PluginUiEntry> = emptyList(),
    pluginLanguageTag: String = "zh-CN",
    onPluginEntry: (PluginUiEntry) -> Unit = {},
    onSelectModelInOnboarding: (() -> Unit)?,
    onDismissModelSheetInOnboarding: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val floatingPanelAlpha by animateFloatAsState(
        targetValue = if (listState.isScrollInProgress) 0.4f else 1f,
        animationSpec = tween(Motion.DURATION_MEDIUM_MS),
        label = "floating-panel-alpha"
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            // 实测悬浮层实际高度作为滚动留白，横幅/面板/输入框任何形态都不遮挡最后一条
            .onGloballyPositioned { if (it.size.height > 0) heightPx.value = it.size.height }
    ) {
        pluginTipBanner(Modifier.graphicsLayer { alpha = floatingPanelAlpha })
        Box(modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = floatingPanelAlpha }) {
            StatusBanner(state = state.run.agentState)
        }

        ChatFloatingPanels(
            state = state,
            viewModel = viewModel,
            uploadingCount = attachments.uploadingCount.value,
            dashboardCollapseActive = dashboardCollapseActive,
            floatingPanelAlpha = floatingPanelAlpha
        )

        val activeProvider = state.provider.activeProvider
        val activeModelMetadata = state.provider.activeModelMetadata
        val sessionId = state.session.sessionId
        // 回滚估算优先：回滚前的上下文估算更能反映「回到那条消息」的占用；工作区/模型不匹配时忽略。
        val rewindUsage = (state.run.rewindContextUsages[sessionId] as? RewindContextUsage.Ready)?.takeIf {
            it.workspaceRef == state.session.session?.workspaceRef &&
                it.workspacePath == state.session.session?.workspacePath &&
                activeProvider != null &&
                it.estimate.providerId == activeProvider.id &&
                it.estimate.model == activeProvider.effectiveModel
        }?.estimate?.usage
        val contextUsage = rewindUsage ?: state.run.contextUsages[sessionId]?.takeIf {
            it.inputTokens > 0 || state.session.lastInputTokens > 0 || state.run.isBusy
        }
        val tokenProgress = run {
            val contextLimit = contextUsage?.inputBudget?.takeIf { it > 0 } ?: activeModelMetadata?.let {
                ModelContextPolicy.effectiveInputBudget(it)
            } ?: 0
            if (contextLimit > 0) {
                (contextUsage?.inputTokens ?: state.session.lastInputTokens).toFloat() / contextLimit
            } else 0f
        }
        val refreshDashboard: (String) -> Unit = { reason ->
            activeProvider?.let { provider ->
                settingsViewModel?.refreshProviderDashboard(
                    provider,
                    context = state.buildDashboardContext(refreshReason = reason),
                    force = true
                )
            }
        }
        val context = LocalContext.current
        val sendMessage: () -> Unit = {
            val text = state.input.text.trim()
            if (text.isNotEmpty() || state.input.attachments.isNotEmpty()) {
                val pendingAttachments = state.input.attachments
                val modelSupportsVision = state.provider.activeModelMetadata?.supportsVision == true
                val usesPluginAttachmentWorkflow = viewModel.currentSessionUsesPluginAttachmentWorkflow()
                val promptAttachments = if (modelSupportsVision) pendingAttachments.filterNot { it.isImage } else pendingAttachments
                val modelRequest = appendAttachmentsToRequest(context, text, promptAttachments)
                // 插件工作流只从附件列表建立句柄；同一张图不再同时塞进 images，避免重复下发。
                val images = if (modelSupportsVision && !usesPluginAttachmentWorkflow) {
                    pendingAttachments.toAgentImages()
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
                    projectRoot = state.connection.projectRoot,
                    inputImages = images,
                    inputAttachments = pendingAttachments.toAgentAttachments()
                )
                when (result) {
                    EnqueueAgentRequestResult.Accepted -> {
                        viewModel.clearInputDraft()
                        scrollFollow.followBottom = true
                        scrollFollow.scope.launch {
                            delay(0)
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

        ChatInputBar(
            value = state.input.text,
            onValueChange = viewModel::updateInputDraft,
            onSend = sendMessage,
            enterToSend = state.input.enterToSend,
            onStop = { viewModel.stopAgent() },
            isBusy = state.run.isBusy,
            activeProvider = activeProvider,
            providers = state.provider.providers,
            modelMetadata = state.provider.modelMetadata,
            onSelectModel = { p, m -> viewModel.setSessionProviderModel(p, m) },
            currentMode = state.session.mode,
            onToggleMode = { viewModel.setSessionMode(it) },
            currentGoal = state.session.goal,
            onSetGoalPaused = { viewModel.setGoalPaused(it) },
            onClearGoal = { viewModel.clearGoal() },
            reasoningEffort = state.session.reasoningEffort,
            onReasoningEffortChange = { viewModel.setSessionReasoningEffort(it) },
            fastMode = state.session.fastMode,
            onFastModeChange = { viewModel.setSessionFastMode(it) },
            pendingAttachments = state.input.attachments,
            onRemoveAttachment = attachments.removePendingAttachment,
            canUploadFiles = state.provider.canUploadFiles,
            canUploadImages = state.provider.canUploadImages,
            onUploadFile = attachments.pickFiles,
            onUploadImage = attachments.pickImages,
            onTakePhoto = attachments.takePhoto,
            slashCommands = state.input.slashCommands,
            fileMentionState = state.input.fileMentionState,
            onFileMentionOpen = viewModel.fileMention::request,
            onFileMentionDismiss = viewModel.fileMention::dismiss,
            matchFileMentions = viewModel.fileMention::match,
            queuedRequests = state.run.queuedRequests,
            isStoppingPreviousRun = state.run.isCancelling,
            onRemoveQueued = { viewModel.removeQueuedRequest(it) },
            onMoveQueued = { from, to -> viewModel.moveQueuedRequest(from, to) },
            onEditQueued = { overlayState.queuedEditing = it },
            onInterjectQueued = { viewModel.interjectQueuedRequest(it) },
            dashboardState = state.provider.currentDashboardState,
            todoItems = state.session.todoItems,
            sessionId = sessionId.orEmpty(),
            onTodoExpandedChange = onTodoExpandedChange,
            forceCollapseDashboard = state.run.pendingPermission != null ||
                state.run.hasPendingUserQuestion || state.run.pendingPlanApproval != null || imeVisible,
            onDashboardExpandedChange = onDashboardExpandedChange,
            onRefreshDashboard = { refreshDashboard("manual") },
            onRefreshDashboardByButton = { refreshDashboard("button") },
            tokenEstimatePending = state.run.rewindContextUsages[sessionId] is RewindContextUsage.Calculating,
            tokenEstimated = contextUsage?.estimated ?: false,
            tokenProgress = tokenProgress,
            isScrolling = listState.isScrollInProgress,
            forceOpenModelSheet = onboardingStep == OnboardingStep.SIMULATE_CHOOSE_MODEL,
            onSelectModelInOnboarding = onSelectModelInOnboarding,
            onModelSheetDismiss = onDismissModelSheetInOnboarding,
            // 主页模型弹层的「测试」按钮：直接复用设置页的连通性测试链路，状态由弹层自己持有。
            onRunModelTest = settingsViewModel?.let { svm -> { p, m -> svm.runModelTest(p, m) } },
            toolbarExtras = {
                PluginToolbarButtons(
                    entries = pluginToolbarEntries,
                    languageTag = pluginLanguageTag,
                    enabled = !state.run.isBusy,
                    onPluginEntry = onPluginEntry
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .onboardingTarget(OnboardingStep.SEND_MESSAGE)
        )
    }
}
