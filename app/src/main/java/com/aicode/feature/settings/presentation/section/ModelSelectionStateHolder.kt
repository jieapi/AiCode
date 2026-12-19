package com.aicode.feature.settings.presentation.section

import com.aicode.feature.agent.domain.subagent.SubagentModelTier
import com.aicode.feature.agent.domain.subagent.SubagentTierSelection
import com.aicode.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.ImageGenModelSettingsRepository
import com.aicode.feature.settings.data.repository.SubagentTierSettingsRepository
import com.aicode.feature.settings.data.repository.TitleModelSettingsRepository
import com.aicode.feature.settings.data.repository.VisionModelSettingsRepository
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@ViewModelScoped
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ModelSelectionStateHolder @Inject constructor(
    private val defaultModelSettingsRepository: DefaultModelSettingsRepository,
    private val visionModelSettingsRepository: VisionModelSettingsRepository,
    private val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    private val titleModelSettingsRepository: TitleModelSettingsRepository,
    private val subagentTierSettingsRepository: SubagentTierSettingsRepository,
    private val imageGenModelSettingsRepository: ImageGenModelSettingsRepository
) : SectionStateHolder() {
    /** 新会话默认模型（主页空会话中选择后记忆），供未绑定会话回退。 */
    lateinit var defaultModelProviderId: StateFlow<String>
        private set
    lateinit var defaultModel: StateFlow<String>
        private set

    /** 识图模型选择：providerId 为空即「跟随当前聊天模型」。 */
    private val _visionProviderId = MutableStateFlow("")
    val visionProviderId: StateFlow<String> = _visionProviderId.asStateFlow()

    private val _visionModel = MutableStateFlow("")
    val visionModel: StateFlow<String> = _visionModel.asStateFlow()

    /** 压缩专用模型选择：providerId 为空即「跟随当前聊天模型」。 */
    private val _compactionProviderId = MutableStateFlow("")
    val compactionProviderId: StateFlow<String> = _compactionProviderId.asStateFlow()

    private val _compactionModel = MutableStateFlow("")
    val compactionModel: StateFlow<String> = _compactionModel.asStateFlow()

    /** 标题总结专用模型选择：providerId 为空即「跟随当前聊天模型」。 */
    private val _titleProviderId = MutableStateFlow("")
    val titleProviderId: StateFlow<String> = _titleProviderId.asStateFlow()

    private val _titleModel = MutableStateFlow("")
    val titleModel: StateFlow<String> = _titleModel.asStateFlow()

    /**
     * 子代理模型档位：三档各一对 (providerId, model)，空串即该档未配置。
     * 映射始终包含全部档位，UI 直接按档位取用，不必判空。
     */
    private val _subagentTierSelections = MutableStateFlow(
        SubagentModelTier.entries.associateWith { SubagentTierSelection() }
    )
    val subagentTierSelections: StateFlow<Map<SubagentModelTier, SubagentTierSelection>> =
        _subagentTierSelections.asStateFlow()

    /** 生图专用模型选择：providerId 为空即未配置（生图不跟随聊天模型）。 */
    private val _imageGenProviderId = MutableStateFlow("")
    val imageGenProviderId: StateFlow<String> = _imageGenProviderId.asStateFlow()

    private val _imageGenModel = MutableStateFlow("")
    val imageGenModel: StateFlow<String> = _imageGenModel.asStateFlow()

    override fun onAttached() {
        defaultModelProviderId = defaultModelSettingsRepository.providerIdFlow
            .stateIn(viewModelScope, SharingStarted.Eagerly, "")
        defaultModel = defaultModelSettingsRepository.modelFlow
            .stateIn(viewModelScope, SharingStarted.Eagerly, "")

        viewModelScope.launch {
            visionModelSettingsRepository.providerIdFlow.collectLatest {
                _visionProviderId.value = it
            }
        }

        viewModelScope.launch {
            visionModelSettingsRepository.modelFlow.collectLatest {
                _visionModel.value = it
            }
        }

        viewModelScope.launch {
            compactionModelSettingsRepository.providerIdFlow.collectLatest {
                _compactionProviderId.value = it
            }
        }

        viewModelScope.launch {
            compactionModelSettingsRepository.modelFlow.collectLatest {
                _compactionModel.value = it
            }
        }

        viewModelScope.launch {
            titleModelSettingsRepository.providerIdFlow.collectLatest {
                _titleProviderId.value = it
            }
        }

        viewModelScope.launch {
            titleModelSettingsRepository.modelFlow.collectLatest {
                _titleModel.value = it
            }
        }

        // 三档子代理模型：任一档变化即刷新快照，UI 按档位渲染。
        SubagentModelTier.entries.forEach { tier ->
            viewModelScope.launch {
                subagentTierSettingsRepository.selectionFlow(tier).collectLatest { selection ->
                    _subagentTierSelections.value = _subagentTierSelections.value + (tier to selection)
                }
            }
        }

        viewModelScope.launch {
            imageGenModelSettingsRepository.providerIdFlow.collectLatest {
                _imageGenProviderId.value = it
            }
        }

        viewModelScope.launch {
            imageGenModelSettingsRepository.modelFlow.collectLatest {
                _imageGenModel.value = it
            }
        }
    }

    /** 设置识图模型；providerId 留空等同 [clearVisionModel]（跟随聊天模型）。 */
    fun setVisionModel(providerId: String, model: String) {
        viewModelScope.launch {
            visionModelSettingsRepository.setVisionModel(providerId, model)
        }
    }

    /** 清空识图模型——回退到跟随当前聊天模型。 */
    fun clearVisionModel() {
        viewModelScope.launch {
            visionModelSettingsRepository.clear()
        }
    }

    /** 设置压缩专用模型；providerId 留空等同 [clearCompactionModel]（跟随聊天模型）。 */
    fun setCompactionModel(providerId: String, model: String) {
        viewModelScope.launch {
            compactionModelSettingsRepository.setCompactionModel(providerId, model)
        }
    }

    /** 清空压缩专用模型——回退到跟随当前聊天模型。 */
    fun clearCompactionModel() {
        viewModelScope.launch {
            compactionModelSettingsRepository.clear()
        }
    }

    /** 设置标题总结专用模型；providerId 留空等同 [clearTitleModel]（跟随聊天模型）。 */
    fun setTitleModel(providerId: String, model: String) {
        viewModelScope.launch {
            titleModelSettingsRepository.setTitleModel(providerId, model)
        }
    }

    /** 清空标题总结专用模型——回退到跟随当前聊天模型。 */
    fun clearTitleModel() {
        viewModelScope.launch {
            titleModelSettingsRepository.clear()
        }
    }

    /** 设置某子代理模型档位绑定的模型；两个参数都留空等同 [clearSubagentTier]。 */
    fun setSubagentTierModel(tier: SubagentModelTier, providerId: String, model: String) {
        viewModelScope.launch {
            if (providerId.isBlank() || model.isBlank()) {
                subagentTierSettingsRepository.clear(tier)
            } else {
                subagentTierSettingsRepository.setSelection(tier, providerId, model)
            }
        }
    }

    /** 清空某档位——该档回退到「未配置」，派发时按降级链处理。 */
    fun clearSubagentTier(tier: SubagentModelTier) {
        viewModelScope.launch {
            subagentTierSettingsRepository.clear(tier)
        }
    }

    /** 设置生图专用模型；providerId 留空等同 [clearImageGenModel]（未配置）。 */
    fun setImageGenModel(providerId: String, model: String) {
        viewModelScope.launch {
            imageGenModelSettingsRepository.setImageGenModel(providerId, model)
        }
    }

    /** 清空生图专用模型——回到未配置状态（生图工具将提示先配置）。 */
    fun clearImageGenModel() {
        viewModelScope.launch {
            imageGenModelSettingsRepository.clear()
        }
    }
}
