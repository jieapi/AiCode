package com.aicode.feature.agent.data.remote.openai

import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.provider.OpenAIAdapter
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.provider.isRetriableNetworkError
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Converter
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class ChatCompletionRequestConverterFactoryTest {

    private val gson = Gson()

    private fun request(): ChatCompletionRequest = ChatCompletionRequest(
        model = "gpt-4o",
        messages = listOf(
            OpenAIChatMessage(role = "system", content = "系统提示"),
            OpenAIChatMessage(role = "user", content = "你好 🙂，请阅读附件")
        ),
        temperature = 0.7f,
        stream = true,
        stream_options = StreamOptions(include_usage = true)
    )

    private fun converter(
        maxBytes: Long,
        onTooLarge: () -> Unit = {}
    ): ChatCompletionRequestConverterFactory =
        ChatCompletionRequestConverterFactory(gson, maxBytes) { _ ->
            onTooLarge()
            "request too large"
        }

    private fun retrofit(factory: ChatCompletionRequestConverterFactory): Retrofit =
        Retrofit.Builder()
            .baseUrl("https://api.example.invalid/")
            .addConverterFactory(factory)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

    private fun gsonOnlyRetrofit(): Retrofit =
        Retrofit.Builder()
            .baseUrl("https://api.example.invalid/")
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()

    private fun <T> Retrofit.bodyConverter(type: Class<T>): Converter<T, RequestBody> =
        requestBodyConverter<T>(type, emptyArray(), emptyArray())

    private fun RequestBody.bytes(): ByteArray = Buffer().also { writeTo(it) }.readByteArray()

    private fun <T> Converter<T, RequestBody>.convertBody(value: T): RequestBody =
        convert(value) ?: error("converter returned null")

    @Test
    fun outputMatchesDefaultGsonConverter() {
        val request = request()
        val expected = gsonOnlyRetrofit().bodyConverter(ChatCompletionRequest::class.java).convertBody(request)
        val expectedBytes = expected.bytes()

        val actual = retrofit(converter(expectedBytes.size.toLong()))
            .bodyConverter(ChatCompletionRequest::class.java)
            .convertBody(request)

        assertArrayEquals(expectedBytes, actual.bytes())
        assertEquals("application/json; charset=UTF-8", actual.contentType().toString())
        assertEquals(expectedBytes.size.toLong(), actual.contentLength())
        assertFalse(actual.isOneShot())
        assertArrayEquals(expectedBytes, actual.bytes())
    }

    @Test
    fun exactUtf8ByteLimitSucceedsAndOneByteLessFails() {
        val request = request()
        val expectedBytes = gsonOnlyRetrofit()
            .bodyConverter(ChatCompletionRequest::class.java)
            .convertBody(request)
            .bytes()
        // 请求含中文与 emoji：UTF-8 字节数必须大于字符数，才能验证限额按字节而非字符计算。
        val json = String(expectedBytes, StandardCharsets.UTF_8)
        assertTrue(expectedBytes.size > json.length)

        val exact = retrofit(converter(expectedBytes.size.toLong()))
            .bodyConverter(ChatCompletionRequest::class.java)
            .convertBody(request)
        assertArrayEquals(expectedBytes, exact.bytes())

        val error = assertThrows(StreamApiException::class.java) {
            retrofit(converter(expectedBytes.size.toLong() - 1))
                .bodyConverter(ChatCompletionRequest::class.java)
                .convertBody(request)
        }
        assertEquals("request_too_large", error.code)
        assertFalse(isRetriableNetworkError(error))
    }

    @Test
    fun largeStringWithEmojiAcrossChunkBoundaryMatchesGsonAndExactLimit() {
        // 让 emoji 的高位代理恰好落在 4096 char 分段边界上，验证跨段编码与字节限额。
        val content = "a".repeat(4095) + "🙂" + "b".repeat(12_000)
        val request = ChatCompletionRequest(
            model = "gpt-4o",
            messages = listOf(OpenAIChatMessage(role = "user", content = content))
        )
        val expected = gsonOnlyRetrofit()
            .bodyConverter(ChatCompletionRequest::class.java)
            .convertBody(request)
        val expectedBytes = expected.bytes()
        assertTrue(expectedBytes.size > 10 * 1024)
        assertTrue(String(expectedBytes, StandardCharsets.UTF_8).contains("🙂"))

        val actual = retrofit(converter(expectedBytes.size.toLong()))
            .bodyConverter(ChatCompletionRequest::class.java)
            .convertBody(request)
        assertArrayEquals(expectedBytes, actual.bytes())

        val error = assertThrows(StreamApiException::class.java) {
            retrofit(converter(expectedBytes.size.toLong() - 1))
                .bodyConverter(ChatCompletionRequest::class.java)
                .convertBody(request)
        }
        assertEquals("request_too_large", error.code)
    }

    @Test
    fun limitedStreamRejectsOversizedChunkBeforeBuffering() {
        val buffer = Buffer()
        val stream = ByteLimitedOutputStream(buffer, maxBytes = 8) { "request too large" }

        val error = assertThrows(StreamApiException::class.java) {
            stream.write(ByteArray(9))
        }
        assertEquals("request_too_large", error.code)
        assertEquals(0L, buffer.size)

        stream.write(ByteArray(8))
        assertEquals(8L, buffer.size)

        assertThrows(StreamApiException::class.java) { stream.write(1) }
        assertEquals(8L, buffer.size)
    }

    @Test
    fun tooLargeStreamingRequestIsNotRetried() {
        val limitHits = AtomicInteger()
        val factory = converter(maxBytes = 32) { limitHits.incrementAndGet() }
        val api = Retrofit.Builder()
            .baseUrl("https://api.example.invalid/")
            .callFactory(object : Call.Factory {
                override fun newCall(request: Request): Call =
                    throw AssertionError("oversized serialization must fail before network")
            })
            .addConverterFactory(factory)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
            .create(OpenAIApi::class.java)
        val adapter = OpenAIAdapter(api).apply {
            apiKey = "test-key"
            model = "gpt-4o"
            useResponseApi = false
            maxNetworkRetries = 3
        }

        val error = assertThrows(StreamApiException::class.java) {
            runBlocking {
                adapter.completeStream(
                    systemPrompt = "",
                    messages = listOf(AgentMessage.UserMessage(content = "hello")),
                    tools = emptyList(),
                    reasoningEffort = null,
                    fastMode = false
                ).collect { }
            }
        }

        assertEquals("request_too_large", error.code)
        assertEquals(1, limitHits.get())
        assertFalse(isRetriableNetworkError(error))
    }

    @Test
    fun nonChatCompletionRequestsFallBackToGson() {
        val request = ImageGenerationRequest(model = "gpt-image-1", prompt = "一只猫")
        val expected = gsonOnlyRetrofit()
            .bodyConverter(ImageGenerationRequest::class.java)
            .convertBody(request)
        val actual = retrofit(converter(maxBytes = 1))
            .bodyConverter(ImageGenerationRequest::class.java)
            .convertBody(request)

        assertArrayEquals(expected.bytes(), actual.bytes())
    }
}