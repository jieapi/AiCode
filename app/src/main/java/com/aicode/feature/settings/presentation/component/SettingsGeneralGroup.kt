package com.aicode.feature.settings.presentation.component

import androidx.compose.runtime.Composable
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.domain.model.DefaultSessionMode
import com.aicode.feature.settings.domain.model.StartupSessionMode
import com.aicode.feature.settings.data.repository.UpdateChannel
import com.aicode.feature.settings.presentation.TokenStatsUiState

/** 通用 / 后台运行 / Token 统计 / 关于分区渲染所需的只读数据。 */
internal data class SettingsGeneralState(
    val viewModel: SettingsViewModel,
    val autoRemoveStaleModels: Boolean,
    val startupSessionMode: StartupSessionMode,
    val defaultSessionMode: DefaultSessionMode,
    val firstByteTimeoutSec: Int,
    val streamIdleTimeoutSec: Int,
    val maxNetworkRetries: Int,
    val retryBaseDelaySec: Int,
    val retryMaxDelaySec: Int,
    val sftpChannelLimit: Int,
    val subagentMaxRunning: Int,
    val enterToSend: Boolean,
    val autoExpandReasoning: Boolean,
    val compactionThresholdPercent: Int,
    val sendFileMaxSizeMb: Int,
    val goalMaxTurns: Int,
    val goalMaxTokens: Int,
    val deleteExternalWorkspaceSessions: Boolean,
    val keepaliveEnabled: Boolean,
    val screenOnEnabled: Boolean,
    val agentSoundEnabled: Boolean,
    val liveNotificationEnabled: Boolean,
    val approvalNotificationEnabled: Boolean,
    val tokenStats: TokenStatsUiState,
    val updateCheckEnabled: Boolean,
    val updateCheckChannel: UpdateChannel,
    val githubMirror: String,
    val onSetGitHubMirror: (String) -> Unit,
    val onShowStarPrompt: () -> Unit
)

@Composable
internal fun SettingsGeneralGroupBody(
    current: SettingsSection,
    state: SettingsGeneralState,
    ui: SettingsUiState
) {
    with(state) {
        with(ui) {
            when (current) {
                SettingsSection.General -> GeneralSettingsSection(
                    autoRemoveStaleModels = autoRemoveStaleModels,
                    onToggleAutoRemoveStaleModels = { viewModel.setAutoRemoveStaleModels(it) },
                    startupSessionMode = startupSessionMode,
                    onSelectStartupSessionMode = { viewModel.setStartupSessionMode(it) },
                    defaultSessionMode = defaultSessionMode,
                    onSelectDefaultSessionMode = { viewModel.setDefaultSessionMode(it) },
                    firstByteTimeoutSec = firstByteTimeoutSec,
                    onSetFirstByteTimeoutSec = { viewModel.setFirstByteTimeoutSec(it) },
                    streamIdleTimeoutSec = streamIdleTimeoutSec,
                    onSetStreamIdleTimeoutSec = { viewModel.setStreamIdleTimeoutSec(it) },
                    maxNetworkRetries = maxNetworkRetries,
                    onSetMaxNetworkRetries = { viewModel.setMaxNetworkRetries(it) },
                    retryBaseDelaySec = retryBaseDelaySec,
                    onSetRetryBaseDelaySec = { viewModel.setRetryBaseDelaySec(it) },
                    retryMaxDelaySec = retryMaxDelaySec,
                    onSetRetryMaxDelaySec = { viewModel.setRetryMaxDelaySec(it) },
                    sftpChannelLimit = sftpChannelLimit,
                    onSetSftpChannelLimit = { viewModel.setSftpChannelLimit(it) },
                    subagentMaxRunning = subagentMaxRunning,
                    onSetSubagentMaxRunning = { viewModel.setSubagentMaxRunning(it) },
                    enterToSend = enterToSend,
                    onToggleEnterToSend = { viewModel.setEnterToSend(it) },
                    autoExpandReasoning = autoExpandReasoning,
                    onToggleAutoExpandReasoning = { viewModel.setAutoExpandReasoning(it) },
                    compactionThresholdPercent = compactionThresholdPercent,
                    onSetCompactionThresholdPercent = { viewModel.setCompactionThresholdPercent(it) },
                    sendFileMaxSizeMb = sendFileMaxSizeMb,
                    onSetSendFileMaxSizeMb = { viewModel.setSendFileMaxSizeMb(it) },
                    goalMaxTurns = goalMaxTurns,
                    onSetGoalMaxTurns = { viewModel.setGoalMaxTurns(it) },
                    goalMaxTokens = goalMaxTokens,
                    onSetGoalMaxTokens = { viewModel.setGoalMaxTokens(it) },
                    deleteExternalWorkspaceSessions = deleteExternalWorkspaceSessions,
                    onToggleDeleteExternalWorkspaceSessions = { viewModel.setDeleteExternalWorkspaceSessions(it) },
                    githubMirror = githubMirror,
                    onSetGitHubMirror = onSetGitHubMirror
                )
                SettingsSection.BackgroundRun -> BackgroundRunSection(
                    keepaliveEnabled = keepaliveEnabled,
                    onToggleKeepalive = { viewModel.setKeepaliveEnabled(it) },
                    screenOnEnabled = screenOnEnabled,
                    onToggleScreenOn = { viewModel.setScreenOnEnabled(it) },
                    agentSoundEnabled = agentSoundEnabled,
                    onToggleAgentSound = { viewModel.setAgentSoundEnabled(it) },
                    liveNotificationEnabled = liveNotificationEnabled,
                    onToggleLiveNotification = { viewModel.setLiveNotificationEnabled(it) },
                    approvalNotificationEnabled = approvalNotificationEnabled,
                    onToggleApprovalNotification = { viewModel.setApprovalNotificationEnabled(it) }
                )
                SettingsSection.TokenStats -> TokenStatsSection(
                    state = tokenStats,
                    onSelectPeriod = { viewModel.setTokenStatsPeriod(it) },
                    onSelectPage = { viewModel.setTokenStatsPage(it) },
                    onSelectProviderPage = { viewModel.setProviderStatsPage(it) },
                    onSelectModelPage = { viewModel.setModelStatsPage(it) },
                    onSelectFilterProvider = { viewModel.setFilterProviderId(it) },
                    onSelectFilterModel = { viewModel.setFilterModel(it) },
                    onSelectFilterCallKind = { viewModel.setFilterCallKind(it) },
                    onSelectFilterCallStatus = { viewModel.setFilterCallStatus(it) },
                    onClearFilters = { viewModel.clearTokenStatsFilters() }
                )
                SettingsSection.About -> AboutSection(
                    updateCheckEnabled = updateCheckEnabled,
                    updateCheckChannel = updateCheckChannel,
                    onToggleUpdateCheck = { viewModel.setUpdateCheckEnabled(it) },
                    onSelectChannel = { viewModel.setUpdateCheckChannel(it) },
                    onCheckUpdate = { viewModel.checkUpdate(manual = true) },
                    onShowStarPrompt = onShowStarPrompt
                )
                else -> {}
            }
        }
    }
}
