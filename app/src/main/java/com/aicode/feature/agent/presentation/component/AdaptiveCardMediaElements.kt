package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardAction
import com.aicode.feature.agent.domain.provider.model.ActionButtonElement
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.ImageElement
import com.aicode.core.ui.AppIcon

@Composable
internal fun RenderImage(
    element: ImageElement,
    modifier: Modifier = Modifier
) {
    val tintColor = resolveColor(element.color, isSubtle = false)
    val iconModifier = modifier
        .size(pathIconWidth(element), pathIconHeight(element))
        .applyMargin(element.margin)
        .applyPadding(element.padding)
    val iconVector = if (element.path != null) {
        remember(element.path, element.viewBoxWidth, element.viewBoxHeight) {
            runCatching { buildPathIcon(element.path, element.viewBoxWidth, element.viewBoxHeight) }.getOrNull()
        }
    } else {
        element.icon?.let { resolveIcon(it) }
    } ?: return
    AppIcon(
        imageVector = iconVector,
        contentDescription = null,
        modifier = iconModifier,
        tint = tintColor
    )
}

private const val DEFAULT_VIEWBOX = 24f

private fun pathIconWidth(element: ImageElement): Dp {
    val w = element.viewBoxWidth.takeIf { it > 0f } ?: DEFAULT_VIEWBOX
    val h = element.viewBoxHeight.takeIf { it > 0f } ?: DEFAULT_VIEWBOX
    return if (w >= h) element.sizeDp.dp else (element.sizeDp * w / h).dp
}

private fun pathIconHeight(element: ImageElement): Dp {
    val w = element.viewBoxWidth.takeIf { it > 0f } ?: DEFAULT_VIEWBOX
    val h = element.viewBoxHeight.takeIf { it > 0f } ?: DEFAULT_VIEWBOX
    return if (w >= h) (element.sizeDp * h / w).dp else element.sizeDp.dp
}

/** 插件自定义图标：SVG path 按 viewBox 等比缩放，填充色由 tint 决定。 */
private fun buildPathIcon(path: String, viewBoxWidth: Float, viewBoxHeight: Float): ImageVector {
    return ImageVector.Builder(
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = viewBoxWidth.takeIf { it > 0f } ?: DEFAULT_VIEWBOX,
        viewportHeight = viewBoxHeight.takeIf { it > 0f } ?: DEFAULT_VIEWBOX
    )
        .addPath(pathData = addPathNodes(path), fill = SolidColor(Color.Black))
        .build()
}

@Composable
internal fun RenderActionButton(
    element: ActionButtonElement,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val (bgColor, _) = resolveContainerColors(element.style)
    val fgColor = resolveColor(element.color, false)
    val effectiveBg = if (element.style == ContainerStyle.DEFAULT) {
        fgColor.copy(alpha = 0.12f)
    } else {
        bgColor
    }

    val actionType = element.actionType.lowercase()
    val isRefresh = actionType == "refresh"

    val action: AdaptiveCardAction? = when (actionType) {
        "refresh" -> null
        "submit", "callback" -> AdaptiveCardAction.Submit(element.title, element.id ?: element.title)
        "copy", "copytoclipboard" -> element.value?.takeIf { it.isNotBlank() }
            ?.let { AdaptiveCardAction.CopyToClipboard(element.title, it) }
        else -> element.url?.takeIf { it.isNotBlank() }
            ?.let { AdaptiveCardAction.OpenUrl(element.title, it, element.icon) }
    }
    if (!isRefresh && action == null) return

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(Radius.sm))
            .applyMargin(element.margin)
            .applyPadding(element.padding)
            .clickable { if (isRefresh) onRefresh() else action?.let(onAction) },
        shape = RoundedCornerShape(Radius.sm),
        color = effectiveBg,
        border = if (element.style == ContainerStyle.DEFAULT) null
            else androidx.compose.foundation.BorderStroke(1.dp, fgColor.copy(alpha = 0.3f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val iconVector = element.icon?.let { resolveIcon(it) }
            if (iconVector != null) {
                AppIcon(
                    imageVector = iconVector,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = fgColor
                )
            }
            Text(
                text = element.title,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                fontWeight = FontWeight.Medium,
                color = fgColor
            )
        }
    }
}
