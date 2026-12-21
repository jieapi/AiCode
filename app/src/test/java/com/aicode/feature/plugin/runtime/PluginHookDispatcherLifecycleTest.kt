package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.session.ExternalSessionObservation
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import com.aicode.feature.plugin.domain.PluginHook
import com.aicode.feature.plugin.domain.HookEventSpec
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.model.Workspace
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginHookDispatcherLifecycleTest : PluginHookDispatcherTestBase() {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hostObservationsOnlyPublishRealTransitionsAndMatchWorkspaceIdentity() = runTest {
        stubPlugin(emptyList(), emptyList())
        val appState = MutableStateFlow(false)
        every { foreground.isForeground } returns appState
        val a = Workspace(name = "a", path = "/same/path", id = "same-id", instanceId = "backend-a")
        val b = a.copy(instanceId = "backend-b")
        val current = MutableStateFlow<Workspace?>(a)
        val committed = MutableStateFlow<Workspace?>(a)
        val workspaces = mockk<WorkspaceRepository>()
        every { workspaces.committedSelection } returns committed
        every { workspaces.activeWorkspace() } answers { current.value }
        val sessions = mockk<SessionUseCase>()
        val session = ChatSession("s1", "Test", 0, 0, a.path, workspaceRef = a.ref)
        coEvery { sessions.getSessionById(session.id) } returns session
        coEvery { sessions.getSessionById("legacy") } returns session.copy(id = "legacy", workspaceRef = null)
        val observations = PluginObservationEvents { current.value?.ref }
        val events = mutableListOf<PluginObservationEvents.PageEvent>()
        backgroundScope.launch { observations.pageChanges.collect { events.add(it) } }
        dispatcher.startObserving(backgroundScope, observations, workspaces, sessions)
        runCurrent()
        assertTrue(events.isEmpty())

        current.value = null
        runCurrent()
        current.value = a.copy(name = "refreshed")
        committed.value = current.value
        runCurrent()
        assertTrue(events.isEmpty())

        observations.sessionSelected(null, "s1")
        runCurrent()
        assertEquals(a.ref, events.single().workspaceRef)
        observations.sessionSelected(null, "legacy")
        current.value = b
        committed.value = b
        runCurrent()
        observations.sessionSelected(null, "s1")
        appState.value = true
        runCurrent()

        assertEquals(listOf("chat.session.selected", "workspace.changed", "app.foreground.changed"), events.map { it.spec.event })
        assertEquals(setOf("event", "previousWorkspaceKey", "workspaceKey", "backendId"), events[1].payload.keys)
        assertEquals(JsonPrimitive("workspace.changed"), events[1].payload["event"])
        assertTrue(!events[1].payload.toString().contains(a.path))
        assertEquals(JsonPrimitive(true), events[2].payload["isForeground"])
    }

    @Test
    fun uninstallDispatchWaitsForTargetHook() = runBlocking {
        stubPlugin(listOf(plugin()), hooks)

        dispatcher.dispatchPluginUninstalled(PLUGIN_ID)

        coVerify {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = runtimeRef,
                handler = "hooks.on-uninstalled",
                args = match {
                    it["pluginId"]?.jsonPrimitive?.content == PLUGIN_ID &&
                        it["version"]?.jsonPrimitive?.content == "1.0.0"
                },
                method = "hook.invoke",
                timeoutMs = 10_000L
            )
        }
    }

    @Test
    fun disableDispatchWaitsForTargetHook() = runBlocking {
        stubPlugin(listOf(plugin()), hooks)

        dispatcher.dispatchPluginDisabled(PLUGIN_ID)

        coVerify {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = runtimeRef,
                handler = "hooks.on-disabled",
                args = any(),
                method = "hook.invoke",
                timeoutMs = 10_000L
            )
        }
    }

    @Test
    fun installDispatchIncludesPreviousVersion() = runBlocking {
        stubPlugin(listOf(plugin()), hooks)

        dispatcher.dispatchPluginInstalled(PLUGIN_ID, "0.9.0")

        coVerify(timeout = 2_000L) {
            runtime.invoke(
                pluginId = PLUGIN_ID,
                version = "1.0.0",
                runtime = runtimeRef,
                handler = "hooks.on-installed",
                args = match {
                    it["previousVersion"]?.jsonPrimitive?.content == "0.9.0" &&
                        it["installedAt"]?.jsonPrimitive?.content == "1000"
                },
                method = "hook.invoke",
                timeoutMs = 30_000L
            )
        }
    }

    @Test
    fun lifecycleDispatchSkipsOtherPlugins() = runBlocking {
        val otherHook = PluginHook(
            pluginId = "other.plugin",
            localId = "on-uninstalled",
            event = HookEventSpec.PLUGIN_UNINSTALLED.event,
            handler = "hooks.on-uninstalled",
            runtime = runtimeRef.copy(pluginId = "other.plugin")
        )
        stubPlugin(
            plugins = listOf(
                plugin(),
                plugin(record = record.copy(id = "other.plugin"), hooks = listOf(otherHook))
            ),
            activeHooks = hooks + otherHook
        )

        dispatcher.dispatchPluginUninstalled(PLUGIN_ID)

        coVerify(exactly = 0) {
            runtime.invoke(
                pluginId = "other.plugin",
                version = any(),
                runtime = any(),
                handler = any(),
                args = any(),
                method = any(),
                timeoutMs = any()
            )
        }
    }

    @Test
    fun uninstallDispatchIgnoresHandlerFailure() = runBlocking {
        stubPlugin(listOf(plugin()), hooks)
        coEvery { runtime.invoke(any(), any(), any(), any(), any(), any(), any()) } throws
            IllegalStateException("boom")

        dispatcher.dispatchPluginUninstalled(PLUGIN_ID)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deletedSessionEventIsDeliveredWithoutRoomLookup() = runTest {
        stubPlugin(emptyList(), emptyList())
        val ws = Workspace(name = "gone", path = "/gone", id = "gone", instanceId = "backend")
        val current = MutableStateFlow<Workspace?>(ws)
        val workspaces = mockk<WorkspaceRepository>()
        every { workspaces.committedSelection } returns MutableStateFlow(ws)
        every { workspaces.activeWorkspace() } answers { current.value }
        val sessions = mockk<SessionUseCase>()
        coEvery { sessions.getSessionById(any()) } returns null
        val observations = PluginObservationEvents { ws.ref }
        val events = mutableListOf<PluginObservationEvents.PageEvent>()
        backgroundScope.launch { observations.pageChanges.collect { events.add(it) } }
        dispatcher.startObserving(backgroundScope, observations, workspaces, sessions)
        runCurrent()

        observations.sessionDeleted("removed", ws.ref, null, null)
        runCurrent()

        val event = events.single()
        assertEquals("chat.session.deleted", event.spec.event)
        assertEquals(JsonPrimitive("removed"), event.payload["sessionId"])
        assertEquals(JsonPrimitive("local"), event.payload["sessionSource"])

        // 无 ref 的旧会话按路径校验：路径不属于当前工作区时不派发。
        observations.sessionDeleted("legacy-other", ws.ref, "/other", null)
        observations.sessionDeleted("legacy-same", ws.ref, "/gone/", null)
        runCurrent()
        assertEquals(listOf("removed", "legacy-same"), events.map { it.payload["sessionId"]?.jsonPrimitive?.content })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun externalMutationEventsCarrySourceAndEditContent() = runTest {
        stubPlugin(emptyList(), emptyList())
        val ws = Workspace(name = "w", path = "/w", id = "w", instanceId = "backend")
        val current = MutableStateFlow<Workspace?>(ws)
        val workspaces = mockk<WorkspaceRepository>()
        every { workspaces.committedSelection } returns MutableStateFlow(ws)
        every { workspaces.activeWorkspace() } answers { current.value }
        val sessions = mockk<SessionUseCase>()
        coEvery { sessions.getSessionById(any()) } returns null
        val observations = PluginObservationEvents { ws.ref }
        val events = mutableListOf<PluginObservationEvents.PageEvent>()
        backgroundScope.launch { observations.pageChanges.collect { events.add(it) } }
        dispatcher.startObserving(backgroundScope, observations, workspaces, sessions)
        runCurrent()

        val meta = ExternalSessionObservation("demo.source", "demo.source:codex")
        observations.messageEdited("demo.source:codex|s1", "m1", "新内容", ws.ref, meta)
        observations.sessionDeleted("demo.source:codex|s1", ws.ref, null, meta)
        runCurrent()

        assertEquals(listOf("chat.message.edited", "chat.session.deleted"), events.map { it.spec.event })
        val edit = events[0].payload
        assertEquals(JsonPrimitive("external"), edit["sessionSource"])
        assertEquals(JsonPrimitive("demo.source"), edit["pluginId"])
        assertEquals(JsonPrimitive("demo.source:codex"), edit["sourceKey"])
        assertEquals(JsonPrimitive("新内容"), edit["content"])
        assertEquals(JsonPrimitive("external"), events[1].payload["sessionSource"])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun externalSessionModelChangedIsPublishedForItsOwnWorkspaceOnly() = runTest {
        stubPlugin(emptyList(), emptyList())
        val backendId = "$PLUGIN_ID:codex"
        val codex = Workspace(name = "124376", path = "/aicodex/124376", id = "124376", instanceId = backendId)
        val current = MutableStateFlow<Workspace?>(codex)
        val workspaces = mockk<WorkspaceRepository>()
        every { workspaces.committedSelection } returns MutableStateFlow(codex)
        every { workspaces.activeWorkspace() } answers { current.value }
        val sessions = mockk<SessionUseCase>()
        coEvery { sessions.getSessionById(any()) } returns null
        externalSessionStore.upsert(
            PLUGIN_ID, "codex",
            listOf(
                ExternalSessionSummary(
                    id = "",
                    sessionId = "s1",
                    sourceKey = backendId,
                    sourceTitle = "Codex",
                    pluginId = PLUGIN_ID,
                    pluginName = "Demo",
                    pluginVersion = "1.0.0",
                    title = "s1",
                    backendId = backendId,
                    workspaceId = "124376"
                ),
                ExternalSessionSummary(
                    id = "",
                    sessionId = "elsewhere",
                    sourceKey = backendId,
                    sourceTitle = "Codex",
                    pluginId = PLUGIN_ID,
                    pluginName = "Demo",
                    pluginVersion = "1.0.0",
                    title = "elsewhere",
                    backendId = backendId,
                    workspaceId = "other-ws"
                )
            )
        )
        val observations = PluginObservationEvents { current.value?.ref }
        val events = mutableListOf<PluginObservationEvents.PageEvent>()
        backgroundScope.launch { observations.pageChanges.collect { events.add(it) } }
        dispatcher.startObserving(backgroundScope, observations, workspaces, sessions)
        runCurrent()
        assertTrue(events.isEmpty())

        observations.modelChanged("$backendId|s1", null, null, "plugin:$PLUGIN_ID:main", "gpt-5", codex.ref)
        runCurrent()
        val event = events.single()
        assertEquals("chat.model.changed", event.spec.event)
        assertEquals(JsonPrimitive("external"), event.payload["sessionSource"])
        assertEquals(JsonPrimitive(PLUGIN_ID), event.payload["pluginId"])
        assertEquals(JsonPrimitive(backendId), event.payload["sourceKey"])
        assertEquals(JsonPrimitive("gpt-5"), event.payload["model"])

        // 摘要声明的是别的工作区：即使事件带着当前工作区 ref 也不派发。
        observations.modelChanged("$backendId|elsewhere", null, null, "plugin:$PLUGIN_ID:main", "o3", codex.ref)
        runCurrent()
        assertEquals(1, events.size)
    }
}
