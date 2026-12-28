package com.aicode.feature.settings.presentation.component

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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import com.aicode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.Text
import com.aicode.core.ui.AppSwitch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.semanticColors
import com.aicode.core.ui.AppTextField
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import androidx.compose.ui.semantics.contentDescription
import compose.icons.FeatherIcons
import compose.icons.feathericons.Check
import compose.icons.feathericons.RotateCcw
import com.aicode.feature.agent.domain.model.ReasoningEffort
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.core.ui.SettingsDivider
import com.aicode.core.ui.rememberSheetFlingFix
import com.aicode.core.ui.AppIcon

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddModelSheet(
    existingModels: List<String>,
    title: String,
    confirmLabel: String,
    initial: ModelMetadata?,
    resolveDefault: suspend (String) -> ModelMetadata,
    onSave: (String, ModelMetadata) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val configuration = LocalConfiguration.current
    val screenHeight = configuration.screenHeightDp.dp
    val flingFix = rememberSheetFlingFix(sheetState)
    var modelName by remember { mutableStateOf(initial?.id ?: "") }
    var supportsVision by remember { mutableStateOf(initial?.supportsVision ?: false) }
    var supportsImageOutput by remember { mutableStateOf(initial?.supportsImageOutput ?: false) }
    var supportsTools by remember { mutableStateOf(initial?.supportsTools ?: false) }
    var supportsReasoning by remember { mutableStateOf(initial?.supportsReasoning ?: false) }
    // 思考档位：勾选的档位写进自定义元数据，留空则回退内置能力表/目录自动判断。
    var reasoningCanDisable by remember { mutableStateOf(initial?.reasoningCanDisable ?: false) }
    var reasoningLevels by remember { mutableStateOf(initial?.reasoningLevels?.toSet() ?: emptySet<String>()) }
    var contextTokens by remember { mutableStateOf(initial?.contextTokens?.takeIf { it > 0 }?.toString() ?: "") }
    var inputTokens by remember { mutableStateOf(initial?.inputTokens?.toString() ?: "") }
    var outputTokens by remember { mutableStateOf(initial?.outputTokens?.toString() ?: "") }
    var inputPrice by remember { mutableStateOf(initial?.inputCostUsdPerM?.toString() ?: "") }
    var outputPrice by remember { mutableStateOf(initial?.outputCostUsdPerM?.toString() ?: "") }
    var cacheReadPrice by remember { mutableStateOf(initial?.cacheReadCostUsdPerM?.toString() ?: "") }
    var cacheWritePrice by remember { mutableStateOf(initial?.cacheWriteCostUsdPerM?.toString() ?: "") }
    // 预算范围与默认档来自自动识别，不在表单中编辑，保存时原样带上。
    var baseMeta by remember { mutableStateOf(initial) }
    // 用户手动改过任一能力/窗口/价格字段后，改模型名不再自动覆盖；编辑已有模型时初始即视为已定制。
    var touched by remember { mutableStateOf(initial != null) }
    val trimmedModel = modelName.trim()

    fun applyMetadata(meta: ModelMetadata) {
        baseMeta = meta
        supportsVision = meta.supportsVision
        supportsImageOutput = meta.supportsImageOutput
        supportsTools = meta.supportsTools
        supportsReasoning = meta.supportsReasoning
        reasoningCanDisable = meta.reasoningCanDisable
        reasoningLevels = meta.reasoningLevels?.toSet() ?: emptySet()
        contextTokens = meta.contextTokens.takeIf { it > 0 }?.toString() ?: ""
        inputTokens = meta.inputTokens?.toString() ?: ""
        outputTokens = meta.outputTokens?.toString() ?: ""
        inputPrice = meta.inputCostUsdPerM?.toString() ?: ""
        outputPrice = meta.outputCostUsdPerM?.toString() ?: ""
        cacheReadPrice = meta.cacheReadCostUsdPerM?.toString() ?: ""
        cacheWritePrice = meta.cacheWriteCostUsdPerM?.toString() ?: ""
    }

    LaunchedEffect(trimmedModel) {
        if (touched || trimmedModel.isEmpty()) return@LaunchedEffect
        delay(300)
        applyMetadata(resolveDefault(trimmedModel))
    }

    val duplicate = existingModels.any { it == trimmedModel && it != initial?.id }
    val contextError = contextTokens.isNotBlank() && (contextTokens.trim().toIntOrNull() ?: 0) <= 0
    val inputError = inputTokens.isNotBlank() && (inputTokens.trim().toIntOrNull() ?: 0) <= 0
    val outputError = outputTokens.isNotBlank() && (outputTokens.trim().toIntOrNull() ?: 0) <= 0
    val canSave = trimmedModel.isNotEmpty() && !duplicate && !contextError && !inputError && !outputError

    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = { WindowInsets(0.dp) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = screenHeight * 0.88f)
                .imePadding()
        ) {
            // ── 顶部标题栏：居中标题（仿 MCP 编辑对话框）──
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.size(36.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    ),
                    modifier = Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(
                    onClick = {
                        scope.launch {
                            applyMetadata(resolveDefault(trimmedModel))
                            touched = false
                        }
                    },
                    enabled = trimmedModel.isNotEmpty(),
                    modifier = Modifier.size(36.dp)
                ) {
                    AppIcon(
                        FeatherIcons.RotateCcw,
                        contentDescription = stringResource(R.string.common_reset),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // ── 表单区：输入框直接铺背景，卡片承载能力开关 ──
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .navigationBarsPadding()
                    .nestedScroll(flingFix),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_name),
                    value = modelName,
                    onValueChange = { modelName = it }
                )
                if (duplicate) {
                    Text(
                        text = stringResource(R.string.provider_model_already_added),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_context_total),
                    value = contextTokens,
                    onValueChange = { contextTokens = it; touched = true },
                    keyboardType = KeyboardType.Number,
                    isError = contextError
                )
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_context_input),
                    value = inputTokens,
                    onValueChange = { inputTokens = it; touched = true },
                    keyboardType = KeyboardType.Number,
                    isError = inputError
                )
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_context_output),
                    value = outputTokens,
                    onValueChange = { outputTokens = it; touched = true },
                    keyboardType = KeyboardType.Number,
                    isError = outputError
                )

                SectionLabel(stringResource(R.string.provider_model_section_price))
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_price_input),
                    value = inputPrice,
                    onValueChange = { inputPrice = it; touched = true },
                    keyboardType = KeyboardType.Decimal
                )
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_price_output),
                    value = outputPrice,
                    onValueChange = { outputPrice = it; touched = true },
                    keyboardType = KeyboardType.Decimal
                )
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_price_cache_read),
                    value = cacheReadPrice,
                    onValueChange = { cacheReadPrice = it; touched = true },
                    keyboardType = KeyboardType.Decimal
                )
                ModelSheetTextField(
                    label = stringResource(R.string.provider_model_price_cache_write),
                    value = cacheWritePrice,
                    onValueChange = { cacheWritePrice = it; touched = true },
                    keyboardType = KeyboardType.Decimal
                )

                SectionLabel(stringResource(R.string.provider_model_capabilities))
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        // 中性浅灰，避免 surfaceVariant 在蓝调主题下偏蓝。
                        containerColor = MaterialTheme.semanticColors.mutedSurface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        CapabilitySwitchRow(
                            title = stringResource(R.string.provider_model_cap_vision),
                            checked = supportsVision,
                            onCheckedChange = { supportsVision = it; touched = true }
                        )
                        SettingsDivider()
                        CapabilitySwitchRow(
                            title = stringResource(R.string.provider_model_cap_image_output),
                            checked = supportsImageOutput,
                            onCheckedChange = { supportsImageOutput = it; touched = true }
                        )
                        SettingsDivider()
                        CapabilitySwitchRow(
                            title = stringResource(R.string.provider_model_capability_tools),
                            checked = supportsTools,
                            onCheckedChange = { supportsTools = it; touched = true }
                        )
                        SettingsDivider()
                        CapabilitySwitchRow(
                            title = stringResource(R.string.provider_model_capability_reasoning),
                            checked = supportsReasoning,
                            onCheckedChange = { supportsReasoning = it; touched = true }
                        )
                    }
                }

                SectionLabel(stringResource(R.string.provider_model_section_reasoning))
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.semanticColors.mutedSurface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        CapabilitySwitchRow(
                            title = stringResource(R.string.provider_model_reasoning_can_disable),
                            checked = reasoningCanDisable,
                            onCheckedChange = {
                                touched = true
                                reasoningCanDisable = it
                                if (it) supportsReasoning = true
                            }
                        )
                        EDITABLE_REASONING_LEVELS.forEach { level ->
                            SettingsDivider()
                            ReasoningLevelRow(
                                title = level.reasoningLabel(),
                                checked = level.apiValue in reasoningLevels,
                                onToggle = {
                                    touched = true
                                    reasoningLevels = if (level.apiValue in reasoningLevels) {
                                        reasoningLevels - level.apiValue
                                    } else {
                                        supportsReasoning = true
                                        reasoningLevels + level.apiValue
                                    }
                                }
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }

            // ── 底部保存按钮（仿 MCP 编辑对话框）──
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = Spacing.xl)
                    .navigationBarsPadding()
            ) {
                Button(
                    enabled = canSave,
                    onClick = {
                        val input = inputTokens.trim().toIntOrNull()
                        val output = outputTokens.trim().toIntOrNull()
                        val meta = ModelMetadata(
                            id = trimmedModel,
                            displayName = trimmedModel,
                            contextTokens = contextTokens.trim().toIntOrNull() ?: 0,
                            inputTokens = input,
                            outputTokens = output,
                            inputCostUsdPerM = inputPrice.trim().toDoubleOrNull(),
                            outputCostUsdPerM = outputPrice.trim().toDoubleOrNull(),
                            cacheReadCostUsdPerM = cacheReadPrice.trim().toDoubleOrNull(),
                            cacheWriteCostUsdPerM = cacheWritePrice.trim().toDoubleOrNull(),
                            supportsVision = supportsVision,
                            supportsImageOutput = supportsImageOutput,
                            supportsTools = supportsTools,
                            supportsReasoning = supportsReasoning,
                            reasoningLevels = EDITABLE_REASONING_LEVELS
                                .map { it.apiValue }
                                .filter { it in reasoningLevels }
                                .takeIf { it.isNotEmpty() },
                            reasoningCanDisable = reasoningCanDisable,
                            // 预算范围与默认档沿用自动识别值，避免手填档位时丢掉预算型信息。
                            reasoningBudgetMin = baseMeta?.reasoningBudgetMin,
                            reasoningBudgetMax = baseMeta?.reasoningBudgetMax,
                            reasoningDefaultLevel = baseMeta?.reasoningDefaultLevel
                        )
                        onSave(trimmedModel, meta)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    AppIcon(FeatherIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(confirmLabel, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
            }
        }
    }
}

/** 可手动标注的思考档位（不含「不思考」：能否关闭由单独开关表达）。 */
private val EDITABLE_REASONING_LEVELS = listOf(
    ReasoningEffort.MINIMAL,
    ReasoningEffort.LOW,
    ReasoningEffort.MEDIUM,
    ReasoningEffort.HIGH,
    ReasoningEffort.XHIGH,
    ReasoningEffort.MAX
)

/** 档位显示名：中文 + 对应接口值（如「最高（max）」）。 */
@Composable
private fun ReasoningEffort.reasoningLabel(): String =
    stringResource(R.string.common_label_with_api, stringResource(reasoningLabelRes()), apiValue)

private fun ReasoningEffort.reasoningLabelRes(): Int = when (this) {
    ReasoningEffort.NONE -> R.string.chat_reasoning_effort_none
    ReasoningEffort.MINIMAL -> R.string.chat_reasoning_effort_minimal
    ReasoningEffort.LOW -> R.string.chat_reasoning_effort_low
    ReasoningEffort.MEDIUM -> R.string.chat_reasoning_effort_medium
    ReasoningEffort.HIGH -> R.string.chat_reasoning_effort_high
    ReasoningEffort.XHIGH -> R.string.chat_reasoning_effort_xhigh
    ReasoningEffort.MAX -> R.string.chat_reasoning_effort_max
}

/** 思考档位多选行：勾选表示该模型真实支持这一档。 */
@Composable
private fun ReasoningLevelRow(title: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = Spacing.lg, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (checked) {
            AppIcon(
                FeatherIcons.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** 分段组小标题：灰色小字、紧凑间距，直接铺在弹窗背景上（无卡片）。 */
@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
        fontWeight = FontWeight.Normal,
        color = MaterialTheme.semanticColors.subtleText,
        modifier = Modifier.padding(start = Spacing.md, top = Spacing.sm, bottom = Spacing.xs)
    )
}

/** 添加/编辑模型弹窗内的全宽输入框：样式与 MCP 编辑对话框一致。 */
@Composable
private fun ModelSheetTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false
) {
    AppTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        isError = isError,
        supportingText = if (isError) {
            { Text(stringResource(R.string.provider_model_window_invalid)) }
        } else {
            null
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier.fillMaxWidth()
    )
}

/** 能力开关行：标题 + 右侧 Switch，卡片内一行。 */
@Composable
private fun CapabilitySwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        AppSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
