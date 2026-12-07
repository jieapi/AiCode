package com.aicode.feature.editor.domain.lsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LspModelsTest {

    @Test
    fun serverSpecMatchesExtensionsCaseInsensitivelyAndFilenamesExactly() {
        val spec = LspServerSpec(
            id = "demo.python:ty",
            name = "Ty",
            languageId = "python",
            extensions = setOf("py", "pyi"),
            filenames = setOf("Dockerfile"),
            command = listOf("ty", "server")
        )

        assertTrue(spec.matches("/workspace/main.py"))
        assertTrue(spec.matches("C:\\workspace\\MAIN.PYI"))
        assertTrue(spec.matches("/workspace/Dockerfile"))
        assertFalse(spec.matches("/workspace/dockerfile"))
        assertFalse(spec.matches("/workspace/main.py.bak"))
        assertFalse(spec.matches("/workspace/.py"))
        assertFalse(spec.matches("/workspace/no-extension"))
    }

    @Test
    fun defaultsRemainBoundedToStaticConfiguration() {
        val spec = LspServerSpec(
            id = "plugin:server",
            name = "Plugin Server",
            languageId = "kotlin",
            extensions = setOf("kt"),
            command = listOf("server"),
            pluginRevision = "1.0.0"
        )
        assertTrue(spec.settings.isEmpty())
        assertTrue(spec.filenames.isEmpty())
        assertFalse(spec.matches(""))
    }
}