package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.settings.presentation.component.SettingsDivider
import com.aicode.feature.settings.presentation.component.SettingsGroup
import compose.icons.FeatherIcons
import compose.icons.feathericons.Activity
import compose.icons.feathericons.BookOpen
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.Image
import compose.icons.feathericons.MessageSquare
import compose.icons.feathericons.Monitor
import compose.icons.feathericons.Server
import compose.icons.feathericons.Settings
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.Tool
import compose.icons.feathericons.Users
import compose.icons.feathericons.Zap

internal enum class PluginContentCategory(val titleRes: Int, val descriptionRes: Int) {
    SKILLS(R.string.plugins_capability_skills, R.string.plugins_capability_skills_desc),
    AGENTS(R.string.plugins_capability_agents, R.string.plugins_capability_agents_desc),
    WORKSPACE_TOOLS(
        R.string.plugins_capability_workspace_tools,
        R.string.plugins_capability_workspace_tools_desc
    ),
    UI_ENTRIES(R.string.plugins_capability_ui_entries, R.string.plugins_capability_ui_entries_desc),
    LANGUAGE_SERVERS(
        R.string.plugins_capability_language_servers,
        R.string.plugins_capability_language_servers_desc
    ),
    TOOLS(R.string.plugins_capability_tools, R.string.plugins_capability_tools_desc),
    HOOKS(R.string.plugins_capability_hooks, R.string.plugins_capability_hooks_desc),
    MCP(R.string.plugins_capability_mcp, R.string.plugins_capability_mcp_desc),
    BACKENDS(R.string.plugins_capability_backends, R.string.plugins_capability_backends_desc),
    WORKFLOWS(R.string.plugins_capability_workflows, R.string.plugins_capability_workflows_desc),
    SESSIONS(R.string.plugins_capability_sessions, R.string.plugins_capability_sessions_desc),
    THEMES(R.string.plugin_theme_contribution_title, R.string.plugin_theme_contribution_description),
    MODEL_ACCESS(
        R.string.plugins_capability_model_access,
        R.string.plugins_capability_model_access_desc
    ),
    SHIZUKU(R.string.plugins_capability_shizuku, R.string.plugins_capability_shizuku_desc),
    OVERLAY(R.string.plugins_capability_overlay, R.string.plugins_capability_overlay_desc)
}

internal data class PluginContentItem(
    val icon: ImageVector,
    val title: String,
    val description: String,
    val category: PluginContentCategory
)

internal data class PluginCapabilityGroup(
    val category: PluginContentCategory,
    val icon: ImageVector,
    val title: String,
    val description: String,
    val items: List<PluginContentItem>
)

/** 插件能力按类别聚合；模型调用、Shizuku 与悬浮窗属于权限，不重复列在能力组里。 */
@Composable
internal fun pluginCapabilityGroups(content: PluginContent, languageTag: String): List<PluginCapabilityGroup> {
    val permissionCategories = setOf(
        PluginContentCategory.MODEL_ACCESS,
        PluginContentCategory.SHIZUKU,
        PluginContentCategory.OVERLAY
    )
    return pluginContentItems(content, languageTag)
        .filterNot { it.category in permissionCategories }
        .groupBy { it.category }
        .map { (category, items) ->
            PluginCapabilityGroup(
                category = category,
                icon = items.first().icon,
                title = stringResource(category.titleRes),
                description = stringResource(category.descriptionRes),
                items = items
            )
        }
        .sortedBy { it.category.ordinal }
}

