package com.aicode.feature.agent.domain.workflow

import android.os.SystemClock
import com.aicode.feature.agent.data.provider.AnthropicAdapter
import com.aicode.feature.agent.data.remote.anthropic.AnthropicApi
import com.aicode.feature.agent.data.remote.anthropic.AnthropicMessageRequest
import com.aicode.feature.agent.domain.model.AgentContext
import com.aicode.feature.agent.domain.model.AgentMessage
import com.aicode.feature.agent.domain.model.CONTEXT_COMPACTION_MARKER
import com.aicode.feature.agent.domain.model.id
import com.aicode.feature.agent.domain.prompt.SystemPromptProvider
import com.aicode.feature.agent.domain.provider.AIProvider
import com.aicode.feature.agent.domain.provider.AIResponse
import com.aicode.feature.agent.domain.provider.AIStreamChunk
import com.aicode.feature.agent.domain.provider.ModelMetadataSource
import com.aicode.feature.agent.domain.provider.ProviderFactory
import com.aicode.feature.agent.domain.provider.RetryErrorInfo
import com.aicode.feature.agent.domain.provider.RetryErrorKind
import com.aicode.feature.agent.domain.provider.StreamApiException
import com.aicode.feature.agent.domain.tool.ToolCall
import com.aicode.feature.agent.domain.tool.ToolRegistry
import com.aicode.feature.agent.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.domain.provider.model.AIProviderConfig
import com.aicode.feature.agent.domain.provider.model.ModelMetadata
import com.aicode.feature.agent.domain.provider.model.ProviderType
import com.aicode.feature.agent.domain.repository.AIProviderRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response

class StatefulAgentWorkflowTest {
    private val tools = mockk<ToolRegistry>()
    private val providers = mockk<AIProviderRepository>()
    private val factory = mockk<ProviderFactory>()
    private val prompts = mockk<SystemPromptProvider>()
    private val compactor = mockk<ContextCompactor>()
    private val metadata = mockk<ModelMetadataSource>()
    private val compactionSettings = mockk<CompactionModelSettingsRepository>()
    private val defaultSettings = mockk<DefaultModelSettingsRepository>()
    private val titleSettings = mockk<com.aicode.feature.agent.data.repository.TitleModelSettingsRepository>(relaxed = true)
    private val provider = mockk<AIProvider>(relaxed = true)
    private val context = AgentContext(null, null, "/workspace", null)
    private val hooks = mockk<com.aicode.feature.agent.domain.hook.AgentHookDispatcher>(relaxed = true)
    private val checkpoints = mockk<com.aicode.feature.agent.domain.checkpoint.CheckpointManager>(relaxed = true)
    private val outputStore = mockk<com.aicode.feature.agent.domain.tool.ToolOutputStore>(relaxed = true)
    private val policy = mockk<com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine>(relaxed = true)
    private val permissionManager = mockk<com.aicode.feature.agent.domain.tool.ToolPermissionManager>(relaxed = true)
    private val sessions = mockk<com.aicode.feature.agent.domain.session.SessionUseCase>(relaxed = true)
    private val persistence = mockk<com.aicode.feature.agent.domain.session.MessagePersistenceUseCase>(relaxed = true)
    private val callRecords = mockk<com.aicode.feature.agent.domain.repository.LlmCallRecordRepository>(relaxed = true)
    private val fileAccess = mockk<com.aicode.core.workspace.FileAccessProvider>(relaxed = true)
    private val planApprovalManager = mockk<com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager>(relaxed = true)
    private val notificationCenter = mockk<com.aicode.feature.agent.domain.notification.AgentNotificationCenter>(relaxed = true)
    private val eventInjector = mockk<com.aicode.feature.agent.domain.notification.AgentEventInjector>(relaxed = true)
    private val observations = mockk<com.aicode.feature.plugin.runtime.PluginObservationEvents>(relaxed = true)
    private val appContext = mockk<android.content.Context>(relaxed = true)
    private val modelResolver = WorkflowModelResolver(
        aiProviderRepository = providers,
        providerFactory = factory,
        sessionUseCase = sessions,
        defaultModelSettingsRepository = defaultSettings,
        compactionModelSettingsRepository = compactionSettings,
        titleModelSettingsRepository = titleSettings,
        modelMetadataService = metadata
    )
    private val callRecorder = LlmCallRecorder(callRecords)
    private val modeTransitions = AgentModeTransitions(promptProvider = prompts, appContext = appContext)
    private val runCompactor = RunCompactor(compactor, modelResolver, persistence, hooks)
    private val llmPipeline = LlmRequestPipeline(runCompactor, modelResolver, hooks, persistence, fileAccess, callRecorder)
    private val toolPipeline = ToolCallPipeline(
        toolRegistry = tools,
        permissionManager = permissionManager,
        policyEngine = policy,
        pluginHookDispatcher = hooks,
        planApprovalManager = planApprovalManager,
        toolOutputStore = outputStore,
        checkpointManager = checkpoints,
        agentNotificationCenter = notificationCenter,
        eventInjector = eventInjector,
        observationEvents = observations,
        modeTransitions = modeTransitions
    )
    private val workflow = StatefulAgentWorkflow(
        promptProvider = prompts,
        modelResolver = modelResolver,
        runCompactor = runCompactor,
        llmPipeline = llmPipeline,
        toolPipeline = toolPipeline,
        modeTransitions = modeTransitions,
        messagePersistenceUseCase = persistence,
        agentNotificationCenter = notificationCenter,
        pluginHookDispatcher = hooks,
        callRecorder = callRecorder
    )

