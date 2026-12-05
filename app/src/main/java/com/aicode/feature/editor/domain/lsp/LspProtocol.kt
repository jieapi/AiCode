package com.aicode.feature.editor.domain.lsp

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

internal const val LSP_MAX_CONTENT_LENGTH = 8 * 1024 * 1024
internal const val LSP_MAX_HEADER_BYTES = 16 * 1024
private const val MAX_HEADER_LINE_BYTES = 8 * 1024

internal val LSP_JSON = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    isLenient = false
}

internal class LspProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * LSP 3.17 的 `Content-Length` 分帧读取器。
 *
 * [InputStream] 可以返回任意切分的字节块；本类只在得到完整 body 后返回。
 * 在帧边界处的干净 EOF 返回 null，半帧 EOF 抛 [EOFException]。
 */
internal class LspFrameReader(private val input: InputStream) {

    private val headerLineBuffer = ByteArray(MAX_HEADER_LINE_BYTES)

    fun readFrame(): ByteArray? {
        var contentLength: Int? = null
        var headerBytes = 0
        var firstLine = true

        while (true) {
            val line = readHeaderLine() ?: run {
                if (firstLine) return null
                throw EOFException("LSP 头部在读完前遇到 EOF")
            }
            firstLine = false
            headerBytes += line.size + 2
            if (headerBytes > LSP_MAX_HEADER_BYTES) {
                throw LspProtocolException("LSP 头部超过 $LSP_MAX_HEADER_BYTES 字节")
            }
            if (line.isEmpty()) break

            val text = line.toString(Charsets.US_ASCII)
            val colon = text.indexOf(':')
            if (colon <= 0) throw LspProtocolException("LSP 头部格式非法: $text")
            val name = text.substring(0, colon).trim()
            val value = text.substring(colon + 1).trim()
            if (name.equals("Content-Length", ignoreCase = true)) {
                if (contentLength != null) throw LspProtocolException("LSP 响应包含重复的 Content-Length")
                contentLength = value.toIntOrNull()?.takeIf { it >= 0 }
                    ?: throw LspProtocolException("LSP Content-Length 非法: $value")
            }
        }

        val length = contentLength ?: throw LspProtocolException("LSP 响应缺少 Content-Length")
        if (length > LSP_MAX_CONTENT_LENGTH) {
            throw LspProtocolException("LSP 响应体超过 $LSP_MAX_CONTENT_LENGTH 字节")
        }
        return readFully(length)
    }

    private fun readHeaderLine(): ByteArray? {
        val buffer = headerLineBuffer
        var size = 0
        while (true) {
            val byte = input.read()
            if (byte == -1) {
                if (size == 0) return null
                throw EOFException("LSP 头部行被截断")
            }
            if (byte == '\n'.code) {
                if (size > 0 && buffer[size - 1] == '\r'.code.toByte()) size--
                return buffer.copyOf(size)
            }
            if (size == buffer.size) throw LspProtocolException("LSP 头部行超过 $MAX_HEADER_LINE_BYTES 字节")
            buffer[size++] = byte.toByte()
        }
    }

    private fun readFully(length: Int): ByteArray {
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(body, offset, length - offset)
            if (read < 0) throw EOFException("LSP 响应体被截断: $offset/$length")
            if (read == 0) continue
            offset += read
        }
        return body
    }
}

internal fun decodeLspBody(body: ByteArray): String {
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(body))
            .toString()
    } catch (e: CharacterCodingException) {
        throw LspProtocolException("LSP 响应体不是合法 UTF-8", e)
    }
}

internal fun decodeLspMessage(body: ByteArray): JsonObject {
    val text = decodeLspBody(body)
    val element = try {
        LSP_JSON.parseToJsonElement(text)
    } catch (e: Exception) {
        throw LspProtocolException("LSP JSON 解析失败", e)
    }
    return element as? JsonObject ?: throw LspProtocolException("LSP 消息不是 JSON 对象")
}

internal fun writeLspFrame(output: OutputStream, message: JsonObject) {
    writeLspFrame(output, message.toString().toByteArray(Charsets.UTF_8))
}

internal fun writeLspFrame(output: OutputStream, body: ByteArray) {
    val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
    output.write(header)
    output.write(body)
    output.flush()
}

internal fun JsonObject.string(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.int(name: String): Int? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

internal fun JsonObject.boolean(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

internal fun JsonObject.objectOrNull(name: String): JsonObject? = this[name] as? JsonObject

internal fun JsonObject.arrayOrNull(name: String): kotlinx.serialization.json.JsonArray? =
    this[name] as? kotlinx.serialization.json.JsonArray

internal fun JsonElement?.asStringOrNull(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString }?.content