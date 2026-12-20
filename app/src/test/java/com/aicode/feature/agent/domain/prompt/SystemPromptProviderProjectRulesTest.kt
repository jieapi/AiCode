package com.aicode.feature.agent.domain.prompt

import android.content.Context
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.agent.domain.memory.MemoryRepository
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.skill.SkillRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.execution.domain.BackendCapabilities
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionModeHolder
import io.mockk.every
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * 项目规则经 [FileAccessProvider] 以容器路径读取（跟随当前执行后端），并按会话缓存。
 * 静态片段只保留两个规则变量，便于直接断言注入结果。
 */
class SystemPromptProviderProjectRulesTest {

    private val files = linkedMapOf<String, String>()
    private val probed = mutableListOf<String>()
    private val reads = mutableListOf<String>()
    private var readFailure: IOException? = null
    private var environment = "local"

    private lateinit var root: File
    private lateinit var provider: SystemPromptProvider

    private val allRulePaths = listOf(
        "~/.aicode/AGENTS.md", "~/.aicode/CLAUDE.md",
        "~/workspace/AGENTS.md", "~/workspace/CLAUDE.md"
    )

    @Before
    fun setUp() {
        root = Files.createTempDirectory("project-rules-test").toFile()
        val fileAccess = mockk<FileAccessProvider>()
        every { fileAccess.isFile(any()) } answers {
            probed += firstArg<String>()
            files.containsKey(firstArg<String>())
        }
        every { fileAccess.readFile(any()) } answers {
            reads += firstArg<String>()
            readFailure?.let { throw it }
            files[firstArg<String>()] ?: throw IOException("规则文件不存在: ${firstArg<String>()}")
        }
        val backend = mockk<ExecutionBackend>()
        every { backend.id } returns "test"
        every { backend.capabilities } returns BackendCapabilities()
        every { backend.environmentDescription() } returns "test env"
        every { backend.environmentCacheKey() } answers { environment }
        val modeHolder = mockk<ExecutionModeHolder>()
        every { modeHolder.currentBackend() } returns backend
        val installer = mockk<ContainerInstaller>()
        every { installer.aicodeDir } returns root
        val catalog = mockk<PromptFragmentCatalog>()
        every { catalog.renderStatic(any()) } returns
            "G:{{AICODE_PROJECT_RULES_GLOBAL}}\nP:{{AICODE_PROJECT_RULES_PROJECT}}"
        val skillRepository = mockk<SkillRepository>()
        every { skillRepository.listSkills() } returns emptyList()
        val memoryRepository = mockk<MemoryRepository>()
        every { memoryRepository.listMemories(any()) } returns emptyList()
        val agentDefinitionRepository = mockk<AgentDefinitionRepository>()
        every { agentDefinitionRepository.listEnabled() } returns emptyList()
        every { agentDefinitionRepository.definitionsVersion } returns 0L
        provider = SystemPromptProvider(
            context = mockk<Context>(relaxed = true),
            skillRepository = skillRepository,
            memoryRepository = memoryRepository,
            promptFragmentCatalog = catalog,
            containerInstaller = installer,
            agentDefinitionRepository = agentDefinitionRepository,
            executionModeHolder = modeHolder,
            fileAccess = fileAccess
        )
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun context(sessionId: String = "sess-1") = AgentContext(
        currentFile = null,
        selectedCode = null,
        projectRoot = "/host/workspaces/demo",
        language = null,
        sessionId = sessionId
    )

    @Test
    fun build_readsGlobalAndWorkspaceRulesViaContainerPaths() {
        files["~/.aicode/CLAUDE.md"] = "全局规则"
        files["~/workspace/CLAUDE.md"] = "工作区规则"

        val prompt = provider.build(context())

        assertTrue(prompt.contains("G:全局规则"))
        assertTrue(prompt.contains("P:工作区规则"))
        assertEquals(allRulePaths, probed)
        assertEquals(listOf("~/.aicode/CLAUDE.md", "~/workspace/CLAUDE.md"), reads)
    }

    @Test
    fun build_prefersAgentsFileOverClaudeFile() {
        files["~/workspace/AGENTS.md"] = "AGENTS 正文"
        files["~/workspace/CLAUDE.md"] = "CLAUDE 正文"

        val prompt = provider.build(context())

        assertTrue(prompt.contains("P:AGENTS 正文"))
        assertFalse(prompt.contains("CLAUDE 正文"))
        assertFalse(probed.contains("~/workspace/CLAUDE.md"))
    }

    @Test
    fun build_readsOncePerSession_andRereadsForNewSessionOrEnvironment() {
        files["~/workspace/CLAUDE.md"] = "第一版"
        provider.build(context("sess-1"))
        files["~/workspace/CLAUDE.md"] = "第二版"

        assertTrue(provider.build(context("sess-1")).contains("P:第一版"))
        assertEquals(listOf("~/workspace/CLAUDE.md"), reads)

        assertTrue(provider.build(context("sess-2")).contains("P:第二版"))

        environment = "remote"
        files["~/workspace/CLAUDE.md"] = "第三版"
        assertTrue(provider.build(context("sess-2")).contains("P:第三版"))
        assertEquals(3, reads.size)
    }

    @Test
    fun build_doesNotReprobeWithinSessionWhenNoRuleFilesExist() {
        provider.build(context())
        provider.build(context())

        assertEquals(allRulePaths, probed)
    }

    @Test
    fun build_doesNotCacheReadFailure_andRetriesNextTurn() {
        files["~/workspace/CLAUDE.md"] = "工作区规则"
        readFailure = IOException("ssh down")
        assertFalse(provider.build(context()).contains("工作区规则"))

        readFailure = null
        assertTrue(provider.build(context()).contains("P:工作区规则"))
    }

    @Test
    fun build_truncatesRulesOver32000Chars() {
        files["~/workspace/CLAUDE.md"] = "a".repeat(32_100)

        val prompt = provider.build(context())

        assertTrue(prompt.contains("P:" + "a".repeat(32_000) + "\n…（规则过长，已截断）"))
    }
}
