package com.aicode.feature.agent.presentation.component

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardAction
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardElement
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardRoot
import com.aicode.feature.agent.domain.provider.model.ActionButtonElement
import com.aicode.feature.agent.domain.provider.model.BadgeElement
import com.aicode.feature.agent.domain.provider.model.CardPadding
import com.aicode.feature.agent.domain.provider.model.ColumnElement
import com.aicode.feature.agent.domain.provider.model.ColumnSetElement
import com.aicode.feature.agent.domain.provider.model.ContainerElement
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.DividerElement
import com.aicode.feature.agent.domain.provider.model.FactSetElement
import com.aicode.feature.agent.domain.provider.model.FlowRowElement
import com.aicode.feature.agent.domain.provider.model.GridElement
import com.aicode.feature.agent.domain.provider.model.ImageElement
import com.aicode.feature.agent.domain.provider.model.MetricElement
import com.aicode.feature.agent.domain.provider.model.ProgressBarElement
import com.aicode.feature.agent.domain.provider.model.RowElement
import com.aicode.feature.agent.domain.provider.model.ScrollRowElement
import com.aicode.feature.agent.domain.provider.model.SpacerElement
import com.aicode.feature.agent.domain.provider.model.StatusDotElement
import com.aicode.feature.agent.domain.provider.model.TabElement
import com.aicode.feature.agent.domain.provider.model.TabSetElement
import com.aicode.feature.agent.domain.provider.model.TextBlockElement
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.runtime.CompositionLocalProvider
import com.aicode.feature.agent.domain.provider.model.ActionSubmitElement
import com.aicode.feature.agent.domain.provider.model.CardElement
import com.aicode.feature.agent.domain.provider.model.CodeBlockElement
import com.aicode.feature.agent.domain.provider.model.InputListElement
import com.aicode.feature.agent.domain.provider.model.InputSelectElement
import com.aicode.feature.agent.domain.provider.model.InputTextElement
import com.aicode.feature.agent.domain.provider.model.InputToggleElement
import com.aicode.feature.agent.domain.provider.model.MarkdownBlockElement
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronUp
import compose.icons.FeatherIcons

/**
 * Adaptive Card 原生 Compose 渲染主入口。
 * 统一支持供应商面板（DIY）与插件结构化页面的渲染。
 */
@Composable
fun AdaptiveCardView(
    card: AdaptiveCardRoot,
    isExpanded: Boolean,
    onAction: (AdaptiveCardAction) -> Unit = {},
    onRefresh: () -> Unit = {},
    formState: MutableMap<String, Any>? = null,
    onSubmit: ((actionId: String, commandTemplate: String?, formValues: Map<String, Any>) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    CompositionLocalProvider(
        LocalCardFormState provides formState,
        LocalCardOnSubmit provides onSubmit
    ) {
        if (!isExpanded) {
            // ── 收起态视图 ──
            if (card.compact != null) {
                RenderElement(card.compact, isCompact = true, onAction = onAction, onRefresh = onRefresh, modifier = modifier)
            } else {
                // 自动从 body 提取前 2~3 个主要组件紧凑展示
                Row(
                    modifier = modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(card.gapDp?.dp ?: Spacing.md)
                ) {
                    card.body.take(3).forEach { element ->
                        Box(modifier = Modifier.weight(1f)) {
                            RenderElement(element, isCompact = true, onAction = onAction, onRefresh = onRefresh)
                        }
                    }
                }
            }
        } else {
            // ── 展开态视图 ──
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(card.gapDp?.dp ?: Spacing.sm)
            ) {
                card.body.forEach { element ->
                    RenderElement(element, isCompact = false, onAction = onAction, onRefresh = onRefresh)
                }
            }
        }
    }
}

