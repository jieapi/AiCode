package com.aicode.feature.agent.data.local.dao

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.agent.data.local.database.AgentDatabase
import com.aicode.feature.agent.data.local.entity.AgentMessageEntity
import com.aicode.feature.agent.data.local.entity.ChatSessionEntity
import com.aicode.feature.agent.data.local.entity.CheckpointEntity
import com.aicode.feature.agent.data.local.entity.CheckpointFileSnapshotEntity
import com.aicode.feature.agent.data.local.entity.DETACHED_FILE_SNAPSHOT
import com.aicode.feature.agent.domain.model.AgentMode
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class ChatSessionWorkspaceRefTest {
    private lateinit var db: AgentDatabase
    private lateinit var sessions: ChatSessionDao
    private lateinit var messages: AgentMessageDao
    private lateinit var useCase: SessionUseCase
    private val first = WorkspaceRef("backend-a", "same-id")
    private val second = WorkspaceRef("backend-b", "same-id")
    private val path = "/shared/path"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AgentDatabase::class.java
        ).allowMainThreadQueries().build()
        sessions = db.chatSessionDao()
        messages = db.agentMessageDao()
        useCase = SessionUseCase(sessions, messages, ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun samePathAndWorkspaceIdAcrossInstancesAreIsolated() = runTest {
        val a = useCase.newSessionEntity(first, path).copy(id = "a", updatedAt = 2)
        val child = useCase.newSubSessionEntity("child", a.id, a, "explore")
        val aEmpty = useCase.newSessionEntity(first, "/moved/path").copy(id = "empty", updatedAt = 1)
        val b = useCase.newSessionEntity(second, path).copy(id = "b", updatedAt = 3)
        val c = useCase.newSessionEntity(first.copy(workspaceId = "other"), path).copy(id = "c")
        sessions.upsertAll(listOf(a, child, aEmpty, b, c))
        messages.insertAll(listOf(a, child, b).map {
            AgentMessageEntity(it.id, it.id, "USER", it.title, it.updatedAt)
        })

        assertEquals(first, child.workspaceRef)
        assertEquals(first, ChatSessionEntity.fromDomain(a.toDomain()).workspaceRef)
        assertEquals(listOf(a, aEmpty), useCase.getRootSessionsOfWorkspace(first).first())
        assertEquals(a, useCase.getMostRecentSessionOfWorkspace(first))
        assertEquals(aEmpty, useCase.getEmptySessionOfWorkspace(first))
        assertNull(sessions.getByIdAndWorkspaceRef(b.id, first.backendInstanceId, first.workspaceId))

        assertEquals(3, useCase.deleteSessionsByWorkspace(first))
        assertNull(sessions.getById(a.id))
        assertNull(sessions.getById(child.id))
        assertTrue(messages.getMessagesBySessionOnce(a.id).isEmpty())
        assertTrue(messages.getMessagesBySessionOnce(child.id).isEmpty())
        assertEquals(listOf(b), useCase.getSessionsOfWorkspace(second).first())
        assertEquals(1, messages.getMessagesBySessionOnce(b.id).size)
        assertEquals(c, sessions.getById(c.id))
    }

    @Test
    fun movingRootAndChildKeepsHistoryButDoesNotCarryCodeSnapshots() = runTest {
        val root = useCase.newSessionEntity(first, path).copy(id = "moved-root")
        val child = useCase.newSubSessionEntity("child", root.id, root, "explore")
        val other = useCase.newSessionEntity(first, path).copy(id = "unmoved")
        sessions.upsertAll(listOf(root, child, other))
        val checkpoints = db.checkpointDao()
        for (session in listOf(root, child, other)) {
            checkpoints.insertCheckpoint(CheckpointEntity(session.id, session.id, "m-${session.id}", "prompt"))
            checkpoints.insertFileSnapshot(
                CheckpointFileSnapshotEntity(session.id, session.id, "~/workspace/a.txt", "${session.id}/file", "CREATE")
            )
        }

        sessions.moveSessionsToWorkspaceRef(listOf(root.id), "/another/project", second.backendInstanceId, second.workspaceId)

        assertEquals(second, sessions.getById(root.id)?.workspaceRef)
        assertEquals(second, sessions.getById(child.id)?.workspaceRef)
        assertEquals(1, checkpoints.getCheckpointsForSession(root.id).size)
        assertEquals(DETACHED_FILE_SNAPSHOT, checkpoints.getFileSnapshotsForCheckpoint(root.id).single().changeType)
        assertEquals(DETACHED_FILE_SNAPSHOT, checkpoints.getFileSnapshotsForCheckpoint(child.id).single().changeType)
        assertEquals("CREATE", checkpoints.getFileSnapshotsForCheckpoint(other.id).single().changeType)
    }

    @Test
    fun modelAndModeSwitchesReturnCommittedPreviousValuesAndIgnoreNoops() = runTest {
        val session = useCase.newSessionEntity(first, path, "p1", "m1").copy(mode = "AUTO", lastInputTokens = 24)
        sessions.upsert(session)

        assertNull(useCase.changeProviderModel(session.id, "p1", "m1"))
        assertEquals(24, sessions.getById(session.id)?.lastInputTokens)
        assertEquals(session, useCase.changeProviderModel(session.id, "p2", "m1"))
        assertEquals(AgentMode.AUTO, useCase.updateMode(session.id, "PLAN"))
        assertNull(useCase.updateMode(session.id, "PLAN"))
        assertEquals("p2", sessions.getById(session.id)?.providerId)
        assertEquals("AUTO", sessions.getById(session.id)?.modeBeforePlan)
        assertEquals(AgentMode.PLAN, useCase.updateMode(session.id, "BUILD"))
        assertNull(sessions.getById(session.id)?.modeBeforePlan)
    }

    @Test
    fun fastModePersistsPerSessionAndNewSubSessionsDefaultToStandard() = runTest {
        val root = useCase.newSessionEntity(path).copy(id = "fast-root")
        sessions.upsert(root)
        useCase.updateFastMode(root.id, true)

        val restored = sessions.getById(root.id)!!
        val child = useCase.newSubSessionEntity("child", root.id, restored, "explore")

        assertTrue(restored.toDomain().fastMode)
        assertTrue(ChatSessionEntity.fromDomain(restored.toDomain()).fastMode)
        assertFalse(useCase.newSessionEntity(path).fastMode)
        assertFalse(child.fastMode)
    }

    @Test
    fun backendScopeIncludesRefSessionsAndUniqueLegacyButFailsClosedOnOtherInstanceBinding() = runTest {
        val ref = WorkspaceRef("backend-a", "workspace-a")
        val bound = useCase.newSessionEntity(ref, path).copy(id = "bound")
        val legacy = useCase.newSessionEntity(path).copy(id = "legacy")
        val child = useCase.newSubSessionEntity("sub", bound.id, bound, "explore").copy(id = "child")
        sessions.upsertAll(listOf(bound, legacy, child))
        messages.insertAll(
            listOf(bound, legacy).map { session ->
                AgentMessageEntity("m-${session.id}", session.id, "USER", "hello ${session.id}", 1L)
            }
        )

        val scoped = sessions.getAllSessionsByBackendWorkspacesOnce(
            backendInstanceId = "backend-a",
            workspaceIds = listOf("workspace-a"),
            legacyPaths = listOf(path)
        )

        assertEquals(setOf("bound", "legacy", "child"), scoped.map { it.id }.toSet())
        assertEquals(bound, sessions.getByIdAndWorkspaceRef("bound", "backend-a", "workspace-a"))
        assertFalse(sessions.hasConflictingWorkspaceOnPath(path, "backend-a", "workspace-a"))
        assertEquals(
            setOf("m-bound", "m-legacy"),
            messages.searchInBackendWorkspaces(
                backendInstanceId = "backend-a",
                workspaceIds = listOf("workspace-a"),
                legacyPaths = listOf(path),
                escapedQuery = "hello",
                limit = 10
            ).map { it.messageId }.toSet()
        )

        val otherInstance = useCase.newSessionEntity(WorkspaceRef("backend-b", "shared"), path)
            .copy(id = "other-instance")
        sessions.upsert(otherInstance)

        val afterAmbiguity = sessions.getAllSessionsByBackendWorkspacesOnce(
            backendInstanceId = "backend-a",
            workspaceIds = listOf("workspace-a"),
            legacyPaths = listOf(path)
        )

        assertEquals(setOf("bound", "child"), afterAmbiguity.map { it.id }.toSet())
        assertTrue(sessions.hasConflictingWorkspaceOnPath(path, "backend-a", "workspace-a"))
        assertEquals(
            setOf("m-bound"),
            messages.searchInBackendWorkspaces(
                backendInstanceId = "backend-a",
                workspaceIds = listOf("workspace-a"),
                legacyPaths = listOf(path),
                escapedQuery = "hello",
                limit = 10
            ).map { it.messageId }.toSet()
        )
    }

    @Test
    fun legacySessionsAreVisibleOnlyThroughLegacyReadsUntilExplicitlyClaimed() = runTest {
        val claimed = useCase.newSessionEntity(path).copy(id = "claimed")
        val unclaimed = useCase.newSessionEntity(path).copy(id = "unclaimed")
        val bound = useCase.newSessionEntity(second, path).copy(id = "bound")
        sessions.upsertAll(listOf(claimed, unclaimed, bound))

        assertTrue(useCase.getSessionsOfWorkspace(first).first().isEmpty())
        assertEquals(setOf(claimed.id, unclaimed.id), useCase.getLegacySessionsByWorkspace(path).map { it.id }.toSet())
        assertEquals(0, useCase.deleteSessionsByWorkspace(first))
        assertEquals(1, useCase.claimLegacySessions(listOf(claimed.id, bound.id), first))
        assertEquals(0, useCase.claimLegacySessions(listOf(claimed.id), second))
        assertEquals(listOf(claimed.id), useCase.getSessionsOfWorkspace(first).first().map { it.id })
        assertEquals(listOf(unclaimed), useCase.getLegacySessionsByWorkspace(path))
        assertEquals(listOf(bound), useCase.getSessionsOfWorkspace(second).first())
    }
}
