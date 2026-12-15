package com.aicode.feature.editor.data.lsp

import android.content.Context
import com.aicode.feature.agent.domain.container.CommandResult
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.plugin.runtime.PluginTerminalPoll
import com.aicode.feature.plugin.runtime.PluginTerminalRunner
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.settings.data.repository.ExecutionMode
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageServerInstallerTest {

    /** 文案资源替身：普通文案返回 "resource"，带参数的文案回显参数，便于断言退出码与输出尾行。 */
    private fun appContext(): Context = mockk {
        every { getString(any()) } returns "resource"
        every { getString(any(), *anyVararg()) } answers {
            "resource:" + secondArg<Array<Any?>>().joinToString(" ") { it.toString() }
        }
    }

    private fun installer(
        engine: LinuxContainerEngine,
        installed: Boolean = true,
        terminal: PluginTerminalRunner = mockk(relaxed = true),
        settings: ContainerSettingsRepository = mockk(relaxed = true)
    ): LanguageServerInstaller {
        val containerInstaller = mockk<ContainerInstaller>(relaxed = true)
        every { containerInstaller.isInstalledFor(any()) } returns installed
        return LanguageServerInstaller(
            engine = engine,
            containerInstaller = containerInstaller,
            terminalRunner = terminal,
            containerSettingsRepository = settings,
            executionModeHolder = ExecutionModeHolder(),
            appContext = appContext()
        )
    }

    @Test
    fun `quotes every argument and uses the lsp path`() = runTest {
        val engine = mockk<LinuxContainerEngine>()
        val command = slot<String>()
        coEvery {
            engine.runCommandSyncWithExit(capture(command), null, any())
        } returns CommandResult("", 0)

        val result = installer(engine).install(
            listOf("npm", "install", "-g", "it's"),
            ContainerProfile.BUILTIN_ALPINE
        )

        assertTrue(result.success)
        assertTrue(command.captured.startsWith("PATH=/root/go/bin:"))
        assertTrue(command.captured.contains("'npm' 'install' '-g' 'it'\\''s'"))
    }

    @Test
    fun `reports exit code and output tail`() = runTest {
        val engine = mockk<LinuxContainerEngine>()
        coEvery {
            engine.runCommandSyncWithExit(any(), null, any())
        } returns CommandResult("line-1\nline-2", 127)

        val result = installer(engine).install(
            listOf("go", "install", "example.com/tool@latest"),
            ContainerProfile.BUILTIN_ALPINE
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().contains("resource:127"))
        assertTrue(result.message.orEmpty().contains("line-2"))
    }

    @Test
    fun `rejects non local proot profiles without running commands`() = runTest {
        val engine = mockk<LinuxContainerEngine>(relaxed = true)
        val remote = ContainerProfile.BUILTIN_ALPINE.copy(mode = ExecutionMode.REMOTE_SSH)

        val result = installer(engine).install(listOf("npm", "install", "-g", "x"), remote)

        assertFalse(result.success)
        coVerify(exactly = 0) { engine.runCommandSyncWithExit(any(), any(), any()) }
    }

    @Test
    fun `plugin install uses plugin terminal and keeps state`() = runBlocking {
        val terminal = mockk<PluginTerminalRunner>()
        coEvery { terminal.start(any(), any(), any()) } returns "tab-1"
        coEvery { terminal.poll(any(), any(), any()) } returns
            PluginTerminalPoll(output = "", offset = 0, state = "finished", exitCode = 0, truncated = false)
        coEvery { terminal.close(any(), any()) } returns true
        val settings = mockk<ContainerSettingsRepository>()
        coEvery { settings.resolveRuntimeProfile(false) } returns ContainerProfile.BUILTIN_ALPINE

        val installer = installer(
            engine = mockk(relaxed = true),
            terminal = terminal,
            settings = settings
        )
        installer.start("demo:server", "demo", listOf("npm", "install", "-g", "x"), "X")

        val state = withTimeout(5_000) {
            installer.states.first { it["demo:server"]?.running == false }
        }
        assertTrue(state.getValue("demo:server").ready == true)
        coVerify {
            terminal.start(
                "demo",
                match { it.contains("'npm' 'install' '-g' 'x'") },
                "X"
            )
        }
        coVerify { terminal.close("demo", "tab-1") }
    }

    @Test
    fun `rejects not ready container`() = runTest {
        val engine = mockk<LinuxContainerEngine>(relaxed = true)

        val result = installer(engine, installed = false).install(
            listOf("npm", "install", "-g", "x"),
            ContainerProfile.BUILTIN_ALPINE
        )

        assertFalse(result.success)
        assertTrue(result.message.orEmpty().isNotEmpty())
        coVerify(exactly = 0) { engine.runCommandSyncWithExit(any(), any(), any()) }
    }
}
