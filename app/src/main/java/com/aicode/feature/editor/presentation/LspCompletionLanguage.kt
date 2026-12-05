package com.aicode.feature.editor.presentation

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aicode.feature.editor.domain.lsp.LspCompletion
import com.aicode.feature.editor.domain.lsp.LspDocumentState
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspStatus
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.analysis.AnalyzeManager
import io.github.rosemoe.sora.lang.completion.CompletionCancelledException
import io.github.rosemoe.sora.lang.completion.CompletionHelper
import io.github.rosemoe.sora.lang.completion.CompletionItem
import io.github.rosemoe.sora.lang.completion.CompletionItemKind
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.widget.CodeEditor
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 编辑器与 LSP 补全之间的桥。
 *
 * 这个对象在文档组合期间创建一次；Sora 的补全线程只读取这里的 volatile 状态，
 * 真正请求由 [completionProvider] 转到 ViewModel，避免语言层持有仓库/协程域。
 */
internal class LspCompletionBridge(
    @Volatile var documentId: String?,
    @Volatile var completionEnabled: Boolean,
    @Volatile var stateProvider: () -> LspDocumentState?,
    @Volatile var revisionProvider: () -> Long,
    @Volatile var completionProvider: (
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String?
    ) -> List<LspCompletion>?
) {

    private val manualDeadlineNanos = AtomicLong(0L)
    private val lastIdentifierRequestElapsed = AtomicLong(0L)

    fun requestManualCompletion() {
        manualDeadlineNanos.set(SystemClock.uptimeMillis() + MANUAL_COMPLETION_WINDOW_MS)
    }

    fun consumeManualCompletion(): Boolean {
        val deadline = manualDeadlineNanos.get()
        if (deadline == 0L) return false
        if (SystemClock.uptimeMillis() > deadline) {
            manualDeadlineNanos.compareAndSet(deadline, 0L)
            return false
        }
        return manualDeadlineNanos.compareAndSet(deadline, 0L)
    }

    fun revision(): Long = revisionProvider()

    fun readyForCompletion(): Boolean {
        val state = stateProvider() ?: return false
        return state.status == LspStatus.READY && state.capabilities?.completion == true
    }

    fun isCompletionTrigger(character: Char): Boolean =
        stateProvider()?.capabilities?.completionTriggers?.contains(character.toString()) == true

    /** 普通标识符输入也请求 LSP（Invoked），但做短节流，避免每个按键都拷全文。 */
    fun tryAcquireIdentifierCompletion(): Boolean {
        val now = SystemClock.uptimeMillis()
        val previous = lastIdentifierRequestElapsed.get()
        if (now - previous < IDENTIFIER_COMPLETION_THROTTLE_MS) return false
        return lastIdentifierRequestElapsed.compareAndSet(previous, now)
    }

    fun matches(expectedDocumentId: String, expectedRevision: Long): Boolean =
        documentId == expectedDocumentId && revision() == expectedRevision

    private companion object {
        /** 手动触发的有效期，避免用户点了补全却没聚焦编辑器时影响很久之后的输入。 */
        const val MANUAL_COMPLETION_WINDOW_MS = 2_000L

        /** 标识符前缀触发 LSP 的最短间隔；低于这个间隔先用词表候选。 */
        const val IDENTIFIER_COMPLETION_THROTTLE_MS = 120L
    }
}

/**
 * 包一层 Sora Language：语法分析、缩进、符号对等仍委托 TextMate（或纯文本 EmptyLanguage），
 * 只接管 requireAutoComplete，把 LSP 语义候选和原有词表候选放进同一个 Sora 弹窗。
 */
