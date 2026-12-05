package com.aicode.feature.editor.domain.lsp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class LspProtocolTest {

    @Test
    fun frameReaderHandlesSplitAndCoalescedFrames() {
        val first = """{"jsonrpc":"2.0","id":1,"result":null}"""
        val second = """{"jsonrpc":"2.0","method":"window/logMessage","params":{"type":3,"message":"hé😀"}}"""
        val bytes = frame(first) + frame(second)

        val reader = LspFrameReader(ChunkedInputStream(bytes, 3))
        assertArrayEquals(first.toByteArray(Charsets.UTF_8), reader.readFrame())
        assertArrayEquals(second.toByteArray(Charsets.UTF_8), reader.readFrame())
        assertNull(reader.readFrame())
    }

    @Test
    fun frameReaderAcceptsExtraHeadersAndLfOnlySeparator() {
        val body = """{"jsonrpc":"2.0","id":7,"result":true}"""
        val raw = "Content-Type: application/vscode-jsonrpc; charset=utf-8\n" +
            "Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\n\n$body"
        val reader = LspFrameReader(ByteArrayInputStream(raw.toByteArray(Charsets.US_ASCII)))
        assertEquals(body, decodeLspBody(reader.readFrame()!!))
    }

    @Test
    fun frameReaderRejectsMalformedHeadersAndTruncatedBodies() {
        assertThrowsProtocol("Content-Length: nope\r\n\r\n")
        assertThrowsProtocol("Content-Length: -1\r\n\r\n")
        assertThrowsProtocol("Content-Type: text/plain\r\n\r\n{}")
        assertThrowsProtocol("Content-Length: ${LSP_MAX_CONTENT_LENGTH + 1}\r\n\r\n")

        val truncated = LspFrameReader(ByteArrayInputStream("Content-Length: 10\r\n\r\n{}".toByteArray()))
        try {
            truncated.readFrame()
            throw AssertionError("expected EOFException")
        } catch (_: EOFException) {
            // expected
        }
    }

    @Test
    fun frameReaderRejectsInvalidUtf8() {
        val body = byteArrayOf(0x7b, 0x22, 0xc3.toByte(), 0x28, 0x22, 0x7d)
        val raw = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII) + body
        val reader = LspFrameReader(ByteArrayInputStream(raw))
        try {
            decodeLspBody(reader.readFrame()!!)
            throw AssertionError("expected LspProtocolException")
        } catch (e: LspProtocolException) {
            assertTrue(e.message!!.contains("UTF-8"))
        }
    }

    @Test
    fun frameWriterUsesUtf8ByteLength() {
        val message = buildJsonObjectForTest("中文😀")
        val output = ByteArrayOutputStream()
        writeLspFrame(output, message)
        val bytes = output.toByteArray()
        val separator = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val separatorIndex = bytes.indexOfSubArray(separator)
        assertTrue(separatorIndex > 0)
        val header = String(bytes, 0, separatorIndex, Charsets.US_ASCII)
        val body = bytes.copyOfRange(separatorIndex + separator.size, bytes.size)
        val declared = header.substringAfter("Content-Length: ").trim().toInt()
        assertEquals(body.size, declared)
        assertEquals("""{"text":"中文😀"}""".toByteArray(Charsets.UTF_8).size, declared)
        assertEquals(message, decodeLspMessage(body))
    }

    private fun assertThrowsProtocol(raw: String) {
        try {
            LspFrameReader(ByteArrayInputStream(raw.toByteArray(Charsets.US_ASCII))).readFrame()
            throw AssertionError("expected LspProtocolException")
        } catch (_: LspProtocolException) {
            // expected
        }
    }

    private fun frame(body: String): ByteArray {
        val encoded = body.toByteArray(Charsets.UTF_8)
        return "Content-Length: ${encoded.size}\r\n\r\n".toByteArray(Charsets.US_ASCII) + encoded
    }

    private fun buildJsonObjectForTest(text: String): kotlinx.serialization.json.JsonObject =
        buildJsonObject { put("text", text) }

    private fun ByteArray.indexOfSubArray(needle: ByteArray): Int {
        if (needle.isEmpty()) return 0
        for (index in 0..(size - needle.size)) {
            var matched = true
            for (offset in needle.indices) {
                if (this[index + offset] != needle[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return index
        }
        return -1
    }

    private class ChunkedInputStream(
        private val bytes: ByteArray,
        private val chunkSize: Int
    ) : InputStream() {
        private var index = 0

        override fun read(): Int {
            if (index >= bytes.size) return -1
            return bytes[index++].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (index >= bytes.size) return -1
            val count = minOf(length, chunkSize, bytes.size - index)
            bytes.copyInto(buffer, offset, index, index + count)
            index += count
            return count
        }
    }
}