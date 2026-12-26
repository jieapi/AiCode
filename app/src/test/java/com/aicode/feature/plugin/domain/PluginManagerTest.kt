package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerTest : PluginManagerTestBase() {

    @Test
    fun install_leavesPluginDisabledUntilEnabled() = runTest {
        val before = manager.revision
        val preview = previewOf()
        check(manager.install(preview.token) is PluginInstallResult.Installed)

        val plugin = manager.plugins.value.single()
        assertEquals(PluginStatus.OK, plugin.status)
        assertFalse("新装默认停用", plugin.record.enabled)
        assertFalse(plugin.isActive)
        assertTrue(manager.activeSkills().isEmpty())
        assertTrue(manager.activeAgents().isEmpty())

        assertTrue(manager.setEnabled("community.demo-kit", true))
        val skill = manager.activeSkills().single()
        assertEquals(skillName, skill.name)
        assertEquals("Take project notes", skill.description)
        assertEquals("Use this skill to take notes.", skill.instructions)

        val agent = manager.activeAgents().single()
        assertEquals(agentName, agent.name)
        assertEquals("You are a builder.", agent.prompt)
        assertEquals(null, agent.providerId)
        assertEquals(null, agent.filePath)

        assertTrue(manager.plugins.value.single().isActive)
        assertTrue(manager.revision > before)
    }

    @Test
    fun install_withUnknownTokenIsExpired() = runTest {
        val result = manager.install("no-such-token")
        check(result is PluginInstallResult.Failed)
        assertEquals(PluginErrorCode.PREVIEW_EXPIRED, result.error.code)
    }

    @Test
    fun uninstall_removesRecordFilesAndContributions() = runTest {
        installAndEnable()
        assertTrue(File(root, "installed/community.demo-kit").isDirectory)
        assertTrue(manager.uninstall("community.demo-kit"))
        assertTrue(manager.plugins.value.isEmpty())
        assertTrue(manager.activeSkills().isEmpty())
        assertFalse(File(root, "installed/community.demo-kit").exists())
        assertTrue(newManager().also { it.ensureLoaded() }.plugins.value.isEmpty())
    }

    @Test
    fun legacyRoot_isMigratedOnLoad() = runTest {
        val legacy = File(tmp.root, "filesDir/plugins")
        val old = PluginManager(legacy, PluginApi.VERSION, { now++ })
        val preview = old.preview(ByteArrayInputStream(PluginFixtures.validPackage()))
        check(preview is PluginPreviewResult.Ready) { "旧目录预览应成功: $preview" }
        check(old.install(preview.preview.token) is PluginInstallResult.Installed)
        assertTrue(File(legacy, "registry.json").isFile)

        val newRoot = File(tmp.root, "aicode/plugins")
        val registry = File(tmp.root, "filesDir/plugin-registry.json")
        val migrated = PluginManager(newRoot, PluginApi.VERSION, { now++ }, registry, legacy)
        migrated.ensureLoaded()

        assertEquals(PluginStatus.OK, migrated.plugins.value.single().status)
        assertTrue(File(newRoot, "installed/community.demo-kit/plugin.json").isFile)
        assertTrue(registry.isFile)
        assertFalse(File(newRoot, "registry.json").exists())
        assertFalse(legacy.exists())
    }

    @Test
    fun state_survivesRestart() = runTest {
        installAndEnable()

        val restarted = newManager()
        assertEquals(skillName, restarted.activeSkills().single().name)
        val plugin = restarted.plugins.value.single()
        assertEquals("local", plugin.record.origin)
        assertEquals("1.0.0", plugin.record.version)
    }

    @Test
    fun reinstall_replacesPackageAndKeepsDeclaredContributionsActive() = runTest {
        installAndEnable()
        val data = File(manager.dataDirFor(PluginFixtures.PLUGIN_ID), "keep.txt").apply {
            requireNotNull(parentFile).mkdirs()
            writeText("existing data")
        }
        val v2 = PluginFixtures.validPackage(
            manifest = PluginFixtures.manifest(version = "1.1.0"),
            skill = PluginFixtures.SKILL_MD.replace("Use this skill", "Updated skill")
        )
        val preview = previewOf(v2)
        assertEquals("1.0.0", preview.installedVersion)

        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        val plugin = manager.plugins.value.single()
        assertEquals("1.1.0", plugin.record.version)
        assertTrue(plugin.isActive)
        assertTrue(manager.activeSkills().single().instructions.startsWith("Updated skill"))
        assertEquals("existing data", data.readText())
        assertFalse("替换后不应遗留备份目录", File(root, "installed/community.demo-kit.replaced").exists())
    }

    @Test
    fun replace_keepsDisabledStateAndRecordsNewOrigin() = runTest {
        installAndEnable()
        manager.setEnabled("community.demo-kit", false)

        val preview = previewOf(
            PluginFixtures.validPackage(manifest = PluginFixtures.manifest(version = "1.1.0"))
        )
        val origin = PluginInstallOrigin(
            kind = PluginInstallOrigin.KIND_INDEX,
            sourceId = "community.demo-index",
            sourceName = "Demo Index",
            indexUrl = "https://example.com/plugins.json",
            repository = "https://github.com/acme/demo-kit",
            official = false
        )
        assertTrue(manager.install(preview.token, origin) is PluginInstallResult.Installed)

        val plugin = manager.plugins.value.single()
        assertEquals("1.1.0", plugin.record.version)
        assertFalse("替换不能自动启用原本停用的插件", plugin.record.enabled)
        assertTrue(manager.activeSkills().isEmpty())
        assertEquals(PluginInstallOrigin.KIND_INDEX, plugin.record.origin)
        assertEquals("community.demo-index", plugin.record.sourceId)
        assertEquals("https://github.com/acme/demo-kit", plugin.record.repository)
        assertFalse(plugin.record.official)
    }

    @Test
    fun preview_exposesPreviousSourceForReplace() = runTest {
        val first = previewOf()
        assertNull(first.installedSourceId)
        assertNull(first.installedRepository)
        assertNull(first.installedOfficial)

        val origin = PluginInstallOrigin(
            kind = PluginInstallOrigin.KIND_INDEX,
            sourceId = "community.demo-index",
            sourceName = "Demo Index",
            indexUrl = "https://example.com/plugins.json",
            repository = "https://github.com/acme/demo-kit",
            official = true
        )
        check(manager.install(first.token, origin) is PluginInstallResult.Installed)

        val replace = previewOf(
            PluginFixtures.validPackage(manifest = PluginFixtures.manifest(version = "1.1.0"))
        )
        assertEquals("1.0.0", replace.installedVersion)
        assertEquals("community.demo-index", replace.installedSourceId)
        assertEquals("https://github.com/acme/demo-kit", replace.installedRepository)
        assertEquals(true, replace.installedOfficial)
    }

    @Test
    fun startup_sweepsOrphansAndStaging() = runTest {
        installAndEnable()
        File(root, "installed/community.orphan").mkdirs()
        File(root, "installed/community.demo-kit.replaced").mkdirs()
        File(root, "staging/leftover").mkdirs()

        newManager().ensureLoaded()
        assertTrue(File(root, "installed/community.demo-kit").isDirectory)
        assertFalse(File(root, "installed/community.orphan").exists())
        assertFalse(File(root, "installed/community.demo-kit.replaced").exists())
        assertFalse(File(root, "staging/leftover").exists())
    }

    @Test
    fun newPreview_keepsTokensIndependentlyUntilConsumed() = runTest {
        val first = previewOf()
        val second = previewOf()
        val firstDir = File(root, "staging/${first.token}")
        val secondDir = File(root, "staging/${second.token}")
        assertTrue(firstDir.isDirectory)
        assertTrue(secondDir.isDirectory)

        assertTrue(manager.install(first.token) is PluginInstallResult.Installed)
        assertFalse(firstDir.exists())
        assertTrue(secondDir.isDirectory)

        assertTrue(manager.discard(second.token))
        assertFalse(secondDir.exists())
        val result = manager.install(second.token)
        check(result is PluginInstallResult.Failed)
        assertEquals(PluginErrorCode.PREVIEW_EXPIRED, result.error.code)
    }

    @Test
    fun discard_removesStagingDirectory() = runTest {
        val preview = previewOf()
        assertTrue(File(root, "staging/${preview.token}").isDirectory)
        assertTrue(manager.discard(preview.token))
        assertFalse(File(root, "staging/${preview.token}").exists())
    }
}
