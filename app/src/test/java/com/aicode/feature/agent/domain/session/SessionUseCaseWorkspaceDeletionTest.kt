package com.aicode.feature.agent.domain.session

import android.content.Context
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.repository.MessageRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** 删除工作区时按 workspacePath 级联清理会话与消息的行为。 */
class SessionUseCaseWorkspaceDeletionTest {

    private fun session(
        id: String,
        workspacePath: String,
        parentId: String? = null,
        workspaceRef: WorkspaceRef? = null
    ) = ChatSession(
        id = id,
        title = "t",
        createdAt = 0L,
        updatedAt = 0L,
        workspacePath = workspacePath,
        parentId = parentId,
        workspaceRef = workspaceRef
    )

    @Test
    fun deleteSessionsByWorkspace_deletesMessagesThenSessions() = runTest {
        val sessionRepository = mockk<ChatSessionRepository>(relaxed = true)
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        val events = mockk<ChatObservationEvents>(relaxed = true)
        val ref = WorkspaceRef("backend", "ws-a")
        coEvery { sessionRepository.getAllSessionsByWorkspaceOnce("/ws/a") } returns listOf(
            session("root", "/ws/a", workspaceRef = ref),
            session("sub", "/ws/a", parentId = "root", workspaceRef = ref)
        )

        val useCase = SessionUseCase(sessionRepository, messageRepository, mockk<Context>(relaxed = true), events)
        val deleted = useCase.deleteSessionsByWorkspace("/ws/a")

        assertEquals(2, deleted)
        coVerify(exactly = 1) { messageRepository.deleteBySession("root") }
        coVerify(exactly = 1) { messageRepository.deleteBySession("sub") }
        coVerify(exactly = 1) { sessionRepository.deleteByWorkspace("/ws/a") }
        coVerify(exactly = 1) { events.sessionDeleted("root", ref, null, null) }
        coVerify(exactly = 1) { events.sessionDeleted("sub", ref, null, null) }
    }

    @Test
    fun deleteSessionsByWorkspace_noSessions_skipsDeletion() = runTest {
        val sessionRepository = mockk<ChatSessionRepository>(relaxed = true)
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        coEvery { sessionRepository.getAllSessionsByWorkspaceOnce("/ws/empty") } returns emptyList()

        val useCase = SessionUseCase(
            sessionRepository,
            messageRepository,
            mockk<Context>(relaxed = true),
            mockk<ChatObservationEvents>(relaxed = true)
        )
        val deleted = useCase.deleteSessionsByWorkspace("/ws/empty")

        assertEquals(0, deleted)
        coVerify(exactly = 0) { messageRepository.deleteBySession(any()) }
        coVerify(exactly = 0) { sessionRepository.deleteByWorkspace(any()) }
    }
}
