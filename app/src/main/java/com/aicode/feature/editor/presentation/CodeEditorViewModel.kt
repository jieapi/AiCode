package com.aicode.feature.editor.presentation

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.BackendExecutionBinding
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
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
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.WorkspacePathMapper
import com.aicode.feature.workspace.domain.model.Workspace
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** 编辑器页状态。 */
sealed interface EditorUiState {
    data object Loading : EditorUiState
    data class Success(
        /** 后端 + 工作区 + 路径 + 本次加载 token，AndroidView 与 LSP 都以它为准。 */
        val identity: EditorDocumentIdentity,
        val content: String,
        val scopeName: String?,
        val completionWords: List<String> = emptyList()
    ) : EditorUiState
    data class TooLarge(val sizeBytes: Long) : EditorUiState
    data object Binary : EditorUiState
    data class Error(val detail: String?) : EditorUiState
}

/** 保存结果，一次性事件，经 [CodeEditorViewModel.saveEvents] 下发。 */
sealed interface SaveResult {
    /** 真正落盘的快照及其 LSP revision；保存期间的新编辑不会混进这两个值。 */
    data class Success(val savedText: String, val revision: Long) : SaveResult

    /**
     * 磁盘上的内容在编辑器打开之后被改过（多半是 AI 会话写的），本次保存**未写入**。
     *
     * 携带磁盘当前内容供 UI 展示差异：不直接覆盖，也不直接丢弃用户的编辑，由用户选。
     *
     * @param diskContent 磁盘当前内容（可能是 AI 刚写进去的）
     */
    data class Conflict(val diskContent: String) : SaveResult

    data class Error(val detail: String?) : SaveResult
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

    private val _uiState = MutableStateFlow<EditorUiState>(EditorUiState.Loading)
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _saveEvents = Channel<SaveResult>(Channel.BUFFERED)
    val saveEvents = _saveEvents.receiveAsFlow()

