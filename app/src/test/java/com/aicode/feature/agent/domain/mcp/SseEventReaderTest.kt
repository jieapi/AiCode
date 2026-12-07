package com.aicode.feature.agent.domain.mcp

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

/**
 * SSE 事件读取与 Streamable HTTP 响应选取。
 *
 * 回归重点：部分服务端（如 Reqable）会在真正响应前先发一条 `data` 为空的保活事件，
 * 旧实现直接取首条 data 会拿到空串并导致「响应 JSON 解析失败」。
 */
class SseEventReaderTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun reader(raw: String) = BufferedReader(StringReader(raw))

    @Test
    fun readSseEvent_multilineData_joinedWithNewline() {
        val event = readSseEvent(
            reader("event: message\ndata: line1\ndata: line2\n\n")
        )

        assertEquals(SseEvent("message", "line1\nline2"), event)
    }

    @Test
    fun readSseEvent_ignoresCommentsAndIdFields() {
        val event = readSseEvent(
            reader(": keep-alive\nid: 3\ndata: payload\n\n")
        )

        assertEquals(SseEvent(null, "payload"), event)
    }

    @Test
    fun readSseEvent_eofWithoutTrailingBlankLine_returnsPendingEvent() {
        val event = readSseEvent(reader("event: message\ndata: tail"))

        assertEquals(SseEvent("message", "tail"), event)
    }

    @Test
    fun readSseEvent_eofWithNothing_returnsNull() {
        assertNull(readSseEvent(reader("")))
    }

    @Test
    fun readJsonRpcSseResponse_skipsEmptyKeepAliveEvent() {
        val raw = "id: 1\ndata:\n\nevent: message\nid: 2\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}\n\n"

        val payload = readJsonRpcSseResponse(reader(raw), json)

        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}", payload)
    }

    @Test
    fun readJsonRpcSseResponse_skipsServerNotification() {
        val raw = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n" +
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"ok\":true}}\n\n"

        val payload = readJsonRpcSseResponse(reader(raw), json)

        assertEquals("{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{\"ok\":true}}", payload)
    }

    @Test
    fun readJsonRpcSseResponse_nonJsonData_skipped() {
        val raw = "event: ping\ndata: hello\n\nevent: message\ndata: {\"id\":9,\"result\":{}}\n\n"

        val payload = readJsonRpcSseResponse(reader(raw), json)

        assertEquals("{\"id\":9,\"result\":{}}", payload)
    }

    @Test
    fun readJsonRpcSseResponse_noResponse_returnsNull() {
        assertNull(readJsonRpcSseResponse(reader("id: 1\ndata:\n\n"), json))
    }
}
