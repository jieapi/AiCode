package com.aicode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.feature.settings.presentation.component.openUrl
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import com.aicode.feature.starprompt.domain.StarPromptUiGate
import com.aicode.feature.starprompt.presentation.StarPromptDialog

/**
 * 求 Star 弹窗（全局宿主：累计前台满 3 小时后触发，点击「下次一定」按 3/7/14 天推迟，
 * 仅在 AI 空闲且聊天主界面无抽屉/弹窗时展示）。
 */
@Composable
internal fun StarPromptDialogHost(
    starPromptCoordinator: StarPromptCoordinator,
    agreementAccepted: Boolean,
    onboardingActive: Boolean,
    updateDialogVisible: Boolean,
    pluginActionPending: Boolean,
    activeSlotPageOpen: Boolean,
    drawerOpen: Boolean,
    touchLockActive: Boolean,
    currentRoute: String?
) {
    val uiGate = StarPromptUiGate(
        agreementAccepted = agreementAccepted,
        onboardingActive = onboardingActive,
        updateDialogVisible = updateDialogVisible,
        pluginActionPending = pluginActionPending,
        activeSlotPageOpen = activeSlotPageOpen,
        drawerOpen = drawerOpen,
        touchLockActive = touchLockActive,
        currentRoute = currentRoute
    )
    LaunchedEffect(uiGate) {
        starPromptCoordinator.updateUiGate(uiGate)
    }
    val starPromptVisible by starPromptCoordinator.dialogVisible.collectAsStateWithLifecycle()
    val starPromptManual by starPromptCoordinator.isManualPrompt.collectAsStateWithLifecycle()
    if (starPromptVisible && uiGate.allowsPrompt(manual = starPromptManual)) {
        val context = LocalContext.current
        StarPromptDialog(
            onGoToStar = {
                starPromptCoordinator.onGoToStar()
                openUrl(context, StarPromptCoordinator.GITHUB_REPO_URL)
            },
            onSnooze = { starPromptCoordinator.onSnooze() },
            onDismissForever = { starPromptCoordinator.onDismissForever() }
        )
    }
}
