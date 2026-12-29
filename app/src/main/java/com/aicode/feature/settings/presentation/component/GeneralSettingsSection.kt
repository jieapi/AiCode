package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.aicode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppSwitch
import com.aicode.core.ui.AppTextField
import com.aicode.feature.settings.data.repository.MAX_RETRY_DELAY_SEC
import com.aicode.feature.settings.data.repository.MAX_SFTP_CHANNEL_LIMIT
import com.aicode.feature.settings.data.repository.MAX_SUBAGENT_MAX_RUNNING
import com.aicode.feature.settings.data.repository.MIN_SFTP_CHANNEL_LIMIT
import com.aicode.feature.settings.data.repository.MIN_SUBAGENT_MAX_RUNNING
import com.aicode.feature.settings.domain.model.DefaultSessionMode
import com.aicode.feature.settings.domain.model.StartupSessionMode
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.AppIcon

/**
 * 偏好设置：集中放置不属于单个提供商配置、也不针对某个专用模型的全局偏好。
 */
@Composable
internal fun GeneralSettingsSection(
    autoRemoveStaleModels: Boolean,
    onToggleAutoRemoveStaleModels: (Boolean) -> Unit,
    startupSessionMode: StartupSessionMode,
    onSelectStartupSessionMode: (StartupSessionMode) -> Unit,
    defaultSessionMode: DefaultSessionMode,
    onSelectDefaultSessionMode: (DefaultSessionMode) -> Unit,
    firstByteTimeoutSec: Int,
    onSetFirstByteTimeoutSec: (Int) -> Unit,
    streamIdleTimeoutSec: Int,
    onSetStreamIdleTimeoutSec: (Int) -> Unit,
    maxNetworkRetries: Int,
    onSetMaxNetworkRetries: (Int) -> Unit,
    retryBaseDelaySec: Int,
    onSetRetryBaseDelaySec: (Int) -> Unit,
    retryMaxDelaySec: Int,
    onSetRetryMaxDelaySec: (Int) -> Unit,
    sftpChannelLimit: Int,
    onSetSftpChannelLimit: (Int) -> Unit,
    subagentMaxRunning: Int,
    onSetSubagentMaxRunning: (Int) -> Unit,
    enterToSend: Boolean,
    onToggleEnterToSend: (Boolean) -> Unit,
    autoExpandReasoning: Boolean,
    onToggleAutoExpandReasoning: (Boolean) -> Unit,
    compactionThresholdPercent: Int,
    onSetCompactionThresholdPercent: (Int) -> Unit,
    sendFileMaxSizeMb: Int,
    onSetSendFileMaxSizeMb: (Int) -> Unit,
    goalMaxTurns: Int,
    onSetGoalMaxTurns: (Int) -> Unit,
    goalMaxTokens: Int,
    onSetGoalMaxTokens: (Int) -> Unit,
    deleteExternalWorkspaceSessions: Boolean,
    onToggleDeleteExternalWorkspaceSessions: (Boolean) -> Unit,
    githubMirror: String,
    onSetGitHubMirror: (String) -> Unit
) {
    var showStartupSessionSheet by remember { mutableStateOf(false) }
    var showDefaultSessionSheet by remember { mutableStateOf(false) }
    var editingFirstByteTimeout by remember { mutableStateOf(false) }
    var editingStreamIdleTimeout by remember { mutableStateOf(false) }
    var editingMaxNetworkRetries by remember { mutableStateOf(false) }
    var editingRetryBaseDelay by remember { mutableStateOf(false) }
    var editingRetryMaxDelay by remember { mutableStateOf(false) }
    var editingGitHubMirror by remember { mutableStateOf(false) }
    var editingSftpChannelLimit by remember { mutableStateOf(false) }
    var editingSubagentMaxRunning by remember { mutableStateOf(false) }
    var editingCompactionThreshold by remember { mutableStateOf(false) }
    var editingSendFileMaxSize by remember { mutableStateOf(false) }
    var editingGoalMaxTurns by remember { mutableStateOf(false) }
    var editingGoalMaxTokens by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = Spacing.lg)
            .padding(bottom = Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        SettingsGroupHeader(text = stringResource(R.string.settings_general_models))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_auto_remove_stale_models),
                subtitle = stringResource(R.string.settings_auto_remove_stale_models_desc),
                trailing = {
                    AppSwitch(
                        checked = autoRemoveStaleModels,
                        onCheckedChange = onToggleAutoRemoveStaleModels
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_compaction_threshold),
                subtitle = stringResource(R.string.settings_compaction_threshold_desc),
                onClick = { editingCompactionThreshold = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_percent_value, compactionThresholdPercent),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_session))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_startup_session),
                onClick = { showStartupSessionSheet = true },
                trailing = {
                    Text(
                        text = stringResource(startupSessionMode.labelRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_default_session_mode),
                onClick = { showDefaultSessionSheet = true },
                trailing = {
                    Text(
                        text = stringResource(defaultSessionMode.labelRes()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_delete_external_workspace_sessions),
                subtitle = stringResource(R.string.settings_delete_external_workspace_sessions_desc),
                trailing = {
                    AppSwitch(
                        checked = deleteExternalWorkspaceSessions,
                        onCheckedChange = onToggleDeleteExternalWorkspaceSessions
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_reply))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_auto_expand_reasoning),
                subtitle = stringResource(R.string.settings_auto_expand_reasoning_desc),
                trailing = {
                    AppSwitch(
                        checked = autoExpandReasoning,
                        onCheckedChange = onToggleAutoExpandReasoning
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_input))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_enter_to_send),
                subtitle = stringResource(R.string.settings_enter_to_send_desc),
                trailing = {
                    AppSwitch(
                        checked = enterToSend,
                        onCheckedChange = onToggleEnterToSend
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_network))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_first_byte_timeout),
                subtitle = stringResource(R.string.settings_first_byte_timeout_desc),
                onClick = { editingFirstByteTimeout = true },
                trailing = {
                    Text(
                        text = timeoutLabel(firstByteTimeoutSec),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_stream_idle_timeout),
                subtitle = stringResource(R.string.settings_stream_idle_timeout_desc),
                onClick = { editingStreamIdleTimeout = true },
                trailing = {
                    Text(
                        text = timeoutLabel(streamIdleTimeoutSec),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_max_network_retries),
                subtitle = stringResource(R.string.settings_max_network_retries_desc),
                onClick = { editingMaxNetworkRetries = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_retries_count, maxNetworkRetries),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_retry_base_delay),
                subtitle = stringResource(R.string.settings_retry_base_delay_desc),
                onClick = { editingRetryBaseDelay = true },
                trailing = {
                    Text(
                        text = delayLabel(retryBaseDelaySec),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_retry_max_delay),
                subtitle = stringResource(R.string.settings_retry_max_delay_desc),
                onClick = { editingRetryMaxDelay = true },
                trailing = {
                    Text(
                        text = delayLabel(retryMaxDelaySec),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            // GitHub 加速镜像：更新包、插件与仓库数据共用；留空表示直连
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_github_mirror),
                subtitle = stringResource(R.string.settings_github_mirror_desc),
                onClick = { editingGitHubMirror = true },
                trailing = {
                    Text(
                        text = stringResource(
                            if (githubMirror.isEmpty()) R.string.github_mirror_state_direct
                            else R.string.github_mirror_state_proxy
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 170.dp)
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_remote))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_sftp_channel_limit),
                subtitle = stringResource(R.string.settings_sftp_channel_limit_desc),
                onClick = { editingSftpChannelLimit = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_sftp_channel_limit_value, sftpChannelLimit),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_tools))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_sendfile_max_size),
                subtitle = stringResource(R.string.settings_sendfile_max_size_desc),
                onClick = { editingSendFileMaxSize = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_mb_value, sendFileMaxSizeMb),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_subagent_max_running),
                subtitle = stringResource(R.string.settings_subagent_max_running_desc),
                onClick = { editingSubagentMaxRunning = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_subagent_max_running_value, subagentMaxRunning),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
        }

        SettingsGroupHeader(text = stringResource(R.string.settings_general_goal))
        SettingsGroup {
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_goal_max_turns),
                subtitle = stringResource(R.string.settings_goal_max_turns_desc),
                onClick = { editingGoalMaxTurns = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_turns_value, goalMaxTurns),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
            SettingsDivider()
            SettingsRow(
                icon = null,
                title = stringResource(R.string.settings_goal_max_tokens),
                subtitle = stringResource(R.string.settings_goal_max_tokens_desc),
                onClick = { editingGoalMaxTokens = true },
                trailing = {
                    Text(
                        text = stringResource(R.string.settings_tokens_value, goalMaxTokens),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.semanticColors.subtleText
                    )
                }
            )
        }
    }

    if (showStartupSessionSheet) {
        ChoiceSheet(
            title = stringResource(R.string.settings_startup_session),
            options = StartupSessionMode.entries,
            selected = startupSessionMode,
            onSelect = {
                onSelectStartupSessionMode(it)
                showStartupSessionSheet = false
            },
            onDismiss = { showStartupSessionSheet = false },
            labelRes = StartupSessionMode::labelRes,
            descRes = StartupSessionMode::descRes
        )
    }

    if (showDefaultSessionSheet) {
        ChoiceSheet(
            title = stringResource(R.string.settings_default_session_mode),
            options = DefaultSessionMode.entries,
            selected = defaultSessionMode,
            onSelect = {
                onSelectDefaultSessionMode(it)
                showDefaultSessionSheet = false
            },
            onDismiss = { showDefaultSessionSheet = false },
            labelRes = DefaultSessionMode::labelRes,
            descRes = DefaultSessionMode::descRes
        )
    }

    if (editingFirstByteTimeout) {
        NumberInputDialog(
            title = stringResource(R.string.settings_first_byte_timeout),
            initialValue = firstByteTimeoutSec,
            hint = stringResource(R.string.settings_timeout_input_hint),
            onConfirm = {
                onSetFirstByteTimeoutSec(it)
                editingFirstByteTimeout = false
            },
            onDismiss = { editingFirstByteTimeout = false }
        )
    }

    if (editingStreamIdleTimeout) {
        NumberInputDialog(
            title = stringResource(R.string.settings_stream_idle_timeout),
            initialValue = streamIdleTimeoutSec,
            hint = stringResource(R.string.settings_timeout_input_hint),
            onConfirm = {
                onSetStreamIdleTimeoutSec(it)
                editingStreamIdleTimeout = false
            },
            onDismiss = { editingStreamIdleTimeout = false }
        )
    }

    if (editingMaxNetworkRetries) {
        NumberInputDialog(
            title = stringResource(R.string.settings_max_network_retries),
            initialValue = maxNetworkRetries,
            hint = stringResource(R.string.settings_retries_input_hint),
            onConfirm = {
                onSetMaxNetworkRetries(it)
                editingMaxNetworkRetries = false
            },
            onDismiss = { editingMaxNetworkRetries = false }
        )
    }

    if (editingRetryBaseDelay) {
        NumberInputDialog(
            title = stringResource(R.string.settings_retry_base_delay),
            initialValue = retryBaseDelaySec,
            hint = stringResource(R.string.settings_retry_delay_input_hint),
            maxValue = MAX_RETRY_DELAY_SEC,
            onConfirm = {
                onSetRetryBaseDelaySec(it)
                editingRetryBaseDelay = false
            },
            onDismiss = { editingRetryBaseDelay = false }
        )
    }

    if (editingRetryMaxDelay) {
        NumberInputDialog(
            title = stringResource(R.string.settings_retry_max_delay),
            initialValue = retryMaxDelaySec,
            hint = stringResource(R.string.settings_retry_delay_input_hint),
            maxValue = MAX_RETRY_DELAY_SEC,
            onConfirm = {
                onSetRetryMaxDelaySec(it)
                editingRetryMaxDelay = false
            },
            onDismiss = { editingRetryMaxDelay = false }
        )
    }

    if (editingGitHubMirror) {
        GitHubMirrorSheet(
            current = githubMirror,
            onConfirm = {
                onSetGitHubMirror(it)
                editingGitHubMirror = false
            },
            onDismiss = { editingGitHubMirror = false }
        )
    }

    if (editingSftpChannelLimit) {
        NumberInputDialog(
            title = stringResource(R.string.settings_sftp_channel_limit),
            initialValue = sftpChannelLimit,
            hint = stringResource(R.string.settings_sftp_channel_limit_input_hint),
            minValue = MIN_SFTP_CHANNEL_LIMIT,
            maxValue = MAX_SFTP_CHANNEL_LIMIT,
            onConfirm = {
                onSetSftpChannelLimit(it)
                editingSftpChannelLimit = false
            },
            onDismiss = { editingSftpChannelLimit = false }
        )
    }

    if (editingSubagentMaxRunning) {
        NumberInputDialog(
            title = stringResource(R.string.settings_subagent_max_running),
            initialValue = subagentMaxRunning,
            hint = stringResource(R.string.settings_subagent_max_running_input_hint),
            minValue = MIN_SUBAGENT_MAX_RUNNING,
            maxValue = MAX_SUBAGENT_MAX_RUNNING,
            onConfirm = {
                onSetSubagentMaxRunning(it)
                editingSubagentMaxRunning = false
            },
            onDismiss = { editingSubagentMaxRunning = false }
        )
    }

    if (editingCompactionThreshold) {
        NumberInputDialog(
            title = stringResource(R.string.settings_compaction_threshold),
            initialValue = compactionThresholdPercent,
            hint = stringResource(R.string.settings_compaction_threshold_input_hint),
            minValue = 1,
            maxValue = 100,
            onConfirm = {
                onSetCompactionThresholdPercent(it)
                editingCompactionThreshold = false
            },
            onDismiss = { editingCompactionThreshold = false }
        )
    }

    if (editingSendFileMaxSize) {
        NumberInputDialog(
            title = stringResource(R.string.settings_sendfile_max_size),
            initialValue = sendFileMaxSizeMb,
            hint = stringResource(R.string.settings_sendfile_max_size_input_hint),
            minValue = 1,
            onConfirm = {
                onSetSendFileMaxSizeMb(it)
                editingSendFileMaxSize = false
            },
            onDismiss = { editingSendFileMaxSize = false }
        )
    }

    if (editingGoalMaxTurns) {
        NumberInputDialog(
            title = stringResource(R.string.settings_goal_max_turns),
            initialValue = goalMaxTurns,
            hint = stringResource(R.string.settings_goal_max_turns_input_hint),
            minValue = 1,
            onConfirm = {
                onSetGoalMaxTurns(it)
                editingGoalMaxTurns = false
            },
            onDismiss = { editingGoalMaxTurns = false }
        )
    }

    if (editingGoalMaxTokens) {
        NumberInputDialog(
            title = stringResource(R.string.settings_goal_max_tokens),
            initialValue = goalMaxTokens,
            hint = stringResource(R.string.settings_goal_max_tokens_input_hint),
            minValue = 1000,
            onConfirm = {
                onSetGoalMaxTokens(it)
                editingGoalMaxTokens = false
            },
            onDismiss = { editingGoalMaxTokens = false }
        )
    }
}

