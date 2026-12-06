package com.aicode.feature.editor.presentation

import android.app.Application
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.domain.TextMateSetup
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.model.Workspace
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class EditorDocumentSaveTest {
    @Test
    fun delayedSaveCannotReplaceAnotherTabsDraftOrNewerEdits() = withEditor { vm, files, access ->
        val entered = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        every { access.writeFile(A, any(), any(), any()) } answers {
            assertEquals("/work/demo", BackendExecutionContext.binding()?.workspace?.path)
            entered.complete(Unit)
            check(finish.await(10, TimeUnit.SECONDS))
            files[firstArg()] = secondArg()
        }

        val first = open(vm, A)
        edit(vm, first, " draft")
        vm.saveActiveDocument()
        try {
            awaitResult { entered.await() }
            edit(vm, first, " newer")
            val second = open(vm, B)
            edit(vm, second, " draft")
            finish.countDown()
            awaitResult { vm.tabs.first { tabs -> tabs.single { it.path == A }.let { !it.saving } } }

            assertEquals("first draft", files[A])
            assertEquals("second", files[B])
            assertTrue(vm.tabs.value.single { it.path == A }.dirty)
            assertTrue(vm.tabs.value.single { it.path == B }.dirty)
            assertEquals("second draft", (vm.uiState.value as EditorUiState.Success).content.toString())
            vm.activateTab(vm.tabs.value.single { it.path == A }.id)
            assertEquals("first draft newer", (vm.uiState.value as EditorUiState.Success).content.toString())
        } finally {
            finish.countDown()
        }
    }

    @Test
    fun workspaceSaveConflictKeepsTheWorkspaceAndEveryDraft() = withEditor { vm, files, _ ->
        edit(vm, open(vm, A), " draft")
        edit(vm, open(vm, B), " draft")
        files[A] = "changed externally"
        var switched = false

        vm.requestWorkspaceChange { switched = true }
        val prompt = vm.dialog.value as EditorDialogState.WorkspaceSwitch
        assertEquals(listOf(A, B), prompt.dirtyFileNames)
        vm.confirmWorkspaceSwitchAndSave()
        val conflict = awaitResult { vm.dialog.filterIsInstance<EditorDialogState.SaveConflict>().first() }

        assertEquals(A, conflict.fileName)
        assertEquals("changed externally", conflict.diskContent)
        assertEquals("first draft", conflict.localContent)
        assertEquals("second", files[B])
        assertFalse(switched)
        assertEquals(2, vm.tabs.value.count { it.dirty })
    }

    private fun withEditor(
        block: suspend (CodeEditorViewModel, ConcurrentHashMap<String, String>, FileAccessProvider) -> Unit
    ) = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        mockkObject(TextMateSetup)
        val store = ViewModelStore()
        try {
            every { TextMateSetup.ensureInitialized(any()) } returns Unit
            every { TextMateSetup.scopeNameFor(any()) } returns null
            val files = ConcurrentHashMap(mapOf(A to "first", B to "second"))
            val access = mockk<FileAccessProvider>()
            every { access.backendFor(any()) } returns access
            every { access.isFile(any()) } answers { files.containsKey(firstArg()) }
            every { access.fileSize(any()) } answers { files.getValue(firstArg()).length.toLong() }
            every { access.resolvePath(any(), any()) } answers { firstArg() }
            every { access.toDisplayPath(any()) } answers { firstArg() }
            every { access.readBytes(any(), any()) } answers { files.getValue(firstArg()).toByteArray() }
            every { access.writeFile(any(), any(), any(), any()) } answers { files[firstArg()] = secondArg() }
            val workspace = Workspace("Demo", "/work/demo")
            val backend = mockk<ExecutionBackend>(relaxed = true) {
                every { id } returns workspace.backendId
                every { instanceId } returns workspace.instanceId
                every { environmentCacheKey() } returns "local"
            }
            val backends = mockk<ExecutionBackendRegistry> {
                every { currentBackend() } returns backend
                every { activeBackend } returns MutableStateFlow(backend)
                every { backends } returns MutableStateFlow(listOf(backend))
            }
            val workspaces = mockk<WorkspaceRepository> {
                every { current } returns MutableStateFlow<Workspace?>(workspace)
                every { activeWorkspace() } returns workspace
            }
            val settings = mockk<EditorSettingsRepository> {
                every { settingsFlow } returns flowOf(EditorSettings())
            }
            val vm = CodeEditorViewModel(
                ApplicationProvider.getApplicationContext<Application>(), access, settings,
                mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), workspaces, backends, mockk()
            )
            store.put("editor", vm)
            block(vm, files, access)
        } finally {
            store.clear()
            unmockkObject(TextMateSetup)
            Dispatchers.resetMain()
        }
    }

    private suspend fun open(vm: CodeEditorViewModel, path: String): EditorUiState.Success {
        vm.openFile(path)
        return awaitResult { vm.uiState.filterIsInstance<EditorUiState.Success>().first { it.identity.path == path } }
    }

    private fun edit(vm: CodeEditorViewModel, document: EditorUiState.Success, text: String) {
        document.content.insert(0, document.content.getColumnCount(0), text)
        vm.markEdited(document.identity.id)
    }

    private suspend fun <T> awaitResult(block: suspend () -> T): T = withContext(Dispatchers.Default) {
        withTimeout(10_000) { block() }
    }

    private companion object {
        const val A = "~/workspace/a.txt"
        const val B = "~/workspace/b.txt"
    }
}
