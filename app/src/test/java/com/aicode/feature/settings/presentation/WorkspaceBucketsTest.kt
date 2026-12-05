package com.aicode.feature.settings.presentation

import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import com.aicode.feature.workspace.domain.model.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceBucketsTest {
    private val workspace = Workspace(
        name = "project",
        path = "/home/user/project",
        type = WorkspaceType.REMOTE,
        id = "workspace-id",
        instanceId = "ssh-a"
    )

    @Test
    fun exactRefMatchesEvenWhenTheStoredPathHasChanged() {
        val session = session("current", "/home/user/old-name", workspace.ref)
        val bucket = buildWorkspaceBuckets(listOf(workspace), workspace, listOf(session), "/projects").single()
        assertEquals(listOf(session), bucket.sessions)
        assertTrue(bucket.isAvailable)
    }

    @Test
    fun samePathFromAnotherServerDoesNotJoinTheCurrentWorkspace() {
        val currentSession = session("current", workspace.path, workspace.ref)
        val otherSession = session("other", workspace.path, WorkspaceRef("ssh-b", workspace.id))
        val legacySession = session("legacy", workspace.path)
        val buckets = buildWorkspaceBuckets(
            listOf(workspace), workspace, listOf(currentSession, otherSession, legacySession), "/projects"
        )
        assertEquals(listOf(currentSession), buckets.first().sessions)
        assertNotEquals(buckets[0].key, buckets[1].key)
        assertEquals(3, buckets.map { it.key }.distinct().size)
        assertEquals(setOf(otherSession, legacySession), buckets.drop(1).flatMap { it.sessions }.toSet())
        assertTrue(buckets.drop(1).all { !it.isAvailable })
    }

    @Test
    fun legacyPathWithOneMatchRemainsVisible() {
        val legacySession = session("legacy", workspace.path)
        val bucket = buildWorkspaceBuckets(listOf(workspace), null, listOf(legacySession), "/projects").single()
        assertEquals(listOf(legacySession), bucket.sessions)
        assertFalse(bucket.isCurrent)
    }

    private fun session(id: String, path: String, ref: WorkspaceRef? = null) = ChatSession(
        id = id,
        title = id,
        createdAt = 0L,
        updatedAt = 0L,
        workspacePath = path,
        workspaceRef = ref
    )
}
