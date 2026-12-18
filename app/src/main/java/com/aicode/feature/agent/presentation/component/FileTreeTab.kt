package com.aicode.feature.agent.presentation.component

import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import com.aicode.feature.agent.presentation.BrowseClipboard
import com.aicode.feature.agent.presentation.FileBrowseState
import com.aicode.feature.agent.presentation.FileTreeNode
import com.aicode.feature.plugin.domain.PluginUiEntry

/** Tab1 文件页的渲染参数：文件树状态、剪贴板、插件入口与回调；列表/横向滚动状态由侧栏持有。 */
internal class FileTreeTabState(
    val workspaceName: String,
    val browseState: FileBrowseState,
    val listState: LazyListState,
    val hScroll: ScrollState,
    val expandedPaths: Set<String>,
    val expandingPath: String?,
    val fileOpPaths: Set<String>,
    val clipboard: BrowseClipboard?,
    val onToggleExpand: (String) -> Unit,
    val onOpenFile: (String) -> Unit,
    val onRefresh: () -> Unit,
    val onCreateFile: (String, String) -> Unit,
    val onCreateFolder: (String, String) -> Unit,
    val onRenameEntry: (String, String) -> Unit,
    val onDeleteEntry: (String) -> Unit,
    val onCopyEntry: (String, String) -> Unit,
    val onCutEntry: (String, String) -> Unit,
    val onPasteEntry: (String, (Boolean) -> Unit) -> Unit,
    val onClearClipboard: () -> Unit,
    val onAddLocalFolder: (Uri) -> Unit,
    val onRemoveLocalFolder: (String) -> Unit,
    val onUploadFiles: (String, List<Uri>) -> Unit,
    val onUploadFolder: (String, Uri) -> Unit,
    val filePluginEntries: List<PluginUiEntry>,
    val pluginLanguageTag: String,
    val onFilePluginEntry: (FileTreeNode, PluginUiEntry) -> Unit,
)

@Composable
internal fun FileTreeTab(state: FileTreeTabState) {
    FileBrowserTab(
        workspaceName = state.workspaceName,
        state = state.browseState,
        listState = state.listState,
        hScroll = state.hScroll,
        expandedPaths = state.expandedPaths,
        expandingPath = state.expandingPath,
        fileOpPaths = state.fileOpPaths,
        clipboard = state.clipboard,
        onToggleExpand = state.onToggleExpand,
        onOpenFile = state.onOpenFile,
        onRefresh = state.onRefresh,
        onCreateFile = state.onCreateFile,
        onCreateFolder = state.onCreateFolder,
        onRenameEntry = state.onRenameEntry,
        onDeleteEntry = state.onDeleteEntry,
        onCopyEntry = state.onCopyEntry,
        onCutEntry = state.onCutEntry,
        onPasteEntry = state.onPasteEntry,
        onClearClipboard = state.onClearClipboard,
        onAddLocalFolder = state.onAddLocalFolder,
        onRemoveLocalFolder = state.onRemoveLocalFolder,
        onUploadFiles = state.onUploadFiles,
        onUploadFolder = state.onUploadFolder,
        filePluginEntries = state.filePluginEntries,
        pluginLanguageTag = state.pluginLanguageTag,
        onFilePluginEntry = state.onFilePluginEntry
    )
}