/** 超时值的行尾展示：0（或负数）视为不限制。 */
@Composable
private fun timeoutLabel(sec: Int): String =
    if (sec <= 0) stringResource(R.string.settings_timeout_unlimited)
    else stringResource(R.string.settings_timeout_seconds, sec)

/** 重试延迟的行尾展示：0（或负数）视为不等待。 */
@Composable
private fun delayLabel(sec: Int): String =
    if (sec <= 0) stringResource(R.string.settings_retry_delay_none)
    else stringResource(R.string.settings_timeout_seconds, sec)

/**
 * 数值输入弹窗：只接受非负整数，留空或填 0 按 0 处理（由调用方决定 0 的语义）。
 */
@Composable
private fun NumberInputDialog(
    title: String,
    initialValue: Int,
    hint: String,
    minValue: Int = 0,
    maxValue: Int = Int.MAX_VALUE,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(if (initialValue > 0) initialValue.toString() else "") }
    val parsed = text.trim().toIntOrNull()
    // 留空按 [minValue] 的语义处理：允许 0 的场景（超时/重试）视为不限制，否则视为未填。
    val isValid = if (text.isBlank()) minValue <= 0 else parsed != null && parsed in minValue..maxValue

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = { Text(title) },
        text = {
            AppTextField(
                value = text,
                onValueChange = { input -> text = input.filter { it.isDigit() } },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                isError = !isValid,
                supportingText = { Text(hint) }
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(parsed ?: 0) },
                enabled = isValid
            ) {
                Text(stringResource(R.string.common_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel))
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChoiceSheet(
    title: String,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    labelRes: (T) -> Int,
    descRes: (T) -> Int
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )

            options.forEach { option ->
                val isSelected = option == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(labelRes(option)),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(descRes(option)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isSelected) {
                        AppIcon(
                            imageVector = FeatherIcons.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun StartupSessionMode.labelRes(): Int = when (this) {
    StartupSessionMode.NEW_SESSION -> R.string.settings_startup_session_new
    StartupSessionMode.RECENT_SESSION -> R.string.settings_startup_session_recent
}

private fun StartupSessionMode.descRes(): Int = when (this) {
    StartupSessionMode.NEW_SESSION -> R.string.settings_startup_session_new_desc
    StartupSessionMode.RECENT_SESSION -> R.string.settings_startup_session_recent_desc
}

private fun DefaultSessionMode.labelRes(): Int = when (this) {
    DefaultSessionMode.REMEMBER_LAST -> R.string.settings_default_session_mode_remember
    DefaultSessionMode.BUILD -> R.string.settings_default_session_mode_build
    DefaultSessionMode.PLAN -> R.string.settings_default_session_mode_plan
    DefaultSessionMode.AUTO -> R.string.settings_default_session_mode_auto
}

private fun DefaultSessionMode.descRes(): Int = when (this) {
    DefaultSessionMode.REMEMBER_LAST -> R.string.settings_default_session_mode_remember_desc
    DefaultSessionMode.BUILD -> R.string.settings_default_session_mode_build_desc
    DefaultSessionMode.PLAN -> R.string.settings_default_session_mode_plan_desc
    DefaultSessionMode.AUTO -> R.string.settings_default_session_mode_auto_desc
}