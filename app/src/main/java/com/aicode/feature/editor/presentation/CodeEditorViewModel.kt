package com.aicode.feature.editor.presentation

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.domain.tool.FileVersionRegistry
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.data.EditorSettingsRepository
import com.aicode.feature.editor.domain.PluginCompletionRegistry
import com.aicode.feature.editor.domain.PluginLanguageRegistry
import com.aicode.feature.editor.domain.lsp.LspCompletion
import com.aicode.feature.editor.domain.lsp.LspCoordinator
import com.aicode.feature.editor.domain.lsp.LspDocumentState
import com.aicode.feature.editor.domain.lsp.LspNavigationTarget
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.FileAccessProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext

/**
 * 编辑器页的 Activity 级状态入口；文档/标签/LSP 会话由 [EditorSessionStateHolder] 持有，
 * 这里只保留现有公共 API 与薄委托。
 */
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

    private val holder = EditorSessionStateHolder(
        context = context,
        fileAccess = fileAccess,
        versions = versions,
        pluginLanguages = pluginLanguages,
        pluginCompletions = pluginCompletions,
        workspaces = workspaces,
        backends = backends,
        lsp = lsp,
        coroutineScope = viewModelScope,
        settings = editorSettings.settingsFlow
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EditorSettings())
    )

    val uiState: StateFlow<EditorUiState> get() = holder.uiState
    val tabs: StateFlow<List<EditorTabUiState>> get() = holder.tabs
    val saving: StateFlow<Boolean> get() = holder.saving
    internal val dialog: StateFlow<EditorDialogState?> get() = holder.dialog
    internal val events: SharedFlow<EditorEvent> get() = holder.events
    val settings: StateFlow<EditorSettings> get() = holder.settings
    val lspState: StateFlow<LspDocumentState?> get() = holder.lspState

    fun selectShortcutBarGroup(groupId: String) {
        viewModelScope.launch { editorSettings.setActiveShortcutGroup(groupId) }
    }

    fun openFile(path: String, line: Int = 0, column: Int = 0) {
        holder.openFile(path, line, column)
    }

    internal fun activateTab(tabId: String) {
        holder.activateTab(tabId)
    }

    internal fun requestCloseTab(tabId: String) {
        holder.requestCloseTab(tabId)
    }

    internal fun requestCloseOtherTabs(tabId: String) {
        holder.requestCloseOtherTabs(tabId)
    }

    internal fun requestCloseTabsToLeft(tabId: String) {
        holder.requestCloseTabsToLeft(tabId)
    }

    internal fun requestCloseTabsToRight(tabId: String) {
        holder.requestCloseTabsToRight(tabId)
    }

    internal fun requestCloseAllTabs() {
        holder.requestCloseAllTabs()
    }

    internal fun confirmCloseAndSave() {
        holder.confirmCloseAndSave()
    }

    internal fun confirmCloseDiscard() {
        holder.confirmCloseDiscard()
    }

    internal fun confirmCloseTabsAndSave() {
        holder.confirmCloseTabsAndSave()
    }

    internal fun confirmCloseTabsDiscard() {
        holder.confirmCloseTabsDiscard()
    }

    internal fun dismissDialog() {
        holder.dismissDialog()
    }

    internal fun confirmWorkspaceSwitchAndSave() {
        holder.confirmWorkspaceSwitchAndSave()
    }

    internal fun confirmWorkspaceSwitchDiscard() {
        holder.confirmWorkspaceSwitchDiscard()
    }

    internal fun overwriteConflictedSave() {
        holder.overwriteConflictedSave()
    }

    internal fun reloadConflictedDocument() {
        holder.reloadConflictedDocument()
    }

    fun requestWorkspaceChange(onApproved: () -> Unit) {
        holder.requestWorkspaceChange(onApproved)
    }

    fun currentRevision(): Long = holder.currentRevision()

    fun markEdited(documentId: String) {
        holder.markEdited(documentId)
    }

    fun beginLsp(documentId: String, textProvider: () -> String?) {
        holder.beginLsp(documentId, textProvider)
    }

    fun endLsp(documentId: String? = null) {
        holder.endLsp(documentId)
    }

    fun chooseLspServer(server: LspServerSpec) {
        holder.chooseLspServer(server)
    }

    fun retryLsp() {
        holder.retryLsp()
    }

    fun installLspServer() {
        holder.installLspServer()
    }

    fun prepareLspContainer() {
        holder.prepareLspContainer()
    }

    fun completeLspBlocking(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition,
        triggerCharacter: String?
    ): List<LspCompletion>? = holder.completeLspBlocking(documentId, text, revision, position, triggerCharacter)

    suspend fun hoverLsp(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition
    ): String? = holder.hoverLsp(documentId, text, revision, position)

    suspend fun definitionLsp(
        documentId: String,
        text: String,
        revision: Long,
        position: LspPosition
    ): List<LspNavigationTarget> = holder.definitionLsp(documentId, text, revision, position)

    fun isCurrentDocument(documentId: String): Boolean = holder.isCurrentDocument(documentId)

    fun isSamePathAsCurrent(documentId: String, targetPath: String): Boolean =
        holder.isSamePathAsCurrent(documentId, targetPath)

    internal val documentExecution: CoroutineContext
        get() = holder.documentExecution

    internal fun canReturnToSource(): Boolean = holder.canReturnToSource()

    internal fun recordNavigationSource(source: EditorLocation, targetPath: String) {
        holder.recordNavigationSource(source, targetPath)
    }

    internal fun takeReturnSource(): EditorLocation? = holder.takeReturnSource()

    internal fun storeViewport(
        documentId: String,
        offsetX: Int,
        offsetY: Int,
        firstVisibleLine: Int,
        selectionStart: Int,
        selectionEnd: Int
    ) {
        holder.storeViewport(documentId, offsetX, offsetY, firstVisibleLine, selectionStart, selectionEnd)
    }

    internal fun consumeReveal(documentId: String, requestId: Long) {
        holder.consumeReveal(documentId, requestId)
    }

    internal fun saveActiveDocument() {
        holder.saveActiveDocument()
    }

    override fun onCleared() {
        holder.clear()
        super.onCleared()
    }
}
