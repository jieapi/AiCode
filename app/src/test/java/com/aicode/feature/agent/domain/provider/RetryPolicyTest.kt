package com.aicode.feature.agent.domain.provider

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 触发重试的异常 → 用户可见错误摘要（[Throwable.toRetryErrorInfo]）的分类逻辑。
 */
class RetryPolicyTest {

    @Test
    fun timeout_covers_waiting_for_headers() = runTest {
        var cancelled = false
        try {
            withFirstContentTimeout(100) {
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
            org.junit.Assert.fail("Expected timeout")
        } catch (e: SocketTimeoutException) {
            assertEquals(true, cancelled)
        }
    }

    @Test
    fun timeout_closes_body_and_is_retriable() = runTest {
        var closed = false
        try {
            withFirstContentTimeout(100) { guard ->
                guard.attach { closed = true }
                awaitCancellation()
            }
            org.junit.Assert.fail("Expected timeout")
        } catch (e: SocketTimeoutException) {
            assertEquals(true, closed)
            assertEquals(true, isRetriableNetworkError(e))
        }
    }

    @Test
    fun first_content_allows_long_stream_and_preserves_flow_context() = runTest {
        val values = flow {
            withFirstContentTimeout(100) { guard ->
                delay(50)
                guard.receivedContent()
                emit(1)
                delay(1000)
                emit(2)
            }
        }.toList()
        assertEquals(listOf(1, 2), values)
    }

    @Test(timeout = 5000)
    fun timeout_unblocks_blocking_body_read() = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val released = java.util.concurrent.CountDownLatch(1)
        try {
            withFirstContentTimeout(50) { guard ->
                guard.attach { released.countDown() }
                released.await()
            }
            org.junit.Assert.fail("Expected timeout")
        } catch (e: SocketTimeoutException) {
            assertEquals(0L, released.count)
        }
    }

