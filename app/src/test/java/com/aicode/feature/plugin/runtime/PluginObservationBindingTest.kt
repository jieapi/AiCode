package com.aicode.feature.plugin.runtime

import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PluginObservationBindingTest {

    private val backend: ExecutionBackend = mockk(relaxed = true) {
        every { id } returns "builtin:local-proot"
        every { instanceId } returns "builtin:local-proot:test"
        every { environmentCacheKey() } returns "env"
    }

    @Test
    fun boundRunCapturesBoundWorkspaceInsteadOfForegroundSelection() = runBlocking {
        val foreground = WorkspaceRef("builtin:remote-ssh:other", "foreground")
        val bound = Workspace(
            name = "proj",
            path = "/srv/proj",
            backendId = backend.id,
            instanceId = backend.instanceId
        )
        val observations = PluginObservationEvents { foreground }

        withContext(BackendExecutionContext.bind(backend, bound)) {
            assertEquals(bound.ref, observations.captureWorkspaceRef())
        }

        assertEquals(foreground, observations.captureWorkspaceRef())
    }

    @Test
    fun bindingWithoutWorkspaceDoesNotFallBackToForeground() = runBlocking {
        val observations = PluginObservationEvents { WorkspaceRef("backend", "foreground") }

        withContext(BackendExecutionContext.bind(backend)) {
            assertNull(observations.captureWorkspaceRef())
        }
    }

    @Test
    fun mismatchedWorkspaceInstanceIsRejected() = runBlocking {
        val foreign = Workspace(
            name = "foreign",
            path = "/srv/foreign",
            backendId = backend.id,
            instanceId = "another-instance"
        )
        val observations = PluginObservationEvents { null }

        withContext(BackendExecutionContext.bind(backend, foreign)) {
            assertNull(observations.captureWorkspaceRef())
        }
    }
}