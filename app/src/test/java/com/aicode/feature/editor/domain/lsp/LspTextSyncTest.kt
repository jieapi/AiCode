package com.aicode.feature.editor.domain.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LspTextSyncTest {

    @Test
    fun positionsUseUtf16CodeUnitsAndHandleCrlf() {
        val text = "a😀b\r\nc\rd"
        assertEquals(LspPosition(0, 0), lspPositionAt(text, 0))
        assertEquals(LspPosition(0, 3), lspPositionAt(text, 3))
        assertEquals(LspPosition(0, 4), lspPositionAt(text, 5))
        assertEquals(LspPosition(1, 0), lspPositionAt(text, 6))
        assertEquals(LspPosition(1, 1), lspPositionAt(text, 7))
        assertEquals(LspPosition(2, 0), lspPositionAt(text, 8))
        assertEquals(LspPosition(1, 0), lspPositionAt("a\r\n", 3))

        assertEquals("b", text.substring(lspOffsetAt(text, LspPosition(0, 3)), lspOffsetAt(text, LspPosition(0, 4))))
        assertEquals(6, lspOffsetAt(text, LspPosition(1, 0)))
    }

    @Test
    fun incrementalEditKeepsSurrogatePairsIntact() {
        val oldText = "val emoji = \"😀\""
        val newText = "val emoji = \"😁\""
        val change = computeIncrementalChange(oldText, newText)
        assertNotNull(change)
        assertNotNull(change!!.range)
        assertEquals(newText, applyChange(oldText, change))
        assertTrue(change.range!!.start.character <= change.range!!.end.character)
        assertTrue(change.range!!.start.character >= 13)
    }

    @Test
    fun incrementalEditHandlesCrlfChanges() {
        val cases = listOf(
            "a\r\nb" to "a\nb",
            "a\nb" to "a\r\nb",
            "a\r\nb" to "a\r\nc",
            "line1\r\nline2\r\n" to "line1\nline2\n",
            "line1\nline2\n" to "line1\r\nline2\r\n",
            "x\r\ny\r\nz" to "x\r\ny\r\nzz"
        )
        for ((oldText, newText) in cases) {
            val change = computeIncrementalChange(oldText, newText)
            assertNotNull("no change for $oldText -> $newText", change)
            assertEquals("bad edit for ${escape(oldText)} -> ${escape(newText)}", newText, applyChange(oldText, change!!))
            assertTrue(change.range != null)
        }
    }

    @Test
    fun incrementalEditWorksAtDocumentEdges() {
        assertEquals("abc", applyChange("", computeIncrementalChange("", "abc")!!))
        assertEquals("", applyChange("abc", computeIncrementalChange("abc", "")!!))
        assertEquals("abc😀", applyChange("abc", computeIncrementalChange("abc", "abc😀")!!))
        assertEquals("abc", applyChange("abc😀", computeIncrementalChange("abc😀", "abc")!!))
        assertEquals("a\r\nb", applyChange("", computeIncrementalChange("", "a\r\nb")!!))
    }

    @Test
    fun equalSnapshotsProduceNoChange() {
        assertNull(computeIncrementalChange("same\r\n😀", "same\r\n😀"))
    }

    @Test
    fun incrementalEditsApplyForMixedUnicodeAndNewlines() {
        val pieces = listOf("a", "b", " ", "\r", "\n", "\r\n", "中", "😀", "😁")
        val random = kotlin.random.Random(42)
        repeat(500) {
            val oldText = buildRandomText(random, pieces)
            val newText = buildRandomText(random, pieces)
            val change = computeIncrementalChange(oldText, newText)
            if (oldText == newText) {
                assertNull(change)
            } else {
                assertNotNull(change)
                assertEquals(
                    "edit mismatch for ${escape(oldText)} -> ${escape(newText)}",
                    newText,
                    applyChange(oldText, change!!)
                )
            }
        }
    }

    private fun buildRandomText(random: kotlin.random.Random, pieces: List<String>): String {
        val count = random.nextInt(0, 9)
        return buildString {
            repeat(count) { append(pieces[random.nextInt(pieces.size)]) }
        }
    }

    @Test
    fun fullDocumentChangeCoversWholeOldText() {
        val oldText = "one\r\ntwo😀"
        val newText = "different"
        val range = fullDocumentRange(oldText)
        assertEquals(LspPosition(0, 0), range.start)
        assertEquals(LspPosition(1, 5), range.end)
        assertEquals(newText, applyChange(oldText, fullDocumentChange(oldText, newText)))
    }

    private fun applyChange(text: String, change: LspContentChange): String {
        val range = change.range ?: return change.text
        val start = lspOffsetAt(text, range.start)
        val end = lspOffsetAt(text, range.end)
        return text.substring(0, start) + change.text + text.substring(end)
    }

    private fun escape(text: String): String = text.replace("\r", "\\r").replace("\n", "\\n")
}