    @Test(timeout = 10000)
    fun real_http1_body_read_is_cancelled_on_timeout() = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val release = java.util.concurrent.CountDownLatch(1)
        val serverThread = Thread {
            try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                        flush()
                    }
                    release.await()
                }
            } catch (_: java.io.IOException) {
            }
        }.apply { isDaemon = true; start() }
        val client = okhttp3.OkHttpClient.Builder().readTimeout(0, java.util.concurrent.TimeUnit.SECONDS).build()
        val api = retrofit2.Retrofit.Builder()
            .baseUrl("http://127.0.0.1:${server.localPort}/")
            .client(client)
            .addConverterFactory(retrofit2.converter.gson.GsonConverterFactory.create())
            .build()
            .create(com.aicode.feature.agent.data.remote.openai.OpenAIApi::class.java)
        val call = api.streamChatCompletion(
            "http://127.0.0.1:${server.localPort}/", "test", emptyMap(),
            com.aicode.feature.agent.data.remote.openai.ChatCompletionRequest(model = "test", messages = emptyList(), stream = true)
        )
        try {
            withFirstContentTimeout(500) { guard ->
                val body = guard.awaitBody(call)
                body.use {
                    guard.attach { body.close() }
                    body.charStream().buffered().readLine()
                }
            }
            org.junit.Assert.fail("Expected timeout")
        } catch (e: SocketTimeoutException) {
            assertEquals(true, call.isCanceled)
        } finally {
            release.countDown()
            server.close()
            serverThread.join(1000)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun zero_timeout_does_not_limit_wait() = runTest {
        withFirstContentTimeout(0) { delay(1000) }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun user_cancellation_closes_body_without_timeout_conversion() = runTest {
        var closed = false
        var cancellation = false
        val job = launch {
            try {
                withFirstContentTimeout(1000) { guard ->
                    guard.attach { closed = true }
                    awaitCancellation()
                }
            } catch (e: CancellationException) {
                cancellation = true
                throw e
            }
        }
        runCurrent()
        advanceTimeBy(50)
        job.cancel()
        job.join()
        assertEquals(true, closed)
        assertEquals(true, cancellation)
    }

    /**
     * 复刻 provider 的流式结构：重试循环跑在 channelFlow 里，attempt 由首字节超时兜底。
     *
     * buffer(0) 使 send 成为会合点：首个元素被消费端取走后，第二次 send 挂起等待下一个
     * 接收者，100ms 定时器恰在此期间触发——首字节超时的取消信号落在挂起的 send 上，
     * 这正是线上「Flow exception transparency is violated / LLM 调用失败」的触发路径。
     * 因此 provider 侧必须用 channelFlow + send（adapter 有注释说明），若退回 flow + emit，
     * 本测试会以 IllegalStateException（透明性违规）失败。
     */
    @Test
    fun firstContent_timeout_during_suspended_send_retries_cleanly() = runTest {
        val events = mutableListOf<String>()
        var attempt = 0
        val chunks = channelFlow {
            streamWithStaircaseRetry(
                maxRetries = 1,
                attemptOnce = { onContent ->
                    withFirstContentTimeout(100) { guard ->
                        onContent()
                        if (attempt++ == 0) {
                            send("content-1")
                            // 会合点挂起（消费端 delay 中），超时取消信号落点
                            send("content-2")
                            org.junit.Assert.fail("首次尝试应在挂起的 send 上被首字节超时打断")
                        } else {
                            guard.receivedContent()
                            send("recovered")
                        }
                    }
                },
                onRetry = { a, _, _ -> send("retry-$a") }
            )
        }.buffer(0)

        chunks.collect {
            delay(1_000)
            events.add(it)
        }
        assertEquals(listOf("content-1", "retry-1", "recovered"), events)
    }

    @Test
    fun partialContentDisconnects_respectRetryLimit() = runTest {
        var requests = 0
        val retries = mutableListOf<Int>()
        try {
            streamWithStaircaseRetry(
                maxRetries = 2,
                attemptOnce = { onContent ->
                    requests++
                    onContent()
                    if (requests > 3) org.junit.Assert.fail("Retry limit exceeded")
                    throw IOException("Connection reset")
                },
                onRetry = { attempt, _, _ -> retries.add(attempt) }
            )
            org.junit.Assert.fail("Expected IOException")
        } catch (_: IOException) {
            assertEquals(3, requests)
            assertEquals(listOf(1, 2), retries)
        }
    }

    @Test
    fun partialContentDisconnect_withRetriesDisabled_doesNotRetry() = runTest {
        var requests = 0
        try {
            streamWithStaircaseRetry(
                maxRetries = 0,
                attemptOnce = { onContent ->
                    requests++
                    onContent()
                    throw IOException("Connection reset")
                }
            )
            org.junit.Assert.fail("Expected IOException")
        } catch (_: IOException) {
            assertEquals(1, requests)
        }
    }

    private fun httpError(code: Int): HttpException =
        HttpException(Response.error<Any>(code, "{}".toResponseBody(null)))

    /** 带 `Retry-After` 头的 429，用于验证服务端指定的等待优先于指数退避。 */
    private fun httpErrorWithRetryAfter(retryAfter: String): HttpException {
        val raw = okhttp3.Response.Builder()
            .request(okhttp3.Request.Builder().url("https://example.com/").build())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(429)
            .message("Too Many Requests")
            .header("Retry-After", retryAfter)
            .build()
        return HttpException(Response.error<Any>("{}".toResponseBody(null), raw))
    }

    @Test
    fun default_backoff_doubles_then_caps() {
        assertEquals(
            listOf(1000L, 2000L, 4000L, 8000L, 10000L, 10000L, 10000L),
            (0..6).map { exponentialDelayMillis(it) }
        )
    }

    @Test
    fun custom_backoff_controls_base_and_cap() {
        val backoff = RetryBackoff(baseDelayMs = 60_000L, maxDelayMs = 300_000L)
        assertEquals(
            listOf(60_000L, 120_000L, 240_000L, 300_000L, 300_000L),
            (0..4).map { exponentialDelayMillis(it, backoff) }
        )
    }

    @Test
    fun retryStaircase_waits_configured_backoff() = runTest {
        var attempts = 0
        val retryTimes = mutableListOf<Long>()
        try {
            retryStaircase<Unit>(
                maxRetries = 3,
                backoff = RetryBackoff(baseDelayMs = 2_000L, maxDelayMs = 5_000L),
                onRetry = { _, _, _ -> retryTimes += testScheduler.currentTime }
            ) {
                attempts++
                throw IOException("boom")
            }
            org.junit.Assert.fail("Expected IOException")
        } catch (_: IOException) {
            assertEquals(4, attempts)
        }
        // 重试回调发生在每段等待之前：2s → +2s → +4s → +5s（封顶）
        assertEquals(listOf(0L, 2_000L, 6_000L), retryTimes)
        assertEquals(11_000L, testScheduler.currentTime)
    }

    @Test
    fun retry_after_capped_at_sixty_seconds_by_default() {
        assertEquals(30_000L, retryDelayMillis(0, httpErrorWithRetryAfter("30")))
        assertEquals(60_000L, retryDelayMillis(0, httpErrorWithRetryAfter("120")))
    }

    @Test
    fun retry_after_follows_raised_max_delay() {
        val backoff = RetryBackoff(baseDelayMs = 1_000L, maxDelayMs = 300_000L)
        assertEquals(5_000L, retryDelayMillis(0, httpErrorWithRetryAfter("5"), backoff))
        assertEquals(120_000L, retryDelayMillis(0, httpErrorWithRetryAfter("120"), backoff))
        assertEquals(300_000L, retryDelayMillis(0, httpErrorWithRetryAfter("600"), backoff))
    }

    @Test
    fun http_429_maps_to_rate_limit() {
        val info = httpError(429).toRetryErrorInfo()
        assertEquals(RetryErrorKind.RATE_LIMIT, info.kind)
        assertEquals(429, info.statusCode)
    }

    @Test
    fun http_5xx_maps_to_server_error() {
        assertEquals(RetryErrorKind.SERVER_ERROR, httpError(500).toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.SERVER_OVERLOADED, httpError(503).toRetryErrorInfo().kind)
        assertEquals(503, httpError(503).toRetryErrorInfo().statusCode)
        assertEquals(RetryErrorKind.SERVER_ERROR, httpError(502).toRetryErrorInfo().kind)
    }

    @Test
    fun timeout_exceptions_map_to_timeout() {
        assertEquals(RetryErrorKind.TIMEOUT, SocketTimeoutException().toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.TIMEOUT, InterruptedIOException().toRetryErrorInfo().kind)
    }

    @Test
    fun network_exceptions_map_to_specific_kinds() {
        assertEquals(RetryErrorKind.DNS_FAILED, UnknownHostException().toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.CONNECTION_REFUSED, ConnectException().toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.SSL_ERROR, SSLException("handshake failed").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.CONNECTION_RESET, IOException("Connection reset by peer").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.CONNECTION_RESET, IOException("unexpected end of stream").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.NETWORK, IOException("SSE 流被中断").toRetryErrorInfo().kind)
    }

    @Test
    fun stream_api_codes_map_to_specific_kinds() {
        assertEquals(RetryErrorKind.RATE_LIMIT, StreamApiException("rate_limit_exceeded", "m").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.RATE_LIMIT, StreamApiException("insufficient_quota", "m").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.SERVER_OVERLOADED, StreamApiException("server_is_overloaded", "m").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.SERVER_ERROR, StreamApiException("internal_error", "m").toRetryErrorInfo().kind)
        assertEquals(RetryErrorKind.UNKNOWN, StreamApiException("some_other", "m").toRetryErrorInfo().kind)
    }

    @Test
    fun retriable_network_error_classification() {
        // 429 归多 Key 切换，不再走网络重试
        assertEquals(false, isRetriableNetworkError(httpError(429)))
        // 408 与 5xx 仍视为瞬时故障
        assertEquals(true, isRetriableNetworkError(httpError(408)))
        assertEquals(true, isRetriableNetworkError(httpError(500)))
        assertEquals(true, isRetriableNetworkError(httpError(503)))
        // 鉴权/权限/计费类由多 Key 切换处理，不重试
        assertEquals(false, isRetriableNetworkError(httpError(401)))
        assertEquals(false, isRetriableNetworkError(httpError(402)))
        assertEquals(false, isRetriableNetworkError(httpError(403)))
        // 流内限流/额度码同样直接交给多 Key 切换
        assertEquals(false, isRetriableNetworkError(StreamApiException("rate_limit_exceeded", "m")))
        assertEquals(false, isRetriableNetworkError(StreamApiException("insufficient_quota", "m")))
        // 流内服务端故障仍可重试
        assertEquals(true, isRetriableNetworkError(StreamApiException("server_is_overloaded", "m")))
    }

    @Test
    fun status_code_null_for_non_http_errors() {
        assertNull(SocketTimeoutException().toRetryErrorInfo().statusCode)
        assertNull(IOException().toRetryErrorInfo().statusCode)
        assertNull(StreamApiException("server_is_overloaded", "m").toRetryErrorInfo().statusCode)
    }
}
