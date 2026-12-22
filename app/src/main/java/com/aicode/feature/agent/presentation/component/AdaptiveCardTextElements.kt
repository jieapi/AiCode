package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.agent.domain.provider.model.BadgeElement
import com.aicode.feature.agent.domain.provider.model.CardColor
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.MetricElement
import com.aicode.feature.agent.domain.provider.model.ProgressBarElement
import com.aicode.feature.agent.domain.provider.model.StatusDotElement
import com.aicode.feature.agent.domain.provider.model.TextBlockElement
import com.aicode.feature.agent.domain.provider.model.TextSize
import androidx.compose.ui.text.font.FontFamily
import com.aicode.core.ui.MarkdownContent
import com.aicode.feature.agent.domain.provider.model.CodeBlockElement
import com.aicode.feature.agent.domain.provider.model.MarkdownBlockElement
import com.aicode.feature.settings.domain.parser.AdaptiveCardParser

private const val BADGE_FONT_SP = 11f

@Composable
internal fun RenderTextBlock(
    element: TextBlockElement,
    isCompact: Boolean,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = true
) {
    val textColor = resolveColor(element.color, isSubtle = element.isSubtle)
    val fontSize = element.fontSizeSp?.sp
        ?: if (isCompact && element.size == TextSize.DEFAULT) 12.sp else resolveFontSize(element.size)
    val fontWeight = resolveFontWeight(element.weight)
    val lineHeight = element.lineHeightSp?.sp ?: TextUnit.Unspecified
    val textAlign = when (element.horizontalAlignment?.trim()?.lowercase()) {
        "center" -> TextAlign.Center
        "right", "end" -> TextAlign.End
        "justify" -> TextAlign.Justify
        else -> TextAlign.Start
    }
    val textModifier = if (fillWidth && element.horizontalAlignment != null) {
        modifier.fillMaxWidth()
    } else {
        modifier
    }
        .applyMargin(element.margin)
        .applyPadding(element.padding)

    Text(
        text = element.text,
        modifier = textModifier,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = fontWeight,
        color = textColor,
        textAlign = textAlign,
        textDecoration = if (element.strike) TextDecoration.LineThrough else null,
        maxLines = element.maxLines ?: if (isCompact) 1 else 3,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun RenderProgressBar(
    element: ProgressBarElement,
    isCompact: Boolean,
    modifier: Modifier = Modifier
) {
    val activeColor = resolveColor(element.color, isSubtle = false)
    val trackBgColor = element.trackColor?.let { parseHexColor(it) }
        ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

    val targetFraction = (element.value / 100f).coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(if (element.animated) 300 else 0),
        label = "progressBarFraction"
    )

    val heightDp = if (isCompact) 4.dp else element.heightDp.dp
    val shape = if (element.cornerRadiusDp != null) {
        RoundedCornerShape(element.cornerRadiusDp.dp)
    } else {
        CircleShape
    }

    val displayText = when {
        !element.text.isNullOrBlank() -> element.text
        element.showPercent -> "${element.value.toInt()}%"
        else -> null
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin)
            .height(heightDp)
            .clip(shape)
            .background(trackBgColor),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction = animatedFraction)
                .fillMaxHeight()
                .clip(shape)
                .background(activeColor)
        )

        if (!displayText.isNullOrBlank() && !isCompact) {
            val textCol = element.textColor?.let { resolveColor(it, false) }
                ?: if (element.value > 50f) Color.White else MaterialTheme.colorScheme.onSurface
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = displayText,
                    fontSize = (element.heightDp * 0.7f).coerceIn(9f, 12f).sp,
                    fontWeight = FontWeight.Bold,
                    color = textCol,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun RenderMetric(
    element: MetricElement,
    isCompact: Boolean,
    modifier: Modifier = Modifier
) {
    val activeColor = resolveColor(element.color, isSubtle = false)

    if (isCompact) {
        // 收起态下的指标呈现
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (element.label.isNotBlank()) {
                    Text(
                        text = element.label,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                val displayVal = if (element.value.isNotBlank()) element.value else "${element.percent?.toInt() ?: 0}%"
                Text(
                    text = displayVal,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                    fontWeight = FontWeight.Bold,
                    color = activeColor
                )
            }
            if (element.percent != null) {
                RenderProgressBar(
                    ProgressBarElement(value = element.percent, color = element.color, heightDp = 4),
                    isCompact = true
                )
            }
        }
    } else {
        // 展开态下的卡片呈现
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (element.label.isNotBlank()) {
                Text(
                    text = element.label,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (element.percent != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val displayVal = if (element.value.isNotBlank()) element.value else "${element.percent.toInt()}%"
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = displayVal,
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp),
                            fontWeight = FontWeight.Bold,
                            color = activeColor
                        )
                        RenderTrendBadge(element.trend)
                    }
                }
                RenderProgressBar(
                    ProgressBarElement(value = element.percent, color = element.color, heightDp = 6),
                    isCompact = false
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = element.value,
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
                        fontWeight = FontWeight.Bold,
                        color = if (element.color != CardColor.Default) activeColor else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (element.unit.isNotBlank()) {
                        Text(
                            text = element.unit,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    RenderTrendBadge(element.trend)
                }
            }

            if (element.subText.isNotBlank()) {
                Text(
                    text = element.subText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RenderTrendBadge(trend: String?) {
    if (trend.isNullOrBlank()) return
    when (trend.trim().lowercase()) {
        "up" -> Text(
            text = "▲",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.semanticColors.success
        )
        "down" -> Text(
            text = "▼",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.error
        )
    }
}

@Composable
internal fun RenderBadge(
    element: BadgeElement,
    modifier: Modifier = Modifier
) {
    val (bgColor, borderColor) = resolveContainerColors(element.style)
    val fontSize = (element.fontSizeSp ?: BADGE_FONT_SP).sp
    val textColor = when (element.style) {
        ContainerStyle.GOOD -> MaterialTheme.semanticColors.success
        ContainerStyle.WARNING -> MaterialTheme.semanticColors.warning
        ContainerStyle.ATTENTION -> MaterialTheme.colorScheme.error
        ContainerStyle.ACCENT -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(Radius.xs))
            .background(bgColor)
            .then(if (element.border) Modifier.border(1.dp, borderColor, RoundedCornerShape(Radius.xs)) else Modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            val iconVector = element.icon?.let { resolveIcon(it) }
            if (iconVector != null) {
                Icon(
                    imageVector = iconVector,
                    contentDescription = null,
                    modifier = Modifier.size(fontSize.value.dp),
                    tint = textColor
                )
            }
            Text(
                text = element.text,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = fontSize),
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
        }
    }
}

@Composable
internal fun RenderStatusDot(
    element: StatusDotElement,
    modifier: Modifier = Modifier
) {
    val dotColor = resolveColor(element.color, isSubtle = false)
    Box(
        modifier = modifier
            .size(element.sizeDp.dp)
            .clip(CircleShape)
            .background(dotColor)
    )
}

// ════════════════════════════════════════════════════════════════
// 通用结构化表单与富组件原生渲染（支持插件与自定义面板）
// ════════════════════════════════════════════════════════════════

@Composable
internal fun RenderCodeBlock(
    element: CodeBlockElement,
    modifier: Modifier = Modifier
) {
    val formState = LocalCardFormState.current
    val codeToShow = if (formState != null && element.code.contains("$")) {
        AdaptiveCardParser.interpolate(element.code, formState.toMap())
    } else {
        element.code
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1E1E1E))
            .padding(Spacing.md)
    ) {
        Text(
            text = codeToShow,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                lineHeight = 19.sp
            ),
            color = Color(0xFFD4D4D4)
        )
    }
}

@Composable
internal fun RenderMarkdownBlock(
    element: MarkdownBlockElement,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxWidth()) {
        MarkdownContent(
            text = element.content,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
