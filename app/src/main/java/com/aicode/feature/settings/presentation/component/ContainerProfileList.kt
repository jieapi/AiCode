package com.aicode.feature.settings.presentation.component

import android.content.Context
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.ui.containerOsLogo
import com.aicode.core.ui.SwipeToDeleteRow
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.rememberNavigationBarBottomInset
import com.aicode.core.theme.semanticColors
import com.aicode.feature.execution.domain.ContainerProfile
import com.aicode.feature.execution.domain.ContainerRuntime
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.RootfsSource
import com.aicode.feature.execution.domain.ExecutionMode
import com.aicode.feature.workspace.domain.model.RemoteConnection
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Edit3
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.Server
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.settingsLightMode
import com.aicode.core.ui.AppIcon

/**
 * 容器镜像列表：空态（无容器且无插件后端）可一键恢复内置 Alpine；
 * 有内容时一行一张卡片，长按拖拽排序、行尾编辑、左滑删除，插件执行后端单独成组。
 */
@Composable
internal fun ContainerProfileList(
    profiles: List<ContainerProfile>,
    activeProfileId: String,
    defaultContainerId: String,
    osMap: Map<String, String>,
    pluginBackends: List<ExecutionBackend>,
    activeBackendId: String,
    remoteConnections: List<RemoteConnection>,
    onSelect: (ContainerProfile) -> Unit,
    onEdit: (ContainerProfile) -> Unit,
    onDelete: (ContainerProfile) -> Unit,
    onSelectPluginBackend: (ExecutionBackend) -> Unit,
    onRestoreBuiltin: () -> Unit,
    onReorder: (fromIndex: Int, toIndex: Int) -> Unit
) {
    val context = LocalContext.current
    // 长按拖拽排序的触感反馈（与「供应商」页一致：进入拖拽与松手各一次）
    val hapticFeedback = LocalHapticFeedback.current

    if (profiles.isEmpty() && pluginBackends.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(Spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = stringResource(R.string.container_empty),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.container_empty_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.lg)
            )
            Button(onClick = onRestoreBuiltin) {
                Text(stringResource(R.string.container_restore_builtin))
            }
        }
    } else {
        // 与「供应商」页一致：一行一张独立圆角卡片（8dp 间距），长按行内容拖拽排序
        val listState = rememberLazyListState()
        val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
            onReorder(from.index, to.index)
        }
        val navBottom = rememberNavigationBarBottomInset()
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = Spacing.lg),
            contentPadding = PaddingValues(top = Spacing.sm, bottom = Spacing.xl + navBottom),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            if (profiles.isEmpty()) {
                item(key = "container-empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = Spacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = stringResource(R.string.container_empty),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.container_empty_desc),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.md)
                        )
                        Button(onClick = onRestoreBuiltin) {
                            Text(stringResource(R.string.container_restore_builtin))
                        }
                    }
                }
            } else {
                itemsIndexed(
                    items = profiles,
                    key = { _, profile -> profile.id }
                ) { _, profile ->
                    ReorderableItem(
                        state = reorderableState,
                        key = profile.id
                    ) { isDragging ->
                        val dragScale by animateFloatAsState(
                            targetValue = if (isDragging) 0.95f else 1f,
                            animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                            label = "containerDragScale"
                        )
                        val dragElevation by animateDpAsState(
                            targetValue = if (isDragging) 8.dp else 0.dp,
                            animationSpec = tween(durationMillis = if (isDragging) 120 else 220),
                            label = "containerDragElevation"
                        )
                        val expectedBackendId = when (profile.mode) {
                            ExecutionMode.LOCAL_PROOT -> ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
                            ExecutionMode.REMOTE_SSH -> ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
                        }
                        val isProfileActive = profile.id == activeProfileId && activeBackendId == expectedBackendId
                        Surface(
                            shape = RoundedCornerShape(Radius.lg),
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
                            ContainerRow(
                                profile = profile,
                                active = isProfileActive,
                                defaultContainerId = defaultContainerId,
                                osId = osMap[profile.id],
                                subtitle = profileSubtitle(context, profile, remoteConnections),
                                onSelect = { if (!isProfileActive) onSelect(profile) },
                                onEdit = { onEdit(profile) },
                                onDelete = { onDelete(profile) },
                                dragModifier = Modifier.longPressDraggableHandle(
                                    onDragStarted = {
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    },
                                    onDragStopped = {
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                    }
                                )
                            )
                        }
                    }
                }
            }

            if (pluginBackends.isNotEmpty()) {
                item(key = "plugin-execution-backends") {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsGroupHeader(stringResource(R.string.container_plugin_backends))
                        SettingsGroup {
                            pluginBackends.forEachIndexed { index, backend ->
                                val isActive = backend.id == activeBackendId
                                val envLabel = stringResource(
                                    if (backend.capabilities.isRemoteEnvironment) {
                                        R.string.container_plugin_backend_remote
                                    } else {
                                        R.string.container_plugin_backend_local
                                    }
                                )
                                val pluginId = backend.id.substringBefore(':')
                                SettingsRow(
                                    icon = if (backend.capabilities.isRemoteEnvironment) {
                                        FeatherIcons.Server
                                    } else {
                                        FeatherIcons.Cpu
                                    },
                                    title = backend.displayName,
                                    subtitle = stringResource(
                                        R.string.container_plugin_backend_subtitle,
                                        envLabel,
                                        pluginId
                                    ),
                                    onClick = if (isActive) null else {
                                        { onSelectPluginBackend(backend) }
                                    },
                                    trailing = if (isActive) {
                                        {
                                            AppIcon(
                                                imageVector = FeatherIcons.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.semantics { selected = isActive }
                                )
                                if (index < pluginBackends.lastIndex) {
                                    SettingsDivider()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 单个容器行：卡片内白底行，左侧图标方块 + 名称（内置带徽章）/副标题，右侧编辑按钮，左滑删除。
 * 行主体点击切换镜像（未选中时弹确认）；选中的容器以名称变主题色表示（不再额外放勾选图标）。
 * [dragModifier] 由列表侧提供（长按拖动排序的手柄），只挂在左侧信息区，避免与左滑删除抢手势。
 */
@Composable
private fun ContainerRow(
    profile: ContainerProfile,
    active: Boolean,
    defaultContainerId: String = ContainerProfile.BUILTIN_ID,
    osId: String?,
    subtitle: String,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    dragModifier: Modifier = Modifier
) {
    val light = settingsLightMode()
    val sortDescription = stringResource(R.string.container_sort_long_press)

    SwipeToDeleteRow(
        onDelete = onDelete,
        onClick = onSelect
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = 12.dp)
                // 去掉勾选图标后，选中状态靠语义属性保留给读屏
                .semantics { selected = active },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .then(dragModifier)
                    .semantics { contentDescription = sortDescription },
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧图标方块
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(8.dp)
                        )
                ) {
                    val osIcon = containerOsLogo(osId)
                    if (osIcon != null) {
                        AppIcon(
                            painter = osIcon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(22.dp)
                                .align(Alignment.Center)
                        )
                    } else {
                        AppIcon(
                            imageVector = if (profile.mode == ExecutionMode.REMOTE_SSH) FeatherIcons.Server else FeatherIcons.HardDrive,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(22.dp)
                                .align(Alignment.Center)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(Spacing.md))

                // 中间：名称（内置徽章）+ 副标题
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Normal,
                            // 选中态：名称变主题色（替代原先行尾的勾选图标）
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (profile.isBuiltin) {
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            SourceBadge(
                                text = stringResource(R.string.container_builtin_badge),
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else if (profile.mode == ExecutionMode.REMOTE_SSH) {
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            SourceBadge(
                                text = stringResource(R.string.container_ssh_badge),
                                color = MaterialTheme.colorScheme.secondary
                            )
                        } else {
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            SourceBadge(
                                text = stringResource(R.string.container_custom_badge),
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (profile.id == defaultContainerId) {
                            Spacer(modifier = Modifier.width(Spacing.xs))
                            SourceBadge(
                                text = stringResource(R.string.container_default_badge),
                                color = MaterialTheme.semanticColors.warning
                            )
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }

            // 编辑入口（所有容器）：行尾铅笔，点击进入编辑弹窗（行主体点击是切换）
            IconButton(onClick = onEdit) {
                AppIcon(
                    imageVector = FeatherIcons.Edit3,
                    contentDescription = stringResource(R.string.common_edit),
                    tint = MaterialTheme.semanticColors.subtleText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/** 来源徽章：主题色浅底胶囊小字，按来源类型传入不同颜色。 */
@Composable
private fun SourceBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(Radius.pill))
            .padding(horizontal = 8.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

/** 镜像列表项副标题：本地镜像（内置/自定义）统一显示生效 shell，不区分来源；远程 SSH 显示通道名。 */
private fun profileSubtitle(context: Context, profile: ContainerProfile, connections: List<RemoteConnection>): String {
    if (profile.mode == ExecutionMode.REMOTE_SSH) {
        val ssh = profile.rootfsSource as? RootfsSource.RemoteSsh
        val connName = ssh?.connectionId?.let { cid -> connections.firstOrNull { it.id == cid }?.name }
        return connName ?: context.getString(R.string.container_channel_deleted)
    }
    val shellDesc = profile.shellPath?.ifBlank { null } ?: "/bin/sh"
    val base = context.getString(R.string.container_shell_desc, shellDesc)
    return if (profile.runtime == ContainerRuntime.TAWCROOT) "$base · tawcroot" else base
}