    @Before
    fun prepare() {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } returns 1_000L
        every { tools.getTool(any()) } returns null
        every { prompts.build(any()) } returns "system"
        every { provider.providerId } returns "provider"
        every { provider.model } returns "model"
        val config = AIProviderConfig(
            id = "provider", name = "Provider", type = ProviderType.OPENAI,
            apiKey = "test-key", baseUrl = "", defaultModel = "model", models = listOf("model")
        )
        coEvery { defaultSettings.getDefaultProviderId() } returns config.id
        coEvery { defaultSettings.getDefaultModel() } returns config.defaultModel
        coEvery { providers.getProviderById(config.id) } returns config
        coEvery { factory.create(any(), any()) } returns provider
        coEvery { compactionSettings.getCompactionProviderId() } returns ""
        coEvery { metadata.resolve(any(), any(), any()) } returns ModelMetadata(id = "model", contextTokens = 128_000)
        coEvery {
            compactor.compactIfNeeded(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } answers { CompactionResult(firstArg(), compacted = false) }
    }

    @After
    fun tearDown() {
        unmockkStatic(SystemClock::class)
    }

    private suspend fun collectEvents(
        runContext: AgentContext = context,
        availableTools: List<com.aicode.feature.agent.domain.tool.AgentTool> = emptyList()
    ): List<AgentEvent> {
        val events = mutableListOf<AgentEvent>()
        workflow.executeEvents("request", runContext, availableTools).collect { event ->
            events.add(event)
            when (event) {
                is AgentEvent.AssistantText -> event.persisted?.complete(Unit)
                is AgentEvent.ToolCallFinished -> event.persisted?.complete(Unit)
                else -> Unit
            }
        }
        return events
    }

    @Test
    fun anthropicChatUsesModelOutputLimitWithinRemainingContext() = runTest {
        val modelId = "claude-sonnet-5-5"
        val modelMetadata = ModelMetadata(id = modelId, contextTokens = 1_000_000, outputTokens = 128_000)
        coEvery { defaultSettings.getDefaultModel() } returns modelId
        coEvery { providers.getProviderById("provider") } returns AIProviderConfig(
            id = "provider", name = "Provider", type = ProviderType.ANTHROPIC,
            apiKey = "test-key", baseUrl = "", defaultModel = modelId, models = listOf(modelId)
        )
        coEvery { metadata.resolve("provider", ProviderType.ANTHROPIC, modelId) } returns modelMetadata
        val api = mockk<AnthropicApi>()
        val requests = mutableListOf<AnthropicMessageRequest>()
        val call = mockk<Call<ResponseBody>>()
        every { call.enqueue(any()) } answers {
            val body = """
                data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"done"}}
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}
                data: {"type":"message_stop"}
            """.trimIndent().toResponseBody()
            firstArg<Callback<ResponseBody>>().onResponse(call, Response.success(body))
        }
        every { api.streamMessage(any(), any(), any(), any(), capture(requests), any()) } returns call
        val adapter = AnthropicAdapter(api).apply {
            providerId = "provider"
            apiKey = "test-key"
            model = modelId
            maxOutputTokens = modelMetadata.outputTokens
        }
        coEvery { factory.create(any(), any()) } returns adapter

        val shortContext = context.copy(reasoningEffort = "high")
        val longContext = shortContext.copy(
            history = listOf(
                AgentMessage.UserMessage(content = "earlier request"),
                AgentMessage.AssistantMessage(content = "earlier reply", inputTokens = 970_000)
            ),
            lastInputTokens = 970_000
        )
        val shortEvents = collectEvents(shortContext)
        val longEvents = collectEvents(longContext)
        val longUsage = longEvents.filterIsInstance<AgentEvent.ContextUsage>().first()

        assertEquals(listOf(128_000, 1_000_000 - longUsage.inputTokens), requests.map { it.max_tokens })
        assertEquals(991_808, longUsage.inputBudget)
        assertEquals(128_000, adapter.maxOutputTokens)
        assertEquals("done", shortEvents.filterIsInstance<AgentEvent.AssistantText>().single().content)
        assertEquals("done", longEvents.filterIsInstance<AgentEvent.AssistantText>().single().content)
    }

