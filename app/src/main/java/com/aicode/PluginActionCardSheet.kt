package com.aicode

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.theme.Spacing
import com.aicode.core.ui.AdaptiveModalBottomSheet
import com.aicode.feature.agent.presentation.component.AdaptiveCardView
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
 * 动作入口（如输入框工具栏）返回 Adaptive Card 时的底部弹层：标题取入口名，卡片内 `submit` 按钮把表单值
 * 交回同一入口；提交期间保留旧卡片并禁止关闭，避免闪空。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PluginActionCardSheetHost(
    state: PluginActionCardState?,
    languageTag: String,
    onSubmit: (actionId: String, formValues: Map<String, Any>) -> Unit,
    onDismiss: () -> Unit
) {
    if (state == null) return
    val card = remember(state.card) { AdaptiveCardParser.parseAdaptiveCard(state.card) }
    val formState = remember(state.entry.key) { mutableStateMapOf<String, Any>() }

    AdaptiveModalBottomSheet(
        onDismissRequest = { if (!state.busy) onDismiss() },
        sheetGesturesEnabled = !state.busy
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.entry.title.resolve(languageTag),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (state.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(Spacing.sm))
            AdaptiveCardView(
                card = card,
                isExpanded = true,
                formState = formState,
                onSubmit = { actionId, _, values -> if (!state.busy) onSubmit(actionId, values) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}
