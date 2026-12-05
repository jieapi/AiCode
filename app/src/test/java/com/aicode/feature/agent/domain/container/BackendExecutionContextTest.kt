package com.aicode.feature.agent.domain.container

import com.aicode.feature.workspace.domain.model.Workspace
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BackendExecutionContextTest {

    private fun backend(
        id: String = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
        instanceId: String = "$id:test",
        environment: String = "env"
    ): ExecutionBackend {
        val backend = mockk<ExecutionBackend>(relaxed = true)
        every { backend.id } returns id
        every { backend.instanceId } returns instanceId
        every { backend.environmentCacheKey() } returns environment
        every { backend.displayName } returns "test"
        return backend
    }

    private fun registry(active: ExecutionBackend): ExecutionBackendRegistry =
        mockk(relaxed = true) {
            every { currentBackend() } returns active
        }

    @Test
    fun bindingExposesWorkspaceAndFailsClosedWhenActiveBackendChanges() {
        val first = backend()
        val second = backend(instanceId = "$first.id:other")
        val workspace = Workspace(
            name = "proj",
            path = "/srv/proj",
            backendId = first.id,
            instanceId = first.instanceId
        )
        val registry = registry(first)
        val binding = BackendExecutionBinding(first, workspace)

        binding.checkActive(registry)
        assertEquals(workspace, binding.workspace)
        assertEquals(first.instanceId, binding.instanceId)
        assertEquals("env", binding.environmentCacheKey)

        every { registry.currentBackend() } returns second
        assertThrows(IllegalStateException::class.java) { binding.checkActive(registry) }
    }

    @Test
    fun sameInstanceEnvironmentRefreshInvalidatesBinding() {
        val active = backend()
        val registry = registry(active)
        val binding = BackendExecutionBinding(active)
        every { active.environmentCacheKey() } returns "env-refreshed"

        assertThrows(IllegalStateException::class.java) { binding.checkActive(registry) }
        assertEquals("env", binding.environmentCacheKey)
        assertNull(binding.workspace)
    }

    @Test
    fun workspaceMustBelongToBoundBackendInstance() {
        val active = backend()
        val registry = registry(active)
        val foreign = Workspace(
            name = "other",
            path = "/srv/other",
            backendId = active.id,
            instanceId = "${active.id}:foreign"
        )
        val binding = BackendExecutionBinding(active, foreign)

        assertFalse(binding.isAvailable(registry))
        assertThrows(IllegalStateException::class.java) { binding.checkActive(registry) }
    }

    @Test
    fun coroutineBindingCarriesWorkspaceAndRestoresPreviousValue() = runBlocking {
        val active = backend()
        val workspace = Workspace(
            name = "proj",
            path = "/srv/proj",
            backendId = active.id,
            instanceId = active.instanceId
        )

        withContext(BackendExecutionContext.bind(active, workspace)) {
            assertEquals(workspace, BackendExecutionContext.binding()?.workspace)
        }
        assertNull(BackendExecutionContext.binding())
    }
}