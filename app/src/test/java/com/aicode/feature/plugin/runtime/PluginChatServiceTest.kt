package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.R
import com.aicode.feature.agent.domain.model.AgentMessageRecord
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.session.AgentChatRequest
import com.aicode.feature.agent.domain.session.AgentChatRequestBus
import com.aicode.feature.agent.domain.session.AgentRunStateStore
import com.aicode.feature.agent.domain.session.ChatDraftPort
import com.aicode.feature.agent.domain.session.ChatQueuePort
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.domain.session.SessionSelectionStore
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.mode.PlanApprovalManager
import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.agent.data.repository.DefaultModelSettingsRepository
import com.aicode.feature.agent.data.repository.ModelReasoningEffortRepository
import com.aicode.feature.agent.domain.preferences.AgentRuntimeSettings
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginChatServiceTest {

    private val pluginId = "demo.chat"
    private val workspacePath = "/workspace/project"

    private fun activePlugin(): InstalledPlugin = mockk {
        every { id } returns pluginId
        every { isActive } returns true
    }

    private fun session(
        id: String = "session-1",
        workspace: String = workspacePath,
        mode: AgentMode = AgentMode.BUILD
    ) = ChatSession(
        id = id,
        title = "会话",
        createdAt = 1L,
        updatedAt = 2L,
        workspacePath = workspace,
        mode = mode
    )

    private fun message(id: String, timestamp: Long, content: String = id) = AgentMessageRecord(
        id = id,
        sessionId = "session-1",
        role = MessageRole.USER,
        content = content,
        timestamp = timestamp
    )

    private fun service(
        bus: AgentChatRequestBus = AgentChatRequestBus(),
        sessionRepository: ChatSessionRepository = mockk(relaxed = true),
        messageRepository: MessageRepository = mockk(relaxed = true),
        sessionUseCase: SessionUseCase = mockk(relaxed = true),
        runStateStore: AgentRunStateStore = AgentRunStateStore(),
        toolPermissionManager: ToolPermissionManager = mockk(relaxed = true),
        askUserQuestionManager: AskUserQuestionManager = mockk(relaxed = true),
        planApprovalManager: PlanApprovalManager = mockk(relaxed = true),
        pluginObservations: PluginObservationEvents = mockk(relaxed = true),
        chatDraftPort: ChatDraftPort = mockk(relaxed = true),
        sessionSelectionStore: SessionSelectionStore = mockk(relaxed = true),
        workspace: String? = workspacePath
    ): PluginChatService {
        val pluginManager = mockk<PluginManager>(relaxed = true)
        every { pluginManager.plugins } returns MutableStateFlow(listOf(activePlugin()))

        val workspaceRepository = mockk<WorkspaceRepository>(relaxed = true)
        val current = workspace?.let { Workspace(name = "project", path = it) }
        every { workspaceRepository.activeWorkspace() } returns current
        every { workspaceRepository.workspaces } returns MutableStateFlow(listOfNotNull(current))

        val defaultModel = mockk<DefaultModelSettingsRepository>(relaxed = true)
        coEvery { defaultModel.getDefaultProviderId() } returns "provider"
        coEvery { defaultModel.getDefaultModel() } returns "model"

        val reasoning = mockk<ModelReasoningEffortRepository>(relaxed = true)
        every { reasoning.get("provider", "model") } returns "high"
        val messagePersistence = mockk<MessagePersistenceUseCase>(relaxed = true)
        val queue = mockk<ChatQueuePort>(relaxed = true)
        val fileAccess = mockk<FileAccessProvider>(relaxed = true)
        val channelResolver = mockk<PluginExecutionChannelResolver>(relaxed = true)
        val homeResolver = mockk<PathHomeResolver>(relaxed = true)
        val runtimeSettings = mockk<AgentRuntimeSettings>(relaxed = true)

        val context = mockk<Context>(relaxed = true)
        every { context.getString(R.string.chat_default_session_title) } returns "New Chat"
        every { askUserQuestionManager.pendingQuestion } returns MutableStateFlow(null)

        return PluginChatService(
            context = context,
            pluginManager = pluginManager,
            workspaceRepository = workspaceRepository,
            sessionUseCase = sessionUseCase,
            chatSessionRepository = sessionRepository,
            messageRepository = messageRepository,
            messagePersistenceUseCase = messagePersistence,
            chatQueuePort = queue,
            chatDraftPort = chatDraftPort,
            sessionSelectionStore = sessionSelectionStore,
            fileAccess = fileAccess,
            executionChannelResolver = channelResolver,
            homeResolver = homeResolver,
            agentRuntimeSettings = runtimeSettings,
            defaultModelSettingsRepository = defaultModel,
            modelReasoningEffortRepository = reasoning,
            requestBus = bus,
            runStateStore = runStateStore,
            toolPermissionManager = toolPermissionManager,
            askUserQuestionManager = askUserQuestionManager,
            planApprovalManager = planApprovalManager,
            pluginObservations = pluginObservations
        )
    }

    @Test
    fun createSession_usesCurrentWorkspaceAndDefaultModel() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        val ref = Workspace("project", workspacePath).ref
        every {
            sessionUseCase.newSession(
                ref,
                workspacePath,
                "provider",
                "model",
                "high"
            )
        } returns session().copy(workspaceRef = ref)
        val observations = mockk<PluginObservationEvents>(relaxed = true)
        var committed = false
        coEvery { sessionUseCase.upsertSession(any()) } coAnswers { committed = true }
        every { observations.sessionCreated(any(), any(), any()) } answers { assertTrue(committed) }
        val service = service(sessionUseCase = sessionUseCase, pluginObservations = observations)

        val result = service.createSession(pluginId, buildJsonObject { put("mode", "plan") }) as JsonObject
        val created = result["session"]!!.jsonObject

        assertEquals("session-1", created["id"]!!.jsonPrimitive.content)
        assertEquals("New Chat", created["title"]!!.jsonPrimitive.content)
        assertEquals("plan", created["mode"]!!.jsonPrimitive.content)
        coVerify {
            sessionUseCase.upsertSession(match { it.workspaceRef == ref && it.workspacePath == workspacePath && it.mode == AgentMode.PLAN })
        }
        verify(exactly = 1) { observations.sessionCreated("session-1", "plugin", Workspace("project", workspacePath).ref) }
    }

    @Test
    fun getSession_rejectsAnotherBackendInstanceEvenWhenPathMatches() = runTest {
        val sessionUseCase = mockk<SessionUseCase>()
        val other = session().copy(workspaceRef = WorkspaceRef("other-backend", workspacePath))
        coEvery { sessionUseCase.getSessionById(other.id) } returns other
        val service = service(sessionUseCase = sessionUseCase)

        val error = runCatching {
            service.getSession(pluginId, buildJsonObject { put("sessionId", other.id) })
        }.exceptionOrNull()
        assertEquals("SESSION_FORBIDDEN", (error as PluginHostException).code)
    }

    @Test
    fun ambiguousLegacySessionIsNotExposedToPlugin() = runTest {
        val sessionRepository = mockk<ChatSessionRepository>(relaxed = true)
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        val ref = Workspace("project", workspacePath).ref
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        coEvery { sessionRepository.hasConflictingWorkspaceOnPath(workspacePath, ref.backendInstanceId, ref.workspaceId) } returns true
        val service = service(sessionRepository = sessionRepository, sessionUseCase = sessionUseCase)

        val error = runCatching {
            service.getSession(pluginId, buildJsonObject { put("sessionId", "session-1") })
        }.exceptionOrNull()
        assertEquals("SESSION_FORBIDDEN", (error as PluginHostException).code)
        service.listSessions(pluginId, buildJsonObject {})
        coVerify(exactly = 0) { sessionRepository.getRootSessionsByWorkspaceOnce(any()) }
    }

    @Test
    fun createSession_acceptsAutoMode() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        val ref = Workspace("project", workspacePath).ref
        every {
            sessionUseCase.newSession(ref, workspacePath, "provider", "model", "high")
        } returns session()
        val service = service(sessionUseCase = sessionUseCase)

        val result = service.createSession(pluginId, buildJsonObject { put("mode", "auto") })

        assertEquals("auto", result.jsonObject["session"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        coVerify(exactly = 1) { sessionUseCase.upsertSession(match { it.mode == AgentMode.AUTO }) }
    }

    @Test
    fun sendMessage_rejectsWhenChatUiIsUnavailable() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(sessionUseCase = sessionUseCase)

        val error = runCatching {
            service.sendMessage(pluginId, buildJsonObject {
                put("sessionId", "session-1")
                put("text", "hello")
            })
        }.exceptionOrNull()

        assertEquals("CHAT_UI_UNAVAILABLE", (error as PluginHostException).code)
    }

    @Test
    fun sendMessage_submitsSendRequest() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        service.sendMessage(pluginId, buildJsonObject {
            put("sessionId", "session-1")
            put("text", "hello")
        })

        val request = bus.receive() as AgentChatRequest.Send
        assertEquals("session-1", request.sessionId)
        assertEquals("hello", request.text)
        assertEquals(workspacePath, request.workspacePath)
        assertFalse(request.interject)
    }

    @Test
    fun sendMessage_forwardsInterjectFlag() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        service.sendMessage(pluginId, buildJsonObject {
            put("sessionId", "session-1")
            put("text", "hurry")
            put("interject", true)
        })

        val request = bus.receive() as AgentChatRequest.Send
        assertEquals("hurry", request.text)
        assertTrue(request.interject)
    }

    @Test
    fun sendMessage_rejectsSessionFromAnotherWorkspace() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session(workspace = "/other/project")
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        val error = runCatching {
            service.sendMessage(pluginId, buildJsonObject {
                put("sessionId", "session-1")
                put("text", "hello")
            })
        }.exceptionOrNull()

        assertEquals("SESSION_FORBIDDEN", (error as PluginHostException).code)
    }

    @Test
    fun getDraft_withExplicitSession_readsWithoutChatUi() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val chatDraftPort = mockk<ChatDraftPort>()
        every { chatDraftPort.getText("session-1") } returns "未发送的草稿"
        // bus 未 attach：若 getDraft 走聊天页请求总线会抛 CHAT_UI_UNAVAILABLE
        val service = service(sessionUseCase = sessionUseCase, chatDraftPort = chatDraftPort)

        val result = service.getDraft(pluginId, buildJsonObject {
            put("sessionId", "session-1")
        }) as JsonObject

        assertEquals("session-1", result["sessionId"]!!.jsonPrimitive.content)
        assertEquals("未发送的草稿", result["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun getDraft_withoutSessionId_resolvesSavedCurrentSession() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val sessionSelectionStore = mockk<SessionSelectionStore>()
        coEvery { sessionSelectionStore.load() } returns ("session-1" to workspacePath)
        val chatDraftPort = mockk<ChatDraftPort>()
        every { chatDraftPort.getText("session-1") } returns ""
        val service = service(
            sessionUseCase = sessionUseCase,
            chatDraftPort = chatDraftPort,
            sessionSelectionStore = sessionSelectionStore
        )

        val result = service.getDraft(pluginId, buildJsonObject {}) as JsonObject

        assertEquals("session-1", result["sessionId"]!!.jsonPrimitive.content)
        assertEquals("", result["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun getDraft_withoutSessionId_rejectsSavedSessionFromAnotherWorkspace() = runTest {
        val sessionSelectionStore = mockk<SessionSelectionStore>()
        coEvery { sessionSelectionStore.load() } returns ("session-1" to "/other/project")
        val chatDraftPort = mockk<ChatDraftPort>(relaxed = true)
        val service = service(
            chatDraftPort = chatDraftPort,
            sessionSelectionStore = sessionSelectionStore
        )

        val error = runCatching {
            service.getDraft(pluginId, buildJsonObject {})
        }.exceptionOrNull()

        assertEquals("SESSION_NOT_FOUND", (error as PluginHostException).code)
        verify(exactly = 0) { chatDraftPort.getText(any()) }
    }

    @Test
    fun getDraft_rejectsSessionFromAnotherWorkspace() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session(workspace = "/other/project")
        val chatDraftPort = mockk<ChatDraftPort>(relaxed = true)
        val service = service(sessionUseCase = sessionUseCase, chatDraftPort = chatDraftPort)

        val error = runCatching {
            service.getDraft(pluginId, buildJsonObject { put("sessionId", "session-1") })
        }.exceptionOrNull()

        assertEquals("SESSION_FORBIDDEN", (error as PluginHostException).code)
        verify(exactly = 0) { chatDraftPort.getText(any()) }
    }

    @Test
    fun listMessages_returnsChronologicalPage() = runTest {
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        coEvery { messageRepository.getMessagesPageDescending("session-1", null, null, 51) } returns
            listOf(message("m2", 2), message("m1", 1))
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(messageRepository = messageRepository, sessionUseCase = sessionUseCase)

        val result = service.listMessages(pluginId, buildJsonObject {
            put("sessionId", "session-1")
        }) as JsonObject

        val ids = result["messages"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertEquals(listOf("m1", "m2"), ids)
        assertFalse(result["hasMore"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun listSessions_excludesSubagentsByDefault() = runTest {
        val sessionRepository = mockk<ChatSessionRepository>(relaxed = true)
        coEvery { sessionRepository.getRootSessionsByWorkspaceOnce(workspacePath) } returns listOf(session())
        val service = service(sessionRepository = sessionRepository)

        service.listSessions(pluginId, buildJsonObject {})

        coVerify { sessionRepository.getRootSessionsByWorkspaceOnce(workspacePath) }
        coVerify(exactly = 0) { sessionRepository.getAllSessionsByWorkspaceOnce(any()) }
    }

    @Test
    fun stop_submitsStopRequest() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        service.stop(pluginId, buildJsonObject { put("sessionId", "session-1") })

        val request = bus.receive() as AgentChatRequest.Stop
        assertEquals("session-1", request.sessionId)
    }

    @Test
    fun openSession_submitsSelectRequest() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        service.openSession(pluginId, buildJsonObject { put("sessionId", "session-1") })

        val request = bus.receive() as AgentChatRequest.Select
        assertEquals("session-1", request.sessionId)
    }

    @Test
    fun listMessages_rejectsBeforeAndAfterTogether() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(sessionUseCase = sessionUseCase)

        val error = runCatching {
            service.listMessages(pluginId, buildJsonObject {
                put("sessionId", "session-1")
                put("before", 10)
                put("after", 5)
            })
        }.exceptionOrNull()

        assertEquals("PARAM_INVALID", (error as PluginHostException).code)
    }

    @Test
    fun renameSession_updatesTitle() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        coEvery { sessionUseCase.updateTitle(any(), any()) } just Runs
        val service = service(sessionUseCase = sessionUseCase)

        val result = service.renameSession(pluginId, buildJsonObject {
            put("sessionId", "session-1")
            put("title", "新标题")
        }) as JsonObject

        assertEquals("新标题", result["session"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        coVerify { sessionUseCase.updateTitle("session-1", "新标题") }
    }

    @Test
    fun deleteSession_submitsDeleteRequest() = runTest {
        val bus = AgentChatRequestBus().apply { attach("test") }
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(bus = bus, sessionUseCase = sessionUseCase)

        service.deleteSession(pluginId, buildJsonObject { put("sessionId", "session-1") })

        val request = bus.receive() as AgentChatRequest.Delete
        assertEquals("session-1", request.sessionId)
    }

    @Test
    fun getRunState_andWaitForRun_useRunStore() = runTest {
        val runStore = AgentRunStateStore()
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val service = service(sessionUseCase = sessionUseCase, runStateStore = runStore)

        val idle = service.getRunState(pluginId, buildJsonObject { put("sessionId", "session-1") }) as JsonObject
        assertEquals("idle", idle["run"]!!.jsonObject["status"]!!.jsonPrimitive.content)

        runStore.started("session-1")
        val running = service.getRunState(pluginId, buildJsonObject { put("sessionId", "session-1") }) as JsonObject
        assertEquals(true, running["run"]!!.jsonObject["running"]!!.jsonPrimitive.boolean)

        runStore.finished("session-1", "success", null)
        val waited = service.waitForRun(pluginId, buildJsonObject {
            put("sessionId", "session-1")
            put("timeoutMs", 1000)
        }) as JsonObject
        assertEquals(false, waited["timedOut"]!!.jsonPrimitive.boolean)
        assertEquals("success", waited["run"]!!.jsonObject["status"]!!.jsonPrimitive.content)
    }

    @Test
    fun listApprovals_mapsPendingToolPermission() = runTest {
        val sessionUseCase = mockk<SessionUseCase>(relaxed = true)
        coEvery { sessionUseCase.getSessionById("session-1") } returns session()
        val toolPermissionManager = mockk<ToolPermissionManager>(relaxed = true)
        every { toolPermissionManager.pendingForSession("session-1") } returns PendingToolPermission(
            id = "approval-1",
            toolName = "Bash",
            title = "执行命令",
            summary = "ls",
            details = "完整参数",
            argsPreview = "{\"command\":\"ls\"}",
            sessionId = "session-1"
        )
        val service = service(
            sessionUseCase = sessionUseCase,
            toolPermissionManager = toolPermissionManager
        )

        val result = service.listApprovals(pluginId, buildJsonObject {
            put("sessionId", "session-1")
        }) as JsonObject

        assertEquals("approval-1", result["tool"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("Bash", result["tool"]!!.jsonObject["toolName"]!!.jsonPrimitive.content)
    }
}
