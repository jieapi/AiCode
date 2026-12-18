package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.plugin.domain.PluginHostException
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.pluginId
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.providerId
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.modelId
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.config
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.service
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.createHandle
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startStream
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.readBatch
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assertPendingBatch

@OptIn(ExperimentalCoroutinesApi::class)
class PluginModelServiceTest {

    @Test
    fun listProviders_doesNotExposeSecrets() = runBlocking {
        val service = service()
        val result = service.listProviders(pluginId).jsonObject
        val provider = result.getValue("providers").jsonArray.single().jsonObject
        assertEquals(providerId, provider.getValue("id").jsonPrimitive.content)
        assertEquals("openai", provider.getValue("type").jsonPrimitive.content)
        assertFalse(provider.containsKey("apiKey"))
        assertFalse(provider.containsKey("baseUrl"))
        assertFalse(provider.containsKey("customHeaders"))
    }

    @Test
    fun modelAccessMustBeDeclared() = runBlocking {
        val service = service(declared = false)
        val error = runCatching { service.listProviders(pluginId) }.exceptionOrNull()
        assertTrue(error is PluginHostException)
        assertEquals("MODEL_ACCESS_NOT_DECLARED", (error as PluginHostException).code)
    }

    @Test
    fun createRejectsModelOutsideProviderList() = runBlocking {
        val service = service()
        val error = runCatching {
            service.create(pluginId, buildJsonObject {
                put("providerId", providerId)
                put("model", "unknown-model")
            })
        }.exceptionOrNull()
        assertTrue(error is PluginHostException)
        assertEquals("MODEL_NOT_AVAILABLE", (error as PluginHostException).code)
    }

    @Test
    fun createRejectsOwnPluginProvider() = runBlocking {
        val ownProvider = "plugin:$pluginId:gateway"
        val service = service(providerConfig = config(id = ownProvider))
        val error = runCatching {
            service.create(pluginId, buildJsonObject {
                put("providerId", ownProvider)
                put("model", modelId)
            })
        }.exceptionOrNull()
        assertTrue(error is PluginHostException)
        assertEquals("SELF_PROVIDER_FORBIDDEN", (error as PluginHostException).code)
    }

    @Test
    fun streamReturnsTextAndFinal() = runBlocking {
        val provider = mockk<AIProvider>(relaxed = true)
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flowOf(
            AIStreamChunk.TextDelta("hello "),
            AIStreamChunk.TextDelta("team"),
            AIStreamChunk.Final(
                AIResponse(
                    content = "hello team",
                    stopReason = "stop",
                    inputTokens = 12,
                    outputTokens = 3
                )
            )
        )
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val streamId = startStream(service, handleId)

        var cursor = 0
        var text = ""
        var final: JsonObject? = null
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val result = service.read(pluginId, buildJsonObject {
                put("streamId", streamId)
                put("cursor", cursor)
                put("waitMs", 500)
            }).jsonObject
            cursor = result.getValue("cursor").jsonPrimitive.int
            result.getValue("events").jsonArray.forEach { element ->
                val event = element.jsonObject
                if (event.getValue("type").jsonPrimitive.content == "text") {
                    text += event.getValue("text").jsonPrimitive.content
                }
            }
            if (result.getValue("done").jsonPrimitive.boolean) {
                assertEquals("success", result.getValue("status").jsonPrimitive.content)
                final = result.getValue("final").jsonObject
                break
            }
        }

        assertEquals("hello team", text)
        assertEquals("hello team", final?.getValue("content")?.jsonPrimitive?.content)
        assertEquals(12, final?.getValue("usage")?.jsonObject?.getValue("input")?.jsonPrimitive?.int)
    }

    @Test
    fun streamDefersEveryTerminalStatusUntilAllEventBatchesAreDrained() = runTest {
        for (status in listOf("success", "error", "cancelled")) {
            val provider = mockk<AIProvider>(relaxed = true)
            every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
                repeat(5) { emit(AIStreamChunk.ToolCallDeclared("tool-$it")) }
                when (status) {
                    "success" -> emit(AIStreamChunk.Final(AIResponse(content = "ok")))
                    "error" -> throw IllegalStateException("failed")
                    else -> throw kotlinx.coroutines.CancellationException("cancelled")
                }
            }
            val service = service(provider = provider, scope = backgroundScope)
            val streamId = startStream(service, createHandle(service))
            val initial = readBatch(service, streamId, 0)
            assertPendingBatch(initial)
            assertTrue(initial.getValue("events").jsonArray.isEmpty())
            testScheduler.runCurrent()

            val names = mutableListOf<String>()
            var cursor = 0
            for (batch in 0..2) {
                val result = readBatch(service, streamId, cursor, maxEvents = 2)
                val events = result.getValue("events").jsonArray
                names += events.map { it.jsonObject.getValue("name").jsonPrimitive.content }
                cursor += events.size
                assertEquals(cursor, result.getValue("cursor").jsonPrimitive.int)
                if (batch < 2) {
                    assertPendingBatch(result)
                } else {
                    assertTrue(result.getValue("done").jsonPrimitive.boolean)
                    assertEquals(status, result.getValue("status").jsonPrimitive.content)
                    assertEquals(status == "success", result.containsKey("final"))
                    assertEquals(status == "error", result.containsKey("error"))
                }
                if (batch == 0) {
                    for (invalidCursor in listOf(0, 6)) {
                        val error = runCatching {
                            readBatch(service, streamId, invalidCursor)
                        }.exceptionOrNull()
                        assertTrue(error is PluginHostException)
                        assertEquals("CURSOR_INVALID", (error as PluginHostException).code)
                    }
                }
            }
            assertEquals((0..4).map { "tool-$it" }, names)
            assertEquals(5, cursor)
            val repeated = readBatch(service, streamId, cursor)
            assertTrue(repeated.getValue("done").jsonPrimitive.boolean)
            assertTrue(repeated.getValue("events").jsonArray.isEmpty())
            assertEquals(cursor, repeated.getValue("cursor").jsonPrimitive.int)
            assertEquals(status, repeated.getValue("status").jsonPrimitive.content)
        }
    }

    @Test
    fun streamDefersDoneUntilSizeLimitedBatchesAreDrained() = runTest {
        val text = "x".repeat(16 * 1024)
        val provider = mockk<AIProvider>(relaxed = true)
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            repeat(32) { emit(AIStreamChunk.TextDelta(text)) }
            emit(AIStreamChunk.Final(AIResponse(content = "ok")))
        }
        val service = service(provider = provider, scope = backgroundScope)
        val streamId = startStream(service, createHandle(service))
        testScheduler.runCurrent()

        val received = StringBuilder()
        var cursor = 0
        for (batch in 0..2) {
            val result = readBatch(service, streamId, cursor)
            val events = result.getValue("events").jsonArray
            assertTrue(events.isNotEmpty())
            assertTrue(events.sumOf { it.toString().toByteArray(Charsets.UTF_8).size } <= 256 * 1024)
            events.forEach { received.append(it.jsonObject.getValue("text").jsonPrimitive.content) }
            cursor += events.size
            assertEquals(cursor, result.getValue("cursor").jsonPrimitive.int)
            if (batch < 2) {
                assertPendingBatch(result)
            } else {
                assertTrue(result.getValue("done").jsonPrimitive.boolean)
                assertEquals("success", result.getValue("status").jsonPrimitive.content)
                assertEquals("ok", result.getValue("final").jsonObject.getValue("content").jsonPrimitive.content)
            }
        }
        assertEquals(32, cursor)
        assertEquals(text.repeat(32), received.toString())
    }
}
