package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginInstallTransaction
import com.aicode.feature.plugin.data.PluginRegistryStore
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerTransactionTest : PluginManagerTestBase() {

    @Test
    fun sameManifestReplacement_beforeRegistryCommit_restoresOldScript() = runTest {
        checkSameManifestRecovery(committed = false)
    }

    @Test
    fun sameManifestReplacement_afterRegistryCommit_keepsNewScript() = runTest {
        checkSameManifestRecovery(committed = true)
    }

    @Test
    fun transactionBeforeFirstMove_keepsCurrentInstallation() = runTest {
        installAndEnable()
        val store = PluginRegistryStore(registryFile)
        store.saveInstallTransaction(PluginInstallTransaction(PluginFixtures.PLUGIN_ID, "not-committed", true))

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertEquals(skillName, restarted.activeSkills().single().name)
        assertNull(store.loadInstallTransaction())
    }

    @Test
    fun interruptedNewInstall_beforeRegistryCommit_removesUncommittedPackage() = runTest {
        val preview = previewOf()
        val staging = File(root, "staging/${preview.token}")
        val target = File(root, "installed/community.demo-kit")
        requireNotNull(target.parentFile).mkdirs()
        val store = PluginRegistryStore(registryFile)
        store.saveInstallTransaction(PluginInstallTransaction(PluginFixtures.PLUGIN_ID, "not-committed", false))
        Files.move(staging.toPath(), target.toPath())

        val restarted = newManager().also { it.ensureLoaded() }

        assertTrue(restarted.plugins.value.isEmpty())
        assertFalse(target.exists())
        assertNull(store.loadInstallTransaction())
    }

    @Test
    fun interruptedNewInstall_afterRegistryCommit_preservesPackage() = runTest {
        installAndEnable()
        val record = manager.plugins.value.single().record
        val store = PluginRegistryStore(registryFile)
        store.saveInstallTransaction(PluginInstallTransaction(record.id, record.installRevision!!, false))

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertEquals(record.installRevision, restarted.plugins.value.single().record.installRevision)
        assertNull(store.loadInstallTransaction())
    }

    @Test
    fun committedInstall_cleanupFailure_doesNotRollbackAndIsRetriedOnRestart() = runTest {
        installAndEnable()
        val replacement = previewOf(PluginFixtures.validPackage(manifest = PluginFixtures.manifest(version = "1.1.0")))
        val failingStore = spyk(PluginRegistryStore(registryFile))
        every { failingStore.clearInstallTransaction() } throws IOException("cleanup failed")
        PluginManager::class.java.getDeclaredField("store").apply {
            isAccessible = true
            set(manager, failingStore)
        }

        assertTrue(manager.install(replacement.token) is PluginInstallResult.Installed)
        assertEquals("1.1.0", manager.plugins.value.single().record.version)
        assertTrue(File(root, "installed/community.demo-kit/plugin.json").readText().contains("1.1.0"))
        verify(exactly = 1) { failingStore.clearInstallTransaction() }
        assertTrue(File(registryFile.parentFile, "${registryFile.name}.install").isFile)

        val store = PluginRegistryStore(registryFile)
        assertEquals("1.1.0", store.load().single().version)
        assertEquals(store.load().single().installRevision, store.loadInstallTransaction()!!.revision)
        val restarted = newManager().also { it.ensureLoaded() }
        assertEquals("1.1.0", restarted.plugins.value.single().record.version)
        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertNull(store.loadInstallTransaction())
    }

    @Test
    fun unreadableTransaction_preservesBackupsAndOrphansForRetry() = runTest {
        installAndEnable()
        val backup = File(root, "installed/community.demo-kit.replaced")
        val orphan = File(root, "installed/community.orphan").apply { mkdirs() }
        Files.move(File(root, "installed/community.demo-kit").toPath(), backup.toPath())
        val transaction = File(registryFile.parentFile, "${registryFile.name}.install")
        transaction.writeText("{ invalid")

        val restarted = newManager().also { it.ensureLoaded() }
        restarted.refresh()

        assertTrue(backup.isDirectory)
        assertTrue(orphan.isDirectory)
        assertTrue(transaction.isFile)
    }

    @Test
    fun legacyRegistryWithoutRevision_loadsAndCanBeReinstalled() = runTest {
        installAndEnable()
        val record = manager.plugins.value.single().record
        registryFile.writeText("""
            {"schema":4,"plugins":[{
              "id":"${record.id}","version":"${record.version}","enabled":true,
              "installedAt":${record.installedAt},"origin":"local",
              "archiveSha256":"${record.archiveSha256}","manifestSha256":"${record.manifestSha256}"
            }]}
        """.trimIndent())
        manager = newManager().also { it.ensureLoaded() }
        assertEquals(PluginStatus.OK, manager.plugins.value.single().status)
        assertNull(manager.plugins.value.single().record.installRevision)

        val next = previewOf()
        assertTrue(manager.install(next.token) is PluginInstallResult.Installed)

        assertTrue(manager.plugins.value.single().record.installRevision != null)
        assertEquals(PluginStatus.OK, newManager().also { it.ensureLoaded() }.plugins.value.single().status)
    }

    @Test
    fun legacySameManifestReplacement_withoutTransaction_prefersBackup() = runTest {
        installAndEnable()
        val installed = File(root, "installed/community.demo-kit")
        val backup = File(root, "installed/community.demo-kit.replaced")
        Files.move(installed.toPath(), backup.toPath())
        backup.copyRecursively(installed)
        File(installed, PluginFixtures.SKILL_FILE).writeText(PluginFixtures.SKILL_MD.replace("Use this skill", "Changed skill"))

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals("Use this skill to take notes.", restarted.activeSkills().single().instructions)
        assertFalse(backup.exists())
    }

    @Test
    fun interruptedUpgrade_afterMovingOldBeforeMovingNew_restoresBackup() = runTest {
        installAndEnable()
        val installed = File(root, "installed/community.demo-kit")
        val backup = File(root, "installed/community.demo-kit.replaced")
        val store = PluginRegistryStore(registryFile)
        store.saveInstallTransaction(PluginInstallTransaction(PluginFixtures.PLUGIN_ID, "not-committed", true))
        Files.move(installed.toPath(), backup.toPath())

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertTrue(installed.isDirectory)
        assertFalse(backup.exists())
        assertNull(store.loadInstallTransaction())
    }

    @Test
    fun interruptedInstall_restoresReplacedDirectory() = runTest {
        installAndEnable()
        val installed = File(root, "installed/community.demo-kit")
        val backup = File(root, "installed/community.demo-kit.replaced")
        assertTrue(installed.renameTo(backup))

        val restarted = newManager().also { it.ensureLoaded() }
        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertTrue(installed.isDirectory)
        assertFalse(backup.exists())
    }
}
