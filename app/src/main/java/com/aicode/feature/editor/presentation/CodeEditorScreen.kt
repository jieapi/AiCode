package com.aicode.feature.editor.presentation

import android.graphics.Typeface
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.R
import com.aicode.core.theme.Spacing
import com.aicode.feature.editor.data.EditorSettings
import com.aicode.feature.editor.domain.ResolvedEditorTheme
import com.aicode.feature.editor.domain.TextMateSetup
import com.aicode.feature.editor.domain.lsp.LspDiagnostic
import com.aicode.feature.editor.domain.lsp.LspNavigationTarget
import com.aicode.feature.editor.domain.lsp.LspPosition
import com.aicode.feature.editor.domain.lsp.LspStatus
import com.aicode.feature.editor.presentation.component.MarkdownPreviewWebView
import com.aicode.feature.plugin.domain.PluginUiEntry
import com.aicode.feature.plugin.presentation.PluginEntryContext
import com.aicode.feature.plugin.presentation.PluginTextEdit
import compose.icons.FeatherIcons
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.Save
import compose.icons.feathericons.X
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.text.UndoManager
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

/**
 * 独立代码编辑页（手机聊天区内嵌或平板右栏共用）。
 *
 * 文档、草稿、撤销栈由 Activity 级 [CodeEditorViewModel] 持有；本组件只挂载当前活动文档的
 * 一个 Sora View，切换标签时释放旧 View 并复用该文档自己的 Content。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeEditorScreen(
    viewModel: CodeEditorViewModel,
    onBack: () -> Unit,
    onOpenDrawer: () -> Unit,
    editSessions: EditorEditSessionRegistry,
    embedded: Boolean = false,
    pluginEntries: List<PluginUiEntry> = emptyList(),
    pluginLanguageTag: String = "zh-CN",
    onPluginEntry: (PluginUiEntry, PluginEntryContext) -> Unit = { _, _ -> },
    backHandlerEnabled: Boolean = true
) {
    val tabs by viewModel.tabs.collectAsStateWithLifecycle()
    val activeTab = tabs.firstOrNull { it.active }
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lspState by viewModel.lspState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val document = state as? EditorUiState.Success
    val activePath = document?.identity?.path ?: activeTab?.path
    val isMarkdown = remember(activePath) {
        activePath?.substringAfterLast('.', "")?.lowercase() in setOf("md", "markdown")
    }

    val editorRef = remember { mutableStateOf<CodeEditor?>(null) }
    // 每个活动文档创建独立插件会话：切走/关闭后旧会话立即注销，异步回调只能得到 NO_SESSION。
    val editSessionId = remember(document?.identity?.id) { UUID.randomUUID().toString() }
    var canUndo by remember { mutableStateOf(false) }
    var canRedo by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showLspMenu by remember { mutableStateOf(false) }
    var showProblems by remember { mutableStateOf(false) }
    var showServerChooser by remember { mutableStateOf(false) }
    var showInstallServer by remember { mutableStateOf(false) }
    LaunchedEffect(lspState?.status) {
        if (lspState?.status != LspStatus.MISSING_COMMAND) showInstallServer = false
    }
    var hoverText by remember { mutableStateOf<String?>(null) }
    var definitionTargets by remember { mutableStateOf<List<LspNavigationTarget>>(emptyList()) }
    var showDefinitionChooser by remember { mutableStateOf(false) }
    var lspBusy by remember { mutableStateOf(false) }
    var previewMode by remember { mutableStateOf(false) }
    var cursorLine by remember { mutableStateOf(1) }
    var cursorColumn by remember { mutableStateOf(1) }
    var editorBackground by remember { mutableStateOf<Color?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val completionBridge = remember(document?.identity?.id, viewModel) {
        document?.identity?.id?.let { documentId ->
            LspCompletionBridge(
                documentId = documentId,
                completionEnabled = settings.completionEnabled,
                stateProvider = { viewModel.lspState.value },
                revisionProvider = { viewModel.currentRevision() },
                completionProvider = { text, revision, position, trigger ->
                    viewModel.completeLspBlocking(documentId, text, revision, position, trigger)
                }
            )
        }
    }
    LaunchedEffect(completionBridge, settings.completionEnabled) {
        completionBridge?.completionEnabled = settings.completionEnabled
    }

    // 只给当前挂载的文档启动 LSP；切走时关闭，旧 View/旧文档不会继续向新环境发请求。
    DisposableEffect(document?.identity?.id, settings.loaded, settings.lspEnabled) {
        val documentId = document?.identity?.id
        val currentContent = document?.content
        if (documentId != null && settings.loaded && settings.lspEnabled) {
            // 捕获本文档自己的 Content，不能在 LSP 回调时读可能已重挂到别的文档的 editorRef。
            viewModel.beginLsp(documentId) { currentContent?.toString() }
        }
        onDispose {
            if (documentId != null) viewModel.endLsp(documentId)
        }
    }

    // 插件槽位上下文：当前活动文档的路径 + 当前选区；过期文档不会提交写回。
    val buildPluginContext: () -> PluginEntryContext = {
        val editor = editorRef.value
        val current = document
        val cursor = editor?.cursor
        val left = cursor?.left()
        val right = cursor?.right()
        val hasSelection = cursor != null && cursor.isSelected && left != null && right != null
        val selectionStart = if (hasSelection) {
            if (left!!.index <= right!!.index) left else right
        } else {
            null
        }
        val selectionEnd = if (hasSelection) {
            if (left!!.index <= right!!.index) right else left
        } else {
            null
        }
        val selectionLimit = selectionStart?.let { it.index + MAX_PLUGIN_SELECTION_CHARS }
        val selectionTruncated = selectionStart != null && selectionEnd != null &&
            selectionEnd.index > selectionLimit!!
        val selected = if (editor != null && current != null && selectionStart != null && selectionEnd != null) {
            runCatching {
                editor.text.substring(
                    selectionStart.index,
                    minOf(selectionEnd.index, selectionLimit!!)
                )
            }.getOrNull()
        } else {
            null
        }
        val path = current?.identity?.path.orEmpty()
        PluginEntryContext(
            path = path,
            selection = selected,
            language = path.substringAfterLast('.', "").ifBlank { null },
            lineStart = selectionStart?.line?.plus(1),
            lineEnd = selectionEnd?.line?.plus(1),
            editorSessionId = editSessionId,
            documentVersion = viewModel.currentRevision(),
            startColumn = selectionStart?.column?.plus(1),
            endColumn = selectionEnd?.column?.plus(1),
            selectionTruncated = selectionTruncated,
            documentText = if (editor != null && editor.text.length <= MAX_PLUGIN_DOCUMENT_CHARS) {
                runCatching { editor.text.toString() }.getOrNull()
            } else null,
            documentTruncated = editor != null && editor.text.length > MAX_PLUGIN_DOCUMENT_CHARS,
            lineCount = editor?.text?.lineCount,
            dirty = activeTab?.dirty == true
        )
    }

    val visiblePluginEntries = remember(pluginEntries, activePath) {
        pluginEntries.filter { entry -> entry.matches(activePath.orEmpty()) }
    }
    val latestPluginEntries = rememberUpdatedState(visiblePluginEntries)
    val latestPluginLanguage = rememberUpdatedState(pluginLanguageTag)
    val latestOnPluginEntry = rememberUpdatedState(onPluginEntry)
    val latestBuildPluginContext = rememberUpdatedState(buildPluginContext)
    LaunchedEffect(editorRef.value, document?.identity?.id) {
        val editor = editorRef.value ?: return@LaunchedEffect
        editor.replaceComponent(
            EditorTextActionWindow::class.java,
            PluginTextActionWindow(
                hostEditor = editor,
                entriesProvider = { latestPluginEntries.value },
                languageTagProvider = { latestPluginLanguage.value },
                contextProvider = { latestBuildPluginContext.value() },
                onEntry = { entry, entryContext -> latestOnPluginEntry.value(entry, entryContext) }
            )
        )
    }

    // 切换活动文档时只重置与这个 View 相关的临时 UI；文档草稿/撤销栈不在这里清理。
    LaunchedEffect(document?.identity?.id) {
        canUndo = runCatching { document?.content?.canUndo() == true }.getOrDefault(false)
        canRedo = runCatching { document?.content?.canRedo() == true }.getOrDefault(false)
        val cursor = runCatching { document?.content?.cursor }.getOrNull()
        cursorLine = (cursor?.leftLine ?: 0) + 1
        cursorColumn = (cursor?.leftColumn ?: 0) + 1
        previewMode = false
        showSettings = false
        showLspMenu = false
        showProblems = false
        showServerChooser = false
        hoverText = null
        definitionTargets = emptyList()
        showDefinitionChooser = false
        lspBusy = false
    }

    val registeredDocumentId = document?.identity?.id
    DisposableEffect(editSessionId, editSessions, registeredDocumentId) {
        if (registeredDocumentId != null) {
            editSessions.register(
                editSessionId,
                EditorEditSessionRegistry.Session(
                    currentVersion = { viewModel.currentRevision() },
                    apply = { edits ->
                        val active = viewModel.uiState.value as? EditorUiState.Success
                        val editor = editorRef.value
                        active?.identity?.id == registeredDocumentId && editor != null &&
                            !editor.isReleased && editor.text === active.content && applyPluginEdits(editor, edits)
                    }
                )
            )
        }
        onDispose { editSessions.unregister(editSessionId) }
    }

    fun jumpToPosition(line0: Int, column0: Int) {
        val editor = editorRef.value ?: return
        val line = line0.coerceIn(0, (editor.lineCount - 1).coerceAtLeast(0))
        val column = column0.coerceIn(0, editor.text.getColumnCount(line))
        editor.setSelection(line, column)
        val desired = centerScrollOffset(editor, line)
        if (desired != null) scrollVerticallyTo(editor, desired) else editor.ensurePositionVisible(line, column, true)
        editor.requestFocus()
    }

    fun navigateToDefinition(target: LspNavigationTarget) {
        val current = document ?: return
        if (viewModel.isSamePathAsCurrent(current.identity.id, target.path)) {
            jumpToPosition(target.position.line, target.position.character)
            return
        }
        val editor = editorRef.value ?: return
        viewModel.recordNavigationSource(
            EditorLocation(
                path = current.identity.path,
                line = editor.cursor.leftLine + 1,
                column = editor.cursor.leftColumn + 1
            ),
            target.path
        )
        viewModel.openFile(target.path, target.position.line + 1, target.position.character + 1)
    }

    fun requestReturnToSource() {
        val source = viewModel.takeReturnSource() ?: return
        viewModel.openFile(source.path, source.line, source.column)
    }

    fun triggerManualCompletion() {
        val editor = editorRef.value ?: return
        if (!settings.completionEnabled) return
        completionBridge?.requestManualCompletion()
        editor.requestFocus()
        editor.getComponent(EditorAutoCompletion::class.java).requireCompletion()
    }

    fun requestHover() {
        if (lspBusy) return
        val editor = editorRef.value ?: return
        val current = document ?: return
        val documentId = current.identity.id
        val text = editor.text.toString()
        val revision = viewModel.currentRevision()
        val position = LspPosition(editor.cursor.leftLine, editor.cursor.leftColumn)
        lspBusy = true
        scope.launch {
            try {
                val result = viewModel.hoverLsp(documentId, text, revision, position)
                if (!viewModel.isCurrentDocument(documentId)) return@launch
                val safe = result?.let { sanitizeLspText(it, MAX_HOVER_CHARS) }
                if (safe.isNullOrBlank()) {
                    Toast.makeText(context, R.string.editor_lsp_hover_empty, Toast.LENGTH_SHORT).show()
                } else {
                    hoverText = safe
                }
            } finally {
                if (viewModel.isCurrentDocument(documentId)) lspBusy = false
            }
        }
    }

    fun requestDefinition() {
        if (lspBusy) return
        val editor = editorRef.value ?: return
        val current = document ?: return
        val documentId = current.identity.id
        val text = editor.text.toString()
        val revision = viewModel.currentRevision()
        val position = LspPosition(editor.cursor.leftLine, editor.cursor.leftColumn)
        lspBusy = true
        scope.launch {
            try {
                val targets = viewModel.definitionLsp(documentId, text, revision, position)
                    .filter { it.path.isNotBlank() }
                    .distinctBy { it.path to it.position }
                    .take(MAX_DEFINITION_TARGETS)
                if (!viewModel.isCurrentDocument(documentId)) return@launch
                when {
                    targets.isEmpty() -> Toast.makeText(
                        context,
                        R.string.editor_lsp_definition_empty,
                        Toast.LENGTH_SHORT
                    ).show()
                    targets.size == 1 -> navigateToDefinition(targets.first())
                    else -> {
                        definitionTargets = targets
                        showDefinitionChooser = true
                    }
                }
            } finally {
                if (viewModel.isCurrentDocument(documentId)) lspBusy = false
            }
        }
    }

    fun requestSave() {
        viewModel.saveActiveDocument()
    }

    fun handleBack() {
        if (viewModel.canReturnToSource()) {
            requestReturnToSource()
            return
        }
        onBack()
    }

    BackHandler(enabled = backHandlerEnabled && showSettings) { showSettings = false }
    BackHandler(enabled = backHandlerEnabled && !showSettings && !previewMode) { handleBack() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 用实际容器宽度而不是屏幕宽度：平板右栏可能比屏幕窄很多。
        val compactToolbar = maxWidth < 360.dp
        Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                Column {
                    TopAppBar(
                        title = {},
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onBackground
                        ),
                        navigationIcon = {
                            IconButton(onClick = if (embedded) onBack else onOpenDrawer) {
                                Icon(
                                    if (embedded) FeatherIcons.X else FeatherIcons.Menu,
                                    contentDescription = stringResource(
                                        if (embedded) R.string.common_close else R.string.drawer_tab_files
                                    )
                                )
                            }
                        },
                        actions = {
                            val editable = document != null
                            val dirty = activeTab?.dirty == true
                            if (!compactToolbar) {
                                IconButton(
                                    onClick = { editorRef.value?.undo() },
                                    enabled = editable && canUndo
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Undo,
                                        contentDescription = stringResource(R.string.editor_undo)
                                    )
                                }
                                IconButton(
                                    onClick = { editorRef.value?.redo() },
                                    enabled = editable && canRedo
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.Redo,
                                        contentDescription = stringResource(R.string.editor_redo)
                                    )
                                }
                            }
                            IconButton(
                                onClick = { requestSave() },
                                enabled = editable && dirty && !saving
                            ) {
                                if (saving) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        FeatherIcons.Save,
                                        contentDescription = stringResource(R.string.common_save)
                                    )
                                }
                            }
                            Box {
                                IconButton(onClick = { showLspMenu = true }) {
                                    Icon(
                                        FeatherIcons.MoreVertical,
                                        contentDescription = stringResource(R.string.editor_lsp_more)
                                    )
                                }
                                DropdownMenu(
                                    expanded = showLspMenu,
                                    onDismissRequest = { showLspMenu = false }
                                ) {
                                    if (compactToolbar && editable) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_undo)) },
                                            onClick = {
                                                showLspMenu = false
                                                editorRef.value?.undo()
                                            },
                                            enabled = canUndo
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_redo)) },
                                            onClick = {
                                                showLspMenu = false
                                                editorRef.value?.redo()
                                            },
                                            enabled = canRedo
                                        )
                                    }
                                    if (isMarkdown && editable) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(
                                                        if (previewMode) R.string.editor_md_show_source
                                                        else R.string.editor_md_preview
                                                    )
                                                )
                                            },
                                            onClick = {
                                                showLspMenu = false
                                                previewMode = !previewMode
                                            }
                                        )
                                    }
                                    if (settings.completionEnabled && editable) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_lsp_trigger_completion)) },
                                            onClick = {
                                                showLspMenu = false
                                                triggerManualCompletion()
                                            },
                                            enabled = !lspBusy
                                        )
                                    }
                                    val lspReady = lspState?.status == LspStatus.READY
                                    val capabilities = lspState?.capabilities
                                    if (lspReady && capabilities?.hover == true) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_lsp_symbol_info)) },
                                            onClick = {
                                                showLspMenu = false
                                                requestHover()
                                            },
                                            enabled = !lspBusy
                                        )
                                    }
                                    if (lspReady && capabilities?.definition == true) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_lsp_go_definition)) },
                                            onClick = {
                                                showLspMenu = false
                                                requestDefinition()
                                            },
                                            enabled = !lspBusy
                                        )
                                    }
                                    if (viewModel.canReturnToSource()) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_lsp_return_source)) },
                                            onClick = {
                                                showLspMenu = false
                                                requestReturnToSource()
                                            },
                                            enabled = !lspBusy
                                        )
                                    }
                                    if (editable) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.editor_settings)) },
                                            onClick = {
                                                showLspMenu = false
                                                showSettings = true
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    )
                    HorizontalDivider(thickness = 0.5.dp)
                    // 文件标签独占整行（原 FileTitleBar 位置），手机/窄右栏都不会被工具栏图标挤没。
                    if (tabs.isNotEmpty()) {
                        EditorFileTabBar(
                            tabs = tabs.map { tab ->
                                EditorFileTabItem(
                                    id = tab.id,
                                    path = tab.path,
                                    dirty = tab.dirty,
                                    closingEnabled = !tab.saving
                                )
                            },
                            activeId = activeTab?.id,
                            onSelect = viewModel::activateTab,
                            onClose = viewModel::requestCloseTab,
                            onMenuAction = { tabId, action ->
                                when (action) {
                                    EditorTabMenuAction.CLOSE -> viewModel.requestCloseTab(tabId)
                                    EditorTabMenuAction.CLOSE_OTHERS -> viewModel.requestCloseOtherTabs(tabId)
                                    EditorTabMenuAction.CLOSE_LEFT -> viewModel.requestCloseTabsToLeft(tabId)
                                    EditorTabMenuAction.CLOSE_RIGHT -> viewModel.requestCloseTabsToRight(tabId)
                                    EditorTabMenuAction.CLOSE_ALL -> viewModel.requestCloseAllTabs()
                                }
                            }
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.editor_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)
                        )
                    }
                    if (document?.fileUnavailable == true) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = Spacing.sm, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.editor_file_unavailable),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    HorizontalDivider()
                }
            },
            bottomBar = {
                if (document != null && !previewMode) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface)
                                .padding(horizontal = Spacing.sm, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LspStatusBar(
                                state = lspState,
                                diagnosticsCount = lspState?.diagnostics?.size
                                    ?.coerceAtMost(MAX_LSP_DIAGNOSTICS) ?: 0,
                                onChooseServer = { showServerChooser = true },
                                onRetry = { viewModel.retryLsp() },
                                onInstall = { showInstallServer = true },
                                onPrepareContainer = { viewModel.prepareLspContainer() },
                                onProblemsClick = { showProblems = true },
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$cursorLine:$cursorColumn",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(start = Spacing.sm)
                            )
                            Text(
                                text = FILE_ENCODING,
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                modifier = Modifier.padding(start = Spacing.md)
                            )
                        }
                        EditorSymbolBar(
                            backgroundColor = editorBackground ?: MaterialTheme.colorScheme.background,
                            onInsert = { editorRef.value?.commitText(it) },
                            onIndent = { editorRef.value?.commitText("\t") },
                            onMoveLeft = { editorRef.value?.let { moveCursorHorizontally(it, forward = false) } },
                            onMoveRight = { editorRef.value?.let { moveCursorHorizontally(it, forward = true) } }
                        )
                    }
                }
            }
        ) { padding ->
            val contentModifier = Modifier
                .fillMaxSize()
                .padding(padding)
            when (val current = state) {
                EditorUiState.Empty -> CenterBox(contentModifier) {
                    HintText(stringResource(R.string.editor_title))
                }
                EditorUiState.Loading -> CenterBox(contentModifier) { CircularProgressIndicator() }
                is EditorUiState.Success -> Box(modifier = contentModifier) {
                    // 文档身份（含内容代次）作 key：同一时间只挂载当前标签的一个 View。
                    key(current.identity) {
                        EditorSurface(
                            state = current,
                            modifier = Modifier.fillMaxSize(),
                            editorRef = editorRef,
                            settings = settings,
                            completionBridge = completionBridge,
                            lspDiagnostics = lspState?.diagnostics.orEmpty(),
                            onBackgroundResolved = { editorBackground = it },
                            onCursorChanged = { line, column ->
                                cursorLine = line
                                cursorColumn = column
                            },
                            onDocumentChanged = { viewModel.markEdited(current.identity.id) },
                            onUndoRedoChanged = { undo, redo ->
                                canUndo = undo
                                canRedo = redo
                            },
                            onRevealConsumed = { requestId ->
                                viewModel.consumeReveal(current.identity.id, requestId)
                            },
                            onViewportSave = { offsetX, offsetY, firstVisibleLine, selectionStart, selectionEnd ->
                                viewModel.storeViewport(
                                    current.identity.id,
                                    offsetX,
                                    offsetY,
                                    firstVisibleLine,
                                    selectionStart,
                                    selectionEnd
                                )
                            }
                        )
                    }
                    if (previewMode) {
                        val previewText = remember(previewMode, current.identity.id) {
                            editorRef.value?.text?.toString() ?: current.content.toString()
                        }
                        MarkdownPreviewWebView(
                            text = previewText,
                            path = current.identity.path,
                            execution = viewModel.documentExecution,
                            onExitPreview = { previewMode = false },
                            backHandlerEnabled = backHandlerEnabled && !showSettings,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        )
                    }
                }
                is EditorUiState.TooLarge -> CenterBox(contentModifier) {
                    HintText(
                        stringResource(
                            R.string.editor_file_too_large,
                            current.sizeBytes / 1024 / 1024
                        )
                    )
                }
                EditorUiState.Binary -> CenterBox(contentModifier) {
                    HintText(stringResource(R.string.editor_binary_unsupported))
                }
                EditorUiState.Unavailable -> CenterBox(contentModifier) {
                    HintText(stringResource(R.string.editor_file_unavailable))
                }
                is EditorUiState.Error -> CenterBox(contentModifier) {
                    HintText(current.detail ?: stringResource(R.string.editor_load_failed))
                }
            }
        }

        if (showProblems) {
            LspProblemsDialog(
                diagnostics = lspState?.diagnostics.orEmpty(),
                editorText = editorRef.value?.text?.toString() ?: document?.content?.toString().orEmpty(),
                onDismiss = { showProblems = false },
                onNavigate = { line, column -> jumpToPosition(line, column) }
            )
        }

        hoverText?.let { text ->
            LspHoverDialog(text = text, onDismiss = { hoverText = null })
        }

        if (showDefinitionChooser) {
            LspDefinitionDialog(
                targets = definitionTargets,
                onDismiss = { showDefinitionChooser = false },
                onSelect = { target ->
                    showDefinitionChooser = false
                    navigateToDefinition(target)
                }
            )
        }

        if (showServerChooser) {
            LspServerChooserDialog(
                candidates = lspState?.candidates.orEmpty(),
                onDismiss = { showServerChooser = false },
                onChoose = { server ->
                    showServerChooser = false
                    viewModel.chooseLspServer(server)
                }
            )
        }

        val installServer = lspState?.server
        if (showInstallServer && installServer != null) {
            LspInstallDialog(
                server = installServer,
                message = lspState?.installServerMessage,
                onDismiss = { showInstallServer = false },
                onConfirm = { viewModel.installLspServer() }
            )
        }

        if (showSettings) {
            EditorSettingsScreen(onBack = { showSettings = false })
        }
    }
    }
}

@Composable
private fun EditorSurface(
    state: EditorUiState.Success,
    modifier: Modifier,
    editorRef: MutableState<CodeEditor?>,
    settings: EditorSettings,
    completionBridge: LspCompletionBridge?,
    lspDiagnostics: List<LspDiagnostic>,
    onBackgroundResolved: (Color) -> Unit,
    onCursorChanged: (line: Int, column: Int) -> Unit,
    onDocumentChanged: () -> Unit,
    onUndoRedoChanged: (canUndo: Boolean, canRedo: Boolean) -> Unit,
    onViewportSave: (offsetX: Int, offsetY: Int, firstVisibleLine: Int, selectionStart: Int, selectionEnd: Int) -> Unit,
    onRevealConsumed: (requestId: Long) -> Unit
) {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val themeSurface = MaterialTheme.colorScheme.surface
    var revealed by remember(state.identity.id) { mutableStateOf(false) }
    LaunchedEffect(state.identity.id) { revealed = true }
    val contentAlpha by animateFloatAsState(
        targetValue = if (revealed) 1f else 0f,
        animationSpec = tween(durationMillis = HIGHLIGHT_REVEAL_MS),
        label = "editor-reveal"
    )

    // View 只创建一次；用户主动滚动后不再把视图拽回定位目标。
    val scrolledByUser = remember { mutableStateOf(false) }
    // 显式跳转刚完成时不要把旧滚动位置还原回来。
    val skipStoredViewport = remember(state.identity.id) { mutableStateOf(false) }
    // 初始化/还原期间的选择变化不能覆盖已保存快照；就绪后用户操作才持续上报。
    val viewportReady = remember(state.identity.id) { mutableStateOf(false) }

    fun snapshotViewport(editorView: CodeEditor) {
        if (editorView.width <= 0 || editorView.height <= 0) return
        runCatching {
            val cursor = editorView.text.cursor
            val left = cursor.left()
            val right = cursor.right()
            onViewportSave(
                editorView.offsetX,
                editorView.offsetY,
                editorView.firstVisibleLine,
                minOf(left.index, right.index),
                maxOf(left.index, right.index)
            )
        }
    }

    AndroidView(
        modifier = modifier.graphicsLayer { alpha = contentAlpha },
        factory = { ctx ->
            val resolvedTheme = TextMateSetup.applyTheme(settings.themeId, dark, settings.packEditorTheme)
            UndoManager.setMergeTimeLimit(UNDO_MERGE_WINDOW_MS)
            CodeEditor(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                isEditable = true
                typefaceText = Typeface.MONOSPACE
                setTextSize(settings.fontSizeSp.toFloat())
                setWordwrap(settings.wordWrap)
                isCursorAnimationEnabled = false
                setLineNumberMarginLeft(spToPx(ctx, LINE_NUMBER_MARGIN_SP))
                verticalExtraSpaceFactor = VERTICAL_EXTRA_SPACE_FACTOR
                isBlockLineEnabled = settings.showIndentGuide
                nonPrintablePaintingFlags =
                    nonPrintableFlags(settings.showWhitespace, settings.showWrapArrow)
                colorScheme = createColorScheme(resolvedTheme)
                applyThemedBackground(this, themeSurface, resolvedTheme.tint)
                applyLineNumberBackground(this, resolvedTheme.isDark)
                state.scopeName?.let { scope ->
                    TextMateLanguage.create(scope, true).apply {
                        setCompleterKeywords(state.completionWords.toTypedArray())
                    }
                }?.let { base ->
                    val language = completionBridge?.let { LspCompletionLanguage(base, it) } ?: base
                    setEditorLanguage(language)
                } ?: run {
                    completionBridge?.let { setEditorLanguage(LspCompletionLanguage(null, it)) }
                }
                getComponent(EditorAutoCompletion::class.java).isEnabled = settings.completionEnabled
                // 复用该文档自己的 Content：原生撤销/重做栈与选区都随内容保留。
                setText(state.content, true, null)
                val editorView = this
                subscribeAlways(ContentChangeEvent::class.java) {
                    onDocumentChanged()
                    editorView.post {
                        if (editorRef.value === editorView && !editorView.isReleased) {
                            onUndoRedoChanged(editorView.canUndo(), editorView.canRedo())
                        }
                    }
                }
                subscribeAlways(SelectionChangeEvent::class.java) { event ->
                    if (editorRef.value === editorView) {
                        onCursorChanged(cursor.leftLine + 1, cursor.leftColumn + 1)
                    }
                    // CAUSE_UNKNOWN 包含 setText/恢复定位；不能把初始化位置当成用户快照。
                    if (viewportReady.value && event.cause != SelectionChangeEvent.CAUSE_UNKNOWN) {
                        snapshotViewport(editorView)
                    }
                }
                subscribeAlways(ScrollEvent::class.java) { event ->
                    val moved = event.startY != event.endY || event.startX != event.endX
                    if (moved &&
                        (event.cause == ScrollEvent.CAUSE_USER_DRAG ||
                            event.cause == ScrollEvent.CAUSE_USER_FLING)
                    ) {
                        scrolledByUser.value = true
                        if (viewportReady.value) snapshotViewport(editorView)
                    }
                }
                editorRef.value = this
            }
        },
        onRelease = { editor ->
            // IME composition 可能留下未闭合的 batch；关闭它，保证 Content 的撤销栈下次可正常继续。
            runCatching {
                var guard = 0
                while (editor.text.isInBatchEdit && guard < MAX_BATCH_CLOSE_STEPS) {
                    editor.text.endBatchEdit()
                    guard++
                }
            }
            // 新 View 可能已经挂上；快照属于本次释放的文档，不依赖 editorRef 当前值。
            snapshotViewport(editor)
            if (editorRef.value === editor) editorRef.value = null
            editor.setDiagnostics(null)
            editor.release()
        }
    )

    val editor = editorRef.value
    LaunchedEffect(editor, state.identity.id) {
        val editorView = editor ?: return@LaunchedEffect
        onUndoRedoChanged(editorView.canUndo(), editorView.canRedo())
    }
    LaunchedEffect(editor, state.identity.id, lspDiagnostics) {
        val editorView = editor ?: return@LaunchedEffect
        if (lspDiagnostics.isEmpty()) {
            editorView.setDiagnostics(null)
            return@LaunchedEffect
        }
        val markers = lspDiagnosticMarkers(editorView.text.toString(), lspDiagnostics)
        if (markers.isEmpty()) {
            editorView.setDiagnostics(null)
            return@LaunchedEffect
        }
        val container = DiagnosticsContainer()
        markers.forEachIndexed { index, marker ->
            container.addDiagnostic(
                DiagnosticRegion(
                    marker.startIndex,
                    marker.endIndex,
                    soraSeverity(marker.severity),
                    index.toLong(),
                    DiagnosticDetail(marker.message, marker.message, emptyList(), null)
                )
            )
        }
        editorView.setDiagnostics(container)
    }
    DisposableEffect(editor) {
        onDispose { editor?.setDiagnostics(null) }
    }
    LaunchedEffect(dark, themeSurface, settings.themeId, settings.packEditorTheme, editor) {
        editor ?: return@LaunchedEffect
        val resolvedTheme = TextMateSetup.applyTheme(settings.themeId, dark, settings.packEditorTheme)
        editor.colorScheme = createColorScheme(resolvedTheme)
        applyThemedBackground(editor, themeSurface, resolvedTheme.tint)
        applyLineNumberBackground(editor, resolvedTheme.isDark)
        editor.invalidate()
        onBackgroundResolved(Color(editor.colorScheme.getColor(EditorColorScheme.WHOLE_BACKGROUND)))
    }
    LaunchedEffect(settings.completionEnabled, editor) {
        val completion = editor?.getComponent(EditorAutoCompletion::class.java) ?: return@LaunchedEffect
        completion.isEnabled = settings.completionEnabled
        if (!settings.completionEnabled) completion.hide()
    }
    LaunchedEffect(state.completionWords, editor) {
        (editor?.editorLanguage as? LspCompletionLanguage)
            ?.setCompleterKeywords(state.completionWords.toTypedArray())
    }
    LaunchedEffect(settings.fontSizeSp, editor) {
        editor?.setTextSize(settings.fontSizeSp.toFloat())
    }
    LaunchedEffect(settings.wordWrap, editor) {
        editor?.setWordwrap(settings.wordWrap)
    }
    LaunchedEffect(settings.showIndentGuide, editor) {
        editor?.isBlockLineEnabled = settings.showIndentGuide
    }
    LaunchedEffect(settings.showWhitespace, settings.showWrapArrow, editor) {
        editor?.nonPrintablePaintingFlags =
            nonPrintableFlags(settings.showWhitespace, settings.showWrapArrow)
    }

    val reveal = state.reveal
    LaunchedEffect(state.identity.id, reveal?.requestId) {
        scrolledByUser.value = false
    }
    // 显式行列请求可重复；普通标签切换只恢复上次滚动位置，不重设选区/定位。
    LaunchedEffect(
        editor,
        state.identity.id,
        reveal?.requestId,
        state.viewportLine,
        state.scrollX,
        state.scrollY,
        state.selectionStart,
        state.selectionEnd,
        settings.wordWrap,
        settings.fontSizeSp
    ) {
        val editorView = editor ?: return@LaunchedEffect
        viewportReady.value = false
        waitForEditorLayout(editorView)
        if (editorView.width == 0 || editorView.height == 0) {
            reveal?.let { onRevealConsumed(it.requestId) }
            return@LaunchedEffect
        }
        if (reveal != null) {
            val line = (reveal.line - 1).coerceIn(0, (editorView.lineCount - 1).coerceAtLeast(0))
            val column = (reveal.column - 1).takeIf { it >= 0 }
                ?.coerceAtMost(editorView.text.getColumnCount(line)) ?: 0
            var attempt = 0
            while (attempt < LINE_JUMP_MAX_ATTEMPTS && !scrolledByUser.value) {
                editorView.setSelection(line, column)
                val desired = centerScrollOffset(editorView, line)
                if (desired != null) {
                    scrollVerticallyTo(editorView, desired)
                } else {
                    editorView.ensurePositionVisible(line, column, true)
                }
                repeat(LINE_JUMP_VERIFY_FRAMES) { withFrameNanos { } }
                val settled = if (desired != null) {
                    abs(editorView.offsetY - desired) <= editorView.rowHeight
                } else {
                    runCatching {
                        val layout = editorView.layout
                        line in layout.getLineNumberForRow(editorView.firstVisibleRow)..
                            layout.getLineNumberForRow(editorView.lastVisibleRow)
                    }.getOrDefault(true)
                }
                if (settled) break
                attempt++
            }
            skipStoredViewport.value = true
            onRevealConsumed(reveal.requestId)
        } else if (!skipStoredViewport.value) {
            restoreSelection(editorView, state.selectionStart, state.selectionEnd)
            if (!scrolledByUser.value) restoreScroll(editorView, state.scrollX, state.scrollY, state.viewportLine)
            skipStoredViewport.value = true
        }
        viewportReady.value = true
        snapshotViewport(editorView)
    }
}

private suspend fun waitForEditorLayout(editor: CodeEditor) {
    var frames = 0
    while ((editor.width == 0 || editor.height == 0) && frames < LINE_JUMP_LAYOUT_WAIT_FRAMES) {
        withFrameNanos { }
        frames++
    }
}

@Composable
private fun EditorSymbolBar(
    backgroundColor: Color,
    onInsert: (String) -> Unit,
    onIndent: () -> Unit,
    onMoveLeft: () -> Unit,
    onMoveRight: () -> Unit
) {
    Surface(
        color = backgroundColor,
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SymbolKey(onClick = onMoveLeft) {
                Icon(
                    FeatherIcons.ChevronLeft,
                    contentDescription = stringResource(R.string.editor_cursor_left)
                )
            }
            SymbolKey(onClick = onMoveRight) {
                Icon(
                    FeatherIcons.ChevronRight,
                    contentDescription = stringResource(R.string.editor_cursor_right)
                )
            }
            SymbolKey(onClick = onIndent) {
                Text(
                    text = stringResource(R.string.editor_indent),
                    style = MaterialTheme.typography.labelLarge
                )
            }
            EDITOR_SYMBOLS.forEach { symbol ->
                SymbolKey(onClick = { onInsert(symbol) }) {
                    Text(
                        text = symbol,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun SymbolKey(onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .clip(RoundedCornerShape(Spacing.sm))
            .clickable(onClick = onClick)
            .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
            .padding(horizontal = Spacing.sm),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun CenterBox(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = Spacing.xl)
    )
}

private fun createColorScheme(theme: ResolvedEditorTheme): TextMateColorScheme =
    TextMateColorScheme.create(ThemeRegistry.getInstance()).apply {
        setColor(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT, theme.completionSelection)
        setColor(EditorColorScheme.COMPLETION_WND_TEXT_MATCHED, theme.completionMatched)
    }

private fun applyThemedBackground(editor: CodeEditor, themeSurface: Color, tint: Float) {
    if (tint <= 0f) return
    val scheme = editor.colorScheme
    val base = Color(scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND))
    scheme.setColor(
        EditorColorScheme.WHOLE_BACKGROUND,
        lerp(base, themeSurface, tint).toArgb()
    )
}

private fun applyLineNumberBackground(editor: CodeEditor, dark: Boolean) {
    val scheme = editor.colorScheme
    val base = Color(scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND))
    val target = if (dark) Color.White else Color.Black
    scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, lerp(base, target, 0.08f).toArgb())
}

/** 把 LSP 1..4 严重级别映射到 Sora 的 squiggle 类型。 */
private fun soraSeverity(severity: Int): Short = when (severity) {
    LSP_SEVERITY_ERROR -> DiagnosticRegion.SEVERITY_ERROR
    LSP_SEVERITY_WARNING -> DiagnosticRegion.SEVERITY_WARNING
    else -> DiagnosticRegion.SEVERITY_TYPO
}

