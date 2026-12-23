package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginRegistryStore
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerDevelopmentTest : PluginManagerTestBase() {

    private val developmentId = "dev-${PluginFixtures.PLUGIN_ID}"

    private fun writeDevProject(bytes: ByteArray = runtimePackage()): File = File(manager.devDir, "demo").apply {
        mkdirs()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val target = File(this, entry.name)
                if (entry.isDirectory) target.mkdirs() else {
                    target.parentFile?.mkdirs()
                    target.outputStream().use { zip.copyTo(it) }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    @Test
    fun development_coexistsWithPackageOfSameManifestId() = runTest {
        check(manager.install(previewOf(runtimePackage()).token) is PluginInstallResult.Installed)
        check(manager.setEnabled(PluginFixtures.PLUGIN_ID, true))
        val project = writeDevProject()
        File(project, "node_modules").mkdirs()

        assertTrue(manager.registerDevelopment(project.name) is DevRegistrationResult.Registered)

        val development = manager.plugins.value.single { it.record.sourceKind == SOURCE_DEVELOPMENT }
        assertEquals(developmentId, development.id)
        assertEquals(PluginStatus.OK, development.status)
        assertTrue(development.record.dependenciesReady)
        assertFalse(development.record.enabled)
        assertEquals(2, manager.plugins.value.size)
        assertEquals(PluginStatus.OK, manager.plugins.value.single { it.id == PluginFixtures.PLUGIN_ID }.status)
        assertFalse(File(root, "installed/$developmentId").exists())
        assertNotEquals(manager.dataDirFor(PluginFixtures.PLUGIN_ID), manager.dataDirFor(developmentId))

        assertTrue(manager.setEnabled(developmentId, true))
        assertEquals(
            setOf(skillName, "$developmentId:notes"),
            manager.activeSkills().map { it.name }.toSet()
        )

        val restarted = newManager().also { it.ensureLoaded() }
        assertEquals(2, restarted.plugins.value.size)
        assertTrue(restarted.plugins.value.single { it.id == developmentId }.isActive)
        assertTrue(restarted.plugins.value.single { it.id == PluginFixtures.PLUGIN_ID }.isActive)
    }

    @Test
    fun developmentDependencies_comeFromDevelopmentDirectory() = runTest {
        val project = writeDevProject()
        assertTrue(manager.registerDevelopment(project.name) is DevRegistrationResult.Registered)
        assertFalse(manager.plugins.value.single().record.dependenciesReady)

        File(project, "node_modules").mkdirs()
        assertTrue(manager.reloadDevelopment(project.name))
        assertTrue(manager.plugins.value.single().record.dependenciesReady)
    }

    @Test
    fun developmentReload_followsManifestChanges() = runTest {
        val project = writeDevProject()
        assertTrue(manager.registerDevelopment(project.name) is DevRegistrationResult.Registered)
        File(project, "plugin.json").writeText(
            File(project, "plugin.json").readText().replace("\"version\": \"1.0.0\"", "\"version\": \"1.1.0\"")
        )
        assertTrue(manager.reloadDevelopment(project.name))
        assertEquals("1.1.0", manager.plugins.value.single().record.version)
    }

    @Test
    fun uninstallingDevelopment_leavesPackageOfSameManifestIdUntouched() = runTest {
        check(manager.install(previewOf(runtimePackage()).token) is PluginInstallResult.Installed)
        check(manager.setEnabled(PluginFixtures.PLUGIN_ID, true))
        assertTrue(manager.registerDevelopment(writeDevProject().name) is DevRegistrationResult.Registered)

        assertTrue(manager.uninstall(developmentId))

        val remaining = manager.plugins.value.single()
        assertEquals(PluginFixtures.PLUGIN_ID, remaining.id)
        assertEquals(PluginStatus.OK, remaining.status)
        assertEquals(skillName, manager.activeSkills().single().name)
    }

    @Test
    fun legacyDevelopmentRecord_isUpgradedToPrefixedIdOnLoad() = runTest {
        check(manager.install(previewOf(runtimePackage()).token) is PluginInstallResult.Installed)
        val project = writeDevProject()
        File(project, "node_modules").mkdirs()
        val legacy = manager.plugins.value.single().record.copy(sourceKind = SOURCE_DEVELOPMENT, devDirName = project.name)
        PluginRegistryStore(registryFile).save(listOf(legacy))

        val restarted = newManager().also { it.ensureLoaded() }

        val upgraded = restarted.plugins.value.single()
        assertEquals(developmentId, upgraded.id)
        assertEquals(PluginStatus.OK, upgraded.status)
        assertTrue(upgraded.record.dependenciesReady)
    }

    @Test
    fun manifestIdsStartingWithDevelopmentPrefix_areRejected() {
        val parsed = PluginManifestParser.parse(
            PluginFixtures.manifest(extra = "").replace("\"id\": \"${PluginFixtures.PLUGIN_ID}\"", "\"id\": \"dev-${PluginFixtures.PLUGIN_ID}\"")
        ) as ManifestParseResult.Failure
        assertTrue(parsed.errors.any { it.code == PluginErrorCode.FIELD_INVALID && it.detail == "id" })
    }
}
