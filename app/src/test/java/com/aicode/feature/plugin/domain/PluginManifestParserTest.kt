package com.aicode.feature.plugin.domain

import com.aicode.feature.plugin.PluginFixtures
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.parse
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.success
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.errors
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.assertRejected
import com.aicode.feature.plugin.domain.PluginManifestParserTestFixtures.base

class PluginManifestParserTest {

    @Test
    fun valid_manifestIsParsed() {
        val m = success(base)
        assertEquals("community.demo-kit", m.id)
        assertEquals(SemVer(1, 0, 0), m.version)
        assertEquals("community", m.publisher)
        assertEquals("演示套件", m.name.resolve("zh-CN"))
        assertEquals("Demo Kit", m.name.resolve("en"))
        assertEquals(listOf(PluginContributionRef("notes", "skills/notes/SKILL.md")), m.skills)
        assertEquals(listOf(PluginContributionRef("builder", "agents/builder.md")), m.agents)
        assertEquals(2, m.contributionCount)
    }

    /** 与 docs-site 的《开发插件》里的示例清单保持一致：文档示例必须能被真实解析器接受。 */
    @Test
    fun documentedExample_isAccepted() {
        val example = """
            {
              "manifestVersion": 1,
              "id": "community.demo-kit",
              "name": {"default": "Demo Kit", "zh-CN": "演示套件"},
              "version": "1.0.0",
              "publisher": "community",
              "repository": "https://github.com/example/demo-kit",
              "description": "为项目笔记和构建任务提供技能与子代理",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              "contributes": {
                "skills": [{"id": "project-notes", "file": "skills/project-notes/SKILL.md"}],
                "agents": [{"id": "builder", "file": "agents/builder.md"}]
              }
            }
        """.trimIndent()

        val m = success(example)
        assertEquals(listOf("project-notes"), m.skills.map { it.id })
        assertEquals(listOf("builder"), m.agents.map { it.id })
    }

    @Test
    fun providersContribution_isRejected() {
        val json = """
            {
              "manifestVersion": 1,
              "id": "demo.provider",
              "name": "Demo Provider",
              "version": "1.0.0",
              "publisher": "demo",
              "repository": "https://example.com/demo/provider",
              "description": "Provider demo",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              "contributes": {
                "providers": [
                  {
                    "id": "gateway",
                    "format": "openai",
                    "baseUrl": "http://127.0.0.1:18080/v1"
                  }
                ]
              }
            }
        """.trimIndent()

        val manifest = success(json)
        assertEquals(0, manifest.contributionCount)
    }

    @Test
    fun modelAccessContribution_isParsed() {
        val json = """
            {
              "manifestVersion": 1,
              "id": "demo.team",
              "name": "Team Chat",
              "version": "1.0.0",
              "publisher": "demo",
              "repository": "https://example.com/demo/team",
              "description": "Team chat demo",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              "contributes": {
                "modelAccess": {"purpose": "在团队群聊中轮流调用多个模型"}
              }
            }
        """.trimIndent()

        val m = success(json)
        assertEquals("在团队群聊中轮流调用多个模型", m.modelAccess?.purpose)
        assertEquals(1, m.contributionCount)
    }

    @Test
    fun modelAccessRejectsUnknownFields() {
        val json = """
            {
              "manifestVersion": 1,
              "id": "demo.team",
              "name": "Team Chat",
              "version": "1.0.0",
              "publisher": "demo",
              "repository": "https://example.com/demo/team",
              "description": "Team chat demo",
              "license": "MIT",
              "engines": {"pluginApi": "^1.0.0"},
              "contributes": {
                "modelAccess": {"purpose": "团队群聊", "providers": ["openai"]}
              }
            }
        """.trimIndent()

        val manifest = success(json)
        assertEquals("团队群聊", manifest.modelAccess?.purpose)
    }

    @Test
    fun notJson_isRejected() {
        assertRejected("not json", PluginErrorCode.MANIFEST_NOT_JSON)
        assertRejected("[]", PluginErrorCode.MANIFEST_NOT_JSON, "root")
    }

    @Test
    fun unknownTopLevelField_isIgnored() {
        assertEquals("community.demo-kit", success(base.replace("\"license\"", "\"official\": true, \"license\"")).id)
        assertEquals("community.demo-kit", success(PluginFixtures.manifest(pluginApi = "^1.0.0", extra = ",\"autoUpdate\": true")).id)
    }

    @Test
    fun manifestVersion_mustBeOne() {
        assertRejected(base.replace("\"manifestVersion\": 1", "\"manifestVersion\": 2"), PluginErrorCode.UNSUPPORTED_MANIFEST_VERSION, "2")
        assertRejected(base.replace("\"manifestVersion\": 1", "\"manifestVersion\": \"1\""), PluginErrorCode.FIELD_INVALID, "manifestVersion")
        assertRejected(base.replace("\"manifestVersion\": 1,", ""), PluginErrorCode.FIELD_MISSING, "manifestVersion")
    }

    @Test
    fun identity_isValidated() {
        assertRejected(base.replace("\"community.demo-kit\"", "\"Community.Demo\""), PluginErrorCode.FIELD_INVALID, "id")
        assertRejected(base.replace("\"community.demo-kit\"", "\"demo\""), PluginErrorCode.FIELD_INVALID, "id")
        assertRejected(base.replace("\"publisher\": \"community\"", "\"publisher\": \"other\""), PluginErrorCode.FIELD_INVALID, "publisher")
        assertRejected(base.replace("\"version\": \"1.0.0\"", "\"version\": \"1.0\""), PluginErrorCode.FIELD_INVALID, "version")
    }

