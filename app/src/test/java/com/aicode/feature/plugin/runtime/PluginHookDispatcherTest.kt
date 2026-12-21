package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginStatus
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginHookDispatcherTest : PluginHookDispatcherTestBase() {

    private fun displayPlugin(
        id: String,
        installRevision: String = "rev-$id"
    ): Pair<InstalledPlugin, PluginHook> {
        val pluginRuntime = runtimeRef.copy(
            pluginId = id,
            installDir = File("/tmp/$id"),
            entryFile = File("/tmp/$id/main.js")
        )
        val hook = PluginHook(
            pluginId = id,
            localId = "display",
            event = HookEventSpec.CHAT_MESSAGE_DISPLAY.event,
            handler = "hooks.display",
            runtime = pluginRuntime,
            mode = PluginHookModes.TRANSFORM
        )
        val pluginRecord = record.copy(
            id = id,
            installedAt = 1_000L + id.hashCode().toLong(),
            archiveSha256 = "archive-$id",
            manifestSha256 = "manifest-$id",
            installRevision = installRevision
        )
        val installed = InstalledPlugin(
            record = pluginRecord,
            status = PluginStatus.OK,
            manifest = mockk<PluginManifest>(relaxed = true),
            content = PluginContent(runtime = pluginRuntime, hooks = listOf(hook))
        )
        return installed to hook
    }

    private fun displayGrant(plugin: InstalledPlugin, grantedAt: Long = 2L) = PluginChatDisplayGrant(
        pluginId = plugin.id,
        pluginVersion = plugin.record.version,
        installRevision = plugin.record.installRevision,
        installedAt = plugin.record.installedAt,
        archiveSha256 = plugin.record.archiveSha256,
        grantedAt = grantedAt
    )

    private fun stubDisplayResult(plugin: InstalledPlugin, result: JsonElement) {
        coEvery {
            runtime.invoke(
                pluginId = plugin.id,
                version = plugin.record.version,
                runtime = requireNotNull(plugin.content.runtime),
                handler = "hooks.display",
                args = any(),
                method = "hook.invoke",
                timeoutMs = any()
            )
        } returns result
    }

    private fun displayResult(token: String, text: String) = JsonObject(
        mapOf(
            "replacements" to JsonArray(
                listOf(
                    JsonObject(
                        mapOf(
                            "token" to JsonPrimitive(token),
                            "text" to JsonPrimitive(text)
                        )
                    )
                )
            )
        )
    )

    private fun token(pluginId: String, opaqueId: String) =
        "{{AICODE_REDACT:$pluginId:$opaqueId}}"

    @Test
    fun chatDisplaySinglePluginAppliesReplacementsAndIgnoresLogs() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin)
        )
        val placeholder = token(PLUGIN_ID, "phone")
        coEvery {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        } returns JsonObject(
            mapOf(
                "replacements" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(placeholder),
                                "text" to JsonPrimitive("13800138000")
                            )
                        )
                    )
                ),
                "logs" to JsonArray(listOf(JsonPrimitive("must not be logged")))
            )
        )

        assertEquals(
            "call 13800138000",
            dispatcher.transformChatMessageDisplay("session-1", "message-1", "call $placeholder")
        )
        coVerify {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(plugin.content.runtime),
                handler = "hooks.display",
                args = match {
                    it.keys == setOf("sessionId", "messageId", "text") &&
                        it["sessionId"]?.jsonPrimitive?.content == "session-1" &&
                        it["messageId"]?.jsonPrimitive?.content == "message-1" &&
                        it["text"]?.jsonPrimitive?.content == "call $placeholder"
                },
                method = "hook.invoke",
                timeoutMs = match { it in 1L..2_000L }
            )
        }
    }

    @Test
    fun chatDisplaySinglePluginSkipsWithoutNamespaceToken() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin)
        )

        assertNull(dispatcher.transformChatMessageDisplay("session-1", "message-1", "no tokens here"))
        coVerify(exactly = 0) {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun chatDisplayMergesMultiplePluginReplacementsFromOriginalText() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(first),
            SECOND_PLUGIN_ID to displayGrant(second)
        )
        val firstToken = token(PLUGIN_ID, "phone")
        val secondToken = token(SECOND_PLUGIN_ID, "mail")
        val original = "A $firstToken B $secondToken"
        stubDisplayResult(first, displayResult(firstToken, "13800138000"))
        stubDisplayResult(second, displayResult(secondToken, "a@b.c"))

        assertEquals(
            "A 13800138000 B a@b.c",
            dispatcher.transformChatMessageDisplay("session-1", "message-1", original)
        )

        coVerify {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(first.content.runtime),
                handler = "hooks.display",
                args = match {
                    it.keys == setOf("sessionId", "messageId", "text") &&
                        it["text"]?.jsonPrimitive?.content == original
                },
                method = "hook.invoke",
                timeoutMs = match { it in 1L..2_000L }
            )
            runtime.invoke(
                pluginId = SECOND_PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(second.content.runtime),
                handler = "hooks.display",
                args = match { it["text"]?.jsonPrimitive?.content == original },
                method = "hook.invoke",
                timeoutMs = match { it in 1L..2_000L }
            )
        }
    }

    @Test
    fun chatDisplayOnlyCallsPluginsWhoseNamespaceTokenAppears() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(first),
            SECOND_PLUGIN_ID to displayGrant(second)
        )
        val firstToken = token(PLUGIN_ID, "phone")
        stubDisplayResult(first, displayResult(firstToken, "13800138000"))

        assertEquals(
            "A 13800138000",
            dispatcher.transformChatMessageDisplay("s", "m", "A $firstToken")
        )
        coVerify(exactly = 0) {
            runtime.invoke(
                pluginId = SECOND_PLUGIN_ID,
                version = any(),
                runtime = any(),
                handler = any(),
                args = any(),
                method = any(),
                timeoutMs = any()
            )
        }
    }

    @Test
    fun chatDisplayRejectsForgedOtherOwnerToken() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(first),
            SECOND_PLUGIN_ID to displayGrant(second)
        )
        val firstToken = token(PLUGIN_ID, "phone")
        val secondToken = token(SECOND_PLUGIN_ID, "mail")
        val original = "A $firstToken B $secondToken"
        coEvery {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(first.content.runtime),
                handler = "hooks.display",
                args = any(),
                method = "hook.invoke",
                timeoutMs = any()
            )
        } returns JsonObject(
            mapOf(
                "replacements" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(firstToken),
                                "text" to JsonPrimitive("13800138000")
                            )
                        ),
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(secondToken),
                                "text" to JsonPrimitive("forged")
                            )
                        )
                    )
                )
            )
        )
        stubDisplayResult(second, displayResult(secondToken, "a@b.c"))

        assertEquals(
            "A 13800138000 B a@b.c",
            dispatcher.transformChatMessageDisplay("s", "m", original)
        )
    }

    @Test
    fun chatDisplayDoesNotExpandReplacementTextRecursively() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin)
        )
        val firstToken = token(PLUGIN_ID, "first")
        val secondToken = token(PLUGIN_ID, "second")
        coEvery {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        } returns JsonObject(
            mapOf(
                "replacements" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(firstToken),
                                "text" to JsonPrimitive(secondToken)
                            )
                        ),
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(secondToken),
                                "text" to JsonPrimitive("must not appear")
                            )
                        )
                    )
                )
            )
        )

        assertEquals(
            "x $secondToken",
            dispatcher.transformChatMessageDisplay("s", "m", "x $firstToken")
        )
    }

    @Test
    fun chatDisplayIgnoresConflictingDuplicateTokenProposals() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin)
        )
        val token = token(PLUGIN_ID, "phone")
        coEvery {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        } returns JsonObject(
            mapOf(
                "replacements" to JsonArray(
                    listOf(
                        JsonObject(mapOf("token" to JsonPrimitive(token), "text" to JsonPrimitive("one"))),
                        JsonObject(mapOf("token" to JsonPrimitive(token), "text" to JsonPrimitive("two")))
                    )
                )
            )
        )

        assertNull(dispatcher.transformChatMessageDisplay("s", "m", "x $token"))
    }

    @Test
    fun chatDisplayDropsRevokedPluginButKeepsOtherReplacement() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        val firstToken = token(PLUGIN_ID, "phone")
        val secondToken = token(SECOND_PLUGIN_ID, "mail")
        coEvery { chatDisplayPermissions.current() } returnsMany listOf(
            mapOf(
                PLUGIN_ID to displayGrant(first),
                SECOND_PLUGIN_ID to displayGrant(second)
            ),
            mapOf(SECOND_PLUGIN_ID to displayGrant(second))
        )
        stubDisplayResult(first, displayResult(firstToken, "13800138000"))
        stubDisplayResult(second, displayResult(secondToken, "a@b.c"))

        assertEquals(
            "A $firstToken B a@b.c",
            dispatcher.transformChatMessageDisplay("s", "m", "A $firstToken B $secondToken")
        )
    }

    @Test
    fun chatDisplayKeepsStructuredReplacementWhenSecondGrantAppearsDuringCall() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        val firstToken = token(PLUGIN_ID, "phone")
        coEvery { chatDisplayPermissions.current() } returnsMany listOf(
            mapOf(PLUGIN_ID to displayGrant(first)),
            mapOf(
                PLUGIN_ID to displayGrant(first),
                SECOND_PLUGIN_ID to displayGrant(second)
            )
        )
        coEvery {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(first.content.runtime),
                handler = "hooks.display",
                args = any(),
                method = "hook.invoke",
                timeoutMs = any()
            )
        } returns JsonObject(
            mapOf(
                "replacements" to JsonArray(
                    listOf(
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(firstToken),
                                "text" to JsonPrimitive("13800138000")
                            )
                        )
                    )
                )
            )
        )

        assertEquals(
            "x 13800138000",
            dispatcher.transformChatMessageDisplay("s", "m", "x $firstToken")
        )
    }

    @Test
    fun chatDisplayKeepsOtherPluginWhenPeerFails() = runBlocking {
        val (first, firstHook) = displayPlugin(PLUGIN_ID)
        val (second, secondHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(first, second), listOf(firstHook, secondHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(first),
            SECOND_PLUGIN_ID to displayGrant(second)
        )
        val firstToken = token(PLUGIN_ID, "phone")
        val secondToken = token(SECOND_PLUGIN_ID, "mail")
        coEvery {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(first.content.runtime),
                handler = "hooks.display",
                args = any(),
                method = "hook.invoke",
                timeoutMs = any()
            )
        } throws IllegalStateException("boom")
        stubDisplayResult(second, displayResult(secondToken, "a@b.c"))

        assertEquals(
            "A $firstToken B a@b.c",
            dispatcher.transformChatMessageDisplay("s", "m", "A $firstToken B $secondToken")
        )
    }

    @Test
    fun chatDisplaySlowPluginTimeoutKeepsFastPluginOutput() = runBlocking {
        val (slow, slowHook) = displayPlugin(PLUGIN_ID)
        val (fast, fastHook) = displayPlugin(SECOND_PLUGIN_ID)
        stubPlugin(listOf(slow, fast), listOf(slowHook, fastHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(slow),
            SECOND_PLUGIN_ID to displayGrant(fast)
        )
        val slowToken = token(PLUGIN_ID, "slow")
        val fastToken = token(SECOND_PLUGIN_ID, "fast")
        coEvery {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = requireNotNull(slow.content.runtime),
                handler = "hooks.display",
                args = any(),
                method = "hook.invoke",
                timeoutMs = any()
            )
        } coAnswers {
            kotlinx.coroutines.delay(3_000L)
            displayResult(slowToken, "late")
        }
        stubDisplayResult(fast, displayResult(fastToken, "fast"))

        assertEquals(
            "x $slowToken y fast",
            dispatcher.transformChatMessageDisplay("s", "m", "x $slowToken y $fastToken")
        )
    }

    @Test
    fun chatDisplaySkipsObserveHook() = runBlocking {
        val (plugin, transformHook) = displayPlugin(PLUGIN_ID)
        val observeHook = transformHook.copy(mode = PluginHookModes.OBSERVE)
        val observePlugin = plugin.copy(content = plugin.content.copy(hooks = listOf(observeHook)))
        stubPlugin(listOf(observePlugin), listOf(observeHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(observePlugin)
        )

        assertNull(dispatcher.transformChatMessageDisplay("session-1", "message-1", "text"))
        coVerify(exactly = 0) {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun chatDisplaySkipsWhenGrantDoesNotMatchInstallRevision() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin).copy(installRevision = "other-revision")
        )

        assertNull(dispatcher.transformChatMessageDisplay("session-1", "message-1", "text"))
        coVerify(exactly = 0) {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun chatDisplayIgnoresResultWhenGrantChangesDuringCall() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        stubPlugin(listOf(plugin), listOf(displayHook))
        val grant = displayGrant(plugin)
        coEvery { chatDisplayPermissions.current() } returnsMany listOf(
            mapOf(PLUGIN_ID to grant),
            emptyMap()
        )
        stubDisplayResult(plugin, displayResult(token(PLUGIN_ID, "phone"), "restored"))

        assertNull(dispatcher.transformChatMessageDisplay("session-1", "message-1", "{{PHONE}}"))
    }

    @Test
    fun chatDisplayIgnoresResultWhenInstallGenerationChangesDuringCall() = runBlocking {
        val (plugin, displayHook) = displayPlugin(PLUGIN_ID)
        val pluginsFlow = MutableStateFlow(listOf(plugin))
        every { manager.ensureLoaded() } just Runs
        every { manager.plugins } returns pluginsFlow
        every { manager.activeHooks() } returns listOf(displayHook)
        coEvery { chatDisplayPermissions.current() } returns mapOf(
            PLUGIN_ID to displayGrant(plugin)
        )
        coEvery {
            runtime.invoke(any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            pluginsFlow.value = listOf(
                plugin.copy(record = plugin.record.copy(installRevision = "rev-reinstalled"))
            )
            displayResult(token(PLUGIN_ID, "phone"), "restored")
        }

        assertNull(
            dispatcher.transformChatMessageDisplay(
                "session-1",
                "message-1",
                "x ${token(PLUGIN_ID, "phone")}"
            )
        )
    }
}
