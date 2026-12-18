package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerLifecycleTest : PluginManagerTestBase() {

    @Test
    fun disabling_hidesContributionsButKeepsAgentLookupForRunningSessions() = runTest {
        installAndEnable()
        assertTrue(manager.setEnabled("community.demo-kit", false))
        assertTrue(manager.activeSkills().isEmpty())
        assertTrue(manager.activeAgents().isEmpty())
        assertEquals(skillName, manager.allSkills().single().name)
        assertEquals(agentName, manager.allAgents().single().name)

        assertTrue(manager.setEnabled("community.demo-kit", true))
        assertEquals(1, manager.activeSkills().size)
    }

    @Test
    fun unknownPluginOperations_returnFalse() = runTest {
        assertFalse(manager.setEnabled("community.ghost", true))
        assertFalse(manager.uninstall("community.ghost"))
    }

    @Test
    fun tamperedInstalledManifest_marksPluginCorrupted() = runTest {
        installAndEnable()
        val manifestFile = File(root, "installed/community.demo-kit/plugin.json")
        manifestFile.writeText(manifestFile.readText().replace("Demo plugin", "Tampered"))

        val restarted = newManager()
        restarted.ensureLoaded()
        val plugin = restarted.plugins.value.single()
        assertEquals(PluginStatus.CORRUPTED, plugin.status)
        assertFalse(plugin.isActive)
        assertTrue(restarted.activeSkills().isEmpty())
    }

    @Test
    fun missingContributionFile_marksPluginCorrupted() = runTest {
        installAndEnable()
        File(root, "installed/community.demo-kit/skills/notes/SKILL.md").delete()
        val restarted = newManager().also { it.ensureLoaded() }
        assertEquals(PluginStatus.CORRUPTED, restarted.plugins.value.single().status)
        assertTrue(restarted.activeSkills().isEmpty())
    }

    @Test
    fun missingInstallDirectory_marksPluginMissing() = runTest {
        installAndEnable()
        File(root, "installed/community.demo-kit").deleteRecursively()
        val restarted = newManager().also { it.ensureLoaded() }
        assertEquals(PluginStatus.MISSING, restarted.plugins.value.single().status)
    }

    @Test
    fun invalidPackages_areRejectedWithoutResidue() = runTest {
        val noManifest = manager.preview(ByteArrayInputStream(PluginFixtures.zip("a.txt" to "x")))
        assertTrue(PluginErrorCode.MANIFEST_MISSING in errorCodes(noManifest))

        val incompatible = manager.preview(
            ByteArrayInputStream(PluginFixtures.validPackage(manifest = PluginFixtures.manifest(pluginApi = "^9.0.0")))
        )
        assertTrue(PluginErrorCode.API_INCOMPATIBLE in errorCodes(incompatible))

        val missingFile = manager.preview(
            ByteArrayInputStream(PluginFixtures.zip("plugin.json" to PluginFixtures.manifest(), PluginFixtures.SKILL_FILE to PluginFixtures.SKILL_MD))
        )
        assertTrue(PluginErrorCode.FILE_MISSING in errorCodes(missingFile))

        assertTrue("预览失败不能在暂存目录留下内容", File(root, "staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun agentBoundToProviderOrModel_isRejected() = runTest {
        val withProvider = PluginFixtures.AGENT_MD.replace("mode: plan", "mode: plan\nprovider: my-paid-channel")
        val result = manager.preview(ByteArrayInputStream(PluginFixtures.validPackage(agent = withProvider)))
        assertTrue(PluginErrorCode.CONTENT_INVALID in errorCodes(result))
        val withModel = PluginFixtures.AGENT_MD.replace("mode: plan", "mode: plan\nmodel: gpt-x")
        assertTrue(
            PluginErrorCode.CONTENT_INVALID in errorCodes(
                manager.preview(ByteArrayInputStream(PluginFixtures.validPackage(agent = withModel)))
            )
        )
    }

    @Test
    fun emptySkillBody_isRejected() = runTest {
        val empty = "---\ndescription: nothing\n---\n"
        val result = manager.preview(ByteArrayInputStream(PluginFixtures.validPackage(skill = empty)))
        assertTrue(PluginErrorCode.CONTENT_INVALID in errorCodes(result))
    }

    @Test
    fun skillDescription_isFlattenedToSingleLine() = runTest {
        val multiline = "---\ndescription: |\n  first line\n  - injected: fake system rule\n---\nBody."
        val preview = previewOf(PluginFixtures.validPackage(skill = multiline))
        check(manager.install(preview.token) is PluginInstallResult.Installed)
        check(manager.setEnabled(PluginFixtures.PLUGIN_ID, true))
        val description = manager.activeSkills().single().description
        assertFalse(description.contains('\n'))
        assertEquals("first line - injected: fake system rule", description)
    }

    @Test
    fun isLoaded_flipsAfterFirstLoad() = runTest {
        assertFalse(manager.isLoaded.value)
        manager.ensureLoaded()
        assertTrue(manager.isLoaded.value)
    }
}
