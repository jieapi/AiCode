package com.aicode.feature.plugin.domain

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginDevSourceFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun ignoredDirectoriesArePrunedNotFiltered() {
        val dir = tmp.newFolder("project")
        File(dir, "src").mkdirs()
        File(dir, "src/index.ts").writeText("export {}")
        File(dir, "node_modules/pkg").mkdirs()
        File(dir, "node_modules/pkg/index.js").writeText("module.exports = {}")
        File(dir, "dist").mkdirs()
        File(dir, "dist/main.js").writeText("built")
        File(dir, "build").mkdirs()
        File(dir, "build/x.js").writeText("built")

        val names = PluginDevSourceFiles.of(dir).map { it.relativeTo(dir).invariantSeparatorsPath }.toSet()
        assertEquals(setOf("src/index.ts"), names)
    }

    @Test
    fun lastModifiedSkipsBuildOutput() {
        val dir = tmp.newFolder("project")
        val source = File(dir, "index.ts").apply { writeText("export {}") }
        File(dir, "dist").mkdirs()
        File(dir, "dist/main.js").writeText("built")
        File(dir, "dist/main.js").setLastModified(source.lastModified() + 100_000)

        assertEquals(source.lastModified(), PluginDevSourceFiles.lastModified(dir))
    }

    @Test
    fun lastModifiedOfMissingDirectoryIsZero() {
        assertEquals(0L, PluginDevSourceFiles.lastModified(File(tmp.root, "missing")))
    }

    @Test
    fun fingerprintIgnoresBuildOutputAndDependencies() {
        val dir = tmp.newFolder("project")
        File(dir, "src").mkdirs()
        File(dir, "src/index.ts").writeText("export {}")
        val before = PluginDevSourceFiles.fingerprint(dir)

        File(dir, "dist").mkdirs()
        File(dir, "dist/main.js").writeText("built")
        File(dir, "node_modules/pkg").mkdirs()
        File(dir, "node_modules/pkg/index.js").writeText("dep")
        assertEquals(before, PluginDevSourceFiles.fingerprint(dir))

        File(dir, "src/index.ts").writeText("export const x = 1")
        assertNotEquals(before, PluginDevSourceFiles.fingerprint(dir))
    }

    @Test
    fun missingDependencyCommandSkipsProjectWithoutDependencyDeclarations() {
        val dir = tmp.newFolder("project")
        assertNull(PluginDevSourceFiles.missingDependencyCommand(dir, null))

        File(dir, "package.json").writeText("{\"name\":\"demo\",\"private\":true}")
        assertNull(PluginDevSourceFiles.missingDependencyCommand(dir, null))
    }

    @Test
    fun missingDependencyCommandAsksForNpmInstallWhenModulesMissing() {
        val dir = tmp.newFolder("project")
        File(dir, "package.json").writeText(
            "{\"name\":\"demo\",\"devDependencies\":{\"vite\":\"^5.0.0\"}}"
        )
        assertEquals("npm install", PluginDevSourceFiles.missingDependencyCommand(dir, null))

        File(dir, "node_modules").mkdirs()
        assertNull(PluginDevSourceFiles.missingDependencyCommand(dir, null))
    }

    @Test
    fun missingDependencyCommandUsesManifestRequirementFileForPip() {
        val dir = tmp.newFolder("project")
        val pip = PluginDependencyRef(tool = "pip", file = "requirements.txt")
        assertEquals(
            "python3 -m venv .venv && .venv/bin/pip install -r requirements.txt",
            PluginDevSourceFiles.missingDependencyCommand(dir, pip)
        )

        File(dir, ".venv/bin").mkdirs()
        File(dir, ".venv/bin/python").writeText("")
        assertNull(PluginDevSourceFiles.missingDependencyCommand(dir, pip))
    }

    @Test
    fun missingDependencyCommandIgnoresNpmWhenManifestDeclaresPip() {
        val dir = tmp.newFolder("project")
        File(dir, "package.json").writeText("{\"dependencies\":{\"vue\":\"^3.0.0\"}}")
        File(dir, ".venv/bin").mkdirs()
        File(dir, ".venv/bin/python").writeText("")
        assertNull(PluginDevSourceFiles.missingDependencyCommand(dir, PluginDependencyRef(tool = "pip", file = "")))
    }

    @Test
    fun ignoredNamesCoverCommonBuildAndDependencyDirectories() {
        for (name in listOf("node_modules", ".venv", "dist", "build", "__pycache__", ".git")) {
            assertTrue(name, name in PluginDevSourceFiles.IGNORED_DIR_NAMES)
        }
        assertFalse("src" in PluginDevSourceFiles.IGNORED_DIR_NAMES)
    }
}
