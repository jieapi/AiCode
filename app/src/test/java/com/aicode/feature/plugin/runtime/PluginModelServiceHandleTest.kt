package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.ProviderInstanceFactory
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.settings.data.remote.ModelMetadataService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.pluginId
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.metadata
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.installedPlugin
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.service
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.createHandle
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startError
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assertStartCode
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.startStream
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.readBatch
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.assertPendingBatch
import com.aicode.feature.plugin.runtime.PluginModelServiceTestFixtures.userMessage

@OptIn(ExperimentalCoroutinesApi::class)
class PluginModelServiceHandleTest {

    @Test
    fun createRejectsPluginClosedOrReplacedDuringMetadataPreflight() = runTest {
        for (closePlugin in listOf(false, true)) {
            val plugins = MutableStateFlow(listOf(installedPlugin()))
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val metadataService = mockk<ModelMetadataService>()
            coEvery { metadataService.resolve(any(), any(), any()) } coAnswers {
                entered.complete(Unit)
                release.await()
                metadata()
            }
            val service = service(
                plugins = plugins,
                modelMetadataService = metadataService,
                scope = backgroundScope
            )
            val creating = async { runCatching { createHandle(service) }.exceptionOrNull() }
            testScheduler.runCurrent()
            assertTrue(entered.isCompleted)

            if (closePlugin) service.closePlugin(pluginId)
            else plugins.value = listOf(installedPlugin(installRevision = "new-install"))
            release.complete(Unit)
            testScheduler.runCurrent()

            val error = creating.await()
            assertTrue(error is PluginHostException)
            assertEquals("PLUGIN_INACTIVE", (error as PluginHostException).code)
            assertTrue(createHandle(service).isNotBlank())
        }
    }