internal class LspCompletionLanguage(
    private val base: TextMateLanguage?,
    private val bridge: LspCompletionBridge
) : Language {

    private val empty = EmptyLanguage()

    fun setCompleterKeywords(words: Array<String>) {
        base?.setCompleterKeywords(words)
    }

    override fun getAnalyzeManager(): AnalyzeManager =
        base?.analyzeManager ?: empty.analyzeManager

    override fun getInterruptionLevel(): Int =
        base?.interruptionLevel ?: Language.INTERRUPTION_LEVEL_SLIGHT

    override fun requireAutoComplete(
        contentRef: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraData: android.os.Bundle
    ) {
        val manual = bridge.consumeManualCompletion()
        if (!bridge.completionEnabled || !bridge.readyForCompletion()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val trigger = if (position.column > 0) {
            runCatching { contentRef.charAt(position.line, position.column - 1) }.getOrNull()
        } else {
            null
        }
        val prefix = runCatching {
            CompletionHelper.computePrefix(contentRef, position, WORD_PREFIX_CHECKER)
        }.getOrDefault("")
        val triggerInvocation = trigger != null && bridge.isCompletionTrigger(trigger)
        val identifierInvocation = !manual && !triggerInvocation && prefix.length >= 2
        if (!manual && !triggerInvocation && !identifierInvocation) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        if (identifierInvocation && !bridge.tryAcquireIdentifierCompletion()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }

        // 快照标记：拷贝/解析前后都是同一文档同一 revision 才发请求。
        val documentId = bridge.documentId ?: run {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val revision = bridge.revision()
        val text = readContentText(contentRef)
        if (text == null || documentId != bridge.documentId || revision != bridge.revision()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val prefixStart = position.index - prefix.length
        val prefixEnd = position.index
        if (prefixStart !in 0..prefixEnd || prefixEnd > text.length) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val expectedPrefix = text.substring(prefixStart, prefixEnd)
        if (expectedPrefix != prefix) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val requestTrigger = when {
            manual -> null
            triggerInvocation -> trigger?.toString()
            else -> null
        }
        val completions = runCatching {
            bridge.completionProvider(
                text,
                revision,
                LspPosition(position.line, position.column),
                requestTrigger
            )
        }.getOrNull()
        if (completions.isNullOrEmpty()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }

        val candidates = mergeLspCandidates(completions, prefix)
        if (candidates.isEmpty()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        if (runCatching { publisher.checkCancelled() }.isFailure) return

        val lspItems = candidates.mapNotNull { candidate ->
            LspSoraCompletionItem(
                candidate = candidate,
                completion = candidate.completion,
                documentId = documentId,
                revision = revision,
                cursorLine = position.line,
                cursorColumn = position.column,
                prefixStart = prefixStart,
                prefixEnd = prefixEnd,
                expectedPrefix = expectedPrefix,
                bridge = bridge
            )
        }
        if (lspItems.isEmpty()) {
            fallbackToWords(contentRef, position, publisher, extraData)
            return
        }
        val wordItems = captureWordItems(contentRef, position, extraData)
        val lspLabels = lspItems.mapTo(HashSet()) {
            it.displayLabel.lowercase(Locale.ROOT)
        }
        val filteredWords = wordItems.filter { item ->
            val label = sanitizeLspText(
                item.label?.toString().orEmpty(),
                MAX_COMPLETION_LABEL_CHARS,
                singleLine = true
            )
            label.isNotEmpty() && label.lowercase(Locale.ROOT) !in lspLabels
        }
        runCatching { publisher.addItems(lspItems + filteredWords) }
    }

    override fun getIndentAdvance(
        content: ContentReference,
        line: Int,
        column: Int
    ): Int = base?.getIndentAdvance(content, line, column) ?: 0

    override fun useTab(): Boolean = base?.useTab() ?: false

    override fun getFormatter() = base?.formatter ?: empty.formatter

    override fun getSymbolPairs() = base?.symbolPairs ?: empty.symbolPairs

    override fun getNewlineHandlers() = base?.newlineHandlers ?: empty.newlineHandlers

    override fun destroy() {
        base?.destroy()
    }

    private fun fallbackToWords(
        contentRef: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraData: android.os.Bundle
    ) {
        val language = base ?: return
        runCatching { language.requireAutoComplete(contentRef, position, publisher, extraData) }
    }

    private fun captureWordItems(
        contentRef: ContentReference,
        position: CharPosition,
        extraData: android.os.Bundle
    ): List<CompletionItem> {
        val language = base ?: return emptyList()
        val capture = CapturingPublisher()
        return runCatching {
            language.requireAutoComplete(contentRef, position, capture, extraData)
            capture.items.toList()
        }.getOrDefault(emptyList())
    }

    private fun readContentText(contentRef: ContentReference): String? = runCatching {
        buildString {
            val lines = contentRef.lineCount
            for (line in 0 until lines) {
                append(contentRef.getLine(line))
                if (line < lines - 1) append(contentRef.getLineSeparator(line))
            }
        }
    }.getOrNull()

    private companion object {
        val WORD_PREFIX_CHECKER = CompletionHelper.PrefixChecker { ch ->
            ch.isLetterOrDigit() || ch == '_' || ch == '$'
        }
    }
}

/** 只收集候选，不触发任何 UI 更新；用于把 TextMate 词表与语义候选合并。 */
private class CapturingPublisher : CompletionPublisher(
    Handler(Looper.getMainLooper()),
    Runnable {},
    Language.INTERRUPTION_LEVEL_SLIGHT
) {

    val items = ArrayList<CompletionItem>()

    override fun addItem(item: CompletionItem) {
        items += item
    }

    override fun addItems(items: Collection<CompletionItem>) {
        this.items += items
    }

    override fun cancel() = Unit

    override fun checkCancelled() = Unit

    override fun updateList() = Unit

    override fun updateList(forced: Boolean) = Unit
}

/**
 * 用现有 Sora 补全弹窗显示一项 LSP 候选。
 *
 * 点击时再次核对文档、revision、光标和词前缀；任一不符就静默放弃，不修改当前缓冲。
 * 合法时把 LSP 主编辑与附加编辑作为一次撤销批次倒序应用，不执行 command、不自动保存。
 */
private class LspSoraCompletionItem(
    candidate: LspSoraCandidate,
    private val completion: LspCompletion,
    private val documentId: String,
    private val revision: Long,
    private val cursorLine: Int,
    private val cursorColumn: Int,
    private val prefixStart: Int,
    private val prefixEnd: Int,
    private val expectedPrefix: String,
    private val bridge: LspCompletionBridge
) : CompletionItem(candidate.label, candidate.completion.detail?.let {
    sanitizeLspText(it, MAX_COMPLETION_LABEL_CHARS, singleLine = true)
}) {

    val displayLabel: String = candidate.label
    private val expectedDocumentId = documentId
    private val expectedRevision = revision

    init {
        prefixLength = candidate.prefixLength
        filterText = candidate.filterText
        sortText = candidate.sortText
        kind = CompletionItemKind.Text
    }

    override fun performCompletion(editor: CodeEditor, content: Content, line: Int, column: Int) {
        if (line != cursorLine || column != cursorColumn) return
        if (!bridge.matches(expectedDocumentId, expectedRevision)) return
        val text = content.toString()
        val range = completionPrefixRangeAt(text, line, column, prefixLength) ?: return
        val start = range.first
        val end = range.second
        if (start != prefixStart || end != prefixEnd) return
        if (start !in 0..end || end > content.length) return
        if (text.substring(start, end) != expectedPrefix) return
        val plan = buildLspCompletionPlan(text, completion, start, end) ?: return
        // Sora 在调用 performCompletion 前已经开启 batch edit，这里多步替换仍是一步撤销。
        try {
            for (replacement in plan.replacements) {
                content.replace(replacement.start, replacement.end, replacement.newText)
            }
        } catch (_: Throwable) {
            return
        }
        val cursor = runCatching {
            content.indexer.getCharPosition(plan.cursorOffset.coerceIn(0, content.length))
        }.getOrNull() ?: return
        editor.setSelection(cursor.line, cursor.column)
        editor.updateCursor()
        editor.restartInput()
    }

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** 供 UI 在状态变化时判断要不要重新请求补全；保留在语言层之外便于单测合并逻辑。 */
internal fun lspCompletionFallbackOnly(state: LspDocumentState?): Boolean =
    state == null || state.status != LspStatus.READY || state.capabilities?.completion != true