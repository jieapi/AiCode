package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.featherIcon
import com.aicode.core.ui.featherIconName
import com.aicode.feature.agent.domain.provider.model.CardColor
import com.aicode.feature.agent.domain.provider.model.CardPadding
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.SpacingSize
import com.aicode.feature.agent.domain.provider.model.TextSize
import com.aicode.feature.agent.domain.provider.model.TextWeight

/** 卡片 icon 名的语义别名，优先于 Feather 原名；其余名称直接查全量 Feather 表。 */
private val CARD_ICON_ALIASES = mapOf(
    "link" to "external-link",
    "question" to "help-circle",
    "help" to "help-circle",
    "timer" to "clock",
    "time" to "clock",
    "db" to "database",
    "storage" to "database",
    "barchart" to "bar-chart",
    "chart" to "bar-chart-2",
    "stats" to "bar-chart-2",
    "pulse" to "activity"
)

internal fun resolveIcon(name: String): androidx.compose.ui.graphics.vector.ImageVector? {
    val key = featherIconName(name)
    return CARD_ICON_ALIASES[key]?.let(::featherIcon) ?: featherIcon(key)
}

@Composable
internal fun resolveColor(color: CardColor, isSubtle: Boolean): Color {
    if (isSubtle && color == CardColor.Default) {
        return MaterialTheme.colorScheme.onSurfaceVariant
    }
    return when (color) {
        CardColor.Default -> MaterialTheme.colorScheme.onSurface
        CardColor.Subtle -> MaterialTheme.colorScheme.onSurfaceVariant
        CardColor.Accent -> MaterialTheme.colorScheme.primary
        CardColor.Good -> MaterialTheme.semanticColors.success
        CardColor.Warning -> MaterialTheme.semanticColors.warning
        CardColor.Attention -> MaterialTheme.colorScheme.error
        is CardColor.Custom -> parseHexColor(color.hex) ?: MaterialTheme.colorScheme.primary
    }
}

@Composable
internal fun resolveContainerColors(style: ContainerStyle): Pair<Color, Color> {
    return when (style) {
        ContainerStyle.SUBTLE -> Pair(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        )
        ContainerStyle.EMPHASIS -> Pair(
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
            MaterialTheme.colorScheme.outlineVariant
        )
        ContainerStyle.GOOD -> Pair(
            MaterialTheme.semanticColors.success.copy(alpha = 0.12f),
            MaterialTheme.semanticColors.success.copy(alpha = 0.3f)
        )
        ContainerStyle.WARNING -> Pair(
            MaterialTheme.semanticColors.warning.copy(alpha = 0.12f),
            MaterialTheme.semanticColors.warning.copy(alpha = 0.3f)
        )
        ContainerStyle.ATTENTION -> Pair(
            MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
            MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
        )
        ContainerStyle.ACCENT -> Pair(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
            MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
        )
        ContainerStyle.DEFAULT -> Pair(
            Color.Transparent,
            Color.Transparent
        )
    }
}

internal fun Modifier.applyPadding(padding: CardPadding?): Modifier {
    if (padding == null || padding.isZero) return this
    return this.padding(
        start = padding.left.dp,
        top = padding.top.dp,
        end = padding.right.dp,
        bottom = padding.bottom.dp
    )
}

internal fun Modifier.applyMargin(margin: CardPadding?): Modifier {
    return applyPadding(margin)
}

internal fun Modifier.applyConstraints(
    minWidthDp: Int? = null,
    maxWidthDp: Int? = null,
    minHeightDp: Int? = null,
    maxHeightDp: Int? = null
): Modifier {
    var modifier = this
    if (minWidthDp != null || maxWidthDp != null) {
        modifier = modifier.widthIn(
            min = minWidthDp?.dp ?: Dp.Unspecified,
            max = maxWidthDp?.dp ?: Dp.Unspecified
        )
    }
    if (minHeightDp != null || maxHeightDp != null) {
        modifier = modifier.heightIn(
            min = minHeightDp?.dp ?: Dp.Unspecified,
            max = maxHeightDp?.dp ?: Dp.Unspecified
        )
    }
    return modifier
}

internal fun resolveFontSize(size: TextSize): TextUnit {
    return when (size) {
        TextSize.MICRO -> 10.sp
        TextSize.SMALL -> 12.sp
        TextSize.DEFAULT -> 14.sp
        TextSize.MEDIUM -> 16.sp
        TextSize.LARGE -> 18.sp
        TextSize.EXTRA_LARGE -> 22.sp
    }
}

internal fun resolveFontWeight(weight: TextWeight): FontWeight {
    return when (weight) {
        TextWeight.LIGHTER -> FontWeight.Light
        TextWeight.DEFAULT -> FontWeight.Normal
        TextWeight.BOLDER -> FontWeight.Bold
    }
}

internal fun resolveSpacing(spacing: SpacingSize): Dp {
    return when (spacing) {
        SpacingSize.NONE -> 0.dp
        SpacingSize.SMALL -> Spacing.xs
        SpacingSize.MEDIUM -> Spacing.sm
        SpacingSize.LARGE -> Spacing.md
    }
}

internal fun parseHexColor(hex: String): Color? {
    return runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrNull()
}
