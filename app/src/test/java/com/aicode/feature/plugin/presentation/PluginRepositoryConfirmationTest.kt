package com.aicode.feature.plugin.presentation

import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.index.PluginReleaseAsset
import com.aicode.feature.plugin.domain.ManifestParseResult
import com.aicode.feature.plugin.domain.PluginApi
import com.aicode.feature.plugin.domain.PluginManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRepositoryConfirmationTest {

    @Test
    fun shortGitHubRepositoryMatchesFullAddress() {
        assertEquals(
            normalizeRepositoryInput("https://github.com/wxichen/aicode-plugins"),
            normalizeRepositoryInput("wxichen/aicode-plugins")
        )
    }

    @Test
    fun differentRepositoryDoesNotMatch() {
        assertNotEquals(
            normalizeRepositoryInput("wxichen/aicode-plugins"),
            normalizeRepositoryInput("wxichen/other-plugin")
        )
    }

    @Test
    fun repositoryAssetIdentityMatchesManifestAndCanonicalGitHubRepository() {
        val manifest = manifest(repository = "https://github.com/JieApi/Plugins.git")

        assertTrue(repositoryAssetIdentityMatches(manifest, asset(), "jieapi/plugins"))
    }

    @Test
    fun repositoryAssetIdentityRejectsDifferentIdVersionOrRepository() {
        val manifest = manifest(repository = "https://github.com/jieapi/plugins")

        assertFalse(repositoryAssetIdentityMatches(manifest, asset(pluginId = "community.other"), "jieapi/plugins"))
        assertFalse(repositoryAssetIdentityMatches(manifest, asset(version = "2.0.0"), "jieapi/plugins"))
        assertFalse(repositoryAssetIdentityMatches(manifest, asset(), "someoneelse/plugins"))
    }

    @Test
    fun oldRepositoryResolveRequestCannotPublishAfterResetOrNewRequest() {
        val generations = RepositoryResolveRequestGeneration()
        val oldRequest = generations.next()
        val currentRequest = generations.next()
        var published = false

        assertFalse(generations.runIfCurrent(oldRequest) { published = true })
        assertFalse(published)
        assertTrue(generations.runIfCurrent(currentRequest) { published = true })
        assertTrue(published)

        val requestBeforeReset = generations.next()
        generations.next()
        published = false
        assertFalse(generations.runIfCurrent(requestBeforeReset) { published = true })
        assertFalse(published)
    }

    private fun manifest(repository: String) =
        (PluginManifestParser.parse(PluginFixtures.manifest(), PluginApi.VERSION) as ManifestParseResult.Success)
            .manifest.copy(repository = repository)

    private fun asset(
        pluginId: String = PluginFixtures.PLUGIN_ID,
        version: String = "1.0.0"
    ) = PluginReleaseAsset(pluginId, version, "${pluginId}_$version.zip", "https://example.com/plugin.zip", 1L)
}