    @Test
    fun startRejectsHandleClosedDuringMetadataPreflight() = runTest {
        val provider = mockk<AIProvider>(relaxed = true)
        val metadataService = mockk<ModelMetadataService>(relaxed = true)
        coEvery { metadataService.resolve(any(), any(), any()) } returns metadata()
        val service = service(
            provider = provider,
            modelMetadataService = metadataService,
            scope = backgroundScope
        )
        val handleId = createHandle(service)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { metadataService.resolve(any(), any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            metadata()
        }
        val starting = async {
            startError(service, handleId, JsonArray(listOf(userMessage())))
        }
        testScheduler.runCurrent()
        assertTrue(entered.isCompleted)

        service.close(pluginId, buildJsonObject { put("handleId", handleId) })
        release.complete(Unit)
        testScheduler.runCurrent()

        assertEquals("HANDLE_NOT_FOUND", starting.await()?.code)
        verify(exactly = 0) { provider.completeStream(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun startRejectsPluginClosedDuringProviderPreflight() = runTest {
        val provider = mockk<AIProvider>(relaxed = true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val factory = mockk<ProviderInstanceFactory>()
        coEvery { factory.create(any(), any()) } coAnswers {
            entered.complete(Unit)
            release.await()
            provider
        }
        val service = service(providerFactory = factory, scope = backgroundScope)
        val handleId = createHandle(service)
        val starting = async {
            startError(service, handleId, JsonArray(listOf(userMessage())))
        }
        testScheduler.runCurrent()
        assertTrue(entered.isCompleted)

        service.closePlugin(pluginId)
        release.complete(Unit)
        testScheduler.runCurrent()

        assertEquals("HANDLE_NOT_FOUND", starting.await()?.code)
        verify(exactly = 0) { provider.completeStream(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun startRechecksInactiveOrReplacedPluginAfterPreflight() = runTest {
        for (replacement in listOf(
            installedPlugin(enabled = false),
            installedPlugin(version = "2.0.0"),
            installedPlugin(installRevision = "new-install"),
            installedPlugin(installedAt = 2L),
            installedPlugin(archiveSha256 = "new-archive")
        )) {
            val plugins = MutableStateFlow(listOf(installedPlugin()))
            val provider = mockk<AIProvider>(relaxed = true)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val factory = mockk<ProviderInstanceFactory>()
            coEvery { factory.create(any(), any()) } coAnswers {
                entered.complete(Unit)
                release.await()
                provider
            }
            val service = service(plugins = plugins, providerFactory = factory, scope = backgroundScope)
            val handleId = createHandle(service)
            val starting = async {
                startError(service, handleId, JsonArray(listOf(userMessage())))
            }
            testScheduler.runCurrent()
            assertTrue(entered.isCompleted)

            plugins.value = listOf(replacement)
            release.complete(Unit)
            testScheduler.runCurrent()

            val code = if (replacement.isActive) "HANDLE_NOT_FOUND" else "PLUGIN_INACTIVE"
            assertEquals(code, starting.await()?.code)
            verify(exactly = 0) { provider.completeStream(any(), any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun sameVersionReinstallInvalidatesExistingHandle() = runTest {
        val plugins = MutableStateFlow(listOf(installedPlugin(installRevision = "old-install")))
        val provider = mockk<AIProvider>(relaxed = true)
        val service = service(provider = provider, plugins = plugins, scope = backgroundScope)
        val handleId = createHandle(service)

        plugins.value = listOf(installedPlugin(installRevision = "new-install"))

        assertStartCode(service, handleId, JsonArray(listOf(userMessage())), "HANDLE_NOT_FOUND")
        testScheduler.runCurrent()
        verify(exactly = 0) { provider.completeStream(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun closeDuringStreamDispatchCannotMissJobCancellation() = runTest {
        for (closePlugin in listOf(false, true)) {
            var onDispatch: (() -> Unit)? = null
            val delegate = StandardTestDispatcher(testScheduler)
            val dispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    val callback = onDispatch
                    onDispatch = null
                    callback?.invoke()
                    delegate.dispatch(context, block)
                }
            }
            val provider = mockk<AIProvider>(relaxed = true)
            every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns
                flowOf(AIStreamChunk.Final(AIResponse(content = "ok")))
            val service = service(
                provider = provider,
                scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
            )
            val handleId = createHandle(service)
            var closed = false
            onDispatch = {
                if (closePlugin) service.closePlugin(pluginId)
                else service.close(pluginId, buildJsonObject { put("handleId", handleId) })
                closed = true
            }
            val streamId = startStream(service, handleId)
            testScheduler.runCurrent()
            assertTrue(closed)

            val result = readBatch(service, streamId, 0)
            assertTrue(result.getValue("done").jsonPrimitive.boolean)
            assertEquals("cancelled", result.getValue("status").jsonPrimitive.content)
            assertTrue(result.getValue("events").jsonArray.isEmpty())
            verify(exactly = 0) { provider.completeStream(any(), any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun closingRunningStreamsCancelsProviderAndDrainsBufferedEvents() = runTest {
        for (close in listOf("cancel", "handle", "plugin", "origin")) {
            val entered = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val provider = mockk<AIProvider>(relaxed = true)
            every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
                try {
                    repeat(3) { emit(AIStreamChunk.ToolCallDeclared("tool-$it")) }
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val service = service(provider = provider, scope = backgroundScope)
            val handleId = createHandle(service)
            val streamId = startStream(service, handleId)
            testScheduler.runCurrent()
            assertTrue(entered.isCompleted)

            when (close) {
                "cancel" -> service.cancel(pluginId, buildJsonObject { put("streamId", streamId) })
                "handle" -> service.close(pluginId, buildJsonObject { put("handleId", handleId) })
                "plugin" -> service.closePlugin(pluginId)
                else -> service.closeOrigin("process")
            }
            testScheduler.runCurrent()
            assertTrue(cancelled.isCompleted)

            for (cursor in 0..2) {
                val result = readBatch(service, streamId, cursor, maxEvents = 1)
                val event = result.getValue("events").jsonArray.single().jsonObject
                assertEquals("tool-$cursor", event.getValue("name").jsonPrimitive.content)
                assertEquals(cursor + 1, result.getValue("cursor").jsonPrimitive.int)
                if (cursor < 2) assertPendingBatch(result)
                else {
                    assertTrue(result.getValue("done").jsonPrimitive.boolean)
                    assertEquals("cancelled", result.getValue("status").jsonPrimitive.content)
                }
            }
        }
    }

    @Test
    fun cancelMarksStreamCancelled() = runBlocking {
        val provider = mockk<AIProvider>(relaxed = true)
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            emit(AIStreamChunk.TextDelta("partial"))
            kotlinx.coroutines.delay(30_000)
            emit(AIStreamChunk.Final(AIResponse(content = "done")))
        }
        val service = service(provider = provider)
        val handleId = createHandle(service)
        val streamId = startStream(service, handleId)

        // 先读到第一段文本，确保请求已经真正开始。
        val first = service.read(pluginId, buildJsonObject {
            put("streamId", streamId)
            put("cursor", 0)
            put("waitMs", 2_000)
        }).jsonObject
        assertTrue(first.getValue("events").jsonArray.isNotEmpty())

        service.cancel(pluginId, buildJsonObject { put("streamId", streamId) })

        val after = service.read(pluginId, buildJsonObject {
            put("streamId", streamId)
            put("cursor", first.getValue("cursor").jsonPrimitive.int)
            put("waitMs", 1_000)
        }).jsonObject
        assertTrue(after.getValue("done").jsonPrimitive.boolean)
        assertEquals("cancelled", after.getValue("status").jsonPrimitive.content)
    }
}