@Composable
internal fun RenderElement(
    element: AdaptiveCardElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    when (element) {
        is ColumnSetElement -> RenderColumnSet(element, isCompact, onAction, onRefresh, modifier)
        is ColumnElement -> RenderColumn(element, isCompact, onAction, onRefresh, modifier)
        is ContainerElement -> RenderContainer(element, isCompact, onAction, onRefresh, modifier)
        is RowElement -> RenderRow(element, isCompact, onAction, onRefresh, modifier)
        is GridElement -> RenderGrid(element, isCompact, onAction, onRefresh, modifier)
        is FlowRowElement -> RenderFlowRow(element, isCompact, onAction, onRefresh, modifier)
        is ScrollRowElement -> RenderScrollRow(element, isCompact, onAction, onRefresh, modifier)
        is SpacerElement -> RenderSpacer(element, modifier)
        is ImageElement -> RenderImage(element, modifier)
        is TabSetElement -> RenderTabSet(element, isCompact, onAction, onRefresh, modifier)
        is TabElement -> {
            element.items.forEach { child ->
                RenderElement(child, isCompact, onAction, onRefresh)
            }
        }
        is ActionButtonElement -> RenderActionButton(element, onAction, onRefresh, modifier)
        is TextBlockElement -> RenderTextBlock(element, isCompact, modifier)
        is ProgressBarElement -> RenderProgressBar(element, isCompact, modifier)
        is MetricElement -> RenderMetric(element, isCompact, modifier)
        is BadgeElement -> RenderBadge(element, modifier)
        is StatusDotElement -> RenderStatusDot(element, modifier)
        is FactSetElement -> RenderFactSet(element, modifier)
        is DividerElement -> RenderDivider(element, modifier)
        // ── 通用表单与富文本扩展 ──
        is InputTextElement -> RenderInputText(element, modifier)
        is InputSelectElement -> RenderInputSelect(element, modifier)
        is InputToggleElement -> RenderInputToggle(element, modifier)
        is InputListElement -> RenderInputList(element, modifier)
        is CodeBlockElement -> RenderCodeBlock(element, modifier)
        is MarkdownBlockElement -> RenderMarkdownBlock(element, modifier)
        is CardElement -> RenderCard(element, isCompact, onAction, onRefresh, modifier)
        is ActionSubmitElement -> RenderActionSubmit(element, modifier)
    }
}

@Composable
private fun RenderCard(
    element: CardElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(element.expandedDefault) }
    val (styleBg, _) = resolveContainerColors(element.style)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin),
        shape = RoundedCornerShape(Radius.mdLarge),
        color = if (element.style == ContainerStyle.DEFAULT) MaterialTheme.semanticColors.cardSurface else styleBg,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .applyPadding(element.padding ?: CardPadding.all(12))
        ) {
            if (!element.title.isNullOrBlank()) {
                if (element.collapsible) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expanded = !expanded }
                            .padding(bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = element.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (expanded) FeatherIcons.ChevronUp else FeatherIcons.ChevronDown,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    Text(
                        text = element.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
            }
            AnimatedVisibility(visible = !element.collapsible || expanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    element.items.forEach { child ->
                        RenderElement(child, isCompact, onAction, onRefresh)
                    }
                }
            }
        }
    }
}

/** 卡片里打开链接与复制到剪贴板的副作用；`Submit` 由调用方按自身的提交状态分发。 */
@Composable
fun rememberCardSideEffectHandler(): (AdaptiveCardAction) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { action ->
            when (action) {
                is AdaptiveCardAction.OpenUrl -> {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(action.url)).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        context.startActivity(intent)
                    }.onFailure {
                        Toast.makeText(context, context.getString(R.string.common_open_link_failed), Toast.LENGTH_SHORT).show()
                    }
                }
                is AdaptiveCardAction.CopyToClipboard -> {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = ClipData.newPlainText(action.title, action.value)
                    clipboard?.setPrimaryClip(clip)
                    Toast.makeText(context, context.getString(R.string.common_copied_with_title, action.title), Toast.LENGTH_SHORT).show()
                }
                is AdaptiveCardAction.Submit -> Unit
            }
        }
    }
}
