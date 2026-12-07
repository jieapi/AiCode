package com.aicode.feature.agent.domain.mcp

import org.junit.Assert.assertEquals
import org.junit.Test

/** MCP 配置解析：远程传输方式由 `type` 字段决定，缺省为 Streamable HTTP。 */
class McpConfigParserTest {

    private fun parseSingle(json: String): McpServerConfig =
        McpConfigParser.parse(json).single()

    @Test
    fun remoteType_sse_mapsToLegacySse() {
        val server = parseSingle(
            """{"mcpServers":{"reqable":{"type":"sse","url":"http://127.0.0.1:9002/sse"}}}"""
        )

        assertEquals(McpTransportType.SSE, server.type)
    }

    @Test
    fun remoteType_caseInsensitive() {
        val server = parseSingle(
            """{"mcpServers":{"x":{"type":" SSE ","url":"http://localhost/sse"}}}"""
        )

        assertEquals(McpTransportType.SSE, server.type)
    }

    @Test
    fun remoteType_absent_defaultsToStreamableHttp() {
        val server = parseSingle(
            """{"mcpServers":{"x":{"url":"http://localhost/mcp"}}}"""
        )

        assertEquals(McpTransportType.STREAMABLE_HTTP, server.type)
    }

    @Test
    fun remoteType_unknownValue_defaultsToStreamableHttp() {
        val server = parseSingle(
            """{"mcpServers":{"x":{"type":"stdio","url":"http://localhost/mcp"}}}"""
        )

        assertEquals(McpTransportType.STREAMABLE_HTTP, server.type)
    }

    @Test
    fun stdioServer_keepsDefaultType() {
        val server = parseSingle(
            """{"mcpServers":{"x":{"command":"npx","args":["-y","server"]}}}"""
        )

        assertEquals(McpTransportType.STREAMABLE_HTTP, server.type)
        assertEquals(false, server.isSse)
    }
}
