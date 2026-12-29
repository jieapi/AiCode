package com.aicode.feature.workspace.domain

import com.aicode.core.plugin.LocalizedText
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.execution.domain.ProjectAicodeRoot
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.domain.PluginWorkspaceTool
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectToolsRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val json = Json { prettyPrint = true }

    @Test
    fun reload_hiddenInactivePluginTool_keepsConfigAndRestoresWhenActive() = runTest {
        val configDir = File(tmp.root, "project/.aicode")
        val configFile = File(configDir, "tools.json")
        configDir.mkdirs()
        val devTool = tool("dev-community.dev-tools", "build-apk", "构建 APK")
        val item = ProjectToolItem(
            toolKey = devTool.key,
            pluginId = devTool.pluginId,
            localId = devTool.localId,
            title = "构建 APK"
        )
        configFile.writeText(json.encodeToString(ProjectToolsFile(listOf(item))))

        var activeTools: List<PluginWorkspaceTool> = emptyList()
        val manager = mockk<PluginManager>(relaxed = true)
        every { manager.isLoaded } returns MutableStateFlow(true)
        every { manager.plugins } returns MutableStateFlow(emptyList())
        every { manager.activeWorkspaceTools() } answers { activeTools }

        val root = mockk<ProjectAicodeRoot>(relaxed = true)
        every { root.current() } returns configDir
        val workspace = mockk<WorkspaceRepository>(relaxed = true)
        every { workspace.current } returns MutableStateFlow<Workspace?>(null)

        val repository = ProjectToolsRepository(root, manager, workspace)
        repository.reload()

        assertTrue("插件暂时不可用时抽屉不显示该工具", repository.tools.value.isEmpty())
        assertEquals("对账不应把配置写回删除", listOf(item), readTools(configFile))

        activeTools = listOf(devTool)
        repository.reload()
        withTimeout(5_000) { repository.tools.first { it.isNotEmpty() } }
        assertEquals(listOf(item), repository.tools.value)
    }

    @Test
    fun addTool_keepsHiddenInactivePluginToolInConfig() = runTest {
        val configDir = File(tmp.root, "project/.aicode")
        val configFile = File(configDir, "tools.json")
        configDir.mkdirs()
        val devTool = tool("dev-community.dev-tools", "build-apk", "构建 APK")
        val item = ProjectToolItem(
            toolKey = devTool.key,
            pluginId = devTool.pluginId,
            localId = devTool.localId,
            title = "构建 APK"
        )
        configFile.writeText(json.encodeToString(ProjectToolsFile(listOf(item))))

        val otherTool = tool("community.demo-kit", "run", "运行")
        var activeTools: List<PluginWorkspaceTool> = listOf(otherTool)
        val manager = mockk<PluginManager>(relaxed = true)
        every { manager.isLoaded } returns MutableStateFlow(true)
        every { manager.plugins } returns MutableStateFlow(emptyList())
        every { manager.activeWorkspaceTools() } answers { activeTools }

        val root = mockk<ProjectAicodeRoot>(relaxed = true)
        every { root.current() } returns configDir
        val workspace = mockk<WorkspaceRepository>(relaxed = true)
        every { workspace.current } returns MutableStateFlow<Workspace?>(null)

        val repository = ProjectToolsRepository(root, manager, workspace)
        repository.reload()
        repository.addTool(otherTool)

        assertEquals(listOf(otherTool.key), repository.tools.value.map { it.toolKey })
        assertEquals(listOf(item.toolKey, otherTool.key), readTools(configFile).map { it.toolKey })
    }

    private fun readTools(file: File): List<ProjectToolItem> =
        json.decodeFromString<ProjectToolsFile>(file.readText()).tools

    private fun tool(pluginId: String, localId: String, title: String) = PluginWorkspaceTool(
        pluginId = pluginId,
        localId = localId,
        title = LocalizedText.single(title),
        description = LocalizedText.single(title),
        icon = "hammer",
        category = "构建",
        pageFile = "pages/$localId.html",
        installDir = File(tmp.root, pluginId),
        pluginVersion = "1.0.0"
    )
}
