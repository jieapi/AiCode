package com.aicode.feature.plugin.runtime

import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.execution.domain.BackendCapabilities
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginExecutionChannelResolverTest {

    private val localBackend = mockk<ExecutionBackend> {
        every { id } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        every { instanceId } returns ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
        every { displayName } returns "本地容器（PRoot）"
        every { capabilities } returns BackendCapabilities(
            filesystem = true,
            command = true,
            terminal = true,
            isRemoteEnvironment = false
        )
    }
    private val remoteBackend = mockk<ExecutionBackend> {
        every { id } returns ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        every { instanceId } returns ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
        every { displayName } returns "远程 SSH"
        every { capabilities } returns BackendCapabilities(
            filesystem = true,
            command = true,
            terminal = true,
            isRemoteEnvironment = true
        )
    }
    private val localWorkspace = Workspace(
        name = "default",
        path = "/data/user/0/com.aicode.debug/files/projects/default",
        backendId = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
        instanceId = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
    )
    private val remoteWorkspace = Workspace(
        name = "project",
        path = "/home/deploy/projects/project",
        type = WorkspaceType.REMOTE,
        backendId = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
        instanceId = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
    )

    private fun resolver(active: ExecutionBackend = remoteBackend): PluginExecutionChannelResolver {
        val registry = mockk<ExecutionBackendRegistry> {
            every { currentBackend() } returns active
            every { find(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID) } returns localBackend
            every { find(ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID) } returns remoteBackend
        }
        val workspaceRepository = mockk<WorkspaceRepository> {
            coEvery { workspaceForBackend(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID) } returns localWorkspace
            coEvery { workspaceForBackend(ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID) } returns remoteWorkspace
        }
        val homeResolver = mockk<PathHomeResolver> {
            every { containerHome } returns "/root"
        }
        val remoteConnection = mockk<RemoteSshConnection> {
            every { remoteHome } returns "/home/deploy"
        }
        return PluginExecutionChannelResolver(
            backendRegistry = registry,
            workspaceRepository = workspaceRepository,
            homeResolver = homeResolver,
            remoteSshConnection = remoteConnection
        )
    }

    @Test
    fun localChannelInLocalModeUsesHostWorkspacePathForProotBinding() = runTest {
        val context = resolver(active = localBackend).resolve(JsonPrimitive("local"))

        assertEquals(localBackend, context.backend)
        assertEquals("/root/workspace", context.workspaceRoot)
        assertEquals(localWorkspace.path, context.nativeWorkspacePath)
    }

    @Test
    fun remoteChannelKeepsRemoteWorkspacePath() = runTest {
        val context = resolver().resolve(JsonPrimitive("remote"))

        assertEquals(remoteBackend, context.backend)
        assertEquals(remoteWorkspace.path, context.workspaceRoot)
        assertEquals(remoteWorkspace.path, context.nativeWorkspacePath)
    }

    @Test
    fun followChannelUsesActiveBackendWorkspace() = runTest {
        val context = resolver(active = remoteBackend).resolve(null)

        assertEquals(PluginExecutionChannel.FOLLOW, context.channel)
        assertEquals(remoteBackend, context.backend)
        assertEquals(remoteWorkspace.path, context.nativeWorkspacePath)
    }

    @Test
    fun remoteChannelUnavailableOutsideRemoteMode() = runTest {
        val resolver = resolver(active = localBackend)

        val error = runCatching { resolver.resolve(JsonPrimitive("remote")) }.exceptionOrNull()

        assertEquals("CHANNEL_UNAVAILABLE", (error as PluginHostException).code)
    }

    @Test
    fun localChannelInRemoteModeDoesNotBindWorkspace() = runTest {
        val context = resolver(active = remoteBackend).resolve(JsonPrimitive("local"))

        assertEquals(localBackend, context.backend)
        assertEquals(null, context.workspace)
        assertEquals(null, context.nativeWorkspacePath)
        assertEquals("/root", context.workspaceRoot)
    }
}
