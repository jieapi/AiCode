package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.data.remote.openai.OpenAIApi
import com.aicode.feature.agent.domain.provider.AgentHttpRequestContext
import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.domain.PluginStatus
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * `agent.http.before` 的请求关联契约：内置对话生成请求通过 Retrofit `@Tag` 携带
 * 不可变身份，主/子代理分别反映真实身份；没有可信上下文的请求显式填 null。
 */
class PluginHttpHookContextTest {

    private val manager = mockk<PluginManager>()
    private val runtime = mockk<PluginRuntimeManager>()
    private val foreground = mockk<AppForegroundMonitor>(relaxed = true)
    private val dispatcher = PluginHookDispatcher(
        manager,
        runtime,
        foreground,
        mockk<PluginChatDisplayPermissionRepository>(relaxed = true),
        ExternalSessionStore()
    )

    private val runtimeRef = PluginRuntime(
        pluginId = PLUGIN_ID,
        type = "javascript",
        installDir = File("/tmp/$PLUGIN_ID"),
        entryFile = File("/tmp/$PLUGIN_ID/main.js"),
        command = listOf("node", "main.js")
    )
    private val hook = PluginHook(
        pluginId = PLUGIN_ID,
        localId = "http",
        event = HookEventSpec.AGENT_HTTP_BEFORE.event,
        handler = "hooks.http",
        runtime = runtimeRef,
        mode = PluginHookModes.TRANSFORM
    )

    private fun stubHttpHook(): MutableList<JsonObject> {
        val record = PluginRecord(
            id = PLUGIN_ID,
            version = "1.0.0",
            enabled = true,
            installedAt = 1_000L,
            origin = "local",
            archiveSha256 = "archive-sha256",
            manifestSha256 = "manifest-sha256"
        )
        val plugin = InstalledPlugin(
            record = record,
            status = PluginStatus.OK,
            manifest = mockk<PluginManifest>(relaxed = true),
            content = PluginContent(runtime = runtimeRef, hooks = listOf(hook))
        )
        every { manager.ensureLoaded() } just Runs
        every { manager.plugins } returns MutableStateFlow(listOf(plugin))
        every { manager.activeHooks() } returns listOf(hook)
        val payloads = mutableListOf<JsonObject>()
        coEvery {
            runtime.invoke(any(), any(), any(), any(), capture(payloads), any(), any())
        } returns JsonObject(emptyMap())
        return payloads
    }

    private suspend fun dispatch(context: AgentHttpRequestContext?): HttpRequestHookResult =
        dispatcher.beforeHttpRequest(
            url = "https://api.example.com/v1/chat/completions",
            method = "POST",
            headers = mapOf(
                "Authorization" to "Bearer secret-token",
                "Content-Type" to "application/json"
            ),
            body = "{\"message\":\"hello\"}",
            context = context
        )

    @Test
    fun subagentContextCarriesRealIdentityAndRequestId() = runBlocking {
        val payloads = stubHttpHook()
        val context = AgentHttpRequestContext(
            runId = "run-sub",
            sessionId = "session-sub",
            scope = "subagent",
            agentName = "researcher",
            mode = "PLAN",
            requestId = "request-1"
        )

        assertEquals(HttpRequestHookResult(), dispatch(context))

        val payload = payloads.single()
        assertEquals(JsonPrimitive("run-sub"), payload["runId"])
        assertEquals(JsonPrimitive("session-sub"), payload["sessionId"])
        assertEquals(JsonPrimitive("subagent"), payload["scope"])
        assertEquals(JsonPrimitive("researcher"), payload["agentName"])
        assertEquals(JsonPrimitive("PLAN"), payload["mode"])
        assertEquals(JsonPrimitive("request-1"), payload["requestId"])
        assertEquals(JsonPrimitive("POST"), payload["method"])
        assertEquals(
            JsonPrimitive(PluginHttpHeaders.PLACEHOLDER),
            payload["headers"]?.jsonObject?.get("Authorization")
        )
    }

    @Test
    fun mainContextKeepsAgentNameNullAndRetryKeepsRequestId() = runBlocking {
        val payloads = stubHttpHook()
        val context = AgentHttpRequestContext(
            runId = "run-main",
            sessionId = "session-main",
            scope = "main",
            agentName = null,
            mode = "BUILD",
            requestId = "request-stable"
        )

        dispatch(context)
        dispatch(context)

        assertEquals(2, payloads.size)
        assertEquals(JsonPrimitive("main"), payloads[0]["scope"])
        assertEquals(JsonNull, payloads[0]["agentName"])
        assertEquals(JsonPrimitive("session-main"), payloads[0]["sessionId"])
        assertEquals(payloads[0]["requestId"], payloads[1]["requestId"])
        assertEquals(JsonPrimitive("request-stable"), payloads[1]["requestId"])
    }

