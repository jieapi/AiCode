package com.aicode.feature.plugin.runtime

import io.mockk.mockk
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginDevCommandRunnerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val runner = PluginDevCommandRunner(
        installer = mockk(),
        engine = mockk(),
        terminalProvider = mockk(),
        executionModeHolder = mockk(),
        appContext = mockk()
    )

    @Test
    fun buildIsRequiredOnlyWhenPackageJsonDeclaresBuildScript() {
        val dir = tmp.newFolder("project")
        assertFalse(runner.needsBuild(dir))

        File(dir, "package.json").writeText("{\"name\":\"demo\",\"private\":true}")
        assertFalse(runner.needsBuild(dir))

        File(dir, "package.json").writeText("{\"name\":\"demo\",\"scripts\":{\"watch\":\"node build.mjs --watch\"}}")
        assertFalse(runner.needsBuild(dir))

        File(dir, "package.json").writeText("{\"name\":\"demo\",\"scripts\":{\"build\":\"node build.mjs\"}}")
        assertTrue(runner.needsBuild(dir))

        File(dir, "package.json").writeText("{not json")
        assertFalse(runner.needsBuild(dir))
    }
}
