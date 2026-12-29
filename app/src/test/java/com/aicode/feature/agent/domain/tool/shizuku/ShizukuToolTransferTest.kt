package com.aicode.feature.agent.domain.tool.shizuku

import com.aicode.feature.agent.domain.shizuku.ShizukuCommandResult
import com.aicode.feature.agent.domain.shizuku.ShizukuFileTransferRunner
import com.aicode.feature.agent.domain.shizuku.ShizukuManager
import com.aicode.feature.agent.domain.shizuku.ShizukuState
import com.aicode.feature.agent.domain.shizuku.StagingChannel
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.testutil.TestFileAccessProvider
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** `Shizuku` 工具的 push / pull 工作区文件搬运。 */
class ShizukuToolTransferTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val fileAccess = TestFileAccessProvider()

    private fun tool(manager: ShizukuManager) =
        ShizukuTool(manager, fileAccess, ShizukuFileTransferRunner(manager, fileAccess))

    private fun manager(
        state: ShizukuState = ShizukuState.READY,
        output: String = "ok"
    ): ShizukuManager {
        val manager = mockk<ShizukuManager>(relaxed = true)
        every { manager.state } returns MutableStateFlow(state)
        coEvery { manager.stagingChannel() } returns StagingChannel.USER_SERVICE
        coEvery { manager.runCommand(any(), any()) } returns ShizukuCommandResult(output, 0)
        coEvery { manager.removeStagingFile(any(), any()) } just Runs
        return manager
    }

    private fun args(vararg pairs: Pair<String, JsonElement>): Map<String, JsonElement> = mapOf(*pairs)

    private fun transfer(path: String, name: String? = null): JsonElement = JsonObject(
        buildMap {
            put("path", JsonPrimitive(path))
            if (name != null) put("name", JsonPrimitive(name))
        }
    )

    @Test
    fun pushThenPull_roundTripsThroughHostStaging() = runTest {
        val src = tmp.newFile("script.sh").apply { writeText("echo hi") }
        val dst = File(tmp.root, "out/result.txt")
        val pushed = slot<ByteArray>()
        val manager = manager(output = "done")
        coEvery { manager.putStagingFile("script.sh", capture(pushed), StagingChannel.USER_SERVICE) } just Runs
        coEvery { manager.fetchStagingFile("result.txt", StagingChannel.USER_SERVICE) } returns "result".toByteArray()

        val result = tool(manager).execute(
            args(
                "command" to JsonPrimitive("sh /data/local/tmp/aicode-shizuku/script.sh"),
                "push" to JsonArray(listOf(transfer(src.absolutePath))),
                "pull" to JsonArray(listOf(transfer(dst.absolutePath, "result.txt")))
            )
        )

        assertTrue(result is ToolResult.Success)
        assertEquals("echo hi", pushed.captured.decodeToString())
        assertEquals("result", dst.readText())
        val output = ((result as ToolResult.Success).data as JsonPrimitive).content
        assertTrue(output.contains("已推送："))
        assertTrue(output.contains("已拉回："))
        assertTrue(output.endsWith("done"))
        coVerify { manager.removeStagingFile("script.sh", StagingChannel.USER_SERVICE) }
        coVerify { manager.removeStagingFile("result.txt", StagingChannel.USER_SERVICE) }
    }

    @Test
    fun pushWithPathSeparatorInName_isRejectedBeforeTransfer() = runTest {
        val manager = manager()

        val result = tool(manager).execute(
            args(
                "command" to JsonPrimitive("id"),
                "push" to JsonArray(listOf(transfer("/tmp/x", "../escape")))
            )
        )

        val error = result as ToolResult.Error
        assertEquals("INVALID_ARGS", error.code)
        coVerify(exactly = 0) { manager.putStagingFile(any(), any(), any()) }
        coVerify(exactly = 0) { manager.runCommand(any(), any()) }
    }

    @Test
    fun pushMissingWorkspaceFile_isRejectedBeforeTransfer() = runTest {
        val manager = manager()

        val result = tool(manager).execute(
            args(
                "command" to JsonPrimitive("id"),
                "push" to JsonArray(listOf(transfer(File(tmp.root, "missing.sh").absolutePath)))
            )
        )

        val error = result as ToolResult.Error
        assertEquals("INVALID_FILE", error.code)
        coVerify(exactly = 0) { manager.putStagingFile(any(), any(), any()) }
        coVerify(exactly = 0) { manager.runCommand(any(), any()) }
    }

    @Test
    fun notReady_returnsNotReadyError() = runTest {
        val manager = manager(state = ShizukuState.NOT_RUNNING)

        val result = tool(manager).execute(args("command" to JsonPrimitive("id")))

        assertEquals("SHIZUKU_NOT_READY", (result as ToolResult.Error).code)
    }

    @Test
    fun pullFailure_returnsErrorAndKeepsHostFile() = runTest {
        val manager = manager()
        coEvery { manager.fetchStagingFile("missing.txt", StagingChannel.USER_SERVICE) } throws
            IOException("宿主文件不存在：missing.txt")
        val dst = File(tmp.root, "dst.txt")

        val result = tool(manager).execute(
            args(
                "command" to JsonPrimitive("true"),
                "pull" to JsonArray(listOf(transfer(dst.absolutePath, "missing.txt")))
            )
        )

        val error = result as ToolResult.Error
        assertEquals("SHIZUKU_TRANSFER_FAILED", error.code)
        assertTrue(error.message.contains("命令已执行"))
        coVerify(exactly = 0) { manager.removeStagingFile("missing.txt", any()) }
    }

    @Test
    fun remoteProcessChannel_keepsCommandPathAndTransfersThroughStaging() = runTest {
        val src = tmp.newFile("run.sh").apply { writeText("echo hi") }
        val dst = File(tmp.root, "out.txt")
        val manager = manager(output = "done")
        val command = "sh /data/local/tmp/aicode-shizuku/run.sh > /data/local/tmp/aicode-shizuku/out.txt"
        coEvery { manager.stagingChannel() } returns StagingChannel.REMOTE_PROCESS
        coEvery { manager.putStagingFile("run.sh", any(), StagingChannel.REMOTE_PROCESS) } just Runs
        coEvery { manager.fetchStagingFile("out.txt", StagingChannel.REMOTE_PROCESS) } returns "out".toByteArray()

        val result = tool(manager).execute(
            args(
                "command" to JsonPrimitive(command),
                "push" to JsonArray(listOf(transfer(src.absolutePath, "run.sh"))),
                "pull" to JsonArray(listOf(transfer(dst.absolutePath, "out.txt")))
            )
        )

        assertTrue(result is ToolResult.Success)
        assertEquals("out", dst.readText())
        coVerify { manager.runCommand(command, any()) }
        coVerify { manager.removeStagingFile("run.sh", StagingChannel.REMOTE_PROCESS) }
        coVerify { manager.removeStagingFile("out.txt", StagingChannel.REMOTE_PROCESS) }
    }

    @Test
    fun permissionRequest_listsTransfers() = runTest {
        val push = transfer("/tmp/a.sh", "a.sh")
        val pull = transfer("/tmp/out.txt", "out.txt")
        val request = tool(manager()).buildPermissionRequest(
            callId = "call-1",
            args = args(
                "command" to JsonPrimitive("id"),
                "push" to JsonArray(listOf(push)),
                "pull" to JsonArray(listOf(pull))
            ),
            argsPreview = "{}"
        )

        assertNotNull(request)
        assertTrue(request.details.contains("/tmp/a.sh → /data/local/tmp/aicode-shizuku/a.sh"))
        assertTrue(request.details.contains("/data/local/tmp/aicode-shizuku/out.txt → /tmp/out.txt"))
    }
}
