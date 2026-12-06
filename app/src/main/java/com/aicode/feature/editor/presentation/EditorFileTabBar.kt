package com.aicode.feature.editor.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.ThemeIcon
import com.aicode.core.theme.semanticColors
import compose.icons.FeatherIcons
import compose.icons.feathericons.X
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/** 编辑器标签栏的一项。路径只用于显示名消歧，不参与选择/关闭回调。 */
internal data class EditorFileTabItem(
    val id: String,
    val path: String,
    val dirty: Boolean,
    val closingEnabled: Boolean = true
)

/** 标签长按菜单的关闭动作。 */
internal enum class EditorTabMenuAction {
    CLOSE,
    CLOSE_OTHERS,
    CLOSE_LEFT,
    CLOSE_RIGHT,
    CLOSE_ALL
}

/**
 * 编辑器顶部文件标签栏。
 *
 * 标签横向滚动，当前项高亮并在切换时自动滑入可见区。同名文件用最短可区分路径后缀显示。
 * 长按标签弹出关闭菜单：关闭当前/其他/左侧/右侧/全部。
 */
@Composable
internal fun EditorFileTabBar(
    tabs: List<EditorFileTabItem>,
    activeId: String?,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onMenuAction: (tabId: String, action: EditorTabMenuAction) -> Unit
) {
    val labels = remember(tabs) { disambiguatedTabLabels(tabs) }
    val tabIds = remember(tabs) { tabs.map { it.id } }
    val scrollState = rememberScrollState()
    val tabBounds = remember { mutableStateMapOf<String, Rect>() }
    var viewportWidth by remember { mutableIntStateOf(0) }
    val maxTabWidth = with(LocalDensity.current) {
        if (viewportWidth > 0) viewportWidth.toDp().coerceAtMost(240.dp) else 240.dp
    }

    // 已关闭的标签不再保留旧 Rect，避免滚动计算读到失效位置。
    LaunchedEffect(tabIds) {
        val alive = tabIds.toSet()
        tabBounds.keys.toList().forEach { id ->
            if (id !in alive) tabBounds.remove(id)
        }
    }

    LaunchedEffect(activeId, viewportWidth, labels) {
        val id = activeId ?: return@LaunchedEffect
        if (viewportWidth <= 0) return@LaunchedEffect
        val bounds = snapshotFlow { tabBounds[id] }.filterNotNull().first()
        val left = bounds.left.toInt()
        val right = bounds.right.toInt()
        val visibleStart = scrollState.value
        val visibleEnd = visibleStart + viewportWidth
        val target = when {
            left < visibleStart -> left
            right > visibleEnd -> right - viewportWidth
            else -> return@LaunchedEffect
        }
        scrollState.animateScrollTo(target.coerceAtLeast(0))
    }

    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(start = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .onSizeChanged { viewportWidth = it.width }
                    .clipToBounds(),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(scrollState)
                        .selectableGroup()
                        .padding(end = Spacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEachIndexed { index, tab ->
                        EditorFileTabChip(
                            item = tab,
                            label = labels[tab.id] ?: tab.path,
                            selected = tab.id == activeId,
                            hasTabsLeft = index > 0,
                            hasTabsRight = index < tabs.lastIndex,
                            onSelect = { onSelect(tab.id) },
                            onClose = { onClose(tab.id) },
                            onMenuAction = { action -> onMenuAction(tab.id, action) },
                            modifier = Modifier.widthIn(max = maxTabWidth).onGloballyPositioned {
                                tabBounds[tab.id] = it.boundsInParent()
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorFileTabChip(
    item: EditorFileTabItem,
    label: String,
    selected: Boolean,
    hasTabsLeft: Boolean,
    hasTabsRight: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onMenuAction: (EditorTabMenuAction) -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isSelected = selected
    fun runMenuAction(action: EditorTabMenuAction) {
        menuExpanded = false
        onMenuAction(action)
    }
    val isLight = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val shape = RoundedCornerShape(Radius.sm)
    val background = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = if (isLight) 0.14f else 0.22f)
    } else {
        MaterialTheme.semanticColors.capsuleSurface
    }
    val border = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.semanticColors.subtleBorder
    val foreground = when {
        selected -> MaterialTheme.colorScheme.primary
        isLight -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val unsavedDescription = stringResource(R.string.editor_tab_unsaved, label)

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .height(32.dp)
                .clip(shape)
                .background(background)
                .border(
                    width = if (selected) 1.5.dp else 1.dp,
                    color = border,
                    shape = shape
                )
                .combinedClickable(
                    onClick = onSelect,
                    onLongClick = { menuExpanded = true },
                    role = Role.Tab
                )
                .semantics { this.selected = isSelected }
                .padding(
                    start = Spacing.sm,
                    end = if (item.closingEnabled) 2.dp else Spacing.sm
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            if (item.dirty) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .semantics { contentDescription = unsavedDescription }
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = foreground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (item.closingEnabled) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    ThemeIcon(
                        key = "editor.tab.close",
                        imageVector = FeatherIcons.X,
                        contentDescription = stringResource(R.string.editor_close_tab, label),
                        modifier = Modifier.size(14.dp),
                        tint = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false }
        ) {
            EditorTabMenuItem(R.string.common_close) { runMenuAction(EditorTabMenuAction.CLOSE) }
            EditorTabMenuItem(R.string.editor_close_other_tabs) {
                runMenuAction(EditorTabMenuAction.CLOSE_OTHERS)
            }
            if (hasTabsLeft) {
                EditorTabMenuItem(R.string.editor_close_tabs_left) {
                    runMenuAction(EditorTabMenuAction.CLOSE_LEFT)
                }
            }
            if (hasTabsRight) {
                EditorTabMenuItem(R.string.editor_close_tabs_right) {
                    runMenuAction(EditorTabMenuAction.CLOSE_RIGHT)
                }
            }
            EditorTabMenuItem(R.string.editor_close_all_tabs) {
                runMenuAction(EditorTabMenuAction.CLOSE_ALL)
            }
        }
    }
}

@Composable
private fun EditorTabMenuItem(labelRes: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(labelRes)) },
        onClick = onClick
    )
}

/** 同名文件用最短可区分路径后缀：`Foo.kt` → `src/Foo.kt` / `test/Foo.kt`。 */
private fun disambiguatedTabLabels(tabs: List<EditorFileTabItem>): Map<String, String> {
    if (tabs.isEmpty()) return emptyMap()
    val partsById = tabs.associate { tab ->
        tab.id to tab.path
            .replace('\\', '/')
            .trimEnd('/')
            .split('/')
            .filter { it.isNotBlank() }
    }
    return tabs.associate { tab ->
        val parts = partsById[tab.id].orEmpty()
        if (parts.isEmpty()) {
            tab.id to tab.path.ifBlank { tab.id }
        } else {
            var depth = 1
            var label = parts.takeLast(depth).joinToString("/")
            while (depth < parts.size) {
                val collides = tabs.any { other ->
                    other.id != tab.id &&
                        partsById[other.id].orEmpty().takeLast(depth).joinToString("/") == label
                }
                if (!collides) break
                depth++
                label = parts.takeLast(depth).joinToString("/")
            }
            tab.id to label
        }
    }
}