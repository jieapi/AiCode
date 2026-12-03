package com.aicode.feature.plugin.presentation

import com.aicode.feature.plugin.data.PluginChatDisplayGrant
import com.aicode.feature.plugin.data.PluginRecord
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginChatDisplayHook
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.PluginHookModes
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.domain.PluginStatus
import io.mockk.mockk
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginChatDisplayPermissionStateTest {

    @Test
    fun rowHiddenWhenPluginDoesNotDeclareTheTransformHook() {
        val plugin = plugin(id = "a.plugin", hooks = emptyList())

        val state = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = emptyMap()
        )

        assertFalse(state.visible)
    }

    @Test
    fun observeHookDoesNotGrantDisplayTransformPermission() {
        val plugin = plugin(
            id = "a.plugin",
            hooks = listOf(hook(id = "a.plugin", mode = PluginHookModes.OBSERVE))
        )

        val state = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = emptyMap()
        )

        assertFalse(state.visible)
    }

    @Test
    fun transformHookShowsRowAndGrantIsVersionBound() {
        val plugin = plugin(
            id = "a.plugin",
            version = "1.1.0",
            hooks = listOf(hook(id = "a.plugin"))
        )

        val stale = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = mapOf("a.plugin" to grant(pluginVersion = "1.0.0"))
        )
        val current = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = mapOf("a.plugin" to grant(pluginVersion = "1.1.0"))
        )

        assertTrue(stale.visible)
        assertFalse(stale.granted)
        assertTrue(current.granted)
    }

    @Test
    fun inactivePluginCannotKeepTheGrantOn() {
        val plugin = plugin(
            id = "a.plugin",
            active = false,
            hooks = listOf(hook(id = "a.plugin"))
        )

        val state = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = mapOf("a.plugin" to grant())
        )

        assertFalse(state.granted)
        assertFalse(state.enabled)
    }

    @Test
    fun sameVersionReinstallIsNotGranted() {
        val plugin = plugin(
            id = "a.plugin",
            installRevision = "revision-2",
            hooks = listOf(hook(id = "a.plugin"))
        )

        val state = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = mapOf("a.plugin" to grant(installRevision = "revision-1"))
        )

        assertTrue(state.visible)
        assertFalse(state.granted)
    }

    @Test
    fun grantForAnotherPluginDoesNotGrantThisPlugin() {
        val candidate = plugin(
            id = "second.plugin",
            hooks = listOf(hook(id = "second.plugin"))
        )

        val state = chatDisplayPermissionUiState(
            plugin = candidate,
            grants = mapOf("first.plugin" to grant(pluginId = "first.plugin"))
        )

        assertTrue(state.visible)
        assertFalse(state.granted)
    }

    @Test
    fun multiplePluginsCanBeGrantedIndependently() {
        val first = plugin(
            id = "first.plugin",
            hooks = listOf(hook(id = "first.plugin"))
        )
        val second = plugin(
            id = "second.plugin",
            hooks = listOf(hook(id = "second.plugin"))
        )
        val grants = mapOf(
            "first.plugin" to grant(pluginId = "first.plugin"),
            "second.plugin" to grant(pluginId = "second.plugin")
        )

        val firstState = chatDisplayPermissionUiState(plugin = first, grants = grants)
        val secondState = chatDisplayPermissionUiState(plugin = second, grants = grants)

        assertTrue(firstState.granted)
        assertTrue(secondState.granted)
    }

    @Test
    fun ownGrantIsGranted() {
        val plugin = plugin(
            id = "a.plugin",
            hooks = listOf(hook(id = "a.plugin"))
        )

        val state = chatDisplayPermissionUiState(
            plugin = plugin,
            grants = mapOf("a.plugin" to grant())
        )

        assertTrue(state.granted)
        assertTrue(state.enabled)
        assertTrue(state.visible)
    }

    private fun plugin(
        id: String,
        version: String = "1.0.0",
        active: Boolean = true,
        installRevision: String? = "revision-1",
        installedAt: Long = 1L,
        archiveSha256: String = "archive",
        hooks: List<PluginHook>
    ): InstalledPlugin = InstalledPlugin(
        record = PluginRecord(
            id = id,
            version = version,
            enabled = true,
            installedAt = installedAt,
            origin = "local",
            archiveSha256 = archiveSha256,
            manifestSha256 = "manifest",
            installRevision = installRevision
        ),
        status = if (active) PluginStatus.OK else PluginStatus.INVALID,
        manifest = mockk<PluginManifest>(relaxed = true),
        content = PluginContent(hooks = hooks)
    )

    private fun grant(
        pluginId: String = "a.plugin",
        pluginVersion: String = "1.0.0",
        installRevision: String? = "revision-1",
        installedAt: Long = 1L,
        archiveSha256: String = "archive"
    ): PluginChatDisplayGrant = PluginChatDisplayGrant(
        pluginId = pluginId,
        pluginVersion = pluginVersion,
        installRevision = installRevision,
        installedAt = installedAt,
        archiveSha256 = archiveSha256,
        grantedAt = 1L
    )

    private fun hook(
        id: String,
        mode: String = PluginHookModes.TRANSFORM
    ): PluginHook {
        val runtime = PluginRuntime(
            pluginId = id,
            type = "javascript",
            installDir = File("/tmp/$id"),
            entryFile = File("/tmp/$id/main.js"),
            command = listOf("node", "main.js")
        )
        return PluginHook(
            pluginId = id,
            localId = "display",
            event = PluginChatDisplayHook.EVENT,
            handler = "hooks.onDisplay",
            runtime = runtime,
            mode = mode
        )
    }
}