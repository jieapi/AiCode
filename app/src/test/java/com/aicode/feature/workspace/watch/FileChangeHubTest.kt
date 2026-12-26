package com.aicode.feature.workspace.watch

import android.os.FileObserver
import com.aicode.feature.execution.domain.BackendCapabilities
import com.aicode.feature.execution.domain.BackendExecutionContext
import com.aicode.feature.execution.domain.BuiltinLocalProotBackend
import com.aicode.feature.execution.domain.BuiltinRemoteSshBackend
import com.aicode.feature.execution.domain.CommandEngine
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ExecutionBackend
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.execution.domain.ExecutionMode
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.core.workspace.model.Workspace
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    manifest = Config.NONE,
    application = android.app.Application::class,
    shadows = [FileChangeHubTest.RecordingFileObserver::class]
)
@OptIn(ExperimentalCoroutinesApi::class)
class FileChangeHubTest {

    private val workspaceRepository = mockk<WorkspaceRepository>()
    private val containerInstaller = mockk<ContainerInstaller>()
    private val pathMapper = mockk<WorkspacePathMapper>()
    private val executionModeHolder = mockk<ExecutionModeHolder>()
    private val remoteFileWatchHub = mockk<RemoteFileWatchHub>()
    private val executionBackendRegistry = mockk<ExecutionBackendRegistry>()
    private val activeBackend = MutableStateFlow(
        backend(
            id = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
            instanceId = "${ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID}:initial",
            capabilities = BuiltinLocalProotBackend.CAPABILITIES
        )
    )
    private val foregroundWorkspace = MutableStateFlow<Workspace?>(null)
    private lateinit var mainDispatcher: TestDispatcher

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        RecordingFileObserver.reset()
        every { executionBackendRegistry.activeBackend } returns activeBackend
        every { executionBackendRegistry.currentBackend() } answers { activeBackend.value }
        every { executionBackendRegistry.isWorkspaceCurrent(any()) } returns true
        every { workspaceRepository.current } returns foregroundWorkspace
    }

    @After
    fun tearDown() {
        RecordingFileObserver.reset()
        Dispatchers.resetMain()
    }

    private fun hub(
        mode: ExecutionMode = ExecutionMode.REMOTE_SSH,
        workspace: String = WORKSPACE,
        ioDispatcher: CoroutineDispatcher = mainDispatcher,
        observerDispatcher: CoroutineDispatcher = mainDispatcher
    ): FileChangeHub {
        every { executionModeHolder.currentMode() } returns mode
        every { executionModeHolder.capabilities() } returns when (mode) {
            ExecutionMode.LOCAL_PROOT -> BuiltinLocalProotBackend.CAPABILITIES
            ExecutionMode.REMOTE_SSH -> BuiltinRemoteSshBackend.CAPABILITIES
        }
        every { workspaceRepository.currentPath() } returns workspace
        return FileChangeHub(
            workspaceRepository,
            executionBackendRegistry,
            containerInstaller,
            pathMapper,
            executionModeHolder,
            remoteFileWatchHub,
            ioDispatcher,
            observerDispatcher
        )
    }

    private fun backend(
        id: String = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
        instanceId: String = id,
        capabilities: BackendCapabilities = BuiltinLocalProotBackend.CAPABILITIES
    ): ExecutionBackend {
        val backend = mockk<ExecutionBackend>(relaxed = true)
        every { backend.id } returns id
        every { backend.instanceId } returns instanceId
        every { backend.displayName } returns id
        every { backend.capabilities } returns capabilities
        every { backend.environmentCacheKey() } returns instanceId
        every { backend.commandEngine } returns mockk<CommandEngine>(relaxed = true)
        every { backend.fileAccess } returns mockk<FileAccessProvider>(relaxed = true)
        every { backend.terminalSessionProvider } returns null
        return backend
    }

    private fun workspace(name: String, path: String, backend: ExecutionBackend): Workspace = Workspace(
        name = name,
        path = path,
        backendId = backend.id,
        instanceId = backend.instanceId
    )

    private fun batch(vararg paths: String, truncated: Boolean = false) = FileChangeBatch(
        paths.map { path -> FileChange(ChangeRoot.OTHER, path, path, ChangeKind.MODIFIED) },
        truncated
    )

    @Test
    fun workspaceSubpaths_shareWorkspaceRootWatchAndFilterOutsideEvents() = runTest {
        every { remoteFileWatchHub.watch(WORKSPACE, true) } returns flowOf(
            batch(
                "$WORKSPACE/alpha/notes.md",
                "$WORKSPACE/beta/notes.md",
                "$WORKSPACE/other.md",
                SIBLING_WORKSPACE + "/alpha/notes.md"
            )
        )
        val fileChangeHub = hub()

        val alpha = fileChangeHub.watchRemoteDir("$WORKSPACE/alpha/", recursive = true).toList()
        val beta = fileChangeHub.watchRemoteDir("$WORKSPACE/beta", recursive = true).toList()

        assertEquals(listOf(batch("$WORKSPACE/alpha/notes.md")), alpha)
        assertEquals(listOf(batch("$WORKSPACE/beta/notes.md")), beta)
        verify(exactly = 2) { remoteFileWatchHub.watch(WORKSPACE, true) }
        verify(exactly = 0) { remoteFileWatchHub.watch("$WORKSPACE/alpha/", true) }
    }

    @Test
    fun workspaceRootWatch_keepsWorkspaceInsideOnly() = runTest {
        every { remoteFileWatchHub.watch(WORKSPACE, true) } returns flowOf(
            batch(
                WORKSPACE,
                "$WORKSPACE/src/Main.kt",
                SIBLING_WORKSPACE,
                "$SIBLING_WORKSPACE/src/Main.kt",
                "/var/log/app.log"
            )
        )

        val batches = hub().watchRemoteDir(WORKSPACE, recursive = true).toList()

        assertEquals(listOf(batch(WORKSPACE, "$WORKSPACE/src/Main.kt")), batches)
        verify(exactly = 1) { remoteFileWatchHub.watch(WORKSPACE, true) }
    }

    @Test
    fun pathOutsideWorkspace_watchesItsOwnRoot() = runTest {
        every { remoteFileWatchHub.watch("/var/data", false) } returns flowOf(batch("/var/data/a.txt"))

        val batches = hub().watchRemoteDir("/var/data", recursive = false).toList()

        assertEquals(listOf(batch("/var/data/a.txt")), batches)
        verify(exactly = 1) { remoteFileWatchHub.watch("/var/data", false) }
        verify(exactly = 0) { remoteFileWatchHub.watch(WORKSPACE, true) }
    }

    @Test
    fun nonRecursiveSubpath_keepsOnlyDirectChildren() = runTest {
        every { remoteFileWatchHub.watch(WORKSPACE, true) } returns flowOf(
            batch(
                "$WORKSPACE/alpha",
                "$WORKSPACE/alpha/notes.md",
                "$WORKSPACE/alpha/sub/deep.md",
                "$WORKSPACE/alpha2/notes.md"
            )
        )

        val batches = hub().watchRemoteDir("$WORKSPACE/alpha", recursive = false).toList()

        assertEquals(listOf(batch("$WORKSPACE/alpha", "$WORKSPACE/alpha/notes.md")), batches)
        verify(exactly = 1) { remoteFileWatchHub.watch(WORKSPACE, true) }
    }

    @Test
    fun fullyFilteredBatch_dropsEmptyEventsButKeepsTruncatedSignal() = runTest {
        every { remoteFileWatchHub.watch(WORKSPACE, true) } returns flowOf(
            FileChangeBatch(emptyList()),
            batch("$WORKSPACE/other/x.md", truncated = true),
            batch("$WORKSPACE/other/x.md")
        )

        val batches = hub().watchRemoteDir("$WORKSPACE/alpha", recursive = true).toList()

        assertEquals(
            listOf(
                FileChangeBatch(emptyList()),
                FileChangeBatch(emptyList(), truncated = true)
            ),
            batches
        )
    }

    @Test
    fun localMode_watchesExactRoot() = runTest {
        every { remoteFileWatchHub.watch("$WORKSPACE/alpha", true) } returns flowOf(
            batch("$WORKSPACE/alpha/notes.md")
        )

        val batches = hub(mode = ExecutionMode.LOCAL_PROOT)
            .watchRemoteDir("$WORKSPACE/alpha", recursive = true)
            .toList()

        assertEquals(listOf(batch("$WORKSPACE/alpha/notes.md")), batches)
        verify(exactly = 1) { remoteFileWatchHub.watch("$WORKSPACE/alpha", true) }
    }

    @Test
    fun boundWorkspaceWatch_endsNormallyWhenActiveBackendChanges() = runTest {
        val root = temporaryFolder.newFolder("bound-root")
        val foreground = temporaryFolder.newFolder("foreground-root")
        val local = backend()
        val remote = backend(
            id = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
            capabilities = BuiltinRemoteSshBackend.CAPABILITIES
        )
        activeBackend.value = local
        val boundWorkspace = workspace("bound", root.absolutePath, local)
        val foregroundFlow = MutableStateFlow<Workspace?>(boundWorkspace)
        every { workspaceRepository.current } returns foregroundFlow
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, root.absolutePath) } returns root
        val fileChangeHub = hub()
        every { workspaceRepository.currentPath() } answers {
            val binding = BackendExecutionContext.binding()
            check(binding == null || binding.isAvailable(executionBackendRegistry)) {
                "Execution backend is no longer available"
            }
            foreground.absolutePath
        }
        val errors = mutableListOf<Throwable>()
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(BackendExecutionContext.bind(local, boundWorkspace)) {
                    fileChangeHub.watchWorkspace(
                        recursive = true,
                        fallbackPoll = false
                    ).collect()
                }
            } catch (error: Throwable) {
                errors += error
            }
        }
        runCurrent()
        assertTrue(RecordingFileObserver.active.containsKey(root.absolutePath))

        activeBackend.value = remote
        foregroundFlow.value = workspace("remote", "/srv/remote", remote)
        runCurrent()
        watcher.join()
        runCurrent()

        assertTrue(errors.toString(), errors.isEmpty())
        assertTrue("bound watcher should end after backend switch", watcher.isCompleted)
        assertTrue(RecordingFileObserver.active.isEmpty())
        assertTrue(RecordingFileObserver.active.keys.none { it == foreground.absolutePath })
        verify(exactly = 0) { workspaceRepository.currentPath() }
    }

    @Test
    fun boundWorkspaceWatch_dropsBatchCapturedBeforeBackendInvalidation() = runTest {
        val root = temporaryFolder.newFolder("bound-root")
        val local = backend()
        val remote = backend(
            id = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
            capabilities = BuiltinRemoteSshBackend.CAPABILITIES
        )
        activeBackend.value = local
        val boundWorkspace = workspace("bound", root.absolutePath, local)
        every { workspaceRepository.current } returns MutableStateFlow<Workspace?>(boundWorkspace)
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, root.absolutePath) } returns root
        val fileChangeHub = hub()
        val received = mutableListOf<FileChangeBatch>()
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(BackendExecutionContext.bind(local, boundWorkspace)) {
                fileChangeHub.watchWorkspace(
                    recursive = false,
                    fallbackPoll = false,
                    batchWindowMs = 0
                ).collect { received += it }
            }
        }
        runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)

        // 事件已进入订阅队列但尚未投递时后端失效，这一批不能流到下游。
        observer.onEvent(FileObserver.CLOSE_WRITE, "notes.md")
        activeBackend.value = remote
        runCurrent()
        watcher.join()
        runCurrent()

        assertTrue(received.isEmpty())
        assertTrue(watcher.isCompleted)
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun staleBoundWorkspaceWatch_doesNotFallBackToHostPath() = runTest {
        val local = backend()
        val remote = backend(
            id = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
            capabilities = BuiltinRemoteSshBackend.CAPABILITIES
        )
        activeBackend.value = local
        val staleWorkspace = workspace("stale", "/srv/stale-remote", remote)
        val fileChangeHub = hub()
        every { workspaceRepository.currentPath() } throws
            IllegalStateException("stale binding must not be re-read")
        val errors = mutableListOf<Throwable>()
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(BackendExecutionContext.bind(local, staleWorkspace)) {
                    fileChangeHub.watchWorkspace(recursive = true, fallbackPoll = false).collect()
                }
            } catch (error: Throwable) {
                errors += error
            }
        }
        runCurrent()
        watcher.join()
        runCurrent()

        assertTrue(errors.toString(), errors.isEmpty())
        assertTrue("stale binding should end the watch", watcher.isCompleted)
        assertTrue(RecordingFileObserver.active.isEmpty())
        verify(exactly = 0) { workspaceRepository.currentPath() }
    }

    @Test
    fun remoteBoundWorkspaceWatch_staleAfterSwitchToLocal_doesNotFallBackToHostPath() = runTest {
        val local = backend()
        val remote = backend(
            id = ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
            instanceId = "${ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID}:test",
            capabilities = BuiltinRemoteSshBackend.CAPABILITIES
        )
        val remoteWorkspace = workspace("remote", "/srv/remote-project", remote)
        assertEquals(remote.instanceId, remoteWorkspace.ref.backendInstanceId)
        activeBackend.value = local
        every { workspaceRepository.current } returns MutableStateFlow<Workspace?>(remoteWorkspace)
        val fileChangeHub = hub()
        every { workspaceRepository.currentPath() } throws
            IllegalStateException("Execution backend is no longer available")
        val errors = mutableListOf<Throwable>()
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(BackendExecutionContext.bind(remote, remoteWorkspace)) {
                    fileChangeHub.watchWorkspace(recursive = true, fallbackPoll = false).collect()
                }
            } catch (error: Throwable) {
                errors += error
            }
        }
        runCurrent()
        watcher.join()
        runCurrent()

        assertTrue(errors.toString(), errors.isEmpty())
        assertTrue("stale remote binding should end the watch", watcher.isCompleted)
        assertTrue(RecordingFileObserver.active.isEmpty())
        verify(exactly = 0) { workspaceRepository.currentPath() }
    }

    @Test
    fun boundWorkspaceWatch_doesNotFollowForegroundWorkspaceSwitch() = runTest {
        val root = temporaryFolder.newFolder("bound-root")
        val other = temporaryFolder.newFolder("other-root")
        val local = backend()
        activeBackend.value = local
        val boundWorkspace = workspace("bound", root.absolutePath, local)
        val otherWorkspace = workspace("other", other.absolutePath, local)
        val foregroundFlow = MutableStateFlow<Workspace?>(boundWorkspace)
        every { workspaceRepository.current } returns foregroundFlow
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, root.absolutePath) } returns root
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, other.absolutePath) } returns other
        val fileChangeHub = hub()
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(BackendExecutionContext.bind(local, boundWorkspace)) {
                fileChangeHub.watchWorkspace(recursive = true, fallbackPoll = false).collect()
            }
        }
        runCurrent()
        assertTrue(RecordingFileObserver.active.containsKey(root.absolutePath))

        foregroundFlow.value = otherWorkspace
        runCurrent()
        runCurrent()

        assertFalse(watcher.isCompleted)
        assertTrue(RecordingFileObserver.active.containsKey(root.absolutePath))
        assertFalse(RecordingFileObserver.active.containsKey(other.absolutePath))
        verify(exactly = 0) { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, other.absolutePath) }

        watcher.cancelAndJoin()
        runCurrent()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun foregroundWorkspaceWatch_usesEmittedPathAndFollowsSwitch() = runTest {
        val first = temporaryFolder.newFolder("first-root")
        val second = temporaryFolder.newFolder("second-root")
        val local = backend()
        activeBackend.value = local
        val firstWorkspace = workspace("first", first.absolutePath, local)
        val secondWorkspace = workspace("second", second.absolutePath, local)
        val foregroundFlow = MutableStateFlow<Workspace?>(firstWorkspace)
        every { workspaceRepository.current } returns foregroundFlow
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, first.absolutePath) } returns first
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, second.absolutePath) } returns second
        val fileChangeHub = hub()
        every { workspaceRepository.currentPath() } throws
            IllegalStateException("foreground path must come from the workspace emission")
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchWorkspace(recursive = true, fallbackPoll = false).collect()
        }
        runCurrent()
        assertTrue(RecordingFileObserver.active.containsKey(first.absolutePath))

        foregroundFlow.value = secondWorkspace
        runCurrent()
        runCurrent()

        assertFalse(RecordingFileObserver.active.containsKey(first.absolutePath))
        assertTrue(RecordingFileObserver.active.containsKey(second.absolutePath))
        watcher.cancelAndJoin()
        runCurrent()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun foregroundWorkspaceWatch_restartsWhenBackendInstanceChangesForSamePath() = runTest {
        val root = temporaryFolder.newFolder("shared-root")
        val first = backend(instanceId = "${ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID}:first")
        val second = backend(instanceId = "${ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID}:second")
        activeBackend.value = first
        val firstWorkspace = workspace("first", root.absolutePath, first)
        val secondWorkspace = workspace("second", root.absolutePath, second)
        val foregroundFlow = MutableStateFlow<Workspace?>(firstWorkspace)
        every { workspaceRepository.current } returns foregroundFlow
        every { pathMapper.toHostFile(FileChangeHub.CONTAINER_ROOT, root.absolutePath) } returns root
        val fileChangeHub = hub()
        every { workspaceRepository.currentPath() } throws
            IllegalStateException("foreground path must come from the workspace emission")
        val watcher = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchWorkspace(recursive = true, fallbackPoll = false).collect()
        }
        runCurrent()
        assertEquals(1, RecordingFileObserver.started.count { it == root.absolutePath })

        activeBackend.value = second
        foregroundFlow.value = secondWorkspace
        runCurrent()
        runCurrent()

        assertEquals(2, RecordingFileObserver.started.count { it == root.absolutePath })
        assertEquals(1, RecordingFileObserver.stopped.count { it == root.absolutePath })
        assertEquals(1, RecordingFileObserver.active.keys.count { it == root.absolutePath })
        watcher.cancelAndJoin()
        runCurrent()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun stopBeforeQueuedObserverStart_doesNotStartOrPoll() = runTest {
        val observerScheduler = TestCoroutineScheduler()
        val root = directory("/watch/root")
        val fileChangeHub = hub(observerDispatcher = StandardTestDispatcher(observerScheduler))
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(root, filter = LOCAL_FILTER).collect()
        }

        collector.cancelAndJoin()
        observerScheduler.runCurrent()
        advanceTimeBy(6000)
        runCurrent()

        assertTrue(RecordingFileObserver.started.isEmpty())
        assertTrue(RecordingFileObserver.active.isEmpty())
        verify(exactly = 0) { root.listFiles() }
    }

    @Test
    fun cancelledMissingRoot_doesNotAttachWhenDirectoryAppears() = runTest {
        val root = directory("/watch/later")
        every { root.isDirectory } returns false
        val fileChangeHub = hub()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(root, recursive = true, filter = LOCAL_FILTER).collect()
        }
        runCurrent()

        collector.cancelAndJoin()
        every { root.isDirectory } returns true
        advanceTimeBy(6000)
        runCurrent()

        assertTrue(RecordingFileObserver.started.isEmpty())
        verify(exactly = 0) { root.listFiles() }
    }

    @Test
    fun rootInvalidatedWhileInitialAttachmentRuns_canWaitForItToAppearAgain() = runTest {
        val realRoot = File(temporaryFolder.root, "returning-root")
        val root = directory(realRoot.absolutePath)
        every { root.isDirectory } answers { realRoot.isDirectory }
        val fileChangeHub = hub(observerDispatcher = UnconfinedTestDispatcher(testScheduler))
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                containerRootPath = "/container",
                recursive = true,
                filter = LOCAL_FILTER,
                fallbackPoll = false,
                batchWindowMs = 0
            ).collect()
        }
        runCurrent()
        assertTrue(realRoot.mkdir())
        RecordingFileObserver.beforeStart = { path ->
            if (path == realRoot.absolutePath && RecordingFileObserver.started.size == 1) {
                assertTrue(realRoot.delete())
                RecordingFileObserver.active.getValue(path).onEvent(IN_IGNORED, null)
                testScheduler.runCurrent()
            }
        }

        advanceTimeBy(2000)
        runCurrent()
        assertEquals(1, RecordingFileObserver.started.size)
        assertTrue(realRoot.mkdir())
        advanceTimeBy(2000)
        runCurrent()

        assertEquals(2, RecordingFileObserver.started.size)
        assertEquals(1, RecordingFileObserver.active.size)
        collector.cancelAndJoin()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun cancellationDuringInitialTraversal_stopsBeforeVisitingChildren() = runTest {
        val child = directory("/watch/root/child")
        val root = directory("/watch/root", child)
        val fileChangeHub = hub()
        val collector = backgroundScope.launch(start = CoroutineStart.LAZY) {
            fileChangeHub.watchHostDir(root, recursive = true, filter = LOCAL_FILTER).collect()
        }
        every { root.listFiles() } answers {
            collector.cancel()
            arrayOf(child)
        }

        collector.start()
        runCurrent()
        collector.join()
        advanceTimeBy(6000)
        runCurrent()

        verify(exactly = 0) { child.isDirectory }
        assertTrue(RecordingFileObserver.started.isEmpty())
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun stopCancelsAlreadyRunningPolling() = runTest {
        val root = directory("/watch/root")
        val fileChangeHub = hub()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(root, filter = LOCAL_FILTER).collect()
        }
        runCurrent()
        verify(exactly = 1) { root.listFiles() }

        collector.cancelAndJoin()
        advanceTimeBy(6000)
        runCurrent()

        verify(exactly = 1) { root.listFiles() }
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun queuedRecursiveAttach_isCancelledWithSubscription() = runTest {
        val realRoot = temporaryFolder.newFolder("root")
        val child = File(realRoot, "child")
        assertTrue(child.mkdir())
        val root = directory(realRoot.absolutePath)
        val fileChangeHub = hub()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                containerRootPath = "/container",
                recursive = true,
                filter = LOCAL_FILTER,
                fallbackPoll = false
            ).collect()
        }
        runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)

        observer.onEvent(FileObserver.CREATE, "child")
        collector.cancelAndJoin()
        runCurrent()
        advanceTimeBy(6000)
        runCurrent()

        assertEquals(listOf(root.absolutePath), RecordingFileObserver.started.filter { it == root.absolutePath })
        assertEquals(listOf(root.absolutePath), RecordingFileObserver.stopped.filter { it == root.absolutePath })
        assertTrue(RecordingFileObserver.active.keys.none { it == root.absolutePath })
    }

    @Test
    fun queuedExistingChildrenReport_isCancelledBeforeScanning() = runTest {
        val observerScheduler = TestCoroutineScheduler()
        val realRoot = temporaryFolder.newFolder("root")
        val root = directory(realRoot.absolutePath)
        val fileChangeHub = hub(observerDispatcher = StandardTestDispatcher(observerScheduler))
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                containerRootPath = "/container",
                recursive = true,
                filter = LOCAL_FILTER,
                fallbackPoll = false
            ).collect()
        }
        runCurrent()
        observerScheduler.runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)
        val child = File(realRoot, "child")
        RecordingFileObserver.beforeStart = {
            if (it == root.absolutePath) assertTrue(child.mkdir())
        }

        observer.onEvent(IN_IGNORED, null)
        runCurrent()
        observerScheduler.runCurrent()
        collector.cancelAndJoin()
        runCurrent()
        observerScheduler.runCurrent()

        assertEquals(listOf(root.absolutePath, root.absolutePath), RecordingFileObserver.started)
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun largeBatch_keepsTruncatedSignalAfterCappingDetails() = runTest {
        val root = temporaryFolder.newFolder("large-batch")
        val fileChangeHub = hub()
        val received = mutableListOf<FileChangeBatch>()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                containerRootPath = "/container",
                filter = LOCAL_FILTER,
                fallbackPoll = false,
                batchWindowMs = 100
            ).collect { received += it }
        }
        runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)

        repeat(513) { observer.onEvent(FileObserver.CLOSE_WRITE, "file-$it.txt") }
        mainDispatcher.scheduler.runCurrent()
        mainDispatcher.scheduler.advanceTimeBy(101)
        mainDispatcher.scheduler.runCurrent()
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(512, received.single().changes.size)
        assertTrue(received.single().truncated)
        collector.cancelAndJoin()
        runCurrent()
    }

    @Test
    fun rawEventQueueOverflow_keepsTruncatedSignalForCoalescedPath() = runTest {
        val root = temporaryFolder.newFolder("raw-event-overflow")
        val fileChangeHub = hub()
        val received = mutableListOf<FileChangeBatch>()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                containerRootPath = "/container",
                filter = LOCAL_FILTER,
                fallbackPoll = false,
                batchWindowMs = 100
            ).collect { received += it }
        }
        runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)

        repeat(4098) { observer.onEvent(FileObserver.CLOSE_WRITE, "same.txt") }
        mainDispatcher.scheduler.runCurrent()
        mainDispatcher.scheduler.advanceTimeBy(101)
        mainDispatcher.scheduler.runCurrent()
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(1, received.single().changes.size)
        assertTrue(received.single().truncated)
        collector.cancelAndJoin()
        runCurrent()
    }

    @Test
    fun recursiveWatch_skipsAncestorSymlinkCyclesButKeepsValidDirectorySymlinks() = runTest {
        val root = temporaryFolder.newFolder("symlink-root")
        val child = File(root, "child").apply { assertTrue(mkdir()) }
        val external = temporaryFolder.newFolder("symlink-target")
        Files.createSymbolicLink(File(child, "back-to-root").toPath(), root.toPath())
        Files.createSymbolicLink(File(child, "allowed-link").toPath(), external.toPath())
        val fileChangeHub = hub()
        val collector = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                recursive = true,
                filter = LOCAL_FILTER,
                fallbackPoll = false
            ).collect()
        }
        runCurrent()

        assertEquals(
            setOf(root.absolutePath, child.absolutePath, File(child, "allowed-link").absolutePath),
            RecordingFileObserver.started.toSet()
        )
        collector.cancelAndJoin()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun sharedDirectory_oneCollectorLeavingKeepsObserverAndEvents() = runTest {
        val root = directory("/watch/shared")
        val fileChangeHub = hub()
        val flow = fileChangeHub.watchHostDir(
            root,
            containerRootPath = "/container",
            filter = LOCAL_FILTER,
            fallbackPoll = false,
            batchWindowMs = 0
        )
        val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }
        val received = mutableListOf<FileChangeBatch>()
        val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            flow.toList(received)
        }
        runCurrent()
        val observer = RecordingFileObserver.active.getValue(root.absolutePath)

        first.cancelAndJoin()
        runCurrent()
        observer.onEvent(FileObserver.CLOSE_WRITE, "notes.md")
        runCurrent()

        assertEquals(listOf(root.absolutePath), RecordingFileObserver.started)
        assertTrue(RecordingFileObserver.stopped.isEmpty())
        assertEquals(
            listOf(
                FileChangeBatch(
                    listOf(
                        FileChange(
                            ChangeRoot.OTHER,
                            "/watch/shared/notes.md",
                            "/container/notes.md",
                            ChangeKind.MODIFIED
                        )
                    )
                )
            ),
            received
        )
        second.cancelAndJoin()
        runCurrent()
        assertEquals(listOf(root.absolutePath), RecordingFileObserver.stopped)
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    @Test
    fun replacementSubscription_ignoresQueuedStartOfOldWatch() = runTest {
        val observerScheduler = TestCoroutineScheduler()
        val root = directory("/watch/replaced")
        val fileChangeHub = hub(observerDispatcher = StandardTestDispatcher(observerScheduler))
        val flow = fileChangeHub.watchHostDir(root, filter = LOCAL_FILTER, fallbackPoll = false)
        val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }
        first.cancelAndJoin()
        val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }

        observerScheduler.runCurrent()

        assertEquals(listOf(root.absolutePath), RecordingFileObserver.started.filter { it == root.absolutePath })
        assertTrue(RecordingFileObserver.stopped.none { it == root.absolutePath })
        second.cancelAndJoin()
        observerScheduler.runCurrent()
        assertEquals(listOf(root.absolutePath), RecordingFileObserver.stopped.filter { it == root.absolutePath })
        assertTrue(RecordingFileObserver.active.keys.none { it == root.absolutePath })
    }

    @Test
    fun queuedStopOfOldWatch_doesNotStopReplacementObserver() = runTest {
        val observerScheduler = TestCoroutineScheduler()
        val root = directory("/watch/replaced")
        fun started() = RecordingFileObserver.started.count { it == root.absolutePath }
        fun stopped() = RecordingFileObserver.stopped.count { it == root.absolutePath }
        fun active() = RecordingFileObserver.active.keys.count { it == root.absolutePath }
        val fileChangeHub = hub(observerDispatcher = StandardTestDispatcher(observerScheduler))
        val flow = fileChangeHub.watchHostDir(root, filter = LOCAL_FILTER, fallbackPoll = false)
        val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }
        observerScheduler.runCurrent()
        val oldObserver = RecordingFileObserver.active.getValue(root.absolutePath)
        first.cancelAndJoin()
        val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }

        observerScheduler.runCurrent()
        oldObserver.onEvent(IN_IGNORED, null)
        repeat(2) {
            runCurrent()
            observerScheduler.runCurrent()
        }

        assertEquals(2, started())
        assertEquals(1, stopped())
        assertEquals(1, active())
        second.cancelAndJoin()
        observerScheduler.runCurrent()
        assertEquals(2, stopped())
        assertEquals(0, active())
    }

    @Test
    fun replacementStartBeforeQueuedStop_waitsForOldObserverToFinishStopping() = runTest {
        val dispatcher = QueuedObserverDispatcher()
        val root = directory("/watch/replaced")
        fun started() = RecordingFileObserver.started.count { it == root.absolutePath }
        fun stopped() = RecordingFileObserver.stopped.count { it == root.absolutePath }
        fun active() = RecordingFileObserver.active.keys.count { it == root.absolutePath }
        val fileChangeHub = hub(observerDispatcher = dispatcher)
        val flow = fileChangeHub.watchHostDir(root, filter = LOCAL_FILTER, fallbackPoll = false)
        val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }
        dispatcher.runNext()
        first.cancelAndJoin()
        val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { flow.collect() }

        dispatcher.runLast()
        assertEquals(1, started())
        assertEquals(0, stopped())
        dispatcher.runNext()
        dispatcher.runNext()

        assertEquals(2, started())
        assertEquals(1, stopped())
        assertEquals(1, active())
        second.cancelAndJoin()
        dispatcher.runNext()
        assertEquals(0, active())
    }

    @Test
    fun watchLimitStillTraversesToExistingSharedDirectory() = runTest {
        val shared = directory("/watch/root/overflow/shared")
        val overflow = directory("/watch/root/overflow", shared)
        val children = (0 until 510).map { directory("/watch/root/dir$it") } + overflow
        val root = directory("/watch/root", *children.toTypedArray())
        val fileChangeHub = hub()
        val first = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(shared, filter = LOCAL_FILTER, fallbackPoll = false).collect()
        }
        val second = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fileChangeHub.watchHostDir(
                root,
                recursive = true,
                filter = LOCAL_FILTER,
                fallbackPoll = false
            ).collect()
        }
        runCurrent()
        assertEquals(512, RecordingFileObserver.active.size)
        verify(exactly = 1) { overflow.listFiles() }
        first.cancelAndJoin()
        runCurrent()

        assertTrue(RecordingFileObserver.active.containsKey(shared.absolutePath))
        second.cancelAndJoin()
        runCurrent()
        assertTrue(RecordingFileObserver.active.isEmpty())
    }

    private fun directory(path: String, vararg children: File): File = mockk<File>().also { dir ->
        every { dir.absolutePath } returns path
        every { dir.path } returns path
        every { dir.isDirectory } returns true
        every { dir.listFiles() } returns arrayOf(*children)
    }

    private class QueuedObserverDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runNext() = tasks.removeFirst().run()

        fun runLast() = tasks.removeLast().run()
    }

    @Implements(FileObserver::class)
    class RecordingFileObserver {
        @RealObject
        private lateinit var realObserver: FileObserver
        private lateinit var path: String

        @Implementation
        fun __constructor__(path: String, mask: Int) {
            this.path = path
        }

        @Implementation
        fun startWatching() {
            started += path
            active[path] = realObserver
            beforeStart?.invoke(path)
        }

        @Implementation
        fun stopWatching() {
            if (Thread.currentThread().name == "Finalizer") {
                // 真实 FileObserver 被 GC 回收时由 finalizer 调 stopWatching 释放 native 句柄，
                // 时机不定；只回收它自己的登记，不记进 stopped，否则会污染其他用例的断言。
                active.remove(path, realObserver)
                return
            }
            stopped += path
            active.remove(path, realObserver)
        }

        companion object {
            val started = CopyOnWriteArrayList<String>()
            val stopped = CopyOnWriteArrayList<String>()
            val active = ConcurrentHashMap<String, FileObserver>()
            var beforeStart: ((String) -> Unit)? = null

            fun reset() {
                started.clear()
                stopped.clear()
                active.clear()
                beforeStart = null
            }
        }
    }

    private companion object {
        const val IN_IGNORED = 0x00008000
        val LOCAL_FILTER = WatchFilter(followGitignore = false)
        const val WORKSPACE = "/srv/workspace/myproj"
        const val SIBLING_WORKSPACE = "/srv/workspace/myproj-other"
    }
}
