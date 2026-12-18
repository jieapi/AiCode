package com.aicode.feature.plugin.domain

import com.aicode.core.theme.ThemePackSlot
import com.aicode.feature.plugin.PluginFixtures
import io.mockk.coVerify
import io.mockk.verify
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManagerPreviewTest : PluginManagerTestBase() {

    @Test
    fun preview_describesPackageWithoutInstalling() = runTest {
        val preview = previewOf()
        assertEquals("community.demo-kit", preview.manifest.id)
        assertEquals(1, preview.content.skills.size)
        assertEquals(skillName, preview.content.skills.single().skill.name)
        assertEquals(agentName, preview.content.agents.single().definition.name)
        assertEquals(null, preview.installedVersion)
        assertTrue(manager.plugins.value.isEmpty())
        assertTrue(manager.activeSkills().isEmpty())
    }

    @Test
    fun themePreview_loadsOnlyDeclaredResources() = runTest {
        val preview = previewOf(PluginFixtures.zip(
            "plugin.json" to PluginFixtures.themeManifest(),
            PluginFixtures.THEME_FILE to PluginFixtures.THEME_JSON,
            "images/extra.webp" to "未引用图片"
        ))
        assertEquals("${PluginFixtures.PLUGIN_ID}:paper", preview.content.themes.single().key)
        assertEquals("纸庭", preview.content.themes.single().spec.name)
        assertNull(preview.content.runtime)
        assertTrue(preview.content.hooks.isEmpty())
        assertTrue(preview.content.uiEntries.isEmpty())
    }

    @Test
    fun themePreview_rejectsInvalidJsonAndUnsafeArchiveOrAssetPaths() = runTest {
        val manifest = PluginFixtures.themeManifest()
        val attemptedEscape = PluginFixtures.zip(
            "plugin.json" to manifest, PluginFixtures.THEME_FILE to PluginFixtures.THEME_JSON,
            "../escaped.png" to "not retained"
        )
        assertEquals(listOf(PluginErrorCode.ARCHIVE_UNSAFE_PATH), errorCodes(manager.preview(attemptedEscape.inputStream())))
        assertFalse(File(root, "staging/escaped.png").exists())
        for (theme in listOf(
            "{}",
            """{"schemaVersion":1,"name":"纸庭","iconColors":{"light":{"normal":"#FF000000"}}}""",
            """{"schemaVersion":1,"name":"纸庭","background":{"file":"../outside.jpg"}}""",
            """{"schemaVersion":1,"name":"纸庭","background":{"file":"https://example.com/image.jpg"}}""",
            """{"schemaVersion":1,"name":"纸庭","background":{"file":"absent.jpg"}}"""
        )) {
            assertEquals(
                listOf(PluginErrorCode.CONTENT_INVALID),
                errorCodes(manager.preview(PluginFixtures.themePackage(theme = theme).inputStream()))
            )
        }
    }

    @Test
    fun themeContent_rejectsAnAssetSymlinkOutsideThePackage() {
        val dir = tmp.newFolder()
        val outside = tmp.newFile("outside.jpg").apply { writeText("不是包内文件") }
        val theme = File(dir, PluginFixtures.THEME_FILE).apply { parentFile?.mkdirs() }
        theme.writeText("""{"schemaVersion":1,"name":"背景","background":{"file":"linked.jpg"}}""")
        Files.createSymbolicLink(File(dir, "linked.jpg").toPath(), outside.toPath())
        val manifest = (PluginManifestParser.parse(PluginFixtures.themeManifest()) as ManifestParseResult.Success).manifest
        val result = PluginContentLoader.load(dir, manifest) as ContentLoadResult.Failed
        assertEquals(listOf(PluginError(PluginErrorCode.CONTENT_INVALID, PluginFixtures.THEME_FILE)), result.errors)
    }

    @Test
    fun themePreview_cannotBeSideloadedOrBoundToDevelopment() = runTest {
        val bytes = PluginFixtures.zip("plugin.json" to PluginFixtures.themeManifest())
        assertEquals(
            listOf(PluginErrorCode.THEME_DEV_UNSUPPORTED),
            errorCodes(manager.preview(bytes.inputStream(), development = true))
        )
        installAndEnable()
        val project = File(manager.devDir, "paper").apply { mkdirs() }
        File(project, "plugin.json").writeText(PluginFixtures.themeManifest())
        assertFalse(manager.bindDevelopment(PluginFixtures.PLUGIN_ID, project.name))
        assertEquals(skillName, manager.activeSkills().single().name)
    }

    @Test
    fun themeInstall_appliesOnlyEnabledPreparedRevisionAndRemovesSelectionWhenDisabled() = runTest {
        val repository = mockThemeRepository()
        manager = newManager(themes = repository)
        val id = PluginFixtures.PLUGIN_ID
        val themeId = PluginFixtures.THEME_ID
        val slots = setOf(ThemePackSlot.ICONS)
        val preview = previewOf(PluginFixtures.themePackage())
        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        val installed = manager.plugins.value.single()
        val revision = checkNotNull(installed.record.installRevision)
        val theme = installed.content.themes.single()
        assertEquals(revision, theme.installRevision)
        assertTrue(installed.record.hasThemes)
        assertFalse(installed.isActive)
        assertFalse(manager.applyTheme(theme, slots))
        assertFalse(manager.applyTheme(preview.content.themes.single(), slots))
        assertTrue(manager.setEnabled(id, true))
        coVerify(exactly = 2) { repository.commitPluginChange<Unit>(id, emptyMap(), any()) }
        coVerify(exactly = 0) { repository.apply(any(), any()) }
        assertFalse(manager.applyTheme(theme.copy(localId = "unknown"), slots))
        assertFalse(manager.applyTheme(theme, setOf(ThemePackSlot.APP)))
        assertFalse(manager.applyTheme(theme, emptySet()))
        assertTrue(manager.applyTheme(theme, slots))
        coVerify(exactly = 1) { repository.apply(match { it.revision == revision && it.themeId == themeId }, slots) }

        File(root, "installed/$id/${PluginFixtures.THEME_FILE}").writeText("{}")
        val restarted = newManager(themes = repository).also { it.ensureLoaded() }
        assertEquals("纸庭", restarted.plugins.value.single().content.themes.single().spec.name)
        File(root, "installed/$id/plugin.json").writeText("{}")
        restarted.refresh()
        assertEquals(PluginStatus.CORRUPTED, restarted.plugins.value.single().status)
        assertFalse(restarted.applyTheme(theme, slots))
        assertTrue(restarted.setEnabled(id, false))
        coVerify(exactly = 3) { repository.commitPluginChange<Unit>(id, emptyMap(), any()) }
        assertTrue(restarted.uninstall(id))
        coVerify(exactly = 4) { repository.commitPluginChange<Unit>(id, emptyMap(), any()) }
        verify { repository.prunePrepared(id, null) }
    }

    @Test
    fun themeReplace_preservesThePreviousRevisionOnRegistryFailureAndReconcilesOnRetry() = runTest {
        val repository = mockThemeRepository()
        manager = newManager(themes = repository)
        val id = PluginFixtures.PLUGIN_ID
        val themeId = PluginFixtures.THEME_ID
        val first = previewOf(PluginFixtures.themePackage())
        assertTrue(manager.install(first.token) is PluginInstallResult.Installed)
        assertTrue(manager.setEnabled(id, true))
        val oldRevision = checkNotNull(manager.plugins.value.single().record.installRevision)
        val newTheme = PluginFixtures.THEME_JSON.replace("纸庭", "新主题")
        val preview = previewOf(PluginFixtures.themePackage(version = "1.1.0", theme = newTheme))

        val writeBlocker = File(registryFile.parentFile, "${registryFile.name}.tmp").apply { mkdirs() }
        assertTrue(manager.install(preview.token) is PluginInstallResult.Failed)
        assertFalse(manager.setEnabled(id, false))
        assertFalse(manager.uninstall(id))
        assertEquals(oldRevision, manager.plugins.value.single().record.installRevision)
        assertTrue(manager.plugins.value.single().isActive)
        assertEquals(PluginFixtures.THEME_JSON, File(root, "installed/$id/${PluginFixtures.THEME_FILE}").readText())
        assertNotNull(repository.loadPrepared(id, oldRevision, themeId))
        assertTrue(writeBlocker.delete())

        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        val updated = manager.plugins.value.single()
        val newRevision = checkNotNull(updated.record.installRevision)
        assertTrue(updated.isActive)
        assertTrue(oldRevision != newRevision)
        assertNull(repository.loadPrepared(id, oldRevision, themeId))
        coVerify { repository.commitPluginChange<Unit>(id, match { it[themeId]?.revision == newRevision }, any()) }

        val regular = previewOf()
        assertTrue(manager.install(regular.token) is PluginInstallResult.Installed)
        assertFalse(manager.plugins.value.single().record.enabled)
        assertFalse(manager.plugins.value.single().record.hasThemes)
        assertTrue(manager.plugins.value.single().content.themes.isEmpty())
        assertTrue(manager.activeSkills().isEmpty())
        assertNull(repository.loadPrepared(id, newRevision, themeId))

        assertTrue(manager.setEnabled(id, true))
        assertEquals(skillName, manager.activeSkills().single().name)
        val theme = previewOf(PluginFixtures.themePackage())
        assertTrue(manager.install(theme.token) is PluginInstallResult.Installed)
        assertTrue(manager.plugins.value.single().record.hasThemes)
        assertFalse(manager.plugins.value.single().record.enabled)
    }

    @Test
    fun themeApply_rejectsPreviewFromPreviousInstallationWithSameMetadata() = runTest {
        val repository = mockThemeRepository()
        manager = newManager(themes = repository)
        val first = previewOf(PluginFixtures.themePackage())
        assertTrue(manager.install(first.token) is PluginInstallResult.Installed)
        assertTrue(manager.setEnabled(PluginFixtures.PLUGIN_ID, true))
        val before = manager.plugins.value.single().content.themes.single()

        val replacement = previewOf(PluginFixtures.themePackage())
        assertTrue(manager.install(replacement.token) is PluginInstallResult.Installed)
        val after = manager.plugins.value.single().content.themes.single()
        assertEquals(before.key, after.key)
        assertEquals(before.spec, after.spec)
        assertTrue(before.installRevision != after.installRevision)

        val slots = setOf(ThemePackSlot.ICONS)
        assertFalse(manager.applyTheme(before, slots))
        coVerify(exactly = 0) { repository.apply(any(), any()) }
        assertTrue(manager.applyTheme(after, slots))
        coVerify(exactly = 1) { repository.apply(match { it.revision == after.installRevision }, slots) }
    }

    @Test
    fun packageStagingCanBeOutsideTheContainerMappedDirectory() = runTest {
        val privateStaging = File(tmp.root, "filesDir/plugin-staging")
        manager = newManager(staging = privateStaging)
        val abandoned = previewOf()
        assertTrue(File(privateStaging, abandoned.token).isDirectory)
        assertFalse(File(root, "staging").exists())
        assertTrue(manager.discard(abandoned.token))
        assertFalse(File(privateStaging, abandoned.token).exists())
        val preview = previewOf()
        assertTrue(manager.install(preview.token) is PluginInstallResult.Installed)
        assertFalse(File(privateStaging, preview.token).exists())
        assertTrue(File(root, "installed/${preview.manifest.id}/plugin.json").isFile)
    }
}
