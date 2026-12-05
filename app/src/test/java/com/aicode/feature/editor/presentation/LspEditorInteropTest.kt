package com.aicode.feature.editor.presentation

import com.aicode.feature.editor.domain.lsp.LspCompletion
import com.aicode.feature.editor.domain.lsp.LspDiagnostic
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspRange
import com.aicode.feature.editor.domain.lsp.LspStatus
import com.aicode.feature.editor.domain.lsp.LspTextEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LspEditorInteropTest {

    @Test
    fun lineColumnOffset_handlesCrlfAndLastLine() {
        val text = "one\r\ntwo\r\nthree"
        assertEquals(0, lspOffsetAt(text, LspPosition(0, 0))!!)
        assertEquals(5, lspOffsetAt(text, LspPosition(1, 0))!!)
        assertEquals(8, lspOffsetAt(text, LspPosition(1, 3))!!)
        assertEquals(10, lspOffsetAt(text, LspPosition(2, 0))!!)
        assertEquals(13, lspOffsetAt(text, LspPosition(2, 3))!!)
        assertEquals(LspPosition(1, 0), lspPositionAtOffset(text, 5))
        assertEquals(LspPosition(2, 3), lspPositionAtOffset(text, 13))
        assertNull(lspOffsetAt(text, LspPosition(0, 4)))
        assertNull(lspOffsetAt(text, LspPosition(3, 0)))
    }

    @Test
    fun lineColumnOffset_doesNotSplitSurrogatePair() {
        val text = "a😀b"
        assertEquals(1, lspOffsetAt(text, LspPosition(0, 1))!!)
        assertNull(lspOffsetAt(text, LspPosition(0, 2)))
        assertEquals(3, lspOffsetAt(text, LspPosition(0, 3))!!)
    }

    @Test
    fun textReplacements_applyInReverseOrder() {
        val text = "one\r\ntwo\r\nthree"
        val replacements = lspTextReplacements(
            text,
            listOf(
                LspTextEdit(LspRange(LspPosition(0, 0), LspPosition(0, 3)), "1"),
                LspTextEdit(LspRange(LspPosition(2, 0), LspPosition(2, 5)), "3")
            )
        )!!
        assertEquals(listOf(10 to 15, 0 to 3), replacements.map { it.start to it.end })
        var result = text
        for (replacement in replacements) {
            result = result.replaceRange(replacement.start, replacement.end, replacement.newText)
        }
        assertEquals("1\r\ntwo\r\n3", result)
    }

    @Test
    fun textReplacements_rejectOverlapAndInvalidPositions() {
        val text = "one\r\ntwo\r\nthree"
        assertNull(
            lspTextReplacements(
                text,
                listOf(
                    LspTextEdit(LspRange(LspPosition(1, 0), LspPosition(1, 3)), "x"),
                    LspTextEdit(LspRange(LspPosition(1, 1), LspPosition(1, 3)), "y")
                )
            )
        )
        assertNull(
            lspTextReplacements(
                text,
                listOf(LspTextEdit(LspRange(LspPosition(0, 1), LspPosition(0, 4)), "x"))
            )
        )
        assertNull(
            lspTextReplacements(
                "a😀b",
                listOf(LspTextEdit(LspRange(LspPosition(0, 1), LspPosition(0, 2)), "x"))
            )
        )
    }

    @Test
    fun completionPrefixRange_usesLineAndColumn() {
        val text = "class A:\n    item.sam\n"
        val range = completionPrefixRangeAt(text, line = 1, column = 12, prefixLength = 3)!!
        assertEquals(18, range.first)
        assertEquals(21, range.second)
        assertEquals("sam", text.substring(range.first, range.second))
        // 如果把 line=1/column=12 错当 start/end，会落到完全不同的位置。
        assertNotEquals("sam", text.substring(1, 12))
    }

    @Test
    fun completionPlan_multilineTextEditAndAdditionalEdit() {
        val text = "class A:\n    item.sam\n"
        val main = LspTextEdit(LspRange(LspPosition(1, 9), LspPosition(1, 12)), "sample")
        val completion = LspCompletion(
            label = "sample",
            detail = null,
            insertText = "sample",
            textEdit = main,
            additionalTextEdits = listOf(
                LspTextEdit(LspRange(LspPosition(0, 0), LspPosition(0, 0)), "import x\n")
            ),
            sortText = "1"
        )
        val plan = buildLspCompletionPlan(text, completion, prefixStart = 18, prefixEnd = 21)!!
        assertEquals(2, plan.replacements.size)
        var result = text
        for (replacement in plan.replacements) {
            result = result.replaceRange(replacement.start, replacement.end, replacement.newText)
        }
        assertEquals("import x\nclass A:\n    item.sample\n", result)
        assertEquals(33, plan.cursorOffset)
    }

    @Test
    fun completionPlan_rejectsAdditionalEditOverlappingMain() {
        val text = "class A:\n    item.sam\n"
        val completion = LspCompletion(
            label = "sample",
            detail = null,
            insertText = "sample",
            textEdit = LspTextEdit(LspRange(LspPosition(1, 9), LspPosition(1, 12)), "sample"),
            additionalTextEdits = listOf(
                LspTextEdit(LspRange(LspPosition(1, 0), LspPosition(1, 10)), "x")
            ),
            sortText = null
        )
        assertNull(buildLspCompletionPlan(text, completion, 18, 21))
    }

    @Test
    fun completionMerge_filtersPrefixAndDeduplicates() {
        val completions = listOf(
            completion("foo", sort = "2"),
            completion("FOO", sort = "1"),
            completion("bar", insert = "baz"),
            completion("qux")
        )
        val merged = mergeLspCandidates(completions, "ba")
        assertEquals(listOf("bar"), merged.map { it.label })
        val all = mergeLspCandidates(completions, "")
        assertEquals(listOf("foo", "bar", "qux"), all.map { it.label })
    }

    @Test
    fun diagnostics_clampRangesAndSanitizeMessages() {
        val text = "one\ntwo\n"
        val markers = lspDiagnosticMarkers(
            text,
            listOf(
                LspDiagnostic(
                    range = LspRange(LspPosition(0, 0), LspPosition(0, 3)),
                    severity = LSP_SEVERITY_ERROR,
                    message = "bad\n\u0000message",
                    source = "py",
                    code = "E1"
                ),
                LspDiagnostic(
                    range = LspRange(LspPosition(0, 1), LspPosition(0, 9)),
                    severity = LSP_SEVERITY_WARNING,
                    message = "out of range"
                ),
                LspDiagnostic(
                    range = LspRange(LspPosition(1, 0), LspPosition(1, 0)),
                    severity = null,
                    message = "zero"
                )
            )
        )
        assertEquals(2, markers.size)
        assertEquals(0, markers[0].startIndex)
        assertEquals(3, markers[0].endIndex)
        assertEquals("bad\nmessage", markers[0].message)
        assertEquals(4, markers[1].startIndex)
        assertEquals(5, markers[1].endIndex)
        assertEquals(LSP_SEVERITY_WARNING, markers[1].severity)
    }

    @Test
    fun sanitize_stripsControlsAndBidiAndCapsWithoutSplittingSurrogate() {
        assertEquals("a b", sanitizeLspText("\u0000a\r\nb\u202E", 10, singleLine = true))
        val capped = sanitizeLspText("abc😀def", 4)
        assertTrue(capped.endsWith("…"))
        assertFalse(capped.length > 4)
        assertFalse(capped.dropLast(1).last().isHighSurrogate())
        assertEquals("plain", sanitizeLspText("plain", 100))
    }

    @Test
    fun dirtyAfterSave_keepsEditsMadeDuringSave() {
        assertTrue(isDirtyAfterSave("new", "saved"))
        assertFalse(isDirtyAfterSave("saved", "saved"))
        assertTrue(isDirtyAfterSave(null, "saved"))
    }

    @Test
    fun navigationHistory_onlyReturnsFromCurrentTargetAndIsBounded() {
        val history = EditorNavigationHistory(maxEntries = 2)
        val a = EditorLocation("~/workspace/a.py", 1, 0)
        val b = EditorLocation("~/workspace/b.py", 2, 1)
        val c = EditorLocation("~/workspace/c.py", 3, 2)
        val d = EditorLocation("~/workspace/d.py", 4, 3)
        history.record(a, b.path)
        assertTrue(history.canReturnFrom(b.path))
        assertFalse(history.canReturnFrom(c.path))
        assertEquals(a, history.popSource(b.path))
        assertFalse(history.canReturnFrom(b.path))

        history.record(a, b.path)
        history.record(b, c.path)
        history.record(c, d.path)
        assertEquals(c, history.popSource(d.path))
        assertEquals(b, history.popSource(c.path))
        assertFalse(history.canReturnFrom(b.path))
    }

    @Test
    fun navigationHistory_ignoresSameFileAndClears() {
        val history = EditorNavigationHistory()
        val a = EditorLocation("~/workspace/a.py", 1, 0)
        history.record(a, a.path)
        assertFalse(history.canReturnFrom(a.path))
        history.record(a, "~/workspace/b.py")
        assertTrue(history.canReturnFrom("~/workspace/b.py"))
        history.clear()
        assertFalse(history.canReturnFrom("~/workspace/b.py"))
    }

    @Test
    fun statusPresentation_hidesUnavailableAndEmptyChooser() {
        assertFalse(
            lspStatusPresentation(LspStatus.UNAVAILABLE, 0, false).visible
        )
        assertFalse(
            lspStatusPresentation(LspStatus.DISABLED, 0, false).visible
        )
        assertFalse(
            lspStatusPresentation(LspStatus.CHOOSE_SERVER, 0, false).visible
        )
        val choose = lspStatusPresentation(LspStatus.CHOOSE_SERVER, 2, false)
        assertTrue(choose.visible)
        assertEquals(LspStatusAction.CHOOSE_SERVER, choose.action)
        assertEquals(
            LspStatusAction.PREPARE_CONTAINER,
            lspStatusPresentation(LspStatus.NEEDS_CONTAINER, 0, true).action
        )
        assertEquals(
            LspStatusAction.RETRY,
            lspStatusPresentation(LspStatus.FAILED, 0, false).action
        )
        assertEquals(
            LspStatusAction.RETRY,
            lspStatusPresentation(LspStatus.PAUSED, 0, false).action
        )
        assertTrue(lspStatusPresentation(LspStatus.STARTING, 0, false).visible)
        assertTrue(lspStatusPresentation(LspStatus.TOO_LARGE, 0, false).visible)
    }

    @Test
    fun documentIdentity_loadTokenDistinguishesSamePath() {
        val first = EditorDocumentIdentity("backend", "local", "env", "ws", "/w", "/w/a.py", 1)
        val second = first.copy(loadToken = 2)
        assertNotEquals(first, second)
        assertNotEquals(first.id, second.id)
        assertEquals(first.id, first.copy().id)
    }

    private fun completion(
        label: String,
        sort: String? = null,
        insert: String? = null
    ) = LspCompletion(
        label = label,
        detail = null,
        insertText = insert,
        textEdit = null,
        additionalTextEdits = emptyList(),
        sortText = sort
    )
}