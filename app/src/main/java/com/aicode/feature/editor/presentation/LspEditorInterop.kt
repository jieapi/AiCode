package com.aicode.feature.editor.presentation

import com.aicode.feature.editor.domain.lsp.LspCompletion
import com.aicode.feature.editor.domain.lsp.LspDiagnostic
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspRange
import com.aicode.feature.editor.domain.lsp.LspStatus
import com.aicode.feature.editor.domain.lsp.LspTextEdit
import java.util.Locale

/** 一次纯文本替换，[start]/[end] 是 UTF-16 下标且 end 半开。 */
internal data class LspTextReplacement(val start: Int, val end: Int, val newText: String)

/** 一次补全插入计划：主编辑和附加编辑都已校验、按起点降序。 */
internal data class LspCompletionPlan(
    val replacements: List<LspTextReplacement>,
    val mainEdit: LspTextReplacement,
    val cursorOffset: Int
)

/** 映射到 Sora 诊断区域所需的纯数据；界面层再转成 sora 的 DiagnosticRegion。 */
internal data class LspDiagnosticMarker(
    val startIndex: Int,
    val endIndex: Int,
    val severity: Int,
    val message: String,
    val source: String?,
    val code: String?,
    val line: Int,
    val column: Int
)

/** 补全去重/排序后的一项；保持 LSP 原始候选供点击时再次校验。 */
internal data class LspSoraCandidate(
    val completion: LspCompletion,
    val label: String,
    val filterText: String,
    val sortText: String?,
    val prefixLength: Int
)

/**
 * 文档的 UTF-16 行列索引。诊断/批量编辑会一次查很多位置，构造一次后复用，
 * 避免每个位置都从文件头重新数行。
 */
internal class LspTextIndex(val text: String) {

    private val starts = lineStarts(text)
    private val contentEnds = IntArray(starts.size) { line ->
        var index = starts[line]
        while (index < text.length && text[index] != '\n' && text[index] != '\r') index++
        index
    }

    fun offsetAt(position: LspPosition): Int? {
        if (position.line !in starts.indices || position.character < 0) return null
        val lineStart = starts[position.line]
        if (position.character > contentEnds[position.line] - lineStart) return null
        val offset = lineStart + position.character
        return if (splitsSurrogatePair(text, offset)) null else offset
    }

    fun positionAt(offset: Int): LspPosition? {
        if (offset !in 0..text.length) return null
        var low = 0
        var high = starts.lastIndex
        while (low < high) {
            val middle = (low + high + 1) ushr 1
            if (starts[middle] <= offset) low = middle else high = middle - 1
        }
        return LspPosition(low, offset - starts[low])
    }
}

internal fun lspOffsetAt(text: String, position: LspPosition): Int? =
    LspTextIndex(text).offsetAt(position)

internal fun lspPositionAtOffset(text: String, offset: Int): LspPosition? =
    LspTextIndex(text).positionAt(offset)

/**
 * Sora 0.24.6 的 performCompletion 回调给的是补全触发位置的 line/column；
 * 这里统一转成 UTF-16 前缀区间，供点击时与请求时记录的范围比对。
 */
internal fun completionPrefixRangeAt(
    text: String,
    line: Int,
    column: Int,
    prefixLength: Int
): Pair<Int, Int>? {
    if (prefixLength < 0) return null
    val index = LspTextIndex(text)
    val end = index.offsetAt(LspPosition(line, column)) ?: return null
    val start = end - prefixLength
    if (start < 0 || splitsSurrogatePair(text, start) || splitsSurrogatePair(text, end)) return null
    return start to end
}

/** LSP 状态条是否出现及可执行的主动作；未配置/不可用时保持隐藏。 */
internal enum class LspStatusAction { NONE, CHOOSE_SERVER, PREPARE_CONTAINER, RETRY }

internal data class LspStatusPresentation(val visible: Boolean, val action: LspStatusAction)

