package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Brand
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.ThemeIcon
import com.aicode.core.theme.ThemeIconRole
import com.aicode.core.theme.semanticColors
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.provider.ReasoningProtocol
import com.aicode.feature.agent.domain.provider.reasoningCapabilityOf
import com.aicode.feature.agent.domain.provider.reasoningProtocolOf
import com.aicode.feature.agent.domain.provider.model.ProviderType
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Square

/** 模型与模式工具条：左侧模式胶囊 / 模型选择 / 思考强度，右侧插件入口、「+」附件与发送/停止按钮。 */
@Composable
internal fun ChatInputToolbar(
    state: ChatInputState,
    actions: ChatInputActions,
    onOpenAttachments: () -> Unit,
    extras: @Composable () -> Unit = {}
) {
    val hasContent = state.value.isNotBlank() || state.pendingAttachments.isNotEmpty()
    val canSend = hasContent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val colors = MaterialTheme.colorScheme
            val semantic = MaterialTheme.semanticColors
            val (modeColor, modeTextColor) = when (state.currentMode) {
                AgentMode.PLAN -> colors.primaryContainer to colors.onPrimaryContainer
                AgentMode.AUTO -> semantic.warningContainer to semantic.onWarningContainer
                AgentMode.BUILD -> semantic.successContainer to semantic.onSuccessContainer
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = modeColor,
                modifier = Modifier
                    .onboardingTarget(OnboardingStep.AUTO_MODE)
                    .clickable {
                        val nextMode = when (state.currentMode) {
                            AgentMode.BUILD -> AgentMode.PLAN
                            AgentMode.PLAN -> AgentMode.AUTO
                            AgentMode.AUTO -> AgentMode.BUILD
                        }
                        actions.onToggleMode(nextMode)
                    }
            ) {
                Box(
                    modifier = Modifier
                        .width(46.dp)
                        .padding(vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.currentMode.name,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = modeTextColor
                        )
                    )
                }
            }
            Spacer(Modifier.width(Spacing.xs))

            ModelIconButton(
                provider = state.activeProvider,
                providers = state.providers,
                modelMetadata = state.modelMetadata,
                onSelectModel = actions.onSelectModel,
                forceOpenSheet = state.forceOpenModelSheet,
                onSelectSuccessInOnboarding = actions.onSelectModelInOnboarding,
                onSheetDismiss = actions.onModelSheetDismiss,
                runModelTest = actions.onRunModelTest,
                modifier = Modifier.onboardingTarget(OnboardingStep.OPEN_MODEL_PICKER)
            )

            // 思考能力与实际请求同源：已知就只列真实档位，未知（中转站改名 / 自定义模型）
            // 才退回全部档位并由弹层标注「可能不生效」。
            val capability = reasoningCapabilityOf(state.activeProvider, state.activeProvider?.effectiveModel.orEmpty(), state.modelMetadata)
            val hasReasoningControl = !capability.isKnown ||
                capability.levels.isNotEmpty() || capability.canDisable
            if (hasReasoningControl || state.activeProvider?.type == ProviderType.OPENAI) {
                ReasoningEffortSelector(
                    effort = state.reasoningEffort,
                    capability = capability,
                    protocol = state.activeProvider?.let { reasoningProtocolOf(it) } ?: ReasoningProtocol.OPENAI_CHAT,
                    model = state.activeProvider?.effectiveModel.orEmpty(),
                    onChange = actions.onReasoningEffortChange,
                    fastMode = state.fastMode,
                    showFastMode = state.activeProvider?.type == ProviderType.OPENAI,
                    onFastModeChange = actions.onFastModeChange,
                    enabled = !state.isBusy
                )
            }
        }
        extras()
        UploadIconButton(
            enabled = !state.isBusy,
            icon = FeatherIcons.Plus,
            iconKey = "chat.add",
            contentDescription = stringResource(R.string.chat_add_attachment),
            onClick = onOpenAttachments
        )
        SendButton(canSend = canSend, hasContent = hasContent, isBusy = state.isBusy, tokenProgress = state.tokenProgress, tokenEstimated = state.tokenEstimated, tokenEstimatePending = state.tokenEstimatePending, onSend = actions.onSend, onStop = actions.onStop)
    }
}

