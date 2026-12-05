package com.aicode.feature.editor.domain.lsp

import com.aicode.feature.editor.data.lsp.LspServerChoice
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LspServerChoiceTest {

    private fun spec(
        revision: String? = "rev-1",
        languageId: String = "python",
        id: String = "demo.pyright"
    ) = LspServerSpec(
        id = id,
        name = "Pyright",
        languageId = languageId,
        extensions = setOf("py"),
        command = listOf("pyright-langserver", "--stdio"),
        settings = JsonObject(emptyMap()),
        pluginRevision = revision
    )

    private fun choice(
        workspace: WorkspaceRef = WorkspaceRef("backend", "workspace"),
        language: String = "python",
        serverId: String = "demo.pyright",
        revision: String? = "rev-1"
    ) = LspServerChoice(
        backendInstanceId = workspace.backendInstanceId,
        workspaceId = workspace.workspaceId,
        languageId = language,
        serverId = serverId,
        pluginRevision = revision
    )

    @Test
    fun matchesOnlySameCandidateLanguageAndInstallRevision() {
        val spec = spec()
        assertTrue(choice().matches(spec))
        assertFalse(choice(revision = "rev-2").matches(spec))
        assertFalse(choice(serverId = "demo.other").matches(spec))
        assertFalse(choice(language = "kotlin").matches(spec))
        assertFalse(choice(workspace = WorkspaceRef("backend", "workspace-2")).key ==
            LspServerChoice.keyOf(WorkspaceRef("backend", "workspace"), "python"))
    }

    @Test
    fun keySeparatesBackendsWorkspacesAndLanguages() {
        val base = LspServerChoice.keyOf(WorkspaceRef("backend-a", "workspace"), "python")
        assertEquals(base, LspServerChoice.keyOf(WorkspaceRef("backend-a", "workspace"), "python"))
        assertFalse(base == LspServerChoice.keyOf(WorkspaceRef("backend-b", "workspace"), "python"))
        assertFalse(base == LspServerChoice.keyOf(WorkspaceRef("backend-a", "workspace-2"), "python"))
        assertFalse(base == LspServerChoice.keyOf(WorkspaceRef("backend-a", "workspace"), "kotlin"))
        // 键里带长度前缀，避免 backend/workspace 字符串拼接歧义。
        assertEquals(
            LspServerChoice.keyOf(WorkspaceRef("a:b", "c"), "python"),
            LspServerChoice.keyOf(WorkspaceRef("a:b", "c"), "python")
        )
        assertFalse(
            LspServerChoice.keyOf(WorkspaceRef("a:b", "c"), "python") ==
                LspServerChoice.keyOf(WorkspaceRef("a", "b:c"), "python")
        )
    }

    @Test
    fun nullRevisionOnlyMatchesNullRevision() {
        assertTrue(choice(revision = null).matches(spec(revision = null)))
        assertFalse(choice(revision = null).matches(spec(revision = "rev-1")))
        assertFalse(choice(revision = "rev-1").matches(spec(revision = null)))
    }
}