internal fun lspStatusPresentation(
    status: LspStatus,
    candidateCount: Int,
    canPrepareContainer: Boolean
): LspStatusPresentation = when (status) {
    LspStatus.UNAVAILABLE, LspStatus.DISABLED ->
        LspStatusPresentation(false, LspStatusAction.NONE)
    LspStatus.CHOOSE_SERVER ->
        if (candidateCount > 0) {
            LspStatusPresentation(true, LspStatusAction.CHOOSE_SERVER)
        } else {
            LspStatusPresentation(false, LspStatusAction.NONE)
        }
    LspStatus.NEEDS_CONTAINER ->
        LspStatusPresentation(
            true,
            if (canPrepareContainer) LspStatusAction.PREPARE_CONTAINER else LspStatusAction.NONE
        )
    LspStatus.FAILED, LspStatus.PAUSED, LspStatus.MISSING_COMMAND ->
        LspStatusPresentation(true, LspStatusAction.RETRY)
    LspStatus.STARTING, LspStatus.READY, LspStatus.TOO_LARGE ->
        LspStatusPresentation(true, LspStatusAction.NONE)
}

/** 保存返回后按“编辑器里的最新文本”判定是否仍有未保存改动。 */
internal fun isDirtyAfterSave(editorText: String?, savedText: String): Boolean =
    editorText != savedText

/**
 * 校验并转换 LSP 文本编辑。
 *
 * 任一 range 越界、落在代理对中间或彼此重叠时整批返回 null。
 * 返回顺序为起点降序，调用方可以从后往前替换，前面字符的下标不受影响。
 */
internal fun lspTextReplacements(
    text: String,
    edits: List<LspTextEdit>
): List<LspTextReplacement>? {
    if (edits.isEmpty()) return emptyList()
    val index = LspTextIndex(text)
    val replacements = ArrayList<LspTextReplacement>(edits.size)
    for (edit in edits) {
        val start = index.offsetAt(edit.range.start) ?: return null
        val end = index.offsetAt(edit.range.end) ?: return null
        if (start > end) return null
        replacements += LspTextReplacement(start, end, edit.newText)
    }
    replacements.sortByDescending { it.start }
    for (position in 1 until replacements.size) {
        if (replacements[position].end > replacements[position - 1].start) return null
    }
    return replacements
}

/**
 * 为补全候选构造插入计划。
 *
 * Sora 已根据 [prefixStart]/[prefixEnd] 把当前词前缀交给候选；如果 LSP 给了 textEdit，
 * 以 LSP 的 range 为准。附加编辑和主编辑必须能合法地作为一批逆序替换。
 */
internal fun buildLspCompletionPlan(
    text: String,
    completion: LspCompletion,
    prefixStart: Int,
    prefixEnd: Int
): LspCompletionPlan? {
    if (prefixStart !in 0..prefixEnd || prefixEnd > text.length) return null
    if (splitsSurrogatePair(text, prefixStart) || splitsSurrogatePair(text, prefixEnd)) return null
    val index = LspTextIndex(text)
    val mainEdit = completion.textEdit ?: run {
        val start = index.positionAt(prefixStart) ?: return null
        val end = index.positionAt(prefixEnd) ?: return null
        val insert = completion.insertText ?: completion.label
        LspTextEdit(LspRange(start, end), insert)
    }
    val all = ArrayList<LspTextEdit>(completion.additionalTextEdits.size + 1)
    all += mainEdit
    all += completion.additionalTextEdits
    val replacements = lspTextReplacements(text, all) ?: return null
    val mainStart = index.offsetAt(mainEdit.range.start) ?: return null
    val mainEnd = index.offsetAt(mainEdit.range.end) ?: return null
    val main = LspTextReplacement(mainStart, mainEnd, mainEdit.newText)
    if (replacements.none { it == main }) return null

    var shiftBeforeMain = 0
    for (replacement in replacements) {
        if (replacement == main) continue
        if (replacement.end <= mainStart) {
            shiftBeforeMain += replacement.newText.length - (replacement.end - replacement.start)
        }
    }
    val cursor = mainStart.toLong() + main.newText.length + shiftBeforeMain
    if (cursor !in 0..Int.MAX_VALUE.toLong()) return null
    return LspCompletionPlan(replacements, main, cursor.toInt())
}

