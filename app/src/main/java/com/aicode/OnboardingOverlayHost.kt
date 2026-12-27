package com.aicode

import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.navigation.NavHostController
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.onboarding.domain.OnboardingCoordinator
import com.aicode.feature.onboarding.domain.OnboardingStateHolder
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.OnboardingOverlay
import com.aicode.feature.onboarding.presentation.OnboardingTargetRegistry
import com.aicode.feature.settings.presentation.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 首次启动引导覆层（覆盖所有路由之上，全程常驻顶层，页面切换平滑过渡绝不闪烁）。 */
@Composable
internal fun OnboardingOverlayHost(
    stateHolder: OnboardingStateHolder,
    coordinator: OnboardingCoordinator,
    registry: OnboardingTargetRegistry,
    navController: NavHostController,
    settingsViewModel: SettingsViewModel,
    agentViewModel: AIAgentViewModel,
    expanded: Boolean,
    sidebarCollapsed: MutableState<Boolean>,
    drawerState: DrawerState,
    scope: CoroutineScope
) {
    OnboardingOverlay(
        stateHolder = stateHolder,
        coordinator = coordinator,
        registry = registry,
        onNextStep = {
            val step = stateHolder.state.value.step
            when (step) {
                OnboardingStep.OPEN_SIDEBAR -> {
                    // 大屏侧栏本来就常驻，这里相当于「确保它展开」，不能再往 modal 抽屉里叠一层；
                    // 窄窗才真正拉开抽屉。
                    if (expanded) sidebarCollapsed.value = false else scope.launch { drawerState.open() }
                    coordinator.nextStep()
                }
                OnboardingStep.ENTER_SETTINGS -> {
                    navController.navigate("settings")
                    scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                    coordinator.nextStep()
                }
                OnboardingStep.CONFIG_PROVIDER -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_ADD -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_CONFIG_INFO -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_FETCH_MODELS -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                    val current = settingsViewModel.providers.value.firstOrNull()
                    if (current != null && current.models.isEmpty()) {
                        settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                    }
                    navController.popBackStack()
                    coordinator.nextStep()
                }
                OnboardingStep.OPEN_MODEL_PICKER -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                    val current = settingsViewModel.providers.value.firstOrNull()
                    if (current != null && current.models.isNotEmpty()) {
                        agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                    }
                    coordinator.nextStep()
                }
                OnboardingStep.TERMINAL_INITIALIZATION -> {
                    coordinator.nextStep()
                }
                OnboardingStep.AUTO_MODE -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SEND_MESSAGE -> {
                    coordinator.complete()
                }
            }
        },
        onTargetClick = {
            val step = stateHolder.state.value.step
            when (step) {
                OnboardingStep.OPEN_SIDEBAR -> {
                    // 大屏侧栏本来就常驻，这里相当于「确保它展开」，不能再往 modal 抽屉里叠一层；
                    // 窄窗才真正拉开抽屉。
                    if (expanded) sidebarCollapsed.value = false else scope.launch { drawerState.open() }
                    coordinator.nextStep()
                }
                OnboardingStep.ENTER_SETTINGS -> {
                    navController.navigate("settings")
                    scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                    coordinator.nextStep()
                }
                OnboardingStep.CONFIG_PROVIDER -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_ADD -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_CONFIG_INFO -> {
                    coordinator.nextStep()
                }
                OnboardingStep.PROVIDER_FETCH_MODELS -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                    val current = settingsViewModel.providers.value.firstOrNull()
                    if (current != null && current.models.isEmpty()) {
                        settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                    }
                    navController.popBackStack()
                    coordinator.nextStep()
                }
                OnboardingStep.OPEN_MODEL_PICKER -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                    val current = settingsViewModel.providers.value.firstOrNull()
                    if (current != null && current.models.isNotEmpty()) {
                        agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                    }
                    coordinator.nextStep()
                }
                OnboardingStep.TERMINAL_INITIALIZATION -> {
                    coordinator.nextStep()
                }
                OnboardingStep.AUTO_MODE -> {
                    coordinator.nextStep()
                }
                OnboardingStep.SEND_MESSAGE -> {
                    coordinator.complete()
                }
            }
        }
    )
}
