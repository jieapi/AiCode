package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.base
import com.aicode.core.plugin.PluginUiSlots
import com.aicode.core.plugin.PluginUiEntryKind

class PluginManifestParserUiEntriesTest {

    private fun settingsManifest(
        slot: String = "settings.ai",
        page: String = "ui/memory.html",
        pluginApi: String = "^1.0.0"
    ): String = """
        {
          "manifestVersion": 1,
          "id": "demo.memory",
          "name": "Memory",
          "version": "1.0.0",
          "publisher": "demo",
          "repository": "https://example.com/demo/memory",
          "description": "Memory demo",
          "license": "MIT",
          "engines": {"pluginApi": "$pluginApi"},
          "contributes": {
            "uiEntries": [
              {"id": "memory", "title": "记忆", "slot": "$slot", "page": "$page"}
            ]
          }
        }
    """.trimIndent()

    @Test
    fun settingsEntry_isParsedWithDefaultIcon() {
        val m = success(settingsManifest())
        assertEquals(listOf("memory"), m.uiEntries.map { it.id })
        assertEquals("settings.ai", m.uiEntries.single().slot)
        assertEquals("ui/memory.html", m.uiEntries.single().page)
        assertEquals("book", m.uiEntries.single().icon)
    }

    @Test
    fun uiEntries_acceptsDrawerAndHeaderSlots() {
        assertEquals("drawer.footer", success(settingsManifest(slot = "drawer.footer")).uiEntries.single().slot)
        assertEquals("chat.header.menu", success(settingsManifest(slot = "chat.header.menu")).uiEntries.single().slot)
        assertEquals("chat.welcome", success(settingsManifest(slot = "chat.welcome")).uiEntries.single().slot)
        assertEquals("chat.session.menu", success(settingsManifest(slot = "chat.session.menu")).uiEntries.single().slot)
        assertEquals(
            "files.tree.menu",
            success(
                entriesManifest(
                    """{"id":"f","title":"文件动作","slot":"files.tree.menu","handler":"actions.file"}""",
                    runtime = true
                )
            ).uiEntries.single().slot
        )
        assertEquals(
            "editor.selection.menu",
            success(
                entriesManifest(
                    """{"id":"e","title":"选区动作","slot":"editor.selection.menu","handler":"actions.selection"}""",
                    runtime = true
                )
            ).uiEntries.single().slot
        )
    }

    private fun entriesManifest(entries: String, runtime: Boolean = false): String {
        val runtimeBlock = if (runtime) {
            "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\"},"
        } else {
            ""
        }
        return """
            {
              "manifestVersion": 1,
              "id": "demo.entries",
              "name": "Entries",
              "version": "1.0.0",
              "publisher": "demo",
              "repository": "https://example.com/demo/entries",
              "description": "Entries demo",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              $runtimeBlock
              "contributes": {"uiEntries": [$entries]}
            }
        """.trimIndent()
    }

    @Test
    fun uiEntries_parsesActionEntryWithRuntime() {
        val m = success(
            entriesManifest(
                """{"id":"a","title":"同步","slot":"chat.session.menu","handler":"actions.sync","confirm":true}""",
                runtime = true
            )
        )
        val entry = m.uiEntries.single()
        assertEquals(PluginUiEntryKind.ACTION, entry.kind)
        assertEquals("actions.sync", entry.handler)
        assertTrue(entry.confirm)
    }

    @Test
    fun uiEntries_actionRequiresRuntime() {
        assertRejected(
            entriesManifest("""{"id":"a","title":"同步","slot":"drawer.footer","handler":"actions.sync"}"""),
            PluginErrorCode.FIELD_MISSING,
            "runtime"
        )
    }

    @Test
    fun uiEntries_rejectsEntryWithoutKind() {
        assertRejected(
            entriesManifest("""{"id":"x","title":"X","slot":"chat.welcome"}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0]"
        )
    }

    @Test
    fun uiEntries_rejectsPageInActionOnlySlot() {
        assertRejected(
            entriesManifest("""{"id":"p","title":"页","slot":"files.tree.menu","page":"p.html"}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].page"
        )
    }

