package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.PluginChatDisplayPermissionRepository
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginChatDisplayHook
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.domain.PluginStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatMessageDisplayServiceTest {

    private val dispatcher = mockk<PluginHookDispatcher>()
    private val permissions = mockk<PluginChatDisplayPermissionRepository>()
    private val manager = mockk<PluginManager>()
    private val pluginFlow = MutableStateFlow<List<InstalledPlugin>>(emptyList())
    private val grantsFlow = MutableStateFlow<Map<String, PluginChatDisplayGrant>>(emptyMap())

    private val runtimeRef = PluginRuntime(
        pluginId = PLUGIN_ID,
        type = "javascript",
        installDir = File("/tmp/$PLUGIN_ID"),
        entryFile = File("/tmp/$PLUGIN_ID/main.js"),
        command = listOf("node", "main.js")
    )
    private val secondRuntimeRef = PluginRuntime(
        pluginId = SECOND_PLUGIN_ID,
        type = "javascript",
        installDir = File("/tmp/$SECOND_PLUGIN_ID"),
        entryFile = File("/tmp/$SECOND_PLUGIN_ID/main.js"),
        command = listOf("node", "main.js")
    )

    private fun plugin(
        id: String = PLUGIN_ID,
        installRevision: String = "revision-1"
    ): InstalledPlugin = InstalledPlugin(
        record = PluginRecord(
            id = id,
            version = "1.0.0",
            enabled = true,
            installedAt = 100L,
            origin = "local",
            archiveSha256 = "archive",
            manifestSha256 = "manifest",
            installRevision = installRevision
        ),
        status = PluginStatus.OK,
        manifest = mockk<PluginManifest>(relaxed = true),
        content = PluginContent(
            hooks = listOf(
                PluginHook(
                    pluginId = id,
                    localId = "display",
                    event = PluginChatDisplayHook.EVENT,
                    handler = "hooks.display",
                    runtime = if (id == PLUGIN_ID) runtimeRef else secondRuntimeRef,
                    mode = PluginHookModes.TRANSFORM
                )
            )
        )
    )

    private fun grant(pluginId: String = PLUGIN_ID): PluginChatDisplayGrant = PluginChatDisplayGrant(
        pluginId = pluginId,
        pluginVersion = "1.0.0",
        installRevision = "revision-1",
        installedAt = 100L,
        archiveSha256 = "archive",
        grantedAt = 1L
    )

    @Test
    fun queuedRequestsBeyondConcurrencyAreDrained() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        val firstGate = CompletableDeferred<String?>()
        var calls = 0
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } coAnswers {
            calls += 1
            if (calls == 1) firstGate.await() else "restored"
        }
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-0", "original-0")
        service.request("session-1", "message-1", "original-1")
        service.request("session-1", "message-2", "original-2")
        assertTrue(service.displays.value.isEmpty())

        firstGate.complete("restored")
        advanceUntilIdle()

        assertEquals(3, service.displays.value.size)
    }

    @Test
    fun noActiveGrantDoesNotCallPlugin() = runTest {
        val service = service()
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
        coVerify(exactly = 0) {
            dispatcher.transformChatMessageDisplay(any(), any(), any())
        }
    }

    @Test
    fun requestStoresPlainTextProjection() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()

        service.setSession("session-1")
        service.request("session-1", "message-1", "{{PHONE}}")
        advanceUntilIdle()

        val display = service.displays.value["message-1"]
        assertEquals("session-1", display?.sessionId)
        assertEquals("restored", display?.text)
        assertEquals("{{PHONE}}", display?.sourceText)
        coVerify(exactly = 1) {
            dispatcher.transformChatMessageDisplay("session-1", "message-1", "{{PHONE}}")
        }
    }

    @Test
    fun duplicateAndCachedRequestsCallPluginOnce() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-1", "original")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        coVerify(exactly = 1) {
            dispatcher.transformChatMessageDisplay("session-1", "message-1", "original")
        }
    }

    @Test
    fun failureKeepsOriginalAndDoesNotRetrySameText() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns null
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
        coVerify(exactly = 1) {
            dispatcher.transformChatMessageDisplay("session-1", "message-1", "original")
        }
    }

    @Test
    fun switchingSessionDropsInflightResult() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        val gate = CompletableDeferred<String?>()
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } coAnswers {
            gate.await()
        }
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        service.setSession("session-2")
        gate.complete("restored")
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
    }

    @Test
    fun revokingGrantClearsDisplaysAndCache() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } coAnswers {
            if (grantsFlow.value.isEmpty()) null else "restored"
        }
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertEquals("restored", service.displays.value["message-1"]?.text)

        grantsFlow.value = emptyMap()
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertTrue(service.displays.value.isEmpty())
        coVerify(exactly = 1) {
            dispatcher.transformChatMessageDisplay("session-1", "message-1", "original")
        }
    }

    @Test
    fun revokingOneOfTwoGrantsClearsAllDisplaysAndCache() = runTest {
        val service = service()
        grantsFlow.value = mapOf(
            PLUGIN_ID to grant(),
            SECOND_PLUGIN_ID to grant(pluginId = SECOND_PLUGIN_ID)
        )
        pluginFlow.value = listOf(plugin(), plugin(id = SECOND_PLUGIN_ID))
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-1", "original-1")
        service.request("session-1", "message-2", "original-2")
        advanceUntilIdle()
        assertEquals(2, service.displays.value.size)

        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
        assertTrue(service.active.value)
        service.request("session-1", "message-1", "original-1")
        advanceUntilIdle()
        assertEquals("restored", service.displays.value["message-1"]?.text)
        coVerify(exactly = 3) {
            dispatcher.transformChatMessageDisplay(any(), any(), any())
        }
    }

    @Test
    fun addingSecondGrantDiscardsInflightResultFromOldSet() = runTest {
        val service = service()
        val oldGate = CompletableDeferred<String?>()
        var calls = 0
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } coAnswers {
            calls += 1
            if (calls == 1) withContext(NonCancellable) { oldGate.await() } else "new"
        }
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        grantsFlow.value = mapOf(
            PLUGIN_ID to grant(),
            SECOND_PLUGIN_ID to grant(pluginId = SECOND_PLUGIN_ID)
        )
        pluginFlow.value = listOf(plugin(), plugin(id = SECOND_PLUGIN_ID))
        advanceUntilIdle()
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertEquals("new", service.displays.value["message-1"]?.text)

        oldGate.complete("old")
        advanceUntilIdle()

        assertEquals("new", service.displays.value["message-1"]?.text)
    }

    @Test
    fun abaGrantSwitchDiscardsLateOldResult() = runTest {
        val service = service()
        val oldGate = CompletableDeferred<String?>()
        var calls = 0
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } coAnswers {
            calls += 1
            if (calls == 1) withContext(NonCancellable) { oldGate.await() } else "new"
        }
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()

        grantsFlow.value = emptyMap()
        advanceUntilIdle()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        advanceUntilIdle()
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertEquals("new", service.displays.value["message-1"]?.text)

        oldGate.complete("old")
        advanceUntilIdle()

        assertEquals("new", service.displays.value["message-1"]?.text)
    }

    @Test
    fun cacheEvictionAlsoRemovesDisplayProjection() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()
        service.setSession("session-1")

        repeat(MAX_CACHED_MESSAGES + 1) { index ->
            service.request("session-1", "message-$index", "original-$index")
            advanceUntilIdle()
        }

        assertEquals(MAX_CACHED_MESSAGES, service.displays.value.size)
        assertTrue(service.displays.value["message-0"] == null)
        assertTrue(service.displays.value["message-$MAX_CACHED_MESSAGES"] != null)
    }

    @Test
    fun disablingPluginClearsDisplays() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertEquals("restored", service.displays.value["message-1"]?.text)

        pluginFlow.value = emptyList()
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
    }

    @Test
    fun sameVersionReinstallClearsDisplays() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        coEvery { dispatcher.transformChatMessageDisplay(any(), any(), any()) } returns "restored"
        advanceUntilIdle()
        service.setSession("session-1")
        service.request("session-1", "message-1", "original")
        advanceUntilIdle()
        assertEquals("restored", service.displays.value["message-1"]?.text)

        pluginFlow.value = listOf(plugin(installRevision = "revision-2"))
        advanceUntilIdle()

        assertTrue(service.displays.value.isEmpty())
    }

    @Test
    fun oversizedTextNeverReachesPlugin() = runTest {
        val service = service()
        grantsFlow.value = mapOf(PLUGIN_ID to grant())
        pluginFlow.value = listOf(plugin())
        advanceUntilIdle()
        service.setSession("session-1")

        service.request("session-1", "message-1", "x".repeat(PluginHookTransform.MAX_CHAT_DISPLAY_CHARS + 1))
        advanceUntilIdle()

        coVerify(exactly = 0) {
            dispatcher.transformChatMessageDisplay(any(), any(), any())
        }
    }

    private fun TestScope.service(): ChatMessageDisplayService {
        every { manager.plugins } returns pluginFlow
        every { permissions.grants } returns grantsFlow
        return ChatMessageDisplayService(
            dispatcher,
            permissions,
            manager,
            CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        )
    }

    private companion object {
        const val PLUGIN_ID = "test.chat-display"
        const val SECOND_PLUGIN_ID = "test.chat-display-2"
        const val MAX_CACHED_MESSAGES = 128
    }
}