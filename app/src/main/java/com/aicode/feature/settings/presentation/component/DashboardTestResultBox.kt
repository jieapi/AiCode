package com.aicode.feature.settings.presentation.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.Terminal
import com.aicode.feature.agent.presentation.component.AdaptiveCardView
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardResult
import com.aicode.feature.agent.domain.provider.model.ProviderDashboardState
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.ui.settingsLightMode
import com.aicode.core.ui.AppIcon

@Composable
internal fun DashboardTestResultBox(
    state: ProviderDashboardState,
    providerName: String = ""
) {
    var lastSuccessResult by remember { mutableStateOf<ProviderDashboardResult?>(null) }
    var lastError by remember { mutableStateOf<String?>(null) }
    var lastRawOutput by remember { mutableStateOf("") }
    var isExpanded by remember { mutableStateOf(false) }
    var showRawOutputSheet by remember { mutableStateOf(false) }
    val light = settingsLightMode()

    LaunchedEffect(state) {
        when (state) {
            is ProviderDashboardState.Success -> {
                lastSuccessResult = state.result
                lastRawOutput = state.result.rawOutput
                lastError = null
            }
            is ProviderDashboardState.Error -> {
                lastError = state.message
                lastRawOutput = state.rawOutput
                lastSuccessResult = null
            }
            is ProviderDashboardState.Loading -> {
                // 保持已有的 lastSuccessResult，不清除，防止高度塌陷
            }
            ProviderDashboardState.Idle -> {
                lastSuccessResult = null
                lastError = null
                lastRawOutput = ""
            }
            ProviderDashboardState.Hidden -> Unit
        }
    }

    val isRunning = state is ProviderDashboardState.Loading

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        if (lastSuccessResult != null) {
            val card = lastSuccessResult!!.card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.semanticColors.mutedSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(if (isRunning) 0.6f else 1f)
            ) {
                if (!isExpanded) {
                    // 折叠状态（Compact）
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { isExpanded = true }
                            .padding(start = Spacing.md, top = 8.dp, bottom = 8.dp, end = Spacing.xs),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (providerName.isNotBlank()) {
                            Text(
                                text = providerName,
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(end = Spacing.md)
                            )
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            AdaptiveCardView(
                                card = card,
                                isExpanded = false
                            )
                        }
                        if (lastRawOutput.isNotBlank()) {
                            IconButton(
                                onClick = { showRawOutputSheet = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                AppIcon(
                                    imageVector = FeatherIcons.Terminal,
                                    contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        IconButton(
                            onClick = { isExpanded = true },
                            modifier = Modifier.size(32.dp)
                        ) {
                            AppIcon(
                                imageVector = FeatherIcons.ChevronDown,
                                contentDescription = stringResource(R.string.common_expand),
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    // 展开状态
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = providerName.ifBlank { stringResource(R.string.provider_dashboard_preview_title) },
                                style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (lastRawOutput.isNotBlank()) {
                                    IconButton(
                                        onClick = { showRawOutputSheet = true },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        AppIcon(
                                            imageVector = FeatherIcons.Terminal,
                                            contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { isExpanded = false },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    AppIcon(
                                        imageVector = FeatherIcons.ChevronUp,
                                        contentDescription = stringResource(R.string.common_collapse),
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                        AdaptiveCardView(
                            card = card,
                            isExpanded = true
                        )
                    }
                }
            }
        } else if (lastError != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            AppIcon(
                                imageVector = FeatherIcons.AlertCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.provider_dashboard_test_failed),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.error
                                )
                                lastError?.takeIf { it.isNotBlank() }?.let { message ->
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }
                        if (lastRawOutput.isNotBlank()) {
                            IconButton(
                                onClick = { showRawOutputSheet = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                AppIcon(
                                    imageVector = FeatherIcons.Terminal,
                                    contentDescription = stringResource(R.string.provider_dashboard_raw_output),
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        } else if (isRunning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(
                    text = stringResource(R.string.provider_dashboard_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (showRawOutputSheet && lastRawOutput.isNotBlank()) {
        RawOutputBottomSheet(
            rawOutput = lastRawOutput,
            onDismiss = { showRawOutputSheet = false }
        )
    }
}
