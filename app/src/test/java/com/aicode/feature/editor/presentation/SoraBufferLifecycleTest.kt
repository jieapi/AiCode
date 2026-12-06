package com.aicode.feature.editor.presentation

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.widget.CodeEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class SoraBufferLifecycleTest {
    @Test
    fun reattachingADocumentRetainsItsOwnUndoAndRedo() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val first = Content("first")
        val second = Content("second")
        first.insert(0, 5, " draft")

        CodeEditor(context).apply {
            try {
                setText(first, true, null)
                assertSame(first, text)
                assertTrue(canUndo())
            } finally {
                release()
            }
        }

        CodeEditor(context).apply {
            try {
                setText(second, true, null)
                assertSame(second, text)
                assertFalse(canUndo())
            } finally {
                release()
            }
        }
        second.insert(0, 6, " change")

        CodeEditor(context).apply {
            try {
                setText(first, true, null)
                assertSame(first, text)
                assertEquals("first draft", text.toString())
                assertTrue(canUndo())
            } finally {
                release()
            }
        }

        first.undo()
        assertEquals("first", first.toString())
        assertTrue(first.canRedo())
        first.redo()
        assertEquals("first draft", first.toString())
        assertEquals("second change", second.toString())
    }
}
