package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AppSwitch
import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.matches
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.declaresChatDisplayTransform

/** 插件详情里聊天显示转化授权行的界面状态。 */
internal data class ChatDisplayPermissionUiState(
    /** 插件是否声明了 `chat.message.display` 的 transform hook；未声明时不显示授权行。 */
    val visible: Boolean,
    /** 授权是否属于当前插件身份与版本，且插件正在生效。 */
    val granted: Boolean,
    /** 插件停用、损坏或未加载时不能操作授权。 */
    val enabled: Boolean
)

internal fun chatDisplayPermissionUiState(
    plugin: InstalledPlugin,
    grants: Map<String, PluginChatDisplayGrant>
): ChatDisplayPermissionUiState {
    if (!plugin.declaresChatDisplayTransform()) {
        return ChatDisplayPermissionUiState(
            visible = false,
            granted = false,
            enabled = false
        )
    }
    return ChatDisplayPermissionUiState(
        visible = true,
        granted = plugin.isActive && grants[plugin.id].matches(plugin),
        enabled = plugin.isActive
    )
}

/**
 * 插件详情里的聊天显示转化授权行。放在权限分组内，与备份 / 悬浮窗等插件级授权保持一致：
 * 描述只强调展示投影，不承诺改动消息存储、复制、导出或回放给模型的内容。
 */
@Composable
internal fun PluginChatDisplayPermissionRow(
    state: ChatDisplayPermissionUiState,
    onSetGranted: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!state.visible) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.plugins_chat_display_section),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.plugins_chat_display_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(R.string.plugins_chat_display_multi_active),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AppSwitch(
            checked = state.granted,
            onCheckedChange = onSetGranted,
            enabled = state.enabled
        )
    }
}