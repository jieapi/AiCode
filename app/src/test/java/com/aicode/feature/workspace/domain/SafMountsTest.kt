package com.aicode.feature.workspace.domain

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafMountsTest {

    private val registered = mutableListOf<String>()

    @After
    fun cleanup() {
        registered.forEach(SafMounts::unregister)
        registered.clear()
    }

    private fun register(rootPath: String, treeUri: String) {
        SafMounts.register(rootPath, treeUri)
        registered += rootPath
    }

    @Test
    fun resolve_matchesRootAndChildPaths() {
        register("/.aicode-saf/Download", "content://docs/tree/primary%3ADownload")
        assertEquals(
            "/.aicode-saf/Download" to "content://docs/tree/primary%3ADownload",
            SafMounts.resolve("/.aicode-saf/Download")
        )
        assertEquals(
            "/.aicode-saf/Download" to "content://docs/tree/primary%3ADownload",
            SafMounts.resolve("/.aicode-saf/Download/a.txt")
        )
        assertTrue(SafMounts.isSafPath("/.aicode-saf/Download/sub"))
        assertFalse(SafMounts.isSafPath("/.aicode-saf/Other"))
        assertNull(SafMounts.resolve("/mnt/Download"))
    }

    @Test
    fun resolve_longestRootPathWins() {
        register("/.aicode-saf/Docs", "content://docs/tree/a")
        register("/.aicode-saf/Docs/sub", "content://docs/tree/b")
        assertEquals("content://docs/tree/b", SafMounts.resolve("/.aicode-saf/Docs/sub/x")?.second)
        assertEquals("content://docs/tree/a", SafMounts.resolve("/.aicode-saf/Docs/x")?.second)
    }

    @Test
    fun allocateRootPath_dedupesSameDisplayName() {
        assertEquals("/.aicode-saf/Download", SafMounts.allocateRootPath("Download"))
        register("/.aicode-saf/Download", "content://docs/tree/a")
        assertEquals("/.aicode-saf/Download-2", SafMounts.allocateRootPath("Download"))
        assertEquals("/.aicode-saf/a_b", SafMounts.allocateRootPath("a:b"))
    }
}