/** 插件贡献逐项：(图标, 标题, 描述, 类别)。详情页与安装预览共用同一套条目。 */
@Composable
internal fun pluginContentItems(content: PluginContent, languageTag: String): List<PluginContentItem> {
    val items = mutableListOf<PluginContentItem>()
    content.skills.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.BookOpen,
            entry.localId,
            entry.skill.description,
            PluginContentCategory.SKILLS
        )
    }
    content.agents.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Users,
            entry.localId,
            entry.definition.description,
            PluginContentCategory.AGENTS
        )
    }
    content.workspaceTools.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Tool,
            entry.title.resolve(languageTag),
            entry.description.resolve(languageTag),
            PluginContentCategory.WORKSPACE_TOOLS
        )
    }
    content.languageServers.forEach { entry ->
        val install = entry.install
        items += PluginContentItem(
            FeatherIcons.Server,
            entry.name.resolve(languageTag),
            if (!install.isNullOrEmpty()) {
                stringResource(R.string.plugins_capability_language_server_installable, install.joinToString(" "))
            } else {
                entry.command.joinToString(" ")
            },
            PluginContentCategory.LANGUAGE_SERVERS
        )
    }
    content.uiEntries.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Settings,
            entry.title.resolve(languageTag),
            entry.slot.orEmpty(),
            PluginContentCategory.UI_ENTRIES
        )
    }
    content.tools.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Zap,
            entry.title.resolve(languageTag),
            entry.description.resolve(languageTag),
            PluginContentCategory.TOOLS
        )
    }
    content.hooks.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Activity,
            entry.event,
            entry.handler,
            PluginContentCategory.HOOKS
        )
    }
    content.mcp.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Server,
            entry.originalName,
            mcpDescription(entry),
            PluginContentCategory.MCP
        )
    }
    content.executionBackends.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                if (entry.capabilities.filesystem) stringResource(R.string.plugins_backend_cap_fs) else null,
                if (entry.capabilities.command) stringResource(R.string.plugins_backend_cap_command) else null,
                if (entry.capabilities.terminal) stringResource(R.string.plugins_backend_cap_terminal) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.Server,
            entry.name.resolve(languageTag),
            desc,
            PluginContentCategory.BACKENDS
        )
    }
    content.workflows.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                if (entry.capabilities.streaming) stringResource(R.string.plugins_workflow_cap_streaming) else null,
                if (entry.capabilities.tools) stringResource(R.string.plugins_workflow_cap_tools) else null,
                if (entry.capabilities.compaction) stringResource(R.string.plugins_workflow_cap_compaction) else null,
                if (entry.capabilities.titleGeneration) stringResource(R.string.plugins_workflow_cap_title_gen) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.Cpu,
            entry.title.resolve(languageTag),
            desc,
            PluginContentCategory.WORKFLOWS
        )
    }
    content.sessions.forEach { entry ->
        val desc = entry.description.resolve(languageTag).ifBlank {
            listOfNotNull(
                stringResource(R.string.plugins_session_cap_read),
                if (entry.handlers.createSession != null) stringResource(R.string.plugins_session_cap_create) else null,
                if (entry.handlers.renameSession != null) stringResource(R.string.plugins_session_cap_rename) else null,
                if (entry.handlers.pinSession != null) stringResource(R.string.plugins_session_cap_pin) else null,
                if (entry.handlers.deleteSession != null) stringResource(R.string.plugins_session_cap_delete) else null
            ).joinToString(" · ")
        }
        items += PluginContentItem(
            FeatherIcons.MessageSquare,
            entry.title.resolve(languageTag),
            desc,
            PluginContentCategory.SESSIONS
        )
    }
    content.themes.forEach { entry ->
        items += PluginContentItem(
            FeatherIcons.Image,
            entry.spec.name,
            entry.localId,
            PluginContentCategory.THEMES
        )
    }
    content.modelAccess?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Server,
            stringResource(R.string.plugins_model_access_section),
            "${declaration.purpose} · ${stringResource(R.string.plugins_model_access_desc)}",
            PluginContentCategory.MODEL_ACCESS
        )
    }
    content.shizuku?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Terminal,
            stringResource(R.string.plugins_shizuku_section),
            declaration.purpose,
            PluginContentCategory.SHIZUKU
        )
    }
    content.overlay?.let { declaration ->
        items += PluginContentItem(
            FeatherIcons.Monitor,
            stringResource(R.string.plugins_overlay_section),
            declaration.purpose,
            PluginContentCategory.OVERLAY
        )
    }
    return items
}

/** 在 [SettingsGroup] 内绘制插件贡献列表；空列表时显示无内容提示。 */
@Composable
internal fun PluginContentRows(content: PluginContent, languageTag: String, active: Boolean) {
    val items = pluginContentItems(content, languageTag)
    if (items.isEmpty()) {
        Text(
            text = stringResource(R.string.plugins_no_contents),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = 12.dp)
        )
    } else {
        items.forEachIndexed { index, item ->
            if (index > 0) SettingsDivider()
            ContentRow(
                icon = item.icon,
                title = item.title,
                description = item.description,
                active = active
            )
        }
    }
}

@Composable
internal fun ContentRow(
    icon: ImageVector,
    title: String,
    description: String,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .alpha(if (active) 1f else 0.5f)
            .padding(horizontal = Spacing.lg, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .background(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(modifier = Modifier.width(Spacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (description.isNotBlank()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
