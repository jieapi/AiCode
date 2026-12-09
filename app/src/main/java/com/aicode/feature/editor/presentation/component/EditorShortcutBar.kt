package com.aicode.feature.editor.presentation.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.feature.editor.domain.model.EditorShortcutAction
import com.aicode.feature.editor.domain.model.EditorShortcutBarConfig
import com.aicode.feature.editor.domain.model.EditorShortcutBarGroup
import com.aicode.feature.editor.domain.model.EditorShortcutBarItem
import com.aicode.feature.editor.presentation.barText
import com.aicode.feature.editor.presentation.icon
import com.aicode.feature.editor.presentation.labelRes

private val ShortcutKeyHeight = 40.dp
private val ShortcutKeyMinWidth = 44.dp
private val ShortcutKeyMaxWidth = 160.dp
private val ShortcutKeySpacing = Spacing.xs
private val ShortcutBarHorizontalPadding = Spacing.sm
private val ShortcutBarMaxExpandedHeight = 260.dp
private val ShortcutBarSwipeThreshold = 24.dp

/**
 * 编辑器底部快捷功能栏：收起时只显示当前分组第一行，上滑展开分组标签和完整按键网格。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorShortcutBar(
    config: EditorShortcutBarConfig,
    activeGroupId: String?,
    onSelectGroup: (String) -> Unit,
    onAction: (EditorShortcutAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val fallbackGroup = config.groupById(activeGroupId) ?: config.groups.firstOrNull() ?: return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var selectedGroupId by rememberSaveable { mutableStateOf(fallbackGroup.id) }
    LaunchedEffect(activeGroupId) {
        if (activeGroupId != null) selectedGroupId = activeGroupId
    }
    val group = config.groupById(selectedGroupId) ?: fallbackGroup
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val maxExpandedHeight = with(LocalConfiguration.current) {
        (screenHeightDp.dp * 0.32f).coerceIn(180.dp, ShortcutBarMaxExpandedHeight)
    }

    val swipeModifier = Modifier.pointerInput(expanded) {
        var total = 0f
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onVerticalDrag = { change, dragAmount ->
                total += dragAmount
                change.consume()
            },
            onDragEnd = {
                val threshold = with(density) { ShortcutBarSwipeThreshold.toPx() }
                val target = when {
                    total < -threshold -> true
                    total > threshold -> false
                    else -> expanded
                }
                if (target != expanded) {
                    haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                    expanded = target
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .then(if (expanded) Modifier else swipeModifier)
            .animateContentSize(alignment = Alignment.BottomCenter)
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut()
        ) {
            ShortcutGroupTabs(
                groups = config.groups,
                activeGroupId = group.id,
                onSelectGroup = { id ->
                    selectedGroupId = id
                    onSelectGroup(id)
                },
                onSwipeDown = { expanded = false }
            )
        }

        if (group.items.isEmpty()) {
            Text(
                text = stringResource(R.string.editor_shortcut_bar_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (expanded) {
                            Modifier
                                .heightIn(max = maxExpandedHeight)
                                .verticalScroll(rememberScrollState())
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = ShortcutBarHorizontalPadding, vertical = Spacing.xs)
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    horizontalArrangement = Arrangement.spacedBy(ShortcutKeySpacing),
                    verticalArrangement = Arrangement.spacedBy(ShortcutKeySpacing)
                ) {
                    group.items.forEach { item ->
                        ShortcutKey(item = item, onAction = onAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutGroupTabs(
    groups: List<EditorShortcutBarGroup>,
    activeGroupId: String,
    onSelectGroup: (String) -> Unit,
    onSwipeDown: () -> Unit
) {
    val density = LocalDensity.current
    val swipeModifier = Modifier.pointerInput(Unit) {
        var total = 0f
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onVerticalDrag = { change, amount ->
                total += amount
                change.consume()
            },
            onDragEnd = {
                val threshold = with(density) { ShortcutBarSwipeThreshold.toPx() }
                if (total > threshold) onSwipeDown()
            }
        )
    }
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .then(swipeModifier),
        contentPadding = PaddingValues(horizontal = ShortcutBarHorizontalPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(groups, key = { it.id }) { group ->
            val selected = group.id == activeGroupId
            val label = group.name.ifBlank { stringResource(R.string.editor_shortcut_default_group) }
            Column(
                modifier = Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelectGroup(group.id) }
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1
                )
                Box(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .width(32.dp)
                        .height(2.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary else Color.Transparent
                        )
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShortcutKey(
    item: EditorShortcutBarItem,
    onAction: (EditorShortcutAction) -> Unit
) {
    val shape = RoundedCornerShape(Radius.sm)
    val haptics = LocalHapticFeedback.current
    val label = stringResource(item.action.kind.labelRes())
    val longPress = item.longPressAction
    val clickModifier = if (longPress == null) {
        Modifier.clickable { onAction(item.action) }
    } else {
        Modifier.combinedClickable(
            onClick = { onAction(item.action) },
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onAction(longPress)
            }
        )
    }
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = ShortcutKeyMinWidth, minHeight = ShortcutKeyHeight)
            .widthIn(max = ShortcutKeyMaxWidth)
            .clip(shape)
            .then(clickModifier)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        val text = item.action.barText()
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false
            )
        } else {
            val icon = item.action.kind.icon()
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

