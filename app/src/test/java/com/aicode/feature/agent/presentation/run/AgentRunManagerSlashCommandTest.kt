package com.aicode.feature.agent.presentation.run

import android.content.Context
import android.os.PowerManager
import com.aicode.R
import com.aicode.feature.agent.data.local.dao.AgentMessageDao
import com.aicode.feature.agent.data.local.dao.CallSummary
import com.aicode.feature.agent.data.local.dao.ChatSessionDao
import com.aicode.feature.agent.data.local.dao.LlmCallRecordDao
import com.aicode.feature.agent.data.local.entity.ChatSessionEntity
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.command.CompressCommandHandler
import com.aicode.feature.agent.domain.command.GoalCommandHandler
import com.aicode.feature.agent.domain.command.InitCommandHandler
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.command.UsageCommandHandler
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.GoalStatus
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.session.AgentChatRequestBus
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.skill.Skill
import com.aicode.feature.agent.domain.skill.SkillRepository
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflow
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.ContextUsageEstimate
import com.aicode.feature.agent.domain.workflow.WorkflowDescriptor
import com.aicode.feature.agent.presentation.MessageRole
import com.aicode.feature.agent.presentation.notification.AgentApprovalNotificationManager
import com.aicode.feature.agent.presentation.notification.AgentLiveNotificationManager
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aicode.feature.settings.domain.repository.AIProviderRepository
import com.aicode.feature.settings.domain.service.ModelCostCalculator
import com.aicode.feature.terminal.domain.TerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentRunManagerSlashCommandTest {

    private val agentWorkflow = mockk<AgentWorkflow>(relaxed = true)
    private val workflowRegistry = AgentWorkflowRegistry(agentWorkflow)
    private val toolRegistry = mockk<ToolRegistry>(relaxed = true)
    private val agentMessageDao = mockk<AgentMessageDao>(relaxed = true)
    private val chatSessionDao = mockk<ChatSessionDao>(relaxed = true)
    private val llmCallRecordDao = mockk<LlmCallRecordDao>(relaxed = true)
    private val aiProviderRepository = mockk<AIProviderRepository>(relaxed = true)
    private val modelCostCalculator = mockk<ModelCostCalculator>(relaxed = true)
    private val toolPermissionManager = mockk<ToolPermissionManager>(relaxed = true)
    private val askUserQuestionManager = mockk<AskUserQuestionManager>(relaxed = true)
    private val containerEngine = mockk<LinuxContainerEngine>(relaxed = true)
    private val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
    private val messagePersistenceUseCase = mockk<MessagePersistenceUseCase>(relaxed = true)
    private val checkpointManager = mockk<CheckpointManager>(relaxed = true)
    private val skillRepository = mockk<SkillRepository>(relaxed = true)
    private val systemPromptProvider = mockk<SystemPromptProvider>(relaxed = true)
    private val defaultModelSettingsRepository = mockk<DefaultModelSettingsRepository>(relaxed = true)
    private val agentChatRequestBus = mockk<AgentChatRequestBus>(relaxed = true)
    private val agentRunStateStore = mockk<AgentRunStateStore>(relaxed = true)
    private val planApprovalManager = mockk<PlanApprovalManager>(relaxed = true)
    private val terminalSessionManager = mockk<TerminalSessionManager>(relaxed = true)
    private val terminalSessionProvider = mockk<TerminalSessionProvider>(relaxed = true)
    private val agentSoundSettings = mockk<AgentSoundSettingsRepository>(relaxed = true)
    private val generalSettingsRepository = mockk<GeneralSettingsRepository>(relaxed = true)
    private val keepaliveSettings = mockk<KeepaliveSettingsRepository>(relaxed = true)
    private val liveNotificationSettings = mockk<LiveNotificationSettingsRepository>(relaxed = true)
    private val agentLiveNotificationManager = mockk<AgentLiveNotificationManager>(relaxed = true)
    private val approvalNotificationSettings = mockk<ApprovalNotificationSettingsRepository>(relaxed = true)
    private val agentApprovalNotificationManager = mockk<AgentApprovalNotificationManager>(relaxed = true)
    private val subAgentEventBus = mockk<SubAgentEventBus>(relaxed = true)
    private val agentNotificationCenter = mockk<AgentNotificationCenter>(relaxed = true)
    private val agentDefinitionRepository = mockk<AgentDefinitionRepository>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
    private val powerManager = mockk<PowerManager>(relaxed = true)
    private val wakeLock = mockk<PowerManager.WakeLock>(relaxed = true)
    private val backend = mockk<ExecutionBackend>(relaxed = true) {
        every { id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        every { instanceId } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        every { environmentCacheKey() } returns "test-environment"
        every { displayName } returns "test"
    }
    private val backendRegistry = mockk<ExecutionBackendRegistry>(relaxed = true) {
        every { currentBackend() } returns backend
        every { backends } returns MutableStateFlow(listOf(backend))
        every { find(any()) } returns backend
    }

    private val foregroundWorkspace = MutableStateFlow<Workspace?>(null)
    private val workspaceRepository = mockk<WorkspaceRepository>()
    private lateinit var slashCommandRegistry: SlashCommandRegistry
    private lateinit var manager: AgentRunManager

    @Volatile
    private var skillsForTest: List<Skill> = emptyList()

    private val sessionId = "session-1"
    private val workspace = "/root/workspace"

    @Before
    fun setUp() {
        every { context.getSystemService(Context.POWER_SERVICE) } returns powerManager
        every { powerManager.newWakeLock(any(), any()) } returns wakeLock
        every { context.getString(R.string.slash_command_compress_desc) } returns "压缩上下文"
        every { context.getString(R.string.slash_command_usage_desc) } returns "查看用量"
        every { context.getString(R.string.slash_command_init_desc) } returns "初始化规则"
        every { context.getString(R.string.slash_command_goal_desc) } returns "设定目标"
        every { context.getString(R.string.agent_context_no_compaction) } returns "无需压缩"
        every { skillRepository.listSkills() } answers { skillsForTest }
        every { toolRegistry.getAvailableTools() } returns emptyList()
        coEvery { defaultModelSettingsRepository.getDefaultProviderId() } returns "p1"
        coEvery { defaultModelSettingsRepository.getDefaultModel() } returns "m1"
        every { systemPromptProvider.resolvePrompt(InitCommandHandler.PROMPT_NAME) } returns "init prompt \$ARGUMENTS"
        every { llmCallRecordDao.getSummary(any()) } returns flowOf(
            CallSummary(0, 0, 0, 0, 0, 0, null, null, 0)
        )
        every { llmCallRecordDao.getModelProviderCostStats(any()) } returns flowOf(emptyList())
        every { aiProviderRepository.getAllProviders() } returns flowOf(emptyList())
        every { agentNotificationCenter.peek(any()) } returns emptyList()
        every { agentWorkflow.executeEvents(any(), any(), any()) } returns emptyFlow()

        coEvery { sessionUseCase.getSessionById(sessionId) } returns ChatSessionEntity(
            id = sessionId,
            title = "测试会话",
            workspacePath = workspace,
            createdAt = 1L,
            updatedAt = 1L,
            providerId = "p1",
            model = "m1",
            mode = AgentMode.BUILD.name
        )
        coEvery { messagePersistenceUseCase.buildHistory(any(), any()) } returns emptyList()

        slashCommandRegistry = SlashCommandRegistry(
            actionHandlers = setOf(
                CompressCommandHandler(),
                UsageCommandHandler(),
                InitCommandHandler(systemPromptProvider),
                GoalCommandHandler()
            ),
            skillRepository = skillRepository,
            context = context
        )
        runBlocking { slashCommandRegistry.refresh() }

        every { workspaceRepository.current } returns foregroundWorkspace
        every { workspaceRepository.bindBrowserWorkspace(any()) } returns null
        every { workspaceRepository.resolveWorkspace(any()) } returns null
        coEvery { workspaceRepository.resolveLegacyRunWorkspace(workspace) } returns Workspace(
            name = "workspace",
            path = workspace,
            id = "workspace-id",
            backendId = backend.id,
            instanceId = backend.instanceId
        )
        manager = AgentRunManager(
            workflowRegistry = workflowRegistry,
            toolRegistry = toolRegistry,
            agentMessageDao = agentMessageDao,
            chatSessionDao = chatSessionDao,
            llmCallRecordDao = llmCallRecordDao,
            aiProviderRepository = aiProviderRepository,
            modelCostCalculator = modelCostCalculator,
            toolPermissionManager = toolPermissionManager,
            askUserQuestionManager = askUserQuestionManager,
            containerEngine = containerEngine,
            executionBackendRegistry = backendRegistry,
            sessionUseCase = sessionUseCase,
            messagePersistenceUseCase = messagePersistenceUseCase,
            checkpointManager = checkpointManager,
            slashCommandRegistry = slashCommandRegistry,
            defaultModelSettingsRepository = defaultModelSettingsRepository,
            agentChatRequestBus = agentChatRequestBus,
            agentRunStateStore = agentRunStateStore,
            planApprovalManager = planApprovalManager,
            terminalSessionManager = terminalSessionManager,
            terminalSessionProvider = terminalSessionProvider,
            agentSoundSettings = agentSoundSettings,
            generalSettingsRepository = generalSettingsRepository,
            keepaliveSettings = keepaliveSettings,
            liveNotificationSettings = liveNotificationSettings,
            agentLiveNotificationManager = agentLiveNotificationManager,
            approvalNotificationSettings = approvalNotificationSettings,
            agentApprovalNotificationManager = agentApprovalNotificationManager,
            subAgentEventBus = subAgentEventBus,
            agentNotificationCenter = agentNotificationCenter,
            agentDefinitionRepository = agentDefinitionRepository,
            pluginObservations = mockk(relaxed = true),
            workspaceRepository = workspaceRepository,
            context = context
        )
    }

    @Test
    fun inFlightAndQueuedTurnsKeepTheirCheckoutWhenForegroundChanges() = runBlocking {
        withTimeout(8_000) {
            val a = Workspace("A", "/projects/A", id = "a", backendId = backend.id, instanceId = backend.instanceId)
            val b = a.copy(name = "B", path = "/projects/B", id = "b")
            for (checkout in listOf(a, b)) {
                every { workspaceRepository.resolveWorkspace(checkout.ref) } returns checkout
                coEvery { sessionUseCase.getSessionById(checkout.id) } returns ChatSessionEntity(
                    id = checkout.id, title = checkout.name, workspacePath = checkout.path,
                    createdAt = 1L, updatedAt = 1L, providerId = "p1", model = "m1",
                    backendInstanceId = checkout.instanceId, workspaceId = checkout.id
                )
            }
            val aStarted = CompletableDeferred<Pair<WorkspaceRef?, String>>()
            val aResumed = CompletableDeferred<WorkspaceRef?>()
            val bStarted = CompletableDeferred<Pair<WorkspaceRef?, String>>()
            val aQueued = CompletableDeferred<Pair<WorkspaceRef?, String>>()
            val finishA = CompletableDeferred<Unit>()
            val finishB = CompletableDeferred<Unit>()
            every { agentWorkflow.executeEvents(any(), any(), any()) } answers {
                val request = invocation.args[0] as String
                val project = (invocation.args[1] as AgentContext).projectRoot
                flow {
                    val binding = BackendExecutionContext.binding()?.workspace?.ref
                    when (request) {
                        "first A" -> {
                            aStarted.complete(binding to project)
                            finishA.await()
                            aResumed.complete(BackendExecutionContext.binding()?.workspace?.ref)
                        }
                        "first B" -> {
                            bStarted.complete(binding to project)
                            finishB.await()
                        }
                        "queued A" -> aQueued.complete(binding to project)
                    }
                    emit(AgentEvent.Completed)
                }
            }
            foregroundWorkspace.value = a
            val jobA = requireNotNull(manager.executeAgentRequestStream("first A", targetSessionId = a.id))
            try {
                assertEquals(a.ref to a.path, aStarted.await())
                manager.enqueueAgentRequest("queued A", projectRoot = a.path, targetSessionId = a.id)
                foregroundWorkspace.value = b
                val jobB = requireNotNull(manager.executeAgentRequestStream("first B", targetSessionId = b.id))
                assertEquals(b.ref to b.path, bStarted.await())
                assertTrue(jobA.isActive)
                finishA.complete(Unit)
                assertEquals(a.ref, aResumed.await())
                assertEquals(a.ref to a.path, aQueued.await())
                assertTrue(jobB.isActive)
                finishB.complete(Unit)
                jobB.join()
                jobA.join()
            } finally {
                finishA.complete(Unit)
                finishB.complete(Unit)
            }
        }
    }

    @Test
    fun rewindWaitsForCompactionToExitAndBlocksNewRunUntilCommit() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val cancelling = CompletableDeferred<Unit>()
            val finishCancellation = CompletableDeferred<Unit>()
            val committing = CompletableDeferred<Unit>()
            val commitGate = CompletableDeferred<Unit>()
            coEvery {
                agentWorkflow.compactSession(any<com.aicode.feature.agent.domain.model.AgentContext>(), any())
            } coAnswers {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        cancelling.complete(Unit)
                        finishCancellation.await()
                    }
                }
            }
            val command = checkNotNull(manager.executeAgentRequestStream(
                "/compress", projectRoot = workspace, targetSessionId = sessionId
            ))
            started.await()
            val rewind = async {
                manager.withSessionRewind(sessionId) {
                    committing.complete(Unit)
                    commitGate.await()
                }
            }
            try {
                cancelling.await()
                assertFalse(committing.isCompleted)
                assertNull(manager.executeAgentRequestStream("too early", targetSessionId = sessionId))
                finishCancellation.complete(Unit)
                committing.await()
                assertTrue(command.isCompleted)
                assertNull(manager.executeAgentRequestStream("/compress", targetSessionId = sessionId))
            } finally {
                finishCancellation.complete(Unit)
                commitGate.complete(Unit)
            }
            assertTrue(rewind.await())
            checkNotNull(manager.executeAgentRequestStream("after rewind", targetSessionId = sessionId)).join()
        }
    }

    @Test
    fun rewindEstimateUsesReplayedHistoryWithoutChangingUsageAndDiscardsStaleResult() = runBlocking {
        withTimeout(5_000) {
            val history = listOf(AgentMessage.UserMessage(content = "retained request"))
            val estimate = ContextUsageEstimate("p1", "m1", AgentEvent.ContextUsage(640, 8_000, true))
            val computing = CompletableDeferred<Unit>()
            val ready = CompletableDeferred<Unit>()
            val contexts = mutableListOf<com.aicode.feature.agent.domain.model.AgentContext>()
            coEvery { messagePersistenceUseCase.buildHistory(sessionId, SessionUseCase.PENDING_TOOL_MARKER) } returns history
            coEvery { agentWorkflow.estimateContextUsage(capture(contexts), any()) } returns estimate
            manager.withSessionRewind(sessionId) { manager.estimateRewoundContext(sessionId).join() }
            assertEquals(history, contexts.single().history)
            assertEquals(RewindContextUsage.Ready(estimate, null, workspace), manager.rewindContextUsages.value[sessionId])
            coVerify(exactly = 0) { chatSessionDao.updateLastInputTokens(any(), any()) }
            coVerify(exactly = 0) { chatSessionDao.addTokenUsage(any(), any(), any()) }

            coEvery { agentWorkflow.estimateContextUsage(any(), any()) } coAnswers {
                computing.complete(Unit)
                ready.await()
                estimate
            }
            val stale = manager.estimateRewoundContext(sessionId)
            try {
                computing.await()
                assertTrue(manager.rewindContextUsages.value[sessionId] is RewindContextUsage.Calculating)
                checkNotNull(manager.executeAgentRequestStream("new run", targetSessionId = sessionId)).join()
            } finally {
                ready.complete(Unit)
            }
            stale.join()
            assertNull(manager.rewindContextUsages.value[sessionId])
        }
    }

    @Test
    fun enqueueCompress_runsCompactionAndQueuesSubsequentMessagesUntilFinished() {
        val compactionGate = CompletableDeferred<Unit>()
        coEvery {
            agentWorkflow.compactSession(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()
            )
        } coAnswers {
            compactionGate.await()
            true
        }

        manager.enqueueAgentRequest(
            request = "/compress",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/compress", id = any())
            agentWorkflow.compactSession(any<com.aicode.feature.agent.domain.model.AgentContext>(), any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>())
        }
        assertTrue(sessionId in manager.runningCommandSessions.value)

        // 压缩未完成前新消息入队，不立即触发 executeEvents
        manager.enqueueAgentRequest(
            request = "hello after compress",
            projectRoot = workspace,
            targetSessionId = sessionId
        )
        coVerify(exactly = 0) { agentWorkflow.executeEvents("hello after compress", any(), any()) }

        compactionGate.complete(Unit)

        coVerify(timeout = 2000) {
            agentWorkflow.executeEvents("hello after compress", any(), any())
        }
    }

    @Test
    fun enqueueUsage_persistsMarkdownSummaryWithoutInvokingWorkflow() {
        // 用量表文案已资源化：stub 成可识别的标记，断言表格行按资源拼装。
        // 注意 getString(res, vararg) 的 vararg 是一个数组（第二个调用参数），按下标取元素。
        every { context.getString(R.string.usage_table_header) } returns "| 项目 | 今日 | 累计 |"
        every { context.getString(R.string.usage_table_row, any(), any(), any()) } answers {
            val args = secondArg<Array<Any>>()
            "| ${args[0]} | ${args[1]} | ${args[2]} |"
        }
        every { context.getString(R.string.usage_table_calls) } returns "调用次数"
        every { context.getString(R.string.usage_table_estimated_cost) } returns "预估费用"
        every { context.getString(R.string.usage_table_input_tokens) } returns "输入"
        every { context.getString(R.string.usage_table_output_tokens) } returns "输出"
        every { context.getString(R.string.usage_table_cache_hit_tokens) } returns "缓存命中"

        manager.enqueueAgentRequest(
            request = "/usage",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/usage", id = any())
            messagePersistenceUseCase.persist(
                sessionId = sessionId,
                role = MessageRole.ASSISTANT,
                content = match { it.contains("| 调用次数 |") && it.contains("| 预估费用 |") },
                id = any(),
                isContextExcluded = true
            )
        }
        coVerify(exactly = 0) { agentWorkflow.executeEvents(any(), any(), any()) }
    }

    @Test
    fun enqueueSkillLeadingSlash_dispatchesSkillBodyAndDoesNotSwallowAsCommand() {
        skillsForTest = listOf(
            Skill(
                name = "deploy",
                description = "部署",
                instructions = "/usr/bin/deploy \$ARGUMENTS"
            )
        )
        runBlocking { slashCommandRegistry.refresh() }

        manager.enqueueAgentRequest(
            request = "/deploy prod",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/deploy prod", id = any())
            agentWorkflow.executeEvents("/usr/bin/deploy prod", any(), any())
        }
    }

    @Test
    fun enqueueGoal_updatesGoalAndStartsFirstTurn() {
        manager.enqueueAgentRequest(
            request = "/goal 完成单测",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/goal 完成单测", id = any())
            sessionUseCase.setGoal(sessionId, "完成单测", any(), any())
            agentWorkflow.executeEvents(match { it.contains("继续推进目标：完成单测") }, any(), any())
        }
    }

    @Test
    fun enqueueInit_persistsUserCommandAndRunsResolvedPrompt() {
        manager.enqueueAgentRequest(
            request = "/init focus on tests",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/init focus on tests", id = any())
            agentWorkflow.executeEvents("init prompt focus on tests", any(), any())
        }
    }

    @Test
    fun enqueueCompressWhileBusy_queuesAndCompactsAfterActiveTurnFinishes() {
        val turnGate = CompletableDeferred<Unit>()
        every { agentWorkflow.executeEvents("running turn", any(), any()) } returns flow {
            turnGate.await()
        }
        coEvery {
            agentWorkflow.compactSession(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()
            )
        } returns true

        manager.enqueueAgentRequest(
            request = "running turn",
            projectRoot = workspace,
            targetSessionId = sessionId
        )
        coVerify(timeout = 2000) {
            agentWorkflow.executeEvents("running turn", any(), any())
        }

        manager.enqueueAgentRequest(
            request = "/compress",
            projectRoot = workspace,
            targetSessionId = sessionId
        )
        coVerify(exactly = 0) { agentWorkflow.compactSession(any<com.aicode.feature.agent.domain.model.AgentContext>(), any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()) }

        turnGate.complete(Unit)

        coVerify(timeout = 2000) {
            messagePersistenceUseCase.persist(sessionId, MessageRole.USER, "/compress", id = any())
            agentWorkflow.compactSession(any<com.aicode.feature.agent.domain.model.AgentContext>(), any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>())
        }
    }

    @Test
    fun enqueueUnknownSlashText_fallsBackToNormalUserMessage() {
        manager.enqueueAgentRequest(
            request = "/etc/hosts",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            agentWorkflow.executeEvents("/etc/hosts", any(), any())
        }
    }

    @Test
    fun routeBySessionWorkflowId_usesPluginWorkflowForExecuteCompactAndTitle() {
        val pluginWorkflow = mockk<AgentWorkflow>(relaxed = true)
        val pluginWorkflowId = "plugin-a:custom-workflow"
        workflowRegistry.syncPluginWorkflows(
            "plugin-a",
            listOf(WorkflowDescriptor(pluginWorkflowId, "自定义工作流") to pluginWorkflow)
        )
        every { pluginWorkflow.executeEvents(any(), any(), any()) } returns flow {
            emit(AgentEvent.AssistantDelta("ok", "m1"))
            emit(AgentEvent.Completed)
        }
        coEvery {
            pluginWorkflow.generateTitle(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<String>()
            )
        } returns "自定义标题"
        coEvery {
            pluginWorkflow.compactSession(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()
            )
        } returns true
        coEvery { sessionUseCase.getSessionById(sessionId) } returns ChatSessionEntity(
            id = sessionId,
            title = "测试会话",
            workspacePath = workspace,
            createdAt = 1L,
            updatedAt = 1L,
            providerId = "p1",
            model = "m1",
            mode = AgentMode.BUILD.name,
            workflowId = pluginWorkflowId
        )

        manager.enqueueAgentRequest(
            request = "hello plugin workflow",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            pluginWorkflow.executeEvents(
                "hello plugin workflow",
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<List<com.aicode.feature.agent.domain.tool.AgentTool>>()
            )
            pluginWorkflow.generateTitle(any<com.aicode.feature.agent.domain.model.AgentContext>(), "hello plugin workflow")
            sessionUseCase.updateTitle(sessionId, "自定义标题")
        }
        coVerify(exactly = 0) {
            agentWorkflow.executeEvents(
                any<String>(),
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<List<com.aicode.feature.agent.domain.tool.AgentTool>>()
            )
            agentWorkflow.generateTitle(any<com.aicode.feature.agent.domain.model.AgentContext>(), any<String>())
        }

        manager.enqueueAgentRequest(
            request = "/compress",
            projectRoot = workspace,
            targetSessionId = sessionId
        )

        coVerify(timeout = 2000) {
            pluginWorkflow.compactSession(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()
            )
        }
        coVerify(exactly = 0) {
            agentWorkflow.compactSession(
                any<com.aicode.feature.agent.domain.model.AgentContext>(),
                any<suspend (com.aicode.feature.agent.domain.workflow.AgentEvent) -> Unit>()
            )
        }
    }

    @Test
    fun concurrentEnqueue_neverRunsTwoTurnsOnOneSession() {
        val gate = CompletableDeferred<Unit>()
        val running = AtomicInteger(0)
        val maxRunning = AtomicInteger(0)
        val started = AtomicInteger(0)
        every { agentWorkflow.executeEvents(any(), any(), any()) } answers {
            flow {
                started.incrementAndGet()
                val now = running.incrementAndGet()
                maxRunning.updateAndGet { maxOf(it, now) }
                try {
                    gate.await()
                } finally {
                    running.decrementAndGet()
                }
            }
        }

        val threads = 8
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val workers = (1..threads).map { i ->
            thread {
                ready.countDown()
                go.await()
                manager.enqueueAgentRequest(
                    request = "req-$i",
                    projectRoot = workspace,
                    targetSessionId = sessionId
                )
            }
        }
        ready.await()
        go.countDown()
        workers.forEach { it.join() }

        coVerify(timeout = 2000) { agentWorkflow.executeEvents(any(), any(), any()) }
        Thread.sleep(300)
        assertEquals(1, started.get())
        assertEquals(1, maxRunning.get())
        assertEquals(threads - 1, manager.queuedRequests.value[sessionId].orEmpty().size)
        gate.complete(Unit)
    }

    @Test
    fun turnFinish_withPendingNotificationAndQueuedRequest_startsOnlyOneNextTurn() {
        val notification = com.aicode.feature.agent.domain.notification.PendingNotification(
            kind = com.aicode.feature.agent.domain.notification.AgentNotificationKind.BACKGROUND_TASK,
            sourceId = "tab-1",
            title = "bg",
            outcome = com.aicode.feature.agent.domain.notification.NotificationOutcome.COMPLETED,
            exitCode = 0,
            seq = 1L
        )
        every { agentNotificationCenter.peek(sessionId) } returns listOf(notification)

        val firstGate = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val running = AtomicInteger(0)
        val maxRunning = AtomicInteger(0)
        val started = AtomicInteger(0)
        every { agentWorkflow.executeEvents(any(), any(), any()) } answers {
            val index = started.incrementAndGet()
            flow {
                val now = running.incrementAndGet()
                maxRunning.updateAndGet { maxOf(it, now) }
                try {
                    (if (index == 1) firstGate else secondGate).await()
                } finally {
                    running.decrementAndGet()
                }
            }
        }

        manager.enqueueAgentRequest(request = "first", projectRoot = workspace, targetSessionId = sessionId)
        coVerify(timeout = 2000) { agentWorkflow.executeEvents("first", any(), any()) }
        manager.enqueueAgentRequest(request = "queued", projectRoot = workspace, targetSessionId = sessionId)

        firstGate.complete(Unit)
        coVerify(timeout = 2000) { agentWorkflow.executeEvents(any(), any(), any()) }
        Thread.sleep(500)

        assertEquals(2, started.get())
        assertEquals(1, maxRunning.get())
        secondGate.complete(Unit)
    }

    /**
     * 停止后立刻发消息的回归（用户实测：AI 执行 sleep 时中断，再发消息会卡在队列里）。
     *
     * 旧 job 从 cancel 到真正退出之间有真空期：UI 已切 Idle，但 sessionJobs 尚未摘除。
     * 这段真空期里请求不能并发成第二个 run，旧 run 一结束就立刻被消费。
     *
     * 只断言最终不变量：第二轮必须被启动、队列最终清空、任何时刻都不并发两个 run。
     * 不检查「请求此刻躺在队列里 / 会话标记为 cancelling」这类中间态：首轮挂在
     * CompletableDeferred.await() 上，job.cancel() 会让它立刻抛出并退出，这段窗口在单测里
     * 长短不定，慢机器上等不到。
     */
    @Test
    fun stopThenEnqueue_runsAfterPreviousTurnExitsWithoutConcurrentRun() {
        val firstGate = CompletableDeferred<Unit>()
        val running = AtomicInteger(0)
        val maxRunning = AtomicInteger(0)
        val started = AtomicInteger(0)
        every { agentWorkflow.executeEvents(any(), any(), any()) } answers {
            val index = started.incrementAndGet()
            flow {
                val now = running.incrementAndGet()
                maxRunning.updateAndGet { maxOf(it, now) }
                try {
                    // 仅第一轮挂住，模拟 sleep 中的长命令；第二轮立即跑完。
                    if (index == 1) firstGate.await()
                } finally {
                    running.decrementAndGet()
                }
            }
        }

        manager.enqueueAgentRequest(request = "long-sleep", projectRoot = workspace, targetSessionId = sessionId)
        coVerify(timeout = 2000) { agentWorkflow.executeEvents("long-sleep", any(), any()) }
        // 轮询等待第一轮真正进入 flow 体（不阻塞测试线程，避免与 manager 自己的调度器互相等待）。
        waitFor("首轮进入执行") { running.get() == 1 }

        manager.stopAgentSession(sessionId)
        // 用户看到「已停止」后立刻发下一条。
        manager.enqueueAgentRequest(request = "after-stop", projectRoot = workspace, targetSessionId = sessionId)

        // 放行第一轮（若取消尚未让它退出，这里模拟被强杀后 flow 退出），队列应随即被消费。
        firstGate.complete(Unit)

        coVerify(timeout = 3000) { agentWorkflow.executeEvents("after-stop", any(), any()) }
        waitFor("等待队列清空") { manager.queuedRequests.value[sessionId].orEmpty().isEmpty() }
        assertEquals(2, started.get())
        assertEquals(1, maxRunning.get())
        assertFalse(manager.cancellingSessions.value.contains(sessionId))
    }

    /** 轮询等待条件成立（最多 [timeoutMs]），避免固定 sleep 造成的偶发失败。 */
    private fun waitFor(what: String, timeoutMs: Long = 3000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(20)
        }
        assertTrue("等待超时：$what", condition())
    }
}
