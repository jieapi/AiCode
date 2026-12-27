package com.aicode

import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import com.aicode.core.ui.ImageSource
import com.aicode.core.ui.ImageViewerRequest
import com.aicode.core.ui.ImageViewerState
import com.aicode.core.util.ApkInstaller
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.ExternalSessionCreateOutcome
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.presentation.WorkspaceSessionGroup
import com.aicode.feature.agent.presentation.component.ChatDrawerContent
import com.aicode.feature.agent.presentation.component.LocalChatAnimationsEnabled
import com.aicode.feature.agent.presentation.component.openSentAttachment
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.workspace.model.Workspace
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 文件树里点击即在内置查看器预览的图片格式（与 sendFile 的图片判定一致）。 */
private val PREVIEWABLE_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** 文件树里点击即调系统安装器的安装包格式。 */
private val INSTALLABLE_APK_EXTS = setOf("apk", "apks", "xapk")

/** 侧边栏文件页写操作失败提示（新建 / 重命名 / 删除共用）。 */
private fun toastFileOpFailed(context: android.content.Context, messageRes: Int) {
    Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_SHORT).show()
}

/** 侧栏内容：modal 抽屉与大屏常驻栏共用同一份，不在两处重复几十行参数。 */
@Composable
internal fun ChatDrawerBody(
    animationsEnabled: Boolean,
    agentViewModel: AIAgentViewModel,
    workspaceViewModel: WorkspaceViewModel,
    navController: NavHostController,
    drawerState: DrawerState,
    scope: CoroutineScope,
    modalDrawerOpen: Boolean,
    currentWorkspace: Workspace?,
    workspaceGroups: List<WorkspaceSessionGroup>,
    workspaceNavigation: WorkspaceNavigationStateHolder,
    revealChatOnPhone: () -> Unit,
    openWorkbench: (WorkbenchPaneKind) -> Unit,
    openFile: (String, Int) -> Unit,
    imageViewerState: ImageViewerState,
    drawerFilesRequest: Int?,
    onOpenFilesRequestHandled: () -> Unit,
    drawerPluginEntries: List<PluginUiEntry>,
    sessionPluginEntries: List<PluginUiEntry>,
    fileTreePluginEntries: List<PluginUiEntry>,
    pluginLanguageTag: String,
    runPluginEntry: (PluginUiEntry, PluginEntryContext) -> Unit
) {
    val context = LocalContext.current

    // ── 导出会话：SAF 保存文件 ──
    var pendingExportSessionId by remember { mutableStateOf<String?>(null) }
    val sessionExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val sessionId = pendingExportSessionId
        if (uri != null && sessionId != null) {
            scope.launch {
                val os = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                if (os != null) {
                    agentViewModel.exportSession(sessionId, os) { success ->
                        Toast.makeText(
                            context,
                            context.getString(if (success) R.string.chat_export_session_done else R.string.chat_export_session_failed),
                            if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Toast.makeText(context, context.getString(R.string.chat_export_session_failed), Toast.LENGTH_LONG).show()
                }
                pendingExportSessionId = null
            }
        } else {
            pendingExportSessionId = null
        }
    }

    // 侧栏需要的数据。
    val sidebarPreferences by workspaceViewModel.sidebarPreferences.collectAsStateWithLifecycle()
    val isLoadingSessions by agentViewModel.isLoadingSessions.collectAsStateWithLifecycle()
    val isInitializingWorkspace by workspaceViewModel.isInitializing.collectAsStateWithLifecycle()
    val unplacedExternalSessionGroups by agentViewModel.unplacedExternalSessionGroups.collectAsStateWithLifecycle()
    val activeExternalSession by agentViewModel.activeExternalSession.collectAsStateWithLifecycle()
    val currentSessionId by agentViewModel.currentSessionId.collectAsStateWithLifecycle()
    val agentStates by agentViewModel.agentStates.collectAsStateWithLifecycle()
    val awaitingPermissionSessionIds by agentViewModel.awaitingPermissionSessionIds.collectAsStateWithLifecycle()
    val subSessionsByParent by agentViewModel.subSessionsByParent.collectAsStateWithLifecycle()
    val expandedPaths by agentViewModel.fileBrowse.expandedPaths.collectAsStateWithLifecycle()
    val expandingPath by agentViewModel.fileBrowse.expandingPath.collectAsStateWithLifecycle()
    val fileOpPaths by agentViewModel.fileBrowse.fileOpPaths.collectAsStateWithLifecycle()
    val browseState by agentViewModel.fileBrowse.browseState.collectAsStateWithLifecycle()
    val browseClipboard by agentViewModel.fileBrowse.browseClipboard.collectAsStateWithLifecycle()
    val pasteConflict by agentViewModel.fileBrowse.pasteConflict.collectAsStateWithLifecycle()
    val chatSearchQuery by agentViewModel.chatSearchQuery.collectAsStateWithLifecycle()
    val chatSearchState by agentViewModel.chatSearchState.collectAsStateWithLifecycle()

    // 文件树里点文件：图片进内置全屏查看器、APK 走系统安装器，其余仍进编辑器。
    val openTreeEntry: (String) -> Unit = { path ->
        val name = path.trimEnd('/').substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        when {
            ext in PREVIEWABLE_IMAGE_EXTS -> imageViewerState.show(
                ImageViewerRequest(listOf(ImageSource.ContainerPath(path)), name)
            )
            ext in INSTALLABLE_APK_EXTS -> scope.launch {
                openSentAttachment(
                    context,
                    AgentAttachment(
                        fileName = name,
                        containerPath = path,
                        localPath = "",
                        mimeType = ApkInstaller.APK_MIME_TYPE,
                        sizeBytes = 0L,
                        isImage = false
                    ),
                    agentViewModel.fileAccess
                )
            }
            else -> openFile(path, 0)
        }
    }

    CompositionLocalProvider(LocalChatAnimationsEnabled provides animationsEnabled) {
        ChatDrawerContent(
            workspaceGroups = workspaceGroups,
            sidebarPreferences = sidebarPreferences,
            currentWorkspaceRef = currentWorkspace?.ref,
            sessionsLoading = isInitializingWorkspace || isLoadingSessions ||
                (currentWorkspace != null && currentSessionId == null),
            externalSessionGroups = unplacedExternalSessionGroups,
            currentExternalSessionId = activeExternalSession?.id,
            onSelectExternalSession = { session ->
                revealChatOnPhone()
                val ownerGroup = workspaceGroups.firstOrNull { group -> group.externalSessions.any { it.id == session.id } }
                if (ownerGroup != null && ownerGroup.ref != currentWorkspace?.ref) {
                    workspaceNavigation.requestWorkspaceNavigation(
                        WorkspaceNavigation(ownerGroup.ref, ownerGroup.path, externalSession = session)
                    )
                } else {
                    agentViewModel.openExternalSession(session)
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onDeleteExternalSession = { session -> agentViewModel.deleteExternalSession(session) },
            onRenameExternalSession = { session, title -> agentViewModel.renameExternalSession(session, title) },
            onTogglePinExternalSession = { session -> agentViewModel.togglePinExternalSession(session) },
            currentSessionId = currentSessionId,
            agentStates = agentStates,
            awaitingPermissionSessionIds = awaitingPermissionSessionIds,
            subSessionsByParent = subSessionsByParent,
            browseState = browseState,
            expandedPaths = expandedPaths,
            expandingPath = expandingPath,
            fileOpPaths = fileOpPaths,
            clipboard = browseClipboard,
            pasteConflict = pasteConflict,
            workspaceName = currentWorkspace?.let { sidebarPreferences.alias(it.ref) ?: it.name }.orEmpty(),
            onToggleExpand = { agentViewModel.fileBrowse.toggleExpand(it) },
            onOpenFile = openTreeEntry,
            onRefreshBrowse = { agentViewModel.refreshBrowse() },
            onCreateFile = { parent, name ->
                agentViewModel.fileBrowse.createBrowseFile(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onCreateFolder = { parent, name ->
                agentViewModel.fileBrowse.createBrowseFolder(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onRenameEntry = { path, newName ->
                agentViewModel.fileBrowse.renameBrowseEntry(path, newName) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_rename_failed)
                }
            },
            onDeleteEntry = { path ->
                agentViewModel.fileBrowse.deleteBrowseEntry(path) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_delete_failed)
                }
            },
            onCopyEntry = { path, name ->
                agentViewModel.fileBrowse.copyBrowseEntry(path, name)
            },
            onCutEntry = { path, name ->
                agentViewModel.fileBrowse.cutBrowseEntry(path, name)
            },
            onPasteEntry = { targetDir, onResult ->
                agentViewModel.fileBrowse.pasteBrowseEntry(targetDir, onResult)
            },
            onClearClipboard = { agentViewModel.fileBrowse.clearBrowseClipboard() },
            onAddLocalFolder = { uri ->
                agentViewModel.fileBrowse.addLocalFolder(uri) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_add_folder_failed)
                }
            },
            onRemoveLocalFolder = { hostPath -> agentViewModel.fileBrowse.removeLocalFolder(hostPath) },
            onAddContainerFolder = { path, onResult ->
                agentViewModel.fileBrowse.addContainerFolder(path) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_mount_container_failed)
                    onResult(ok)
                }
            },
            onRemoveContainerFolder = { path -> agentViewModel.fileBrowse.removeContainerFolder(path) },
            onRemoveSafFolder = { path -> agentViewModel.fileBrowse.removeSafFolder(path) },
            onRootOrderChange = { order -> agentViewModel.fileBrowse.setRootOrder(order) },
            onListContainerDirs = { path, onResult ->
                agentViewModel.fileBrowse.listContainerDirs(path, onResult)
            },
            onUploadFiles = { dir, uris ->
                agentViewModel.fileBrowse.uploadBrowseFiles(dir, uris) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_upload_failed)
                }
            },
            onUploadFolder = { dir, uri ->
                agentViewModel.fileBrowse.uploadBrowseFolder(dir, uri) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_upload_failed)
                }
            },
            onPasteOverwrite = { agentViewModel.fileBrowse.pasteBrowseEntryOverwrite() },
            onCancelPasteOverwrite = { agentViewModel.fileBrowse.clearPasteConflict() },
            onSelect = { session ->
                val group = workspaceNavigation.groupForSession(session)
                if (group != null) {
                    workspaceNavigation.requestWorkspaceNavigation(
                        WorkspaceNavigation(group.ref, group.path, sessionId = session.id)
                    )
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onNewSessionInWorkspace = { group ->
                scope.launch {
                    when (val outcome = agentViewModel.createExternalSessionInWorkspace(group.ref)) {
                        is ExternalSessionCreateOutcome.Created -> workspaceNavigation.requestWorkspaceNavigation(
                            WorkspaceNavigation(group.ref, group.path, externalSession = outcome.session)
                        )
                        is ExternalSessionCreateOutcome.Failed -> Toast.makeText(
                            context,
                            context.getString(R.string.chat_external_session_create_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                        ExternalSessionCreateOutcome.NotHandled -> workspaceNavigation.requestWorkspaceNavigation(
                            WorkspaceNavigation(group.ref, group.path, newSession = true)
                        )
                    }
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onWorkspaceDialog = { workspaceNavigation.workspaceSidebarDialog = it },
            onWorkspacesCollapsedChange = { refs, collapsed -> workspaceViewModel.setWorkspacesCollapsed(refs, collapsed) },
            onWorkspaceOrderChange = { refs -> workspaceViewModel.setWorkspaceOrder(refs) },
            onDelete = { agentViewModel.deleteSession(it.id) },
            onDeleteSessions = { agentViewModel.deleteSessions(it) },
            onRename = { session, title -> agentViewModel.renameSession(session.id, title) },
            onTogglePin = { agentViewModel.togglePinSession(it.id) },
            onExport = { session ->
                pendingExportSessionId = session.id
                val safeTitle = session.title.replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
                sessionExportLauncher.launch("aicode-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
            },
            onNavigateToBrowser = {
                openWorkbench(WorkbenchPaneKind.BROWSER)
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onNavigateToSettings = {
                navController.navigate("settings")
                if (modalDrawerOpen) scope.launch { drawerState.snapTo(DrawerValue.Closed) }
            },
            pluginEntries = drawerPluginEntries,
            pluginLanguageTag = pluginLanguageTag,
            onPluginEntry = { entry -> runPluginEntry(entry, PluginEntryContext()) },
            sessionPluginEntries = sessionPluginEntries,
            onSessionPluginEntry = { session, entry ->
                runPluginEntry(entry, PluginEntryContext(sessionId = session.id))
            },
            filePluginEntries = fileTreePluginEntries,
            onFilePluginEntry = { node, entry ->
                runPluginEntry(
                    entry,
                    PluginEntryContext(
                        path = node.path,
                        isDirectory = node.entry.isDirectory
                    )
                )
            },
            searchQuery = chatSearchQuery,
            searchState = chatSearchState,
            onSearchQueryChange = { agentViewModel.updateChatSearchQuery(it) },
            onClearSearch = { agentViewModel.clearChatSearch() },
            onOpenSearchHit = { hit ->
                val group = if (hit.workspaceRef != null) {
                    workspaceGroups.firstOrNull { it.ref == hit.workspaceRef }
                } else {
                    workspaceGroups.filter { it.path == hit.workspacePath }.singleOrNull()
                }
                if (group != null) {
                    workspaceNavigation.requestWorkspaceNavigation(
                        WorkspaceNavigation(group.ref, group.path, sessionId = hit.sessionId, messageId = hit.messageId)
                    )
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            openFilesRequest = drawerFilesRequest,
            onOpenFilesRequestHandled = onOpenFilesRequestHandled
        )
    }
}