private fun spToPx(context: android.content.Context, sp: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, context.resources.displayMetrics)

private fun nonPrintableFlags(showWhitespace: Boolean, showWrapArrow: Boolean): Int {
    var flags = 0
    if (showWhitespace) {
        flags = flags or CodeEditor.FLAG_DRAW_WHITESPACE_LEADING or
            CodeEditor.FLAG_DRAW_WHITESPACE_INNER or
            CodeEditor.FLAG_DRAW_WHITESPACE_TRAILING or
            CodeEditor.FLAG_DRAW_WHITESPACE_FOR_EMPTY_LINE or
            CodeEditor.FLAG_DRAW_LINE_SEPARATOR
    }
    if (showWrapArrow) {
        flags = flags or CodeEditor.FLAG_DRAW_SOFT_WRAP
    }
    return flags
}

private fun moveCursorHorizontally(editor: CodeEditor, forward: Boolean) {
    val cursor = editor.cursor
    val line = cursor.leftLine
    val column = cursor.leftColumn
    if (forward) {
        val lineLength = editor.text.getColumnCount(line)
        when {
            column < lineLength -> editor.setSelection(line, column + 1)
            line < editor.lineCount - 1 -> editor.setSelection(line + 1, 0)
        }
    } else {
        when {
            column > 0 -> editor.setSelection(line, column - 1)
            line > 0 -> editor.setSelection(line - 1, editor.text.getColumnCount(line - 1))
        }
    }
}

