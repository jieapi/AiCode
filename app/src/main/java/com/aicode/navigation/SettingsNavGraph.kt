package com.aicode.navigation

import androidx.compose.material3.DrawerState
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.aicode.WorkspaceNavigation
import com.aicode.WorkspaceNavigationStateHolder
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.onboarding.data.OnboardingRepository
import com.aicode.feature.onboarding.domain.OnboardingCoordinator
import com.aicode.feature.onboarding.domain.OnboardingStateHolder
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.component.SettingsScreen
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** 设置页路由。 */
internal fun NavGraphBuilder.settingsNavGraph(
    navController: NavHostController,
    settingsViewModel: SettingsViewModel,
    agentViewModel: AIAgentViewModel,
    workspaceNavigation: WorkspaceNavigationStateHolder,
    onboardingRepository: OnboardingRepository,
    onboardingCoordinator: OnboardingCoordinator,
    onboardingStateHolder: OnboardingStateHolder,
    starPromptCoordinator: StarPromptCoordinator,
    expanded: Boolean,
    scope: CoroutineScope,
    drawerState: DrawerState,
    revealChatOnPhone: () -> Unit
) {
    composable("settings") {
        val onboardingUiState by onboardingStateHolder.state.collectAsStateWithLifecycle()
        // 复用 Activity 级 settingsViewModel（MainActivity 顶部已创建并 init），
        // 避免进入设置页时再建一个 NavBackStackEntry 级实例、重复跑 init 与 9 路 flow 订阅，
        // 这是侧边栏点设置「卡一下」的主因。
        SettingsScreen(
            viewModel = settingsViewModel,
            onNavigateBack = {
                navController.popBackStack()
                // 大屏返回聊天页后侧栏本就常驻，不再弹 modal 抽屉。
                if (!expanded) scope.launch { drawerState.open() }
            },
            onStopAllAndCloseTerminal = { agentViewModel.stopAllAndCloseTerminal() },
            onOpenSessionInWorkspace = { targetWs, sessionId ->
                workspaceNavigation.requestWorkspaceNavigation(
                    WorkspaceNavigation(targetWs.ref, targetWs.path, sessionId = sessionId)
                )
                navController.popBackStack()
            },
            onFollowMovedSession = { targetWs, sessionId ->
                workspaceNavigation.requestWorkspaceNavigation(
                    WorkspaceNavigation(targetWs.ref, targetWs.path, sessionId = sessionId)
                )
            },
            onSessionsMutated = {
                agentViewModel.ensureCurrentSessionStillInWorkspace()
            },
            onRerunOnboarding = {
                // 从设置页「重新运行引导」：清状态回 in_progress、激活引导并回聊天页。
                scope.launch {
                    onboardingRepository.resetToInProgress()
                    onboardingCoordinator.resetAndStart()
                    revealChatOnPhone()
                    navController.navigate("chat") {
                        popUpTo("chat") { inclusive = false }
                    }
                }
            },
            onShowStarPrompt = { starPromptCoordinator.showManual() },
            onboardingStep = onboardingUiState.step.takeIf { onboardingUiState.active },
            onOnboardingModelAdded = {
                val onboarding = onboardingStateHolder.state.value
                if (onboarding.active && onboarding.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                    navController.popBackStack()
                    onboardingCoordinator.nextStep()
                }
            },
            onOnboardingDismissFetchDialog = {
                val onboarding = onboardingStateHolder.state.value
                if (onboarding.active && onboarding.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                    onboardingCoordinator.goToStep(OnboardingStep.PROVIDER_FETCH_MODELS)
                }
            }
        )
    }
}
