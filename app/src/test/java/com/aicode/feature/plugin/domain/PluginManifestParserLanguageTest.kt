package com.aicode.feature.plugin.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.errors
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected

class PluginManifestParserLanguageTest {

    @Test
    fun languageContribution_isParsed() {
        val m = success(languageManifest(languageEntry()))
        val language = m.languages.single()
        assertEquals("demo", language.id)
        assertEquals("source.demo", language.scopeName)
        assertEquals("syntaxes/demo.tmLanguage.json", language.grammar)
        // 扩展名在解析时统一为小写，文件名保持原样。
        assertEquals(listOf("demo", "zon"), language.extensions)
        assertEquals(listOf("DemoFile", "build.demo.zon"), language.filenames)
    }

    @Test
    fun languageWithoutMatchRule_isRejected() {
        assertRejected(
            languageManifest(languageEntry(extensions = null, filenames = null)),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languages[0]"
        )
    }

    @Test
    fun languageGrammarMustBeJson() {
        assertRejected(
            languageManifest(languageEntry(grammar = "syntaxes/demo.tmLanguage")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languages[0].grammar"
        )
    }

    @Test
    fun duplicateLanguageScope_isRejected() {
        assertRejected(
            languageManifest("${languageEntry("demo")},${languageEntry("other")}"),
            PluginErrorCode.DUPLICATE_ID
        )
    }

    @Test
    fun completionContribution_isParsed() {
        val m = success(completionManifest(completionEntry()))
        val completion = m.completions.single()
        assertEquals("kotlin-extra", completion.id)
        assertEquals("completions/kotlin.json", completion.file)
        assertEquals(listOf("kt", "kts"), completion.extensions)
        assertEquals(listOf("build.gradle.kts"), completion.filenames)
    }

    @Test
    fun completionWithoutMatchRule_isRejected() {
        assertRejected(
            completionManifest(completionEntry(extensions = null, filenames = null)),
            PluginErrorCode.FIELD_INVALID,
            "contributes.completions[0]"
        )
    }

    @Test
    fun completionFileMustBeJson() {
        assertRejected(
            completionManifest(completionEntry(file = "completions/kotlin.txt")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.completions[0].file"
        )
    }

    @Test
    fun languageServerContribution_isParsedWithoutRuntime() {
        val m = success(languageServerManifest(languageServerEntry(
            filenames = "\"go.work\"",
            extra = ", \"initializationOptions\": {\"usePlaceholders\": true}, " +
                "\"settings\": {\"gopls\": {\"staticcheck\": true}}"
        )))
        val server = m.languageServers.single()
        assertEquals("gopls", server.id)
        assertEquals("Gopls", server.name.resolve("en"))
        assertEquals("go", server.languageId)
        assertEquals(listOf("go"), server.extensions)
        assertEquals(listOf("go.work"), server.filenames)
        assertEquals(listOf("gopls", "serve"), server.command)
        assertEquals("true", server.initializationOptions?.get("usePlaceholders")?.toString())
        assertEquals("{\"staticcheck\":true}", server.settings.getValue("gopls").toString())
        assertNull(m.runtime)
        assertEquals(1, m.contributionCount)
    }

    @Test
    fun languageServerInstall_isParsedOnlyWithAllowedManager() {
        val m = success(
            languageServerManifest(
                languageServerEntry(
                    extra = ", \"install\": [\"go\", \"install\", \"golang.org/x/tools/gopls@latest\"]"
                )
            )
        )
        assertEquals(
            listOf("go", "install", "golang.org/x/tools/gopls@latest"),
            m.languageServers.single().install
        )

        val absent = success(languageServerManifest(languageServerEntry()))
        assertNull(absent.languageServers.single().install)
    }

    @Test
    fun languageServerInstallMustUsePackageManager() {
        val installs = listOf(
            "[]",
            "null",
            "[\"sh\", \"-c\", \"gopls\"]",
            "[\"/usr/bin/go\", \"install\", \"x\"]",
            "[\"curl\", \"-fsSL\", \"https://example.com\"]",
            "[\"go\", \"../escape\"]",
            "[\"go\", \"bad\\narg\"]",
            (0..16).joinToString(",", "[\"go\",", "]") { "\"a$it\"" }
        )
        for (install in installs) {
            val found = errors(
                languageServerManifest(languageServerEntry(extra = ", \"install\": $install"))
            )
            assertTrue(
                "install=$install: $found",
                found.any {
                    it.code == PluginErrorCode.FIELD_INVALID &&
                        it.detail.startsWith("contributes.languageServers[0].install")
                }
            )
        }
    }

    @Test
    fun languageServerWithoutMatchRule_isRejected() {
        assertRejected(
            languageServerManifest(languageServerEntry(extensions = null, filenames = null)),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languageServers[0]"
        )
    }

    @Test
    fun languageServerWithFilenameOnly_isAccepted() {
        val m = success(languageServerManifest(languageServerEntry(extensions = null, filenames = "\"go.work\"")))
        assertTrue(m.languageServers.single().extensions.isEmpty())
        assertEquals(listOf("go.work"), m.languageServers.single().filenames)
    }

    @Test
    fun languageServerCommandMustStayOnPath() {
        val commands = listOf(
            "[]",
            "null",
            "[\"/usr/bin/gopls\"]",
            "[\"./gopls\"]",
            "[\"bin/gopls\"]",
            "[\"gopls\", \"../config\"]",
            "[\"gopls\", \"a/b\"]",
            "[\"gopls\", \"a\\\\b\"]",
            "[\"gopls\", \"bad\\narg\"]",
            "[\"gopls!\"]",
            "[\"${"a".repeat(65)}\"]",
            (0..16).joinToString(",", "[", "]") { "\"a$it\"" }
        )
        for (command in commands) {
            val found = errors(languageServerManifest(languageServerEntry(command = command)))
            assertTrue(
                "command=$command: $found",
                found.any {
                    it.code == PluginErrorCode.FIELD_INVALID &&
                        it.detail.startsWith("contributes.languageServers[0].command")
                }
            )
        }
        success(languageServerManifest(languageServerEntry(command = "[\"gopls\", \"serve\", \"--stdio\"]")))
    }

    @Test
    fun languageServerRejectsInvalidMatchCaseAndOptions() {
        assertRejected(
            languageServerManifest(languageServerEntry(extensions = "\"GO\"")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languageServers[0].extensions[0]"
        )
        assertRejected(
            languageServerManifest(languageServerEntry(extra = ", \"initializationOptions\": []")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languageServers[0].initializationOptions"
        )
        assertRejected(
            languageServerManifest(languageServerEntry(extra = ", \"settings\": \"x\"")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languageServers[0].settings"
        )
        val oversized = "a".repeat(33 * 1024)
        assertRejected(
            languageServerManifest(languageServerEntry(extra = ", \"settings\": {\"x\": \"$oversized\"}")),
            PluginErrorCode.FIELD_INVALID,
            "contributes.languageServers[0].settings"
        )
    }

    @Test
    fun languageServerRejectsDuplicateIdsAndUnknownFields() {
        assertRejected(
            languageServerManifest("${languageServerEntry()},${languageServerEntry()}"),
            PluginErrorCode.DUPLICATE_ID,
            "contributes.languageServers.gopls"
        )
        val parsed = success(languageServerManifest(languageServerEntry(extra = ", \"runtime\": {}")))
        assertEquals("gopls", parsed.languageServers.single().id)
    }

    private fun languageServerEntry(
        id: String = "gopls",
        languageId: String = "go",
        extensions: String? = "\"go\"",
        filenames: String? = null,
        command: String = "[\"gopls\", \"serve\"]",
        extra: String = ""
    ): String {
        val fields = mutableListOf(
            "\"id\": \"$id\"",
            "\"name\": {\"default\": \"Gopls\", \"en\": \"Gopls\"}",
            "\"languageId\": \"$languageId\"",
            "\"command\": $command"
        )
        extensions?.let { fields += "\"extensions\": [$it]" }
        filenames?.let { fields += "\"filenames\": [$it]" }
        return "{${fields.joinToString(",")}$extra}"
    }

    private fun languageServerManifest(entries: String): String = """
        {
          "manifestVersion": 1,
          "id": "demo.lsp",
          "name": "LSP Demo",
          "version": "1.0.0",
          "publisher": "demo",
          "repository": "https://example.com/demo/lsp",
          "description": "LSP demo",
          "license": "MIT",
          "engines": {"pluginApi": "^1.1.0"},
          "contributes": {
            "languageServers": [$entries]
          }
        }
    """.trimIndent()

    private fun languageEntry(
        id: String = "demo",
        scope: String = "source.demo",
        grammar: String = "syntaxes/demo.tmLanguage.json",
        extensions: String? = "\"demo\", \"ZON\"",
        filenames: String? = "\"DemoFile\", \"build.demo.zon\""
    ): String {
        val fields = mutableListOf(
            "\"id\": \"$id\"",
            "\"name\": \"Demo\"",
            "\"scopeName\": \"$scope\"",
            "\"grammar\": \"$grammar\""
        )
        extensions?.let { fields += "\"extensions\": [$it]" }
        filenames?.let { fields += "\"filenames\": [$it]" }
        return "{${fields.joinToString(",")}}"
    }

    private fun languageManifest(entries: String): String = """
        {
          "manifestVersion": 1,
          "id": "demo.language",
          "name": "Language Demo",
          "version": "1.0.0",
          "publisher": "demo",
          "repository": "https://example.com/demo/language",
          "description": "Language demo",
          "license": "MIT",
          "engines": {"pluginApi": "^1.1.0"},
          "contributes": {
            "languages": [$entries]
          }
        }
    """.trimIndent()

    private fun completionEntry(
        id: String = "kotlin-extra",
        file: String = "completions/kotlin.json",
        extensions: String? = "\"kt\", \"KTS\"",
        filenames: String? = "\"build.gradle.kts\""
    ): String {
        val fields = mutableListOf("\"id\": \"$id\"", "\"file\": \"$file\"")
        extensions?.let { fields += "\"extensions\": [$it]" }
        filenames?.let { fields += "\"filenames\": [$it]" }
        return "{${fields.joinToString(",")}}"
    }

    private fun completionManifest(entries: String): String = """
        {
          "manifestVersion": 1,
          "id": "demo.completion",
          "name": "Completion Demo",
          "version": "1.0.0",
          "publisher": "demo",
          "repository": "https://example.com/demo/completion",
          "description": "Completion demo",
          "license": "MIT",
          "engines": {"pluginApi": "^1.1.0"},
          "contributes": {
            "completions": [$entries]
          }
        }
    """.trimIndent()
}
