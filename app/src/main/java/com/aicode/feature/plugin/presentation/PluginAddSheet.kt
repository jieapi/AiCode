package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.aicode.feature.plugin.data.index.parseGitHubRepository
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Github
import compose.icons.feathericons.Package

/**
 * 「添加插件」底部弹层：导入本地插件包，或输入 GitHub 仓库地址安装其 Release 里的插件包。
 * 选项页版式同「添加 MCP 服务器」；仓库输入页版式同商店非官方安装弹层的仓库确认步骤。
 * 仓库安装找到唯一插件包时直接下载并进入安装预览；多个时列出让使用者选择。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginAddSheet(
    viewModel: PluginsViewModel,
    onImportFile: () -> Unit,
    onDismiss: () -> Unit
) {
    var repositoryMode by rememberSaveable { mutableStateOf(false) }
    // 协调器在找到唯一插件包后直接开始下载；弹层随之关闭，让位给读取进度与安装预览。
    val importState by viewModel.importState.collectAsStateWithLifecycle()
    LaunchedEffect(importState) {
        if (importState is PluginImportState.Reading) onDismiss()
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        if (repositoryMode) {
            RepositoryInstallForm(viewModel = viewModel, onDismiss = onDismiss)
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepositoryInstallForm(viewModel: PluginsViewModel, onDismiss: () -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    val resolveState by viewModel.repositoryResolve.collectAsStateWithLifecycle()
    val resolving = resolveState is PluginRepositoryResolveState.Resolving
    val choose = resolveState as? PluginRepositoryResolveState.Choose
    val choices = choose?.assets.orEmpty()
    val repository = choose?.repository ?: normalizeRepositoryInput(input)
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
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.plugins_add_repository_prompt),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            AppTextField(
                value = input,
                onValueChange = { input = it },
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
            if (choices.size > 1) {
                Text(
                    text = stringResource(R.string.plugins_add_repository_choose),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Card(
                    shape = RoundedCornerShape(Radius.mdLarge),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        choices.forEachIndexed { index, asset ->
                            if (index > 0) SettingsDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onDismiss()
                                        viewModel.installFromRepository(repository, asset)
                                    }
                                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    FeatherIcons.Package,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(Spacing.md))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = asset.pluginId,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "v${asset.version}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    FeatherIcons.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.semanticColors.subtleText,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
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
        if (choices.size <= 1) {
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
                        Text(stringResource(R.string.plugins_install))
                    }
                }
            }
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
            modifier = Modifier.padding(Spacing.sm),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalAlignment = Alignment.Top
        ) {
            Icon(FeatherIcons.AlertCircle, contentDescription = null)
            Text(
                text = stringResource(R.string.plugins_add_repository_risk),
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
