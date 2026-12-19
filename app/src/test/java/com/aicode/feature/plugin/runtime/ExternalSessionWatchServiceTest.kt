package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.LocalizedText
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginExternalSessionDefinition
import com.aicode.feature.plugin.domain.PluginExternalSessionHandlersRef
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.agent.domain.session.external.ExternalMessageBlock
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.io.File
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ExternalSessionWatchServiceTest {

    private val runtime = PluginRuntime(
        pluginId = "demo.remote",
        type = "javascript",
        installDir = File("/tmp/demo"),
        entryFile = File("/tmp/demo/index.js"),
        command = listOf("node", "index.js")
    )

    private val definition = PluginExternalSessionDefinition(
        pluginId = "demo.remote",
        localId = "harness",
        title = LocalizedText.single("Remote Harness"),
        description = LocalizedText.single("Remote sessions"),
        handlers = PluginExternalSessionHandlersRef(
            readMessages = "sessions.readMessages",
            watchMessages = "sessions.watchMessages",
            readAttachment = "sessions.readAttachment"
        ),
        runtime = runtime,
        pluginVersion = "1.0.0"
    )

    private val manifest = mockk<PluginManifest> {
        every { name } returns LocalizedText.single("Demo Remote")
    }

    private fun buildManager(active: Boolean = true, definition: PluginExternalSessionDefinition = this.definition): PluginManager {
        val plugin = mockk<InstalledPlugin> {
            every { id } returns "demo.remote"
            every { isActive } returns active
            every { this@mockk.manifest } returns this@ExternalSessionWatchServiceTest.manifest
            every { content } returns PluginContent(sessions = listOf(definition))
        }
        return mockk {
            every { ensureLoaded() } just Runs
            every { plugins } returns kotlinx.coroutines.flow.MutableStateFlow(listOf(plugin))
        }
    }

    private fun summary(sessionId: String = "s1"): ExternalSessionSummary = ExternalSessionSummary(
        id = ExternalSessionSummary.compositeId("demo.remote:harness", sessionId),
        sessionId = sessionId,
        sourceKey = "demo.remote:harness",
        sourceTitle = "Remote Harness",
        pluginId = "demo.remote",
        pluginName = "Demo Remote",
        pluginVersion = "1.0.0",
        title = sessionId
    )

    private fun upsertChunk(id: String, text: String, cursor: String? = null): BinaryStreamChunk =
        BinaryStreamChunk(
            meta = buildJsonObject {
                put("type", "upsert")
                cursor?.let { put("cursor", JsonPrimitive(it)) }
                put(
                    "message",
                    buildJsonObject {
                        put("id", id)
                        put("role", "assistant")
                        put("blocks", kotlinx.serialization.json.buildJsonArray {
                            add(buildJsonObject { put("type", "text"); put("text", text) })
                        })
                    }
                )
            }
        )

    @Test
    fun watchMessages_streamsUpsertsWithAfterCursorViaSessionsInvoke() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>()
        every {
            runtimeManager.openBinaryStream(
                pluginId = "demo.remote",
                version = "1.0.0",
                runtime = runtime,
                handler = "sessions.watchMessages",
                payload = any(),
                args = match {
                    it["sourceId"] == JsonPrimitive("harness") &&
                        it["sourceKey"] == JsonPrimitive("demo.remote:harness") &&
                        it["sessionId"] == JsonPrimitive("s1") &&
                        it["afterCursor"] == JsonPrimitive("c1")
                },
                method = "sessions.invoke",
                timeoutMs = any()
            )
        } returns flowOf(
            upsertChunk("m1", "first", cursor = "c2"),
            upsertChunk("m1", "accumulated", cursor = "c3")
        )

        val store = ExternalSessionStore()
        store.upsert("demo.remote", "harness", listOf(summary()))
        val service = ExternalSessionService(buildManager(), runtimeManager, store)
        val events = service.watchMessages("demo.remote:harness", "s1", JsonPrimitive("c1")).toList()
        assertEquals(2, events.size)
        assertEquals("m1", events[0].message.id)
        assertEquals("first", (events[0].message.blocks.single() as ExternalMessageBlock.Text).text)
        assertEquals(JsonPrimitive("c2"), events[0].cursor)
        assertEquals("accumulated", (events[1].message.blocks.single() as ExternalMessageBlock.Text).text)
        assertEquals(JsonPrimitive("c3"), events[1].cursor)
    }

    @Test
    fun watchMessages_withoutHandlerFallsBackToHistory() = runTest {
        val withoutWatch = definition.copy(
            handlers = definition.handlers.copy(watchMessages = null)
        )
        val runtimeManager = mockk<PluginRuntimeManager>()
        val service = ExternalSessionService(
            buildManager(definition = withoutWatch),
            runtimeManager,
            ExternalSessionStore()
        )

        try {
            service.watchMessages("demo.remote:harness", "s1").toList()
            fail("watchMessages should fail when handler is missing")
        } catch (e: PluginHostException) {
            assertEquals("UNSUPPORTED_OPERATION", e.code)
            assertTrue(ExternalSessionWatchProtocol.shouldFallBackToHistory(e))
        }
    }

    @Test
    fun readMessages_exposesWatchCursorSeparatelyFromNextCursor() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>()
        coEvery {
            runtimeManager.invoke(
                pluginId = "demo.remote",
                version = "1.0.0",
                runtime = runtime,
                handler = "sessions.readMessages",
                args = any(),
                method = "sessions.invoke",
                timeoutMs = any()
            )
        } returns buildJsonObject {
            put("nextCursor", JsonPrimitive("older-page"))
            put("watchCursor", buildJsonObject { put("seq", 9) })
            put("messages", kotlinx.serialization.json.buildJsonArray {
                add(buildJsonObject { put("id", "m1"); put("role", "assistant") })
            })
        }

        val service = ExternalSessionService(buildManager(), runtimeManager, ExternalSessionStore())
        val page = service.readMessages("demo.remote:harness", "s1")

        assertEquals(JsonPrimitive("older-page"), page.nextCursor)
        assertEquals(buildJsonObject { put("seq", 9) }, page.watchCursor)
    }

    @Test
    fun watchMessages_stopsWhenSessionSummaryIsRemoved() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>()
        every {
            runtimeManager.openBinaryStream(
                pluginId = "demo.remote",
                version = "1.0.0",
                runtime = runtime,
                handler = "sessions.watchMessages",
                payload = any(),
                args = any(),
                method = "sessions.invoke",
                timeoutMs = any()
            )
        } returns flowOf(upsertChunk("m1", "old", cursor = "c1"))

        val store = ExternalSessionStore()
        store.upsert("demo.remote", "harness", listOf(summary()))
        val service = ExternalSessionService(buildManager(), runtimeManager, store)
        store.remove("demo.remote", "harness", listOf("s1"))

        try {
            service.watchMessages("demo.remote:harness", "s1").toList()
            fail("watchMessages should stop after the session summary is removed")
        } catch (e: PluginProcessException) {
            assertEquals("SESSION_SOURCE_INVALID", e.code)
            assertTrue(ExternalSessionWatchProtocol.shouldFallBackToHistory(e))
        }
    }

    @Test
    fun registerWatchAttachments_allowsChunkReadForCurrentSourceOnly() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>()
        val store = ExternalSessionStore()
        store.upsert("demo.remote", "harness", listOf(summary()))
        val manager = buildManager()
        val service = ExternalSessionService(manager, runtimeManager, store)
        service.syncDeclaredSources()

        val message = com.aicode.feature.agent.domain.session.external.ExternalSessionMessage(
            id = "m1",
            role = "assistant",
            blocks = listOf(
                ExternalMessageBlock.Attachment(
                    name = "log.txt",
                    mimeType = "text/plain",
                    size = 3,
                    id = "att1"
                )
            )
        )
        service.registerWatchAttachments("demo.remote:harness", "s1", listOf(message))

        coEvery {
            runtimeManager.invoke(
                pluginId = "demo.remote",
                version = "1.0.0",
                runtime = runtime,
                handler = "sessions.readAttachment",
                args = match {
                    it["messageId"] == JsonPrimitive("m1") &&
                        it["attachmentId"] == JsonPrimitive("att1") &&
                        it["offset"] == JsonPrimitive(0)
                },
                method = "sessions.invoke",
                timeoutMs = any()
            )
        } returns buildJsonObject {
            put("data", Base64.getEncoder().encodeToString("abc".toByteArray()))
            put("offset", 0)
            put("size", 3)
            put("eof", true)
        }

        val chunk = service.readAttachment(
            sourceKey = "demo.remote:harness",
            sessionId = "s1",
            messageId = "m1",
            attachmentId = "att1"
        )
        assertArrayEquals("abc".toByteArray(), chunk.data)
        assertTrue(chunk.eof)
    }
}