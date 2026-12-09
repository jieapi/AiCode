package com.aicode.feature.editor.presentation

import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.SelectionMovement
import com.aicode.feature.editor.domain.model.EditorShortcutAction
import com.aicode.feature.editor.domain.model.EditorShortcutActionKind

/** 执行一次快捷栏动作；编辑器已挂载且可编辑时调用。 */
internal fun executeEditorShortcutAction(editor: CodeEditor, action: EditorShortcutAction) {
    when (action.kind) {
        EditorShortcutActionKind.INSERT_TEXT -> {
            if (action.text.isNotEmpty()) editor.commitText(action.text)
        }
        EditorShortcutActionKind.CURSOR_LEFT -> moveCursorHorizontally(editor, forward = false)
        EditorShortcutActionKind.CURSOR_RIGHT -> moveCursorHorizontally(editor, forward = true)
        EditorShortcutActionKind.CURSOR_UP -> editor.moveSelection(SelectionMovement.UP)
        EditorShortcutActionKind.CURSOR_DOWN -> editor.moveSelection(SelectionMovement.DOWN)
        EditorShortcutActionKind.LINE_START -> editor.moveSelection(SelectionMovement.LINE_START)
        EditorShortcutActionKind.LINE_END -> editor.moveSelection(SelectionMovement.LINE_END)
        EditorShortcutActionKind.DOC_START -> editor.moveSelection(SelectionMovement.TEXT_START)
        EditorShortcutActionKind.DOC_END -> editor.moveSelection(SelectionMovement.TEXT_END)
        EditorShortcutActionKind.SELECT_ALL -> editor.selectAll()
        EditorShortcutActionKind.UNDO -> if (editor.canUndo()) editor.undo()
        EditorShortcutActionKind.REDO -> if (editor.canRedo()) editor.redo()
        EditorShortcutActionKind.INDENT -> editor.indentSelection()
        EditorShortcutActionKind.UNINDENT -> editor.unindentSelection()
        EditorShortcutActionKind.COPY -> editor.copyText()
        EditorShortcutActionKind.CUT -> editor.cutText()
        EditorShortcutActionKind.PASTE -> editor.pasteText()
        EditorShortcutActionKind.COPY_LINE -> copyCurrentLine(editor)
        EditorShortcutActionKind.CUT_LINE -> cutCurrentLine(editor)
        EditorShortcutActionKind.DUPLICATE_LINE -> editor.duplicateLine()
        EditorShortcutActionKind.DELETE_LINE -> {
            val line = deleteLineAt(editor.text, editor.cursor.leftLine)
            editor.setSelection(line, 0)
        }
        EditorShortcutActionKind.CLEAR_LINE -> {
            val line = clearLineAt(editor.text, editor.cursor.leftLine)
            editor.setSelection(line, 0)
        }
    }
    editor.requestFocus()
}

/** 复制当前整行到剪贴板，光标回到原位置。 */
private fun copyCurrentLine(editor: CodeEditor) {
    val line = editor.cursor.leftLine
    val column = editor.cursor.leftColumn
    val length = editor.text.getColumnCount(line)
    editor.setSelectionRegion(line, 0, line, length)
    editor.copyText(false)
    editor.setSelection(line, column.coerceAtMost(length))
}

/** 剪切当前整行（连同换行符）；有选区时先折叠到当前行。 */
private fun cutCurrentLine(editor: CodeEditor) {
    val line = editor.cursor.leftLine
    editor.setSelection(line, 0)
    editor.cutLine()
}

internal fun deleteLineAt(content: Content, line: Int): Int {
    val safeLine = line.coerceIn(0, content.lineCount - 1)
    if (content.lineCount == 1) {
        content.delete(0, 0, 0, content.getColumnCount(0))
        return 0
    }
    if (safeLine < content.lineCount - 1) {
        content.delete(safeLine, 0, safeLine + 1, 0)
        return safeLine.coerceAtMost(content.lineCount - 1)
    }
    val previous = safeLine - 1
    content.delete(
        previous,
        content.getColumnCount(previous),
        safeLine,
        content.getColumnCount(safeLine)
    )
    return content.lineCount - 1
}

internal fun clearLineAt(content: Content, line: Int): Int {
    val safeLine = line.coerceIn(0, content.lineCount - 1)
    content.delete(safeLine, 0, safeLine, content.getColumnCount(safeLine))
    return safeLine
}

/** 左右移动光标，跨行时接到上一行行尾/下一行行首。 */
internal fun moveCursorHorizontally(editor: CodeEditor, forward: Boolean) {
    val cursor = editor.cursor
    val line = cursor.leftLine
    val column = cursor.leftColumn
    if (forward) {
        val lineLength = editor.text.getColumnCount(line)
        when {
            column < lineLength -> editor.setSelection(line, column + 1)
            line < editor.lineCount - 1 -> editor.setSelection(line + 1, 0)
        }
    } else {
        when {
            column > 0 -> editor.setSelection(line, column - 1)
            line > 0 -> editor.setSelection(line - 1, editor.text.getColumnCount(line - 1))
        }
    }
}
