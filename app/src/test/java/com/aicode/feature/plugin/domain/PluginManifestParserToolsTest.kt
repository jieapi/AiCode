package com.aicode.feature.plugin.domain

import org.junit.Assert.assertEquals
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected

class PluginManifestParserToolsTest {

    @Test
    fun toolsContribution_isParsed() {
        val manifest = success(toolsManifest())
        assertEquals(PluginRuntimeRef("javascript", "dist/main.js"), manifest.runtime)
        assertEquals(1, manifest.tools.size)
        assertEquals("echo", manifest.tools.single().id)
        assertEquals("tools.echo", manifest.tools.single().handler)
        assertEquals(1, manifest.contributionCount)
    }

    @Test
    fun toolsRequireRuntime() {
        assertRejected(toolsManifest(runtimeBlock = ""), PluginErrorCode.FIELD_MISSING, "runtime")
    }

    @Test
    fun unknownRuntimeType_isRejected() {
        assertRejected(
            toolsManifest(runtimeBlock = "\"runtime\": {\"type\": \"lua\", \"entry\": \"dist/main.js\"},"),
            PluginErrorCode.UNSUPPORTED_CONTRIBUTION,
            "runtime.type"
        )
    }

    @Test
    fun pythonRuntime_isParsed() {
        val manifest = success(
            toolsManifest(runtimeBlock = "\"runtime\": {\"type\": \"python\", \"entry\": \"dist/main.py\"},")
        )
        assertEquals(PluginRuntimeRef("python", "dist/main.py"), manifest.runtime)
    }

    @Test
    fun runtimeEntryMustMatchType() {
        assertRejected(
            toolsManifest(runtimeBlock = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.py\"},"),
            PluginErrorCode.FIELD_INVALID,
            "runtime.entry"
        )
    }

    @Test
    fun runtimeDependencies_areParsed() {
        val manifest = success(
            toolsManifest(
                runtimeBlock = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\", " +
                    "\"dependencies\": {\"tool\": \"npm\", \"file\": \"package.json\"}},"
            )
        )
        assertEquals(PluginDependencyRef("npm", "package.json"), manifest.runtime?.dependencies)
    }

    @Test
    fun dependencyFileExtension_mustMatchTool() {
        assertRejected(
            toolsManifest(
                runtimeBlock = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\", " +
                    "\"dependencies\": {\"tool\": \"npm\", \"file\": \"requirements.txt\"}},"
            ),
            PluginErrorCode.FIELD_INVALID,
            "runtime.dependencies.file"
        )
    }

    @Test
    fun commandWithAbsolutePath_isRejected() {
        assertRejected(
            toolsManifest(
                runtimeBlock = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\", " +
                    "\"command\": [\"/usr/bin/node\", \"dist/main.js\"]},"
            ),
            PluginErrorCode.FIELD_INVALID,
            "runtime.command"
        )
    }

    @Test
    fun invalidToolHandler_isRejected() {
        assertRejected(toolsManifest(handler = "bad handler"), PluginErrorCode.FIELD_INVALID, "contributes.tools[0].handler")
    }

    @Test
    fun mcpContribution_isParsed() {
        val manifest = success(mcpManifest())
        assertEquals(1, manifest.mcp.size)
        assertEquals("project-context", manifest.mcp.single().id)
        assertEquals("mcp/project-context.json", manifest.mcp.single().file)
    }

    @Test
    fun workspaceToolsContribution_isParsed() {
        val tool = success(workspaceToolsManifest()).workspaceTools.single()
        assertEquals("build-apk", tool.id)
        assertEquals("构建 APK", tool.title.resolve("zh-CN"))
        assertEquals("hammer", tool.icon)
        assertEquals("构建", tool.category)
        assertEquals("pages/build-apk.html", tool.pageFile)
    }

    @Test
    fun workspaceToolLabels_useDefaultsAndTrim() {
        val trimmed = success(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"icon\": \" hammer \", \"category\": \" 构建 \"")
        ).workspaceTools.single()
        assertEquals("hammer", trimmed.icon)
        assertEquals("构建", trimmed.category)

        val defaults = success(workspaceToolsManifest("\"title\": \"构建 APK\"")).workspaceTools.single()
        assertEquals("play", defaults.icon)
        assertEquals("通用", defaults.category)
    }

    @Test
    fun workspaceToolUnknownField_isIgnored() {
        val tool = success(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"handler\": \"tools.build\"")
        ).workspaceTools.single()
        assertEquals("构建 APK", tool.title.resolve(""))
    }

    @Test
    fun workspaceToolLabels_rejectOversizeAndControlChars() {
        assertRejected(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"icon\": \"${"x".repeat(33)}\""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.workspaceTools[0].icon"
        )
        assertRejected(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"category\": \"${"类".repeat(33)}\""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.workspaceTools[0].category"
        )
        assertRejected(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"icon\": \"ha\\u0001mmer\""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.workspaceTools[0].icon"
        )
        assertRejected(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"category\": \"构\\u0001建\""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.workspaceTools[0].category"
        )
        assertRejected(
            workspaceToolsManifest("\"title\": \"构建 APK\", \"icon\": \"  \""),
            PluginErrorCode.FIELD_INVALID,
            "contributes.workspaceTools[0].icon"
        )
    }

    private fun mcpManifest(): String = """
        {
          "manifestVersion": 1,
          "id": "community.mcp-kit",
          "name": "MCP Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/mcp-kit",
          "description": "MCP",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "contributes": {
            "mcp": [
              {"id": "project-context", "file": "mcp/project-context.json"}
            ]
          }
        }
    """.trimIndent()

    private fun workspaceToolsManifest(
        toolBody: String = "\"title\": \"构建 APK\", \"icon\": \"hammer\", \"category\": \"构建\""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "community.workspace-kit",
          "name": "Workspace Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/workspace-kit",
          "description": "Workspace tools",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "contributes": {
            "workspaceTools": [
              {"id": "build-apk", $toolBody, "pageFile": "pages/build-apk.html"}
            ]
          }
        }
    """.trimIndent()

    private fun toolsManifest(
        runtimeBlock: String = "\"runtime\": {\"type\": \"javascript\", \"entry\": \"dist/main.js\"},",
        handler: String = "tools.echo"
    ): String = """
        {
          "manifestVersion": 1,
          "id": "community.tool-kit",
          "name": "Tool Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/tool-kit",
          "description": "Tools",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          $runtimeBlock
          "contributes": {
            "tools": [
              {"id": "echo", "title": "Echo", "description": "Echo text", "inputSchema": "schemas/echo.json", "handler": "$handler"}
            ]
          }
        }
    """.trimIndent()
}
