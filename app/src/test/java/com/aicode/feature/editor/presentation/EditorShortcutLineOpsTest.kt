package com.aicode.feature.editor.presentation

import io.github.rosemoe.sora.text.Content
import org.junit.Assert.assertEquals
import org.junit.Test

class EditorShortcutLineOpsTest {

    @Test
    fun deleteMiddleLineRemovesLineAndNewline() {
        val content = Content("a\nb\nc")

        assertEquals(1, deleteLineAt(content, 1))
        assertEquals("a\nc", content.toString())
    }

    @Test
    fun deleteLastLineRemovesPreviousNewline() {
        val content = Content("a\nb\nc")

        assertEquals(1, deleteLineAt(content, 2))
        assertEquals("a\nb", content.toString())
    }

    @Test
    fun deleteOnlyLineLeavesEmptyContent() {
        val content = Content("abc")

        assertEquals(0, deleteLineAt(content, 0))
        assertEquals("", content.toString())
    }

    @Test
    fun clearLineKeepsLineBreak() {
        val content = Content("a\nb\nc")

        assertEquals(1, clearLineAt(content, 1))
        assertEquals("a\n\nc", content.toString())
    }
}
