package com.aicode.feature.agent.presentation.component

import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardAction
import com.aicode.feature.agent.domain.provider.model.CardColor
import com.aicode.feature.agent.domain.provider.model.CardPadding
import com.aicode.feature.agent.domain.provider.model.ColumnElement
import com.aicode.feature.agent.domain.provider.model.ColumnSetElement
import com.aicode.feature.agent.domain.provider.model.ColumnWidth
import com.aicode.feature.agent.domain.provider.model.ContainerElement
import com.aicode.feature.agent.domain.provider.model.ContainerStyle
import com.aicode.feature.agent.domain.provider.model.DividerElement
import com.aicode.feature.agent.domain.provider.model.FactSetElement
import com.aicode.feature.agent.domain.provider.model.FlowRowElement
import com.aicode.feature.agent.domain.provider.model.GridElement
import com.aicode.feature.agent.domain.provider.model.RowElement
import com.aicode.feature.agent.domain.provider.model.ScrollRowElement
import com.aicode.feature.agent.domain.provider.model.SpacerElement
import com.aicode.feature.agent.domain.provider.model.TabElement
import com.aicode.feature.agent.domain.provider.model.TabSetElement
import com.aicode.feature.agent.domain.provider.model.TextBlockElement
import com.aicode.core.ui.AppIcon

/** Row 内会撑满宽度的文本对齐方式。 */
private val ALIGNED_TEXT = setOf("right", "end", "center")

@Composable
internal fun RenderColumnSet(
    element: ColumnSetElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val spacingDp = element.gapDp?.dp ?: resolveSpacing(element.spacing)
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    val horizontalArrangement = when (element.horizontalAlignment?.trim()?.lowercase()) {
        "center" -> Arrangement.spacedBy(spacingDp, Alignment.CenterHorizontally)
        "right", "end" -> Arrangement.spacedBy(spacingDp, Alignment.End)
        else -> Arrangement.spacedBy(spacingDp, Alignment.Start)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin)
            .applyPadding(element.padding)
            .applyConstraints(minHeightDp = element.minHeightDp, maxHeightDp = element.maxHeightDp),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = when (element.verticalContentAlignment?.trim()?.lowercase()) {
            "center" -> Alignment.CenterVertically
            "bottom" -> Alignment.Bottom
            else -> if (isCompact) Alignment.CenterVertically else Alignment.Top
        }
    ) {
        element.columns.forEachIndexed { index, column ->
            if (!isCompact && index > 0 && column.separator) {
                // 列间竖直分割线
                Box(
                    modifier = Modifier
                        .padding(horizontal = Spacing.sm)
                        .width(1.dp)
                        .height(48.dp)
                        .background(borderColor)
                )
            }

            val colModifier = when (column.width) {
                is ColumnWidth.Auto -> Modifier.wrapContentWidth()
                is ColumnWidth.Stretch -> Modifier.weight(1f).fillMaxWidth()
                is ColumnWidth.Weighted -> Modifier.weight(column.width.weight)
                is ColumnWidth.Fixed -> Modifier.width(column.width.dp.dp)
            }
                .applyPadding(column.padding)
                .applyConstraints(
                    minWidthDp = column.minWidthDp,
                    maxWidthDp = column.maxWidthDp,
                    minHeightDp = column.minHeightDp,
                    maxHeightDp = column.maxHeightDp
                )

            Box(modifier = colModifier) {
                RenderColumn(column, isCompact, onAction, onRefresh)
            }
        }
    }
}

