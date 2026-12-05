package com.aicode.feature.editor.presentation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.BackendExecutionContext
import com.aicode.feature.agent.domain.container.ExecutionBackend
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.domain.EditorCompletions
import com.aicode.feature.editor.domain.PluginCompletionRegistry
import com.aicode.feature.editor.domain.PluginLanguageRegistry
import com.aicode.feature.editor.domain.TextMateSetup
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.WorkspacePathMapper
import com.aicode.feature.workspace.domain.model.Workspace
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** 编辑器页状态。 */
sealed interface EditorUiState {
    data object Loading : EditorUiState
    data class Success(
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
    data object Success : SaveResult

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
    private val backends: ExecutionBackendRegistry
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

    private class Document(val path: String, val backend: ExecutionBackend, val workspace: Workspace?) {
        val execution = BackendExecutionContext.bind(backend, workspace)
        @Volatile var fingerprint: String? = null
    }

    @Volatile private var document: Document? = null

    internal val documentExecution get() = checkNotNull(document).execution

    fun load(path: String) {
        val backend = backends.currentBackend()
        val workspace = workspaces.activeWorkspace()?.takeIf { it.instanceId == backend.instanceId }
        val current = document
        if (current != null && current.path == path && current.backend === backend && current.workspace == workspace) return
        val root = WorkspacePathMapper.CONTAINER_ROOT
        if (workspace == null && (path == root || path.startsWith("$root/"))) {
            document = null
            _uiState.value = EditorUiState.Error(null)
            return
        }
        readDocument(Document(path, backend, workspace))
    }

    private fun readDocument(target: Document) {
        document = target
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

    /**
     * 把编辑器当前内容写回文件。写入在 IO 线程进行，结果通过 [saveEvents] 通知，期间 [saving] 置位。
     *
     * 保存前先比对磁盘指纹：若文件在编辑器打开之后被 AI 会话或别的进程改过，**不写入**，
     * 改为下发 [SaveResult.Conflict]，由用户决定覆盖还是放弃自己的编辑。否则用户的保存会
     * 静默抹掉 AI 刚写的改动（反向亦然）。
     */
    fun save(content: String) = persist(content, force = false)

    fun saveForce(content: String) = persist(content, force = true)

    private fun persist(content: String, force: Boolean) {
        val target = document ?: return
        if (_saving.value) return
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
                    writeThrough(target, content)
                }
                if (document === target) _saveEvents.send(result)
            } finally {
                _saving.value = false
            }
        }
    }

    fun reloadFromDisk() {
        document?.let(::readDocument)
    }

    private fun writeThrough(target: Document, content: String): SaveResult =
        runCatching { fileAccess.writeFile(target.path, content) }
            .fold(
                onSuccess = {
                    // 更新基线，否则紧接着的第二次保存会被自己上一次的写入判成冲突。
                    target.fingerprint = runCatching { fileAccess.fingerprint(target.path) }.getOrNull()
                    target.fingerprint?.let { fp ->
                        versions.recordExternal(fileAccess.toDisplayPath(target.path), fp)
                    }
                    SaveResult.Success
                },
                onFailure = { e ->
                    FileLogger.w(TAG, "保存文件失败: ${target.path}", e)
                    SaveResult.Error(e.message)
                }
            )

    private companion object {
        const val TAG = "CodeEditorViewModel"

        /** 全量读入内存，超过该体积拒绝打开以避免 OOM 与长时间卡顿。 */
        const val MAX_EDITABLE_BYTES = 2L * 1024 * 1024

        /** 二进制嗅探的采样字节数：与 git 一致，仅看开头一段。 */
        const val BINARY_SNIFF_BYTES = 8000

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