    /** 是否正在写盘（远程模式下经 SFTP，耗时较长，供 UI 转圈）。 */
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    val settings: StateFlow<EditorSettings> = editorSettings.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EditorSettings())

    private class Document(
        val path: String,
        val backend: ExecutionBackend,
        val workspace: Workspace?,
        val loadToken: Long
    ) {
        val binding = BackendExecutionBinding(backend, workspace)
        val execution = BackendExecutionContext.bind(backend, workspace)
        val identity = EditorDocumentIdentity(
            backendInstanceId = binding.instanceId,
            backendId = binding.backendId,
            environmentCacheKey = binding.environmentCacheKey,
            workspaceInstanceId = workspace?.instanceId,
            workspacePath = workspace?.path,
            path = path,
            loadToken = loadToken
        )
        @Volatile var fingerprint: String? = null
    }

    @Volatile private var document: Document? = null
    private var nextLoadToken = 0L

    internal val documentExecution get() = checkNotNull(document).execution

    /** 当前文档的编辑 revision；只在主线程递增，LSP/插件/保存快照共用。 */
    @Volatile private var revision = 0L

    private val _lspState = MutableStateFlow<LspDocumentState?>(null)
    val lspState: StateFlow<LspDocumentState?> = _lspState.asStateFlow()

    @Volatile private var lspSession: LspDocumentSession? = null
    @Volatile private var lspDocumentId: String? = null
    private var lspStateJob: Job? = null
    private var lspTextProvider: (() -> String?)? = null
    private var lastEditElapsedMs = 0L
    private val syncSignals = Channel<Unit>(Channel.CONFLATED)

    init {
        // 合并 debounce：任何编辑都只把最新 buffer/revision 发给 LSP；sync 本身会丢弃过期快照。
        viewModelScope.launch {
            for (ignored in syncSignals) {
                val wait = LSP_SYNC_DEBOUNCE_MS - (SystemClock.uptimeMillis() - lastEditElapsedMs)
                if (wait > 0) delay(wait)
                syncLatestBuffer()
            }
        }
    }

    fun load(path: String) {
        val backend = backends.currentBackend()
        val workspace = workspaces.activeWorkspace()?.takeIf { it.instanceId == backend.instanceId }
        val current = document
        if (current != null && current.path == path && current.backend === backend && current.workspace == workspace) return
        val root = WorkspacePathMapper.CONTAINER_ROOT
        if (workspace == null && (path == root || path.startsWith("$root/"))) {
            document = null
            revision = 0L
            endLsp()
            _uiState.value = EditorUiState.Error(null)
            return
        }
        readDocument(Document(path, backend, workspace, ++nextLoadToken))
    }

    private fun readDocument(target: Document) {
        document = target
        revision = 0L
        endLsp()
        _uiState.value = EditorUiState.Loading
        val path = target.path
        viewModelScope.launch(Dispatchers.IO + target.execution) {
            val state = runCatching {
                if (!fileAccess.exists(path) || !fileAccess.isFile(path)) {
                    return@runCatching EditorUiState.Error(null)
                }
                val size = fileAccess.fileSize(path)
                if (size > MAX_EDITABLE_BYTES) {
                    return@runCatching EditorUiState.TooLarge(size)
                }
                val bytes = fileAccess.readBytes(path)
                if (looksBinary(bytes)) {
                    return@runCatching EditorUiState.Binary
                }
                // 语法包解析放在这里，确保 AndroidView factory 在主线程创建编辑器时 registry 已就绪。
                TextMateSetup.ensureInitialized(context)
                // 插件语法在打开文件时补注册；插件停用后这次 refresh 会移除其映射。
                pluginLanguages.refresh()
                val scope = TextMateSetup.scopeNameFor(path) ?: pluginLanguages.scopeFor(path)
                if (scope != null) {
                    // 预热 grammar：某种语法首次构造要编译大量正则，不在这里做就会压到主线程并拖后首次上色。
                    // 不将对象传给 UI：Language 绑编辑器生命周期，editor.release() 会连带销毁它，
                    // 跨重建复用已销毁实例会出问题——此处仅为把编译结果缓进 registry。
                    runCatching { TextMateLanguage.create(scope, true).destroy() }
                }
                val completionWords = if (scope != null) {
                    runCatching {
                        (EditorCompletions.wordsFor(scope) + pluginCompletions.wordsFor(path)).distinct()
                    }.getOrDefault(emptyList())
                } else emptyList()
                EditorUiState.Success(
                    identity = target.identity,
                    content = bytes.toString(Charsets.UTF_8),
                    scopeName = scope,
                    completionWords = completionWords
                ).also {
                    // 记下磁盘指纹：保存前据此判断「编辑器打开后文件是否被 AI/其他会话改过」。
                    target.fingerprint = runCatching { fileAccess.fingerprint(path) }.getOrNull()
                }
            }.getOrElse { e ->
                FileLogger.w(TAG, "打开文件失败: $path", e)
                EditorUiState.Error(e.message)
            }
            withContext(Dispatchers.Main) {
                if (document === target) _uiState.value = state
            }
        }
    }

    /** 当前文档的 revision；保存请求与补全点击校验都读它。 */
    fun currentRevision(): Long = revision

    /** 每次 ContentChangeEvent（输入/撤销/重做/插件编辑）在主线程调用。 */
    fun markEdited(documentId: String) {
        val state = _uiState.value as? EditorUiState.Success ?: return
        if (state.identity.id != documentId) return
        revision++
        val session = lspSession
        if (session != null && lspDocumentId == documentId) {
            session.changed(revision)
            lastEditElapsedMs = SystemClock.uptimeMillis()
            syncSignals.trySend(Unit)
        }
    }

    /**
     * 编辑器真正进入组合后启动 LSP。必须等设置读到真实值：默认 [EditorSettings] 的
     * lspEnabled=true 只是内存默认，用户可能已经关掉，提前 attach 会把全文发给服务器。
     */
    fun beginLsp(documentId: String, textProvider: () -> String?) {
        val state = _uiState.value as? EditorUiState.Success ?: return
        if (state.identity.id != documentId) return
        val currentSettings = settings.value
        if (!currentSettings.loaded || !currentSettings.lspEnabled) return
        val target = document ?: return
        if (target.identity.id != documentId) return
        if (lspDocumentId == documentId && lspSession != null) {
            lspTextProvider = textProvider
            return
        }
        endLsp()
        val initialText = textProvider() ?: state.content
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
        val currentRevision = revision
        if (currentRevision > 0) {
            // 设置晚到时用户可能已经改过内容；attach 用当前文本，这里把 revision 对齐后再同步一次。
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

    fun chooseLspServer(server: LspServerSpec?) {
        // 把用户看到的插件修订号一起交给会话，避免点击与接收之间插件更新后批准另一个版本。
        lspSession?.choose(server?.id, server?.pluginRevision)
    }

    fun retryLsp() {
        lspSession?.retry()
    }

    fun prepareLspContainer() {
        lspSession?.prepareContainer()
    }

    /**
     * 在 Sora 的补全线程内阻塞等待语义候选，最多 [LSP_COMPLETION_BUDGET_MS]。
     * 超时/失败/无候选返回 null，由语言层回落到原有词表。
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
        if (documentId != lspDocumentId || revision != this.revision) return null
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
        if (documentId != lspDocumentId || revision != this.revision) return emptyList()
        return result
    }

    fun isCurrentDocument(documentId: String): Boolean =
        (_uiState.value as? EditorUiState.Success)?.identity?.id == documentId

    fun isSamePathAsCurrent(documentId: String, targetPath: String): Boolean {
        val target = document ?: return false
        if (target.identity.id != documentId) return false
        if (isSameLspPath(target.path, targetPath)) return true
        val display = runCatching { fileAccess.toDisplayPath(target.path) }.getOrNull() ?: return false
        return isSameLspPath(display, targetPath)
    }

    private suspend fun syncLatestBuffer() {
        while (true) {
            val session = lspSession ?: return
            val documentId = lspDocumentId ?: return
            val snapshotRevision = revision
            val provider = lspTextProvider ?: return
            val text = withContext(Dispatchers.Main.immediate) { provider() } ?: return
            if (snapshotRevision != revision || documentId != lspDocumentId || session !== lspSession) return
            // session 内部会丢弃比 latestRevision 更旧的快照，并保留最新 buffer 给后续诊断/补全。
            runCatching { session.sync(text, snapshotRevision) }
                .onFailure { FileLogger.w(TAG, "LSP 同步失败: ${it.javaClass.simpleName}") }
            if (snapshotRevision == revision) return
        }
    }

    /**
     * 把编辑器当前内容写回文件。写入在 IO 线程进行，结果通过 [saveEvents] 通知，期间 [saving] 置位。
     *
     * 保存前先比对磁盘指纹：若文件在编辑器打开之后被 AI 会话或别的进程改过，**不写入**，
     * 改为下发 [SaveResult.Conflict]，由用户决定覆盖还是放弃自己的编辑。否则用户的保存会
     * 静默抹掉 AI 刚写的改动（反向亦然）。
     *
     * [revision] 是快照时文档 revision；保存期间继续输入只会递增 revision，成功事件仍只携带
     * 实际写入的快照，不会被新编辑污染。
     */
    fun save(content: String, revision: Long): Boolean = persist(content, revision, force = false)

    fun saveForce(content: String, revision: Long): Boolean = persist(content, revision, force = true)

    private fun persist(content: String, revision: Long, force: Boolean): Boolean {
        val target = document ?: return false
        if (_saving.value) return false
        _saving.value = true
        viewModelScope.launch(Dispatchers.IO + target.execution) {
            try {
                val path = target.path
                val baseline = target.fingerprint
                val current = if (force || baseline == null) null else runCatching { fileAccess.fingerprint(path) }.getOrNull()
                val result = if (current != null && current != baseline) {
                    FileLogger.w(TAG, "保存冲突（磁盘内容已变）: $path")
                    val disk = runCatching { fileAccess.readFile(path) }.getOrNull()
                    SaveResult.Conflict(disk.orEmpty())
                } else {
                    writeThrough(target, content, revision)
                }
                if (document === target) {
                    if (result is SaveResult.Success) {
                        // didSave 是 LSP 的后台通知，绝不能在写盘成功后阻塞 UI 的保存结果/离开。
                        // 捕获旧 session 与文档 id：期间切文件/关闭编辑器时不会把旧保存发给新文档。
                        val session = lspSession
                        val sessionDocumentId = lspDocumentId
                        _saveEvents.send(result)
                        if (session != null && sessionDocumentId == target.identity.id) {
                            viewModelScope.launch(Dispatchers.IO) {
                                runCatching {
                                    withTimeoutOrNull(LSP_SAVED_TIMEOUT_MS) {
                                        session.saved(result.savedText, result.revision)
                                    }
                                }
                            }
                        }
                        viewModelScope.launch(Dispatchers.Main) {
                            val state = _uiState.value
                            if (document === target &&
                                state is EditorUiState.Success &&
                                state.identity == target.identity &&
                                state.content != result.savedText
                            ) {
                                // 重进同一路径时编辑器从 Success.content 重建；保存成功后更新它，
                                // 不能让已保存内容在切换右栏后回到打开时的旧文本。
                                _uiState.value = state.copy(content = result.savedText)
                            }
                        }
                    } else {
                        _saveEvents.send(result)
                    }
                }
            } finally {
                _saving.value = false
            }
        }
        return true
    }

    fun reloadFromDisk() {
        val current = document ?: return
        readDocument(Document(current.path, current.backend, current.workspace, ++nextLoadToken))
    }

    private fun writeThrough(target: Document, content: String, revision: Long): SaveResult =
        runCatching { fileAccess.writeFile(target.path, content) }
            .fold(
                onSuccess = {
                    // 更新基线，否则紧接着的第二次保存会被自己上一次的写入判成冲突。
                    target.fingerprint = runCatching { fileAccess.fingerprint(target.path) }.getOrNull()
                    target.fingerprint?.let { fp ->
                        versions.recordExternal(fileAccess.toDisplayPath(target.path), fp)
                    }
                    SaveResult.Success(content, revision)
                },
                onFailure = { e ->
                    FileLogger.w(TAG, "保存文件失败: ${target.path}", e)
                    SaveResult.Error(e.message)
                }
            )

    override fun onCleared() {
        endLsp()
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