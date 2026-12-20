package com.aicode.feature.settings.presentation.component

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.ShizukuViewModel
import com.aicode.feature.agent.domain.permission.PermissionRule
import com.aicode.feature.agent.domain.permission.PermissionScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** 权限规则 / 工具开关 / 应用权限分区渲染所需的只读数据。 */
internal data class SettingsSystemState(
    val viewModel: SettingsViewModel,
    val currentProjectName: String?,
    val globalRules: List<PermissionRule>,
    val projectRules: List<PermissionRule>,
    val disableSafetyInterception: Boolean,
    val toggleableToolNames: List<String>
)

@Composable
internal fun SettingsSystemGroupBody(
    current: SettingsSection,
    state: SettingsSystemState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.Permissions -> PermissionsSection(
                    projectName = currentProjectName,
                    projectRules = projectRules,
                    globalRules = globalRules,
                    disableSafetyInterception = disableSafetyInterception,
                    toggleableToolNames = toggleableToolNames,
                    onDenyTool = viewModel::denyTool,
                    onToggleSafetyInterception = { viewModel.setDisableSafetyInterception(it) },
                    onDeleteProject = { viewModel.deleteProjectRule(it) },
                    onPromote = { viewModel.promoteRuleToGlobal(it) },
                    onDeleteGlobal = { viewModel.deleteGlobalRule(it) }
                )
                SettingsSection.AppPermissions -> {
                    val shizukuViewModel: ShizukuViewModel =
                        androidx.hilt.navigation.compose.hiltViewModel()
                    val shizukuState by shizukuViewModel.state.collectAsStateWithLifecycle()
                    AppPermissionsSection(
                        shizukuState = shizukuState,
                        onRequestShizukuPermission = { shizukuViewModel.requestPermission() },
                        onOpenShizuku = { shizukuViewModel.openShizukuApp() },
                        onRefreshShizuku = { shizukuViewModel.refresh() }
                    )
                }
                else -> {}
            }
        }
    }
}
