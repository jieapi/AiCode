package com.aicode

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.UpdateCheckUiState
import com.aicode.feature.settings.presentation.component.UpdateCheckDialog
import com.aicode.feature.settings.presentation.component.githubReleaseUrl
import com.aicode.feature.settings.presentation.component.openUrl

/**
 * 检查更新弹窗（全局宿主：自动检测与关于页手动检查共用，覆盖所有页面）。
 *
 * 可见性与当前状态由根节点订阅后传入：求 Star 弹窗的门控同样依赖这两个值，
 * 需要和根节点在同一次重组里读到一致的快照。
 */
@Composable
internal fun UpdateCheckDialogHost(
    settingsViewModel: SettingsViewModel,
    state: UpdateCheckUiState,
    showing: Boolean
) {
    if (showing) {
        val context = LocalContext.current
        val version = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
            }.getOrDefault("unknown")
        }
        UpdateCheckDialog(
            state = state,
            currentVersion = version,
            canInstallInApp = settingsViewModel.inAppInstallSupported,
            onDismiss = { settingsViewModel.dismissUpdateCheck() },
            onOpenRelease = { tag ->
                openUrl(context, githubReleaseUrl(tag))
                settingsViewModel.dismissUpdateCheck()
            },
            onDownload = { settingsViewModel.downloadAndInstall() }
        )
    }
}
