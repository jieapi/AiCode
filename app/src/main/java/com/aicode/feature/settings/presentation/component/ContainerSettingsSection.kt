package com.aicode.feature.settings.presentation.component

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.container.RootfsSource
import com.aicode.feature.settings.data.repository.ExecutionMode
import com.aicode.feature.settings.presentation.ContainerResetUiState
import com.aicode.feature.workspace.domain.model.RemoteConnection
import java.io.File

/**
 * 容器镜像二级页：所有容器（含内置 Alpine）统一管理——列表单选切换、编辑、重置、左滑删除；
 * 删光后空态可一键恢复内置 Alpine。内置 Alpine 首次启动自动写入列表，不享受特殊待遇。
 *
 * 选中某个 profile 时按其 [ContainerProfile.mode] 同步切全局执行模式——本地镜像走 PRoot 容器，
 * 远程 SSH 镜像走 SSH exec/SFTP。
 */
@Composable
internal fun ContainerSection(
    profiles: List<ContainerProfile>,
    activeProfileId: String,
    defaultContainerId: String = ContainerProfile.BUILTIN_ID,
    osMap: Map<String, String> = emptyMap(),
    showAddSheetExternal: Boolean = false,
    onDismissAddSheet: () -> Unit = {},
    onSelect: (String) -> Unit,
    pluginBackends: List<ExecutionBackend> = emptyList(),
    activeBackendId: String = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
    onSelectPluginBackend: (String) -> Unit = {},
    onSetDefaultContainer: (String) -> Unit = {},
    onSaveCustom: (ContainerProfile) -> Unit,
    onEditCustom: (ContainerProfile) -> Unit,
    onDeleteProfile: (ContainerProfile) -> Unit,
    onResetProfile: (ContainerProfile) -> Unit = {},
    /** 非 null 说明正在重置，界面弹不可取消的进度框直到删完。 */
    resetState: ContainerResetUiState? = null,
    onRestoreBuiltin: () -> Unit = {},
    remoteConnections: List<RemoteConnection> = emptyList(),
    /** 长按拖拽排序落库（顺序即列表存储顺序）。 */
    onReorder: (fromIndex: Int, toIndex: Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var showAddSheetInternal by remember { mutableStateOf(false) }
    val showAddSheet = showAddSheetInternal || showAddSheetExternal
    var editingProfile by remember { mutableStateOf<ContainerProfile?>(null) }
    var deletingProfile by remember { mutableStateOf<ContainerProfile?>(null) }
    var pendingSwitch by remember { mutableStateOf<ContainerProfile?>(null) }
    var pendingPluginSwitch by remember { mutableStateOf<ExecutionBackend?>(null) }
    var pendingReset by remember { mutableStateOf<ContainerProfile?>(null) }

    ContainerProfileList(
        profiles = profiles,
        activeProfileId = activeProfileId,
        defaultContainerId = defaultContainerId,
        osMap = osMap,
        pluginBackends = pluginBackends,
        activeBackendId = activeBackendId,
        remoteConnections = remoteConnections,
        onSelect = { pendingSwitch = it },
        onEdit = { editingProfile = it },
        onDelete = { deletingProfile = it },
        onSelectPluginBackend = { pendingPluginSwitch = it },
        onRestoreBuiltin = onRestoreBuiltin,
        onReorder = onReorder
    )

    if (showAddSheet) {
        ProfileEditSheet(
            initial = null,
            defaultContainerId = defaultContainerId,
            remoteConnections = remoteConnections,
            onDismiss = {
                showAddSheetInternal = false
                onDismissAddSheet()
            },
            onConfirm = { profile, setDefault ->
                val id = "custom-${System.currentTimeMillis()}"
                val final = if (profile.mode == ExecutionMode.REMOTE_SSH) {
                    profile.copy(id = id, name = profile.name.ifBlank { context.getString(R.string.container_remote_ssh) })
                } else {
                    profile.copy(id = id, name = profile.name.ifBlank { context.getString(R.string.container_custom_image) })
                }
                onSaveCustom(final)
                if (setDefault) onSetDefaultContainer(final.id)
                showAddSheetInternal = false
                onDismissAddSheet()
            }
        )
    }

    editingProfile?.let { editing ->
        ProfileEditSheet(
            initial = editing,
            defaultContainerId = defaultContainerId,
            remoteConnections = remoteConnections,
            onDismiss = { editingProfile = null },
            onReset = { pendingReset = editing },
            onConfirm = { profile, setDefault ->
                onEditCustom(profile.copy(id = editing.id))
                // 本地镜像才可作默认容器；关闭默认时若原本就是默认则回退内置 Alpine。
                if (profile.mode == ExecutionMode.LOCAL_PROOT) {
                    if (setDefault) {
                        onSetDefaultContainer(editing.id)
                    } else if (editing.id == defaultContainerId) {
                        onSetDefaultContainer(ContainerProfile.BUILTIN_ID)
                    }
                }
                editingProfile = null
            }
        )
    }

    deletingProfile?.let { deleting ->
        AlertDialog(
            onDismissRequest = { deletingProfile = null },
            title = { Text(stringResource(R.string.container_delete_config)) },
            text = { Text(stringResource(R.string.container_delete_confirm, deleting.name, deleteHint(context, deleting))) },
            confirmButton = {
                TextButton(onClick = {
                    deleteImageCopy(deleting)
                    onDeleteProfile(deleting)
                    deletingProfile = null
                }) { Text(stringResource(R.string.common_delete)) }
            },
            dismissButton = { TextButton(onClick = { deletingProfile = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    pendingSwitch?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingSwitch = null },
            title = { Text(stringResource(R.string.container_switch_image)) },
            text = { Text(stringResource(R.string.container_switch_confirm, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    onSelect(target.id)
                    pendingSwitch = null
                }) { Text(stringResource(R.string.common_switch)) }
            },
            dismissButton = { TextButton(onClick = { pendingSwitch = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    pendingPluginSwitch?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingPluginSwitch = null },
            title = { Text(stringResource(R.string.container_switch_backend_title)) },
            text = { Text(stringResource(R.string.container_switch_confirm, target.displayName)) },
            confirmButton = {
                TextButton(onClick = {
                    onSelectPluginBackend(target.id)
                    pendingPluginSwitch = null
                }) { Text(stringResource(R.string.common_switch)) }
            },
            dismissButton = { TextButton(onClick = { pendingPluginSwitch = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    pendingReset?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingReset = null },
            title = { Text(stringResource(R.string.container_reset_title)) },
            text = { Text(stringResource(R.string.container_reset_confirm, target.name)) },
            confirmButton = {
                TextButton(onClick = {
                    onResetProfile(target)
                    pendingReset = null
                    if (editingProfile?.id == target.id) editingProfile = null
                }) { Text(stringResource(R.string.container_reset)) }
            },
            dismissButton = { TextButton(onClick = { pendingReset = null }) { Text(stringResource(R.string.common_cancel)) } }
        )
    }

    // 大容器删一遍要几十秒：删完前用不可取消的进度框占住界面，避免用户以为卡住或重复点。
    resetState?.let { state ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.container_resetting_title)) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(Spacing.md))
                    Text(stringResource(R.string.container_resetting_message, state.name, state.deleted))
                }
            },
            confirmButton = {}
        )
    }
}

/** 删除确认的补充说明：内置可恢复、自定义本地清 rootfs、远程 SSH 无额外说明。 */
private fun deleteHint(context: Context, profile: ContainerProfile): String = when {
    profile.isBuiltin -> context.getString(R.string.container_builtin_restorable)
    profile.mode == ExecutionMode.REMOTE_SSH -> ""
    else -> context.getString(R.string.container_rootfs_will_be_cleared)
}

/**
 * 删除 profile 时清理其私有目录镜像副本（仅清理 rootfs_images/ 下的 file uri 副本）。
 * 跳过 `download_` 前缀的副本——那是「下载镜像」页下载的镜像文件，删除容器不应连带清掉，
 * 否则下载页记录还在但文件没了；手动导入的副本（import_*）照旧清理。
 */
private fun deleteImageCopy(profile: ContainerProfile) {
    val src = profile.rootfsSource as? RootfsSource.LocalFile ?: return
    if (!src.uri.startsWith("file://")) return
    runCatching {
        val file = File(Uri.parse(src.uri).path ?: return)
        if (file.parentFile?.name == "rootfs_images" && !file.name.startsWith("download_")) file.delete()
    }
}