@Composable
internal fun UploadIconButton(
    enabled: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    iconKey: String? = null,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp)
    ) {
        val tint = MaterialTheme.colorScheme.onSurfaceVariant
        if (iconKey != null && enabled) {
            ThemeIcon(
                key = iconKey,
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else tint.copy(alpha = 0.38f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
internal fun SendButton(
    canSend: Boolean,
    hasContent: Boolean,
    isBusy: Boolean,
    tokenProgress: Float,
    tokenEstimated: Boolean,
    tokenEstimatePending: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    // AI 工作中：输入框为空显示停止按钮；有内容显示橙色发送（消息排队发送）；空闲时按常规发送按钮
    val showStop = isBusy && !hasContent
    val clickable = showStop || canSend
    val colors = MaterialTheme.colorScheme
    val buttonColor = when {
        showStop -> colors.error
        isBusy -> Brand.Orange
        canSend -> colors.primary
        else -> colors.onSurface.copy(alpha = 0.08f)
    }
    // 相对亮度约 0.18 时黑白前景的对比度相等，不用 App 明暗模式判断按钮图标颜色。
    val iconTint = when {
        !clickable -> colors.onSurface.copy(alpha = 0.38f)
        buttonColor.luminance() >= 0.18f -> Color.Black
        else -> Color.White
    }
    val arcColor = (if (clickable) buttonColor else colors.onSurfaceVariant).copy(alpha = 0.85f)
    val clampedProgress = tokenProgress.coerceIn(0f, 1f)
    Box(
        modifier = Modifier
            .padding(Spacing.xs)
            .size(44.dp),
        contentAlignment = Alignment.Center
    ) {
        if (tokenEstimatePending) {
            val pendingLabel = stringResource(R.string.chat_context_usage_calculating)
            CircularProgressIndicator(
                modifier = Modifier.size(44.dp).semantics { contentDescription = pendingLabel },
                color = arcColor,
                strokeWidth = 3.dp
            )
        } else if (clampedProgress > 0f) {
            val usageLabel = stringResource(
                if (tokenEstimated) R.string.chat_context_usage_estimated else R.string.chat_context_usage,
                (clampedProgress * 100).toInt()
            )
            Canvas(
                modifier = Modifier
                    .size(44.dp)
                    // 上下文用量只靠这圈弧表达，给读屏补上百分比。
                    .semantics { contentDescription = usageLabel }
            ) {
                val stroke = 3.dp.toPx()
                val arcSize = size.minDimension - stroke
                val topLeft = androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f)
                drawArc(
                    color = arcColor,
                    startAngle = -90f,
                    sweepAngle = 360f * clampedProgress,
                    useCenter = false,
                    topLeft = topLeft,
                    size = androidx.compose.ui.geometry.Size(arcSize, arcSize),
                    style = Stroke(width = stroke, cap = StrokeCap.Round)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(buttonColor)
                .clickable(enabled = clickable, onClick = if (showStop) onStop else onSend),
            contentAlignment = Alignment.Center
        ) {
            if (isBusy) {
                Icon(
                    imageVector = if (showStop) FeatherIcons.Square else FeatherIcons.ArrowUp,
                    contentDescription = stringResource(if (showStop) R.string.chat_stop else R.string.chat_send),
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                ThemeIcon(
                    key = "chat.idleSend",
                    imageVector = FeatherIcons.ArrowUp,
                    contentDescription = stringResource(R.string.chat_send),
                    tint = iconTint,
                    modifier = Modifier.size(18.dp),
                    role = if (canSend) ThemeIconRole.NORMAL else ThemeIconRole.MUTED
                )
            }
        }
    }
}