/** 状态条显示的文本编码；编辑与保存按 UTF-8 处理。 */
private const val FILE_ENCODING = "UTF-8"

private val EDITOR_SYMBOLS = listOf(
    "{", "}", "(", ")", "[", "]", "<", ">",
    "=", "+", "-", "*", "/", "\\",
    ";", ":", ",", ".", "_", "\"", "'", "`",
    "|", "&", "!", "?", "@", "#", "$", "%"
)

/** 内容渐显时长：给后台语法分析留出窗口，同时不致于让用户觉得打开变慢。 */
private const val HIGHLIGHT_REVEAL_MS = 200

/** 撤销合并窗口：间隔超过它的输入不再并入上一条撤销记录。sora 默认 8000ms。 */
private const val UNDO_MERGE_WINDOW_MS = 500L

/** 行号左侧预留间距（sp）。 */
private const val LINE_NUMBER_MARGIN_SP = 2f

/** 垂直额外视口空间系数（占编辑器高度的比例，取值 [0,1]）。 */
private const val VERTICAL_EXTRA_SPACE_FACTOR = 0.5f

/** 带行号打开时等编辑器完成首次布局的最多帧数。 */
private const val LINE_JUMP_LAYOUT_WAIT_FRAMES = 30

/** 定位后校验目标行是否停在期望位置的重试次数，以及每次校验前等待的帧数。 */
private const val LINE_JUMP_MAX_ATTEMPTS = 8
private const val LINE_JUMP_VERIFY_FRAMES = 3

