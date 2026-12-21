package com.aicode.feature.agent.domain.session

import com.aicode.core.workspace.model.WorkspaceRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunStateStoreTest {

    @Test
    fun startedAndFinishedUpdateSnapshot() {
        val store = AgentRunStateStore()

        store.started("session-1")
        val running = store.snapshot("session-1")
        assertNotNull(running)
        assertTrue(running!!.running)
        assertEquals("running", running.status)

        store.finished("session-1", "success", null)
        val idle = store.snapshot("session-1")
        assertFalse(idle!!.running)
        assertEquals("success", idle.status)
    }

    @Test
    fun awaitIdleReturnsFinishedSnapshot() = runTest {
        val store = AgentRunStateStore()
        store.started("session-1")
        store.finished("session-1", "error", "boom")

        val snapshot = store.awaitIdle("session-1", 1_000)

        assertEquals("error", snapshot?.status)
        assertEquals("boom", snapshot?.error)
    }

    @Test
    fun awaitIdleReturnsNullForUnknownSession() = runTest {
        assertNull(AgentRunStateStore().awaitIdle("missing", 1_000))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun eventsCarryWorkspaceRef() = runTest {
        val store = AgentRunStateStore()
        val ref = WorkspaceRef("backend", "ws")
        val events = mutableListOf<AgentRunEvent>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            store.events.collect { events += it }
        }

        store.started("session-1", ref)
        store.finished("session-1", "success", null, ref)
        store.started("session-2")
        store.finished("session-2", "cancelled", null)

        assertEquals(4, events.size)
        val started = events[0] as AgentRunEvent.Started
        assertEquals("session-1", started.sessionId)
        assertEquals(ref, started.workspaceRef)
        val finished = events[1] as AgentRunEvent.Finished
        assertEquals("session-1", finished.sessionId)
        assertEquals("success", finished.status)
        assertEquals(ref, finished.workspaceRef)
        assertNull((events[2] as AgentRunEvent.Started).workspaceRef)
        assertNull((events[3] as AgentRunEvent.Finished).workspaceRef)

        collector.cancel()
    }
}
