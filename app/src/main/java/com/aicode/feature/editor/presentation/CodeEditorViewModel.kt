package com.aicode.feature.editor.presentation

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.domain.EditorCompletions
import com.aicode.feature.editor.domain.PluginCompletionRegistry
import com.aicode.feature.editor.domain.PluginLanguageRegistry
import com.aicode.feature.editor.domain.TextMateSetup
import com.aicode.feature.editor.domain.lsp.LspCompletion
import com.aicode.feature.editor.domain.lsp.LspCoordinator
import com.aicode.feature.editor.domain.lsp.LspDocumentSession
import com.aicode.feature.editor.domain.lsp.LspDocumentState
import com.aicode.feature.editor.domain.lsp.LspNavigationTarget
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import com.aicode.feature.editor.domain.lsp.LspStatus
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.FileReadTooLargeException
import com.aicode.feature.workspace.domain.WorkspacePathMapper
import com.aicode.feature.workspace.domain.model.Workspace
import com.aicode.feature.workspace.domain.sha256Fingerprint
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext

/** 顶部文件标签的展示状态；只包含 UI 需要的数据，不包含编辑器 View/Language。 */
data class EditorTabUiState(
    val id: String,
    val path: String,
    val fileName: String,
    val dirty: Boolean,
    val active: Boolean,
    val loading: Boolean,
    val saving: Boolean,
    val available: Boolean
)

/** 一次显式行列定位请求；requestId 变化保证同一行列可以重复触发。 */
data class EditorReveal(val line: Int, val column: Int, val requestId: Long)

/** 编辑器页状态。 */
sealed interface EditorUiState {
    data object Empty : EditorUiState
    data object Loading : EditorUiState

    data class Success(
        /** 后端 + 工作区 + 路径 + 本次内容代次，AndroidView 与 LSP 都以它为准。 */
        val identity: EditorDocumentIdentity,
        /** 该文档自己的 Sora Content：切换标签时不重建，原生撤销/重做与选区随它保留。 */
        val content: Content,
        val scopeName: String?,
        val completionWords: List<String> = emptyList(),
        val fileUnavailable: Boolean = false,
        val reveal: EditorReveal? = null,
        val viewportLine: Int = 0,
        val scrollX: Int? = null,
        val scrollY: Int? = null,
        val selectionStart: Int? = null,
        val selectionEnd: Int? = null
    ) : EditorUiState

    data class TooLarge(val sizeBytes: Long) : EditorUiState
    data object Binary : EditorUiState
    data object Unavailable : EditorUiState
    data class Error(val detail: String?) : EditorUiState
}

/** 保存结果。 */
private sealed interface SaveResult {
    data class Success(val savedText: String, val revision: Long, val fingerprint: String) : SaveResult
    data class Conflict(val diskContent: String, val fingerprint: String) : SaveResult
    data class Error(val detail: String?) : SaveResult
    data object Unavailable : SaveResult
}

/** 根级 EditorDocumentDialogs 展示的确认状态；编辑器不在前台时也必须能完成。 */
sealed interface EditorDialogState {
    data class CloseTab(val tabId: String, val fileName: String) : EditorDialogState
    data class CloseTabs(val tabIds: List<String>, val dirtyFileNames: List<String>) : EditorDialogState
    data class WorkspaceSwitch(val dirtyFileNames: List<String>) : EditorDialogState
    data class SaveConflict(
        val tabId: String,
        val fileName: String,
        val diskContent: String,
        val localContent: String,
        val fingerprint: String,
        val revision: Long,
        val closeAfterSave: Boolean = false
    ) : EditorDialogState
}

/** 编辑器级一次性提示，由常驻根节点的 EditorDocumentDialogs 消费。 */
sealed interface EditorEvent {
    data object Saved : EditorEvent
    data class SaveFailed(val detail: String?) : EditorEvent
    data object FileUnavailable : EditorEvent
    data object EditsChanged : EditorEvent
}

