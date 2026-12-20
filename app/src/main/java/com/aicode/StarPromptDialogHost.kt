package com.aicode

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.ui.openUrl
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import com.aicode.feature.starprompt.domain.StarPromptUiGate
import com.aicode.feature.starprompt.presentation.StarPromptDialog

/**
 * 求 Star 弹窗（全局宿主：累计前台满 3 小时后触发，点击「下次一定」按 3/7/14 天推迟，
 * 仅在 AI 空闲、软键盘收起且聊天主界面无抽屉/弹窗时展示）。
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
    // 软键盘弹出即视为用户正在输入。IME 是窗口级状态，在这里直接读，不让 AppNavigation 随键盘动画逐帧重组。
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val uiGate = StarPromptUiGate(
        agreementAccepted = agreementAccepted,
        onboardingActive = onboardingActive,
        updateDialogVisible = updateDialogVisible,
        pluginActionPending = pluginActionPending,
        activeSlotPageOpen = activeSlotPageOpen,
        drawerOpen = drawerOpen,
        touchLockActive = touchLockActive,
        imeVisible = imeVisible,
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
