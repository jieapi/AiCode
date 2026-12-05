package com.aicode.feature.plugin

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 插件测试共用的清单 / 包构造器。 */
object PluginFixtures {

    const val PLUGIN_ID = "community.demo-kit"
    const val LSP_PLUGIN_ID = "community.lsp-demo"
    const val LSP_SERVER_ID = "gopls"

    const val SKILL_FILE = "skills/notes/SKILL.md"
    const val AGENT_FILE = "agents/builder.md"
    const val THEME_FILE = "themes/paper.json"
    const val THEME_ID = "paper"

    const val THEME_JSON = """{"schemaVersion":1,"name":"纸庭","iconColors":{"light":{"normal":"#44352D"}}}"""

    val SKILL_MD = """
        |---
        |name: ignored-by-host
        |description: Take project notes
        |---
        |Use this skill to take notes.
    """.trimMargin()

    val AGENT_MD = """
        |---
        |description: Builds things
        |mode: plan
        |tools: [readFile, list]
        |---
        |You are a builder.
    """.trimMargin()

    /** 同时提供技能与子代理的合法清单。 */
    fun manifest(
        version: String = "1.0.0",
        pluginApi: String = "^1.0.0",
        extra: String = ""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "$PLUGIN_ID",
          "name": {"default": "Demo Kit", "zh-CN": "演示套件"},
          "version": "$version",
          "publisher": "community",
          "repository": "https://example.com/community/demo-kit",
          "description": "Demo plugin",
          "license": "MIT",
          "engines": {"pluginApi": "$pluginApi"},
          "contributes": {
            "skills": [{"id": "notes", "file": "$SKILL_FILE"}],
            "agents": [{"id": "builder", "file": "$AGENT_FILE"}]
          }$extra
        }
    """.trimIndent()

    fun validPackage(
        manifest: String = manifest(),
        skill: String = SKILL_MD,
        agent: String = AGENT_MD
    ): ByteArray = zip(
        "plugin.json" to manifest,
        SKILL_FILE to skill,
        AGENT_FILE to agent
    )

    /** 只贡献技能、只申请 skills.register 的清单。 */
    fun skillsOnlyManifest(): String = """
        {
          "manifestVersion": 1,
          "id": "$PLUGIN_ID",
          "name": "Demo Kit",
          "version": "1.0.0",
          "publisher": "community",
          "repository": "https://example.com/community/demo-kit",
          "description": "Demo plugin",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "contributes": {"skills": [{"id": "notes", "file": "$SKILL_FILE"}]}
        }
    """.trimIndent()

    fun skillsOnlyPackage(): ByteArray = zip("plugin.json" to skillsOnlyManifest(), SKILL_FILE to SKILL_MD)

    /** 只声明一个本地 LSP server 的纯资源清单；首项命令从容器 PATH 解析。 */
    fun languageServerManifest(version: String = "1.0.0", serverExtra: String = ""): String = """
        {
          "manifestVersion": 1,
          "id": "$LSP_PLUGIN_ID",
          "name": {"default": "LSP Demo", "zh-CN": "LSP 演示"},
          "version": "$version",
          "publisher": "community",
          "repository": "https://example.com/community/lsp-demo",
          "description": "Registers a local LSP server",
          "license": "MIT",
          "engines": {"pluginApi": "^1.1.0"},
          "contributes": {
            "languageServers": [
              {
                "id": "$LSP_SERVER_ID",
                "name": {"default": "Gopls", "zh-CN": "Gopls"},
                "languageId": "go",
                "extensions": ["go"],
                "command": ["gopls", "serve"],
                "initializationOptions": {"usePlaceholders": true},
                "settings": {"gopls": {"staticcheck": true}}$serverExtra
              }
            ]
          }
        }
    """.trimIndent()

    fun languageServerPackage(version: String = "1.0.0", manifest: String = languageServerManifest(version)): ByteArray =
        zip("plugin.json" to manifest)

    fun themeManifest(
        version: String = "1.0.0",
        themes: String = """[{"id":"$THEME_ID","file":"$THEME_FILE"}]""",
        contributesExtra: String = "",
        extra: String = ""
    ): String = """
        {
          "manifestVersion": 1,
          "id": "$PLUGIN_ID",
          "name": "主题包",
          "version": "$version",
          "publisher": "community",
          "repository": "https://example.com/community/demo-kit",
          "description": "提供外观资源",
          "license": "MIT",
          "engines": {"pluginApi": "^1.0.0"},
          "contributes": {"themes": $themes$contributesExtra}$extra
        }
    """.trimIndent()

    fun themePackage(version: String = "1.0.0", theme: String = THEME_JSON): ByteArray =
        zip("plugin.json" to themeManifest(version), THEME_FILE to theme)

    fun zip(vararg entries: Pair<String, String>): ByteArray = zipBytes(entries.map { it.first to it.second.toByteArray() })

    fun zipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                // ZipOutputStream 默认写入当前时间（2 秒粒度），同样内容在不同时刻会打出不同字节，测试会随机失败
                zip.putNextEntry(ZipEntry(name).apply { time = FIXED_ENTRY_TIME })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private const val FIXED_ENTRY_TIME = 946_684_800_000L
}
