package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardAction
import com.aicode.feature.agent.domain.provider.model.ActionButtonElement
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.ImageElement

@Composable
internal fun RenderImage(
    element: ImageElement,
    modifier: Modifier = Modifier
) {
    val iconVector = element.icon?.let { resolveIcon(it) } ?: return
    val tintColor = resolveColor(element.color, isSubtle = false)
    Icon(
        imageVector = iconVector,
        contentDescription = null,
        modifier = modifier
            .size(element.sizeDp.dp)
            .applyMargin(element.margin)
            .applyPadding(element.padding),
        tint = tintColor
    )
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
                Icon(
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