@Composable
internal fun RenderColumn(
    column: ColumnElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val verticalArrangement = when (column.verticalContentAlignment?.trim()?.lowercase()) {
        "center" -> Arrangement.spacedBy(columnGap(column, isCompact), Alignment.CenterVertically)
        "bottom" -> Arrangement.spacedBy(columnGap(column, isCompact), Alignment.Bottom)
        else -> Arrangement.spacedBy(columnGap(column, isCompact), Alignment.Top)
    }
    val horizontalAlignment = when (column.horizontalAlignment?.trim()?.lowercase()) {
        "center" -> Alignment.CenterHorizontally
        "right", "end" -> Alignment.End
        else -> Alignment.Start
    }

    Column(
        modifier = modifier,
        verticalArrangement = verticalArrangement,
        horizontalAlignment = horizontalAlignment
    ) {
        column.items.forEach { child ->
            RenderElement(child, isCompact, onAction, onRefresh)
        }
    }
}

private fun columnGap(column: ColumnElement, isCompact: Boolean): Dp {
    return column.gapDp?.dp ?: resolveSpacing(column.spacing).let { if (it == 0.dp && isCompact) 3.dp else if (it == 0.dp) 4.dp else it }
}

@Composable
internal fun RenderContainer(
    container: ContainerElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val (bgColor, styleBorder) = resolveContainerColors(container.style)
    val borderCol = when {
        !container.border -> Color.Transparent
        container.borderColorHex != null -> parseHexColor(container.borderColorHex) ?: styleBorder
        else -> styleBorder
    }
    val topSpacing = resolveSpacing(container.spacing)
    val cornerRadius = container.cornerRadiusDp?.dp ?: Radius.sm
    val shape = RoundedCornerShape(cornerRadius)
    val innerGap = container.gapDp?.dp ?: Spacing.xs
    val defaultPadding = if (container.style == ContainerStyle.DEFAULT) {
        CardPadding.Zero
    } else {
        CardPadding(top = 4, right = 8, bottom = 4, left = 8)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = topSpacing)
            .applyMargin(container.margin)
            .applyConstraints(
                minWidthDp = container.minWidthDp,
                maxWidthDp = container.maxWidthDp,
                minHeightDp = container.minHeightDp,
                maxHeightDp = container.maxHeightDp
            )
            .clip(shape)
            .border(1.dp, borderCol, shape),
        shape = shape,
        color = bgColor
    ) {
        val effectivePadding = container.padding ?: defaultPadding
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .applyPadding(if (container.bleed) CardPadding.Zero else effectivePadding),
            verticalArrangement = Arrangement.spacedBy(innerGap)
        ) {
            container.items.forEach { child ->
                RenderElement(child, isCompact, onAction, onRefresh)
            }
        }
    }
}

@Composable
internal fun RenderRow(
    row: RowElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val rowGap = row.gapDp?.dp ?: resolveSpacing(row.spacing)
    val verticalAlign = when (row.verticalAlignment?.trim()?.lowercase()) {
        "top" -> Alignment.Top
        "bottom" -> Alignment.Bottom
        else -> Alignment.CenterVertically
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(row.margin)
            .applyPadding(row.padding)
            .applyConstraints(minHeightDp = row.minHeightDp, maxHeightDp = row.maxHeightDp),
        horizontalArrangement = Arrangement.spacedBy(rowGap),
        verticalAlignment = verticalAlign
    ) {
        row.items.forEachIndexed { index, child ->
            val weight = row.itemWeights.getOrNull(index)
            val alignedText = child is TextBlockElement &&
                child.horizontalAlignment?.trim()?.lowercase() in ALIGNED_TEXT
            // 未声明 weight 的子元素按内容宽度：容器与长文本若撑满会把同行的弹性子元素挤成 0 宽。
            if (child is TextBlockElement && weight == null && !alignedText) {
                RenderTextBlock(child, isCompact, Modifier, fillWidth = false)
                return@forEachIndexed
            }
            val childModifier = when {
                weight != null -> Modifier.weight(weight)
                child is ColumnElement || child is ColumnSetElement -> Modifier.weight(1f)
                // 右对齐 / 居中的文本会撑满宽度，让它参与剩余空间分配，避免把同行的 weight 子元素挤成 0 宽。
                alignedText -> Modifier.weight(1f)
                child is ContainerElement -> Modifier.wrapContentWidth(unbounded = true)
                else -> Modifier
            }
            Box(modifier = childModifier) {
                RenderElement(child, isCompact, onAction, onRefresh)
            }
        }
    }
}

