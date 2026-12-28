package com.aicode.feature.agent.presentation.component

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aicode.core.theme.Motion
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.feature.agent.domain.model.AgentUIMessage
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.QueuedRequest
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowDown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 悬浮层（横幅/面板/输入框）与最后一条消息的间距。 */
internal val FLOATING_LAYER_GAP_DP = 8.dp

/** 滚动到底部按钮直径（dp）。 */
private const val SCROLL_TO_BOTTOM_BTN_SIZE = 34

/** 聊天页本地弹层状态：消息菜单、编辑消息与编辑排队请求。 */
@Stable
internal class ChatOverlayState {
    var messageForMenu by mutableStateOf<AgentUIMessage?>(null)
    var editingMessage by mutableStateOf<AgentUIMessage?>(null)
    var queuedEditing by mutableStateOf<QueuedRequest?>(null)
}

@Composable
internal fun rememberChatOverlayState(): ChatOverlayState = remember { ChatOverlayState() }

/** 文件卡片点击用系统 app 打开：重取/拷贝需要在 IO 线程跑（远程模式要下载），故由这里注入协程。 */
@Composable
internal fun rememberAttachmentOpener(
    viewModel: AIAgentViewModel,
    scope: CoroutineScope
): AttachmentOpener {
    val context = LocalContext.current
    return remember(viewModel.fileAccess, context) {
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

private data class QuestionPanelState(
    val question: com.aicode.feature.agent.domain.tool.question.PendingUserQuestion,
    val sourceLabel: String?,
    val external: Boolean
)

/**
 * 悬浮在输入框上方的状态面板：上传进度、提问面板、计划审批。
 * 由悬浮层 Column 调用，展开时由调用方联动折叠余额/待办面板，避免输入框被双重顶开。
 */
@Composable
internal fun ColumnScope.ChatFloatingPanels(
    state: ChatPanelState,
    viewModel: AIAgentViewModel,
    uploadingCount: Int,
    dashboardCollapseActive: Boolean,
    floatingPanelAlpha: Float
) {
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

    val questionPanelState = state.run.activeExternalPendingQuestion?.let { pending ->
        QuestionPanelState(
            question = pending.toPendingUserQuestion(),
            sourceLabel = pending.pluginName,
            external = true
        )
    } ?: state.run.pendingQuestion?.let { question ->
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
        questionForPanel?.let { panel ->
            AskUserQuestionPanel(
                question = panel.question,
                sourceLabel = panel.sourceLabel,
                onConfirm = { answer ->
                    if (panel.external) {
                        viewModel.resolveExternalQuestion(panel.question.id, answer)
                    } else {
                        viewModel.resolveUserQuestion(panel.question.id, answer)
                    }
                    Unit
                },
                onSkip = {
                    val answer = UserQuestionAnswer(emptyList())
                    if (panel.external) {
                        viewModel.resolveExternalQuestion(panel.question.id, answer)
                    } else {
                        viewModel.resolveUserQuestion(panel.question.id, answer)
                    }
                    Unit
                },
                forceCollapse = dashboardCollapseActive
            )
        }
    }

    val planApproval = state.run.pendingPlanApproval
    val planForPanel = rememberLastNonNull(planApproval)
    AnimatedVisibility(
        visible = planApproval != null,
        modifier = Modifier.graphicsLayer { alpha = floatingPanelAlpha },
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically()
    ) {
        planForPanel?.let { panel ->
            PlanApprovalPanel(
                state = panel,
                onApprove = { viewModel.approvePlanAndBuild(panel.id) },
                onRefine = { viewModel.refinePlan(panel.id) },
                forceCollapse = dashboardCollapseActive,
                sessionTitle = state.run.pendingPlanApprovalSessionTitle
            )
        }
    }
}

/**
 * 悬浮授权弹窗与滚动到底部按钮：独立于底栏排版流，悬浮于输入框上方，
 * 避免撑大底栏高度导致消息列表被顶上去；用户上下滑动消息列表时跟随透明弱化。
 */
@Composable
internal fun BoxScope.ChatBottomOverlays(
    state: ChatPanelState,
    viewModel: AIAgentViewModel,
    floatingLayerHeightPx: Int,
    dashboardCollapseActive: Boolean,
    listState: LazyListState,
    scrollFollow: ChatScrollFollowState,
    scope: CoroutineScope
) {
    val density = LocalDensity.current
    val permissionForPanel = rememberLastNonNull(state.run.pendingPermission)
    var permissionPanelHeightPx by remember { mutableStateOf(0) }
    AnimatedVisibility(
        visible = state.run.pendingPermission != null,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .padding(bottom = with(density) { floatingLayerHeightPx.toDp() } + Spacing.xs)
            .onGloballyPositioned {
                permissionPanelHeightPx = if (state.run.pendingPermission != null) it.size.height else 0
            },
        enter = fadeIn(tween(Motion.DURATION_LONG_MS)) +
            slideInVertically(tween(Motion.DURATION_LONG_MS)) { it / 3 } +
            scaleIn(initialScale = 0.96f, animationSpec = tween(Motion.DURATION_LONG_MS)),
        exit = fadeOut(tween(Motion.DURATION_EXIT_MS)) +
            slideOutVertically(tween(Motion.DURATION_EXIT_MS)) { it / 3 } +
            scaleOut(targetScale = 0.96f, animationSpec = tween(Motion.DURATION_EXIT_MS))
    ) {
        permissionForPanel?.let { request ->
            ToolPermissionPanel(
                request = request,
                onChoice = { choice -> viewModel.resolveToolPermission(request.id, choice) },
                sessionTitle = state.run.pendingPermissionSessionTitle,
                forceCollapse = dashboardCollapseActive,
                isScrolling = listState.isScrollInProgress
            )
        }
    }

    // 滚动到底部按钮：悬浮在输入框右上角上方（避让底栏及可能悬浮的授权弹窗），离底超过半屏时
    // 显示，不看滚动方向——往上翻历史后停住恰恰是最需要一键回底的时刻；滚动时跟随输入框淡出。
    val permissionOffsetPx = with(density) {
        if (state.run.pendingPermission != null) permissionPanelHeightPx + Spacing.xs.toPx() else 0f
    }
    AnimatedVisibility(
        visible = scrollFollow.isFarFromBottom.value,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = Spacing.lg)
            .padding(
                bottom = with(density) {
                    (floatingLayerHeightPx + permissionOffsetPx + FLOATING_LAYER_GAP_DP.toPx()).toDp()
                }
            )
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
}

/** 回滚选项、消息操作与编辑消息等对话框/底部弹层。 */
@Composable
internal fun ChatDialogOverlays(
    state: ChatPanelState,
    overlayState: ChatOverlayState,
    viewModel: AIAgentViewModel,
    messages: List<AgentUIMessage>
) {
    state.run.targetRewindMessageId?.let { targetId ->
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

    overlayState.messageForMenu?.let { message ->
        val clipboard = LocalClipboard.current
        val copyScope = rememberCoroutineScope()
        MessageActionsBottomSheet(
            message = message,
            onDismiss = { overlayState.messageForMenu = null },
            onEditClick = { overlayState.editingMessage = message },
            onCopyClick = {
                copyScope.launch {
                    clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("message", message.content)))
                }
            },
            onForkClick = { viewModel.forkFromMessage(message.id) },
            onDeleteClick = { viewModel.deleteMessage(message.id) }
        )
    }

    overlayState.editingMessage?.let { message ->
        EditMessageDialog(
            initialText = message.content,
            onDismiss = { overlayState.editingMessage = null },
            onConfirm = { newContent ->
                viewModel.updateMessageContent(message.id, newContent)
                overlayState.editingMessage = null
            }
        )
    }

    overlayState.queuedEditing?.let { req ->
        EditMessageDialog(
            initialText = req.request,
            onDismiss = { overlayState.queuedEditing = null },
            onConfirm = { newContent ->
                viewModel.updateQueuedRequest(req.id, newContent)
                overlayState.queuedEditing = null
            }
        )
    }
}

/**
 * 检查点回退进行中的全屏遮罩：显示进度并拦截操作，直到回退（恢复文件与撤销对话）完成。
 *
 * 用 [Dialog] 而不是组合内的 overlay Box：Dialog 是独立 window，能覆盖顶栏与系统栏，
 * 平板上也不会只盖住聊天列。远程模式下恢复文件经 SFTP 逐个读写，改动多时可能持续数秒以上；
 * 没有遮罩的话点完选项后界面毫无反应，用户会以为操作没生效。
 */
@Composable
internal fun ChatRewindProgressOverlay(visible: Boolean) {
    if (!visible) return
    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            // 不设则 dialog window 是 WRAP_CONTENT，内容铺不满屏
            usePlatformDefaultWidth = false,
            // 不设则内容被系统栏 inset 挤进安全区，遮罩盖不到顶栏与系统栏
            decorFitsSystemWindows = false,
            // 回退中不允许用返回键或点击外部关闭，也不允许操作下层界面
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(Radius.mdLarge),
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.lg),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.height(Spacing.md))
                    Text(
                        text = stringResource(R.string.checkpoint_rewinding),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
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
