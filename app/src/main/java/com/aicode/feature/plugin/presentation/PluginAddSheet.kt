package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsRow
import com.aicode.core.ui.dialogTextFieldColors
import com.aicode.feature.plugin.data.index.PluginOfficialRepositories
import com.aicode.feature.plugin.data.index.PluginReleaseAsset
import com.aicode.feature.plugin.data.index.parseGitHubRepository
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.Github
import compose.icons.feathericons.Package
import com.aicode.core.ui.AppIcon

/**
 * 「添加插件」底部弹层：导入本地插件包，或输入 GitHub 仓库地址安装其 Release 里的插件包。
 * 选项页版式同「添加 MCP 服务器」；仓库输入页版式同商店非官方安装弹层的仓库确认步骤。
 * 仓库安装解析后先让使用者选择插件包，并在下载前确认非官方来源风险。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginAddSheet(
    viewModel: PluginsViewModel,
    onImportFile: () -> Unit,
    onDismiss: () -> Unit
) {
    var repositoryMode by rememberSaveable { mutableStateOf(false) }
    // 安装流程进入读取状态后关闭添加弹层，让位给下载进度与安装预览。
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    val repositoryResolve by viewModel.repositoryResolve.collectAsStateWithLifecycle()
    var repositoryInput by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(importState) {
        if (importState is PluginImportState.Reading) onDismiss()
    }

    val selection = repositoryResolve as? PluginRepositoryResolveState.Choose
    if (selection != null) {
        RepositoryPluginSelectionSheet(
            repository = selection.repository,
            assets = selection.assets,
            onInstall = { asset ->
                onDismiss()
                viewModel.installFromRepository(selection.repository, asset)
            },
            onDismiss = viewModel::resetRepositoryResolve
        )
    } else {
        AdaptiveModalBottomSheet(
            onDismissRequest = {
                viewModel.resetRepositoryResolve()
                onDismiss()
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            if (repositoryMode) {
                RepositoryInstallForm(
                    viewModel = viewModel,
                    input = repositoryInput,
                    onInputChange = { repositoryInput = it }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .padding(horizontal = Spacing.lg)
                        .padding(bottom = Spacing.xl),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    Text(
                        text = stringResource(R.string.plugins_import),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    SettingsGroup {
                        SettingsRow(
                            icon = FeatherIcons.Package,
                            title = stringResource(R.string.plugins_add_from_file),
                            subtitle = stringResource(R.string.plugins_add_from_file_desc),
                            onClick = onImportFile
                        )
                        SettingsDivider()
                        SettingsRow(
                            icon = FeatherIcons.Github,
                            title = stringResource(R.string.plugins_add_from_repository),
                            subtitle = stringResource(R.string.plugins_add_from_repository_desc),
                            onClick = { repositoryMode = true }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepositoryInstallForm(
    viewModel: PluginsViewModel,
    input: String,
    onInputChange: (String) -> Unit
) {
    val resolveState by viewModel.repositoryResolve.collectAsStateWithLifecycle()
    val resolving = resolveState is PluginRepositoryResolveState.Resolving
    val repository = normalizeRepositoryInput(input)
    val validRepository = parseGitHubRepository(repository) != null
    val error = (resolveState as? PluginRepositoryResolveState.Failed)?.error
    val unofficial = validRepository && !PluginOfficialRepositories.isOfficial(repository)
    val canSubmit = !resolving && validRepository

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.82f).dp)
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = stringResource(R.string.plugins_add_from_repository),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.plugins_add_repository_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppTextField(
                value = input,
                onValueChange = onInputChange,
                label = stringResource(R.string.plugins_install_repository_label),
                placeholder = stringResource(R.string.plugins_repository_short_hint),
                supportingText = if (input.isNotBlank() && !validRepository) {
                    { Text(stringResource(R.string.plugins_error_repository_invalid)) }
                } else {
                    null
                },
                isError = input.isNotBlank() && !validRepository,
                enabled = !resolving,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (canSubmit) viewModel.resolveRepository(input) }),
                colors = dialogTextFieldColors()
            )
            if (unofficial) {
                RepositoryRiskNotice()
            }
            error?.let {
                Text(
                    text = pluginErrorMessage(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        HorizontalDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md)
        ) {
            Button(
                onClick = { viewModel.resolveRepository(input) },
                enabled = canSubmit,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (resolving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(stringResource(R.string.plugins_add_repository_resolve))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepositoryPluginSelectionSheet(
    repository: String,
    assets: List<PluginReleaseAsset>,
    onInstall: (PluginReleaseAsset) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedPluginId by rememberSaveable(repository) {
        mutableStateOf(assets.firstOrNull()?.pluginId)
    }
    var confirmingRisk by rememberSaveable(repository) { mutableStateOf(false) }
    val selectedAsset = assets.firstOrNull { it.pluginId == selectedPluginId }
    val unofficial = !PluginOfficialRepositories.isOfficial(repository)

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.82f).dp)
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                if (confirmingRisk && unofficial) {
                    Text(
                        text = stringResource(R.string.plugins_unofficial_install_title, selectedAsset?.pluginId.orEmpty()),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    RepositoryInstallRiskDetails(repository)
                } else {
                    Text(
                        text = stringResource(R.string.plugins_add_repository_choose_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = repositoryDisplayName(repository),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SettingsGroup {
                        assets.forEachIndexed { index, asset ->
                            if (index > 0) SettingsDivider()
                            SettingsRow(
                                icon = FeatherIcons.Package,
                                title = asset.pluginId,
                                subtitle = "v${asset.version}",
                                trailing = {
                                    RadioButton(
                                        selected = asset.pluginId == selectedPluginId,
                                        onClick = { selectedPluginId = asset.pluginId }
                                    )
                                },
                                onClick = { selectedPluginId = asset.pluginId }
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                horizontalArrangement = Arrangement.spacedBy(Spacing.md)
            ) {
                TextButton(
                    onClick = {
                        if (confirmingRisk) confirmingRisk = false else onDismiss()
                    }
                ) {
                    Text(stringResource(R.string.common_cancel))
                }
                Button(
                    onClick = {
                        when {
                            selectedAsset == null -> Unit
                            unofficial && !confirmingRisk -> confirmingRisk = true
                            else -> onInstall(selectedAsset)
                        }
                    },
                    enabled = selectedAsset != null,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        stringResource(
                            when {
                                confirmingRisk && unofficial -> R.string.plugins_unofficial_acknowledge
                                unofficial -> R.string.plugins_unofficial_continue
                                else -> R.string.plugins_install
                            }
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun RepositoryInstallRiskDetails(repository: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.semanticColors.warningContainer,
        contentColor = MaterialTheme.semanticColors.onWarningContainer,
        shape = RoundedCornerShape(Radius.mdLarge)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            AppIcon(FeatherIcons.AlertCircle, contentDescription = null)
            Text(
                text = stringResource(R.string.plugins_unofficial_risk_notice),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_execution),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_source),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(
        text = stringResource(R.string.plugins_unofficial_risk_files),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = RoundedCornerShape(Radius.mdLarge)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs)
        ) {
            Text(
                text = stringResource(R.string.plugins_unofficial_risk_footer),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = stringResource(R.string.plugins_store_detail_source) + "  " + repositoryDisplayName(repository),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun RepositoryRiskNotice() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.semanticColors.warningContainer,
        contentColor = MaterialTheme.semanticColors.onWarningContainer,
        shape = RoundedCornerShape(Radius.mdLarge)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            AppIcon(FeatherIcons.AlertCircle, contentDescription = null)
            Text(
                text = stringResource(R.string.plugins_add_repository_risk),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
