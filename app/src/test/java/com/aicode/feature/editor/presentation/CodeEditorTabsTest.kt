package com.aicode.feature.editor.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeEditorTabsTest {

    @Test
    fun normalizeRequestedPath_mapsWorkspaceAliases() {
        val workspace = "/data/user/0/com.aicode/files/projects/demo"
        val expected = "~/workspace/src/Main.kt"

        assertEquals(expected, normalizeEditorRequestedPath("src/Main.kt", workspace))
        assertEquals(expected, normalizeEditorRequestedPath("~/workspace/src/Main.kt", workspace))
        assertEquals(expected, normalizeEditorRequestedPath("$workspace/src/Main.kt", workspace))
    }

    @Test
    fun normalizeRequestedPath_leavesFileSystemTraversalToTheBackend() {
        val workspace = "/data/user/0/com.aicode/files/projects/demo"
        assertEquals("~/workspace", normalizeEditorRequestedPath(workspace, workspace))
        assertEquals("~/workspace/link/../a.kt", normalizeEditorRequestedPath("link/../a.kt", workspace))
        assertEquals("~/workspace/src\\Main.kt", normalizeEditorRequestedPath("src\\Main.kt", workspace))
    }

    @Test
    fun normalizeRequestedPath_keepsPathsOutsideWorkspaceAbsolute() {
        assertEquals(
            "/storage/emulated/0/Download/a.txt",
            normalizeEditorRequestedPath("/storage/emulated/0/Download/a.txt", "/w")
        )
        assertEquals(
            "/mnt/.aicode-local-fs/storage/emulated/0/a.txt",
            normalizeEditorRequestedPath("/mnt/.aicode-local-fs/storage/emulated/0/a.txt", "/w")
        )
        val remoteWorkspace = "/home/user/project"
        assertEquals(
            "~/workspace/app/Main.kt",
            normalizeEditorRequestedPath("$remoteWorkspace/app/Main.kt", remoteWorkspace)
        )
        assertEquals(
            "/etc/hosts",
            normalizeEditorRequestedPath("/etc/hosts", remoteWorkspace)
        )
    }

    @Test
    fun workspaceScopedPath_onlyMatchesContainerWorkspacePrefix() {
        assertTrue(isWorkspaceScopedPath("~/workspace"))
        assertTrue(isWorkspaceScopedPath("~/workspace/a.kt"))
        assertFalse(isWorkspaceScopedPath("~/workspace2/a.kt"))
        assertFalse(isWorkspaceScopedPath("/root/workspace/a.kt"))
        assertFalse(isWorkspaceScopedPath("/etc/hosts"))
    }

    @Test
    fun closingTabNeighbor_prefersLeftThenRightThenNull() {
        val tabs = listOf("a", "b", "c")
        assertEquals("a", closingTabNeighborId(tabs, "b"))
        assertEquals("b", closingTabNeighborId(tabs, "c"))
        assertEquals("b", closingTabNeighborId(tabs, "a"))
        assertNull(closingTabNeighborId(listOf("a"), "a"))
        assertNull(closingTabNeighborId(tabs, "missing"))
    }
}