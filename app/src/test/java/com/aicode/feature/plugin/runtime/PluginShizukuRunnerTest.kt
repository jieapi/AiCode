package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.shizuku.ShizukuCommandResult
import com.aicode.feature.agent.domain.shizuku.ShizukuFileTransferRunner
import com.aicode.feature.agent.domain.shizuku.ShizukuManager
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferException
import com.aicode.feature.agent.domain.shizuku.ShizukuTransferFile
import com.aicode.feature.plugin.data.PluginShizukuPermissionRepository
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginShizukuDefinition
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginShizukuRunnerTest {

    private val pluginId = "demo.shizuku"

    private data class Env(
        val runner: PluginShizukuRunner,
        val shizuku: ShizukuManager,
        val permissions: PluginShizukuPermissionRepository,
        val fileTransfer: ShizukuFileTransferRunner
    )

    private fun runner(
        active: Boolean = true,
        granted: Boolean = true,
        declared: Boolean = true,
        state: ShizukuState = ShizukuState.READY,
        result: ShizukuCommandResult = ShizukuCommandResult("ok", 0)
    ): Env {
        val plugin = mockk<InstalledPlugin> {
            every { id } returns pluginId
            every { isActive } returns active
            every { content } returns PluginContent(
                shizuku = if (declared) PluginShizukuDefinition(pluginId, "切换免打扰") else null
            )
        }
        val pluginManager = mockk<PluginManager>(relaxed = true) {
            every { plugins } returns MutableStateFlow(listOf(plugin))
            every { ensureLoaded() } just Runs
        }
        val shizukuManager = mockk<ShizukuManager>(relaxed = true)
        every { shizukuManager.state } returns MutableStateFlow(state)
        coEvery { shizukuManager.runCommand(any(), any()) } returns result
        val permissions = mockk<PluginShizukuPermissionRepository>(relaxed = true) {
            coEvery { isGranted(any()) } returns granted
        }
        val fileTransfer = mockk<ShizukuFileTransferRunner>(relaxed = true)
        coEvery { fileTransfer.run(any(), any(), any(), any()) } returns result
        return Env(
            PluginShizukuRunner(pluginManager, shizukuManager, permissions, fileTransfer),
            shizukuManager,
            permissions,
            fileTransfer
        )
    }

    @Test
    fun exec_runsAnyCommandAfterGrant() = runTest {
        val (runner, shizuku, permissions, _) = runner()

        val result = runner.exec(pluginId, "pm list packages", 30)

        assertEquals("ok", result.output)
        coVerify { permissions.isGranted(pluginId) }
        coVerify { shizuku.runCommand("pm list packages", 30_000L) }
    }

    @Test
    fun exec_returnsFullOutputWithoutTruncation() = runTest {
        val longOutput = "line\n".repeat(40_000)
        val (runner, _, _, _) = runner(result = ShizukuCommandResult(longOutput, 0))

        val result = runner.exec(pluginId, "logcat -d", 30)

        assertEquals(longOutput, result.output)
        assertFalse(result.truncated)
    }

    @Test
    fun exec_rejectsWithoutUserGrant() = runTest {
        val (runner, shizuku, _, _) = runner(granted = false)

        val error = runCatching { runner.exec(pluginId, "settings get global zen_mode", 30) }.exceptionOrNull()

        assertTrue(error is PluginShizukuException)
        assertEquals("SHIZUKU_NOT_AUTHORIZED", (error as PluginShizukuException).code)
        coVerify(exactly = 0) { shizuku.runCommand(any(), any()) }
    }

    @Test
    fun exec_rejectsWithoutDeclarationEvenWhenGranted() = runTest {
        val (runner, shizuku, _, _) = runner(declared = false)

        val error = runCatching { runner.exec(pluginId, "settings get global zen_mode", 30) }.exceptionOrNull()

        assertEquals("SHIZUKU_NOT_DECLARED", (error as PluginShizukuException).code)
        coVerify(exactly = 0) { shizuku.runCommand(any(), any()) }
    }

    @Test
    fun requireGrant_passesWhenDeclaredAndGranted() = runTest {
        val (runner, _, permissions, _) = runner()

        runner.requireGrant(pluginId)

        coVerify(exactly = 1) { permissions.isGranted(pluginId) }
    }

    @Test
    fun exec_rejectsInactivePlugin() = runTest {
        val (runner, _, _, _) = runner(active = false)

        val error = runCatching { runner.exec(pluginId, "settings get global zen_mode", 30) }.exceptionOrNull()

        assertEquals("PLUGIN_INACTIVE", (error as PluginShizukuException).code)
    }

    @Test
    fun exec_reportsNotReadyState() = runTest {
        val (runner, _, _, _) = runner(state = ShizukuState.NOT_RUNNING)

        val error = runCatching { runner.exec(pluginId, "settings get global zen_mode", 30) }.exceptionOrNull()

        assertEquals("SHIZUKU_NOT_READY", (error as PluginShizukuException).code)
    }

    @Test
    fun exec_withPushPull_delegatesToFileTransferRunner() = runTest {
        val env = runner(result = ShizukuCommandResult("transferred", 0))
        val push = listOf(ShizukuTransferFile("/tmp/a.sh", "a.sh"))
        val pull = listOf(ShizukuTransferFile("/tmp/out.txt", "out.txt"))

        val result = env.runner.exec(
            pluginId,
            "sh /data/local/tmp/aicode-shizuku/a.sh",
            30,
            push,
            pull
        )

        assertEquals("transferred", result.output)
        coVerify {
            env.fileTransfer.run("sh /data/local/tmp/aicode-shizuku/a.sh", 30_000L, push, pull)
        }
        coVerify(exactly = 0) { env.shizuku.runCommand(any(), any()) }
    }

    @Test
    fun exec_mapsInvalidTransferFileToParamInvalid() = runTest {
        val env = runner()
        coEvery { env.fileTransfer.run(any(), any(), any(), any()) } throws
            ShizukuTransferException("INVALID_FILE", "推送失败：工作区文件不存在")

        val error = runCatching {
            env.runner.exec(
                pluginId,
                "id",
                30,
                listOf(ShizukuTransferFile("/tmp/x", "x")),
                emptyList()
            )
        }.exceptionOrNull()

        assertEquals("PARAM_INVALID", (error as PluginShizukuException).code)
    }
}
