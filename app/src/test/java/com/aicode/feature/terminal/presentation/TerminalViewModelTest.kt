package com.aicode.feature.terminal.presentation

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.agent.domain.container.BackendCapabilities
import com.aicode.feature.agent.domain.container.ConnectionState
import com.aicode.feature.agent.domain.container.ContainerInitState
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.agent.domain.container.RemoteSshConnection
import com.aicode.feature.settings.data.repository.ExecutionModeHolder
import com.aicode.feature.terminal.data.repository.TerminalSettings
import com.aicode.feature.terminal.data.repository.TerminalSettingsRepository
import com.aicode.feature.terminal.domain.RunState
import com.aicode.feature.terminal.domain.TabInfo
import com.aicode.feature.terminal.domain.TerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import com.aicode.feature.terminal.domain.TerminalTab
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.model.Workspace
import com.termux.terminal.TerminalSession
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class TerminalViewModelTest {
    @Test
    fun replacingBackendInstanceRebuildsItsSameIdMirrorWithoutClosingRemoteTab() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val oldStreamOpened = CountDownLatch(1)
        val oldStreamCancelled = CountDownLatch(1)
        val newInput = CountDownLatch(1)
        val a = provider("A")
        val b = provider("B")
        every { a.tabOutput(RAW_ID) } returns flow {
            try {
                oldStreamOpened.countDown()
                awaitCancellation()
            } finally {
                oldStreamCancelled.countDown()
            }
        }
        every { b.writeBytesToTab(RAW_ID, 65, 66) } answers {
            if (Looper.myLooper() != Looper.getMainLooper()) newInput.countDown()
            true
        }
        val workspaceFlow = MutableStateFlow(workspace("instance-a"))
        val repository = repository(workspaceFlow)
        val active = MutableStateFlow(backend("instance-a", a))
        val modeHolder = modeHolder(active)
        val engine = mockk<LinuxContainerEngine> {
            every { initProgress } returns MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
        }
        val settings = settingsRepository()
        val remoteConnection = mockk<RemoteSshConnection> {
            every { connectionState } returns MutableStateFlow(ConnectionState.DISCONNECTED)
        }
        val vm = TerminalViewModel(
            ApplicationProvider.getApplicationContext<Context>(),
            mockk(),
            mockk(),
            modeHolder,
            remoteConnection,
            engine,
            settings,
            repository
        )
        try {
            val old = vm.tabs.first { it.singleOrNull()?.title == "A" }.single()
            assertTrue(oldStreamOpened.await(5, TimeUnit.SECONDS))
            active.value = backend("instance-b", b)
            workspaceFlow.value = workspace("instance-b")
            val current = vm.tabs.first { it.singleOrNull()?.title == "B" }.single()

            assertNotSame(old.session, current.session)
            assertNotEquals(RAW_ID, old.id)
            assertNotEquals(old.id, current.id)
            assertTrue(oldStreamCancelled.await(5, TimeUnit.SECONDS))
            vm.closeTab(old.id)
            assertEquals(current.id, vm.tabs.value.single().id)
            vm.activate(current.id)
            vm.write("AB")
            assertTrue(newInput.await(5, TimeUnit.SECONDS))
            verify(exactly = 0) { a.closeTab(any()) }
            verify(exactly = 0) { b.closeTab(any()) }
            verify(exactly = 0) { a.writeBytesToTab(any(), 65, 66) }
        } finally {
            vm.clearForTest()
            vm.tabs.value.forEach { it.session.finishIfRunning() }
            Dispatchers.resetMain()
        }
    }

    @Test
    fun remoteTerminalWaitsForSshConnectionBeforeCreatingInitialTab() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val connectionState = MutableStateFlow(ConnectionState.CONNECTING)
        val remoteConnection = mockk<RemoteSshConnection> {
            every { this@mockk.connectionState } returns connectionState
        }
        val provider = provider("remote")
        val remoteInstance = "builtin:remote-ssh:server-a"
        val remoteBackend = mockk<ExecutionBackend> {
            every { id } returns "builtin:remote-ssh"
            every { instanceId } returns remoteInstance
            every { capabilities } returns BackendCapabilities(isRemoteEnvironment = true)
            every { terminalSessionProvider } returns provider
        }
        val active = MutableStateFlow(remoteBackend)
        val workspaceFlow = MutableStateFlow(workspace(remoteInstance, "remote", "/srv/remote"))
        val remoteManager = mockk<com.aicode.feature.terminal.domain.RemoteTerminalSessionManager>(relaxed = true) {
            every { tabs } returns MutableStateFlow<List<TerminalTab>>(emptyList())
            every { activeTabIds } returns MutableStateFlow<Map<String, String?>>(emptyMap())
            every { revision } returns MutableStateFlow(0)
            coEvery { ensureInitialTab(any()) } returns Unit
        }
        val engine = mockk<LinuxContainerEngine> {
            every { initProgress } returns MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
        }
        val vm = TerminalViewModel(
            ApplicationProvider.getApplicationContext<Context>(),
            mockk(),
            remoteManager,
            modeHolder(active),
            remoteConnection,
            engine,
            settingsRepository(),
            repository(workspaceFlow)
        )
        try {
            testScheduler.runCurrent()
            assertEquals(TerminalViewModel.PrepareState.Loading, vm.prepareState.value)
            coVerify(exactly = 0) { remoteManager.ensureInitialTab(any()) }

            connectionState.value = ConnectionState.CONNECTED
            testScheduler.runCurrent()

            assertEquals(TerminalViewModel.PrepareState.Ready, vm.prepareState.value)
            coVerify(exactly = 1) {
                remoteManager.ensureInitialTab(match { it?.instanceId == remoteInstance })
            }
        } finally {
            vm.clearForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun switchingWorkspaceFiltersAndRestoresTabsAndActiveState() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val refA = workspace(LOCAL_INSTANCE, "a").ref
        val refB = workspace(LOCAL_INSTANCE, "b").ref
        val tabA = tab("term-a", "A", refA)
        val tabB = tab("term-b", "B", refB)
        val workspaceFlow = MutableStateFlow(workspace(LOCAL_INSTANCE, "a"))
        val tabsFlow = MutableStateFlow(listOf(tabA, tabB))
        val activeIds = MutableStateFlow<Map<String, String?>>(
            mapOf(refA.stableKey to tabA.id, refB.stableKey to tabB.id)
        )
        val localManager = localManager(tabsFlow, activeIds)
        val vm = TerminalViewModel(
            ApplicationProvider.getApplicationContext<Context>(),
            localManager,
            mockk(relaxed = true),
            modeHolder(MutableStateFlow(localBackend())),
            remoteConnection(),
            containerEngine(),
            settingsRepository(),
            repository(workspaceFlow)
        )
        try {
            testScheduler.runCurrent()
            assertEquals(listOf(tabA.id), vm.tabs.value.map { it.id })
            assertEquals(tabA.id, vm.activeTabId.value)

            workspaceFlow.value = workspace(LOCAL_INSTANCE, "b")
            testScheduler.runCurrent()
            assertEquals(listOf(tabB.id), vm.tabs.value.map { it.id })
            assertEquals(tabB.id, vm.activeTabId.value)

            workspaceFlow.value = workspace(LOCAL_INSTANCE, "a")
            testScheduler.runCurrent()
            assertEquals(listOf(tabA.id), vm.tabs.value.map { it.id })
            assertEquals(tabA.id, vm.activeTabId.value)
            verify(exactly = 0) { localManager.closeTab(any()) }
        } finally {
            vm.clearForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun newTabUsesWorkspaceCapturedAtClickWhenForegroundSwitchesDuringStartup() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val workspaceFlow = MutableStateFlow(workspace(LOCAL_INSTANCE, "a"))
        val started = CompletableDeferred<Workspace>()
        val release = CompletableDeferred<Unit>()
        val localManager = localManager(
            MutableStateFlow<List<TerminalTab>>(emptyList()),
            MutableStateFlow<Map<String, String?>>(emptyMap())
        )
        coEvery { localManager.createInteractiveTab(any()) } coAnswers {
            val captured = firstArg<Workspace>()
            started.complete(captured)
            release.await()
            "term-new"
        }
        val vm = TerminalViewModel(
            ApplicationProvider.getApplicationContext<Context>(),
            localManager,
            mockk(relaxed = true),
            modeHolder(MutableStateFlow(localBackend())),
            remoteConnection(),
            containerEngine(),
            settingsRepository(),
            repository(workspaceFlow)
        )
        try {
            testScheduler.runCurrent()
            vm.newTab()
            testScheduler.runCurrent()
            assertTrue(started.isCompleted)
            assertEquals("a", started.await().ref.workspaceId)

            workspaceFlow.value = workspace(LOCAL_INSTANCE, "b")
            testScheduler.runCurrent()
            release.complete(Unit)
            testScheduler.runCurrent()

            coVerify(exactly = 1) {
                localManager.createInteractiveTab(match { it?.ref?.workspaceId == "a" })
            }
            assertTrue(!vm.creatingTab.value)
        } finally {
            vm.clearForTest()
            Dispatchers.resetMain()
        }
    }

    private fun TerminalViewModel.clearForTest() {
        javaClass.getDeclaredMethod("onCleared").apply { isAccessible = true }.invoke(this@clearForTest)
    }

    private fun modeHolder(active: MutableStateFlow<ExecutionBackend>): ExecutionModeHolder =
        mockk {
            every { activeBackend } returns active
            every { currentBackend() } answers { active.value }
        }

    private fun repository(workspaceFlow: StateFlow<Workspace?>): WorkspaceRepository =
        mockk(relaxed = true) {
            every { current } returns workspaceFlow
            every { activeWorkspace() } answers { workspaceFlow.value }
        }

    private fun workspace(
        instanceId: String,
        id: String = "workspace",
        path: String = "/tmp/$id"
    ): Workspace = Workspace(name = id, path = path, id = id, instanceId = instanceId)

    private fun localBackend(): ExecutionBackend = mockk {
        every { id } returns "builtin:local-proot"
        every { instanceId } returns LOCAL_INSTANCE
        every { capabilities } returns BackendCapabilities()
    }

    private fun localManager(
        tabsFlow: StateFlow<List<TerminalTab>>,
        activeIds: StateFlow<Map<String, String?>>
    ): TerminalSessionManager = mockk(relaxed = true) {
        every { tabs } returns tabsFlow
        every { activeTabIds } returns activeIds
        every { revision } returns MutableStateFlow(0)
        coEvery { ensureInitialTab(any()) } returns Unit
    }

    private fun remoteConnection(): RemoteSshConnection = mockk {
        every { connectionState } returns MutableStateFlow(ConnectionState.DISCONNECTED)
    }

    private fun containerEngine(): LinuxContainerEngine = mockk {
        every { initProgress } returns MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
    }

    private fun settingsRepository(): TerminalSettingsRepository = mockk {
        every { settingsFlow } returns MutableStateFlow(TerminalSettings())
    }

    private fun tab(id: String, title: String, ref: com.aicode.feature.workspace.domain.model.WorkspaceRef): TerminalTab {
        val session = mockk<TerminalSession>(relaxed = true)
        return TerminalTab(
            id = id,
            title = title,
            session = session,
            isBackground = false,
            command = null,
            workspaceRef = ref,
            workspacePath = ref.workspaceId,
            runState = RunState.Running
        )
    }

    private fun backend(instance: String, provider: TerminalSessionProvider): ExecutionBackend = mockk {
        every { id } returns "demo.test:terminal"
        every { instanceId } returns instance
        every { capabilities } returns BackendCapabilities(isRemoteEnvironment = true)
        every { terminalSessionProvider } returns provider
    }

    private fun provider(title: String): TerminalSessionProvider = mockk(relaxed = true) {
        every { listTabs() } returns listOf(TabInfo(RAW_ID, title, true, true, null))
        every { tabOutput(RAW_ID) } returns flow { awaitCancellation() }
    }

    private companion object {
        const val RAW_ID = "term-1"
        const val LOCAL_INSTANCE = "builtin:local-proot:local"
    }
}