package com.aicode.feature.agent.data.remote.openai

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.google.gson.Gson
import com.google.gson.TypeAdapter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import retrofit2.Converter
import retrofit2.Retrofit
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.lang.reflect.Type
import java.nio.charset.StandardCharsets

/**
 * 只接管 [ChatCompletionRequest] 请求体的 Retrofit Converter。
 *
 * 默认的 Gson 请求体转换器会先把整份 JSON 写进无上限的 Okio Buffer，超大上下文 / 附件在
 * 序列化阶段就能把 Buffer 撑到 OOM。这里保持完全相同的 Gson JsonWriter + TypeAdapter 输出，
 * 但写入经过按 UTF-8 字节计数的 [OutputStream]：超过上限立即抛 `request_too_large`，
 * 绝不把超限字节放进 Buffer。
 *
 * 其他请求体（Responses / Images 等）返回 null，继续交给后面的 GsonConverterFactory。
 */
class ChatCompletionRequestConverterFactory internal constructor(
    private val gson: Gson,
    private val maxBytes: Long,
    private val tooLargeMessage: (Long) -> String
) : Converter.Factory() {

    private val adapter: TypeAdapter<ChatCompletionRequest> =
        gson.getAdapter(ChatCompletionRequest::class.java)

    override fun requestBodyConverter(
        type: Type,
        parameterAnnotations: Array<out Annotation>,
        methodAnnotations: Array<out Annotation>,
        retrofit: Retrofit
    ): Converter<*, RequestBody>? {
        if (type != ChatCompletionRequest::class.java) return null
        return Converter<ChatCompletionRequest, RequestBody> { value ->
            val buffer = Buffer()
            val output = ByteLimitedOutputStream(buffer, maxBytes, tooLargeMessage)
            // JsonWriter 可能把十几 KB 的字符串整段交给 Writer；OutputStreamWriter 会按 len
            // 分配 char[]，先经定长缓冲分段，避免在额度检查前产生大块瞬时分配。
            val writer = ChunkedWriter(OutputStreamWriter(output, StandardCharsets.UTF_8))
            val jsonWriter = gson.newJsonWriter(writer)
            adapter.write(jsonWriter, value)
            jsonWriter.close()
            // snapshot 保留 Buffer 内容，RequestBody 可重读并携带精确 Content-Length。
            buffer.snapshot().toRequestBody(JSON_MEDIA_TYPE)
        }
    }

    companion object {
        private const val DEFAULT_MAX_MIB = 16L

        /** OpenAI Chat Completions 请求体 UTF-8 字节上限。 */
        const val DEFAULT_MAX_BYTES = DEFAULT_MAX_MIB * 1024 * 1024

        fun create(gson: Gson, context: Context): ChatCompletionRequestConverterFactory =
            ChatCompletionRequestConverterFactory(gson, DEFAULT_MAX_BYTES) { _ ->
                context.getString(R.string.agent_request_too_large, "$DEFAULT_MAX_MIB MiB")
            }

        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
    }
}

/**
 * 把大块 String 写入按定长 char 缓冲分段，避免 [OutputStreamWriter] 为一次
 * `write(String, off, len)` 分配等长 char[]。分段不拆代理对的处理交给下游
 * [OutputStreamWriter]（其 StreamEncoder 会保留跨段的 UTF-16 高位代理）。
 */
private class ChunkedWriter(
    private val delegate: Writer,
    private val chunkSize: Int = 4096
) : Writer() {

    private val chars = CharArray(chunkSize)

    override fun write(cbuf: CharArray, off: Int, len: Int) {
        delegate.write(cbuf, off, len)
    }

    override fun write(str: String, off: Int, len: Int) {
        if (len < 0 || off < 0 || off > str.length - len) {
            throw IndexOutOfBoundsException()
        }
        var offset = off
        var remaining = len
        while (remaining > 0) {
            val count = minOf(remaining, chars.size)
            str.toCharArray(
                destination = chars,
                destinationOffset = 0,
                startIndex = offset,
                endIndex = offset + count
            )
            delegate.write(chars, 0, count)
            offset += count
            remaining -= count
        }
    }

    override fun write(c: Int) {
        delegate.write(c)
    }

    override fun flush() {
        delegate.flush()
    }

    override fun close() {
        delegate.close()
    }
}

/**
 * 写入 Okio Buffer 前先按 UTF-8 字节数校验额度的 OutputStream。
 *
 * 超限时整块拒绝写入，因此 [sink] 中永远不会出现超过 [maxBytes] 的内容；异常类型为
 * [StreamApiException]（`request_too_large`，不可重试）。
 */
internal class ByteLimitedOutputStream(
    private val sink: Buffer,
    private val maxBytes: Long,
    private val tooLargeMessage: (Long) -> String
) : OutputStream() {

    override fun write(b: Int) {
        ensureCapacity(1)
        sink.writeByte(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len == 0) return
        ensureCapacity(len)
        sink.write(b, off, len)
    }

    private fun ensureCapacity(count: Int) {
        if (count.toLong() > maxBytes - sink.size) {
            throw StreamApiException("request_too_large", tooLargeMessage(maxBytes))
        }
    }
}