package com.aicode.feature.plugin.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginManifest
import com.aicode.feature.plugin.domain.PluginStatus
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginChatDisplayPermissionRepositoryTest {

    @Test
    fun defaultHasNoGrants() = runBlocking {
        val repository = repository()

        assertTrue(repository.grants.first().isEmpty())
        assertTrue(repository.current().isEmpty())
    }

    @Test
    fun selectStoresRealInstallIdentity() = runBlocking {
        val repository = repository()
        val plugin = plugin(
            id = "a.plugin",
            version = "1.2.3",
            installRevision = "revision-1",
            installedAt = 100L,
            archiveSha256 = "archive-1"
        )

        repository.select(plugin, now = 42L)

        assertEquals(
            mapOf(
                "a.plugin" to PluginChatDisplayGrant(
                    pluginId = "a.plugin",
                    pluginVersion = "1.2.3",
                    installRevision = "revision-1",
                    installedAt = 100L,
                    archiveSha256 = "archive-1",
                    grantedAt = 42L
                )
            ),
            repository.current()
        )
    }

    @Test
    fun selectAddsIndependentGrantsForMultiplePlugins() = runBlocking {
        val repository = repository()

        repository.select(plugin(id = "first.plugin", version = "1.0.0"), now = 1L)
        repository.select(plugin(id = "second.plugin", version = "2.0.0"), now = 2L)

        assertEquals(
            setOf("first.plugin", "second.plugin"),
            repository.current().keys
        )
    }

    @Test
    fun selectSamePluginReplacesOnlyItsOwnGrant() = runBlocking {
        val repository = repository()

        repository.select(plugin(id = "first.plugin", version = "1.0.0"), now = 1L)
        repository.select(plugin(id = "second.plugin", version = "2.0.0"), now = 2L)
        repository.select(plugin(id = "first.plugin", version = "1.1.0"), now = 3L)

        val grants = repository.current()
        assertEquals(setOf("first.plugin", "second.plugin"), grants.keys)
        assertEquals("1.1.0", grants["first.plugin"]?.pluginVersion)
        assertEquals("2.0.0", grants["second.plugin"]?.pluginVersion)
    }

    @Test
    fun revokeOnlyClearsMatchingPlugin() = runBlocking {
        val repository = repository()
        repository.select(plugin(id = "active.plugin"), now = 1L)
        repository.select(plugin(id = "other.plugin"), now = 2L)

        repository.revoke("other.plugin")

        assertEquals(
            mapOf("active.plugin" to grant(pluginId = "active.plugin")),
            repository.current()
        )
    }

    @Test
    fun revokeClearsMatchingPlugin() = runBlocking {
        val repository = repository()
        repository.select(plugin(id = "active.plugin"), now = 1L)

        repository.revoke("active.plugin")

        assertTrue(repository.current().isEmpty())
    }

    @Test
    fun revokeMissingPluginKeepsAllGrants() = runBlocking {
        val repository = repository()
        repository.select(plugin(id = "first.plugin"), now = 1L)
        repository.select(plugin(id = "second.plugin"), now = 2L)

        repository.revoke("missing.plugin")

        assertEquals(setOf("first.plugin", "second.plugin"), repository.current().keys)
    }

    @Test
    fun corruptGrantFallsBackToNoGrant() = runBlocking {
        val key = stringPreferencesKey("grant")
        val repository = repository(
            FakePreferencesDataStore(mutablePreferencesOf(key to "{not-json"))
        )

        assertTrue(repository.current().isEmpty())
    }

    @Test
    fun grantMatchesSameInstallRevision() {
        val plugin = plugin(installRevision = "revision-1")
        val grant = grant(installRevision = "revision-1")

        assertTrue(grant.matches(plugin))
    }

    @Test
    fun sameVersionReinstallDoesNotReviveGrant() {
        val reinstalled = plugin(installRevision = "revision-2")
        val oldGrant = grant(installRevision = "revision-1")

        assertFalse(oldGrant.matches(reinstalled))
    }

    @Test
    fun grantWithoutInstallRevisionMatchesInstalledAtAndArchiveDigest() {
        val plugin = plugin(installRevision = null, installedAt = 10L, archiveSha256 = "archive-1")
        val matching = grant(
            installRevision = null,
            installedAt = 10L,
            archiveSha256 = "archive-1"
        )
        val replaced = plugin(installRevision = null, installedAt = 11L, archiveSha256 = "archive-2")
        val archiveChanged = grant(
            installRevision = null,
            installedAt = 10L,
            archiveSha256 = "archive-2"
        )

        assertTrue(matching.matches(plugin))
        assertFalse(matching.matches(replaced))
        assertFalse(archiveChanged.matches(plugin))
    }

    @Test
    fun versionMismatchNeverMatches() {
        val plugin = plugin(id = "a.plugin", version = "2.0.0", installRevision = "revision-1")

        assertFalse(grant(pluginId = "a.plugin", installRevision = "revision-1").matches(plugin))
        assertFalse(grant(pluginId = "other.plugin", installRevision = "revision-1").matches(plugin))
        assertFalse((null as PluginChatDisplayGrant?).matches(plugin))
    }

    private fun repository(
        dataStore: DataStore<Preferences> = FakePreferencesDataStore()
    ): PluginChatDisplayPermissionRepository = PluginChatDisplayPermissionRepository(dataStore)

    private fun plugin(
        id: String = "a.plugin",
        version: String = "1.0.0",
        installRevision: String? = "revision-1",
        installedAt: Long = 100L,
        archiveSha256: String = "archive-1"
    ): InstalledPlugin = InstalledPlugin(
        record = PluginRecord(
            id = id,
            version = version,
            enabled = true,
            installedAt = installedAt,
            origin = "local",
            archiveSha256 = archiveSha256,
            manifestSha256 = "manifest-1",
            installRevision = installRevision
        ),
        status = PluginStatus.OK,
        manifest = mockk<PluginManifest>(relaxed = true),
        content = PluginContent()
    )

    private fun grant(
        pluginId: String = "a.plugin",
        pluginVersion: String = "1.0.0",
        installRevision: String? = "revision-1",
        installedAt: Long = 100L,
        archiveSha256: String = "archive-1"
    ): PluginChatDisplayGrant = PluginChatDisplayGrant(
        pluginId = pluginId,
        pluginVersion = pluginVersion,
        installRevision = installRevision,
        installedAt = installedAt,
        archiveSha256 = archiveSha256,
        grantedAt = 1L
    )

    private class FakePreferencesDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)

        override val data: Flow<Preferences> = state

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences
        ): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }
}