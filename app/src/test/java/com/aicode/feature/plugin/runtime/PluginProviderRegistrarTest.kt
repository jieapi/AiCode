package com.aicode.feature.plugin.runtime

import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.agent.domain.provider.PluginProviderIds

class PluginProviderRegistrarTest {

    private val pluginId = "demo.provider"
    private val stored = mutableListOf<AIProviderConfig>()

    private val providerRepository = mockk<AIProviderRepository>(relaxed = true) {
        every { getAllProviders() } answers { flowOf(stored.toList()) }
        coEvery { getProviderById(any()) } answers { stored.firstOrNull { it.id == firstArg<String>() } }
        coEvery { saveProvider(any()) } answers {
            val config = firstArg<AIProviderConfig>()
            stored.removeAll { it.id == config.id }
            stored += config
        }
        coEvery { deleteProviders(any()) } answers {
            val ids = firstArg<Collection<String>>().toSet()
            stored.removeAll { it.id in ids }
        }
    }

    private fun plugin(active: Boolean = true): InstalledPlugin = mockk {
        every { id } returns pluginId
        every { isActive } returns active
        every { content } returns PluginContent()
    }

    private fun registrarFor(plugin: InstalledPlugin = plugin()): PluginProviderRegistrar {
        val pluginManager = mockk<PluginManager>(relaxed = true) {
            every { plugins } returns MutableStateFlow(listOf(plugin))
            every { ensureLoaded() } just Runs
        }
        return PluginProviderRegistrar(pluginManager, providerRepository)
    }

    private fun spec(
        localId: String = "echo",
        format: String = "openai",
        baseUrl: String = "http://127.0.0.1:18080/v1",
        useResponseApi: Boolean = false,
        useResponseWebSocket: Boolean = false
    ) = PluginProviderSpec(
        localId = localId,
        name = "Demo $localId",
        format = format,
        baseUrl = baseUrl,
        useResponseApi = useResponseApi,
        useResponseWebSocket = useResponseWebSocket
    )

    @Test
    fun register_createsProviderForEachFormat() = runTest {
        val registrar = registrarFor()

        registrar.register(pluginId, spec("openai", "openai"))
        registrar.register(pluginId, spec("claude", "anthropic"))
        registrar.register(pluginId, spec("gemini", "gemini", useResponseApi = true))

        assertEquals(
            listOf(ProviderType.OPENAI, ProviderType.ANTHROPIC, ProviderType.GEMINI),
            stored.map { it.type }
        )
        assertTrue(stored.last().useResponseApi)
        assertEquals(PluginProviderRegistrar.PLACEHOLDER_API_KEY, stored.first().apiKey)
        assertTrue(stored.first().models.isEmpty())
        assertTrue(stored.first().isEnabled)
    }

    @Test
    fun register_updatesRoutingFieldsAndKeepsUserEdits() = runTest {
        stored += AIProviderConfig(
            id = "plugin:demo.provider:echo",
            name = "我改过的名字",
            type = ProviderType.OPENAI,
            apiKey = "secret",
            baseUrl = "http://127.0.0.1:9999/v1",
            defaultModel = "echo",
            models = listOf("echo"),
            selectedModel = "echo"
        )
        val registrar = registrarFor()

        registrar.register(
            pluginId,
            spec(baseUrl = "http://127.0.0.1:18080/v1", useResponseApi = true, useResponseWebSocket = true)
        )

        val saved = stored.single()
        assertEquals("我改过的名字", saved.name)
        assertEquals("secret", saved.apiKey)
        assertEquals(listOf("echo"), saved.models)
        assertEquals("http://127.0.0.1:18080/v1", saved.baseUrl)
        assertTrue(saved.useResponseApi)
        assertTrue(saved.useResponseWebSocket)
    }

    @Test
    fun register_ignoresResponseOptionsForAnthropicAndKeepsWebSocketForOpenAiOnly() = runTest {
        val registrar = registrarFor()

        registrar.register(pluginId, spec("claude", "anthropic", useResponseApi = true, useResponseWebSocket = true))
        registrar.register(pluginId, spec("gemini", "gemini", useResponseApi = true, useResponseWebSocket = true))

        assertFalse(stored[0].useResponseApi)
        assertFalse(stored[0].useResponseWebSocket)
        assertTrue(stored[1].useResponseApi)
        assertFalse(stored[1].useResponseWebSocket)
    }

    @Test
    fun register_rejectsInactivePlugin() = runTest {
        val failure = runCatching {
            registrarFor(plugin(active = false)).register(pluginId, spec())
        }.exceptionOrNull()

        assertTrue(failure is PluginHostException)
        assertEquals("PLUGIN_INACTIVE", (failure as PluginHostException).code)
    }

    @Test
    fun removeAll_deletesOnlyOwningPluginProviders() = runTest {
        stored += listOf(
            providerConfig("plugin:demo.provider:echo", "Echo", "http://127.0.0.1:1/v1"),
            providerConfig("plugin:demo.provider:chat", "Chat", "http://127.0.0.1:1/v1"),
            providerConfig("plugin:other.plugin:echo", "Other", "http://127.0.0.1:2/v1")
        )

        registrarFor().removeAll(pluginId)

        assertEquals(listOf("plugin:other.plugin:echo"), stored.map { it.id })
        coVerify(exactly = 1) { providerRepository.deleteProviders(any()) }
    }

    private fun providerConfig(id: String, name: String, baseUrl: String) = AIProviderConfig(
        id = id,
        name = name,
        type = ProviderType.OPENAI,
        apiKey = "plugin",
        baseUrl = baseUrl,
        defaultModel = ""
    )

    @Test
    fun ids_splitPluginAndLocalId() {
        assertEquals("demo.provider", PluginProviderIds.pluginIdOf("plugin:demo.provider:echo"))
        assertEquals("echo", PluginProviderIds.localIdOf("plugin:demo.provider:echo"))
        assertTrue(PluginProviderIds.isPluginId("plugin:demo.provider:echo"))
        assertTrue(PluginProviderIds.isValidLocalId("echo"))
        assertFalse(PluginProviderIds.isValidLocalId("1echo"))
        assertNull(PluginProviderIds.pluginIdOf("demo.provider:echo"))
        assertNull(PluginProviderIds.pluginIdOf("plugin:demo.provider"))
        assertNull(PluginProviderIds.localIdOf("plugin:demo.provider:"))
    }
}