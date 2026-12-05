package com.aicode.feature.terminal.domain

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RemoteShellInitTest {

    @Test
    fun cdFailureExitsBeforeRunningCommand() {
        assumeTrue(File("/bin/sh").canExecute())
        val script = buildRemoteShellInit(
            workspacePath = "/definitely/missing/aicode-workspace",
            command = "echo SHOULD_NOT_RUN",
            environmentPrefix = "",
            notify = true,
            exitOnFinish = true
        )
        val process = ProcessBuilder("/bin/sh", "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }

        assertEquals(1, process.waitFor())
        assertFalse(output.contains("SHOULD_NOT_RUN"))
    }

    @Test
    fun workspacePathIsQuotedAndUsedAsWorkingDirectory() {
        assumeTrue(File("/bin/sh").canExecute())
        val workspace = Files.createTempDirectory("aicode ws'quote").toFile()
        val marker = File(workspace, "marker.txt").apply { writeText("ok") }
        val script = buildRemoteShellInit(
            workspacePath = workspace.absolutePath,
            command = "cat ${marker.name}",
            environmentPrefix = "export AICODE_TEST=1; ",
            notify = true,
            exitOnFinish = true
        )

        assertTrue(script.startsWith("export AICODE_TEST=1; cd '"))
        assertTrue(script.contains("' || exit 1; cat marker.txt;"))

        val process = ProcessBuilder("/bin/sh", "-c", script)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }

        assertEquals(0, process.waitFor())
        assertTrue(output.contains("ok"))
    }

    @Test
    fun interactiveShellOnlyChangesDirectoryAfterCredentialEnvironment() {
        val script = buildRemoteShellInit(
            workspacePath = "/srv/work space",
            command = null,
            environmentPrefix = "export GIT_CONFIG_COUNT=1; ",
            notify = false,
            exitOnFinish = false
        )

        assertEquals("export GIT_CONFIG_COUNT=1; cd '/srv/work space' || exit 1\n", script)
    }
}