package com.aicode.feature.agent.domain.mcp

import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.tool.ToolResult
import com.aicode.feature.workspace.domain.model.Workspace
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolWorkspaceGuardTest {

    private class RecordingTransport : McpTransport {
        var requests = 0
        override suspend fun request(method: String, params: JsonObject?): JsonRpcResponse {
            requests++
            return JsonRpcResponse(
                result = buildJsonObject {
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "ok")
                        })
                    })
                }
            )
        }

        override suspend fun notify(method: String, params: JsonObject?) = Unit

        override fun close() = Unit
    }

    private val backend: ExecutionBackend = mockk(relaxed = true) {
        every { id } returns "builtin:remote-ssh"
        every { instanceId } returns "builtin:remote-ssh:test"
        every { environmentCacheKey() } returns "env"
    }

    private fun workspace(path: String): Workspace = Workspace(
        name = "proj",
        path = path,
        backendId = backend.id,
        instanceId = backend.instanceId
    )

    private fun tool(transport: RecordingTransport, workspacePath: String): McpTool {
        val client = McpClient(
            serverName = "server",
            transport = transport,
            workspacePath = workspacePath,
            backendInstanceId = backend.instanceId
        )
        return McpTool(client, McpToolDescriptor("echo"))
    }

    @Test
    fun backgroundBindingForAnotherWorkspaceFailsClosedWithoutServerCall() = runBlocking {
        val transport = RecordingTransport()
        val mcpTool = tool(transport, "/srv/a")

        val result = withContext(BackendExecutionContext.bind(backend, workspace("/srv/b"))) {
            mcpTool.execute(emptyMap())
        }

        assertTrue(result is ToolResult.Error)
        assertEquals("WORKSPACE_MISMATCH", (result as ToolResult.Error).code)
        assertEquals(0, transport.requests)
    }

    @Test
    fun backgroundBindingWithoutWorkspaceFailsClosed() = runBlocking {
        val transport = RecordingTransport()
        val mcpTool = tool(transport, "/srv/a")

        val result = withContext(BackendExecutionContext.bind(backend)) {
            mcpTool.execute(emptyMap())
        }

        assertTrue(result is ToolResult.Error)
        assertEquals(0, transport.requests)
    }

    @Test
    fun matchingBoundWorkspaceAndBackendCanCallServer() = runBlocking {
        val transport = RecordingTransport()
        val mcpTool = tool(transport, "/srv/a")

        val result = withContext(BackendExecutionContext.bind(backend, workspace("/srv/a"))) {
            mcpTool.execute(emptyMap())
        }

        assertTrue(result is ToolResult.Success)
        assertEquals(1, transport.requests)
    }
}