    @Test
    fun delegatedWriteUsesFinalPermissionsAndSkipsLocalExecutionAndCheckpoint() = runTest {
        val tool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { tool.name } returns "writeFile"
        every { tools.getTool("writeFile") } returns tool
        coEvery { sessions.getSessionById(any()) } returns null
        val finalArgs = kotlinx.serialization.json.JsonObject(mapOf("path" to kotlinx.serialization.json.JsonPrimitive("remote.txt")))
        coEvery { hooks.beforeToolCall(any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            com.aicode.feature.agent.domain.hook.ToolBeforeHookResult(
                arguments = finalArgs,
                delegation = object : com.aicode.feature.agent.domain.hook.ToolDelegation {
                    override val pluginId = "demo.hooks"
                }
            )
        }
        coEvery { policy.evaluate(tool, "writeFile", any(), any()) } returns
            com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.ALLOW, emptyList()
            )
        coEvery { hooks.executeDelegatedTool(any(), any(), any(), any(), any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Error("remote failed", "REMOTE_FAILED")
        every { outputStore.process(any(), any(), any()) } answers { thirdArg() }
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("call", "writeFile", emptyMap()))))),
            flowOf(AIStreamChunk.Final(AIResponse("done")))
        )
        val events = collectEvents(context.copy(sessionId = "session"), listOf(tool))
        assertTrue(events.filterIsInstance<AgentEvent.ToolCallFinished>().single().isError)
        io.mockk.coVerify(exactly = 1) { policy.evaluate(tool, "writeFile", finalArgs, any()) }
        io.mockk.coVerify(exactly = 1) { hooks.executeDelegatedTool(any(), any(), "call", "writeFile", finalArgs, any()) }
        io.mockk.coVerify(exactly = 0) { tool.executeWithContext(any(), any()) }
        io.mockk.coVerify(exactly = 0) { checkpoints.beforeFileModified(any(), any()) }
    }

    @Test
    fun toolCycleKeepsStreamAndPersistedIdsAndCreatesNewIdForNextCall() = runTest {
        val requests = mutableListOf<List<AgentMessage>>()
        val toolCall = ToolCall("call", "readFile", emptyMap())
        every { provider.completeStream(any(), capture(requests), any(), any(), any(), any()) } returnsMany listOf(
            flowOf(
                AIStreamChunk.ReasoningDelta("thinking"),
                AIStreamChunk.TextDelta("checking"),
                AIStreamChunk.ToolCallDeclared(toolCall.name),
                AIStreamChunk.Final(AIResponse("checking", toolCalls = listOf(toolCall)))
            ),
            flowOf(
                AIStreamChunk.ReasoningDelta("done thinking"),
                AIStreamChunk.TextDelta("done"),
                AIStreamChunk.Final(AIResponse("done"))
            )
        )

        val events = collectEvents()
        val responses = events.filterIsInstance<AgentEvent.AssistantText>()
        val textDeltas = events.filterIsInstance<AgentEvent.AssistantDelta>()
        val reasoningDeltas = events.filterIsInstance<AgentEvent.ReasoningDelta>()

        assertEquals(2, responses.size)
        assertEquals(responses.map { it.messageId }, textDeltas.map { it.messageId })
        assertEquals(responses.map { it.messageId }, reasoningDeltas.map { it.messageId })
        assertTrue(responses.all { it.messageId.isNotBlank() })
        assertNotEquals(responses[0].messageId, responses[1].messageId)
        assertEquals(listOf(toolCall), responses[0].toolCalls)
        val replayed = requests[1].filterIsInstance<AgentMessage.AssistantMessage>().single()
        assertEquals(responses[0].messageId, replayed.id)
        assertEquals("thinking", replayed.reasoning)
        assertTrue(events.last() is AgentEvent.Completed)
    }

    @Test
    fun turnPersistenceReceivesReasoningTtfbCacheWriteAndRetryStats() = runTest {
        var now = 1_000L
        every { SystemClock.elapsedRealtime() } answers { now }
        val recorded = mutableListOf<LlmCallStats>()
        val persistence = object : TurnPersistence by TurnPersistence.Noop {
            override suspend fun recordLlmCall(stats: LlmCallStats) {
                recorded += stats
            }
        }
        val turn = WorkflowTurnContext(
            runId = "run",
            sessionRef = SessionRef.Room("session"),
            providerId = "provider",
            model = "model",
            workflowState = null,
            permissionMode = com.aicode.feature.agent.domain.model.AgentMode.BUILD,
            persistence = persistence
        )
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            emit(AIStreamChunk.Retrying(1, 3, RetryErrorInfo(RetryErrorKind.UNKNOWN)))
            now = 1_042L
            emit(AIStreamChunk.Final(AIResponse(
                content = "done",
                inputTokens = 10,
                outputTokens = 5,
                cachedInputTokens = 2,
                cacheCreationTokens = 4
            )))
        }

        collectEvents(context.copy(sessionId = "session", reasoningEffort = "high", turn = turn))

        val stats = recorded.single()
        assertEquals("high", stats.reasoningEffort)
        assertEquals("effort=high", stats.reasoningWire)
        assertEquals(42, stats.ttfbMillis)
        assertEquals(4, stats.cacheCreationTokens)
        assertEquals(1, stats.retryCount)
        assertFalse(stats.tokensEstimated)
    }

    @Test
    fun successWithoutReportedUsageFallsBackToLocalEstimate() = runTest {
        val recorded = mutableListOf<LlmCallStats>()
        val persistence = object : TurnPersistence by TurnPersistence.Noop {
            override suspend fun recordLlmCall(stats: LlmCallStats) {
                recorded += stats
            }
        }
        val turn = WorkflowTurnContext(
            runId = "run",
            sessionRef = SessionRef.Room("session"),
            providerId = "provider",
            model = "model",
            workflowState = null,
            permissionMode = com.aicode.feature.agent.domain.model.AgentMode.BUILD,
            persistence = persistence
        )
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flowOf(
            AIStreamChunk.Final(AIResponse("hello"))
        )

        val events = collectEvents(context.copy(sessionId = "session", turn = turn))

        val stats = recorded.single()
        assertTrue(stats.inputTokens > 0)
        assertTrue(stats.outputTokens > 0)
        assertTrue(stats.tokensEstimated)
        val message = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertTrue(message.inputTokens > 0)
        assertTrue(message.outputTokens > 0)
        assertTrue(events.filterIsInstance<AgentEvent.ContextUsage>().last().inputTokens > 0)
    }

    @Test
    fun failureWithoutOutputKeepsZeroTokensAndNoEstimate() = runTest {
        val recorded = mutableListOf<LlmCallStats>()
        val persistence = object : TurnPersistence by TurnPersistence.Noop {
            override suspend fun recordLlmCall(stats: LlmCallStats) {
                recorded += stats
            }
        }
        val turn = WorkflowTurnContext(
            runId = "run",
            sessionRef = SessionRef.Room("session"),
            providerId = "provider",
            model = "model",
            workflowState = null,
            permissionMode = com.aicode.feature.agent.domain.model.AgentMode.BUILD,
            persistence = persistence
        )
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow<AIStreamChunk> {
            throw java.io.IOException("boom")
        }

        collectEvents(context.copy(sessionId = "session", turn = turn))

        val stats = recorded.single()
        assertEquals(0, stats.inputTokens)
        assertEquals(0, stats.outputTokens)
        assertFalse(stats.tokensEstimated)
    }

    @Test
    fun partialOutputOnFailureFallsBackToLocalEstimate() = runTest {
        val recorded = mutableListOf<LlmCallStats>()
        val persistence = object : TurnPersistence by TurnPersistence.Noop {
            override suspend fun recordLlmCall(stats: LlmCallStats) {
                recorded += stats
            }
        }
        val turn = WorkflowTurnContext(
            runId = "run",
            sessionRef = SessionRef.Room("session"),
            providerId = "provider",
            model = "model",
            workflowState = null,
            permissionMode = com.aicode.feature.agent.domain.model.AgentMode.BUILD,
            persistence = persistence
        )
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow<AIStreamChunk> {
            emit(AIStreamChunk.TextDelta("partial"))
            throw java.io.IOException("boom")
        }

        val events = collectEvents(context.copy(sessionId = "session", turn = turn))

        val stats = recorded.single()
        assertTrue(stats.inputTokens > 0)
        assertTrue(stats.outputTokens > 0)
        assertTrue(stats.tokensEstimated)
        val message = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertTrue(message.inputTokens > 0)
        assertTrue(message.outputTokens > 0)
    }

    @Test
    fun roomTurnPassesRoomIdToAutomaticCompactionBeforeSending() = runTest {
        val sink = mockk<TurnPersistence>(relaxed = true)
        val turn = compactionContext(SessionRef.Room("room-session"), sink, "汉".repeat(13_200))
        coEvery { metadata.resolve(any(), any(), any()) } returns ModelMetadata(id = "model", contextTokens = 16_000)
        coEvery {
            compactor.compactIfNeeded(any(), any(), any(), false, any(), any(), any(), any(), any(), any())
        } answers { compactedHistory(firstArg()) }
        val requests = mutableListOf<List<AgentMessage>>()
        every { provider.completeStream(any(), capture(requests), any(), any(), any(), any()) } returns
            flowOf(AIStreamChunk.Final(AIResponse("done")))

        val events = collectEvents(turn)

        coVerify(exactly = 1) {
            compactor.compactIfNeeded(
                match { it.map { message -> message.id } == listOf("old", "request") },
                provider, "room-session", false, provider, "system", emptyList(),
                match { it in 12_960 until 14_400 }, any(), sink
            )
        }
        assertEquals(listOf("marker", "summary", "request"), requests.single().map { it.id })
        assertEquals("done", events.filterIsInstance<AgentEvent.AssistantText>().single().content)
    }

    @Test
    fun roomTurnPassesRoomIdToStopReasonOverflowRecovery() = runTest {
        assertOverflowCompaction(
            flowOf(AIStreamChunk.Final(AIResponse("", stopReason = "model_context_window_exceeded"))),
            SessionRef.Room("room-session"), "room-session"
        )
    }

    @Test
    fun roomTurnPassesRoomIdToExceptionOverflowRecovery() = runTest {
        assertOverflowCompaction(
            flow { throw StreamApiException("context_window_exceeded", "Input too large") },
            SessionRef.Room("room-session"), "room-session"
        )
    }

    @Test
    fun externalTurnPassesNullToAutomaticAndOverflowCompaction() = runTest {
        assertOverflowCompaction(
            flowOf(AIStreamChunk.Final(AIResponse("", stopReason = "model_context_window_exceeded"))),
            SessionRef.External(owner = "plugin", opaqueId = "external-session"), null
        )
    }

    private suspend fun assertOverflowCompaction(
        firstReply: Flow<AIStreamChunk>,
        sessionRef: SessionRef,
        expectedRoomId: String?
    ) {
        val sink = mockk<TurnPersistence>(relaxed = true)
        val runContext = compactionContext(sessionRef, sink, "earlier request")
        coEvery {
            compactor.compactIfNeeded(any(), any(), any(), true, any(), any(), any(), any(), any(), any())
        } answers { compactedHistory(firstArg()) }
        val requests = mutableListOf<List<AgentMessage>>()
        every { provider.completeStream(any(), capture(requests), any(), any(), any(), any()) } returnsMany listOf(
            firstReply,
            flowOf(AIStreamChunk.Final(AIResponse("done")))
        )

        val events = collectEvents(runContext)

        coVerify(exactly = 2) {
            compactor.compactIfNeeded(any(), provider, expectedRoomId, false, provider, "system", emptyList(), any(), any(), sink)
        }
        coVerify(exactly = 1) {
            compactor.compactIfNeeded(
                match { it.map { message -> message.id } == listOf("old", "request") },
                provider, expectedRoomId, true, provider, "system", emptyList(), any(), any(), sink
            )
        }
        assertEquals(
            listOf(listOf("old", "request"), listOf("marker", "summary", "request")),
            requests.map { request -> request.map { it.id } }
        )
        assertEquals("done", events.filterIsInstance<AgentEvent.AssistantText>().single().content)
        assertTrue(events.none { it is AgentEvent.Failed })
    }

    private fun compactionContext(sessionRef: SessionRef, sink: TurnPersistence, oldContent: String) = context.copy(
        sessionId = "request-scope",
        history = listOf(AgentMessage.UserMessage(id = "old", content = oldContent)),
        inputMessageId = "request",
        turn = WorkflowTurnContext(
            runId = "run", sessionRef = sessionRef, providerId = "provider", model = "model",
            workflowState = null, permissionMode = context.mode, persistence = sink
        )
    )

    private fun compactedHistory(messages: List<AgentMessage>) = CompactionResult(
        listOf(
            AgentMessage.UserMessage(id = "marker", content = CONTEXT_COMPACTION_MARKER),
            AgentMessage.AssistantMessage(id = "summary", content = "Concise handoff"),
            messages.last()
        ),
        compacted = true
    )

    @Test
    fun retryAndKeySwitchKeepResponseIdWhileResettingAccumulatedContent() = runTest {
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flowOf(
            AIStreamChunk.ReasoningDelta("old thinking"),
            AIStreamChunk.TextDelta("old text"),
            AIStreamChunk.Retrying(1, 3, RetryErrorInfo(RetryErrorKind.UNKNOWN)),
            AIStreamChunk.ReasoningDelta("retry thinking"),
            AIStreamChunk.TextDelta("retry text"),
            AIStreamChunk.KeySwitched(2, 2),
            AIStreamChunk.ReasoningDelta("final thinking"),
            AIStreamChunk.TextDelta("final text"),
            AIStreamChunk.Final(AIResponse("final text"))
        )

        val events = collectEvents()
        val response = events.filterIsInstance<AgentEvent.AssistantText>().single()
        val textDeltas = events.filterIsInstance<AgentEvent.AssistantDelta>()
        val reasoningDeltas = events.filterIsInstance<AgentEvent.ReasoningDelta>()

        assertEquals(listOf("old text", "retry text", "final text"), textDeltas.map { it.accumulated })
        assertEquals(listOf("old thinking", "retry thinking", "final thinking"), reasoningDeltas.map { it.accumulated })
        assertTrue(textDeltas.all { it.messageId == response.messageId })
        assertTrue(reasoningDeltas.all { it.messageId == response.messageId })
        assertEquals("final text", response.content)
        assertEquals("final thinking", response.reasoning)
        assertEquals(1, events.filterIsInstance<AgentEvent.Retrying>().size)
        assertEquals(1, events.filterIsInstance<AgentEvent.KeySwitched>().size)
    }

    @Test
    fun cancellationDuringModelStreamPropagatesWithoutWorkflowFailureEvents() = runTest {
        val streamStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            streamStarted.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }

        val events = mutableListOf<AgentEvent>()
        val job = launch {
            workflow.executeEvents("request", context, emptyList()).collect { events.add(it) }
        }
        streamStarted.await()
        job.cancel()
        job.join()

        assertTrue(events.none { it is AgentEvent.Failed || it is AgentEvent.Completed })
    }

    @Test
    fun interruptedResponsePersistsPartialTextAndReasoningWithStreamId() = runTest {
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            emit(AIStreamChunk.ReasoningDelta("partial thinking"))
            emit(AIStreamChunk.TextDelta("partial text"))
            throw IllegalStateException("connection lost")
        }

        val events = collectEvents()
        val response = events.filterIsInstance<AgentEvent.AssistantText>().single()

        assertEquals("partial text", response.content)
        assertEquals("partial thinking", response.reasoning)
        assertEquals(response.messageId, events.filterIsInstance<AgentEvent.AssistantDelta>().single().messageId)
        assertEquals(response.messageId, events.filterIsInstance<AgentEvent.ReasoningDelta>().single().messageId)
        assertEquals(1, events.filterIsInstance<AgentEvent.Failed>().size)
    }

    @Test
    fun accumulatorDoesNotMaterializeTextOrReasoningWithinTheThrottleWindow() = runTest {
        var now = 1_000L
        every { SystemClock.elapsedRealtime() } answers { now }
        var materializations = 0
        val events = mutableListOf<AgentEvent>()
        val stream = StreamAccumulator(
            callStartElapsed = now,
            responseMessageId = "response",
            materialize = { materializations++; it.toString() }
        ) { events.add(it) }

        stream.onChunk(AIStreamChunk.TextDelta("a"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("r"))
        assertEquals(2, materializations)
        repeat(59) {
            now++
            stream.onChunk(AIStreamChunk.TextDelta("b"))
            stream.onChunk(AIStreamChunk.ReasoningDelta("s"))
        }
        assertEquals(2, materializations)
        assertEquals(2, events.size)

        now = 1_060
        stream.onChunk(AIStreamChunk.TextDelta("c"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("t"))
        assertEquals(4, materializations)
        assertEquals("a" + "b".repeat(59) + "c", events.filterIsInstance<AgentEvent.AssistantDelta>().last().accumulated)
        assertEquals("r" + "s".repeat(59) + "t", events.filterIsInstance<AgentEvent.ReasoningDelta>().last().accumulated)
        stream.flush()
        assertEquals(4, materializations)
    }

    @Test
    fun finalFlushMaterializesOnlyDirtyBuffersInTextThenReasoningOrder() = runTest {
        var now = 1_000L
        every { SystemClock.elapsedRealtime() } answers { now }
        var materializations = 0
        val events = mutableListOf<AgentEvent>()
        val stream = StreamAccumulator(
            now, "response", materialize = { materializations++; it.toString() }
        ) { events.add(it) }
        stream.onChunk(AIStreamChunk.TextDelta("a"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("r"))
        now++
        stream.onChunk(AIStreamChunk.ReasoningDelta("s"))
        stream.onChunk(AIStreamChunk.TextDelta("b"))
        stream.onChunk(AIStreamChunk.Final(AIResponse("ab")))
        assertEquals(2, materializations)
        stream.flush()
        assertEquals(4, materializations)
        assertEquals(AgentEvent.AssistantDelta("ab", "response"), events[2])
        assertEquals(AgentEvent.ReasoningDelta("rs", "response"), events[3])
        stream.flush()
        assertEquals(4, materializations)
        assertEquals("ab", stream.finalResponse?.content)
    }

    @Test
    fun retryAndKeySwitchDiscardDirtyBuffersWithoutMaterializingThem() = runTest {
        var now = 1_000L
        every { SystemClock.elapsedRealtime() } answers { now }
        var materializations = 0
        val events = mutableListOf<AgentEvent>()
        val stream = StreamAccumulator(
            now, "response", materialize = { materializations++; it.toString() }
        ) { events.add(it) }
        stream.onChunk(AIStreamChunk.TextDelta("old"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("old reasoning"))
        now++
        stream.onChunk(AIStreamChunk.TextDelta(" discarded"))
        stream.onChunk(AIStreamChunk.ReasoningDelta(" discarded"))
        stream.onChunk(AIStreamChunk.Retrying(1, 3, RetryErrorInfo(RetryErrorKind.UNKNOWN)))
        stream.flush()
        assertEquals(2, materializations)
        assertTrue(stream.text.isEmpty())
        assertTrue(stream.reasoning.isEmpty())
        stream.onChunk(AIStreamChunk.TextDelta("retry"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("retry reasoning"))
        now++
        stream.onChunk(AIStreamChunk.TextDelta(" discarded"))
        stream.onChunk(AIStreamChunk.ReasoningDelta(" discarded"))
        stream.onChunk(AIStreamChunk.KeySwitched(2, 2))
        stream.flush()
        assertEquals(4, materializations)
        stream.onChunk(AIStreamChunk.TextDelta("final"))
        stream.onChunk(AIStreamChunk.ReasoningDelta("final reasoning"))
        stream.flush()
        assertEquals(6, materializations)
        assertEquals(listOf("old", "retry", "final"), events.filterIsInstance<AgentEvent.AssistantDelta>().map { it.accumulated })
        assertEquals(listOf("old reasoning", "retry reasoning", "final reasoning"), events.filterIsInstance<AgentEvent.ReasoningDelta>().map { it.accumulated })
        assertEquals(1, stream.retryAttempts)
    }

    @Test
    fun interruptedResponseUsesDirtyWindowTextAndReasoningForPartialPersistence() = runTest {
        var now = 1_000L
        every { SystemClock.elapsedRealtime() } answers { now }
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            emit(AIStreamChunk.ReasoningDelta("partial thinking"))
            emit(AIStreamChunk.TextDelta("partial text"))
            now++
            emit(AIStreamChunk.ReasoningDelta(" tail"))
            emit(AIStreamChunk.TextDelta(" tail"))
            throw IllegalStateException("connection lost")
        }
        val events = collectEvents()
        val partial = events.filterIsInstance<AgentEvent.AssistantText>().single()
        assertEquals("partial text tail", partial.content)
        assertEquals("partial thinking tail", partial.reasoning)
        assertEquals("partial text", events.filterIsInstance<AgentEvent.AssistantDelta>().single().accumulated)
        assertEquals("partial thinking", events.filterIsInstance<AgentEvent.ReasoningDelta>().single().accumulated)
    }

    @Test
    fun interruptedReasoningOnlyResponsePersistsWithStreamId() = runTest {
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returns flow {
            emit(AIStreamChunk.ReasoningDelta("partial thinking"))
            throw IllegalStateException("connection lost")
        }

        val events = collectEvents()
        val response = events.filterIsInstance<AgentEvent.AssistantText>().single()

        assertEquals("", response.content)
        assertEquals("partial thinking", response.reasoning)
        assertEquals(response.messageId, events.filterIsInstance<AgentEvent.ReasoningDelta>().single().messageId)
        assertTrue(events.none { it is AgentEvent.AssistantDelta })
        assertEquals(1, events.filterIsInstance<AgentEvent.Failed>().size)
    }

    @Test
    fun exitingPlanWithTurnContextSyncsPermissionModeToAutoForSubsequentBash() = runTest {
        every { prompts.resolvePrompt(any()) } returns ""
        every { outputStore.process(any(), any(), any()) } answers { thirdArg() }
        coEvery { hooks.beforeToolCall(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            com.aicode.feature.agent.domain.hook.ToolBeforeHookResult()

        val planTool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { planTool.name } returns "planMode"
        coEvery { planTool.executeWithContext(any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Success(kotlinx.serialization.json.JsonPrimitive("exited"))

        val bashTool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { bashTool.name } returns "Bash"
        coEvery { bashTool.executeWithContext(any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Success(kotlinx.serialization.json.JsonPrimitive("ok"))

        every { tools.getTool("planMode") } returns planTool
        every { tools.getTool("Bash") } returns bashTool
        coEvery {
            planApprovalManager.awaitApproval(any(), any())
        } returns com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice.APPROVE

        val evaluatedModes = mutableListOf<com.aicode.feature.agent.domain.model.AgentMode>()
        coEvery { policy.evaluate(bashTool, "Bash", any(), capture(evaluatedModes)) } answers {
            val mode = arg<com.aicode.feature.agent.domain.model.AgentMode>(3)
            if (mode == com.aicode.feature.agent.domain.model.AgentMode.PLAN) {
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                    com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.DENY,
                    emptyList(),
                    denyReason = "denied in plan"
                )
            } else {
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                    com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.ALLOW,
                    emptyList()
                )
            }
        }

        val exitArgs = mapOf(
            "action" to kotlinx.serialization.json.JsonPrimitive("exit"),
            "reason" to kotlinx.serialization.json.JsonPrimitive("ready")
        )
        val bashArgs = mapOf("command" to kotlinx.serialization.json.JsonPrimitive("ls"))
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c1", "planMode", exitArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c2", "Bash", bashArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("done")))
        )

        val runContext = context.copy(
            sessionId = "sess-1",
            mode = com.aicode.feature.agent.domain.model.AgentMode.PLAN,
            modeBeforePlan = com.aicode.feature.agent.domain.model.AgentMode.AUTO,
            turn = WorkflowTurnContext(
                runId = "run-1",
                sessionRef = SessionRef.Room("sess-1"),
                providerId = null,
                model = null,
                workflowState = null,
                permissionMode = com.aicode.feature.agent.domain.model.AgentMode.PLAN,
                persistence = TurnPersistence.Noop
            )
        )

        val events = collectEvents(runContext, listOf(planTool, bashTool))
        val finished = events.filterIsInstance<AgentEvent.ToolCallFinished>()
        assertEquals(listOf(com.aicode.feature.agent.domain.model.AgentMode.AUTO), evaluatedModes)
        assertTrue(finished.none { it.isError })
    }

    @Test
    fun pendingManualModeChangeToAutoSyncsTurnPermissionBeforeRequestPermission() = runTest {
        every { prompts.resolvePrompt(any()) } returns ""
        every { outputStore.process(any(), any(), any()) } answers { thirdArg() }
        every { eventInjector.inject(any(), any()) } answers { firstArg() }
        coEvery { hooks.beforeToolCall(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            com.aicode.feature.agent.domain.hook.ToolBeforeHookResult()

        val bashTool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { bashTool.name } returns "Bash"
        coEvery { bashTool.executeWithContext(any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Success(kotlinx.serialization.json.JsonPrimitive("ok"))
        every { tools.getTool("Bash") } returns bashTool

        val pendingModeChange = com.aicode.feature.agent.domain.notification.PendingNotification(
            kind = com.aicode.feature.agent.domain.notification.AgentNotificationKind.MODE_CHANGE,
            sourceId = "user",
            title = "AUTO",
            outcome = com.aicode.feature.agent.domain.notification.NotificationOutcome.COMPLETED,
            newMode = com.aicode.feature.agent.domain.model.AgentMode.AUTO,
            seq = 1L
        )
        every { notificationCenter.peek("sess-1") } returns listOf(pendingModeChange)

        val evaluatedModes = mutableListOf<com.aicode.feature.agent.domain.model.AgentMode>()
        coEvery { policy.evaluate(bashTool, "Bash", any(), capture(evaluatedModes)) } returns
            com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.ALLOW,
                emptyList()
            )

        val bashArgs = mapOf("command" to kotlinx.serialization.json.JsonPrimitive("ls"))
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c1", "Bash", bashArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("done")))
        )

        val runContext = context.copy(
            sessionId = "sess-1",
            mode = com.aicode.feature.agent.domain.model.AgentMode.PLAN,
            turn = WorkflowTurnContext(
                runId = "run-1",
                sessionRef = SessionRef.Room("sess-1"),
                providerId = null,
                model = null,
                workflowState = null,
                permissionMode = com.aicode.feature.agent.domain.model.AgentMode.PLAN,
                persistence = TurnPersistence.Noop
            )
        )

        val events = collectEvents(runContext, listOf(bashTool))
        val finished = events.filterIsInstance<AgentEvent.ToolCallFinished>().single()
        assertEquals(listOf(com.aicode.feature.agent.domain.model.AgentMode.AUTO), evaluatedModes)
        assertTrue(!finished.isError)
        io.mockk.verify(exactly = 1) { notificationCenter.ack("sess-1", listOf(1L)) }
    }

    @Test
    fun rejectedPlanExitRollsBackPermissionModeToPlanAndPreservesModeBeforePlan() = runTest {
        every { prompts.resolvePrompt(any()) } returns ""
        every { outputStore.process(any(), any(), any()) } answers { thirdArg() }
        coEvery { hooks.beforeToolCall(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            com.aicode.feature.agent.domain.hook.ToolBeforeHookResult()

        val planTool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { planTool.name } returns "planMode"
        coEvery { planTool.executeWithContext(any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Success(kotlinx.serialization.json.JsonPrimitive("ok"))

        val bashTool = mockk<com.aicode.feature.agent.domain.tool.AgentTool>(relaxed = true)
        every { bashTool.name } returns "Bash"
        coEvery { bashTool.executeWithContext(any(), any()) } returns
            com.aicode.feature.agent.domain.tool.ToolResult.Success(kotlinx.serialization.json.JsonPrimitive("ok"))

        every { tools.getTool("planMode") } returns planTool
        every { tools.getTool("Bash") } returns bashTool
        coEvery {
            planApprovalManager.awaitApproval(any(), any())
        } returnsMany listOf(
            com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice.REFINE,
            com.aicode.feature.agent.domain.tool.mode.PlanApprovalChoice.APPROVE
        )

        val evaluatedModes = mutableListOf<com.aicode.feature.agent.domain.model.AgentMode>()
        coEvery { policy.evaluate(bashTool, "Bash", any(), capture(evaluatedModes)) } answers {
            val mode = arg<com.aicode.feature.agent.domain.model.AgentMode>(3)
            if (mode == com.aicode.feature.agent.domain.model.AgentMode.PLAN) {
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                    com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.DENY,
                    emptyList(),
                    denyReason = "denied in plan"
                )
            } else {
                com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.EvalResult(
                    com.aicode.feature.agent.domain.permission.ToolPermissionPolicyEngine.Verdict.ALLOW,
                    emptyList()
                )
            }
        }

        val enterArgs = mapOf(
            "action" to kotlinx.serialization.json.JsonPrimitive("enter"),
            "reason" to kotlinx.serialization.json.JsonPrimitive("plan")
        )
        val exitArgs = mapOf(
            "action" to kotlinx.serialization.json.JsonPrimitive("exit"),
            "reason" to kotlinx.serialization.json.JsonPrimitive("ready")
        )
        val bashArgs = mapOf("command" to kotlinx.serialization.json.JsonPrimitive("ls"))
        every { provider.completeStream(any(), any(), any(), any(), any(), any()) } returnsMany listOf(
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c1", "planMode", enterArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c2", "planMode", exitArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c3", "Bash", bashArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c4", "planMode", exitArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("", toolCalls = listOf(ToolCall("c5", "Bash", bashArgs))))),
            flowOf(AIStreamChunk.Final(AIResponse("done")))
        )

        val runContext = context.copy(
            sessionId = "sess-1",
            mode = com.aicode.feature.agent.domain.model.AgentMode.AUTO,
            turn = WorkflowTurnContext(
                runId = "run-1",
                sessionRef = SessionRef.Room("sess-1"),
                providerId = null,
                model = null,
                workflowState = null,
                permissionMode = com.aicode.feature.agent.domain.model.AgentMode.AUTO,
                persistence = TurnPersistence.Noop
            )
        )

        val events = collectEvents(runContext, listOf(planTool, bashTool))
        val finished = events.filterIsInstance<AgentEvent.ToolCallFinished>()
        assertEquals(
            listOf(
                com.aicode.feature.agent.domain.model.AgentMode.PLAN,
                com.aicode.feature.agent.domain.model.AgentMode.AUTO
            ),
            evaluatedModes
        )
        assertTrue(finished.first { it.id == "c3" }.isError)
        assertTrue(!finished.first { it.id == "c5" }.isError)
        io.mockk.verifyOrder {
            observations.modeChanged("sess-1", "AUTO", "PLAN", "agent", any())
            observations.modeChanged("sess-1", "PLAN", "AUTO", "agent", any())
        }
        io.mockk.verify(exactly = 1) { observations.modeChanged("sess-1", "PLAN", "AUTO", "agent", any()) }
    }
}
