package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginRegistryStore
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerStorageTest : PluginManagerTestBase() {

    @Test
    fun failedRegistryWrite_rollsBackAndKeepsStagedPackageForRetry() = runTest {
        val preview = previewOf()
        val registry = blockRegistryWrites()

        val failed = manager.install(preview.token)
        check(failed is PluginInstallResult.Failed)
        assertEquals(PluginErrorCode.STORAGE_FAILED, failed.error.code)
        assertFalse("写记录失败不能留下已安装目录", File(root, "installed/community.demo-kit").exists())
        assertTrue(manager.plugins.value.isEmpty())
        assertTrue(manager.activeSkills().isEmpty())

        registry.deleteRecursively()
        assertTrue("暂存包保留，修好后可以直接重试", manager.install(preview.token) is PluginInstallResult.Installed)
        check(manager.setEnabled(PluginFixtures.PLUGIN_ID, true))
        assertEquals(skillName, manager.activeSkills().single().name)
    }

    @Test
    fun failedRegistryWrite_restoresPreviousVersionOnReplace() = runTest {
        installAndEnable()
        val v2 = previewOf(PluginFixtures.validPackage(manifest = PluginFixtures.manifest(version = "1.1.0")))
        blockRegistryWrites()

        val failed = manager.install(v2.token)
        check(failed is PluginInstallResult.Failed)
        assertTrue(
            "旧版本必须原样留在安装目录",
            File(root, "installed/community.demo-kit/plugin.json").readText().contains("\"version\": \"1.0.0\"")
        )
        assertFalse(File(root, "installed/community.demo-kit.replaced").exists())
        assertEquals("1.0.0", manager.plugins.value.single().record.version)
        assertEquals(skillName, manager.activeSkills().single().name)
    }

    @Test
    fun registryFile_isNeverWrittenIntoPluginPackageDirectory() = runTest {
        installAndEnable()
        assertTrue(registryFile.isFile)
        assertFalse(File(root, "registry.json").exists())
        assertFalse(File(root, "installed/community.demo-kit/registry.json").exists())
        assertFalse(File(registryFile.parentFile, "${registryFile.name}.tmp").exists())
        assertFalse(File(registryFile.parentFile, "${registryFile.name}.install").exists())
    }

    @Test
    fun corruptRegistry_isBackedUpAndPreservesInstalledDirectories() = runTest {
        installAndEnable()
        registryFile.writeText("{ not json")
        val restarted = newManager().also { it.ensureLoaded() }
        assertTrue(restarted.plugins.value.isEmpty())
        assertTrue(requireNotNull(registryFile.parentFile).listFiles().orEmpty().any {
            it.name.startsWith("${registryFile.name}.corrupt-")
        })
        // registry 解析失败不能触发 sweep；目录留待用户恢复或重新导入
        assertTrue(File(root, "installed/community.demo-kit").isDirectory)

        // 下一次启动时 registry 文件已不存在，但损坏备份仍在，也不能 sweep
        val restartedAgain = newManager().also { it.ensureLoaded() }
        assertTrue(File(root, "installed/community.demo-kit").isDirectory)
    }

    @Test
    fun uninstall_nestedLinks_preservesExternalTargetsAndRemovesDanglingLinks() = runTest {
        installAndEnable()
        val external = externalTarget()
        link(File(root, "installed/community.demo-kit/node_modules/external"), external)
        link(File(manager.dataDirFor(PluginFixtures.PLUGIN_ID), "external"), external)
        link(File(manager.dataDirFor(PluginFixtures.PLUGIN_ID), "dangling"), File(tmp.root, "missing"))

        assertTrue(manager.uninstall(PluginFixtures.PLUGIN_ID))

        assertEquals("external content", File(external, "keep.txt").readText())
        assertFalse(Files.exists(manager.dataDirFor(PluginFixtures.PLUGIN_ID).toPath(), NOFOLLOW_LINKS))
        assertFalse(File(root, "installed/community.demo-kit").exists())
    }

    @Test
    fun uninstall_directoryLinks_removesOnlyLinks() = runTest {
        installAndEnable()
        val installed = File(root, "installed/community.demo-kit")
        val externalPackage = File(tmp.root, "external-package")
        Files.move(installed.toPath(), externalPackage.toPath())
        val externalData = externalTarget()
        link(installed, externalPackage)
        val data = manager.dataDirFor(PluginFixtures.PLUGIN_ID)
        link(data, externalData)

        assertTrue(manager.uninstall(PluginFixtures.PLUGIN_ID))

        assertTrue(File(externalPackage, "plugin.json").isFile)
        assertEquals("external content", File(externalData, "keep.txt").readText())
        assertFalse(Files.exists(installed.toPath(), NOFOLLOW_LINKS))
        assertFalse(Files.exists(data.toPath(), NOFOLLOW_LINKS))
    }

    @Test
    fun uninstall_cleanupFailure_reportsFalseButKeepsPublishedStateConsistentWithRegistry() = runTest {
        installAndEnable()
        val external = externalTarget()
        val data = File(external, PluginFixtures.PLUGIN_ID).apply { mkdirs() }
        File(data, "keep.txt").writeText("plugin data")
        link(File(root, "data"), external)

        assertFalse(manager.uninstall(PluginFixtures.PLUGIN_ID))

        assertEquals("plugin data", File(data, "keep.txt").readText())
        assertTrue(manager.plugins.value.isEmpty())
        assertTrue(PluginRegistryStore(registryFile).load().isEmpty())
    }

    @Test
    fun reinstallAfterFailedUninstall_requiresResidualDataCleanup() = runTest {
        installAndEnable()
        val external = externalTarget()
        val residualData = File(external, PluginFixtures.PLUGIN_ID).apply { mkdirs() }
        File(residualData, "secret.txt").writeText("old data")
        val dataRoot = File(root, "data")
        link(dataRoot, external)
        assertFalse(manager.uninstall(PluginFixtures.PLUGIN_ID))
        val replacement = previewOf()

        val blocked = manager.install(replacement.token)

        check(blocked is PluginInstallResult.Failed)
        assertEquals(PluginErrorCode.STORAGE_FAILED, blocked.error.code)
        assertTrue(manager.plugins.value.isEmpty())
        assertEquals("old data", File(residualData, "secret.txt").readText())
        Files.delete(dataRoot.toPath())
        Files.move(external.toPath(), dataRoot.toPath())
        assertTrue(manager.install(replacement.token) is PluginInstallResult.Installed)
        assertFalse(manager.dataDirFor(PluginFixtures.PLUGIN_ID).exists())
    }

    @Test
    fun newInstall_cleansResidualDataLinksBeforeRegisteringPackage() = runTest {
        val external = externalTarget()
        val data = manager.dataDirFor(PluginFixtures.PLUGIN_ID)
        link(File(data, "external"), external)
        File(data, "secret.txt").writeText("old data")
        val preview = previewOf()

        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)

        assertFalse(data.exists())
        assertEquals("external content", File(external, "keep.txt").readText())
    }

    @Test
    fun startup_cleanupLinksInStagingBackupsAndOrphans_preservesExternalContents() = runTest {
        installAndEnable()
        val external = externalTarget()
        val staging = File(root, "staging")
        assertTrue(staging.delete())
        link(staging, external)
        val orphan = File(root, "installed/community.orphan")
        val nested = File(root, "installed/community.nested/external")
        val backup = File(root, "installed/community.demo-kit.replaced")
        val dangling = File(root, "installed/community.dangling")
        link(orphan, external)
        link(nested, external)
        link(backup, external)
        link(dangling, File(tmp.root, "missing"))

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertEquals("external content", File(external, "keep.txt").readText())
        listOf(staging, orphan, requireNotNull(nested.parentFile), backup, dangling).forEach {
            assertFalse(Files.exists(it.toPath(), NOFOLLOW_LINKS))
        }
    }

    @Test
    fun discard_stagingDirectoryLink_preservesExternalPackage() = runTest {
        val preview = previewOf()
        val staging = File(root, "staging/${preview.token}")
        val external = File(tmp.root, "external-staging")
        Files.move(staging.toPath(), external.toPath())
        link(staging, external)

        assertTrue(manager.discard(preview.token))

        assertTrue(File(external, "plugin.json").isFile)
        assertFalse(Files.exists(staging.toPath(), NOFOLLOW_LINKS))
        assertTrue(manager.install(preview.token) is PluginInstallResult.Failed)
    }

    @Test
    fun failedStagingCleanup_doesNotInvalidateOtherPreviewTokens() = runTest {
        val preview = previewOf()
        val staging = File(root, "staging")
        val external = File(tmp.root, "external-staging-root")
        Files.move(staging.toPath(), external.toPath())
        link(staging, external)

        assertFalse(manager.discard(preview.token))
        val nextResult = manager.preview(ByteArrayInputStream(PluginFixtures.validPackage()))
        check(nextResult is PluginPreviewResult.Ready)
        assertTrue(File(external, "${preview.token}/plugin.json").isFile)
        assertTrue(File(external, "${nextResult.preview.token}/plugin.json").isFile)

        Files.delete(staging.toPath())
        Files.move(external.toPath(), staging.toPath())
        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        assertTrue(manager.discard(nextResult.preview.token))
    }

    @Test
    fun replacingPackage_cleansOldDependenciesWithoutFollowingLinks() = runTest {
        installAndEnable()
        val external = externalTarget()
        link(File(root, "installed/community.demo-kit/node_modules/external"), external)
        val replacement = previewOf(PluginFixtures.validPackage(manifest = PluginFixtures.manifest(version = "1.1.0")))

        assertTrue(manager.install(replacement.token) is PluginInstallResult.Installed)

        assertEquals("external content", File(external, "keep.txt").readText())
        assertFalse(File(root, "installed/community.demo-kit.replaced").exists())
        assertEquals("1.1.0", newManager().also { it.ensureLoaded() }.plugins.value.single().record.version)
    }
}
