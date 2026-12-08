package com.aicode.feature.editor.domain.lsp

import com.aicode.feature.agent.domain.container.BackendCapabilities
import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.container.CommandEngine
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.data.lsp.LanguageServerInstallResult
import com.aicode.feature.editor.data.lsp.LspChoiceRepository
import com.aicode.feature.editor.data.lsp.LspLocalRuntime
import com.aicode.feature.editor.data.lsp.LspRuntimeException
import com.aicode.feature.editor.data.lsp.LspRuntimeFailure
import com.aicode.feature.editor.data.lsp.LspServerChoice
import com.aicode.feature.plugin.domain.LspPluginRegistry
import com.aicode.feature.plugin.overlay.AppForegroundMonitor
import com.aicode.feature.settings.data.repository.ContainerSettingsRepository
import com.aicode.feature.terminal.domain.TerminalSessionProvider
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class LspDocumentSessionTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private class FakeBackend(
        override val id: String = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
        override val instanceId: String = "backend-instance",
        private val environmentKey: String = "environment"
    ) : ExecutionBackend {
        override val displayName: String = "test"
        override val capabilities: BackendCapabilities = BackendCapabilities(
            filesystem = true,
            command = true,
            terminal = true,
            isRemoteEnvironment = false
        )

        override fun environmentDescription(): String = "test"
        override fun environmentCacheKey(): String = environmentKey
        override fun workspaceRootDisplay(workspacePath: String): String = "~/workspace"
        override fun projectConfigKey(workspacePath: String): String = "test"
        override val commandEngine: CommandEngine = mockk(relaxed = true)
        override val fileAccess: FileAccessProvider = mockk(relaxed = true)
        override val terminalSessionProvider: TerminalSessionProvider? get() = null
    }

    private fun pluginSpec(
        id: String = "demo.pyright",
        revision: String = "rev-2",
        command: List<String> = listOf("pyright-langserver", "--stdio"),
        install: List<String>? = null
    ) = LspServerSpec(
        id = id,
        name = "Pyright",
        languageId = "python",
        extensions = setOf("py"),
        command = command,
        pluginRevision = revision,
        install = install
    )

    private class Harness(
        val session: LspDocumentSessionImpl,
        val client: LspClient,
        val host: LspProcessHost,
        val workspace: Workspace,
        val document: LspWorkspaceUris.LocalDocument,
        val runtime: LspLocalRuntime,
        val plugins: LspPluginRegistry,
        val choices: LspChoiceRepository,
        val foreground: AppForegroundMonitor,
        val foregroundFlow: MutableStateFlow<Boolean>,
        val startCount: AtomicInteger,
        val installCompleted: AtomicBoolean
    )

    private suspend fun TestScope.harness(
        fileName: String = "a.py",
        initialText: String = "x = 1",
        pluginServers: List<LspServerSpec> = listOf(pluginSpec()),
        storedChoice: LspServerChoice? = null,
        foreground: Boolean = true,
        respondDefinition: List<LspLocation> = emptyList(),
        clientCalls: MutableList<String>? = null,
        failStartUntilInstall: Boolean = false
    ): Harness {
        val workspaceRoot = temporary.newFolder("workspace-${fileName.replace('.', '-')}")
        File(workspaceRoot, fileName).apply {
            parentFile.mkdirs()
            writeText(initialText)
        }
        val document = requireNotNull(
            LspWorkspaceUris.resolveLocalDocument(workspaceRoot.absolutePath, "~/workspace/$fileName")
        )
        val backend = FakeBackend()
        val workspace = Workspace(
            name = "test",
            path = workspaceRoot.absolutePath,
            id = "workspace-id",
            backendId = backend.id,
            instanceId = backend.instanceId
        )
        val binding = BackendExecutionBinding(backend, workspace)
        val backendRegistry = mockk<ExecutionBackendRegistry>(relaxed = true)
        every { backendRegistry.currentBackend() } returns backend
        every { backendRegistry.activeBackend } returns MutableStateFlow<ExecutionBackend>(backend)

        val workspaceFlow = MutableStateFlow<Workspace?>(workspace)
        val workspaces = mockk<WorkspaceRepository>(relaxed = true)
        every { workspaces.current } returns workspaceFlow

        val runtime = mockk<LspLocalRuntime>(relaxed = true)
        every { runtime.supports(any()) } returns true
        every { runtime.isReady(any()) } returns true
        every { runtime.canPrepare(any()) } returns false
        every { runtime.maintenanceGeneration } returns MutableStateFlow(0L)

        val plugins = mockk<LspPluginRegistry>(relaxed = true)
        every { plugins.servers } returns flowOf(pluginServers)
        every { plugins.isCurrent(any()) } returns true

        val choices = mockk<LspChoiceRepository>(relaxed = true)
        val effectiveChoice = storedChoice ?: pluginServers.firstOrNull()?.let { spec ->
            LspServerChoice(
                backendInstanceId = binding.instanceId,
                workspaceId = workspace.id,
                languageId = spec.languageId,
                serverId = spec.id,
                pluginRevision = spec.pluginRevision
            )
        }
        val choiceState = MutableStateFlow(effectiveChoice)
        coEvery { choices.choiceFor(any(), any()) } answers { choiceState.value }
        coEvery { choices.saveChoice(any(), any(), any()) } coAnswers {
            val ref = arg<WorkspaceRef>(0)
            val language = arg<String>(1)
            val spec = arg<LspServerSpec>(2)
            choiceState.value = LspServerChoice(
                backendInstanceId = ref.backendInstanceId,
                workspaceId = ref.workspaceId,
                languageId = language,
                serverId = spec.id,
                pluginRevision = spec.pluginRevision
            )
        }

        val editorSettings = mockk<EditorSettingsRepository>(relaxed = true)
        every { editorSettings.settingsFlow } returns flowOf(EditorSettings(lspEnabled = true, loaded = true))

        val containerSettings = mockk<ContainerSettingsRepository>(relaxed = true)
        every { containerSettings.activeProfileFlow } returns flowOf(ContainerProfile.BUILTIN_ALPINE)

        val foregroundMonitor = mockk<AppForegroundMonitor>(relaxed = true)
        val foregroundFlow = MutableStateFlow(foreground)
        every { foregroundMonitor.isForeground } returns foregroundFlow
        every { foregroundMonitor.current() } answers { foregroundFlow.value }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val hostScope = CoroutineScope(SupervisorJob() + dispatcher)
        val host = LspProcessHost(hostScope)

        val client = fakeClient(respondDefinition, clientCalls)
        val startCount = AtomicInteger(0)
        val installCompleted = AtomicBoolean(!failStartUntilInstall)
        val context = LspSessionContext(
            binding = binding,
            workspace = workspace,
            backends = backendRegistry,
            workspaces = workspaces,
            runtime = runtime,
            plugins = plugins,
            choices = choices,
            editorSettings = editorSettings,
            containerSettings = containerSettings,
            foreground = foregroundMonitor,
            processHost = host,
            startClient = { _, _, _ ->
                if (!installCompleted.get()) {
                    throw LspRuntimeException(LspRuntimeFailure.MISSING_COMMAND)
                }
                startCount.incrementAndGet()
                client
            },
            dispatcher = dispatcher
        )
        val session = LspDocumentSessionImpl(
            context = context,
            initialText = initialText,
            ownerId = 1L,
            document = document,
            initialStatus = LspStatus.STARTING,
            onClosed = {}
        )
        session.startSession()
        return Harness(
            session = session,
            client = client,
            host = host,
            workspace = workspace,
            document = document,
            runtime = runtime,
            plugins = plugins,
            choices = choices,
            foreground = foregroundMonitor,
            foregroundFlow = foregroundFlow,
            startCount = startCount,
            installCompleted = installCompleted
        )
    }

    private fun fakeClient(
        definition: List<LspLocation>,
        calls: MutableList<String>?
    ): LspClient {
        val client = mockk<LspClient>(relaxed = true)
        every { client.terminated } returns CompletableDeferred<Unit>()
        every { client.diagnostics } returns MutableSharedFlow<LspDiagnostics>(extraBufferCapacity = 16)
        every { client.diagnosticRefresh } returns MutableStateFlow(0L)
        every { client.capabilities } returns LspCapabilities(
            completion = true,
            hover = true,
            definition = true,
            pullDiagnostics = true,
            completionTriggers = setOf(".")
        )
        coEvery { client.open(any(), any(), any()) } returns 1
        coEvery { client.change(any(), any()) } coAnswers {
            calls?.add("change:${arg<String>(1)}")
            2
        }
        coEvery { client.save(any(), any()) } coAnswers {
            calls?.add("save:${arg<String>(1)}")
        }
        coEvery { client.closeDocument(any()) } coAnswers {
            calls?.add("close:${arg<String>(0)}")
        }
        coEvery { client.stop() } returns Unit
        coEvery { client.complete(any(), any(), any()) } returns emptyList()
        coEvery { client.hover(any(), any()) } returns "hover"
        coEvery { client.definition(any(), any()) } returns definition
        coEvery { client.pullDiagnostics(any()) } returns emptyList()
        return client
    }

    private fun TestScope.ready(harness: Harness) {
        advanceUntilIdle()
        assertEquals(LspStatus.READY, harness.session.state.value.status)
    }

    @Test
    fun startsReadyWithFixedWorkspaceUriAndCapabilities() = runTest {
        val harness = harness()
        ready(harness)

        assertEquals(pluginSpec(), harness.session.state.value.server)
        assertEquals("file:///root/workspace/a.py", harness.document.serverUri)
        coVerify(exactly = 1) {
            harness.client.open("file:///root/workspace/a.py", "python", "x = 1")
        }
        assertEquals(1, harness.startCount.get())
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun missingCommandOffersInstallAndStartsAfterSuccess() = runTest {
        val spec = pluginSpec(install = listOf("npm", "install", "-g", "pyright"))
        val harness = harness(pluginServers = listOf(spec), failStartUntilInstall = true)
        advanceUntilIdle()

        assertEquals(LspStatus.MISSING_COMMAND, harness.session.state.value.status)
        assertTrue(harness.session.state.value.canInstallServer)

        coEvery { harness.runtime.installServer(any(), any()) } answers {
            harness.installCompleted.set(true)
            LanguageServerInstallResult(true)
        }
        harness.session.install()
        advanceUntilIdle()

        assertEquals(LspStatus.READY, harness.session.state.value.status)
        assertEquals(1, harness.startCount.get())
        coVerify(exactly = 1) { harness.runtime.installServer(any(), spec) }
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun failedInstallStaysOnMissingCommandWithRetryHint() = runTest {
        val spec = pluginSpec(install = listOf("go", "install", "golang.org/x/tools/gopls@latest"))
        val harness = harness(pluginServers = listOf(spec), failStartUntilInstall = true)
        advanceUntilIdle()

        coEvery { harness.runtime.installServer(any(), any()) } returns
            LanguageServerInstallResult(false, "安装失败（退出码 1）")
        harness.session.install()
        advanceUntilIdle()

        val state = harness.session.state.value
        assertEquals(LspStatus.MISSING_COMMAND, state.status)
        assertTrue(state.canInstallServer)
        assertTrue(state.installServerFailed)
        assertEquals(0, harness.startCount.get())
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun staleCompletionIsDiscardedWhenRevisionChangesWhileWaiting() = runTest {
        val reply = CompletableDeferred<List<LspCompletion>>()
        val harness = harness()
        ready(harness)
        harness.session.changed(1)
        harness.session.sync("x = 1", 1)
        advanceUntilIdle()
        coEvery { harness.client.complete(any(), any(), any()) } coAnswers { reply.await() }
        var result: List<LspCompletion>? = null
        val job = launch { result = harness.session.completion("x = 1", 1, LspPosition(0, 0)) }
        runCurrent()

        harness.session.changed(2)
        reply.complete(listOf(LspCompletion("x", null, null, null, emptyList(), null)))
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertEquals(emptyList<LspCompletion>(), result)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun olderSavedSnapshotDoesNotOverwriteNewerUnsavedRevision() = runTest {
        val calls = mutableListOf<String>()
        val harness = harness(clientCalls = calls)
        ready(harness)
        harness.session.changed(1)
        harness.session.sync("old", 1)
        advanceUntilIdle()
        harness.session.changed(2)

        calls.clear()
        harness.session.saved("old", 1)
        advanceUntilIdle()

        assertEquals(listOf("save:old"), calls)
        // revision 2 仍未同步；用旧 revision 发请求必须被拒绝，而不是把 saved 的 1 当成最新。
        coEvery { harness.client.complete(any(), any(), any()) } returns listOf(
            LspCompletion("stale", null, null, null, emptyList(), null)
        )
        assertEquals(emptyList<LspCompletion>(), harness.session.completion("old", 1, LspPosition(0, 0)))
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun oversizedSaveIsNotSentAndEntersTooLarge() = runTest {
        val harness = harness()
        ready(harness)
        harness.session.saved("x".repeat((LspWorkspaceUris.MAX_FILE_BYTES + 1).toInt()), 2L)
        advanceUntilIdle()

        assertEquals(LspStatus.TOO_LARGE, harness.session.state.value.status)
        coVerify(exactly = 0) { harness.client.save(any(), any()) }
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun pluginRevisionChangeDoesNotAutoAuthorizeThirdPartyServer() = runTest {
        val choice = LspServerChoice(
            backendInstanceId = "backend-instance",
            workspaceId = "workspace-id",
            languageId = "python",
            serverId = "demo.pyright",
            pluginRevision = "rev-1"
        )
        val harness = harness(
            pluginServers = listOf(pluginSpec(revision = "rev-2")),
            storedChoice = choice
        )
        advanceUntilIdle()

        assertEquals(LspStatus.CHOOSE_SERVER, harness.session.state.value.status)
        assertEquals(0, harness.startCount.get())
        assertEquals("demo.pyright", harness.session.state.value.candidates.single().id)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun currentPluginChoiceStartsButRevocationBlocksSavedSync() = runTest {
        val spec = pluginSpec()
        val choice = LspServerChoice(
            backendInstanceId = "backend-instance",
            workspaceId = "workspace-id",
            languageId = "python",
            serverId = spec.id,
            pluginRevision = spec.pluginRevision
        )
        val calls = mutableListOf<String>()
        val harness = harness(
            pluginServers = listOf(spec),
            storedChoice = choice,
            clientCalls = calls
        )
        ready(harness)
        assertEquals(spec.id, harness.session.state.value.server?.id)

        every { harness.plugins.isCurrent(any()) } returns false
        calls.clear()
        harness.session.saved("x = 1", 1)
        advanceUntilIdle()

        assertTrue(calls.none { it.startsWith("save:") })
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun definitionReturnsOnlyWorkspaceLocalNavigationTargets() = runTest {
        val inside = "file:///root/workspace/b.py"
        val harness = harness(
            fileName = "a.py",
            respondDefinition = listOf(
                LspLocation(inside, LspRange(LspPosition(2, 3), LspPosition(2, 4))),
                LspLocation("file:///etc/passwd", LspRange(LspPosition(0, 0), LspPosition(0, 1))),
                LspLocation("file://host/root/workspace/a.py", LspRange(LspPosition(0, 0), LspPosition(0, 1)))
            )
        )
        File(harness.workspace.path, "b.py").writeText("y = 2")
        ready(harness)
        harness.session.changed(1)
        harness.session.sync("x = 1", 1)
        advanceUntilIdle()

        val targets = harness.session.definition("x = 1", 1, LspPosition(0, 0))
        assertEquals(1, targets.size)
        assertEquals("~/workspace/b.py", targets.single().path)
        assertEquals(LspPosition(2, 3), targets.single().position)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun diagnosticsFromOldVersionOrUnsyncedRevisionAreIgnored() = runTest {
        val harness = harness()
        ready(harness)
        harness.session.changed(1)
        harness.session.sync("x = 1", 1)
        advanceUntilIdle()
        val diagnosticsFlow = harness.client.diagnostics as MutableSharedFlow<LspDiagnostics>
        val diagnostic = LspDiagnostic(
            range = LspRange(LspPosition(0, 0), LspPosition(0, 1)),
            severity = 1,
            message = "bad"
        )

        diagnosticsFlow.tryEmit(LspDiagnostics(harness.document.serverUri, version = 1, items = listOf(diagnostic)))
        runCurrent()
        assertEquals(emptyList<LspDiagnostic>(), harness.session.state.value.diagnostics)

        // sync 后 client version 已推进到 2。
        diagnosticsFlow.tryEmit(LspDiagnostics(harness.document.serverUri, version = 2, items = listOf(diagnostic)))
        runCurrent()
        assertEquals(listOf(diagnostic), harness.session.state.value.diagnostics)

        harness.session.changed(2)
        diagnosticsFlow.tryEmit(LspDiagnostics(harness.document.serverUri, version = 2, items = listOf(diagnostic)))
        runCurrent()
        assertEquals(emptyList<LspDiagnostic>(), harness.session.state.value.diagnostics)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun chooseRejectsMissingOrStaleRevisionButAcceptsTheExactCandidate() = runTest {
        val spec = pluginSpec(revision = "rev-2")
        val harness = harness(pluginServers = listOf(spec))
        ready(harness)

        harness.session.choose(spec.id, null)
        advanceUntilIdle()
        coVerify(exactly = 0) { harness.choices.saveChoice(any(), any(), any()) }
        assertEquals(spec.id, harness.session.state.value.server?.id)

        harness.session.choose(spec.id, "rev-1")
        advanceUntilIdle()
        coVerify(exactly = 0) { harness.choices.saveChoice(any(), any(), any()) }
        assertEquals(spec.id, harness.session.state.value.server?.id)

        harness.session.choose(spec.id, "rev-2")
        advanceUntilIdle()
        coVerify(exactly = 1) { harness.choices.saveChoice(any(), any(), any()) }
        assertEquals(spec.id, harness.session.state.value.server?.id)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun sameRevisionQueryKeepsExistingDiagnosticsVisible() = runTest {
        val harness = harness()
        ready(harness)
        harness.session.changed(1)
        harness.session.sync("x = 1", 1)
        advanceUntilIdle()
        val diagnostic = LspDiagnostic(
            range = LspRange(LspPosition(0, 0), LspPosition(0, 1)),
            severity = 1,
            message = "bad"
        )
        (harness.client.diagnostics as MutableSharedFlow<LspDiagnostics>).tryEmit(
            LspDiagnostics(harness.document.serverUri, version = 2, items = listOf(diagnostic))
        )
        runCurrent()
        assertEquals(listOf(diagnostic), harness.session.state.value.diagnostics)

        coEvery { harness.client.complete(any(), any(), any()) } returns emptyList()
        harness.session.completion("x = 1", 1, LspPosition(0, 0))
        assertEquals(listOf(diagnostic), harness.session.state.value.diagnostics)
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun lowMemoryPausesWithoutAutoRestartAndRetryStartsAgain() = runTest {
        val harness = harness()
        ready(harness)

        harness.session.onMemoryPressure()
        advanceUntilIdle()
        assertEquals(LspStatus.PAUSED, harness.session.state.value.status)
        assertEquals(1, harness.startCount.get())
        coVerify(exactly = 1) { harness.client.stop() }

        harness.session.retry()
        advanceUntilIdle()
        assertEquals(LspStatus.READY, harness.session.state.value.status)
        assertEquals(2, harness.startCount.get())
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun backgroundStopsAndForegroundRestartsOnlyAfterReturn() = runTest {
        val harness = harness()
        ready(harness)

        harness.foregroundFlow.value = false
        advanceUntilIdle()
        assertEquals(LspStatus.PAUSED, harness.session.state.value.status)
        assertEquals(1, harness.startCount.get())

        harness.foregroundFlow.value = true
        advanceUntilIdle()
        assertEquals(LspStatus.READY, harness.session.state.value.status)
        assertEquals(2, harness.startCount.get())
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun idleProcessStopsAfterFifteenSeconds() = runTest {
        val harness = harness()
        ready(harness)
        coEvery { harness.client.stop() } returns Unit

        harness.session.close()
        advanceTimeBy(14_999)
        runCurrent()
        coVerify(exactly = 0) { harness.client.stop() }

        advanceTimeBy(2)
        advanceUntilIdle()
        coVerify(exactly = 1) { harness.client.stop() }
    }

    @Test
    fun initialOversizedDocumentNeverStarts() = runTest {
        val harness = harness(initialText = "x".repeat((LspWorkspaceUris.MAX_FILE_BYTES + 1).toInt()))
        advanceUntilIdle()
        assertEquals(LspStatus.TOO_LARGE, harness.session.state.value.status)
        assertEquals(0, harness.startCount.get())
        harness.session.close()
        harness.host.requestStop()
        advanceUntilIdle()
    }

    @Test
    fun remoteLikeBackendIsUnavailable() = runTest {
        val backend = FakeBackend(id = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID)
        val workspaceRoot = temporary.newFolder("remote-workspace")
        File(workspaceRoot, "a.py").writeText("x = 1")
        val workspace = Workspace(
            name = "remote",
            path = workspaceRoot.absolutePath,
            id = "remote-id",
            backendId = backend.id,
            instanceId = backend.instanceId
        )
        val binding = BackendExecutionBinding(backend, workspace)
        val backendRegistry = mockk<ExecutionBackendRegistry>(relaxed = true)
        every { backendRegistry.currentBackend() } returns backend
        every { backendRegistry.activeBackend } returns MutableStateFlow<ExecutionBackend>(backend)
        val workspaces = mockk<WorkspaceRepository>(relaxed = true)
        every { workspaces.current } returns MutableStateFlow<Workspace?>(workspace)
        val runtime = mockk<LspLocalRuntime>(relaxed = true)
        every { runtime.isReady(any()) } returns true
        every { runtime.maintenanceGeneration } returns MutableStateFlow(0L)
        val plugins = mockk<LspPluginRegistry>(relaxed = true)
        every { plugins.servers } returns flowOf(emptyList())
        val choices = mockk<LspChoiceRepository>(relaxed = true)
        val editorSettings = mockk<EditorSettingsRepository>(relaxed = true)
        every { editorSettings.settingsFlow } returns flowOf(EditorSettings(lspEnabled = true, loaded = true))
        val containerSettings = mockk<ContainerSettingsRepository>(relaxed = true)
        every { containerSettings.activeProfileFlow } returns flowOf(ContainerProfile.BUILTIN_ALPINE)
        val foregroundMonitor = mockk<AppForegroundMonitor>(relaxed = true)
        every { foregroundMonitor.isForeground } returns MutableStateFlow(true)
        every { foregroundMonitor.current() } returns true
        val dispatcher = StandardTestDispatcher(testScheduler)
        val context = LspSessionContext(
            binding = binding,
            workspace = workspace,
            backends = backendRegistry,
            workspaces = workspaces,
            runtime = runtime,
            plugins = plugins,
            choices = choices,
            editorSettings = editorSettings,
            containerSettings = containerSettings,
            foreground = foregroundMonitor,
            processHost = LspProcessHost(CoroutineScope(SupervisorJob() + dispatcher)),
            startClient = { _, _, _ -> error("must not start") },
            dispatcher = dispatcher
        )
        val document = requireNotNull(
            LspWorkspaceUris.resolveLocalDocument(workspace.path, "~/workspace/a.py")
        )
        val session = LspDocumentSessionImpl(
            context = context,
            initialText = "x = 1",
            ownerId = 2L,
            document = document,
            initialStatus = LspStatus.STARTING,
            onClosed = {}
        )
        session.startSession()
        advanceUntilIdle()
        assertEquals(LspStatus.UNAVAILABLE, session.state.value.status)
        session.close()
        advanceUntilIdle()
    }
}