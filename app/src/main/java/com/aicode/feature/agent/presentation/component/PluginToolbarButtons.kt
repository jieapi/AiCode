package com.aicode.feature.agent.presentation.component

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.ui.pluginPageIcon

/** 输入框工具栏里的插件入口（`chat.input.toolbar` 槽位）：与「+」附件按钮同尺寸的图标按钮，点击交给宿主执行动作。 */
@Composable
internal fun PluginToolbarButtons(
    entries: List<PluginUiEntry>,
    languageTag: String,
    enabled: Boolean,
    onPluginEntry: (PluginUiEntry) -> Unit
) {
    entries.forEach { entry ->
        IconButton(
            onClick = { onPluginEntry(entry) },
            enabled = enabled,
            modifier = Modifier.size(36.dp)
        ) {
            val tint = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(
                imageVector = pluginPageIcon(entry.icon),
                contentDescription = entry.title.resolve(languageTag),
                tint = if (enabled) tint else tint.copy(alpha = 0.38f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
