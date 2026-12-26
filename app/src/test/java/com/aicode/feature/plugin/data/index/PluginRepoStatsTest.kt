package com.aicode.feature.plugin.data.index

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRepoStatsTest {

    private fun asset(name: String, downloads: Int = 0) = PluginIndexClient.GitHubAsset(
        name = name,
        browserDownloadUrl = "https://example.com/$name",
        downloadCount = downloads
    )

    private fun release(
        tag: String,
        body: String = "",
        assets: List<PluginIndexClient.GitHubAsset> = emptyList(),
        draft: Boolean = false,
        prerelease: Boolean = false
    ) = PluginIndexClient.GitHubRelease(
        tagName = tag,
        body = body,
        draft = draft,
        prerelease = prerelease,
        assets = assets
    )

    @Test
    fun sumsDownloadsOfThisPluginAcrossVersions() {
        val releases = listOf(
            release("v1.2.0", assets = listOf(asset("demo_1.2.0.zip", 30), asset("other_1.2.0.zip", 99))),
            release("v1.1.0", assets = listOf(asset("demo_1.1.0.zip", 12), asset("demo_1.1.0.zip.sha256", 5))),
            release("v0.9.0", draft = true, assets = listOf(asset("demo_0.9.0.zip", 500)))
        )

        assertEquals(42L, PluginIndexClient.sumPluginDownloads("demo", releases))
    }

    @Test
    fun returnsNullWhenNoPluginAssetExists() {
        val releases = listOf(release("v1.0.0", assets = listOf(asset("other_1.0.0.zip", 3))))

        assertNull(PluginIndexClient.sumPluginDownloads("demo", releases))
    }

    @Test
    fun changelogKeepsOnlyReleasesWithThisPluginAsset() {
        val releases = listOf(
            release("v1.2.0", body = "new", assets = listOf(asset("demo_1.2.0.zip"))),
            release("v1.1.0", body = "other plugin only", assets = listOf(asset("other_1.1.0.zip"))),
            release("v1.0.0", assets = listOf(asset("demo_1.0.0.zip")))
        )

        val notes = PluginIndexClient.pluginReleaseNotes("demo", releases)

        assertEquals(listOf("v1.2.0", "v1.0.0"), notes.map { it.tag })
        assertEquals("new", notes.first().body)
    }

    @Test
    fun changelogSkipsDraftsAndCapsBodyLength() {
        val longBody = "x".repeat(PluginIndexClient.MAX_CHANGELOG_BODY_CHARS + 10)
        val releases = listOf(
            release("v1.0.0", body = longBody, assets = listOf(asset("demo_1.0.0.zip"))),
            release("v0.9.0", body = "draft", draft = true, assets = listOf(asset("demo_0.9.0.zip")))
        )

        val notes = PluginIndexClient.pluginReleaseNotes("demo", releases)

        assertEquals(1, notes.size)
        assertEquals(PluginIndexClient.MAX_CHANGELOG_BODY_CHARS, notes.first().body.length)
    }

    @Test
    fun repositoryAssetsPreferStableGitHubReleases() {
        val assets = PluginIndexClient.pickRepositoryPluginAssets(
            listOf(
                release("v2.0.0", prerelease = true, assets = listOf(asset("community.demo_2.0.0.zip"))),
                release("v1.9.0", assets = listOf(asset("community.demo_1.9.0.zip")))
            )
        )

        assertEquals("1.9.0", assets.single().version)
    }

    @Test
    fun assetVersionRequiresExactPluginPrefix() {
        assertEquals("1.2.0", PluginIndexClient.pluginAssetVersion("demo", "demo_1.2.0.zip"))
        assertNull(PluginIndexClient.pluginAssetVersion("demo", "demo-other_1.2.0.zip"))
        assertNull(PluginIndexClient.pluginAssetVersion("demo", "demo_v1.2.0.zip"))
        assertNull(PluginIndexClient.pluginAssetVersion("demo", "demo_1.2.0.tar.gz"))
    }

    @Test
    fun repoStatsCacheIsFreshOnlyWithinOneHour() {
        val now = 10_000_000L

        assertTrue(isPluginRepoStatsCacheFresh(now - 59 * 60 * 1000, now))
        assertFalse(isPluginRepoStatsCacheFresh(now - 61 * 60 * 1000, now))
        assertFalse(isPluginRepoStatsCacheFresh(0L, now))
    }
}