    @Test
    fun requestWithoutTrustedContextExplicitlyFillsNulls() = runBlocking {
        val payloads = stubHttpHook()
        val contextKeys = listOf("runId", "sessionId", "scope", "agentName", "mode", "requestId")

        dispatch(null)

        val payload = payloads.single()
        contextKeys.forEach { key ->
            assertEquals("$key must be explicit null", JsonNull, payload[key])
        }
        assertEquals(JsonPrimitive("https://api.example.com/v1/chat/completions"), payload["url"])
        assertEquals(
            JsonPrimitive(PluginHttpHeaders.PLACEHOLDER),
            payload["headers"]?.jsonObject?.get("Authorization")
        )
    }

    @Test
    fun interceptorReadsRequestTagAndPreservesItWhenRewriting() = runBlocking {
        val hookDispatcher = mockk<PluginHookDispatcher>()
        val chain = mockk<Interceptor.Chain>()
        val call = mockk<okhttp3.Call>()
        val context = AgentHttpRequestContext(
            runId = "run-main",
            sessionId = "session-main",
            scope = "main",
            agentName = null,
            mode = "BUILD",
            requestId = "request-1"
        )
        val request = Request.Builder()
            .url("https://api.example.com/v1/chat/completions")
            .header("Authorization", "Bearer secret-token")
            .post("{\"a\":1}".toRequestBody("application/json".toMediaType()))
            .tag(AgentHttpRequestContext::class.java, context)
            .build()
        val forwarded = slot<Request>()

        every { chain.request() } returns request
        every { chain.call() } returns call
        every { call.isCanceled() } returns false
        every { hookDispatcher.hasHttpHooks() } returns true
        coEvery {
            hookDispatcher.beforeHttpRequest(any(), any(), any(), any(), any())
        } returns HttpRequestHookResult(body = "{\"b\":2}")
        every { chain.proceed(capture(forwarded)) } returns Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("{}".toResponseBody())
            .build()

        PluginHttpHookInterceptor(hookDispatcher).intercept(chain)

        coVerify {
            hookDispatcher.beforeHttpRequest(
                url = "https://api.example.com/v1/chat/completions",
                method = "POST",
                headers = match { map ->
                    map.entries.any { (name, value) ->
                        name.equals("Authorization", ignoreCase = true) && value == "Bearer secret-token"
                    }
                },
                body = "{\"a\":1}",
                context = context
            )
        }
        verify(exactly = 1) { chain.proceed(any()) }
        assertSame(context, forwarded.captured.tag(AgentHttpRequestContext::class.java))
        val buffer = Buffer()
        forwarded.captured.body!!.writeTo(buffer)
        assertEquals("{\"b\":2}", buffer.readUtf8())
    }

    @Test
    fun interceptorPassesNullWhenRequestHasNoTag() = runBlocking {
        val hookDispatcher = mockk<PluginHookDispatcher>()
        val chain = mockk<Interceptor.Chain>()
        val call = mockk<okhttp3.Call>()
        val request = Request.Builder()
            .url("https://api.example.com/v1/chat/completions")
            .post("{\"a\":1}".toRequestBody("application/json".toMediaType()))
            .build()

        every { chain.request() } returns request
        every { chain.call() } returns call
        every { call.isCanceled() } returns false
        every { hookDispatcher.hasHttpHooks() } returns true
        coEvery {
            hookDispatcher.beforeHttpRequest(any(), any(), any(), any(), any())
        } returns HttpRequestHookResult()
        every { chain.proceed(any()) } returns Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body("{}".toResponseBody())
            .build()

        PluginHttpHookInterceptor(hookDispatcher).intercept(chain)

        coVerify {
            hookDispatcher.beforeHttpRequest(any(), any(), any(), any(), context = null)
        }
    }

    @Test
    fun retrofitTagCarriesSameLogicalRequestWithoutWireFields() {
        val captured = mutableListOf<Request>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                captured += chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("data: {}\n\n".toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()
        val api = Retrofit.Builder()
            .baseUrl("https://api.example.com/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenAIApi::class.java)
        val context = AgentHttpRequestContext(
            runId = "run-main",
            sessionId = "session-main",
            scope = "main",
            agentName = null,
            mode = "BUILD",
            requestId = "request-1"
        )

        repeat(2) {
            val response = api.streamResponses(
                url = "https://api.example.com/v1/responses",
                authorization = "Bearer secret-token",
                request = mapOf("model" to "gpt-test"),
                httpContext = context
            ).execute()
            response.body()?.close()
        }

        assertEquals(2, captured.size)
        captured.forEach { request ->
            assertSame(context, request.tag(AgentHttpRequestContext::class.java))
            assertFalse(request.headers.values("Authorization").any { it.contains("request-1") })
            assertFalse(request.headers.names().any { it.contains("Aicode-Request", ignoreCase = true) })
            val body = Buffer()
            request.body?.writeTo(body)
            val bodyText = body.readUtf8()
            assertFalse(bodyText.contains("request-1"))
            assertFalse(bodyText.contains("session-main"))
        }
    }

    private companion object {
        const val PLUGIN_ID = "demo.http"
    }
}