/** 释放 View 时最多关闭几层 IME/批处理，防御异常嵌套。 */
private const val MAX_BATCH_CLOSE_STEPS = 8

/**
 * 让目标行居中所需的垂直滚动量（已按可滚范围收敛，文件首尾附近自然贴边）。
 * 布局尚不可用时返回 null，由调用方退回官方的「仅保证可见」。
 */
private fun centerScrollOffset(editor: CodeEditor, line: Int): Int? = runCatching {
    val rowBottom = editor.layout.getCharLayoutOffset(line, 0)[0]
    val rowTop = rowBottom - editor.rowHeight
    (rowTop - (editor.height - editor.rowHeight) / 2f).toInt()
        .coerceIn(0, editor.scrollMaxY.coerceAtLeast(0))
}.getOrNull()

/** 恢复文档滚动位置时把目标行放到顶部附近，不改变选区。 */
private fun lineTopScrollOffset(editor: CodeEditor, line: Int): Int? = runCatching {
    val rowBottom = editor.layout.getCharLayoutOffset(line, 0)[0]
    (rowBottom - editor.rowHeight).toInt()
        .coerceIn(0, editor.scrollMaxY.coerceAtLeast(0))
}.getOrNull()

private fun restoreSelection(editor: CodeEditor, start: Int?, end: Int?) {
    if (start == null || end == null) return
    val text = editor.text.toString()
    val startPosition = lspPositionAtOffset(text, start) ?: return
    val endPosition = lspPositionAtOffset(text, end) ?: return
    editor.setSelectionRegion(
        startPosition.line,
        startPosition.character,
        endPosition.line,
        endPosition.character,
        false
    )
}