@HiltViewModel
class CodeEditorViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val fileAccess: FileAccessProvider,
    private val editorSettings: EditorSettingsRepository,
    private val versions: FileVersionRegistry,
    private val pluginLanguages: PluginLanguageRegistry,
    private val pluginCompletions: PluginCompletionRegistry,
    private val workspaces: WorkspaceRepository,
    private val backends: ExecutionBackendRegistry,
    private val lsp: LspCoordinator
) : ViewModel() {

    private enum class LoadStatus { LOADING, READY, TOO_LARGE, BINARY, ERROR }

    private sealed interface LoadOutcome {
        data class Ready(
            val text: String,
            val content: Content,
            val scopeName: String?,
            val completionWords: List<String>,
            val fingerprint: String,
            val fileIdentity: FileIdentity
        ) : LoadOutcome

        data class TooLarge(val sizeBytes: Long) : LoadOutcome
        data object Binary : LoadOutcome
        data object Unavailable : LoadOutcome
        data class Error(val detail: String?) : LoadOutcome
    }

    private data class Viewport(
        val line: Int,
        val scrollX: Int,
        val scrollY: Int,
        val selectionStart: Int,
        val selectionEnd: Int
    )

    private data class WorkspaceChange(val scope: String, val onApproved: () -> Unit)

    private data class FileIdentity(val provider: FileAccessProvider, val path: String)

    private class Document(
        val tabId: String,
        /** 容器/显示路径；读写与 LSP 都用它，异常路径不会因为工作区切换被重新解释。 */
        val path: String,
        val binding: BackendExecutionBinding,
        val workspace: Workspace?,
        val execution: CoroutineContext
    ) {
        var loadGeneration = 0L
        var contentGeneration = 0L
        var status = LoadStatus.LOADING
        var loadError: String? = null
        var content: Content? = null
        var scopeName: String? = null
        var completionWords: List<String> = emptyList()
        var baseline = ""
        var fingerprint: String? = null
        var fileIdentity: FileIdentity? = null
        var revision = 0L
        var dirty = false
        var saving = false
        var fileUnavailable = false
        var tooLargeBytes = 0L
        var viewport: Viewport? = null
        var pendingReveal: EditorReveal? = null

        val fileName: String
            get() = path.trimEnd('/').substringAfterLast('/').ifBlank { path }

        val identity: EditorDocumentIdentity?
            get() {
                if (content == null || status != LoadStatus.READY) return null
                return EditorDocumentIdentity(
                    backendInstanceId = binding.instanceId,
                    backendId = binding.backendId,
                    environmentCacheKey = binding.environmentCacheKey,
                    workspaceInstanceId = workspace?.instanceId,
                    workspacePath = workspace?.path,
                    path = path,
                    loadToken = contentGeneration
                )
            }
    }

    private val _uiState = MutableStateFlow<EditorUiState>(EditorUiState.Empty)
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _tabs = MutableStateFlow<List<EditorTabUiState>>(emptyList())
    /** 当前后端 + 工作区作用域内的标签；其他环境切走的草稿保留在内存，但不混进这里。 */
    val tabs: StateFlow<List<EditorTabUiState>> = _tabs.asStateFlow()

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    private val _dialog = MutableStateFlow<EditorDialogState?>(null)
    internal val dialog: StateFlow<EditorDialogState?> = _dialog.asStateFlow()

    private val _events = MutableSharedFlow<EditorEvent>(extraBufferCapacity = 8)
    internal val events: SharedFlow<EditorEvent> = _events.asSharedFlow()

    val settings: StateFlow<EditorSettings> = editorSettings.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EditorSettings())

    fun selectShortcutBarGroup(groupId: String) {
        viewModelScope.launch { editorSettings.setActiveShortcutGroup(groupId) }
    }

    private val documents = LinkedHashMap<String, Document>()
    private var nextTabOrdinal = 0L
    private var nextContentGeneration = 0L
    private var nextRevealId = 0L
    private var activeTabId: String? = null
    @Volatile private var activeRevision = 0L
    private val activeByScope = HashMap<String, String>()
    private var lastScopeKey: String? = null
    private var pendingWorkspaceChange: WorkspaceChange? = null
    /** 批量关闭保存进行中；期间拒绝新的关闭/切换请求。 */
    private var pendingCloseTabs: Set<String>? = null

    private val navigationHistory = EditorNavigationHistory()

    private val _lspState = MutableStateFlow<LspDocumentState?>(null)
    val lspState: StateFlow<LspDocumentState?> = _lspState.asStateFlow()

    @Volatile private var lspSession: LspDocumentSession? = null
    @Volatile private var lspDocumentId: String? = null
    private var lspStateJob: Job? = null
    private var lspTextProvider: (() -> String?)? = null
    private var lastEditElapsedMs = 0L
    private val syncSignals = Channel<Unit>(Channel.CONFLATED)

    init {
        viewModelScope.launch {
            for (ignored in syncSignals) {
                val wait = LSP_SYNC_DEBOUNCE_MS - (SystemClock.uptimeMillis() - lastEditElapsedMs)
                if (wait > 0) delay(wait)
                syncLatestBuffer()
            }
        }
        viewModelScope.launch { backends.activeBackend.collect { refreshScopeState() } }
        viewModelScope.launch { backends.backends.collect { refreshScopeState() } }
        viewModelScope.launch { workspaces.current.collect { refreshScopeState() } }
    }

    /**
     * 打开/复用当前环境 + 工作区下的文件。
     *
     * 同步阶段就发布标签，宿主可立即显示编辑器；异步加载完成只更新这份标签，
     * 不会把已经切到别的标签的激活目标抢回来。
     */
    fun openFile(path: String, line: Int = 0, column: Int = 0) {
        val raw = path.trim()
        if (raw.isEmpty()) return
        val backend = backends.currentBackend()
        val workspace = workspaces.activeWorkspace()?.takeIf { it.instanceId == backend.instanceId }
        val normalized = normalizeEditorRequestedPath(raw, workspace?.path)
        if (normalized.isEmpty()) return
        val binding = BackendExecutionBinding(backend, workspace)
        val needsWorkspace = isWorkspaceScopedPath(normalized)
        val explicitLocation = line > 0 || column > 0
        val reveal = if (explicitLocation) {
            EditorReveal(
                line = line.coerceAtLeast(0),
                column = column.coerceAtLeast(0),
                requestId = ++nextRevealId
            )
        } else null

        val existing = documents.values.firstOrNull { doc ->
            isScopeCurrent(doc) && doc.path == normalized
        }
        if (existing != null) {
            activateDocument(existing, reveal)
            return
        }

        val doc = Document(
            tabId = "tab-${++nextTabOrdinal}",
            path = normalized,
            binding = binding,
            workspace = workspace,
            execution = BackendExecutionContext.bind(backend, workspace)
        )
        doc.pendingReveal = reveal
        documents[doc.tabId] = doc
        val scope = scopeKey(binding, workspace)
        activeByScope[scope] = doc.tabId
        endLsp()
        activeTabId = doc.tabId
        publishTabs()
        publishSaving()

        if (needsWorkspace && workspace == null) {
            doc.status = LoadStatus.ERROR
            doc.fileUnavailable = true
            doc.loadError = null
            publishUiState()
            publishTabs()
            return
        }

        publishUiState()
        startLoad(doc, keepContentOnFailure = false)
    }

    /** 点击标签只切激活目标；不改变行列，也不重新定位。 */
    internal fun activateTab(tabId: String) {
        val doc = documents[tabId] ?: return
        if (!isScopeCurrent(doc)) return
        activateDocument(doc, reveal = null)
    }

    private fun activateDocument(doc: Document, reveal: EditorReveal?) {
        if (reveal != null) doc.pendingReveal = reveal
        if (activeTabId != doc.tabId) endLsp()
        activeByScope[scopeKey(doc.binding, doc.workspace)] = doc.tabId
        activeTabId = doc.tabId
        publishUiState()
        publishTabs()
        publishSaving()
    }

    internal fun requestCloseTab(tabId: String) {
        val doc = documents[tabId] ?: return
        if (!isScopeCurrent(doc) || doc.saving) return
        if (_dialog.value != null || pendingCloseTabs != null) return
        if (doc.dirty) {
            _dialog.value = EditorDialogState.CloseTab(doc.tabId, doc.path)
        } else {
            closeDocument(doc)
        }
    }

    internal fun requestCloseOtherTabs(tabId: String) {
        val visible = currentScopeDocuments()
        if (visible.none { it.tabId == tabId }) return
        requestCloseTabs(visible.mapNotNull { doc -> doc.tabId.takeIf { it != tabId } })
    }

    internal fun requestCloseTabsToLeft(tabId: String) {
        val visible = currentScopeDocuments()
        val index = visible.indexOfFirst { it.tabId == tabId }
        if (index > 0) requestCloseTabs(visible.take(index).map { it.tabId })
    }

    internal fun requestCloseTabsToRight(tabId: String) {
        val visible = currentScopeDocuments()
        val index = visible.indexOfFirst { it.tabId == tabId }
        if (index in 0 until visible.lastIndex) {
            requestCloseTabs(visible.drop(index + 1).map { it.tabId })
        }
    }

    internal fun requestCloseAllTabs() {
        requestCloseTabs(currentScopeDocuments().map { it.tabId })
    }

    /** 批量关闭入口：全部干净直接关，有脏标签则先确认保存或放弃。 */
    private fun requestCloseTabs(tabIds: List<String>) {
        if (_dialog.value != null || pendingWorkspaceChange != null || pendingCloseTabs != null) return
        val ids = tabIds.toSet()
        if (ids.isEmpty()) return
        val targets = currentScopeDocuments().filter { it.tabId in ids && !it.saving }
        if (targets.isEmpty()) return
        val dirty = targets.filter { it.dirty }
        if (dirty.isEmpty()) {
            closeDocuments(targets)
        } else {
            _dialog.value = EditorDialogState.CloseTabs(
                tabIds = targets.map { it.tabId },
                dirtyFileNames = dirty.map { it.path }
            )
        }
    }

    internal fun confirmCloseAndSave() {
        val pending = _dialog.value as? EditorDialogState.CloseTab ?: return
        val doc = documents[pending.tabId] ?: run {
            _dialog.value = null
            return
        }
        _dialog.value = null
        viewModelScope.launch {
            if (!doc.dirty) {
                closeDocumentIfPresent(doc)
                return@launch
            }
            saveDocument(doc, closeAfterSave = true)
        }
    }

    internal fun confirmCloseDiscard() {
        val pending = _dialog.value as? EditorDialogState.CloseTab ?: return
        _dialog.value = null
        documents[pending.tabId]?.let(::closeDocumentIfPresent)
    }

    /** 批量关闭：逐个保存脏标签，全部成功后再关闭；任一失败/冲突/重新编辑则中止并保留标签。 */
    internal fun confirmCloseTabsAndSave() {
        val pending = _dialog.value as? EditorDialogState.CloseTabs ?: return
        _dialog.value = null
        val targets = pending.tabIds.mapNotNull { documents[it] }
            .filter { isScopeCurrent(it) && !it.saving }
        if (targets.isEmpty()) return
        if (targets.none { it.dirty }) {
            closeDocuments(targets)
            return
        }
        pendingCloseTabs = targets.mapTo(HashSet()) { it.tabId }
        viewModelScope.launch {
            try {
                for (doc in targets.filter { it.dirty }) {
                    if (pendingCloseTabs == null) return@launch
                    if (documents[doc.tabId] !== doc || !isScopeCurrent(doc) || doc.saving) {
                        pendingCloseTabs = null
                        return@launch
                    }
                    val snapshot = doc.content?.toString() ?: run {
                        pendingCloseTabs = null
                        _events.tryEmit(EditorEvent.SaveFailed(null))
                        return@launch
                    }
                    val revision = doc.revision
                    val result = persistDocument(doc, snapshot, revision)
                    if (pendingCloseTabs == null) return@launch
                    if (result !is SaveResult.Success) {
                        pendingCloseTabs = null
                        reportSaveResult(doc, snapshot, revision, result, closeAfterSave = false)
                        return@launch
                    }
                    if (!isSameEditorContent(doc, snapshot, revision)) {
                        pendingCloseTabs = null
                        _events.tryEmit(EditorEvent.EditsChanged)
                        return@launch
                    }
                }
                pendingCloseTabs = null
                val closing = pending.tabIds.mapNotNull { documents[it] }
                    .filter { isScopeCurrent(it) && !it.dirty && !it.saving }
                closeDocuments(closing)
            } catch (e: CancellationException) {
                pendingCloseTabs = null
                throw e
            }
        }
    }

    internal fun confirmCloseTabsDiscard() {
        val pending = _dialog.value as? EditorDialogState.CloseTabs ?: return
        _dialog.value = null
        closeDocuments(
            pending.tabIds.mapNotNull { documents[it] }
                .filter { isScopeCurrent(it) && !it.saving }
        )
    }

    internal fun dismissDialog() {
        _dialog.value = null
        pendingWorkspaceChange = null
    }

    internal fun confirmWorkspaceSwitchAndSave() {
        if (_dialog.value !is EditorDialogState.WorkspaceSwitch) return
        val request = pendingWorkspaceChange ?: return
        _dialog.value = null
        viewModelScope.launch {
            val dirtyDocs = currentScopeDocuments().filter { it.dirty }
            for (doc in dirtyDocs) {
                if (!isCurrent(request)) return@launch
                val snapshot = doc.content?.toString() ?: run {
                    pendingWorkspaceChange = null
                    _events.tryEmit(EditorEvent.SaveFailed(null))
                    return@launch
                }
                val revision = doc.revision
                val result = persistDocument(doc, snapshot, revision)
                if (!isCurrent(request)) return@launch
                if (result !is SaveResult.Success) {
                    pendingWorkspaceChange = null
                    reportSaveResult(doc, snapshot, revision, result, closeAfterSave = false)
                    return@launch
                }
                if (!isSameEditorContent(doc, snapshot, revision)) {
                    pendingWorkspaceChange = null
                    _events.tryEmit(EditorEvent.EditsChanged)
                    return@launch
                }
            }
            if (!isCurrent(request)) return@launch
            if (currentScopeDocuments().any { it.dirty || it.saving }) {
                pendingWorkspaceChange = null
                _events.tryEmit(EditorEvent.EditsChanged)
                return@launch
            }
            commitWorkspaceChange(request)
        }
    }

    internal fun confirmWorkspaceSwitchDiscard() {
        if (_dialog.value !is EditorDialogState.WorkspaceSwitch) return
        pendingWorkspaceChange?.let(::commitWorkspaceChange)
    }

    internal fun overwriteConflictedSave() {
        val conflict = _dialog.value as? EditorDialogState.SaveConflict ?: return
        _dialog.value = null
        val doc = documents[conflict.tabId] ?: return
        if (!isSameEditorContent(doc, conflict.localContent, conflict.revision)) {
            _events.tryEmit(EditorEvent.EditsChanged)
            return
        }
        viewModelScope.launch {
            saveDocument(doc, conflict.closeAfterSave, conflict.fingerprint)
        }
    }

    internal fun reloadConflictedDocument() {
        val conflict = _dialog.value as? EditorDialogState.SaveConflict ?: return
        _dialog.value = null
        val doc = documents[conflict.tabId] ?: return
        if (!isSameEditorContent(doc, conflict.localContent, conflict.revision)) {
            _events.tryEmit(EditorEvent.EditsChanged)
        } else if (conflict.closeAfterSave) {
            closeDocumentIfPresent(doc)
        } else {
            startLoad(doc, keepContentOnFailure = true)
        }
    }

    /**
     * 主动切换工作区：当前作用域的所有脏标签统一处理。全部保存成功（或用户明确放弃）
     * 才执行回调；失败、冲突或保存期间又有编辑都不继续。其他作用域的草稿不在这里清理。
     */
    fun requestWorkspaceChange(onApproved: () -> Unit) {
        if (_dialog.value != null || pendingWorkspaceChange != null || pendingCloseTabs != null) return
        val documents = currentScopeDocuments()
        val request = WorkspaceChange(currentScopeKey(), onApproved)
        val dirty = documents.filter { it.dirty || it.saving }
        pendingWorkspaceChange = request
        if (dirty.isEmpty()) {
            commitWorkspaceChange(request)
        } else {
            _dialog.value = EditorDialogState.WorkspaceSwitch(dirty.map { it.path })
        }
    }

    private fun isCurrent(request: WorkspaceChange): Boolean =
        pendingWorkspaceChange === request && request.scope == currentScopeKey()

    private fun commitWorkspaceChange(request: WorkspaceChange) {
        if (!isCurrent(request)) return
        _dialog.value = null
        pendingWorkspaceChange = null
        if (currentScopeDocuments().any { it.saving }) {
            _events.tryEmit(EditorEvent.SaveFailed(null))
            return
        }
        val current = currentScopeDocuments()
        val closingIds = current.mapTo(HashSet()) { it.tabId }
        endLsp()
        navigationHistory.clear()
        current.forEach { documents.remove(it.tabId) }
        if (activeTabId in closingIds) activeTabId = null
        val scope = currentScopeKey()
        activeByScope.remove(scope)
        publishUiState()
        publishTabs()
        publishSaving()
        request.onApproved()
    }

    fun currentRevision(): Long = activeRevision

    /** 每次 ContentChangeEvent（输入/撤销/重做/插件编辑）在主线程调用。 */
    fun markEdited(documentId: String) {
        val document = documents.values.firstOrNull { it.identity?.id == documentId } ?: return
        document.revision++
        val wasDirty = document.dirty
        document.dirty = document.content?.toString() != document.baseline
        if (document.dirty != wasDirty) publishTabs()
        if (document === activeDocument()) activeRevision = document.revision
        val session = lspSession
        if (session != null && lspDocumentId == documentId) {
            session.changed(document.revision)
            lastEditElapsedMs = SystemClock.uptimeMillis()
            syncSignals.trySend(Unit)
        }
    }

    /**
     * 编辑器真正进入组合后启动 LSP。必须等设置读到真实值；只允许当前作用域的文档。
     */
    fun beginLsp(documentId: String, textProvider: () -> String?) {
        val target = activeDocument()?.takeIf { it.identity?.id == documentId } ?: return
        val currentSettings = settings.value
        if (!currentSettings.loaded || !currentSettings.lspEnabled) return
        if (lspDocumentId == documentId && lspSession != null) {
            lspTextProvider = textProvider
            return
        }
        endLsp()
        val initialText = textProvider() ?: target.content?.toString() ?: return
        val session = runCatching { lsp.attach(target.binding, target.path, initialText) }
            .onFailure { FileLogger.w(TAG, "启动 LSP 会话失败: ${it.javaClass.simpleName}") }
            .getOrNull() ?: return
        lspSession = session
        lspDocumentId = documentId
        lspTextProvider = textProvider
        lspStateJob = viewModelScope.launch {
            session.state.collect { next ->
                if (lspSession === session) _lspState.value = next
            }
        }
        val currentRevision = target.revision
        if (currentRevision > 0) {
            session.changed(currentRevision)
            lastEditElapsedMs = SystemClock.uptimeMillis()
            syncSignals.trySend(Unit)
        }
    }

    /** 编辑器离开组合/切换文档/关闭设置时调用；宽屏 ViewModel 常驻，不能靠 onCleared。 */
    fun endLsp(documentId: String? = null) {
        if (documentId != null && lspDocumentId != null && lspDocumentId != documentId) return
        lspTextProvider = null
        val job = lspStateJob
        lspStateJob = null
        val session = lspSession
        lspSession = null
        lspDocumentId = null
        _lspState.value = null
        job?.cancel()
        runCatching { session?.close() }
    }

    fun chooseLspServer(server: LspServerSpec) {
        lspSession?.choose(server.id, server.pluginRevision)
    }

    fun retryLsp() {
        lspSession?.retry()
    }

    fun installLspServer() {
        lspSession?.install()
    }

    fun prepareLspContainer() {
        lspSession?.prepareContainer()
    }

    /**
     * 在 Sora 的补全线程内阻塞等待语义候选，最多 [LSP_COMPLETION_BUDGET_MS]。
     * 超时/失败/非当前文档返回 null，由语言层回落到原有词表。
     */
    fun completeLspBlocking(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String?
    ): List<LspCompletion>? {
        val session = lspSession ?: return null
        if (lspDocumentId != documentId) return null
        val state = _lspState.value ?: return null
        if (state.status != LspStatus.READY || state.capabilities?.completion != true) return null
        val result = runBlocking {
            withTimeoutOrNull(LSP_COMPLETION_BUDGET_MS) {
                runCatching { session.completion(text, revision, position, triggerCharacter) }
                    .getOrDefault(emptyList())
            }
        }
        if (lspSession !== session || lspDocumentId != documentId || activeRevision != revision) return null
        return result?.takeIf { it.isNotEmpty() }
    }

    suspend fun hoverLsp(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition
    ): String? {
        val session = lspSession ?: return null
        if (lspDocumentId != documentId) return null
        val result = withTimeoutOrNull(LSP_HOVER_TIMEOUT_MS) {
            runCatching { session.hover(text, revision, position) }.getOrNull()
        }
        if (lspSession !== session || documentId != lspDocumentId || revision != documentRevision(documentId)) return null
        return result
    }

    suspend fun definitionLsp(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition
    ): List<LspNavigationTarget> {
        val session = lspSession ?: return emptyList()
        if (lspDocumentId != documentId) return emptyList()
        val result = withTimeoutOrNull(LSP_DEFINITION_TIMEOUT_MS) {
            runCatching { session.definition(text, revision, position) }.getOrDefault(emptyList())
        } ?: emptyList()
        if (lspSession !== session || documentId != lspDocumentId || revision != documentRevision(documentId)) return emptyList()
        return result
    }

    fun isCurrentDocument(documentId: String): Boolean =
        activeDocument()?.identity?.id == documentId

    fun isSamePathAsCurrent(documentId: String, targetPath: String): Boolean {
        val target = documents.values.firstOrNull { it.identity?.id == documentId } ?: return false
        if (target !== activeDocument()) return false
        val normalized = normalizeEditorRequestedPath(targetPath, target.workspace?.path)
        return target.path == normalized
    }

    /** 当前活动文档的固定执行上下文，供 Markdown 预览读取附件。 */
    internal val documentExecution: CoroutineContext
        get() = requireNotNull(activeDocument()) { "No active editor document" }.execution

    internal fun canReturnToSource(): Boolean {
        val doc = activeDocument() ?: return false
        return navigationHistory.canReturnFrom(doc.path)
    }

    internal fun recordNavigationSource(source: EditorLocation, targetPath: String) {
        val doc = activeDocument() ?: return
        navigationHistory.record(source, normalizeEditorRequestedPath(targetPath, doc.workspace?.path))
    }

    internal fun takeReturnSource(): EditorLocation? {
        val doc = activeDocument() ?: return null
        return navigationHistory.popSource(doc.path)
    }

    internal fun storeViewport(
        documentId: String,
        offsetX: Int,
        offsetY: Int,
        firstVisibleLine: Int,
        selectionStart: Int,
        selectionEnd: Int
    ) {
        val doc = documents.values.firstOrNull { it.identity?.id == documentId } ?: return
        doc.viewport = Viewport(firstVisibleLine, offsetX, offsetY, selectionStart, selectionEnd)
    }

    internal fun consumeReveal(documentId: String, requestId: Long) {
        val doc = documents.values.firstOrNull { it.identity?.id == documentId } ?: return
        if (doc.pendingReveal?.requestId != requestId) return
        doc.pendingReveal = null
        if (doc === activeDocument()) publishUiStateIfActive()
    }

    private fun documentRevision(documentId: String): Long =
        documents.values.firstOrNull { it.identity?.id == documentId }?.revision ?: 0L

    private suspend fun syncLatestBuffer() {
        while (true) {
            val session = lspSession ?: return
            val documentId = lspDocumentId ?: return
            val document = documents.values.firstOrNull { it.identity?.id == documentId } ?: return
            val snapshotRevision = document.revision
            val provider = lspTextProvider ?: return
            val text = withContext(Dispatchers.Main.immediate) { provider() } ?: return
            if (snapshotRevision != document.revision || documentId != lspDocumentId || session !== lspSession) return
            runCatching { session.sync(text, snapshotRevision) }
                .onFailure { FileLogger.w(TAG, "LSP 同步失败: ${it.javaClass.simpleName}") }
            if (snapshotRevision == document.revision) return
        }
    }

    internal fun saveActiveDocument() {
        val doc = activeDocument() ?: return
        if (doc.saving || !doc.dirty || pendingWorkspaceChange != null || pendingCloseTabs != null) return
        viewModelScope.launch { saveDocument(doc) }
    }

    private suspend fun saveDocument(doc: Document, closeAfterSave: Boolean = false, expected: String? = null) {
        val snapshot = doc.content?.toString() ?: return
        val revision = doc.revision
        val result = persistDocument(doc, snapshot, revision, expected)
        reportSaveResult(doc, snapshot, revision, result, closeAfterSave)
    }

    private fun reportSaveResult(
        doc: Document,
        snapshot: String,
        revision: Long,
        result: SaveResult,
        closeAfterSave: Boolean
    ) {
        if (documents[doc.tabId] !== doc || !isScopeCurrent(doc)) return
        when (result) {
            is SaveResult.Success -> when {
                !closeAfterSave -> _events.tryEmit(EditorEvent.Saved)
                isSameEditorContent(doc, snapshot, revision) -> closeDocumentIfPresent(doc)
                else -> _events.tryEmit(EditorEvent.EditsChanged)
            }
            is SaveResult.Conflict -> if (_dialog.value == null) {
                _dialog.value = EditorDialogState.SaveConflict(
                    doc.tabId, doc.path, result.diskContent, snapshot, result.fingerprint, revision, closeAfterSave
                )
            } else {
                _events.tryEmit(EditorEvent.SaveFailed(null))
            }
            SaveResult.Unavailable -> emitUnavailable(doc)
            is SaveResult.Error -> _events.tryEmit(EditorEvent.SaveFailed(result.detail))
        }
    }

    private suspend fun persistDocument(
        doc: Document,
        snapshot: String,
        revision: Long,
        expected: String? = null
    ): SaveResult {
        if (documents[doc.tabId] !== doc || !isScopeCurrent(doc)) return SaveResult.Unavailable
        if (doc.saving) return SaveResult.Error(null)
        val baseline = expected ?: doc.fingerprint ?: return SaveResult.Unavailable
        val fileIdentity = doc.fileIdentity ?: return SaveResult.Unavailable
        val session = lspSession?.takeIf { lspDocumentId == doc.identity?.id }
        doc.saving = true
        publishTabs()
        publishSaving()
        try {
            val result = withContext(Dispatchers.IO + doc.execution) {
                try {
                    persistBlocking(doc, snapshot, revision, baseline, fileIdentity)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FileLogger.w(TAG, "保存文件失败: ${doc.path}", e)
                    SaveResult.Error(e.message)
                }
            }
            applyPersistResult(doc, result)
            if (result is SaveResult.Success && session != null && lspSession === session) {
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching {
                        withTimeoutOrNull(LSP_SAVED_TIMEOUT_MS) {
                            session.saved(result.savedText, result.revision)
                        }
                    }
                }
            }
            return result
        } finally {
            doc.saving = false
            publishTabs()
            publishSaving()
        }
    }

    private fun persistBlocking(
        doc: Document,
        snapshot: String,
        revision: Long,
        baseline: String,
        fileIdentity: FileIdentity
    ): SaveResult {
        val path = doc.path
        if (!isScopeCurrent(doc) || !fileAccess.isFile(path) || identifyFile(path) != fileIdentity) {
            return SaveResult.Unavailable
        }
        val disk = fileAccess.readBytes(path, MAX_EDITABLE_BYTES)
        val current = sha256Fingerprint(disk)
        if (current != baseline) {
            return if (looksBinary(disk)) SaveResult.Unavailable else SaveResult.Conflict(disk.toString(Charsets.UTF_8), current)
        }
        if (!isScopeCurrent(doc) || !fileAccess.isFile(path) || identifyFile(path) != fileIdentity) {
            return SaveResult.Unavailable
        }
        fileAccess.writeFile(path, snapshot)
        val fingerprint = sha256Fingerprint(snapshot.toByteArray(Charsets.UTF_8))
        runCatching { versions.recordExternal(fileAccess.toDisplayPath(path), fingerprint) }
        return SaveResult.Success(snapshot, revision, fingerprint)
    }

    private fun applyPersistResult(doc: Document, result: SaveResult) {
        if (documents[doc.tabId] !== doc) return
        when (result) {
            is SaveResult.Success -> {
                doc.baseline = result.savedText
                doc.fingerprint = result.fingerprint
                doc.fileUnavailable = false
                doc.dirty = doc.content?.toString() != result.savedText
                if (doc === activeDocument()) publishUiStateIfActive()
            }
            is SaveResult.Unavailable -> {
                doc.fileUnavailable = true
                publishTabs()
                if (doc === activeDocument()) publishUiStateIfActive()
            }
            else -> Unit
        }
    }

    private fun startLoad(doc: Document, keepContentOnFailure: Boolean) {
        val previousId = doc.identity?.id
        if (previousId != null && lspDocumentId == previousId) endLsp()
        doc.loadGeneration++
        val generation = doc.loadGeneration
        doc.status = LoadStatus.LOADING
        doc.loadError = null
        doc.fileUnavailable = false
        publishTabs()
        if (doc === activeDocument()) publishUiState()
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO + doc.execution) {
                try {
                    readDocument(doc)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: FileReadTooLargeException) {
                    LoadOutcome.TooLarge(MAX_EDITABLE_BYTES)
                } catch (e: Exception) {
                    FileLogger.w(TAG, "打开文件失败: ${doc.path}", e)
                    LoadOutcome.Error(e.message)
                }
            }
            if (documents[doc.tabId] !== doc || doc.loadGeneration != generation) return@launch
            applyLoadOutcome(doc, outcome, keepContentOnFailure)
        }
    }

    private fun identifyFile(path: String): FileIdentity =
        FileIdentity(fileAccess.backendFor(path), fileAccess.resolvePath(path))

    private fun readDocument(doc: Document): LoadOutcome {
        if (!isScopeCurrent(doc) || !fileAccess.isFile(doc.path)) return LoadOutcome.Unavailable
        val fileIdentity = identifyFile(doc.path)
        val size = fileAccess.fileSize(doc.path)
        if (size > MAX_EDITABLE_BYTES) return LoadOutcome.TooLarge(size)
        val bytes = fileAccess.readBytes(doc.path, MAX_EDITABLE_BYTES)
        if (!isScopeCurrent(doc) || identifyFile(doc.path) != fileIdentity) return LoadOutcome.Unavailable
        if (looksBinary(bytes)) return LoadOutcome.Binary
        TextMateSetup.ensureInitialized(context)
        pluginLanguages.refresh()
        val text = bytes.toString(Charsets.UTF_8)
        val scope = TextMateSetup.scopeNameFor(doc.path) ?: pluginLanguages.scopeFor(doc.path)
        if (scope != null) {
            runCatching { TextMateLanguage.create(scope, true).destroy() }
        }
        val completionWords = if (scope != null) {
            runCatching {
                (EditorCompletions.wordsFor(scope) + pluginCompletions.wordsFor(doc.path)).distinct()
            }.getOrDefault(emptyList())
        } else emptyList()
        if (!isScopeCurrent(doc)) return LoadOutcome.Unavailable
        return LoadOutcome.Ready(
            text = text,
            content = Content(text),
            scopeName = scope,
            completionWords = completionWords,
            fingerprint = sha256Fingerprint(bytes),
            fileIdentity = fileIdentity
        )
    }

    private fun applyLoadOutcome(doc: Document, outcome: LoadOutcome, keepContentOnFailure: Boolean) {
        if (outcome is LoadOutcome.Ready) {
            val duplicate = documents.values.firstOrNull { other ->
                other !== doc && other.fileIdentity == outcome.fileIdentity && isScopeCurrent(other) && isScopeCurrent(doc)
            }
            if (duplicate != null) {
                documents.remove(doc.tabId)
                if (activeTabId == doc.tabId) activateDocument(duplicate, doc.pendingReveal) else publishTabs()
                return
            }
        }
        if (keepContentOnFailure && doc.content != null && outcome !is LoadOutcome.Ready) {
            doc.status = LoadStatus.READY
            doc.fileUnavailable = true
            publishTabs()
            if (doc === activeDocument()) publishUiState()
            return
        }
        when (outcome) {
            is LoadOutcome.Ready -> {
                doc.content = outcome.content
                doc.contentGeneration = ++nextContentGeneration
                doc.status = LoadStatus.READY
                doc.scopeName = outcome.scopeName
                doc.completionWords = outcome.completionWords
                doc.baseline = outcome.text
                doc.fingerprint = outcome.fingerprint
                doc.fileIdentity = outcome.fileIdentity
                doc.revision = 0L
                doc.dirty = false
                doc.fileUnavailable = false
                doc.loadError = null
                publishTabs()
                if (doc === activeDocument()) publishUiState()
            }
            is LoadOutcome.TooLarge -> {
                doc.status = LoadStatus.TOO_LARGE
                doc.tooLargeBytes = outcome.sizeBytes
                doc.content = null
                publishTabs()
                if (doc === activeDocument()) publishUiState()
            }
            LoadOutcome.Binary -> {
                doc.status = LoadStatus.BINARY
                doc.content = null
                publishTabs()
                if (doc === activeDocument()) publishUiState()
            }
            LoadOutcome.Unavailable -> {
                doc.fileUnavailable = true
                doc.status = LoadStatus.ERROR
                publishTabs()
                if (doc === activeDocument()) publishUiState()
            }
            is LoadOutcome.Error -> {
                doc.loadError = outcome.detail
                doc.status = LoadStatus.ERROR
                doc.content = null
                publishTabs()
                if (doc === activeDocument()) publishUiState()
            }
        }
    }

    private fun closeDocumentIfPresent(doc: Document) {
        if (documents[doc.tabId] === doc) closeDocument(doc)
    }

    /** 批量关闭：激活标签被关时优先落到左侧存活标签，否则取右侧；最后统一发布一次状态。 */
    private fun closeDocuments(targets: List<Document>) {
        val closing = targets.filter { documents[it.tabId] === it && !it.saving }
        if (closing.isEmpty()) return
        val closingIds = closing.mapTo(HashSet()) { it.tabId }
        val visible = currentScopeDocuments()
        if (activeTabId in closingIds) {
            val activeIndex = visible.indexOfFirst { it.tabId == activeTabId }
            val neighbor = if (activeIndex >= 0) {
                visible.take(activeIndex).lastOrNull { it.tabId !in closingIds }
                    ?: visible.drop(activeIndex + 1).firstOrNull { it.tabId !in closingIds }
            } else {
                visible.firstOrNull { it.tabId !in closingIds }
            }
            activeTabId = neighbor?.tabId
            val scope = scopeKey(closing.first().binding, closing.first().workspace)
            if (neighbor != null) {
                activeByScope[scope] = neighbor.tabId
            } else {
                activeByScope.remove(scope)
            }
        }
        closing.forEach { doc ->
            if (lspDocumentId == doc.identity?.id) endLsp()
            documents.remove(doc.tabId)
            doc.pendingReveal = null
        }
        publishUiState()
        publishTabs()
        publishSaving()
    }

    private fun closeDocument(doc: Document) {
        if (doc.saving) return
        val visible = currentScopeDocuments()
        val wasActive = activeTabId == doc.tabId
        if (wasActive) {
            val neighbor = closingTabNeighborId(visible.map { it.tabId }, doc.tabId)?.let(documents::get)
            activeTabId = neighbor?.tabId
            if (neighbor != null) {
                activeByScope[scopeKey(neighbor.binding, neighbor.workspace)] = neighbor.tabId
            } else {
                activeByScope.remove(scopeKey(doc.binding, doc.workspace))
            }
        }
        if (lspDocumentId == doc.identity?.id) endLsp()
        documents.remove(doc.tabId)
        if (doc.pendingReveal != null) doc.pendingReveal = null
        publishUiState()
        publishTabs()
        publishSaving()
    }

    private fun refreshScopeState() {
        val scope = currentScopeKey()
        val scopeChanged = lastScopeKey != null && lastScopeKey != scope
        if (lastScopeKey == null) lastScopeKey = scope
        if (scopeChanged) {
            _dialog.value = null
            pendingWorkspaceChange = null
            navigationHistory.clear()
            lastScopeKey = scope
        }
        val lspDoc = lspDocumentId?.let { id -> documents.values.firstOrNull { it.identity?.id == id } }
        if (lspDoc != null && !isScopeCurrent(lspDoc)) endLsp()
        val restored = activeByScope[scope]?.let { id -> documents[id]?.takeIf(::isScopeCurrent) }
            ?: activeTabId?.let { id -> documents[id]?.takeIf(::isScopeCurrent) }
        if (activeTabId != restored?.tabId) {
            activeTabId = restored?.tabId
            publishUiState()
        }
        publishTabs()
        publishSaving()
    }

    private fun activeDocument(): Document? {
        val id = activeTabId ?: return null
        val doc = documents[id] ?: return null
        return doc.takeIf(::isScopeCurrent)
    }

    private fun currentScopeDocuments(): List<Document> =
        documents.values.filter(::isScopeCurrent)

    private fun publishUiState() {
        val doc = activeDocument()
        activeRevision = doc?.revision ?: 0L
        _uiState.value = when {
            doc == null -> EditorUiState.Empty
            doc.status == LoadStatus.LOADING -> EditorUiState.Loading
            doc.status == LoadStatus.TOO_LARGE -> EditorUiState.TooLarge(doc.tooLargeBytes)
            doc.status == LoadStatus.BINARY -> EditorUiState.Binary
            doc.status == LoadStatus.ERROR && doc.fileUnavailable -> EditorUiState.Unavailable
            doc.status == LoadStatus.ERROR -> EditorUiState.Error(doc.loadError)
            else -> {
                val identity = doc.identity
                val content = doc.content
                if (identity == null || content == null) {
                    EditorUiState.Error(doc.loadError)
                } else {
                    EditorUiState.Success(
                        identity = identity,
                        content = content,
                        scopeName = doc.scopeName,
                        completionWords = doc.completionWords,
                        fileUnavailable = doc.fileUnavailable,
                        reveal = doc.pendingReveal,
                        viewportLine = doc.viewport?.line ?: 0,
                        scrollX = doc.viewport?.scrollX,
                        scrollY = doc.viewport?.scrollY,
                        selectionStart = doc.viewport?.selectionStart,
                        selectionEnd = doc.viewport?.selectionEnd
                    )
                }
            }
        }
    }

    private fun publishUiStateIfActive() {
        val doc = activeDocument()
        val state = _uiState.value as? EditorUiState.Success ?: return
        if (doc == null || doc.identity?.id != state.identity.id) return
        val content = doc.content ?: return
        _uiState.value = state.copy(
            content = content,
            scopeName = doc.scopeName,
            completionWords = doc.completionWords,
            fileUnavailable = doc.fileUnavailable,
            reveal = doc.pendingReveal,
            viewportLine = doc.viewport?.line ?: 0,
            scrollX = doc.viewport?.scrollX,
            scrollY = doc.viewport?.scrollY,
            selectionStart = doc.viewport?.selectionStart,
            selectionEnd = doc.viewport?.selectionEnd
        )
    }

    private fun publishTabs() {
        val visible = currentScopeDocuments()
        _tabs.value = visible.map { doc ->
            EditorTabUiState(
                id = doc.tabId,
                path = doc.path,
                fileName = doc.fileName,
                dirty = doc.dirty,
                active = doc.tabId == activeTabId,
                loading = doc.status == LoadStatus.LOADING,
                saving = doc.saving,
                available = !doc.fileUnavailable
            )
        }
    }

    private fun publishSaving() {
        _saving.value = activeDocument()?.saving == true
    }

    private fun currentScopeKey(): String {
        val backend = backends.currentBackend()
        val workspace = workspaces.activeWorkspace()?.takeIf { it.instanceId == backend.instanceId }
        return scopeKey(BackendExecutionBinding(backend, workspace), workspace)
    }

    private fun scopeKey(binding: BackendExecutionBinding, workspace: Workspace?): String =
        buildString {
            append(binding.instanceId)
            append('\u0000')
            append(binding.backendId)
            append('\u0000')
            append(binding.environmentCacheKey)
            append('\u0000')
            append(workspace?.instanceId.orEmpty())
            append('\u0000')
            append(workspace?.id.orEmpty())
            append('\u0000')
            append(workspace?.path.orEmpty())
        }

    private fun isScopeCurrent(doc: Document): Boolean {
        if (!doc.binding.isAvailable(backends)) return false
        val active = workspaces.activeWorkspace()
        val workspace = doc.workspace
        if (workspace == null) return active == null
        return active != null &&
            active.instanceId == workspace.instanceId &&
            active.id == workspace.id &&
            active.path == workspace.path
    }

    private fun isSameEditorContent(doc: Document, snapshot: String, revision: Long): Boolean =
        documents[doc.tabId] === doc &&
            doc.revision == revision &&
            doc.content?.toString() == snapshot

    private fun emitUnavailable(doc: Document) {
        doc.fileUnavailable = true
        publishTabs()
        if (doc === activeDocument()) publishUiStateIfActive()
        _events.tryEmit(EditorEvent.FileUnavailable)
    }

    override fun onCleared() {
        endLsp()
        documents.clear()
        navigationHistory.clear()
        super.onCleared()
    }

    private companion object {
        const val TAG = "CodeEditorViewModel"

        /** 全量读入内存，超过该体积拒绝打开以避免 OOM 与长时间卡顿。 */
        const val MAX_EDITABLE_BYTES = 2L * 1024 * 1024

        /** 二进制嗅探的采样字节数：与 git 一致，仅看开头一段。 */
        const val BINARY_SNIFF_BYTES = 8000

        /** 输入停顿约 150ms 后再把全文快照交给 LSP，避免每键全文拷贝。 */
        const val LSP_SYNC_DEBOUNCE_MS = 150L

        /** 补全在 Sora 补全线程内最多等这么久，超时回落原有词表。 */
        const val LSP_COMPLETION_BUDGET_MS = 250L
        const val LSP_HOVER_TIMEOUT_MS = 4_000L
        const val LSP_DEFINITION_TIMEOUT_MS = 5_000L
        const val LSP_SAVED_TIMEOUT_MS = 10_000L

        /** 二进制判定：开头采样段内出现 NUL 字节即视为二进制（文本文件不含 NUL，误判率极低）。 */
        fun looksBinary(bytes: ByteArray): Boolean {
            val limit = minOf(bytes.size, BINARY_SNIFF_BYTES)
            for (i in 0 until limit) {
                if (bytes[i].toInt() == 0) return true
            }
            return false
        }
    }
}

internal fun normalizeEditorRequestedPath(raw: String, workspacePath: String?): String {
    val path = raw.trim()
    val root = WorkspacePathMapper.CONTAINER_ROOT
    val workspace = workspacePath?.trimEnd('/').orEmpty()
    // link/.. 必须由后端按符号链接语义逐段解析。
    return when {
        path.isEmpty() -> ""
        workspace.isNotEmpty() && path == workspace -> root
        workspace.isNotEmpty() && path.startsWith("$workspace/") -> root + path.removePrefix(workspace)
        path.startsWith('/') || path.startsWith("~/") || path == "~" -> path
        else -> "$root/$path"
    }
}

internal fun isWorkspaceScopedPath(path: String): Boolean {
    val root = WorkspacePathMapper.CONTAINER_ROOT
    return path == root || path.startsWith("$root/")
}

internal fun closingTabNeighborId(tabIds: List<String>, closingId: String): String? {
    val index = tabIds.indexOf(closingId)
    if (index < 0) return null
    return when {
        index > 0 -> tabIds[index - 1]
        index + 1 < tabIds.size -> tabIds[index + 1]
        else -> null
    }
}