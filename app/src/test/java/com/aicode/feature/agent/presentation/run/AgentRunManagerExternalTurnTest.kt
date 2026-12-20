package com.aicode.feature.agent.presentation.run

import android.content.Context
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.command.SlashCommandRegistry
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.LlmCallRecordRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.permission.PermissionRulesRepository
import com.aicode.feature.agent.domain.provider.WorkspaceModelPreferences
import com.aicode.feature.agent.domain.notification.AgentNotificationCenter
import com.aicode.feature.agent.domain.provider.RetryErrorInfo
import com.aicode.feature.agent.domain.provider.RetryErrorKind
import com.aicode.feature.agent.domain.session.AgentChatRequestBus
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.subagent.AgentDefinitionRepository
import com.aicode.feature.agent.domain.subagent.SubAgentEventBus
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.domain.workflow.AgentEvent
import com.aicode.feature.agent.domain.workflow.AgentWorkflow
import com.aicode.feature.agent.domain.workflow.AgentWorkflowRegistry
import com.aicode.feature.agent.domain.workflow.WorkflowDescriptor
import com.aicode.feature.agent.presentation.AgentUIState
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import com.aicode.feature.settings.domain.service.ModelCostCalculator
import com.aicode.feature.execution.domain.TerminalSessionProvider
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import io.mockk.Called
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentRunManagerExternalTurnTest {

    private val defaultWorkflow = mockk<AgentWorkflow>(relaxed = true)
    private val workflowRegistry = AgentWorkflowRegistry(defaultWorkflow)
    private val toolRegistry = mockk<ToolRegistry>(relaxed = true)
    private val messageRepository = mockk<MessageRepository>(relaxed = true)
    private val chatSessionRepository = mockk<ChatSessionRepository>(relaxed = true)
    private val llmCallRecordRepository = mockk<LlmCallRecordRepository>(relaxed = true)
    private val aiProviderRepository = mockk<AIProviderRepository>(relaxed = true)
    private val modelCostCalculator = mockk<ModelCostCalculator>(relaxed = true)
    private val toolPermissionManager = mockk<ToolPermissionManager>(relaxed = true)
    private val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
    private val messagePersistenceUseCase = mockk<MessagePersistenceUseCase>(relaxed = true)
    private val checkpointManager = mockk<CheckpointManager>(relaxed = true)
    private val slashCommandRegistry = mockk<SlashCommandRegistry>(relaxed = true)
    private val defaultModelSettingsRepository = mockk<DefaultModelSettingsRepository>(relaxed = true)
    private val agentChatRequestBus = mockk<AgentChatRequestBus>(relaxed = true)
    private val agentRunStateStore = AgentRunStateStore()
    private val terminalSessionProvider = mockk<TerminalSessionProvider>(relaxed = true)
    private val generalSettingsRepository = mockk<AgentRuntimeSettings>(relaxed = true)
    private val subAgentEventBus = mockk<SubAgentEventBus>(relaxed = true)
    private val agentNotificationCenter = mockk<AgentNotificationCenter>(relaxed = true)
    private val agentDefinitionRepository = mockk<AgentDefinitionRepository>(relaxed = true)
    private val context = mockk<Context>(relaxed = true)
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

    private lateinit var manager: AgentRunManager

    @Before
    fun setUp() {
        every { toolRegistry.getAvailableTools() } returns emptyList()
        every { defaultWorkflow.executeEvents(any(), any(), any()) } returns emptyFlow()

        val workspaceRepository = mockk<WorkspaceRepository> {
            every { current } returns MutableStateFlow(null)
            every { bindBrowserWorkspace(any()) } returns null
            every { resolveWorkspace(any()) } returns null
            every { resolveLegacyWorkspace(any()) } answers {
                val path = invocation.args[0] as String
                Workspace(
                    name = path.trimEnd('/').substringAfterLast('/'),
                    path = path,
                    id = path,
                    backendId = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
                    instanceId = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
                )
            }
        }
        val turnContextFactory = TurnContextFactory(
            toolRegistry = toolRegistry,
            permissionRulesRepository = mockk<PermissionRulesRepository>(relaxed = true),
            sessionUseCase = sessionUseCase,
            messagePersistenceUseCase = messagePersistenceUseCase,
            llmCallUsageStore = LlmCallUsageStore(
                llmCallRecordRepository = llmCallRecordRepository,
                aiProviderRepository = aiProviderRepository,
                modelCostCalculator = modelCostCalculator,
                sessionUseCase = sessionUseCase,
                messagePersistenceUseCase = messagePersistenceUseCase
            ),
            defaultModelSettingsRepository = defaultModelSettingsRepository,
            workspaceModelPreferences = mockk<WorkspaceModelPreferences>(relaxed = true),
            agentDefinitionRepository = agentDefinitionRepository
        )
        manager = AgentRunManager(
            workflowRegistry = workflowRegistry,
            messageRepository = messageRepository,
            chatSessionRepository = chatSessionRepository,
            toolPermissionManager = toolPermissionManager,
            sessionUseCase = sessionUseCase,
            messagePersistenceUseCase = messagePersistenceUseCase,
            slashCommandRegistry = slashCommandRegistry,
            agentChatRequestBus = agentChatRequestBus,
            agentRunStateStore = agentRunStateStore,
            terminalSessionProvider = terminalSessionProvider,
            generalSettingsRepository = generalSettingsRepository,
            subAgentEventBus = subAgentEventBus,
            agentNotificationCenter = agentNotificationCenter,
            observationEvents = mockk(relaxed = true),
            runNotifier = mockk(relaxed = true),
            runKeepalive = mockk(relaxed = true),
            runContextResolver = RunContextResolver(backendRegistry, workspaceRepository, sessionUseCase),
            turnContextFactory = turnContextFactory,
            roomTurnPreparer = RoomTurnPreparer(
                sessionUseCase = sessionUseCase,
                messagePersistenceUseCase = messagePersistenceUseCase,
                checkpointManager = checkpointManager,
                agentNotificationCenter = agentNotificationCenter,
                workflowRegistry = workflowRegistry,
                turnContextFactory = turnContextFactory
            ),
            llmCallUsageStore = LlmCallUsageStore(
                llmCallRecordRepository = llmCallRecordRepository,
                aiProviderRepository = aiProviderRepository,
                modelCostCalculator = modelCostCalculator,
                sessionUseCase = sessionUseCase,
                messagePersistenceUseCase = messagePersistenceUseCase
            ),
            stoppedRunPersistence = StoppedRunPersistence(messagePersistenceUseCase),
            context = context
        )
    }

    @Test
    fun launchExternalTurn_streamsPluginWorkflowWithoutWritingRoom() = runBlocking {
        val pluginWorkflow = mockk<AgentWorkflow>(relaxed = true)
        val workflowId = "plugin.remote:agent"
        val extSessionId = "ext:plugin.remote:s1"
        workflowRegistry.syncPluginWorkflows(
            "plugin.remote",
            listOf(WorkflowDescriptor(workflowId, "外部工作流") to pluginWorkflow)
        )

        val deltaGate = CompletableDeferred<Unit>()
        val toolGate = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        val assistantPersisted = CompletableDeferred<Unit>()
        val toolPersisted = CompletableDeferred<Unit>()
        val committedEvents = mutableListOf<AgentEvent>()
        var finishedSuccess: Boolean? = null
        val contextSlot = slot<AgentContext>()

        every { pluginWorkflow.executeEvents("请修复单测", capture(contextSlot), any()) } returns flow {
            emit(AgentEvent.Retrying(1, 3, RetryErrorInfo(RetryErrorKind.TIMEOUT)))
            emit(AgentEvent.KeySwitched(2, 3))
            emit(AgentEvent.CompactionStarted(1200))
            emit(AgentEvent.CompactionFinished)
            emit(AgentEvent.ContextUsage(inputTokens = 640, inputBudget = 8000, estimated = false))
            emit(AgentEvent.ReasoningDelta("先查看文件", "msg-1"))
            emit(AgentEvent.AssistantDelta("正在处理", "msg-1"))
            deltaGate.complete(Unit)

            emit(AgentEvent.ToolCallPreparing("bash"))
            emit(AgentEvent.ToolCallStarted("call-1", "bash", "{\"command\":\"ls\"}"))
            emit(AgentEvent.ToolCallProgress("call-1", "bash", "fileA.kt\n"))
            toolGate.complete(Unit)
            finishGate.await()

            emit(
                AgentEvent.ToolCallFinished(
                    id = "call-1",
                    toolName = "bash",
                    result = "fileA.kt",
                    isError = false,
                    persisted = toolPersisted
                )
            )
            emit(
                AgentEvent.AssistantText(
                    content = "已完成检查",
                    reasoning = "先查看文件",
                    inputTokens = 100,
                    outputTokens = 25,
                    messageId = "msg-1",
                    persisted = assistantPersisted
                )
            )
            emit(AgentEvent.Completed)
        }

        val history = listOf(AgentMessage.UserMessage(id = "u0", content = "上一轮"))
        val job = manager.launchExternalTurn(
            externalSessionId = extSessionId,
            workflowId = workflowId,
            request = "请修复单测",
            workspacePath = "/remote/proj",
            history = history,
            providerId = "ext-provider",
            model = "ext-model",
            mode = AgentMode.PLAN,
            onCommittedEvent = { committedEvents += it },
            onFinished = { succeeded -> finishedSuccess = succeeded }
        )

        withTimeout(3000) { deltaGate.await() }
        assertTrue(manager.agentStates.value[extSessionId] is AgentUIState.Streaming)
        val streaming = manager.streamingAssistants.value[extSessionId]
        assertNotNull(streaming)
        assertEquals("正在处理", streaming?.content)
        assertEquals("先查看文件", streaming?.reasoning)

        withTimeout(3000) { toolGate.await() }
        val runningTool = manager.runningTools.value[extSessionId]?.get("tool_call-1")
        assertNotNull(runningTool)
        assertEquals("bash", runningTool?.toolName)
        assertEquals("fileA.kt\n", runningTool?.text)
        assertEquals("{\"command\":\"ls\"}", runningTool?.toolArgs)
        assertEquals(640, manager.contextUsages.value[extSessionId]?.inputTokens)

        finishGate.complete(Unit)
        withTimeout(3000) { job.join() }

        assertTrue(toolPersisted.isCompleted)
        assertTrue(assistantPersisted.isCompleted)
        assertEquals(true, finishedSuccess)
        assertEquals(2, committedEvents.size)
        assertTrue(committedEvents[0] is AgentEvent.ToolCallFinished)
        assertTrue(committedEvents[1] is AgentEvent.AssistantText)
        assertTrue(manager.agentStates.value[extSessionId] is AgentUIState.Idle)
        assertTrue(manager.runningTools.value[extSessionId].isNullOrEmpty())
        assertEquals("已完成检查", manager.streamingAssistants.value[extSessionId]?.content)
        assertEquals(true, manager.streamingAssistants.value[extSessionId]?.persisted)
        assertEquals(extSessionId, contextSlot.captured.sessionId)
        assertEquals("/remote/proj", contextSlot.captured.projectRoot)
        assertEquals(AgentMode.PLAN, contextSlot.captured.mode)
        assertEquals(history, contextSlot.captured.history)

        verify(exactly = 0) { defaultWorkflow.executeEvents(any(), any(), any()) }
        verify {
            chatSessionRepository wasNot Called
            messageRepository wasNot Called
            checkpointManager wasNot Called
            messagePersistenceUseCase wasNot Called
        }
        coVerify(exactly = 0) {
            sessionUseCase.touch(any(), any())
        }
    }

    @Test
    fun launchExternalTurn_preventsConcurrentRunsForSameSession() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val extSessionId = "ext:dup"
        every { defaultWorkflow.executeEvents("first", any(), any()) } returns flow {
            gate.await()
            emit(AgentEvent.Completed)
        }

        val firstJob = manager.launchExternalTurn(
            externalSessionId = extSessionId,
            workflowId = null,
            request = "first",
            workspacePath = "/tmp/ws"
        )
        val secondJob = manager.launchExternalTurn(
            externalSessionId = extSessionId,
            workflowId = null,
            request = "second",
            workspacePath = "/tmp/ws"
        )

        assertSame(firstJob, secondJob)
        gate.complete(Unit)
        withTimeout(3000) { firstJob.join() }

        verify(exactly = 1) { defaultWorkflow.executeEvents("first", any(), any()) }
        verify(exactly = 0) { defaultWorkflow.executeEvents("second", any(), any()) }
    }

    @Test
    fun launchExternalTurn_failureAndStopDoNotTouchRoom() = runBlocking {
        val failSessionId = "ext:fail"
        var failFinished: Boolean? = null
        every { defaultWorkflow.executeEvents("boom", any(), any()) } returns flow {
            emit(AgentEvent.Failed("remote error"))
        }

        val failJob = manager.launchExternalTurn(
            externalSessionId = failSessionId,
            workflowId = null,
            request = "boom",
            workspacePath = "/tmp/ws",
            onFinished = { succeeded -> failFinished = succeeded }
        )
        withTimeout(3000) { failJob.join() }

        assertEquals(false, failFinished)
        assertEquals(AgentUIState.Error("remote error"), manager.agentStates.value[failSessionId])

        val stopSessionId = "ext:stop"
        val startedGate = CompletableDeferred<Unit>()
        val hangGate = CompletableDeferred<Unit>()
        var stopFinished: Boolean? = null
        every { defaultWorkflow.executeEvents("hang", any(), any()) } returns flow {
            emit(AgentEvent.AssistantDelta("partial", "m-stop"))
            emit(AgentEvent.ToolCallStarted("c-stop", "bash", "{}"))
            startedGate.complete(Unit)
            hangGate.await()
        }

        val stopJob = manager.launchExternalTurn(
            externalSessionId = stopSessionId,
            workflowId = null,
            request = "hang",
            workspacePath = "/tmp/ws",
            onFinished = { succeeded -> stopFinished = succeeded }
        )
        withTimeout(3000) { startedGate.await() }
        manager.stopAgentSession(stopSessionId)
        withTimeout(3000) { stopJob.join() }

        assertEquals(false, stopFinished)
        assertFalse(manager.isSessionRunning(stopSessionId))
        assertTrue(manager.agentStates.value[stopSessionId] is AgentUIState.Idle)
        assertTrue(manager.runningTools.value[stopSessionId].isNullOrEmpty())

        verify {
            chatSessionRepository wasNot Called
            messageRepository wasNot Called
            checkpointManager wasNot Called
            messagePersistenceUseCase wasNot Called
        }
    }
}