/** 只保留能匹配当前输入前缀的候选，去重并按 sortText/标签排序。 */
internal fun mergeLspCandidates(
    completions: List<LspCompletion>,
    prefix: String,
    limit: Int = MAX_LSP_COMPLETION_ITEMS
): List<LspSoraCandidate> {
    val seen = HashSet<String>()
    val candidates = ArrayList<LspSoraCandidate>()
    for (completion in completions) {
        val label = sanitizeLspText(completion.label, MAX_COMPLETION_LABEL_CHARS, singleLine = true)
        if (label.isEmpty()) continue
        val filterText = sanitizeLspText(
            completion.textEdit?.newText ?: completion.insertText ?: completion.label,
            MAX_COMPLETION_LABEL_CHARS,
            singleLine = true
        )
        if (filterText.isEmpty()) continue
        if (prefix.isNotEmpty() &&
            !filterText.startsWith(prefix, ignoreCase = true) &&
            !label.startsWith(prefix, ignoreCase = true)
        ) {
            continue
        }
        val key = label.lowercase(Locale.ROOT)
        if (!seen.add(key)) continue
        candidates += LspSoraCandidate(
            completion = completion,
            label = label,
            filterText = filterText,
            sortText = completion.sortText,
            prefixLength = prefix.length
        )
        if (candidates.size >= limit) break
    }
    candidates.sortWith(
        compareBy<LspSoraCandidate> { it.sortText ?: it.label.lowercase(Locale.ROOT) }
            .thenBy { it.label.lowercase(Locale.ROOT) }
    )
    return candidates
}

/** 把 LSP 诊断转成可渲染区域；非法/越界项丢弃，消息和数量都做上限。 */
internal fun lspDiagnosticMarkers(
    text: String,
    diagnostics: List<LspDiagnostic>,
    limit: Int = MAX_LSP_DIAGNOSTICS
): List<LspDiagnosticMarker> {
    val index = LspTextIndex(text)
    val result = ArrayList<LspDiagnosticMarker>(minOf(diagnostics.size, limit))
    for (diagnostic in diagnostics) {
        if (result.size >= limit) break
        val start = index.offsetAt(diagnostic.range.start) ?: continue
        var end = index.offsetAt(diagnostic.range.end) ?: continue
        if (start > end) continue
        if (start == end && start < text.length) {
            end = if (text[start].isHighSurrogate() &&
                start + 1 < text.length &&
                text[start + 1].isLowSurrogate()
            ) {
                start + 2
            } else {
                start + 1
            }
        }
        if (end > text.length) continue
        val message = sanitizeLspText(diagnostic.message, MAX_DIAGNOSTIC_MESSAGE_CHARS)
            .ifBlank { UNKNOWN_DIAGNOSTIC_MESSAGE }
        result += LspDiagnosticMarker(
            startIndex = start,
            endIndex = end,
            severity = diagnostic.severity ?: LSP_SEVERITY_WARNING,
            message = message,
            source = diagnostic.source?.let {
                sanitizeLspText(it, MAX_DIAGNOSTIC_SOURCE_CHARS, singleLine = true).ifBlank { null }
            },
            code = diagnostic.code?.let {
                sanitizeLspText(it, MAX_DIAGNOSTIC_SOURCE_CHARS, singleLine = true).ifBlank { null }
            },
            line = diagnostic.range.start.line.coerceAtLeast(0),
            column = diagnostic.range.start.character.coerceAtLeast(0)
        )
    }
    return result
}

/**
 * 把服务器/路径返回的任意文本变成安全纯文本：去掉控制字符和双向覆盖字符，
 * 统一换行并限制长度。展示层绝不把它当 Markdown/HTML/URI 解析。
 */
internal fun sanitizeLspText(text: String, maxChars: Int, singleLine: Boolean = false): String {
    if (maxChars <= 0) return ""
    val normalized = buildString(minOf(text.length, maxChars + 1)) {
        var index = 0
        while (index < text.length && length <= maxChars) {
            val ch = text[index]
            when {
                ch == '\r' -> {
                    if (index + 1 < text.length && text[index + 1] == '\n') index++
                    append(if (singleLine) ' ' else '\n')
                }
                ch == '\n' -> append(if (singleLine) ' ' else '\n')
                ch == '\t' -> append(if (singleLine) ' ' else '\t')
                ch.isISOControl() -> Unit
                isBidiControl(ch) -> Unit
                else -> append(ch)
            }
            index++
        }
    }
    val trimmed = normalized.trim()
    if (trimmed.length <= maxChars) return trimmed
    val end = safeEnd(trimmed, maxChars - 1)
    return trimmed.substring(0, end) + "…"
}

