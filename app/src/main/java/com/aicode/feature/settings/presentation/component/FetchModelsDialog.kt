package com.aicode.feature.settings.presentation.component

import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.onboardingTarget
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import com.aicode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.background
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.modelMetadataKey
import com.aicode.feature.settings.presentation.FetchState
import androidx.compose.ui.semantics.contentDescription
import compose.icons.FeatherIcons
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Plus
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.ui.ModelSearchField
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.SettingsGroup
import com.aicode.core.ui.SettingsGroupHeader
import com.aicode.core.ui.settingsPageBackground
import com.aicode.core.ui.AppIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FetchModelsDialog(
    fetchState: FetchState,
    providerId: String,
    modelMetadata: Map<String, ModelMetadata>,
    existingModels: List<String>,
    onFetchModels: () -> Unit,
    onAddModel: (String) -> Unit,
    onAddModels: (List<String>) -> Unit = { list -> list.forEach(onAddModel) },
    onDismiss: () -> Unit,
    isOnboarding: Boolean = false,
    onOnboardingModelAdded: (() -> Unit)? = null,
    onOnboardingDismissFetchDialog: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState()
    var searchQuery by remember { mutableStateOf("") }
    var showDebugSheet by remember { mutableStateOf(false) }
    var showAddAllConfirm by remember { mutableStateOf(false) }

    val availableNewModels = remember(fetchState, existingModels, isOnboarding) {
        when (fetchState) {
            is FetchState.Success -> fetchState.models.filter { it !in existingModels }
            is FetchState.Error -> if (isOnboarding) listOf("deepseek-v4-flash").filter { it !in existingModels } else emptyList()
            else -> emptyList()
        }
    }

    val debugInfo = when (fetchState) {
        is FetchState.Success -> fetchState.debugInfo
        is FetchState.Error -> fetchState.debugInfo
        else -> null
    }

    LaunchedEffect(Unit) {
        // Wait for bottom sheet animation to smooth out before firing network request
        delay(300)
        onFetchModels()
    }

    AdaptiveModalBottomSheet(
        onDismissRequest = {
            onDismiss()
            if (isOnboarding) {
                onOnboardingDismissFetchDialog?.invoke()
            }
        },
        sheetState = sheetState,
        containerColor = settingsPageBackground()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.provider_fetch_models),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (availableNewModels.isNotEmpty()) {
                    TextButton(
                        onClick = { showAddAllConfirm = true },
                        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 0.dp)
                    ) {
                        AppIcon(
                            imageVector = FeatherIcons.Plus,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(
                            text = stringResource(R.string.provider_add_all_models),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }

            ModelSearchField(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                placeholder = stringResource(R.string.provider_filter_models_hint),
                modifier = Modifier.padding(horizontal = Spacing.lg)
            )

            when (fetchState) {
                is FetchState.Loading -> {
                    FetchModelsSkeleton()
                }
                is FetchState.Error -> {
                    if (isOnboarding) {
                        // 引导模式下未配置有效 Key 时，呈现 DeepSeek 推荐模型演示供新手继续体验
                        val fallbackModels = listOf("deepseek-v4-flash").filter { it !in existingModels }
                        val grouped = fallbackModels.groupBy { m -> modelBrandKey(m) }
                            .toSortedMap(compareBy<String> { it == "other" }.thenBy { brandDisplayName(context, it) })
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 180.dp, max = 420.dp),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            grouped.forEach { (brandKey, models) ->
                                item(key = "header_$brandKey") {
                                    SettingsGroupHeader("${brandDisplayName(context, brandKey)} (${models.size})")
                                }
                                item(key = "card_$brandKey") {
                                    SettingsGroup {
                                        models.forEachIndexed { index, m ->
                                            if (index > 0) {
                                                SettingsDivider()
                                            }
                                            val isFirstTarget = brandKey == grouped.firstKey() && index == 0
                                            FetchModelRow(
                                                model = m,
                                                metadata = modelMetadata[m],
                                                onAdd = {
                                                    onAddModel(m)
                                                    onDismiss()
                                                    if (isOnboarding) {
                                                        onOnboardingModelAdded?.invoke()
                                                    }
                                                },
                                                modifier = if (isFirstTarget) Modifier.onboardingTarget(OnboardingStep.SIMULATE_FETCH_DIALOG) else Modifier
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        SettingsGroup {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 320.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                val displayMsg = if (debugInfo != null && debugInfo.responseCode > 0) {
                                    stringResource(R.string.provider_fetch_http_error, debugInfo.responseCode, debugInfo.latencyMs)
                                } else {
                                    val codeMatch = Regex("""(?i)(HTTP\s*\d{3}|code[:\s]+[a-zA-Z0-9_]+)""").find(fetchState.message)
                                    if (codeMatch != null) codeMatch.value
                                    else fetchState.message.lines().firstOrNull()?.let { if (it.length > 28) it.take(28) + "..." else it } ?: stringResource(R.string.common_error)
                                }

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .then(
                                            if (debugInfo != null) Modifier.clickable { showDebugSheet = true } else Modifier
                                        )
                                        .padding(horizontal = Spacing.md, vertical = Spacing.sm)
                                ) {
                                    AppIcon(
                                        imageVector = FeatherIcons.AlertCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(Spacing.xs))
                                    Text(
                                        text = displayMsg,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    if (debugInfo != null) {
                                        Spacer(Modifier.width(4.dp))
                                        AppIcon(
                                            imageVector = FeatherIcons.ChevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is FetchState.Success -> {
                    val rawModels = fetchState.models.filter { it !in existingModels && it.contains(searchQuery, ignoreCase = true) }
                    val newModels = if (rawModels.isEmpty() && isOnboarding) {
                        listOf("deepseek-v4-flash").filter { it !in existingModels }
                    } else rawModels
                    if (newModels.isEmpty()) {
                        SettingsGroup {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 360.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(stringResource(R.string.provider_no_matching_models), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else {
                        // 按品牌分组，每个分类一个独立卡片。"other" 分组永远在最后，其他按显示名称排序。
                        val grouped = newModels.groupBy { m -> modelBrandKey(m) }
                            .toSortedMap(compareBy<String> { it == "other" }.thenBy { brandDisplayName(context, it) })

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 360.dp, max = 420.dp),
                            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            grouped.forEach { (brandKey, models) ->
                                item(key = "header_$brandKey") {
                                    SettingsGroupHeader("${brandDisplayName(context, brandKey)} (${models.size})")
                                }
                                item(key = "card_$brandKey") {
                                    SettingsGroup {
                                        models.forEachIndexed { index, m ->
                                            if (index > 0) {
                                                SettingsDivider()
                                            }
                                            val isFirstTarget = isOnboarding && brandKey == grouped.firstKey() && index == 0
                                            FetchModelRow(
                                                model = m,
                                                metadata = modelMetadata[modelMetadataKey(providerId, m)],
                                                onAdd = {
                                                    onAddModel(m)
                                                    if (isOnboarding) {
                                                        onDismiss()
                                                        onOnboardingModelAdded?.invoke()
                                                    }
                                                },
                                                modifier = if (isFirstTarget) Modifier.onboardingTarget(OnboardingStep.SIMULATE_FETCH_DIALOG) else Modifier
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                is FetchState.Idle -> {
                    SettingsGroup {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 360.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(stringResource(R.string.provider_please_wait), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }

    if (showDebugSheet && debugInfo != null) {
        ModelTestDetailBottomSheet(
            model = stringResource(R.string.provider_fetch_models),
            result = debugInfo,
            onDismiss = { showDebugSheet = false }
        )
    }

    if (showAddAllConfirm) {
        AlertDialog(
            onDismissRequest = { showAddAllConfirm = false },
            title = { Text(stringResource(R.string.provider_add_all_models_title)) },
            text = {
                Text(stringResource(R.string.provider_add_all_models_confirm, availableNewModels.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAddAllConfirm = false
                        onAddModels(availableNewModels)
                        onDismiss()
                        if (isOnboarding) {
                            onOnboardingModelAdded?.invoke()
                        }
                    }
                ) {
                    Text(stringResource(R.string.provider_add_all_models))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddAllConfirm = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

/** 拉取模型加载骨架屏：模拟品牌标题 + 模型行占位块，避免加载时空白/转圈。 */
@Composable
private fun FetchModelsSkeleton() {
    val block = if (MaterialTheme.colorScheme.background.luminance() > 0.5f) {
        MaterialTheme.semanticColors.subtleBorder
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 360.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        repeat(3) {
            SkeletonBlock(
                width = 80.dp,
                height = 14.dp,
                color = block,
                modifier = Modifier.padding(horizontal = Spacing.md)
            )
            SettingsGroup {
                repeat(3) { idx ->
                    if (idx > 0) {
                        SettingsDivider()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.lg, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SkeletonBlock(width = 24.dp, height = 24.dp, color = block, shape = RoundedCornerShape(8.dp))
                        Spacer(Modifier.width(Spacing.md))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SkeletonBlock(width = 120.dp, height = 14.dp, color = block)
                            SkeletonBlock(width = 80.dp, height = 10.dp, color = block)
                        }
                        SkeletonBlock(width = 48.dp, height = 24.dp, color = block, shape = RoundedCornerShape(50))
                    }
                }
            }
        }
    }
}

@Composable
private fun SkeletonBlock(
    width: Dp,
    height: Dp,
    color: Color,
    shape: Shape = RoundedCornerShape(4.dp),
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(color)
    )
}
