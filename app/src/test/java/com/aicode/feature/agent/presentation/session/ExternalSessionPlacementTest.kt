package com.aicode.feature.agent.presentation.session

import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.agent.domain.session.external.ExternalSessionGroup
import com.aicode.feature.agent.domain.session.external.ExternalSessionSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalSessionPlacementTest {

    private val workspace = Workspace(
        name = "Demo",
        path = "/srv/demo",
        id = "demo",
        backendId = "demo.plugin:cloud-box"
    )

    private fun summary(
        id: String,
        backendId: String? = workspace.backendId,
        workspaceId: String? = workspace.id
    ) = ExternalSessionSummary(
        id = "demo.plugin:harness|$id",
        sessionId = id,
        sourceKey = "demo.plugin:harness",
        sourceTitle = "Harness",
        pluginId = "demo.plugin",
        pluginName = "Demo",
        pluginVersion = "1.0.0",
        title = id,
        backendId = backendId,
        workspaceId = workspaceId
    )

    @Test
    fun sessionMatchingRegisteredWorkspaceResolvesToItsRef() {
        assertEquals(workspace.ref, ExternalSessionPlacement.workspaceRefOf(summary("s1"), listOf(workspace)))
    }

    @Test
    fun sessionWithoutBackendOrWorkspaceStaysUnplaced() {
        assertNull(ExternalSessionPlacement.workspaceRefOf(summary("s1", backendId = null), listOf(workspace)))
        assertNull(ExternalSessionPlacement.workspaceRefOf(summary("s1", workspaceId = " "), listOf(workspace)))
    }

    @Test
    fun sessionPointingToUnknownWorkspaceStaysUnplaced() {
        assertNull(ExternalSessionPlacement.workspaceRefOf(summary("s1", workspaceId = "missing"), listOf(workspace)))
        assertNull(
            ExternalSessionPlacement.workspaceRefOf(
                summary("s1", backendId = "other.plugin:box"),
                listOf(workspace)
            )
        )
    }

    @Test
    fun unplacedGroupsDropPlacedSessionsAndEmptyGroups() {
        val mixed = ExternalSessionGroup(
            pluginId = "demo.plugin",
            pluginName = "Demo",
            sessions = listOf(summary("placed"), summary("loose", workspaceId = null))
        )
        val loading = ExternalSessionGroup(pluginId = "demo.plugin", pluginName = "Demo", loading = true)
        val allPlaced = ExternalSessionGroup(
            pluginId = "demo.plugin",
            pluginName = "Demo",
            sessions = listOf(summary("placed"))
        )

        val result = ExternalSessionPlacement.unplacedGroups(listOf(mixed, loading, allPlaced), listOf(workspace))

        assertEquals(2, result.size)
        assertEquals(listOf("loose"), result[0].sessions.map { it.sessionId })
        assertTrue(result[1].loading)
    }
}