private fun restoreScroll(editor: CodeEditor, scrollX: Int?, scrollY: Int?, fallbackLine: Int) {
    val targetY = when {
        scrollY != null -> scrollY.coerceIn(0, editor.scrollMaxY.coerceAtLeast(0))
        fallbackLine > 0 -> {
            val line = fallbackLine.coerceIn(0, (editor.lineCount - 1).coerceAtLeast(0))
            lineTopScrollOffset(editor, line) ?: 0
        }
        else -> 0
    }
    val targetX = (scrollX ?: editor.offsetX).coerceIn(0, editor.scrollMaxX.coerceAtLeast(0))
    if (targetX == editor.offsetX && targetY == editor.offsetY) return
    val scroller = editor.scroller
    scroller.startScroll(editor.offsetX, editor.offsetY, targetX - editor.offsetX, targetY - editor.offsetY, 0)
    scroller.abortAnimation()
    editor.invalidate()
}

/** 无动画落位到指定垂直滚动量，与 sora 内部 ensurePositionVisible 的无动画分支同款做法。 */
private fun scrollVerticallyTo(editor: CodeEditor, offsetY: Int) {
    val scroller = editor.scroller
    scroller.startScroll(editor.offsetX, editor.offsetY, 0, offsetY - editor.offsetY, 0)
    scroller.abortAnimation()
    editor.invalidate()
}

