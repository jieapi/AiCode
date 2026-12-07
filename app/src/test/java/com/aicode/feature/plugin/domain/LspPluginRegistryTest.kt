package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginRegistryStore
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LspPluginRegistryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var registryFile: File
    private var now = 1_000L

    @Before
    fun setUp() {
        root = File(tmp.root, "plugins")
        registryFile = File(tmp.root, "filesDir/plugin-registry.json")
    }

    private fun newManager() = PluginManager(
        root, PluginApi.VERSION, { now++ }, registryFile, stagingDir = File(root, "staging")
    )

    private suspend fun installAndEnable(
        manager: PluginManager,
        bytes: ByteArray = PluginFixtures.languageServerPackage()
    ) {
        val preview = manager.preview(ByteArrayInputStream(bytes)) as PluginPreviewResult.Ready
        assertTrue(manager.install(preview.preview.token) is PluginInstallResult.Installed)
        assertTrue(manager.setEnabled(PluginFixtures.LSP_PLUGIN_ID, true))
    }

    @Test
    fun servers_publishesActiveLanguageServerWithoutRuntime() = runTest {
        val manager = newManager()
        installAndEnable(manager)
        val spec = LspPluginRegistry(manager).servers.first().single()

        assertEquals("community.lsp-demo:gopls", spec.id)
        assertEquals("Gopls", spec.name)
        assertEquals("go", spec.languageId)
        assertEquals(setOf("go"), spec.extensions)
        assertEquals(emptySet<String>(), spec.filenames)
        assertEquals(listOf("gopls", "serve"), spec.command)
        assertNotNull(spec.initializationOptions)
        assertEquals("{\"staticcheck\":true}", spec.settings.getValue("gopls").toString())
        assertNotNull(spec.pluginRevision)
        assertTrue(manager.plugins.value.single().content.runtime == null)
    }

    @Test
    fun servers_firstEmissionLoadsRegistryOnIo() = runTest {
        installAndEnable(newManager())
        val coldManager = newManager()
        assertFalse(coldManager.isLoaded.value)

        val spec = LspPluginRegistry(coldManager).servers.first().single()

        assertEquals("community.lsp-demo:gopls", spec.id)
        assertTrue(coldManager.isLoaded.value)
    }

    @Test
    fun isCurrent_tracksEnabledStateRevisionAndExecutionDescription() = runTest {
        val manager = newManager()
        installAndEnable(manager)
        val registry = LspPluginRegistry(manager)
        val spec = registry.servers.first().single()

        assertTrue(registry.isCurrent(spec))
        // 本地化显示名不属于执行身份，语言区域变化不应使授权失效。
        assertTrue(registry.isCurrent(spec.copy(name = "Gopls (renamed)")))
        assertFalse(registry.isCurrent(spec.copy(command = listOf("gopls", "serve", "--debug"))))
        assertFalse(registry.isCurrent(spec.copy(pluginRevision = "stale")))
        assertFalse(registry.isCurrent(spec.copy(id = "other.plugin:go")))

        assertTrue(manager.setEnabled(PluginFixtures.LSP_PLUGIN_ID, false))
        assertFalse(registry.isCurrent(spec))
        assertTrue(registry.servers.first().isEmpty())

        assertTrue(manager.setEnabled(PluginFixtures.LSP_PLUGIN_ID, true))
        assertTrue(registry.isCurrent(spec))
    }

    @Test
    fun servers_switchesToNewRevisionAfterReplacementAndClearsAfterUninstall() = runTest {
        val manager = newManager()
        installAndEnable(manager)
        val registry = LspPluginRegistry(manager)
        val oldSpec = registry.servers.first().single()

        installAndEnable(manager, PluginFixtures.languageServerPackage("2.0.0"))
        val newSpec = registry.servers.first().single()

        assertEquals(oldSpec.id, newSpec.id)
        assertTrue(oldSpec.pluginRevision != newSpec.pluginRevision)
        assertFalse(registry.isCurrent(oldSpec))
        assertTrue(registry.isCurrent(newSpec))

        assertTrue(manager.uninstall(PluginFixtures.LSP_PLUGIN_ID))
        assertFalse(registry.isCurrent(newSpec))
        assertTrue(registry.servers.first().isEmpty())
    }

    @Test
    fun servers_failsClosedForRecordsWithoutInstallRevision() = runTest {
        val manager = newManager()
        installAndEnable(manager)
        val spec = LspPluginRegistry(manager).servers.first().single()

        val store = PluginRegistryStore(registryFile)
        store.save(store.load().map { it.copy(installRevision = null) })

        val coldManager = newManager()
        val registry = LspPluginRegistry(coldManager)
        assertTrue(registry.servers.first().isEmpty())
        assertFalse(registry.isCurrent(spec))
    }
}