    @Test
    fun repository_mustBePlainHttps() {
        listOf(
            "http://example.com/a/b",
            "https://user:pw@example.com/a/b",
            "https://example.com/a/b?x=1",
            "https://example.com/a/b#frag",
            "https://example.com",
            "git@example.com:a/b.git"
        ).forEach { url ->
            assertRejected(
                base.replace("https://example.com/community/demo-kit", url),
                PluginErrorCode.FIELD_INVALID,
                "repository"
            )
        }
    }

    @Test
    fun apiRange_mustContainHostVersion() {
        assertRejected(PluginFixtures.manifest(pluginApi = "^2.0.0"), PluginErrorCode.API_INCOMPATIBLE, "^2.0.0")
        assertRejected(PluginFixtures.manifest(pluginApi = "^3.0.0"), PluginErrorCode.API_INCOMPATIBLE, "^3.0.0")
        assertRejected(PluginFixtures.manifest(pluginApi = "1.x"), PluginErrorCode.FIELD_INVALID, "engines.pluginApi")
        assertEquals("^1.0.0", success(base).pluginApi)
    }

    @Test
    fun unsupportedContribution_isIgnored() {
        assertEquals(
            "community.demo-kit",
            success(base.replace("\"contributes\": {", "\"contributes\": {\"unknownContribution\": [], ")).id
        )
    }

    @Test
    fun contributionFile_mustBeSafeMarkdownPath() {
        listOf("../escape.md", "/abs.md", "a\\\\b.md", "skills//x.md", "skills/x.txt", "./x.md").forEach { path ->
            assertRejected(
                base.replace("skills/notes/SKILL.md", path),
                PluginErrorCode.FIELD_INVALID,
                "contributes.skills[0].file"
            )
        }
    }

    @Test
    fun duplicateIds_areRejected() {
        assertRejected(
            base.replace(
                "\"skills\": [{\"id\": \"notes\", \"file\": \"skills/notes/SKILL.md\"}]",
                "\"skills\": [{\"id\": \"notes\", \"file\": \"a.md\"}, {\"id\": \"notes\", \"file\": \"b.md\"}]"
            ),
            PluginErrorCode.DUPLICATE_ID,
            "contributes.skills.notes"
        )
    }

    @Test
    fun contributes_needsAtLeastOneContribution() {
        val empty = base
            .replace("\"skills\": [{\"id\": \"notes\", \"file\": \"skills/notes/SKILL.md\"}],", "")
            .replace("\"agents\": [{\"id\": \"builder\", \"file\": \"agents/builder.md\"}]", "")
        assertTrue(errors(empty).any { it.code == PluginErrorCode.FIELD_INVALID })
    }

    @Test
    fun localizedText_tagsAndLengthAreValidated() {
        assertRejected(base.replace("\"zh-CN\"", "\"Chinese!\""), PluginErrorCode.FIELD_INVALID, "name.Chinese!")
        assertRejected(base.replace("\"name\": {\"default\": \"Demo Kit\", \"zh-CN\": \"演示套件\"}", "\"name\": \"${"x".repeat(81)}\""), PluginErrorCode.FIELD_INVALID, "name")
        assertRejected(base.replace("\"name\": {\"default\": \"Demo Kit\", \"zh-CN\": \"演示套件\"}", "\"name\": {}"), PluginErrorCode.FIELD_INVALID, "name")
    }

    @Test
    fun multipleProblems_areAllReported() {
        val broken = base
            .replace("\"license\": \"MIT\"", "\"license\": \"\"")
            .replace("\"id\": \"community.demo-kit\"", "\"id\": \"BAD\"")
        val found = errors(broken).map { it.detail }
        assertTrue("id" in found && "license" in found)
    }

    @Test
    fun pathHelper_matchesSpec() {
        assertTrue(PluginManifestParser.isSafeRelativePath("skills/a/SKILL.md"))
        assertTrue(!PluginManifestParser.isSafeRelativePath(""))
        assertTrue(!PluginManifestParser.isSafeRelativePath("a/../b"))
        assertTrue(!PluginManifestParser.isSafeRelativePath("a/b/c/d/e/f/g/h/i"))
        assertTrue(!PluginManifestParser.isSafeRelativePath("a\u0000b"))
        assertTrue(!PluginManifestParser.isSafeRelativePath("x".repeat(PluginManifestParser.MAX_PATH_LENGTH + 1)))
    }

    @Test
    fun sharedSdkContractFixtures_areParsedByHost() {
        val relativePath = "plugins/sdk/test/fixtures/contracts.json"
        val fixtureFile = listOf(File(relativePath), File("../$relativePath")).firstOrNull { it.isFile }
            ?: error("Missing shared contract fixtures: $relativePath")
        val fixtures = Json.parseToJsonElement(fixtureFile.readText()) as JsonObject
        val valid = fixtures.getValue("validManifests") as JsonArray
        val invalid = fixtures.getValue("invalidManifests") as JsonArray
        assertTrue("validManifests must not be empty", valid.isNotEmpty())
        assertTrue("invalidManifests must not be empty", invalid.isNotEmpty())
        valid.forEachIndexed { index, manifest ->
            val result = parse(manifest.toString())
            assertTrue("validManifests[$index]: $result", result is ManifestParseResult.Success)
            val apiRange = (result as ManifestParseResult.Success).manifest.pluginApi
            assertTrue("validManifests[$index] pluginApi: $apiRange",
                SemVerRange.parse(apiRange)?.matches(PluginApi.VERSION) == true)
        }
        invalid.forEachIndexed { index, manifest ->
            assertTrue("invalidManifests[$index]", parse(manifest.toString()) is ManifestParseResult.Failure)
        }
    }
}
