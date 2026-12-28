package com.aicode.feature.agent.presentation.history

import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.feature.agent.domain.checkpoint.CheckpointManager
import com.aicode.feature.agent.domain.checkpoint.CheckpointRestoreResult
import com.aicode.feature.agent.domain.model.AgentMessageRecord
import com.aicode.feature.agent.domain.model.Checkpoint
import com.aicode.feature.agent.domain.model.MessageRole
import com.aicode.feature.agent.domain.repository.CheckpointRepository
import com.aicode.feature.agent.domain.repository.MessageRepository
import com.aicode.feature.agent.domain.session.ChatObservationEvents
import com.aicode.feature.agent.domain.session.MessagePersistenceUseCase
import com.aicode.feature.agent.presentation.component.RewindOption
import com.aicode.feature.agent.presentation.run.AgentRunManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ChatHistoryCoordinatorEventsTest {

    private val workspace = WorkspaceRef("backend", "ws")

    private fun message(
        id: String,
        role: MessageRole,
        timestamp: Long,
        content: String = id,
        sessionId: String = "s1"
    ) = AgentMessageRecord(
        id = id,
        sessionId = sessionId,
        role = role,
        content = content,
        timestamp = timestamp
    )

    private class Fixture {
        val messageRepository = mockk<MessageRepository>(relaxed = true)
        val persistence = mockk<MessagePersistenceUseCase>(relaxed = true)
        val checkpointRepository = mockk<CheckpointRepository>(relaxed = true)
        val checkpointManager = mockk<CheckpointManager>(relaxed = true)
        val agentRunManager = mockk<AgentRunManager>(relaxed = true)
        val events = mockk<ChatObservationEvents>(relaxed = true)
        val coordinator = ChatHistoryCoordinator(
            messageRepository = messageRepository,
            messagePersistenceUseCase = persistence,
            checkpointRepository = checkpointRepository,
            checkpointManager = checkpointManager,
            agentRunManager = agentRunManager,
            observationEvents = events
        )
    }

    @Test
    fun updateMessageContentNotifiesOnlyWhenContentChanges() = runTest {
        val f = Fixture()
        val target = message("m1", MessageRole.ASSISTANT, 10, content = "old")
        coEvery { f.messageRepository.getMessageById("m1") } returns target
        every { f.events.captureWorkspaceRef() } returns workspace

        f.coordinator.updateMessageContent("m1", "new")
        f.coordinator.updateMessageContent("m1", "old")

        coVerify { f.persistence.updateContent("m1", "new") }
        coVerify { f.persistence.updateContent("m1", "old") }
        verify(exactly = 1) { f.events.messageEdited("s1", "m1", null, workspace, null) }
    }

    @Test
    fun deleteUserMessageNotifiesAllCascadedMessageIds() = runTest {
        val f = Fixture()
        val user = message("u1", MessageRole.USER, 10, content = "hi")
        coEvery { f.messageRepository.getMessageById("u1") } returns user
        coEvery { f.messageRepository.getMessageIdsAfterTimestamp("s1", 10) } returns listOf("a1", "t1")
        every { f.events.captureWorkspaceRef() } returns workspace

        f.coordinator.deleteMessage("u1")

        coVerify { f.messageRepository.deleteMessagesAfterTimestamp("s1", 10) }
        coVerify { f.messageRepository.deleteMessageById("u1") }
        verify { f.events.messagesDeleted("s1", listOf("u1", "a1", "t1"), workspace, null) }
    }

    @Test
    fun deleteSingleMessageNotifiesOnlyThatMessage() = runTest {
        val f = Fixture()
        val reply = message("a1", MessageRole.ASSISTANT, 20)
        coEvery { f.messageRepository.getMessageById("a1") } returns reply
        every { f.events.captureWorkspaceRef() } returns workspace

        f.coordinator.deleteMessage("a1")

        coVerify { f.messageRepository.deleteMessageById("a1") }
        verify { f.events.messagesDeleted("s1", listOf("a1"), workspace, null) }
    }

    @Test
    fun rewindNotifiesSelectedOptionAfterConversationRestore() = runTest {
        val f = Fixture()
        val target = message("u1", MessageRole.USER, 10, content = "prompt")
        coEvery { f.messageRepository.getMessageById("u1") } returns target
        coEvery { f.checkpointRepository.getCheckpointBySessionAndMessage("s1", "u1") } returns
            Checkpoint(id = "cp1", sessionId = "s1", userMessageId = "u1", promptSnippet = "prompt")
        coEvery { f.checkpointManager.restoreCodeToCheckpoint("s1", "cp1") } returns
            CheckpointRestoreResult(1, emptyList())
        coEvery { f.agentRunManager.withSessionRewind("s1", any()) } coAnswers {
            secondArg<suspend () -> Unit>().invoke()
            true
        }
        every { f.events.captureWorkspaceRef() } returns workspace

        var filled = ""
        f.coordinator.executeRewindOption(
            sessionId = "s1",
            messageId = "u1",
            option = RewindOption.RESTORE_CODE_AND_CONVERSATION,
            currentSessionId = MutableStateFlow("s1"),
            isExternalActive = { false },
            onFillPrompt = { text, _ -> filled = text }
        )

        coVerify { f.persistence.rewindConversation("s1", 10) }
        coVerify { f.checkpointManager.restoreCodeToCheckpoint("s1", "cp1") }
        verify { f.events.sessionRewound("s1", "u1", "both", workspace, null) }
        assertEquals("prompt", filled)
    }

    @Test
    fun isRewindingCoversCodeRestoreUntilConversationRewind() = runTest {
        val f = Fixture()
        val target = message("u1", MessageRole.USER, 10, content = "prompt")
        coEvery { f.messageRepository.getMessageById("u1") } returns target
        coEvery { f.checkpointRepository.getCheckpointBySessionAndMessage("s1", "u1") } returns
            Checkpoint(id = "cp1", sessionId = "s1", userMessageId = "u1", promptSnippet = "prompt")
        var rewindingDuringRestore = false
        coEvery { f.checkpointManager.restoreCodeToCheckpoint("s1", "cp1") } coAnswers {
            rewindingDuringRestore = f.coordinator.isRewinding.value
            CheckpointRestoreResult(1, emptyList())
        }
        coEvery { f.agentRunManager.withSessionRewind("s1", any()) } coAnswers {
            secondArg<suspend () -> Unit>().invoke()
            true
        }
        every { f.events.captureWorkspaceRef() } returns workspace

        assertFalse(f.coordinator.isRewinding.value)
        f.coordinator.executeRewindOption(
            sessionId = "s1",
            messageId = "u1",
            option = RewindOption.RESTORE_CODE_AND_CONVERSATION,
            currentSessionId = MutableStateFlow("s1"),
            isExternalActive = { false },
            onFillPrompt = { _, _ -> }
        )

        assertTrue("恢复代码期间应处于回滚进行中", rewindingDuringRestore)
        coVerifyOrder {
            f.checkpointManager.restoreCodeToCheckpoint("s1", "cp1")
            f.persistence.rewindConversation("s1", 10)
        }
        assertFalse("回滚完成后应复位", f.coordinator.isRewinding.value)
    }

    @Test
    fun isRewindingResetsWhenRestoreFails() = runTest {
        val f = Fixture()
        val target = message("u1", MessageRole.USER, 10, content = "prompt")
        coEvery { f.messageRepository.getMessageById("u1") } returns target
        coEvery { f.checkpointRepository.getCheckpointBySessionAndMessage("s1", "u1") } returns
            Checkpoint(id = "cp1", sessionId = "s1", userMessageId = "u1", promptSnippet = "prompt")
        coEvery { f.checkpointManager.restoreCodeToCheckpoint("s1", "cp1") } throws IOException("boom")
        coEvery { f.agentRunManager.withSessionRewind("s1", any()) } coAnswers {
            secondArg<suspend () -> Unit>().invoke()
            true
        }

        val failure = runCatching {
            f.coordinator.executeRewindOption(
                sessionId = "s1",
                messageId = "u1",
                option = RewindOption.RESTORE_CODE,
                currentSessionId = MutableStateFlow("s1"),
                isExternalActive = { false },
                onFillPrompt = { _, _ -> }
            )
        }

        assertTrue(failure.isFailure)
        assertFalse("失败后必须复位遮罩", f.coordinator.isRewinding.value)
    }
}
