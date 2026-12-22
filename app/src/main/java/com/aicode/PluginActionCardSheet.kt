package com.aicode

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.feature.agent.domain.provider.model.AdaptiveCardAction
import com.aicode.feature.agent.presentation.component.AdaptiveCardView
import com.aicode.feature.agent.presentation.component.rememberCardSideEffectHandler
import com.aicode.feature.settings.domain.parser.AdaptiveCardParser
import kotlinx.serialization.json.JsonObject

/** 动作入口返回卡片后的弹层状态：发起入口、上下文、当前卡片与提交中标记。 */
internal data class PluginActionCardState(
    val entry: PluginUiEntry,
    val entryContext: PluginEntryContext,
    val card: JsonObject,
    val busy: Boolean = false
)

/**
 * 动作入口（如输入框工具栏）返回 Adaptive Card 时的底部弹层：内容全部由卡片决定，
 * 卡片内 `submit` 按钮把表单值交回同一入口；提交期间保留旧卡片并禁止关闭，避免闪空。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginActionCardSheetHost(
    state: PluginActionCardState?,
    onSubmit: (actionId: String, formValues: Map<String, Any>) -> Unit,
    onDismiss: () -> Unit
) {
    if (state == null) return
    val card = remember(state.card) { AdaptiveCardParser.parseAdaptiveCard(state.card) }
    val formState = remember(state.entry.key) { mutableStateMapOf<String, Any>() }
    val sideEffects = rememberCardSideEffectHandler()

    AdaptiveModalBottomSheet(
        onDismissRequest = { if (!state.busy) onDismiss() },
        sheetGesturesEnabled = !state.busy
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.md)
        ) {
            AdaptiveCardView(
                card = card,
                isExpanded = true,
                formState = formState,
                onAction = { action ->
                    if (action is AdaptiveCardAction.Submit) {
                        if (!state.busy) onSubmit(action.actionId, formState.toMap())
                    } else {
                        sideEffects(action)
                    }
                },
                onSubmit = { actionId, _, values -> if (!state.busy) onSubmit(actionId, values) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            )
            if (state.busy) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = Spacing.xs)
                        .size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
