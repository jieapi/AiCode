package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.permission.PermissionChoice
import com.aicode.feature.agent.domain.tool.PendingToolPermission
import com.aicode.feature.agent.domain.tool.ToolPermissionManager
import com.aicode.feature.agent.domain.tool.question.AskUserQuestionManager
import com.aicode.feature.agent.domain.tool.question.PendingUserQuestion
import com.aicode.feature.agent.domain.tool.question.UserQuestionAnswer
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginObservationEventsTest {
    private val workspace = WorkspaceRef("instance-a", "workspace-a")

    @Test
    fun selectionAndModelChangesDoNotRepeatWhenValuesMatch() = runBlocking {
        val observations = PluginObservationEvents { workspace }
        val received = async(start = CoroutineStart.UNDISPATCHED) { observations.changes.take(3).toList() }

        observations.sessionSelected("old", "current")
        observations.sessionSelected("current", "current")
        observations.modelChanged("current", "p1", "m1", "p1", "m1", workspace)
        observations.modelChanged("current", "p1", "m1", "p2", "m1", workspace)
        observations.modeChanged("current", "PLAN", "PLAN", "user", workspace)
        observations.modeChanged("current", "PLAN", "AUTO", "agent", workspace)

        val events = withTimeout(5_000L) { received.await() }
        assertEquals(listOf("chat.session.selected", "chat.model.changed", "chat.mode.changed"), events.map { it.name })
        assertEquals("p2", events[1].payload.getValue("providerId").jsonPrimitive.content)
        assertEquals("PLAN", events[2].payload.getValue("previousMode").jsonPrimitive.content)
        assertEquals("AUTO", events[2].payload.getValue("mode").jsonPrimitive.content)
    }

    @Test
    fun messageWritesAreBatchedBySessionAndContainNoContent() = runBlocking {
        val observations = PluginObservationEvents { workspace }
        val received = async(start = CoroutineStart.UNDISPATCHED) { observations.changes.take(2).toList() }

        observations.messagesChanged("s1", workspace)
        observations.messagesChanged("s1", workspace)
        observations.messagesChanged("s2", workspace)

        val events = withTimeout(5_000L) { received.await() }
        assertEquals(listOf("s1", "s2"), events.map { it.sessionId })
        events.forEach {
            assertEquals("chat.messages.changed", it.name)
            assertEquals(setOf("sessionId"), it.payload.keys)
        }
    }

    @Test
    fun approvalsReportPendingAndRemovalWithoutObservingPluginRequests() = runBlocking {
        val observations = PluginObservationEvents { workspace }
        val permissions = ToolPermissionManager(observations)
        val received = async(start = CoroutineStart.UNDISPATCHED) { observations.changes.take(4).toList() }
        val request = PendingToolPermission("first", "tool", "", "", "", "", sessionId = "s1")
        val plugin = async(start = CoroutineStart.UNDISPATCHED) {
            permissions.awaitApproval(request.copy(id = "private", origin = PendingToolPermission.ORIGIN_PLUGIN))
        }
        plugin.cancelAndJoin()
        val first = async(start = CoroutineStart.UNDISPATCHED) { permissions.awaitApproval(request) }
        permissions.resolve(request.id, PermissionChoice.ONCE)
        first.await()
        val second = async(start = CoroutineStart.UNDISPATCHED) { permissions.awaitApproval(request.copy(id = "second")) }
        second.cancelAndJoin()

        val events = withTimeout(5_000L) { received.await() }
        assertEquals(listOf("first", "first", "second", "second"), events.map { it.payload.getValue("requestId").jsonPrimitive.content })
        assertEquals(listOf("pending", "resolved", "pending", "cancelled"), events.map { it.payload.getValue("status").jsonPrimitive.content })
        events.forEach { assertEquals(setOf("sessionId", "requestId", "kind", "status"), it.payload.keys) }
    }

    @Test
    fun questionResolutionKeepsOriginalWorkspaceAndReportsOneTerminalState() = runBlocking {
        var current = workspace
        val observations = PluginObservationEvents { current }
        val questions = AskUserQuestionManager(observations)
        val received = async(start = CoroutineStart.UNDISPATCHED) { observations.changes.take(4).toList() }
        val question = PendingUserQuestion("first", emptyList(), "s1")
        val answer = UserQuestionAnswer(emptyList())
        val first = async(start = CoroutineStart.UNDISPATCHED) { questions.awaitAnswer(question) }

        current = WorkspaceRef("instance-b", "workspace-b")
        questions.resolve(question.id, answer)
        assertEquals(answer, first.await())
        val second = async(start = CoroutineStart.UNDISPATCHED) { questions.awaitAnswer(question.copy(id = "second")) }
        second.cancelAndJoin()
        questions.resolve("second", answer)

        val events = withTimeout(5_000L) { received.await() }
        assertEquals(listOf(workspace, workspace, current, current), events.map { it.workspaceRef })
        assertEquals(listOf("pending", "resolved", "pending", "cancelled"), events.map { it.payload.getValue("status").jsonPrimitive.content })
    }
}
