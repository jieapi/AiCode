package com.aicode.feature.editor.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.Spacing
import com.aicode.feature.editor.domain.lsp.LspDocumentState
import com.aicode.feature.editor.domain.model.EditorShortcutAction
import com.aicode.feature.editor.domain.model.EditorShortcutBarConfig
import com.aicode.feature.editor.presentation.component.EditorShortcutBar

/** 底栏需要的展示状态；由屏幕从 ViewModel 与布局环境汇总。 */
internal data class EditorBottomPanelState(
    val visible: Boolean,
    val imeBottomInset: Dp,
    val lspState: LspDocumentState?,
    val shortcutBarConfig: EditorShortcutBarConfig,
    val activeShortcutGroupId: String?,
    val cursorLine: Int,
    val cursorColumn: Int
)

/** 底栏触发的事件；回调全部由屏幕提供。 */
internal class EditorBottomPanelActions(
    val onSelectGroup: (String) -> Unit,
    val onShortcutAction: (EditorShortcutAction) -> Unit,
    val onChooseServer: () -> Unit,
    val onRetry: () -> Unit,
    val onInstall: () -> Unit,
    val onPrepareContainer: () -> Unit,
    val onProblemsClick: () -> Unit
)

/** 编辑器底部区域：快捷功能栏与 LSP/光标状态条。 */
@Composable
internal fun EditorBottomPanel(
    state: EditorBottomPanelState,
    actions: EditorBottomPanelActions
) {
    if (!state.visible) return
    Column(
        modifier = Modifier
            .background(MaterialTheme.colorScheme.surface)
            .padding(bottom = state.imeBottomInset)
    ) {
        HorizontalDivider(thickness = 0.5.dp)
        EditorShortcutBar(
            config = state.shortcutBarConfig,
            activeGroupId = state.activeShortcutGroupId,
            onSelectGroup = actions.onSelectGroup,
            onAction = actions.onShortcutAction
        )
        HorizontalDivider(thickness = 0.5.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = Spacing.sm, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LspStatusBar(
                state = state.lspState,
                diagnosticsCount = state.lspState?.diagnostics?.size
                    ?.coerceAtMost(MAX_LSP_DIAGNOSTICS) ?: 0,
                onChooseServer = actions.onChooseServer,
                onRetry = actions.onRetry,
                onInstall = actions.onInstall,
                onPrepareContainer = actions.onPrepareContainer,
                onProblemsClick = actions.onProblemsClick,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${state.cursorLine}:${state.cursorColumn}",
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = Spacing.sm)
            )
            Text(
                text = FILE_ENCODING,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = Spacing.md)
            )
        }
    }
}

/** 状态条显示的文本编码；编辑与保存按 UTF-8 处理。 */
private const val FILE_ENCODING = "UTF-8"
