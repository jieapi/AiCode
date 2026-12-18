package com.aicode.feature.plugin.domain

import com.aicode.core.theme.PreparedThemePack
import com.aicode.core.theme.ThemePackSpec
import com.aicode.feature.plugin.PluginFixtures
import com.aicode.feature.plugin.data.PluginInstallTransaction
import com.aicode.feature.plugin.data.PluginPackageReader
import com.aicode.feature.plugin.data.PluginRegistryStore
import com.aicode.feature.plugin.runtime.PluginDependencyPreparer
import com.aicode.feature.settings.data.repository.ThemePackRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder

abstract class PluginManagerTestBase {

    @get:Rule
    val tmp = TemporaryFolder()

    protected lateinit var root: File

    protected lateinit var registryFile: File

    protected lateinit var manager: PluginManager

    protected var now = 1_000L

    protected val skillName = "community.demo-kit:notes"

    protected val agentName = "community.demo-kit:builder"

    @Before
    fun setUp() {
        root = File(tmp.root, "plugins")
        registryFile = File(tmp.root, "filesDir/plugin-registry.json")
        manager = newManager()
    }

    protected fun newManager(
        preparer: PluginDependencyPreparer? = null,
        themes: ThemePackRepository? = null,
        staging: File = File(root, "staging")
    ) = PluginManager(
        root, PluginApi.VERSION, { now++ }, registryFile, dependencyPreparer = preparer,
        themePackRepository = themes, stagingDir = staging
    )

    protected suspend fun previewOf(bytes: ByteArray = PluginFixtures.validPackage()): PluginPreview {
        val result = manager.preview(ByteArrayInputStream(bytes))
        check(result is PluginPreviewResult.Ready) { "预览应成功: $result" }
        return result.preview
    }

    protected suspend fun installAndEnable(): PluginPreview {
        val preview = previewOf()
        val result = manager.install(preview.token)
        check(result is PluginInstallResult.Installed) { "安装应成功: $result" }
        check(manager.setEnabled(PluginFixtures.PLUGIN_ID, true)) { "启用应成功" }
        return preview
    }

    protected fun errorCodes(result: PluginPreviewResult): List<PluginErrorCode> =
        (result as PluginPreviewResult.Failed).errors.map { it.code }

    protected fun mockThemeRepository(): ThemePackRepository {
        val packs = ConcurrentHashMap<Triple<String, String, String>, PreparedThemePack>()
        return mockk<ThemePackRepository> {
            every { prepare(any(), any(), any(), any()) } answers {
                val id = firstArg<String>()
                val revision = secondArg<String>()
                val dir = thirdArg<File>()
                assertEquals("staging", dir.parentFile?.name)
                assertTrue(File(dir, PluginFixtures.THEME_FILE).isFile)
                arg<Map<String, ThemePackSpec>>(3).mapValues { (themeId, spec) ->
                    PreparedThemePack(id, themeId, revision, spec).also { packs[Triple(id, revision, themeId)] = it }
                }
            }
            every { loadPrepared(any(), any(), any()) } answers { packs[Triple(firstArg(), secondArg(), thirdArg())] }
            every { pruneStalePrepared(any()) } answers {
                val installed = firstArg<Map<String, String>>()
                packs.keys.removeAll { installed[it.first] != it.second }
            }
            every { prunePrepared(any(), any()) } answers {
                val id = firstArg<String>()
                val keep = secondArg<String?>()
                packs.keys.removeAll { it.first == id && it.second != keep }
            }
            coEvery { commitPluginChange<Unit>(any(), any(), any()) } coAnswers { thirdArg<() -> Unit>()() }
            coEvery { apply(any(), any()) } returns Unit
        }
    }

    /** 让注册表无法落盘：目标路径被一个非空目录占用。 */
    protected fun blockRegistryWrites(): File {
        val registry = registryFile
        registry.deleteRecursively()
        File(registry, "blocker").apply { parentFile?.mkdirs(); writeText("x") }
        return registry
    }

    protected fun runtimePackage(script: String = "export const value = 'old';"): ByteArray = PluginFixtures.zip(
        "plugin.json" to PluginFixtures.manifest(extra = """,
            "runtime": {
              "type": "javascript", "entry": "main.js",
              "dependencies": {"tool": "npm", "file": "package.json"}
            }
        """.trimIndent()),
        PluginFixtures.SKILL_FILE to PluginFixtures.SKILL_MD,
        PluginFixtures.AGENT_FILE to PluginFixtures.AGENT_MD,
        "main.js" to script,
        "package.json" to "{\"dependencies\":{}}"
    )

    protected fun externalTarget(): File = tmp.newFolder().apply {
        File(this, "keep.txt").writeText("external content")
    }

    protected fun link(path: File, target: File) {
        requireNotNull(path.parentFile).mkdirs()
        Files.createSymbolicLink(path.toPath(), target.toPath())
    }

    protected suspend fun checkSameManifestRecovery(committed: Boolean) {
        val oldScript = "export const value = 'old';"
        val first = previewOf(runtimePackage(oldScript))
        check(manager.install(first.token) is PluginInstallResult.Installed)
        val oldRecord = manager.plugins.value.single().record
        val newScript = "export const value = 'new';"
        val bytes = runtimePackage(newScript)
        val next = previewOf(bytes)
        val target = File(root, "installed/community.demo-kit")
        val backup = File(root, "installed/community.demo-kit.replaced")
        val staging = File(root, "staging/${next.token}")
        assertEquals(File(target, "plugin.json").readText(), File(staging, "plugin.json").readText())
        val newRecord = oldRecord.copy(
            archiveSha256 = PluginPackageReader.sha256Hex(bytes),
            installRevision = "replacement-revision"
        )
        val store = PluginRegistryStore(registryFile)
        store.saveInstallTransaction(PluginInstallTransaction(oldRecord.id, newRecord.installRevision!!, true))
        assertTrue(File(registryFile.parentFile, "${registryFile.name}.install").isFile)
        assertFalse(File(root, "registry.json.install").exists())
        Files.move(target.toPath(), backup.toPath())
        Files.move(staging.toPath(), target.toPath())
        if (committed) store.save(listOf(newRecord))

        val restarted = newManager().also { it.ensureLoaded() }

        assertEquals(PluginStatus.OK, restarted.plugins.value.single().status)
        assertEquals(if (committed) newRecord else oldRecord, store.load().single())
        assertEquals(if (committed) newScript else oldScript, File(target, "main.js").readText())
        assertFalse(backup.exists())
        assertNull(store.loadInstallTransaction())
        assertEquals(PluginStatus.OK, newManager().also { it.ensureLoaded() }.plugins.value.single().status)
    }
}
