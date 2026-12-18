package com.aicode.feature.settings.presentation.component

import androidx.compose.runtime.Composable
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.agent.domain.subagent.SubagentModelTier
import com.aicode.feature.agent.domain.subagent.SubagentTierSelection

/** 供应商列表 / 默认模型分区渲染所需的只读数据。 */
internal data class SettingsProvidersState(
    val viewModel: SettingsViewModel,
    val providers: List<AIProviderConfig>,
    val modelMetadata: Map<String, ModelMetadata>,
    val visionProviderId: String,
    val visionModel: String,
    val compactionProviderId: String,
    val compactionModel: String,
    val titleProviderId: String,
    val titleModel: String,
    val imageGenProviderId: String,
    val imageGenModel: String,
    val subagentTierSelections: Map<SubagentModelTier, SubagentTierSelection>
)

@Composable
internal fun SettingsProvidersGroupBody(
    current: SettingsSection,
    state: SettingsProvidersState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.Providers -> ProvidersSection(
                    providers = providers,
                    selection = selectionFor(SettingsSection.Providers),
                    onEdit = {
                        editingProvider = it
                        section = SettingsSection.ProviderEditor
                    },
                    onDelete = { viewModel.deleteProvider(it.id) },
                    onReorder = { fromIndex, toIndex ->
                        viewModel.reorderProviders(fromIndex, toIndex)
                    },
                    onBatchDelete = { ids -> viewModel.deleteProviders(ids) },
                    onBatchSetEnabled = { ids, enabled -> viewModel.setProvidersEnabled(ids, enabled) }
                )
                SettingsSection.DefaultModels -> DefaultModelsSection(
                    providers = providers,
                    visionProviderId = visionProviderId,
                    visionModel = visionModel,
                    compactionProviderId = compactionProviderId,
                    compactionModel = compactionModel,
                    titleProviderId = titleProviderId,
                    titleModel = titleModel,
                    imageGenProviderId = imageGenProviderId,
                    imageGenModel = imageGenModel,
                    subagentTierSelections = subagentTierSelections,
                    modelMetadata = modelMetadata,
                    onLoadMetadata = { viewModel.loadAllModelMetadata() },
                    onSelectVisionModel = { pid, m -> viewModel.setVisionModel(pid, m) },
                    onClearVisionModel = { viewModel.clearVisionModel() },
                    onSelectCompactionModel = { pid, m -> viewModel.setCompactionModel(pid, m) },
                    onClearCompactionModel = { viewModel.clearCompactionModel() },
                    onSelectTitleModel = { pid, m -> viewModel.setTitleModel(pid, m) },
                    onClearTitleModel = { viewModel.clearTitleModel() },
                    onSelectImageGenModel = { pid, m -> viewModel.setImageGenModel(pid, m) },
                    onClearImageGenModel = { viewModel.clearImageGenModel() },
                    onSelectSubagentTierModel = { tier, pid, m -> viewModel.setSubagentTierModel(tier, pid, m) },
                    onClearSubagentTierModel = { tier -> viewModel.clearSubagentTier(tier) }
                )
                else -> {}
            }
        }
    }
}
