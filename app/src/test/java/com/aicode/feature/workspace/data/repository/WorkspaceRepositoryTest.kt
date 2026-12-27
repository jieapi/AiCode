package com.aicode.feature.workspace.data.repository

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.execution.domain.BuiltinLocalProotBackend
import com.aicode.feature.execution.domain.BuiltinRemoteSshBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.LinuxContainerEngine
import com.aicode.feature.execution.domain.RemoteSshConnection
import com.aicode.feature.execution.domain.RemoteSshEngine
import com.aicode.feature.terminal.domain.RemoteTerminalSessionManager
import com.aicode.feature.terminal.domain.TerminalSessionManager
import com.aicode.feature.workspace.domain.LocalFileAccess
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.RemoteSftpFileAccess
import com.aicode.feature.agent.di.BrowserBackendSwitchListener
import com.aicode.feature.agent.domain.repository.ChatSessionRepository
import com.aicode.feature.agent.domain.session.SessionUseCase
import com.aicode.core.plugin.LocalizedText
import com.aicode.core.workspace.model.BrowserWorkspaceState
import com.aicode.feature.plugin.domain.PluginExecutionBackendCapabilitiesRef
import com.aicode.feature.plugin.domain.PluginExecutionBackendDefinition
import com.aicode.feature.plugin.domain.PluginExecutionBackendHandlersRef
import com.aicode.feature.plugin.domain.PluginRuntime
import com.aicode.feature.plugin.runtime.BinaryResult
import com.aicode.feature.plugin.runtime.PluginExecutionBackendAdapter
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import com.aicode.feature.plugin.runtime.PluginWorkspaceRegistry
import com.aicode.feature.plugin.runtime.PluginWorkspaceSourceImpl
import com.aicode.feature.execution.domain.PathHomeResolver
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.workspace.domain.CredentialInjectSettings
import com.aicode.feature.workspace.domain.WorkspaceRemovalSettings
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceRepositoryTest {

    private lateinit var context: Context
    private lateinit var backendRegistry: ExecutionBackendRegistry
    private lateinit var pluginWorkspaceRegistry: PluginWorkspaceRegistry
    private lateinit var remoteSshConnection: RemoteSshConnection
    private lateinit var pathHomeResolver: PathHomeResolver
    private lateinit var sessionUseCase: SessionUseCase
    private lateinit var chatSessionRepository: ChatSessionRepository
    private lateinit var generalSettingsRepository: WorkspaceRemovalSettings
    private lateinit var credentialInjectSettings: CredentialInjectSettings
    private lateinit var browserState: BrowserWorkspaceState
    private lateinit var repoScope: CoroutineScope

    private val runtime = PluginRuntime(
        pluginId = "demo.cloud",
        type = "javascript",
        installDir = File("/tmp/demo"),
        entryFile = File("/tmp/demo/index.js"),
        command = listOf("node", "index.js"),
        resident = true
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        File(context.filesDir, "projects").deleteRecursively()
        remoteSshConnection = mockk(relaxed = true) {
            every { config } returns null
            every { isConnected() } returns false
        }
        browserState = BrowserWorkspaceState()
        val localBackend = BuiltinLocalProotBackend(mockk<LinuxContainerEngine>(relaxed = true), mockk<LocalFileAccess>(relaxed = true), mockk<TerminalSessionManager>(relaxed = true))
        val remoteBackend = BuiltinRemoteSshBackend(
            mockk<RemoteSshEngine>(relaxed = true),
            mockk<RemoteSftpFileAccess>(relaxed = true),
            mockk<RemoteTerminalSessionManager>(relaxed = true),
            remoteSshConnection
        )
        backendRegistry = ExecutionBackendRegistry(localBackend, remoteBackend, BrowserBackendSwitchListener(browserState))
        pluginWorkspaceRegistry = PluginWorkspaceRegistry()
        pathHomeResolver = mockk(relaxed = true) {
            every { expandHome(any()) } answers { firstArg() }
        }
        sessionUseCase = mockk(relaxed = true)
        chatSessionRepository = mockk(relaxed = true) {
            coEvery { hasConflictingWorkspaceOnPath(any(), any(), any()) } returns false
        }
        generalSettingsRepository = mockk(relaxed = true) {
            every { deleteExternalWorkspaceSessionsFlow } returns flowOf(false)
        }
        credentialInjectSettings = mockk(relaxed = true)
        repoScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        repoScope.cancel()
    }

    private fun createRepo(): WorkspaceRepository = WorkspaceRepositoryImpl(
        context = context,
        executionBackendRegistry = backendRegistry,
        browserWorkspaceState = browserState,
        pluginWorkspaceSource = PluginWorkspaceSourceImpl(pluginWorkspaceRegistry),
        remoteSshConnection = remoteSshConnection,
        pathHomeResolver = pathHomeResolver,
        sessionUseCase = sessionUseCase,
        chatSessionRepository = chatSessionRepository,
        generalSettingsRepository = generalSettingsRepository,
        credentialInjectSettings = credentialInjectSettings,
        worktreeManager = mockk(relaxed = true),
        scope = repoScope
    )

    private fun pluginDefinition(
        discovery: String,
        withCreateHandler: Boolean = true,
        withListHandler: Boolean = discovery != "register"
    ) = PluginExecutionBackendDefinition(
        pluginId = "demo.cloud",
        localId = "sandbox",
        name = LocalizedText.single("Cloud Sandbox"),
        description = LocalizedText.single("Cloud Sandbox"),
        capabilities = PluginExecutionBackendCapabilitiesRef(
            filesystem = true,
            command = true,
            terminal = true,
            isRemoteEnvironment = true,
            workspaceDiscovery = discovery,
            projectConfigLocation = "app_private_dir"
        ),
        handlers = PluginExecutionBackendHandlersRef(
            fs = "backend.fs",
            exec = "backend.exec",
            workspaceList = if (withListHandler) "backend.wsList" else null,
            workspaceCreate = if (withCreateHandler) "backend.wsCreate" else null,
            workspaceDelete = "backend.wsDelete",
            workspaceSelect = "backend.wsSelect"
        ),
        runtime = runtime,
        pluginVersion = "1.0.0"
    )

    private fun workspacesResult(vararg items: Pair<String, String>): BinaryResult = BinaryResult(
        meta = buildJsonObject {
            put("workspaces", buildJsonArray {
                items.forEach { (id, name) ->
                    add(buildJsonObject {
                        put("id", id)
                        put("name", name)
                        put("path", "/remote/$id")
                    })
                }
            })
        }
    )

    @Test
    fun initializeAlreadyReady_reusesCurrentWorkspaceSnapshot() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        val repo = createRepo()

        repo.initialize()
        val initializedWorkspaces = repo.workspaces.value
        val initializedCurrent = repo.current.value
        assertTrue(initializedWorkspaces.isNotEmpty())

        File(projects, "added-later").mkdirs()

        repo.initialize()
        assertEquals(initializedWorkspaces, repo.workspaces.value)
        assertEquals(initializedCurrent, repo.current.value)
        assertTrue(repo.isInitializedForActiveBackend())
    }

    @Test
    fun selectWorkspace_waitsForBrowserOperationBeforeClearingTabsAndPublishingRef() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "beta").mkdirs()
        val repo = createRepo()
        val browser = browserState
        repo.initialize()
        val first = checkNotNull(repo.current.value)
        val second = repo.workspaces.value.single { it.ref != first.ref }
        val oldToken = checkNotNull(repo.bindBrowserWorkspace(first.ref))
        val entered = CompletableDeferred<Unit>()
        val cancelling = CompletableDeferred<Unit>()
        val allowCleanup = CompletableDeferred<Unit>()
        val cleared = CompletableDeferred<Unit>()
        browser.registerTabCleanup { cleared.complete(Unit) }
        val operation = async {
            browser.withOperation(oldToken) {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelling.complete(Unit)
                    withContext(NonCancellable) { allowCleanup.await() }
                }
            }
        }
        entered.await()
        val change = async { repo.selectWorkspace(second.ref) }
        try {
            cancelling.await()
            assertNull(repo.bindBrowserWorkspace(first.ref))
            assertNull(repo.bindBrowserWorkspace(second.ref))
            assertEquals(first.ref, repo.current.value?.ref)
            assertFalse(cleared.isCompleted)
        } finally {
            allowCleanup.complete(Unit)
        }
        change.await()
        operation.join()
        assertTrue(cleared.isCompleted)
        assertEquals(second.ref, repo.current.value?.ref)
        assertNotNull(repo.bindBrowserWorkspace(second.ref))

        repo.selectWorkspace(first.ref)
        assertNotEquals(oldToken, repo.bindBrowserWorkspace(first.ref))
        assertFalse(browser.isCurrent(oldToken))
    }

    @Test
    fun initialize_registerModeEmptyList_doesNotCreateLocalFallbackAndReactsToPush() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        val adapter = PluginExecutionBackendAdapter(pluginDefinition("register"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)
        val cleared = CompletableDeferred<Unit>()
        browserState.registerTabCleanup { cleared.complete(Unit) }
        repoScope.cancel()
        repoScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))

        val repo = createRepo()
        repo.initialize()

        assertTrue(cleared.isCompleted)
        assertNotNull(repo.bindBrowserWorkspace(null))
        assertTrue(repo.workspaces.value.isEmpty())
        assertNull(repo.current.value)
        val projectsDir = File(context.filesDir, "projects")
        assertTrue(projectsDir.listFiles().isNullOrEmpty())

        val pushed = Workspace(
            name = "alpha",
            path = "/sandbox/alpha",
            type = WorkspaceType.REMOTE,
            id = "ws-alpha",
            backendId = adapter.id
        )
        pluginWorkspaceRegistry.set(adapter.id, listOf(pushed))

        // 回调链里有 DataStore 读（restoreTargetWorkspace），不在虚拟时钟上；
        // 用真实调度器等待，否则 withTimeout 会在 IO 完成前即刻到期。
        withContext(Dispatchers.Default) {
            withTimeout(5_000) {
                repo.current.first { it == pushed }
            }
        }
        assertEquals(listOf(pushed), repo.workspaces.value)
        assertEquals(pushed, repo.current.value)
        coVerify(exactly = 1) {
            runtimeManager.invokeBinary(
                pluginId = "demo.cloud",
                version = "1.0.0",
                runtime = runtime,
                handler = "backend.wsSelect",
                args = match { it["workspaceId"]?.toString()?.contains("ws-alpha") == true },
                payload = any(),
                method = any(),
                timeoutMs = any()
            )
        }
    }

    @Test
    fun registerMode_removalFallsBackToNextAvailableWorkspace() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        val adapter = PluginExecutionBackendAdapter(pluginDefinition("register"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)

        val ws1 = Workspace(name = "one", path = "/s/1", type = WorkspaceType.REMOTE, id = "id-1", backendId = adapter.id)
        val ws2 = Workspace(name = "two", path = "/s/2", type = WorkspaceType.REMOTE, id = "id-2", backendId = adapter.id)
        pluginWorkspaceRegistry.set(adapter.id, listOf(ws1, ws2))

        val repo = createRepo()
        repo.initialize()
        assertEquals(ws1, repo.current.value)
        val originalBrowser = checkNotNull(repo.bindBrowserWorkspace(ws1.ref))

        pluginWorkspaceRegistry.remove(adapter.id, listOf("id-1"))

        withContext(Dispatchers.Default) {
            withTimeout(5_000) { repo.current.first { it == ws2 } }
        }
        assertEquals(listOf(ws2), repo.workspaces.value)
        assertEquals(ws2, repo.current.value)
        assertFalse(browserState.isCurrent(originalBrowser))
        assertNotNull(repo.bindBrowserWorkspace(ws2.ref))
    }

    @Test
    fun scanMode_pluginBackendCallsListAndCreateFallbackWhenEmpty() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        var listed = false
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsList", any(), any(), any(), any())
        } answers {
            if (!listed) {
                BinaryResult(meta = buildJsonObject { put("workspaces", JsonArray(emptyList())) })
            } else {
                workspacesResult("ws-default" to "default")
            }
        }
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsCreate", any(), any(), any(), any())
        } answers {
            listed = true
            BinaryResult(meta = buildJsonObject {
                put("workspace", buildJsonObject {
                    put("id", "ws-default")
                    put("name", "default")
                    put("path", "/remote/ws-default")
                })
            })
        }

        val adapter = PluginExecutionBackendAdapter(pluginDefinition("scan"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)

        val repo = createRepo()
        repo.initialize()

        assertEquals(1, repo.workspaces.value.size)
        assertEquals("ws-default", repo.current.value?.id)
        assertEquals("/remote/ws-default", repo.currentPath())
    }

    @Test
    fun hybridMode_mergesScannedAndRegisteredWithRegisteredPriority() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsList", any(), any(), any(), any())
        } returns workspacesResult("ws-1" to "scanned-one", "ws-2" to "scanned-two")

        val adapter = PluginExecutionBackendAdapter(pluginDefinition("hybrid"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)

        val registeredOverride = Workspace(
            name = "registered-one",
            path = "/custom/ws-1",
            type = WorkspaceType.REMOTE,
            id = "ws-1",
            backendId = adapter.id
        )
        val registeredExtra = Workspace(
            name = "registered-three",
            path = "/custom/ws-3",
            type = WorkspaceType.REMOTE,
            id = "ws-3",
            backendId = adapter.id
        )
        pluginWorkspaceRegistry.set(adapter.id, listOf(registeredOverride, registeredExtra))

        val repo = createRepo()
        repo.initialize()

        assertEquals(listOf("ws-1", "ws-2", "ws-3"), repo.workspaces.value.map { it.id })
        assertEquals("registered-one", repo.workspaces.value.first().name)
    }

    @Test
    fun selectCreateAndDelete_dispatchToPluginBackendAndPersistByInstanceId() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsCreate", any(), any(), any(), any())
        } returns BinaryResult(meta = buildJsonObject {
            put("workspace", buildJsonObject {
                put("id", "ws-new")
                put("name", "my-app")
                put("path", "/sandbox/my-app")
            })
        })
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsDelete", any(), any(), any(), any())
        } returns BinaryResult(meta = buildJsonObject { put("ok", true) })

        val adapter = PluginExecutionBackendAdapter(pluginDefinition("register"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)

        val initialWs = Workspace(name = "first", path = "/sandbox/first", type = WorkspaceType.REMOTE, id = "ws-first", backendId = adapter.id)
        pluginWorkspaceRegistry.set(adapter.id, listOf(initialWs))

        val repo = createRepo()
        repo.initialize()
        assertEquals("ws-first", repo.current.value?.id)

        val created = repo.createWorkspace("my-app")
        assertNotNull(created)
        assertEquals("ws-new", created?.id)
        assertTrue(repo.workspaces.value.any { it.id == "ws-new" })

        repo.selectWorkspace(checkNotNull(created).ref)
        assertEquals("ws-new", repo.current.value?.id)

        // 切换回本地后重新初始化，各自选中互不覆盖
        backendRegistry.setActiveBackend(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
        repo.initialize()
        assertEquals("default", repo.current.value?.name)

        backendRegistry.setActiveBackend(adapter.id)
        repo.initialize()
        assertEquals("ws-new", repo.current.value?.id)

        repo.deleteWorkspace(checkNotNull(created).ref)
        assertFalse(repo.workspaces.value.any { it.id == "ws-new" })
        assertEquals("ws-first", repo.current.value?.id)
        coVerify { sessionUseCase.deleteSessionsByWorkspace(checkNotNull(created).ref) }
        coVerify { sessionUseCase.deleteSessionsByWorkspace(checkNotNull(created).path) }
    }

    @Test
    fun sameNameSelectsByRefAndInvalidOrProtectedTargetsDoNotDelete() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        val adapter = PluginExecutionBackendAdapter(pluginDefinition("register"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)
        val first = Workspace(name = "same", path = "/same/path", id = "id-1", backendId = adapter.id)
        val protected = first.copy(id = "id-2", canDelete = false)
        pluginWorkspaceRegistry.set(adapter.id, listOf(first, protected))
        val repo = createRepo()
        repo.initialize()

        repo.selectWorkspace(protected.ref)
        assertEquals(protected.ref, repo.current.value?.ref)
        repo.selectWorkspace(WorkspaceRef("wrong-instance", "id-1"))
        assertEquals(protected.ref, repo.current.value?.ref)
        repo.selectWorkspace(first.ref)
        assertEquals(first.ref, repo.current.value?.ref)

        repo.deleteWorkspace(WorkspaceRef("wrong-instance", "id-1"))
        repo.deleteWorkspace(first.ref.copy(backendInstanceId = "another-instance"))
        repo.deleteWorkspace(protected.ref)
        assertEquals(listOf(first.ref, protected.ref), repo.workspaces.value.map { it.ref })
        coVerify(exactly = 0) {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsDelete", any(), any(), any(), any())
        }
        coVerify(exactly = 0) { sessionUseCase.deleteSessionsByWorkspace(any<WorkspaceRef>()) }
        coVerify(exactly = 0) { sessionUseCase.deleteSessionsByWorkspace(any<String>()) }
    }

    @Test
    fun lateScanAfterBackendSwitchCannotOverwriteCurrentOrWorkspaces() = runTest {
        val runtimeManager = mockk<PluginRuntimeManager>(relaxed = true)
        val scanStarted = CompletableDeferred<Unit>()
        val scanResult = CompletableDeferred<BinaryResult>()
        coEvery {
            runtimeManager.invokeBinary("demo.cloud", "1.0.0", runtime, "backend.wsList", any(), any(), any(), any())
        } coAnswers {
            scanStarted.complete(Unit)
            scanResult.await()
        }
        val adapter = PluginExecutionBackendAdapter(pluginDefinition("scan"), runtimeManager)
        backendRegistry.register(adapter)
        backendRegistry.setActiveBackend(adapter.id)
        val repo = createRepo()
        val stale = async { runCatching { repo.initialize() } }
        try {
            scanStarted.await()
            backendRegistry.setActiveBackend(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
            repo.initialize()
            val selected = checkNotNull(repo.current.value)
            scanResult.complete(workspacesResult("stale" to "stale"))
            assertTrue(stale.await().isFailure)
            assertEquals(selected, repo.current.value)
            assertEquals(listOf(selected), repo.workspaces.value)
        } finally {
            scanResult.cancel()
        }
    }

    @Test
    fun builtinWorkspaceIdsAreStableWithinAnInstanceAndSeparatedAcrossProfiles() = runTest {
        val repo = createRepo()
        repo.initialize()
        val first = checkNotNull(repo.current.value)
        val browser = checkNotNull(repo.bindBrowserWorkspace(first.ref))
        repo.refreshAvailability()
        assertEquals(first.ref, repo.current.value?.ref)
        assertSame(browser, repo.bindBrowserWorkspace(first.ref))
        backendRegistry.refreshBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID)
        repo.initialize()
        assertSame(browser, repo.bindBrowserWorkspace(first.ref))

        backendRegistry.updateBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID, "another-profile")
        repo.initialize()
        val second = checkNotNull(repo.current.value)
        assertEquals(first.path, second.path)
        assertNotEquals(first.ref, second.ref)
        assertFalse(browserState.isCurrent(browser))
        assertNotNull(repo.bindBrowserWorkspace(second.ref))
        assertNotEquals(second.path, second.id)
        repo.deleteWorkspace(first.ref)
        assertTrue(File(second.path).isDirectory)
    }

    @Test
    fun sidebarPreferences_areScopedByBackendInstanceAndRestoredAfterRecreate() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "beta").mkdirs()
        val identity = "sidebar-a-${UUID.randomUUID()}"
        backendRegistry.updateBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID, identity)

        val repo = createRepo()
        repo.initialize()
        val instanceA = repo.workspaces.value.first().instanceId
        val alpha = repo.workspaces.value.first { it.name == "alpha" }
        val beta = repo.workspaces.value.first { it.name == "beta" }
        val currentBefore = repo.current.value
        val workspacesBefore = repo.workspaces.value

        repo.setWorkspacesCollapsed(listOf(alpha.ref, beta.ref, WorkspaceRef("another-backend", "foreign")), true)
        repo.setWorkspaceOrder(listOf(beta.ref, alpha.ref, beta.ref))
        assertTrue(repo.renameWorkspace(alpha.ref, "Alpha Team"))

        val preferencesA = repo.sidebarPreferences.value
        assertEquals(instanceA, preferencesA.backendInstanceId)
        assertEquals(listOf(beta.id, alpha.id), preferencesA.order)
        assertEquals("Alpha Team", preferencesA.alias(alpha.ref))
        assertEquals(setOf(alpha.id, beta.id), preferencesA.collapsed)
        assertNull(preferencesA.alias(alpha.ref.copy(backendInstanceId = "other-instance")))
        assertFalse(preferencesA.isCollapsed(alpha.ref.copy(backendInstanceId = "other-instance")))
        assertEquals(workspacesBefore, repo.workspaces.value)
        assertEquals(currentBefore, repo.current.value)

        repo.refreshAvailability()
        assertEquals(preferencesA, repo.sidebarPreferences.value)

        val recreated = createRepo()
        recreated.initialize()
        assertEquals(preferencesA, recreated.sidebarPreferences.value)

        backendRegistry.updateBuiltinInstance(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            "sidebar-b-${UUID.randomUUID()}"
        )
        recreated.initialize()
        val instanceB = recreated.workspaces.value.first().instanceId
        assertNotEquals(instanceA, instanceB)
        val preferencesB = recreated.sidebarPreferences.value
        assertEquals(instanceB, preferencesB.backendInstanceId)
        assertTrue(preferencesB.order.isEmpty())
        assertNull(preferencesB.alias(alpha.ref))
        assertFalse(preferencesB.isCollapsed(alpha.ref))

        backendRegistry.updateBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID, identity)
        recreated.initialize()
        assertEquals(preferencesA, recreated.sidebarPreferences.value)
    }

    @Test
    fun renameAndCollapse_keepWorkspaceIdentityAndValidateDisplayNames() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "beta").mkdirs()
        backendRegistry.updateBuiltinInstance(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            "sidebar-rename-${UUID.randomUUID()}"
        )

        val repo = createRepo()
        repo.initialize()
        val alpha = repo.workspaces.value.first { it.name == "alpha" }
        val beta = repo.workspaces.value.first { it.name == "beta" }
        val workspacesBefore = repo.workspaces.value
        val currentBefore = repo.current.value

        assertTrue(repo.renameWorkspace(alpha.ref, "  Alpha Team  "))
        assertEquals("Alpha Team", repo.sidebarPreferences.value.alias(alpha.ref))
        assertFalse(repo.renameWorkspace(alpha.ref, "BETA"))
        assertFalse(repo.renameWorkspace(alpha.ref, "beta"))
        assertFalse(repo.renameWorkspace(alpha.ref, "   "))
        assertFalse(repo.renameWorkspace(WorkspaceRef(alpha.ref.backendInstanceId, "missing"), "X"))
        assertFalse(repo.renameWorkspace(WorkspaceRef("other-${UUID.randomUUID()}", alpha.id), "X"))
        assertFalse(repo.renameWorkspace(beta.ref, "alpha team"))
        assertNull(repo.sidebarPreferences.value.alias(beta.ref))
        assertEquals("Alpha Team", repo.sidebarPreferences.value.alias(alpha.ref))

        repo.setWorkspacesCollapsed(listOf(alpha.ref), true)
        assertTrue(repo.sidebarPreferences.value.isCollapsed(alpha.ref))
        repo.setWorkspacesCollapsed(listOf(alpha.ref), false)
        assertFalse(repo.sidebarPreferences.value.isCollapsed(alpha.ref))

        assertEquals(workspacesBefore, repo.workspaces.value)
        assertEquals(currentBefore, repo.current.value)
        assertEquals(alpha.path, repo.workspaces.value.first { it.ref == alpha.ref }.path)

        assertTrue(repo.renameWorkspace(alpha.ref, " alpha "))
        assertNull(repo.sidebarPreferences.value.alias(alpha.ref))
        assertEquals(workspacesBefore, repo.workspaces.value)
    }

    @Test
    fun setWorkspaceOrder_dedupesAndOrderedRefsAppendNewWorkspacesAfterManualOrder() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "gamma").mkdirs()
        backendRegistry.updateBuiltinInstance(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            "sidebar-order-${UUID.randomUUID()}"
        )

        val repo = createRepo()
        repo.initialize()
        val alpha = repo.workspaces.value.first { it.name == "alpha" }
        val gamma = repo.workspaces.value.first { it.name == "gamma" }
        assertTrue(repo.sidebarPreferences.value.order.isEmpty())

        repo.setWorkspaceOrder(listOf(gamma.ref, alpha.ref, gamma.ref))
        assertEquals(listOf(gamma.id, alpha.id), repo.sidebarPreferences.value.order)

        val beta = checkNotNull(repo.createWorkspace("beta"))
        assertEquals(listOf(gamma.id, alpha.id), repo.sidebarPreferences.value.order)
        assertEquals(
            listOf(gamma.ref, alpha.ref, beta.ref),
            repo.sidebarPreferences.value.orderedRefs(repo.workspaces.value.map { it.ref })
        )
    }

    @Test
    fun setWorkspaceOrder_keepsOfflineIdsAndWritesToOwningInstance() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "gamma").mkdirs()
        backendRegistry.updateBuiltinInstance(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            "sidebar-offline-${UUID.randomUUID()}"
        )

        val repo = createRepo()
        repo.initialize()
        val alpha = repo.workspaces.value.first { it.name == "alpha" }
        val gamma = repo.workspaces.value.first { it.name == "gamma" }
        repo.setWorkspaceOrder(listOf(gamma.ref, alpha.ref))

        val offline = WorkspaceRef(alpha.ref.backendInstanceId, "offline-id")
        repo.setWorkspaceOrder(listOf(alpha.ref, offline, gamma.ref))
        assertEquals(
            listOf(alpha.id, offline.workspaceId, gamma.id),
            repo.sidebarPreferences.value.order
        )

        repo.refreshAvailability()
        assertEquals(
            listOf(alpha.id, offline.workspaceId, gamma.id),
            repo.sidebarPreferences.value.order
        )

        val before = repo.sidebarPreferences.value
        repo.setWorkspaceOrder(listOf(WorkspaceRef("other-${UUID.randomUUID()}", "other-id")))
        assertEquals(before, repo.sidebarPreferences.value)
    }

    @Test
    fun setWorkspaceOrder_keepsStaleRefsInTheirOwningInstance() = runTest {
        val projects = File(context.filesDir, "projects").apply { mkdirs() }
        File(projects, "alpha").mkdirs()
        File(projects, "gamma").mkdirs()
        val identity = "sidebar-owner-${UUID.randomUUID()}"
        backendRegistry.updateBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID, identity)

        val repo = createRepo()
        repo.initialize()
        val alpha = repo.workspaces.value.first { it.name == "alpha" }
        val gamma = repo.workspaces.value.first { it.name == "gamma" }
        repo.setWorkspaceOrder(listOf(gamma.ref, alpha.ref))
        assertEquals(listOf(gamma.id, alpha.id), repo.sidebarPreferences.value.order)

        backendRegistry.updateBuiltinInstance(
            ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            "sidebar-other-${UUID.randomUUID()}"
        )
        repo.initialize()
        val otherInstancePreferences = repo.sidebarPreferences.value
        repo.setWorkspaceOrder(listOf(alpha.ref, gamma.ref))
        assertEquals(otherInstancePreferences, repo.sidebarPreferences.value)

        backendRegistry.updateBuiltinInstance(ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID, identity)
        repo.initialize()
        assertEquals(listOf(alpha.id, gamma.id), repo.sidebarPreferences.value.order)
    }
}
