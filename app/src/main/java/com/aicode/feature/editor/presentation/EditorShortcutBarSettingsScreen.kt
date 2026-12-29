package com.aicode.feature.editor.presentation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.domain.model.EditorShortcutActionKind
import com.aicode.feature.editor.domain.model.EditorShortcutBarConfig
import com.aicode.feature.editor.domain.model.EditorShortcutBarGroup
import com.aicode.feature.editor.domain.model.EditorShortcutBarItem
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.settingsPageBackground
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Plus
import compose.icons.feathericons.Settings
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.aicode.core.ui.AppIcon

/**
 * 快捷功能栏的二级设置页：分组标签 + 当前分组的按键列表，支持新增、编辑、删除和长按拖动排序。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorShortcutBarSettingsScreen(
    settings: EditorSettings,
    onBack: () -> Unit,
    onSaveConfig: (EditorShortcutBarConfig) -> Unit,
    onSelectGroup: (String) -> Unit
) {
    var config by remember { mutableStateOf(settings.shortcutBarConfig) }
    LaunchedEffect(settings.shortcutBarConfig) {
        config = settings.shortcutBarConfig
    }
    var selectedGroupId by rememberSaveable { mutableStateOf(settings.activeShortcutGroupId) }
    LaunchedEffect(settings.activeShortcutGroupId) {
        settings.activeShortcutGroupId?.let { selectedGroupId = it }
    }
    val activeGroup = config.groupById(selectedGroupId) ?: config.groups.first()

    var itemEditor by remember { mutableStateOf<ShortcutItemEditorState?>(null) }
    var showGroupManager by remember { mutableStateOf(false) }
    var groupNameDialog by remember { mutableStateOf<ShortcutGroupNameDialogState?>(null) }
    var groupToDelete by remember { mutableStateOf<EditorShortcutBarGroup?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }

    fun persist(next: EditorShortcutBarConfig) {
        val sanitized = next.sanitized()
        config = sanitized
        onSaveConfig(sanitized)
    }

    fun updateGroup(groupId: String, transform: (EditorShortcutBarGroup) -> EditorShortcutBarGroup) {
        persist(
            config.copy(
                groups = config.groups.map { group ->
                    if (group.id == groupId) transform(group) else group
                }
            )
        )
    }

    fun saveItem(state: ShortcutItemEditorState, item: EditorShortcutBarItem) {
        updateGroup(state.groupId) { group ->
            val existing = state.item
            val items = if (existing == null) {
                group.items + item
            } else {
                group.items.map { if (it.id == existing.id) item else it }
            }
            group.copy(items = items)
        }
    }

    fun deleteItem(state: ShortcutItemEditorState, item: EditorShortcutBarItem) {
        updateGroup(state.groupId) { group ->
            group.copy(items = group.items.filterNot { it.id == item.id })
        }
    }

    val latestConfig = rememberUpdatedState(config)
    val listState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        if (from.index == to.index) return@rememberReorderableLazyListState
        val items = activeGroup.items.toMutableList()
        if (from.index !in items.indices || to.index !in items.indices) {
            return@rememberReorderableLazyListState
        }
        items.add(to.index, items.removeAt(from.index))
        config = config.copy(
            groups = config.groups.map {
                if (it.id == activeGroup.id) it.copy(items = items) else it
            }
        )
    }
    val haptics = LocalHapticFeedback.current
    val reorderHint = stringResource(R.string.editor_shortcut_move_handle)

    Scaffold(
        containerColor = settingsPageBackground(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.editor_shortcut_bar_title)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsPageBackground(),
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        AppIcon(
                            FeatherIcons.ArrowLeft,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { itemEditor = ShortcutItemEditorState(activeGroup.id, null) }
                    ) {
                        AppIcon(
                            FeatherIcons.Plus,
                            contentDescription = stringResource(R.string.editor_shortcut_add_item)
                        )
                    }
                    Box {
                        IconButton(onClick = { showOverflow = true }) {
                            AppIcon(
                                FeatherIcons.MoreVertical,
                                contentDescription = stringResource(R.string.editor_shortcut_more)
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_shortcut_reset)) },
                                onClick = {
                                    showOverflow = false
                                    showResetConfirm = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            ShortcutGroupTabRow(
                groups = config.groups,
                activeGroupId = activeGroup.id,
                onSelectGroup = { id ->
                    selectedGroupId = id
                    onSelectGroup(id)
                },
                onManageGroups = { showGroupManager = true }
            )
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.semanticColors.subtleBorder
            )
            if (activeGroup.items.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(Spacing.xl),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.editor_shortcut_item_empty),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.editor_shortcut_item_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Spacing.xs)
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        start = Spacing.lg,
                        end = Spacing.lg,
                        top = Spacing.sm,
                        bottom = Spacing.xl + rememberNavigationBarBottomInset()
                    )
                ) {
                    itemsIndexed(
                        items = activeGroup.items,
                        key = { _, item -> item.id }
                    ) { index, item ->
                        ReorderableItem(
                            state = reorderableState,
                            key = item.id
                        ) { isDragging ->
                            val isFirst = index == 0
                            val isLast = index == activeGroup.items.lastIndex
                            val shape = if (isDragging) {
                                RoundedCornerShape(Radius.lg)
                            } else {
                                RoundedCornerShape(
                                    topStart = if (isFirst) Radius.lg else 0.dp,
                                    topEnd = if (isFirst) Radius.lg else 0.dp,
                                    bottomStart = if (isLast) Radius.lg else 0.dp,
                                    bottomEnd = if (isLast) Radius.lg else 0.dp
                                )
                            }
                            val dragScale by animateFloatAsState(
                                targetValue = if (isDragging) 0.95f else 1f,
                                animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                                label = "shortcutItemDragScale"
                            )
                            val dragElevation by animateDpAsState(
                                targetValue = if (isDragging) 8.dp else 0.dp,
                                animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                                label = "shortcutItemDragElevation"
                            )
                            Surface(
                                shape = shape,
                                color = MaterialTheme.semanticColors.cardSurface,
                                shadowElevation = dragElevation,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .zIndex(if (isDragging) 1f else 0f)
                                    .graphicsLayer {
                                        scaleX = dragScale
                                        scaleY = dragScale
                                    }
                            ) {
                                ShortcutItemRow(
                                    item = item,
                                    showDivider = !isLast && !isDragging,
                                    reorderHint = reorderHint,
                                    onEdit = {
                                        itemEditor = ShortcutItemEditorState(
                                            groupId = activeGroup.id,
                                            item = item
                                        )
                                    },
                                    dragModifier = Modifier.longPressDraggableHandle(
                                        onDragStarted = {
                                            haptics.performHapticFeedback(
                                                HapticFeedbackType.GestureThresholdActivate
                                            )
                                        },
                                        onDragStopped = {
                                            haptics.performHapticFeedback(
                                                HapticFeedbackType.GestureEnd
                                            )
                                            onSaveConfig(latestConfig.value)
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    itemEditor?.let { state ->
        ShortcutItemEditorSheet(
            state = state,
            onDismiss = { itemEditor = null },
            onSave = { item ->
                saveItem(state, item)
                itemEditor = null
            },
            onDelete = state.item?.let { item ->
                {
                    deleteItem(state, item)
                    itemEditor = null
                }
            }
        )
    }

    if (showGroupManager) {
        ShortcutGroupManagerSheet(
            groups = config.groups,
            activeGroupId = activeGroup.id,
            onSelectGroup = { id ->
                selectedGroupId = id
                onSelectGroup(id)
                showGroupManager = false
            },
            onAddGroup = {
                showGroupManager = false
                groupNameDialog = ShortcutGroupNameDialogState()
            },
            onRenameGroup = { group ->
                showGroupManager = false
                groupNameDialog = ShortcutGroupNameDialogState(group)
            },
            onDeleteGroup = { group ->
                showGroupManager = false
                groupToDelete = group
            },
            onDismiss = { showGroupManager = false }
        )
    }

    groupNameDialog?.let { state ->
        ShortcutGroupNameDialog(
            initialName = state.group?.name.orEmpty(),
            isNew = state.group == null,
            onDismiss = { groupNameDialog = null },
            onConfirm = { name ->
                val group = state.group
                if (group == null) {
                    val id = java.util.UUID.randomUUID().toString()
                    persist(
                        config.copy(
                            groups = config.groups + EditorShortcutBarGroup(
                                id = id,
                                name = name
                            )
                        )
                    )
                    selectedGroupId = id
                    onSelectGroup(id)
                } else {
                    updateGroup(group.id) { it.copy(name = name) }
                }
                groupNameDialog = null
            }
        )
    }

    groupToDelete?.let { group ->
        val isLastGroup = config.groups.size <= 1
        ShortcutGroupDeleteDialog(
            groupName = group.name.ifBlank {
                stringResource(R.string.editor_shortcut_default_group)
            },
            canDelete = !isLastGroup,
            onDismiss = { groupToDelete = null },
            onConfirm = {
                val remaining = config.groups.filterNot { it.id == group.id }
                if (remaining.isNotEmpty()) {
                    persist(config.copy(groups = remaining))
                    if (group.id == activeGroup.id) {
                        selectedGroupId = remaining.first().id
                        onSelectGroup(remaining.first().id)
                    }
                }
                groupToDelete = null
            }
        )
    }

    if (showResetConfirm) {
        ShortcutResetDialog(
            onDismiss = { showResetConfirm = false },
            onConfirm = {
                val defaults = EditorShortcutBarConfig.default()
                persist(defaults)
                selectedGroupId = EditorShortcutBarConfig.DEFAULT_GROUP_ID
                onSelectGroup(EditorShortcutBarConfig.DEFAULT_GROUP_ID)
                showResetConfirm = false
            }
        )
    }
}

@Composable
private fun ShortcutGroupTabRow(
    groups: List<EditorShortcutBarGroup>,
    activeGroupId: String,
    onSelectGroup: (String) -> Unit,
    onManageGroups: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            groups.forEach { group ->
                val selected = group.id == activeGroupId
                val label = group.name.ifBlank {
                    stringResource(R.string.editor_shortcut_default_group)
                }
                Column(
                    modifier = Modifier
                        .clickable { onSelectGroup(group.id) }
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
                                if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    Color.Transparent
                                }
                            )
                    )
                }
            }
        }
        IconButton(onClick = onManageGroups) {
            AppIcon(
                FeatherIcons.Settings,
                contentDescription = stringResource(R.string.editor_shortcut_manage_groups),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ShortcutItemRow(
    item: EditorShortcutBarItem,
    showDivider: Boolean,
    reorderHint: String,
    onEdit: () -> Unit,
    dragModifier: Modifier
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEdit)
                .padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ShortcutItemPreview(item)
            val actionLabel = item.actionLabel()
            val longPressLabel = item.longPressAction?.let { action ->
                stringResource(
                    R.string.editor_shortcut_long_press_subtitle,
                    stringResource(action.kind.labelRes())
                )
            }
            val subtitle = when {
                item.action.kind == EditorShortcutActionKind.INSERT_TEXT -> actionLabel
                item.title != null -> listOfNotNull(actionLabel, longPressLabel)
                    .joinToString(" · ")
                else -> longPressLabel
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = Spacing.md)
            ) {
                Text(
                    text = item.displayTitle(),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .then(dragModifier)
                    .semantics { contentDescription = reorderHint },
                contentAlignment = Alignment.Center
            ) {
                AppIcon(
                    FeatherIcons.Menu,
                    contentDescription = null,
                    tint = MaterialTheme.semanticColors.subtleText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        if (showDivider) {
            SettingsDivider()
        }
    }
}

@Composable
private fun ShortcutItemPreview(item: EditorShortcutBarItem) {
    val shape = RoundedCornerShape(Radius.sm)
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(shape)
            .background(MaterialTheme.semanticColors.capsuleSurface),
        contentAlignment = Alignment.Center
    ) {
        val text = item.action.barText()
        if (text != null) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        } else {
            val icon = item.action.kind.icon()
            if (icon != null) {
                AppIcon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

internal data class ShortcutItemEditorState(
    val groupId: String,
    val item: EditorShortcutBarItem?
)

internal data class ShortcutGroupNameDialogState(
    val group: EditorShortcutBarGroup? = null
)
