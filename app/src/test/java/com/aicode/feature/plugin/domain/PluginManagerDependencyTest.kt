package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.data.PluginRegistryStore
import com.aicode.feature.plugin.runtime.PluginDependencyPreparer
import com.aicode.feature.plugin.runtime.PluginDependencyResult
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerDependencyTest : PluginManagerTestBase() {

    @Test
    fun dependenciesReady_isPersistedAndSurvivesRestart() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = newManager(preparer)
        val preview = previewOf(runtimePackage())
        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        val hash = PluginPackageReader.sha256Hex(File(root, "installed/community.demo-kit/package.json").readBytes())
        coEvery { preparer.prepare(any()) } returns PluginDependencyResult.Ready(hash)

        assertEquals(PluginDependencyResult.Ready(hash), manager.prepareDependencies(PluginFixtures.PLUGIN_ID))

        val persisted = PluginRegistryStore(registryFile).load().single()
        assertTrue(persisted.dependenciesReady)
        assertEquals(hash, persisted.dependenciesHash)
        val restarted = newManager().also { it.ensureLoaded() }.plugins.value.single().record
        assertTrue(restarted.dependenciesReady)
        assertEquals(hash, restarted.dependenciesHash)
    }

    @Test
    fun dependencyFailure_clearsPersistedReadyState() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = newManager(preparer)
        val preview = previewOf(runtimePackage())
        check(manager.install(preview.token) is PluginInstallResult.Installed)
        val hash = PluginPackageReader.sha256Hex(File(root, "installed/community.demo-kit/package.json").readBytes())
        coEvery { preparer.prepare(any()) } returns PluginDependencyResult.Ready(hash)
        manager.prepareDependencies(PluginFixtures.PLUGIN_ID)
        coEvery { preparer.prepare(any()) } returns PluginDependencyResult.Failed("failed")

        assertTrue(manager.prepareDependencies(PluginFixtures.PLUGIN_ID) is PluginDependencyResult.Failed)

        val record = newManager().also { it.ensureLoaded() }.plugins.value.single().record
        assertFalse(record.dependenciesReady)
        assertNull(record.dependenciesHash)
    }

    @Test
    fun dependencyStateWriteFailure_doesNotReportReadyOrPublishUnsavedState() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = newManager(preparer)
        val preview = previewOf(runtimePackage())
        check(manager.install(preview.token) is PluginInstallResult.Installed)
        coEvery { preparer.prepare(any()) } returns PluginDependencyResult.Ready("hash")
        blockRegistryWrites()

        assertTrue(manager.prepareDependencies(PluginFixtures.PLUGIN_ID) is PluginDependencyResult.Failed)

        assertFalse(manager.plugins.value.single().record.dependenciesReady)
        assertNull(manager.plugins.value.single().record.dependenciesHash)
    }

    @Test
    fun oldDependencyResult_doesNotMarkSameManifestReplacementReady() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = newManager(preparer)
        val first = previewOf(runtimePackage())
        check(manager.install(first.token) is PluginInstallResult.Installed)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { preparer.prepare(any()) } coAnswers {
            started.complete(Unit)
            release.await()
            PluginDependencyResult.Ready("old-hash")
        }
        val preparation = async { manager.prepareDependencies(PluginFixtures.PLUGIN_ID) }
        started.await()
        val replacement = previewOf(runtimePackage("export const value = 'new';"))
        check(manager.install(replacement.token) is PluginInstallResult.Installed)
        val newRecord = manager.plugins.value.single().record
        release.complete(Unit)

        assertTrue(preparation.await() is PluginDependencyResult.Failed)
        assertEquals(newRecord, manager.plugins.value.single().record)
        val restarted = newManager().also { it.ensureLoaded() }.plugins.value.single().record
        assertFalse(restarted.dependenciesReady)
        assertNull(restarted.dependenciesHash)
    }

    @Test
    fun oldDependencyFailure_doesNotClearIdenticalReinstallReadyState() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = PluginManager(root, PluginApi.VERSION, { 1_000L }, registryFile, dependencyPreparer = preparer)
        val bytes = runtimePackage()
        val first = previewOf(bytes)
        check(manager.install(first.token) is PluginInstallResult.Installed)
        val oldRecord = manager.plugins.value.single().record
        val hash = PluginPackageReader.sha256Hex(File(root, "installed/community.demo-kit/package.json").readBytes())
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { preparer.prepare(any()) } coAnswers {
            started.complete(Unit)
            release.await()
            PluginDependencyResult.Failed("old failure")
        }
        val preparation = async { manager.prepareDependencies(PluginFixtures.PLUGIN_ID) }
        started.await()
        val replacement = previewOf(bytes)
        check(manager.install(replacement.token) is PluginInstallResult.Installed)
        val newRecord = manager.plugins.value.single().record
        assertEquals(oldRecord.installedAt, newRecord.installedAt)
        assertEquals(oldRecord.archiveSha256, newRecord.archiveSha256)
        assertFalse(oldRecord.installRevision == newRecord.installRevision)
        coEvery { preparer.prepare(any()) } returns PluginDependencyResult.Ready(hash)
        assertTrue(manager.prepareDependencies(PluginFixtures.PLUGIN_ID) is PluginDependencyResult.Ready)
        release.complete(Unit)

        assertTrue(preparation.await() is PluginDependencyResult.Failed)
        val restarted = newManager().also { it.ensureLoaded() }.plugins.value.single().record
        assertTrue(restarted.dependenciesReady)
        assertEquals(hash, restarted.dependenciesHash)
        assertEquals(newRecord.installRevision, restarted.installRevision)
    }

    @Test
    fun oldDependencyResult_afterUninstallDoesNotReintroduceRecord() = runTest {
        val preparer = mockk<PluginDependencyPreparer>()
        manager = newManager(preparer)
        val first = previewOf(runtimePackage())
        check(manager.install(first.token) is PluginInstallResult.Installed)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { preparer.prepare(any()) } coAnswers {
            started.complete(Unit)
            release.await()
            PluginDependencyResult.Ready("old-hash")
        }
        val preparation = async { manager.prepareDependencies(PluginFixtures.PLUGIN_ID) }
        started.await()
        assertTrue(manager.uninstall(PluginFixtures.PLUGIN_ID))
        release.complete(Unit)

        assertTrue(preparation.await() is PluginDependencyResult.Failed)
        assertTrue(manager.plugins.value.isEmpty())
        assertTrue(PluginRegistryStore(registryFile).load().isEmpty())
    }
}
