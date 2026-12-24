package com.aicode.feature.settings.presentation.component

import android.widget.Toast
import androidx.compose.runtime.mutableStateOf
import com.aicode.core.ui.ListSelectionState
import com.aicode.R
import com.aicode.core.ui.MarkdownRenderCache
import com.aicode.feature.agent.domain.mcp.McpScope
import com.aicode.feature.agent.domain.mcp.McpServerEntry
import com.aicode.feature.agent.domain.prompt.PromptFragment
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.settings.presentation.SkillUiEntry
import com.aicode.feature.agent.domain.skill.SkillScope
import com.aicode.feature.settings.presentation.SubAgentUiEntry
import com.aicode.core.plugin.PluginPage
import com.aicode.feature.settings.plugin.PluginDevProjectRef
import com.aicode.feature.settings.plugin.PluginStoreItemRef
import kotlinx.coroutines.launch
import com.aicode.feature.settings.data.local.ProviderPreset
import android.content.Context
import androidx.compose.runtime.MutableState
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * 设置页的本地 UI 状态：分区栈、弹层开关、编辑目标与列表多选状态。
 *
 * 状态仍由 SettingsScreen 创建并持有，子 Composable 通过同一实例读写，不额外复制。
 */
internal class SettingsUiState(
    private val context: Context,
    private val appearanceScope: CoroutineScope,
    resetAppearanceState: MutableState<Boolean>
) {
    private val resetAppearance: MutableState<Boolean> = resetAppearanceState

    var section by mutableStateOf(SettingsSection.Menu)
    var logReturnSection by mutableStateOf(SettingsSection.Menu)
    var appearanceBusy by mutableStateOf(false)
    var editingProvider by mutableStateOf<AIProviderConfig?>(null)
    var showAddProviderSheet by mutableStateOf(false)
    var providerPresetPrefill by mutableStateOf<ProviderPreset?>(null)
    var showMcpDialog by mutableStateOf(false)
    var editingMcp by mutableStateOf<McpServerEntry?>(null)
    var showMcpAddSheet by mutableStateOf(false)
    var showMcpJsonImport by mutableStateOf(false)
    var mcpAddScope by mutableStateOf(McpScope.PROJECT)
    var selectedSkill by mutableStateOf<SkillUiEntry?>(null)
    var skillToDelete by mutableStateOf<SkillUiEntry?>(null)
    var showResetPrompts by mutableStateOf(false)
    var promptEditTarget by mutableStateOf<PromptEditTarget?>(null)
    var selectedPrompt by mutableStateOf<PromptFragment?>(null)
    var showPromptsAnnouncement by mutableStateOf(false)
    var promptEditorReturn by mutableStateOf(SettingsSection.Prompts)
    var editingSkill by mutableStateOf<SkillUiEntry?>(null)
    var skillEditorReturn by mutableStateOf(SettingsSection.Skills)
    var pendingSkillName by mutableStateOf<String?>(null)
    var showSkillAddSheet by mutableStateOf(false)
    var skillImportScope by mutableStateOf(SkillScope.GLOBAL)
    var selectedPluginId by mutableStateOf<String?>(null)
    var selectedStoreItem by mutableStateOf<PluginStoreItemRef?>(null)
    var selectedDevProject by mutableStateOf<PluginDevProjectRef?>(null)
    var showPluginSettingsSheet by mutableStateOf(false)
    var showPluginAddSheet by mutableStateOf(false)
    var showPluginUninstallConfirm by mutableStateOf(false)
    var activePluginPage by mutableStateOf<PluginPage?>(null)
    var selectedSubAgent by mutableStateOf<SubAgentUiEntry?>(null)
    var subAgentToDelete by mutableStateOf<SubAgentUiEntry?>(null)
    var editingSubAgent by mutableStateOf<SubAgentUiEntry?>(null)
    var subAgentEditorReturn by mutableStateOf(SettingsSection.SubAgents)
    var pendingSubAgentName by mutableStateOf<String?>(null)
    var showContainerAddSheet by mutableStateOf(false)
    var showContainerAnnouncement by mutableStateOf(false)
    var showImageSourceSheet by mutableStateOf(false)
    var showBackgroundSheet by mutableStateOf(false)
    var showLanguageSheet by mutableStateOf(false)
    var showResetTokenStats by mutableStateOf(false)
    var showLogLevelSheet by mutableStateOf(false)
    var showLogShareMenu by mutableStateOf(false)
    var showLogMoreMenu by mutableStateOf(false)
    var showLogPathDialog by mutableStateOf(false)
    var clearLogsConfirmCurrentOnly by mutableStateOf<Boolean?>(null)
    var showTerminalSettingsSheet by mutableStateOf(false)

    var showResetAppearance: Boolean
        get() = resetAppearance.value
        set(value) {
            resetAppearance.value = value
        }

    // 各列表页的多选状态：顶栏「多选」开关在本页 Scaffold 里，所以状态必须提到这里统一持有。
    // 用普通 map（非 snapshot）新建容器，避免在组合期写快照状态；Compose 状态在 ListSelectionState 内部。
    private val listSelections = mutableMapOf<SettingsSection, ListSelectionState>()

    val subAgentMarkdownCache = MarkdownRenderCache()
    val skillMarkdownCache = MarkdownRenderCache()

    fun selectionFor(target: SettingsSection): ListSelectionState =
        listSelections.getOrPut(target) { ListSelectionState() }

    fun updateAppearance(
        errorRes: Int = R.string.appearance_pack_apply_failed,
        action: suspend () -> Boolean
    ) {
        if (appearanceBusy) return
        appearanceBusy = true
        appearanceScope.launch {
            try {
                if (!action()) Toast.makeText(context, errorRes, Toast.LENGTH_SHORT).show()
            } finally {
                appearanceBusy = false
            }
        }
    }
}
