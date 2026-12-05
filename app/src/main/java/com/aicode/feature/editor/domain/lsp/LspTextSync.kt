package com.aicode.feature.editor.domain.lsp

internal enum class LspSyncKind(val wireValue: Int) {
    None(0),
    Full(1),
    Incremental(2);

    companion object {
        fun fromWire(value: Int?): LspSyncKind = when (value) {
            1 -> Full
            2 -> Incremental
            else -> None
        }
    }
}

internal data class LspTextSyncOptions(
    val openClose: Boolean,
    val change: LspSyncKind,
    val save: Boolean,
    val saveIncludeText: Boolean
)

internal data class LspContentChange(val text: String, val range: LspRange?)

internal fun fullDocumentRange(text: String): LspRange =
    LspRange(LspPosition(0, 0), lspPositionAt(text, text.length))

internal fun fullDocumentChange(oldText: String, newText: String): LspContentChange =
    LspContentChange(newText, fullDocumentRange(oldText))

/**
 * 由相邻快照计算一个合法的增量 range。
 *
 * 边界会向完整代理对与完整 CRLF 扩齐；如果扩齐后仍无法用单个 LSP range 表达，
 * 则回退为覆盖旧文档全文的 range（仍属于增量同步协议里的合法 change）。
 */
internal fun computeIncrementalChange(oldText: String, newText: String): LspContentChange? {
    if (oldText == newText) return null

    val minLength = minOf(oldText.length, newText.length)
    var prefix = 0
    while (prefix < minLength && oldText[prefix] == newText[prefix]) prefix++
    if (prefix > 0 && splitsSurrogatePair(oldText, prefix) && splitsSurrogatePair(newText, prefix)) {
        prefix--
    }

    var suffix = 0
    val maxSuffix = minLength - prefix
    while (suffix < maxSuffix &&
        oldText[oldText.length - 1 - suffix] == newText[newText.length - 1 - suffix]
    ) {
        suffix++
    }

    var start = prefix
    var end = oldText.length - suffix
    var insertStart = prefix
    var insertEnd = newText.length - suffix

    if (end in 1 until oldText.length &&
        oldText[end].isLowSurrogate() &&
        oldText[end - 1].isHighSurrogate()
    ) {
        suffix--
        end++
        insertEnd++
    }

    if (start in 1 until oldText.length &&
        oldText[start] == '\n' &&
        oldText[start - 1] == '\r'
    ) {
        start--
        insertStart--
    }
    if (end in 1 until oldText.length &&
        oldText[end] == '\n' &&
        oldText[end - 1] == '\r'
    ) {
        end++
        insertEnd++
    }

    if (start !in 0..oldText.length ||
        end !in start..oldText.length ||
        insertStart !in 0..newText.length ||
        insertEnd !in insertStart..newText.length
    ) {
        return fullDocumentChange(oldText, newText)
    }

    val range = LspRange(lspPositionAt(oldText, start), lspPositionAt(oldText, end))
    if (range.start == range.end && start != end) {
        return fullDocumentChange(oldText, newText)
    }
    return LspContentChange(newText.substring(insertStart, insertEnd), range)
}

private fun splitsSurrogatePair(text: String, index: Int): Boolean =
    index > 0 && index < text.length &&
        text[index - 1].isHighSurrogate() &&
        text[index].isLowSurrogate()

internal fun lspPositionAt(text: String, offset: Int): LspPosition {
    require(offset in 0..text.length) { "offset $offset 越界: ${text.length}" }
    val starts = lineStarts(text)
    var low = 0
    var high = starts.size - 1
    while (low < high) {
        val middle = (low + high + 1) ushr 1
        if (starts[middle] <= offset) low = middle else high = middle - 1
    }
    val line = low
    val lineStart = starts[line]
    val nextStart = if (line + 1 < starts.size) starts[line + 1] else text.length
    var contentEnd = nextStart
    if (contentEnd > lineStart && text[contentEnd - 1] == '\n') contentEnd--
    if (contentEnd > lineStart && text[contentEnd - 1] == '\r') contentEnd--
    val character = (offset - lineStart).coerceIn(0, contentEnd - lineStart)
    return LspPosition(line, character)
}

internal fun lspOffsetAt(text: String, position: LspPosition): Int {
    val starts = lineStarts(text)
    val line = position.line.coerceIn(0, starts.lastIndex)
    val lineStart = starts[line]
    val nextStart = if (line + 1 < starts.size) starts[line + 1] else text.length
    var contentEnd = nextStart
    if (contentEnd > lineStart && text[contentEnd - 1] == '\n') contentEnd--
    if (contentEnd > lineStart && text[contentEnd - 1] == '\r') contentEnd--
    return lineStart + position.character.coerceIn(0, contentEnd - lineStart)
}

private fun lineStarts(text: String): IntArray {
    val breaks = ArrayList<Int>()
    breaks += 0
    var index = 0
    while (index < text.length) {
        when (text[index]) {
            '\n' -> breaks += index + 1
            '\r' -> {
                if (index + 1 >= text.length || text[index + 1] != '\n') breaks += index + 1
            }
        }
        index++
    }
    return breaks.toIntArray()
}