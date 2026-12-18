package com.aicode.feature.plugin.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.R
import com.aicode.core.theme.Radius
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import java.net.URI
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UnofficialPluginInstallSheet(
    item: PluginStoreItem,
    viewModel: PluginStoreViewModel,
    refreshVersion: Long,
    onInstall: () -> Unit,
    onDismiss: () -> Unit
) {
    var step by rememberSaveable(item.source.id, item.plugin.id) { mutableStateOf(0) }
    var repositoryInput by rememberSaveable(item.source.id, item.plugin.id) { mutableStateOf("") }
    val repositoryValue = repositoryConfirmationValue(item.plugin.repository)
    val repositoryMatches = normalizeRepositoryInput(repositoryInput) ==
        normalizeRepositoryInput(item.plugin.repository)
    val languageTag = currentLanguageTag()
    val context = LocalContext.current
    val lastStep = 2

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
                Text(
                    text = stringResource(R.string.plugins_unofficial_install_title, item.plugin.name.resolve(languageTag)),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.plugins_unofficial_install_step, step + 1),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                when (step) {
                    0 -> {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(64.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    shape = RoundedCornerShape(Radius.mdLarge)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            StorePluginLogo(
                                url = item.plugin.logo,
                                viewModel = viewModel,
                                iconSize = 30.dp,
                                shape = RoundedCornerShape(Radius.mdLarge),
                                refreshVersion = refreshVersion
                            )
                        }
                        Text(
                            text = item.plugin.name.resolve(languageTag),
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${pluginVersionText(item.plugin.version)} · ${item.plugin.author}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = item.plugin.description.resolve(languageTag),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        HorizontalDivider()
                        Text(
                            text = stringResource(R.string.plugins_store_detail_source),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = repositoryValue,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    1 -> {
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
                                Icon(FeatherIcons.AlertCircle, contentDescription = null)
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
                                    text = stringResource(R.string.plugins_store_detail_source) + "  " + item.plugin.repository,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = stringResource(R.string.plugins_store_detail_index_source) + "  " + item.source.name,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }

                    else -> {
                        Text(
                            text = stringResource(R.string.plugins_unofficial_repository_prompt),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        SelectionContainer {
                            Text(
                                text = repositoryValue,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        AppTextField(
                            value = repositoryInput,
                            onValueChange = { repositoryInput = it },
                            label = stringResource(R.string.plugins_install_repository_label),
                            placeholder = stringResource(R.string.plugins_repository_short_hint),
                            colors = dialogTextFieldColors(),
                            isError = repositoryInput.isNotBlank() && !repositoryMatches,
                            supportingText = {
                                if (repositoryInput.isNotBlank() && !repositoryMatches) {
                                    Text(stringResource(R.string.plugins_install_repository_mismatch))
                                }
                            }
                        )
                    }
                }
            }
            HorizontalDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md)
            ) {
                Button(
                    onClick = { if (step == lastStep) onInstall() else step++ },
                    enabled = step != lastStep || repositoryMatches,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        stringResource(
                            when {
                                step == lastStep -> R.string.plugins_install
                                step == 1 -> R.string.plugins_unofficial_acknowledge
                                else -> R.string.plugins_unofficial_continue
                            }
                        )
                    )
                }
            }
        }
    }
}

private fun repositoryConfirmationValue(repository: String): String {
    val uri = runCatching { URI(repository) }.getOrNull() ?: return repository
    if (!uri.host.equals("github.com", ignoreCase = true)) return repository
    return uri.path.trim('/').removeSuffix(".git")
}
