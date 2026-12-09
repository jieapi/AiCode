package com.aicode.feature.editor.presentation

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.aicode.R
import com.aicode.feature.editor.domain.model.EditorShortcutAction
import com.aicode.feature.editor.domain.model.EditorShortcutActionKind
import com.aicode.feature.editor.domain.model.EditorShortcutBarItem
import compose.icons.FeatherIcons
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.ArrowRight
import compose.icons.feathericons.CheckSquare
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.ChevronsDown
import compose.icons.feathericons.ChevronsUp
import compose.icons.feathericons.Clipboard
import compose.icons.feathericons.Copy
import compose.icons.feathericons.CornerDownRight
import compose.icons.feathericons.CornerUpLeft
import compose.icons.feathericons.FilePlus
import compose.icons.feathericons.Layers
import compose.icons.feathericons.MinusSquare
import compose.icons.feathericons.RotateCcw
import compose.icons.feathericons.RotateCw
import compose.icons.feathericons.Scissors
import compose.icons.feathericons.Trash2

@StringRes
fun EditorShortcutActionKind.labelRes(): Int = when (this) {
    EditorShortcutActionKind.INSERT_TEXT -> R.string.editor_shortcut_action_insert_text
    EditorShortcutActionKind.CURSOR_LEFT -> R.string.editor_cursor_left
    EditorShortcutActionKind.CURSOR_RIGHT -> R.string.editor_cursor_right
    EditorShortcutActionKind.CURSOR_UP -> R.string.editor_shortcut_action_cursor_up
    EditorShortcutActionKind.CURSOR_DOWN -> R.string.editor_shortcut_action_cursor_down
    EditorShortcutActionKind.LINE_START -> R.string.editor_shortcut_action_line_start
    EditorShortcutActionKind.LINE_END -> R.string.editor_shortcut_action_line_end
    EditorShortcutActionKind.DOC_START -> R.string.editor_shortcut_action_doc_start
    EditorShortcutActionKind.DOC_END -> R.string.editor_shortcut_action_doc_end
    EditorShortcutActionKind.SELECT_ALL -> R.string.editor_shortcut_action_select_all
    EditorShortcutActionKind.UNDO -> R.string.editor_undo
    EditorShortcutActionKind.REDO -> R.string.editor_redo
    EditorShortcutActionKind.INDENT -> R.string.editor_indent
    EditorShortcutActionKind.UNINDENT -> R.string.editor_shortcut_action_unindent
    EditorShortcutActionKind.COPY -> R.string.editor_shortcut_action_copy
    EditorShortcutActionKind.CUT -> R.string.editor_shortcut_action_cut
    EditorShortcutActionKind.PASTE -> R.string.editor_shortcut_action_paste
    EditorShortcutActionKind.COPY_LINE -> R.string.editor_shortcut_action_copy_line
    EditorShortcutActionKind.CUT_LINE -> R.string.editor_shortcut_action_cut_line
    EditorShortcutActionKind.DUPLICATE_LINE -> R.string.editor_shortcut_action_duplicate_line
    EditorShortcutActionKind.DELETE_LINE -> R.string.editor_shortcut_action_delete_line
    EditorShortcutActionKind.CLEAR_LINE -> R.string.editor_shortcut_action_clear_line
}

/** 命令型动作在快捷栏和设置列表里的图标；插入文本没有图标，直接显示文本。 */
fun EditorShortcutActionKind.icon(): ImageVector? = when (this) {
    EditorShortcutActionKind.INSERT_TEXT -> null
    EditorShortcutActionKind.CURSOR_LEFT -> FeatherIcons.ChevronLeft
    EditorShortcutActionKind.CURSOR_RIGHT -> FeatherIcons.ChevronRight
    EditorShortcutActionKind.CURSOR_UP -> FeatherIcons.ChevronUp
    EditorShortcutActionKind.CURSOR_DOWN -> FeatherIcons.ChevronDown
    EditorShortcutActionKind.LINE_START -> FeatherIcons.ArrowLeft
    EditorShortcutActionKind.LINE_END -> FeatherIcons.ArrowRight
    EditorShortcutActionKind.DOC_START -> FeatherIcons.ChevronsUp
    EditorShortcutActionKind.DOC_END -> FeatherIcons.ChevronsDown
    EditorShortcutActionKind.SELECT_ALL -> FeatherIcons.CheckSquare
    EditorShortcutActionKind.UNDO -> FeatherIcons.RotateCcw
    EditorShortcutActionKind.REDO -> FeatherIcons.RotateCw
    EditorShortcutActionKind.INDENT -> FeatherIcons.CornerDownRight
    EditorShortcutActionKind.UNINDENT -> FeatherIcons.CornerUpLeft
    EditorShortcutActionKind.COPY -> FeatherIcons.Copy
    EditorShortcutActionKind.CUT -> FeatherIcons.Scissors
    EditorShortcutActionKind.PASTE -> FeatherIcons.Clipboard
    EditorShortcutActionKind.COPY_LINE -> FeatherIcons.Layers
    EditorShortcutActionKind.CUT_LINE -> FeatherIcons.Scissors
    EditorShortcutActionKind.DUPLICATE_LINE -> FeatherIcons.FilePlus
    EditorShortcutActionKind.DELETE_LINE -> FeatherIcons.Trash2
    EditorShortcutActionKind.CLEAR_LINE -> FeatherIcons.MinusSquare
}

/** 设置列表里的主文案：用户标题优先，其次插入文本内容，最后是本地化动作名。 */
@Composable
fun EditorShortcutBarItem.displayTitle(): String {
    title?.takeIf { it.isNotBlank() }?.let { return it }
    if (action.kind == EditorShortcutActionKind.INSERT_TEXT) {
        val firstLine = action.text.lineSequence().firstOrNull().orEmpty()
        if (firstLine.isNotBlank()) return firstLine
    }
    return stringResource(action.kind.labelRes())
}

@Composable
fun EditorShortcutBarItem.actionLabel(): String = stringResource(action.kind.labelRes())

/** 快捷栏键上的短文案：插入文本显示内容，命令动作返回空串由图标承担。 */
fun EditorShortcutAction.barText(): String? =
    if (kind == EditorShortcutActionKind.INSERT_TEXT) text.lineSequence().firstOrNull() else null