@Composable
internal fun RenderFactSet(
    element: FactSetElement,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(element.gapDp?.dp ?: Spacing.xs)
    ) {
        val fontSize = (element.fontSizeSp ?: 12f).sp
        element.facts.forEach { fact ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = fact.title,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = fontSize),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = fact.value,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = fontSize),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.End
                )
            }
        }
    }
}

@Composable
internal fun RenderDivider(
    element: DividerElement,
    modifier: Modifier = Modifier
) {
    val spacing = resolveSpacing(element.spacing)
    Box(
        modifier = modifier
            .padding(vertical = spacing)
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    )
}

@Composable
internal fun RenderSpacer(
    element: SpacerElement,
    modifier: Modifier = Modifier
) {
    val spacerModifier = when {
        element.heightDp != null -> modifier.height(element.heightDp.dp)
        element.widthDp != null -> modifier.width(element.widthDp.dp)
        else -> modifier.height(Spacing.sm)
    }
    Spacer(spacerModifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RenderFlowRow(
    element: FlowRowElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val hGap = element.gapDp?.dp ?: Spacing.sm
    val vGap = element.verticalGapDp?.dp ?: Spacing.xs

    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin)
            .applyPadding(element.padding)
            .applyConstraints(minHeightDp = element.minHeightDp, maxHeightDp = element.maxHeightDp),
        horizontalArrangement = Arrangement.spacedBy(hGap),
        verticalArrangement = Arrangement.spacedBy(vGap)
    ) {
        element.items.forEach { child ->
            RenderElement(child, isCompact, onAction, onRefresh)
        }
    }
}

@Composable
internal fun RenderScrollRow(
    element: ScrollRowElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val gap = element.gapDp?.dp ?: Spacing.sm

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .applyMargin(element.margin)
            .applyPadding(element.padding)
            .applyConstraints(minHeightDp = element.minHeightDp, maxHeightDp = element.maxHeightDp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        element.items.forEach { child ->
            RenderElement(child, isCompact, onAction, onRefresh)
        }
    }
}

@Composable
internal fun RenderTabSet(
    element: TabSetElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    if (element.tabs.isEmpty()) return

    if (isCompact) {
        // 收起态：只渲染第一个 tab 的内容
        element.tabs.first().items.forEach { child ->
            RenderElement(child, isCompact, onAction, onRefresh)
        }
        return
    }

    var selectedTabIndex by rememberSaveable { mutableStateOf(0) }
    val safeIndex = selectedTabIndex.coerceIn(0, element.tabs.lastIndex)
    val isPills = element.tabStyle?.trim()?.lowercase() == "pills"
    val isBottom = element.tabPosition?.trim()?.lowercase() == "bottom"

    Column(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin)
            .applyPadding(element.padding)
    ) {
        val tabBar: @Composable () -> Unit = {
            if (isPills) {
                RenderPillsTabBar(
                    tabs = element.tabs,
                    selectedIndex = safeIndex,
                    onSelect = { selectedTabIndex = it },
                    indicatorColor = element.indicatorColor,
                    backgroundColor = element.tabBackgroundColor,
                    contentColor = element.tabContentColor,
                    cornerRadiusDp = element.cornerRadiusDp
                )
            } else {
                PrimaryScrollableTabRow(
                    selectedTabIndex = safeIndex,
                    edgePadding = 0.dp,
                    containerColor = element.tabBackgroundColor?.let { resolveColor(it, false) } ?: androidx.compose.ui.graphics.Color.Transparent,
                    contentColor = element.tabContentColor?.let { resolveColor(it, false) } ?: MaterialTheme.colorScheme.primary,
                    divider = {}
                ) {
                    element.tabs.forEachIndexed { index, tab ->
                        Tab(
                            selected = safeIndex == index,
                            onClick = { selectedTabIndex = index },
                            text = {
                                TabLabel(
                                    tab = tab,
                                    selected = safeIndex == index,
                                    indicatorColor = element.indicatorColor,
                                    contentColor = element.tabContentColor
                                )
                            }
                        )
                    }
                }
            }
        }

        if (!isBottom) {
            tabBar()
        }

        AnimatedContent(
            targetState = safeIndex,
            transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(150)) },
            label = "tabContent"
        ) { tabIndex ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                element.tabs.getOrNull(tabIndex)?.items?.forEach { child ->
                    RenderElement(child, isCompact = false, onAction = onAction, onRefresh = onRefresh)
                }
            }
        }

        if (isBottom) {
            tabBar()
        }
    }
}

