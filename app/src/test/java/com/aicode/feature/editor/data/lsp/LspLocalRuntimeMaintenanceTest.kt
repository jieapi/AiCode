package com.aicode.feature.editor.data.lsp

import android.content.Context
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LspLocalRuntimeMaintenanceTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `maintenance rejects new starts and advances generation`() = runTest {
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns temp.newFolder("files")
        val runtime = LspLocalRuntime(
            context = context,
            containerInstaller = mockk<ContainerInstaller>(relaxed = true),
            engine = mockk<LinuxContainerEngine>(relaxed = true),
            serverInstaller = mockk(relaxed = true)
        )
        val before = runtime.maintenanceGeneration.value

        runtime.withMaintenance {
            assertTrue(runtime.maintenanceGeneration.value > before)
            val error = runCatching {
                runtime.start(
                    profile = ContainerProfile.BUILTIN_ALPINE,
                    projectPath = temp.newFolder("workspace").absolutePath,
                    spec = LspServerSpec(
                        id = "demo.python:ty",
                        name = "ty",
                        languageId = "python",
                        extensions = setOf("py"),
                        command = listOf("ty", "server")
                    )
                )
            }.exceptionOrNull()
            assertTrue(error is LspRuntimeException)
            assertEquals(LspRuntimeFailure.FAILED, (error as LspRuntimeException).reason)
        }
    }
}