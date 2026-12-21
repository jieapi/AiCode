package com.aicode.feature.agent.domain.session

import android.content.Context
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SessionUseCaseDeleteEventsTest {

    @Test
    fun deleteSessionNotifiesRootAndCascadedChildren() = runTest {
        val ref = WorkspaceRef("backend", "ws")
        val root = ChatSession(
            id = "root", title = "t", createdAt = 0L, updatedAt = 0L,
            workspacePath = "/ws", workspaceRef = ref
        )
        val child = ChatSession(
            id = "child", title = "t", createdAt = 0L, updatedAt = 0L,
            workspacePath = "/ws", parentId = "root", workspaceRef = ref
        )
        val sessions = mockk<ChatSessionRepository>(relaxed = true)
        val messages = mockk<MessageRepository>(relaxed = true)
        val events = mockk<ChatObservationEvents>(relaxed = true)
        coEvery { sessions.getById("root") } returns root
        coEvery { sessions.getSubSessionsByParentOnce("root") } returns listOf(child)
        val useCase = SessionUseCase(sessions, messages, mockk<Context>(relaxed = true), events)

        val deleted = useCase.deleteSession("root")

        assertEquals(listOf("root", "child"), deleted)
        coVerify { messages.deleteBySession("root") }
        coVerify { messages.deleteBySession("child") }
        verify { events.sessionDeleted("root", ref, null, null) }
        verify { events.sessionDeleted("child", ref, null, null) }
    }
}