/** 传给插件动作/页面的选中文本上限，避免大型选区撑爆 JSON 与页面桥。 */
private const val MAX_PLUGIN_SELECTION_CHARS = 16_000

/** 传给插件动作的编辑器全文上限；超过时只给 documentTruncated 标记。 */
private const val MAX_PLUGIN_DOCUMENT_CHARS = 1024 * 1024

/**
 * 把插件返回的替换区间应用到编辑器。行列由插件按 1 基、end 半开给出；
 * 任一区间越界或彼此重叠时整批放弃，不做部分写入。
 */
private fun applyPluginEdits(editor: CodeEditor?, edits: List<PluginTextEdit>): Boolean {
    editor ?: return false
    if (edits.isEmpty()) return true
    val text = editor.text
    val resolved = ArrayList<Triple<Int, Int, String>>(edits.size)
    for (edit in edits) {
        val startLine = edit.startLine - 1
        val endLine = edit.endLine - 1
        if (startLine !in 0 until text.lineCount || endLine !in 0 until text.lineCount) return false
        if (edit.startColumn - 1 > text.getLine(startLine).length) return false
        if (edit.endColumn - 1 > text.getLine(endLine).length) return false
        val start = text.getCharIndex(startLine, edit.startColumn - 1)
        val end = text.getCharIndex(endLine, edit.endColumn - 1)
        if (start > end) return false
        resolved += Triple(start, end, edit.newText)
    }
    resolved.sortByDescending { it.first }
    for (index in 1 until resolved.size) {
        if (resolved[index].second > resolved[index - 1].first) return false
    }
    text.beginBatchEdit()
    try {
        resolved.forEach { (start, end, newText) -> text.replace(start, end, newText) }
    } finally {
        text.endBatchEdit()
    }
    return true
}