internal fun sanitizeLspPath(path: String, maxChars: Int = MAX_PATH_CHARS): String =
    sanitizeLspText(path, maxChars, singleLine = true)

internal fun normalizeLspPath(path: String): String =
    path.trim().replace('\\', '/').trimEnd('/').ifEmpty { "/" }

internal fun isSameLspPath(left: String, right: String): Boolean =
    normalizeLspPath(left) == normalizeLspPath(right)

data class EditorLocation(val path: String, val line: Int, val column: Int)

/**
 * 有界的定义来源历史，只在当前文件仍是上一跳目标时可返回来源。
 * 手动打开文件、关闭编辑器或切工作区时由宿主清空，避免把旧跳转当成返回目标。
 */
class EditorNavigationHistory(private val maxEntries: Int = 20) {

    private data class Jump(val source: EditorLocation, val targetPath: String)

    private val jumps = ArrayDeque<Jump>()

    fun record(source: EditorLocation, targetPath: String) {
        if (isSameLspPath(source.path, targetPath)) return
        val top = jumps.lastOrNull()
        if (top != null && !isSameLspPath(top.targetPath, source.path)) {
            jumps.clear()
        }
        jumps.addLast(Jump(source, targetPath))
        while (jumps.size > maxEntries.coerceAtLeast(1)) jumps.removeFirst()
    }

    fun canReturnFrom(currentPath: String): Boolean =
        jumps.lastOrNull()?.let { isSameLspPath(it.targetPath, currentPath) } == true

    fun peekSource(currentPath: String): EditorLocation? {
        val top = jumps.lastOrNull() ?: return null
        return if (isSameLspPath(top.targetPath, currentPath)) top.source else null
    }

    fun popSource(currentPath: String): EditorLocation? {
        val top = jumps.lastOrNull() ?: return null
        if (!isSameLspPath(top.targetPath, currentPath)) return null
        jumps.removeLast()
        return top.source
    }

    fun clear() {
        jumps.clear()
    }
}

private fun lineStarts(text: String): IntArray {
    val starts = ArrayList<Int>()
    starts += 0
    var index = 0
    while (index < text.length) {
        when (text[index]) {
            '\n' -> starts += index + 1
            '\r' -> if (index + 1 >= text.length || text[index + 1] != '\n') starts += index + 1
        }
        index++
    }
    return starts.toIntArray()
}

private fun splitsSurrogatePair(text: String, offset: Int): Boolean =
    offset > 0 && offset < text.length &&
        text[offset - 1].isHighSurrogate() && text[offset].isLowSurrogate()

private fun safeEnd(text: String, requested: Int): Int {
    var end = requested.coerceIn(0, text.length)
    if (end > 0 && end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
        end--
    }
    return end
}

private fun isBidiControl(ch: Char): Boolean =
    ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' || ch == '\u200E' || ch == '\u200F'

internal const val MAX_LSP_COMPLETION_ITEMS = 120
internal const val MAX_LSP_DIAGNOSTICS = 200
internal const val MAX_DIAGNOSTIC_MESSAGE_CHARS = 2_000
internal const val MAX_DIAGNOSTIC_SOURCE_CHARS = 200
internal const val MAX_COMPLETION_LABEL_CHARS = 160
internal const val MAX_PATH_CHARS = 512
internal const val MAX_DEFINITION_TARGETS = 50
internal const val MAX_HOVER_CHARS = 20_000
internal const val LSP_SEVERITY_ERROR = 1
internal const val LSP_SEVERITY_WARNING = 2
internal const val LSP_SEVERITY_INFO = 3
internal const val LSP_SEVERITY_HINT = 4
private const val UNKNOWN_DIAGNOSTIC_MESSAGE = "—"