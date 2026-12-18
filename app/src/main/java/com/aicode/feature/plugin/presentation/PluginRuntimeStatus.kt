package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.plugin.runtime.PluginRuntimeStatus
import com.aicode.feature.settings.presentation.component.SettingsDivider
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.Code
import compose.icons.feathericons.Terminal

/**
 * 插件页顶栏的运行时状态入口：胶囊显示当前容器状态，点开查看支持的运行时与状态说明。
 * 插件进程跑在本地容器里，因此状态按运行容器的 rootfs 与初始化标记判定。
 */
@Composable
internal fun PluginRuntimeStatusAction(status: PluginRuntimeStatus?, onRefresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val accent = pluginRuntimeStatusColor(status)

    Box {
        Row(
            modifier = Modifier
                .padding(end = Spacing.xs)
                .clip(RoundedCornerShape(Radius.pill))
                .background(accent.copy(alpha = 0.12f))
                .clickable {
                    onRefresh()
                    expanded = true
                }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = FeatherIcons.Terminal,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = pluginRuntimeStatusLabel(status),
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 132.dp)
            )
            Spacer(modifier = Modifier.width(2.dp))
            Icon(
                imageVector = FeatherIcons.ChevronDown,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(14.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            PluginRuntimeStatusMenu(status)
        }
    }
}

@Composable
private fun PluginRuntimeStatusMenu(status: PluginRuntimeStatus?) {
    val accent = pluginRuntimeStatusColor(status)
    Column(
        modifier = Modifier
            .width(244.dp)
            .padding(vertical = Spacing.xs)
    ) {
        PluginRuntimeMenuLabel(stringResource(R.string.plugins_runtime_support_title))
        PluginRuntimeSupportRow(FeatherIcons.Code, stringResource(R.string.plugins_runtime_support_node))
        PluginRuntimeSupportRow(FeatherIcons.Terminal, stringResource(R.string.plugins_runtime_support_python))
        SettingsDivider()
        Spacer(modifier = Modifier.height(Spacing.xs))
        PluginRuntimeMenuLabel(stringResource(R.string.plugins_runtime_current_title))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(accent, CircleShape)
            )
            Spacer(modifier = Modifier.width(Spacing.sm))
            Text(
                text = pluginRuntimeStatusLabel(status),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = accent
            )
        }
        Text(
            text = pluginRuntimeStatusHint(status),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.md)
        )
    }
}

@Composable
private fun PluginRuntimeMenuLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.semanticColors.subtleText,
        modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
    )
}

@Composable
private fun PluginRuntimeSupportRow(icon: ImageVector, name: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(Radius.sm)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp)
            )
        }
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = name,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun pluginRuntimeStatusLabel(status: PluginRuntimeStatus?): String = when (status) {
    PluginRuntimeStatus.READY -> stringResource(R.string.plugins_runtime_status_ready)
    PluginRuntimeStatus.NOT_INITIALIZED -> stringResource(R.string.plugins_runtime_status_uninitialized)
    PluginRuntimeStatus.NOT_INSTALLED -> stringResource(R.string.plugins_runtime_status_not_installed)
    null -> stringResource(R.string.plugins_runtime_status_checking)
}

@Composable
private fun pluginRuntimeStatusHint(status: PluginRuntimeStatus?): String = when (status) {
    PluginRuntimeStatus.READY -> stringResource(R.string.plugins_runtime_hint_ready)
    PluginRuntimeStatus.NOT_INITIALIZED -> stringResource(R.string.plugins_runtime_hint_uninitialized)
    PluginRuntimeStatus.NOT_INSTALLED -> stringResource(R.string.plugins_runtime_hint_not_installed)
    null -> stringResource(R.string.plugins_runtime_hint_checking)
}

@Composable
private fun pluginRuntimeStatusColor(status: PluginRuntimeStatus?): Color = when (status) {
    PluginRuntimeStatus.READY -> MaterialTheme.semanticColors.success
    PluginRuntimeStatus.NOT_INITIALIZED -> MaterialTheme.semanticColors.warning
    PluginRuntimeStatus.NOT_INSTALLED, null -> MaterialTheme.colorScheme.onSurfaceVariant
}
