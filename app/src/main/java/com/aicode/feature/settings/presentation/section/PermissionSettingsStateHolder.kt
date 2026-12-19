package com.aicode.feature.settings.presentation.section

import com.aicode.feature.agent.domain.permission.PermissionRule
import com.aicode.feature.agent.domain.permission.PermissionRulesRepository
import com.aicode.feature.settings.data.repository.ToolSafetySettingsRepository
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
class PermissionSettingsStateHolder @Inject constructor(
    private val permissionRulesRepository: PermissionRulesRepository,
    private val toolSafetySettingsRepository: ToolSafetySettingsRepository
) : SectionStateHolder() {
    private val _globalRules = MutableStateFlow<List<PermissionRule>>(emptyList())
    val globalRules: StateFlow<List<PermissionRule>> = _globalRules.asStateFlow()

    private val _projectRules = MutableStateFlow<List<PermissionRule>>(emptyList())
    val projectRules: StateFlow<List<PermissionRule>> = _projectRules.asStateFlow()

    lateinit var currentProjectName: StateFlow<String?>
        private set

    private val _disableSafetyInterception = MutableStateFlow(false)
    val disableSafetyInterception: StateFlow<Boolean> = _disableSafetyInterception.asStateFlow()

    override fun onAttached() {
        currentProjectName = permissionRulesRepository.currentProjectNameFlow
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

        viewModelScope.launch {
            permissionRulesRepository.globalRulesFlow.collectLatest {
                _globalRules.value = it
            }
        }

        viewModelScope.launch {
            permissionRulesRepository.currentProjectRulesFlow.collectLatest {
                _projectRules.value = it
            }
        }

        viewModelScope.launch {
            toolSafetySettingsRepository.disableSafetyInterceptionFlow.collectLatest {
                _disableSafetyInterception.value = it
            }
        }
    }

    fun deleteGlobalRule(rule: PermissionRule) {
        viewModelScope.launch { permissionRulesRepository.removeGlobalRule(rule) }
    }

    fun deleteProjectRule(rule: PermissionRule) {
        val name = currentProjectName.value ?: return
        viewModelScope.launch { permissionRulesRepository.removeProjectRule(name, rule) }
    }

    fun promoteRuleToGlobal(rule: PermissionRule) {
        val name = currentProjectName.value ?: return
        viewModelScope.launch { permissionRulesRepository.promoteToGlobal(name, rule) }
    }

    fun setDisableSafetyInterception(disabled: Boolean) {
        viewModelScope.launch { toolSafetySettingsRepository.setDisableSafetyInterception(disabled) }
    }
}
