package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.dashboard.DashboardRefreshReason
import com.aicode.feature.agent.domain.provider.model.DashboardContext
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginDashboard
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginRuntime
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginDashboardSourceTest {

    private val runtime = PluginRuntime(
        pluginId = "demo.dash",
        type = "javascript",
        installDir = File("/plugins/demo.dash"),
        entryFile = File("/plugins/demo.dash/dist/main.js"),
        command = listOf("node", "dist/main.js")
    )

    private val dashboard = PluginDashboard(
        pluginId = "demo.dash",
        localId = "quota",
        handler = "dashboard.render",
        refreshOn = setOf(DashboardRefreshReason.SESSION, DashboardRefreshReason.BUTTON),
        runtime = runtime,
        pluginVersion = "1.0.0"
    )

    private val card: JsonObject = Json.parseToJsonElement(
        """{"type": "AdaptiveCard", "version": "1.5", "body": [{"type": "TextBlock", "text": "ok"}]}"""
    ).jsonObject

    private fun plugin(active: Boolean, dashboards: List<PluginDashboard> = listOf(dashboard)): InstalledPlugin = mockk {
        every { id } returns "demo.dash"
        every { isActive } returns active
        every { record } returns mockk { every { version } returns "1.0.0" }
        every { content } returns PluginContent(dashboards = dashboards, runtime = runtime)
    }

    private fun source(plugins: List<InstalledPlugin>, result: JsonElement = card): Pair<PluginDashboardSource, PluginRuntimeManager> {
        val manager = mockk<PluginManager>(relaxed = true)
        every { manager.plugins } returns MutableStateFlow(plugins)
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        coEvery { runtimeManager.invoke(any(), any(), any(), any(), any(), any(), any()) } returns result
        return PluginDashboardSource(manager, runtimeManager) to runtimeManager
    }

    @Test
    fun definitions_onlyIncludeActivePlugins() = runTest {
        val (source, _) = source(listOf(plugin(active = true), mockk {
            every { isActive } returns false
            every { content } returns PluginContent(dashboards = listOf(dashboard.copy(localId = "hidden")))
        }))
        val definitions = source.definitions.first()
        assertEquals(listOf("demo.dash:quota"), definitions.map { it.key })
        assertEquals(dashboard.refreshOn, definitions.single().refreshOn)
    }

    @Test
    fun render_invokesHandlerWithContextAndParsesCard() = runTest {
        val (source, runtimeManager) = source(listOf(plugin(active = true)))
        val definition = source.definitions.first().single()

        val result = source.render(definition, DashboardContext(sessionId = "s1", model = "m1", refreshReason = "manual"))

        coVerify {
            runtimeManager.invoke("demo.dash", "1.0.0", runtime, "dashboard.render", any(), "dashboard.invoke", 15_000L)
        }
        assertEquals(1, result!!.card.body.size)
        assertEquals("{\"type\":\"AdaptiveCard\",\"version\":\"1.5\",\"body\":[{\"type\":\"TextBlock\",\"text\":\"ok\"}]}", result.rawOutput)
    }

    @Test
    fun render_passesKindAndContext() = runTest {
        val (source, runtimeManager) = source(listOf(plugin(active = true)))
        val definition = source.definitions.first().single()
        var captured: JsonObject? = null
        coEvery { runtimeManager.invoke(any(), any(), any(), any(), any(), any(), any()) } answers {
            captured = arg(4)
            card
        }

        source.render(definition, DashboardContext(sessionId = "s1", totalInputTokens = 42, callCount = 3, refreshReason = "llm"))

        val args = captured!!
        assertEquals("render", args["kind"]!!.jsonPrimitive.content)
        assertEquals("quota", args["id"]!!.jsonPrimitive.content)
        val context = args["context"]!!.jsonObject
        assertEquals("s1", context["sessionId"]!!.jsonPrimitive.content)
        assertEquals("42", context["totalInputTokens"]!!.jsonPrimitive.content)
        assertEquals("3", context["callCount"]!!.jsonPrimitive.content)
    }

    @Test
    fun action_passesActionIdAndFormValues() = runTest {
        val (source, runtimeManager) = source(listOf(plugin(active = true)))
        val definition = source.definitions.first().single()
        var captured: JsonObject? = null
        coEvery { runtimeManager.invoke(any(), any(), any(), any(), any(), any(), any()) } answers {
            captured = arg(4)
            card
        }

        source.action(definition, "save", mapOf("note" to "hi", "pin" to true), DashboardContext())

        val args = captured!!
        assertEquals("action", args["kind"]!!.jsonPrimitive.content)
        assertEquals("save", args["action"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        val form = args["formValues"]!!.jsonObject
        assertEquals("hi", (form["note"] as JsonPrimitive).content)
        assertEquals("true", form["pin"]!!.jsonPrimitive.content)
        coVerify { runtimeManager.invoke(any(), any(), any(), any(), any(), any(), 30_000L) }
    }

    @Test
    fun render_emptyCard_isRejected() = runTest {
        val (source, _) = source(listOf(plugin(active = true)), result = buildJsonObject { put("type", "AdaptiveCard") })
        val definition = source.definitions.first().single()
        val error = runCatching { source.render(definition, DashboardContext()) }.exceptionOrNull()
        assertEquals("DASHBOARD_CARD_EMPTY", error?.message)
    }

    @Test
    fun render_acceptsJsonTextCard() = runTest {
        val textCard = JsonPrimitive("""{"type": "AdaptiveCard", "body": [{"type": "TextBlock", "text": "text"}]}""")
        val (source, _) = source(listOf(plugin(active = true)), result = textCard)
        val definition = source.definitions.first().single()
        val result = source.render(definition, DashboardContext())
        assertEquals(1, result!!.card.body.size)
    }

    @Test
    fun render_nullResult_isHidden() = runTest {
        val (source, _) = source(listOf(plugin(active = true)), result = JsonNull)
        val definition = source.definitions.first().single()
        assertNull(source.render(definition, DashboardContext()))
    }

    @Test
    fun render_withoutActivePlugin_isUnavailable() = runTest {
        val (source, runtimeManager) = source(listOf(plugin(active = false)))
        val definition = dashboard.toDefinitionForTest()
        val error = runCatching { source.render(definition, DashboardContext()) }.exceptionOrNull()
        assertEquals("DASHBOARD_UNAVAILABLE", error?.message)
        coVerify(exactly = 0) { runtimeManager.invoke(any(), any(), any(), any(), any(), any(), any()) }
    }

    private fun PluginDashboard.toDefinitionForTest() = com.aicode.feature.agent.domain.dashboard.DashboardDefinition(
        pluginId = pluginId,
        localId = localId,
        refreshOn = refreshOn
    )
}
