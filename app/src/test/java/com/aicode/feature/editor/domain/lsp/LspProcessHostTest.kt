package com.aicode.feature.editor.domain.lsp

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LspProcessHostTest {

    private fun key(
        workspaceRef: String = "workspace-a",
        serverId: String = "builtin:ty"
    ) = LspProcessKey(
        backendInstanceId = "backend",
        backendEnvironmentKey = "env",
        workspaceRef = workspaceRef,
        workspacePath = "/tmp/workspace-a",
        profileIdentity = "profile",
        maintenanceGeneration = 0L,
        serverId = serverId,
        pluginRevision = null,
        command = "/root/.aicode-lsp/ty\u0000server"
    )

    private fun client(): LspClient {
        val client = mockk<LspClient>(relaxed = true)
        every { client.terminated } returns CompletableDeferred<Unit>()
        coEvery { client.open(any(), any(), any()) } returns 1
        coEvery { client.change(any(), any()) } returns 2
        coEvery { client.closeDocument(any()) } returns Unit
        coEvery { client.stop() } returns Unit
        return client
    }

    private fun TestScope.host(): Pair<LspProcessHost, CoroutineScope> {
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        return LspProcessHost(scope) to scope
    }

    @Test
    fun reusesSameProcessForSameKeyAndClosesOldUriForNewOwner() = runTest {
        val (host, _) = host()
        val client = client()
        val starts = AtomicInteger(0)
        val uriA = "file:///root/workspace/a.py"
        val uriB = "file:///root/workspace/b.py"

        host.acquire(1L, key()) { starts.incrementAndGet(); client }
        host.openOrChange(1L, uriA, "python", "a")
        host.acquire(2L, key()) { starts.incrementAndGet(); error("must reuse") }
        host.openOrChange(2L, uriB, "python", "b")

        assertEquals(1, starts.get())
        coVerify(exactly = 1) { client.closeDocument(uriA) }
        coVerify(exactly = 1) { client.open(uriA, "python", "a") }
        coVerify(exactly = 1) { client.open(uriB, "python", "b") }
        host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun oldOwnerCannotCloseOrStopNewDocumentAndIdleStopOnlyAfterFifteenSeconds() = runTest {
        val (host, _) = host()
        val client = client()
        val uriA = "file:///root/workspace/a.py"
        val uriB = "file:///root/workspace/b.py"
        host.acquire(1L, key()) { client }
        host.openOrChange(1L, uriA, "python", "a")
        host.acquire(2L, key()) { error("must reuse") }
        host.openOrChange(2L, uriB, "python", "b")

        // 旧句柄的 close/stop 不能影响新 owner。
        host.release(1L)
        host.stopOwner(1L)
        advanceUntilIdle()
        coVerify(exactly = 0) { client.closeDocument(uriB) }
        coVerify(exactly = 0) { client.stop() }

        host.release(2L)
        advanceTimeBy(14_999)
        runCurrent()
        coVerify(exactly = 0) { client.stop() }
        advanceTimeBy(2)
        advanceUntilIdle()
        coVerify(exactly = 1) { client.stop() }
    }
    @Test
    fun differentWorkspaceOrServerStopsOldProcessBeforeStartingNewOne() = runTest {
        val (host, _) = host()
        val first = client()
        val second = client()
        val starts = AtomicInteger(0)
        val uriA = "file:///root/workspace/a.py"

        host.acquire(1L, key(workspaceRef = "workspace-a")) {
            starts.incrementAndGet()
            first
        }
        host.openOrChange(1L, uriA, "python", "a")
        host.acquire(2L, key(workspaceRef = "workspace-b")) {
            starts.incrementAndGet()
            second
        }

        assertEquals(2, starts.get())
        coVerify(exactly = 1) { first.closeDocument(uriA) }
        coVerify(exactly = 1) { first.stop() }
        coVerify(exactly = 0) { second.stop() }
        host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun requestStopIfOnlyStopsMatchingIdleProcess() = runTest {
        val (host, _) = host()
        val client = client()
        host.acquire(1L, key(workspaceRef = "workspace-a")) { client }
        host.release(1L)
        runCurrent()

        host.requestStopIf { it.workspaceRef == "workspace-b" }
        runCurrent()
        coVerify(exactly = 0) { client.stop() }

        host.requestStopIf { it.workspaceRef == "workspace-a" }
        advanceUntilIdle()
        coVerify(exactly = 1) { client.stop() }
    }
}