@Composable
private fun TabLabel(
    tab: TabElement,
    selected: Boolean,
    indicatorColor: CardColor?,
    contentColor: CardColor?
) {
    val activeColor = if (selected) {
        tab.color?.let { resolveColor(it, false) }
            ?: indicatorColor?.let { resolveColor(it, false) }
            ?: MaterialTheme.colorScheme.primary
    } else {
        contentColor?.let { resolveColor(it, false) }
            ?: MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val iconVector = tab.icon?.let { resolveIcon(it) }
        if (iconVector != null) {
            AppIcon(
                imageVector = iconVector,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = activeColor
            )
        }
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = activeColor
        )
        if (!tab.badge.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(
                        if (selected) activeColor else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    .padding(horizontal = 4.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = tab.badge,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                    color = MaterialTheme.colorScheme.surface,
                    maxLines = 1
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RenderPillsTabBar(
    tabs: List<TabElement>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    indicatorColor: CardColor?,
    backgroundColor: CardColor?,
    contentColor: CardColor?,
    cornerRadiusDp: Int?
) {
    val pillRadius = cornerRadiusDp?.dp ?: Radius.sm
    val selectedBg = indicatorColor?.let { resolveColor(it, false) }
        ?: MaterialTheme.colorScheme.primaryContainer
    val selectedFg = indicatorColor?.let { resolveColor(it, false) }
        ?: MaterialTheme.colorScheme.primary
    val unselectedFg = contentColor?.let { resolveColor(it, false) }
        ?: MaterialTheme.colorScheme.onSurfaceVariant

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                backgroundColor?.let { resolveColor(it, false) } ?: androidx.compose.ui.graphics.Color.Transparent
            )
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        tabs.forEachIndexed { index, tab ->
            val selected = selectedIndex == index
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(pillRadius))
                    .clickable { onSelect(index) },
                shape = RoundedCornerShape(pillRadius),
                color = if (selected) selectedBg else androidx.compose.ui.graphics.Color.Transparent
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val iconVector = tab.icon?.let { resolveIcon(it) }
                    if (iconVector != null) {
                        AppIcon(
                            imageVector = iconVector,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                            tint = if (selected) selectedFg else unselectedFg
                        )
                    }
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) selectedFg else unselectedFg
                    )
                    if (!tab.badge.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (selected) selectedFg else unselectedFg)
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = tab.badge,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp),
                                color = MaterialTheme.colorScheme.surface,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RenderGrid(
    element: GridElement,
    isCompact: Boolean,
    onAction: (AdaptiveCardAction) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hGap = (element.gapDp ?: 8).dp
    val vGap = (element.verticalGapDp ?: 8).dp
    val columns = maxOf(1, element.columns)
    val chunked = remember(element.items, columns) {
        element.items.chunked(columns)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .applyMargin(element.margin)
            .applyPadding(element.padding),
        verticalArrangement = Arrangement.spacedBy(vGap)
    ) {
        chunked.forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(hGap)
            ) {
                rowItems.forEach { item ->
                    Box(modifier = Modifier.weight(1f)) {
                        RenderElement(item, isCompact, onAction, onRefresh)
                    }
                }
                if (rowItems.size < columns) {
                    repeat(columns - rowItems.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