    private fun backupDataManifest(
        entry: String,
        backupBlock: String = "\"backup\": {\"purpose\": \"额外备份\"},",
        hooksBlock: String = """{"id": "export", "event": "backup.export.before", "handler": "hooks.exportBefore"}"""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "demo.backup-data",
          "name": "Backup Data",
          "version": "1.0.0",
          "publisher": "demo",
          "repository": "https://example.com/demo/backup-data",
          "description": "Backup data demo",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "runtime": {"type": "javascript", "entry": "dist/main.js"},
          "contributes": {
            $backupBlock
            "hooks": [$hooksBlock],
            "uiEntries": [$entry]
          }
        }
    """.trimIndent()

    @Test
    fun uiEntries_acceptsBackupDataSlot() {
        val m = success(
            backupDataManifest(
                """{"id":"extra","title":"记忆 / 技能","slot":"backup.data","icon":"package"}"""
            )
        )
        val entry = m.uiEntries.single()
        assertEquals(PluginUiSlots.BACKUP_DATA, entry.slot)
        assertEquals(PluginUiEntryKind.DATA, entry.kind)
        assertNull(entry.page)
        assertNull(entry.handler)
    }

    @Test
    fun uiEntries_rejectsPageInBackupDataSlot() {
        assertRejected(
            backupDataManifest("""{"id":"p","title":"页","slot":"backup.data","page":"p.html"}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].page"
        )
    }

    @Test
    fun uiEntries_rejectsHandlerInBackupDataSlot() {
        assertRejected(
            backupDataManifest("""{"id":"a","title":"动作","slot":"backup.data","handler":"actions.backup"}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].handler"
        )
    }

    @Test
    fun backupData_requiresDeclarationAndExportHook() {
        assertRejected(
            backupDataManifest(
                """{"id":"extra","title":"扩展数据","slot":"backup.data"}""",
                backupBlock = ""
            ),
            PluginErrorCode.FIELD_MISSING,
            "contributes.backup"
        )
        assertRejected(
            backupDataManifest(
                """{"id":"extra","title":"扩展数据","slot":"backup.data"}""",
                hooksBlock = """{"id": "import", "event": "backup.import.finished", "handler": "hooks.onImport"}"""
            ),
            PluginErrorCode.FIELD_MISSING,
            "contributes.hooks"
        )
    }

    @Test
    fun uiEntries_rejectsHandlerInSettingsSlot() {
        assertRejected(
            entriesManifest(
                """{"id":"a","title":"动作","slot":"settings.ai","handler":"actions.sync"}""",
                runtime = true
            ),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].slot"
        )
    }

    @Test
    fun uiEntries_rejectsConfirmWithoutHandler() {
        assertRejected(
            entriesManifest("""{"id":"p","title":"页","slot":"chat.welcome","page":"p.html","confirm":true}"""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].confirm"
        )
    }

    @Test
    fun uiEntries_rejectsUnknownSlot() {
        assertRejected(
            settingsManifest(slot = "settings.nowhere"),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].slot"
        )
    }

    @Test
    fun uiEntries_rejectsThirdEntryInSameSlot() {
        val text = base.replace(
            "\"contributes\": {",
            """"contributes": {
            "uiEntries": [
              {"id": "a", "title": "A", "slot": "drawer.footer", "page": "a.html"},
              {"id": "b", "title": "B", "slot": "drawer.footer", "page": "b.html"},
              {"id": "c", "title": "C", "slot": "drawer.footer", "page": "c.html"}
            ],"""
        )
        assertRejected(text, PluginErrorCode.FIELD_INVALID, "contributes.uiEntries[2].slot")
    }

    @Test
    fun settingsEntry_rejectsNonHtmlPage() {
        assertRejected(
            settingsManifest(page = "ui/memory.json"),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].page"
        )
    }

    @Test
    fun settingsEntry_requiresCompatiblePluginApi() {
        assertRejected(
            settingsManifest(pluginApi = "^2.0.0"),
            PluginErrorCode.API_INCOMPATIBLE
        )
    }

    @Test
    fun icon_acceptsBuiltinNameAndPackageImage() {
        val builtin = success(PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"terminal\""))
        assertEquals("terminal", builtin.icon)

        val png = success(PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"icons/logo.png\""))
        assertEquals("icons/logo.png", png.icon)

        val webp = success(PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"icons/logo.WEBP\""))
        assertEquals("icons/logo.WEBP", webp.icon)
    }

    @Test
    fun icon_rejectsUnsupportedImageAndUnsafePath() {
        assertRejected(
            PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"icons/logo.svg\""),
            PluginErrorCode.FIELD_INVALID,
            "icon"
        )
        assertRejected(
            PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"../logo.png\""),
            PluginErrorCode.FIELD_INVALID,
            "icon"
        )
        assertRejected(
            PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\n  \"icon\": \"\""),
            PluginErrorCode.FIELD_INVALID,
            "icon"
        )
    }

    private fun uiEntryManifest(entry: String): String {
        val root = Json.parseToJsonElement(base) as JsonObject
        return buildJsonObject {
            root.forEach { (key, value) -> put(key, value) }
            put("runtime", buildJsonObject {
                put("type", "javascript")
                put("entry", "dist/main.js")
            })
            put("contributes", buildJsonObject {
                put("uiEntries", Json.parseToJsonElement("[$entry]"))
            })
        }.toString()
    }

    @Test
    fun editorActionWhen_isParsed() {
        val entry = """
            {
              "id": "format-json",
              "title": "Format JSON",
              "slot": "editor.selection.menu",
              "handler": "editor.formatJson",
              "when": {"extensions": ["json", "JSONC"], "filenames": ["package.json"]}
            }
        """.trimIndent()
        val filter = success(uiEntryManifest(entry)).uiEntries.single().whenFilter
        assertEquals(listOf("json", "jsonc"), filter?.extensions)
        assertEquals(listOf("package.json"), filter?.filenames)
    }

    @Test
    fun editorActionWhen_rejectedOutsideEditorMenu() {
        val entry = """
            {
              "id": "sync",
              "title": "Sync",
              "slot": "drawer.footer",
              "handler": "actions.sync",
              "when": {"extensions": ["json"]}
            }
        """.trimIndent()
        assertRejected(
            uiEntryManifest(entry),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].when"
        )
    }

    @Test
    fun editorActionWhen_needsMatchRule() {
        val entry = """
            {
              "id": "format-json",
              "title": "Format JSON",
              "slot": "editor.selection.menu",
              "handler": "editor.formatJson",
              "when": {}
            }
        """.trimIndent()
        assertRejected(
            uiEntryManifest(entry),
            PluginErrorCode.FIELD_INVALID,
            "contributes.uiEntries[0].when"
        )
    }
}
