package com.aicode.feature.plugin.domain

import com.aicode.core.plugin.LocalizedText
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginManifestParserDashboardsTest {

    @Test
    fun dashboards_areParsed() {
        val manifest = success(
            dashboardsManifest(
                dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render", "refreshOn": ["llm", "manual"]}"""
            )
        )
        assertEquals(listOf(PluginDashboardRef("quota", LocalizedText.single("余额"), "dashboard.render", listOf("llm", "manual"))), manifest.dashboards)
        assertEquals(1, manifest.contributionCount)
    }

    @Test
    fun dashboards_defaultRefreshOn_isEmpty() {
        val manifest = success(dashboardsManifest(dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render"}"""))
        assertEquals(emptyList<String>(), manifest.dashboards.single().refreshOn)
    }

    @Test
    fun dashboards_requireRuntime() {
        assertRejected(
            dashboardsManifest(
                runtimeBlock = "",
                dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render"}"""
            ),
            PluginErrorCode.FIELD_MISSING,
            "runtime"
        )
    }

    @Test
    fun dashboard_requiresHandler() {
        assertRejected(
            dashboardsManifest(dashboardsBlock = """{"id": "quota", "title": "余额"}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.dashboards[0].handler"
        )
    }

    @Test
    fun dashboard_rejectsUnknownRefreshReason() {
        assertRejected(
            dashboardsManifest(dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render", "refreshOn": ["hourly"]}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.dashboards[0].refreshOn[0]"
        )
    }

    @Test
    fun dashboard_rejectsDuplicateRefreshReason() {
        assertRejected(
            dashboardsManifest(dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render", "refreshOn": ["llm", "llm"]}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.dashboards[0].refreshOn[1]"
        )
    }

    @Test
    fun dashboards_rejectDuplicateIds() {
        assertRejected(
            dashboardsManifest(
                dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render"},
                    {"id": "quota", "title": "余额 2", "handler": "dashboard.render2"}"""
            ),
            PluginErrorCode.DUPLICATE_ID,
            "contributes.dashboards.quota"
        )
    }

    @Test
    fun dashboards_limitPerPlugin() {
        assertRejected(
            dashboardsManifest(
                dashboardsBlock = """{"id": "a", "title": "A", "handler": "h.a"},
                    {"id": "b", "title": "B", "handler": "h.b"},
                    {"id": "c", "title": "C", "handler": "h.c"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.dashboards"
        )
    }

    @Test
    fun toolbarSlot_acceptsHandlerEntryOnly() {
        val manifest = success(
            dashboardsManifest(
                dashboardsBlock = "",
                uiEntriesBlock = """{"id": "note", "title": "笔记", "slot": "chat.input.toolbar", "handler": "dashboard.tool", "icon": "book"}"""
            )
        )
        assertEquals("chat.input.toolbar", manifest.uiEntries.single().slot)

        assertRejected(
            dashboardsManifest(
                uiEntriesBlock = """{"id": "note", "title": "笔记", "slot": "chat.input.toolbar", "page": "pages/index.html"}"""
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].page"
        )
    }

    @Test
    fun dashboards_aloneIsAValidContribution() {
        val manifest = success(
            dashboardsManifest(dashboardsBlock = """{"id": "quota", "title": "余额", "handler": "dashboard.render"}""")
        )
        assertEquals(1, manifest.dashboards.size)
    }

    private fun dashboardsManifest(
        runtimeBlock: String = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\"},",
        dashboardsBlock: String = "",
        uiEntriesBlock: String = ""
    ): String {
        val parts = listOfNotNull(
            if (dashboardsBlock.isEmpty()) null else "\"dashboards\": [$dashboardsBlock]",
            if (uiEntriesBlock.isEmpty()) null else "\"uiEntries\": [$uiEntriesBlock]"
        )
        return """
            {
              "manifestVersion": 1,
              "id": "community.dashboard-kit",
              "name": "Dashboard Kit",
              "version": "1.0.0",
              "publisher": "community",
              "repository": "https://example.com/community/dashboard-kit",
              "description": "Dashboards",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              $runtimeBlock
              "contributes": { ${parts.joinToString(", ")} }
            }
        """.trimIndent()
    }
}
