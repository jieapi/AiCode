package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected

class PluginManifestParserThemeTest {

    @Test
    fun themeManifest_usesPackageJsonReferences() {
        val manifest = success(PluginFixtures.themeManifest())
        assertEquals(listOf(PluginContributionRef(PluginFixtures.THEME_ID, PluginFixtures.THEME_FILE)), manifest.themes)
        assertEquals(1, manifest.contributionCount)
        assertNull(manifest.runtime)
        assertNull(manifest.configPage)
    }

    @Test
    fun themeManifest_rejectsRuntimeConfigurationAndEveryOtherContribution() {
        for ((key, value) in listOf("runtime" to "null", "configPage" to "\"pages/config.html\"")) {
            assertRejected(PluginFixtures.themeManifest(extra = ",\"$key\":$value"), PluginErrorCode.FIELD_INVALID, key)
        }
        for (key in listOf(
            "skills", "agents", "languages", "completions", "languageServers", "workspaceTools", "uiEntries",
            "tools", "hooks", "mcp", "executionBackends", "workflows", "sessions", "shizuku",
            "overlay", "backup", "modelAccess", "configPage"
        )) {
            assertRejected(
                PluginFixtures.themeManifest(contributesExtra = ",\"$key\":[]"),
                PluginErrorCode.UNSUPPORTED_CONTRIBUTION,
                "contributes.$key"
            )
        }
    }

    @Test
    fun themeManifest_rejectsEmptyUnknownAndOversizedReferences() {
        for (themes in listOf("[]", "null", "{}", (1..9).joinToString(",", "[", "]") { i ->
            """{"id":"theme$i","file":"themes/$i.json"}"""
        })) {
            assertRejected(PluginFixtures.themeManifest(themes = themes), PluginErrorCode.FIELD_INVALID, "contributes.themes")
        }
        val theme = success(
            PluginFixtures.themeManifest(themes = """[{"id":"paper","file":"themes/paper.json","page":"page.html"}]""")
        )
        assertEquals("paper", theme.themes.single().id)
        assertRejected(
            PluginFixtures.themeManifest(themes = """[{"id":"paper","file":"paper.json"},{"id":"paper","file":"night.json"}]"""),
            PluginErrorCode.DUPLICATE_ID,
            "contributes.themes.paper"
        )
    }

    @Test
    fun themeManifest_rejectsUnsafeOrNonJsonPaths() {
        for (path in listOf("../paper.json", "/paper.json", "a/./paper.json", "a//paper.json", "a\\\\b.json", "paper.svg", "a/b/c/d/e/f/g/h/paper.json")) {
            assertRejected(
                PluginFixtures.themeManifest(themes = """[{"id":"paper","file":"$path"}]"""),
                PluginErrorCode.FIELD_INVALID,
                "contributes.themes[0].file"
            )
        }
    }
}
