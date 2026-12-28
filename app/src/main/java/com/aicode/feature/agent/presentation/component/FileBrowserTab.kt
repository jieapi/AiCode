package com.aicode.feature.agent.presentation.component

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.net.Uri
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import com.aicode.core.ui.AdaptiveModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import com.aicode.core.ui.AppTextField
import com.aicode.core.ui.dialogTextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aicode.core.theme.LocalThemeIcons
import com.aicode.core.theme.Spacing
import com.aicode.core.theme.findFileIcon
import com.aicode.core.ui.AppIcon
import com.aicode.core.ui.rememberThemeIconBitmap
import com.aicode.feature.agent.presentation.BrowseClipboard
import com.aicode.feature.agent.presentation.FileBrowseState
import com.aicode.feature.agent.presentation.FileTreeNode
import com.aicode.feature.agent.presentation.FileTreeRoot
import com.aicode.feature.workspace.domain.UriPathResolver
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.ui.pluginPageIcon
import com.aicode.feature.execution.domain.WorkspacePathMapper
import com.aicode.core.workspace.FileEntry
import com.aicode.core.workspace.isValidFileEntryName
import com.aicode.core.ui.ChevronRotationStyle
import com.aicode.core.ui.ExpandableChevronIcon
import com.aicode.core.ui.containerOsLogo
import compose.icons.FeatherIcons
import compose.icons.feathericons.Clipboard
import compose.icons.feathericons.Box
import compose.icons.feathericons.Copy
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.FilePlus
import compose.icons.feathericons.Folder
import compose.icons.feathericons.FolderPlus
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.MoreHorizontal
import compose.icons.feathericons.Plus
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Server
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.Upload
import compose.icons.feathericons.UploadCloud
import compose.icons.feathericons.X
import androidx.compose.ui.res.stringResource
import com.aicode.R
import kotlinx.coroutines.delay
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Tab1：当前工作区的文件树。从工作区根就地展开，缩进表示层级；
 * 每行共享同一横向滚动，路径过深时左右滑动查看完整名称，不再截断成省略号。
 * 顶部标题为当前工作区名，右侧「+」添加设备上的文件夹、「⟳」重读全部目录。
 * 新建文件/文件夹、上传与移除本机文件夹均通过长按目录（含根）行的菜单发起。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FileBrowserTab(
    workspaceName: String,
    state: FileBrowseState,
    listState: LazyListState,
    hScroll: ScrollState,
    expandedPaths: Set<String>,
    expandingPath: String?,
    fileOpPaths: Set<String>,
    clipboard: BrowseClipboard?,
    onToggleExpand: (String) -> Unit,
    onOpenFile: (String) -> Unit,
    onRefresh: () -> Unit,
    onCreateFile: (String, String) -> Unit,
    onCreateFolder: (String, String) -> Unit,
    onRenameEntry: (String, String) -> Unit,
    onDeleteEntry: (String) -> Unit,
    onCopyEntry: (String, String) -> Unit,
    onCutEntry: (String, String) -> Unit,
    onPasteEntry: (String, (Boolean) -> Unit) -> Unit,
    onClearClipboard: () -> Unit,
    onAddLocalFolder: (Uri) -> Unit,
    onRemoveLocalFolder: (String) -> Unit,
    onAddContainerFolder: (String, (Boolean) -> Unit) -> Unit,
    onRemoveContainerFolder: (String) -> Unit,
    onRemoveSafFolder: (String) -> Unit,
    onRootOrderChange: (List<String>) -> Unit,
    onListContainerDirs: (String, (List<FileEntry>?) -> Unit) -> Unit,
    onUploadFiles: (String, List<Uri>) -> Unit,
    onUploadFolder: (String, Uri) -> Unit,
    filePluginEntries: List<PluginUiEntry> = emptyList(),
    pluginLanguageTag: String = "zh-CN",
    onFilePluginEntry: (FileTreeNode, PluginUiEntry) -> Unit = { _, _ -> }
) {
    var creating by remember { mutableStateOf<CreateTarget?>(null) }
    var menuNode by remember { mutableStateOf<FileTreeNode?>(null) }
    var pendingRename by remember { mutableStateOf<FileTreeNode?>(null) }
    var pendingDelete by remember { mutableStateOf<FileTreeNode?>(null) }
    // 上传时记住长按的目标目录；系统选择器回调时目标目录行可能已被刷新，不能用菜单节点。
    var uploadTarget by remember { mutableStateOf<String?>(null) }
    var pendingLocalFolderUri by remember { mutableStateOf<Uri?>(null) }
    var showMountChooser by remember { mutableStateOf(false) }
    var showContainerPicker by remember { mutableStateOf(false) }
    var dragRootOrder by remember { mutableStateOf<List<String>?>(null) }
    var pendingRootOrder by remember { mutableStateOf<List<String>?>(null) }
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val draggingState = rememberReorderableLazyListState(listState) { from, to ->
        val order = dragRootOrder ?: return@rememberReorderableLazyListState
        val fromKey = from.key as? String ?: return@rememberReorderableLazyListState
        val toKey = to.key as? String ?: return@rememberReorderableLazyListState
        val fromIndex = order.indexOf(fromKey)
        val toIndex = order.indexOf(toKey)
        if (fromIndex >= 0 && toIndex >= 0 && fromIndex != toIndex) {
            dragRootOrder = order.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val uri = pendingLocalFolderUri
        pendingLocalFolderUri = null
        if (uri != null) {
            val readGranted = result[Manifest.permission.READ_EXTERNAL_STORAGE] == true
            if (!readGranted) {
                Toast.makeText(
                    context,
                    context.getString(R.string.file_browser_storage_permission_denied),
                    Toast.LENGTH_LONG
                ).show()
            }
            onAddLocalFolder(uri)
        }
    }
    val localFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            // 外部存储目录需要存储权限才能按宿主路径访问并挂载到容器 /mnt；
            // 非外部存储 provider（如 app 私有目录）直接走 SAF。
            if (UriPathResolver.toFilePath(context, uri) != null && !hasStoragePermission(context)) {
                pendingLocalFolderUri = uri
                storagePermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            } else {
                onAddLocalFolder(uri)
            }
        }
    }
    val uploadFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val target = uploadTarget
        uploadTarget = null
        if (target != null && uris.isNotEmpty()) onUploadFiles(target, uris)
    }
    val uploadFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        val target = uploadTarget
        uploadTarget = null
        if (target != null && uri != null) onUploadFolder(target, uri)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        val title = if (workspaceName.isBlank()) stringResource(R.string.file_browser_title) else workspaceName
        // 标题行：当前工作区名 + 剪贴板/进行中指示 + 添加本机文件夹 + 刷新。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            clipboard?.let { clip ->
                ClipboardIndicator(
                    clipboard = clip,
                    onClear = onClearClipboard,
                    modifier = Modifier.padding(end = Spacing.xs)
                )
            }
            if (fileOpPaths.isNotEmpty()) {
                DrawerProgressIndicator(
                    modifier = Modifier.padding(end = Spacing.xs).size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = { showMountChooser = true },
                modifier = Modifier.size(32.dp)
            ) {
                AppIcon(
                    themeKey = "drawer.addFolder",
                    imageVector = FeatherIcons.Plus,
                    contentDescription = stringResource(R.string.file_browser_mount_title),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = onRefresh,
                modifier = Modifier.size(32.dp)
            ) {
                AppIcon(
                    themeKey = "drawer.refreshFiles",
                    imageVector = FeatherIcons.RefreshCw,
                    contentDescription = stringResource(R.string.file_browser_refresh),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            when (state) {
                is FileBrowseState.Loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    DrawerProgressIndicator(modifier = Modifier.size(24.dp))
                }

                is FileBrowseState.Error -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = state.detail ?: stringResource(R.string.file_browser_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = Spacing.md)
                    )
                }

                is FileBrowseState.Success -> {
                    val textMeasurer = rememberTextMeasurer()
                    val textStyle = MaterialTheme.typography.bodyMedium
                    val density = LocalDensity.current
                    val rootKeys = remember(state.nodes) { state.nodes.mapNotNull { it.root?.key } }
                    val baseRootKeys = pendingRootOrder
                        ?.takeIf { it.size == rootKeys.size && it.toSet() == rootKeys.toSet() }
                        ?: rootKeys
                    LaunchedEffect(rootKeys, pendingRootOrder) {
                        if (pendingRootOrder == rootKeys) pendingRootOrder = null
                    }
                    val shownRootKeys = dragRootOrder ?: baseRootKeys
                    val displayNodes = remember(state.nodes, shownRootKeys) {
                        if (shownRootKeys == rootKeys) {
                            state.nodes
                        } else {
                            val blocks = LinkedHashMap<String, MutableList<FileTreeNode>>()
                            var currentRootKey: String? = null
                            for (node in state.nodes) {
                                node.root?.key?.let { currentRootKey = it }
                                val key = currentRootKey ?: continue
                                blocks.getOrPut(key) { mutableListOf() } += node
                            }
                            shownRootKeys.flatMap { blocks[it].orEmpty() }
                        }
                    }
                    // 预算最宽一行的内容宽度（固定开销 + 缩进 + 文本），供所有行取统一宽度，
                    // 以实现整棵树统一横向平移（而非每行各自滚动）。
                    // 逐个 measure 在大目录下会在组合期同步跑上千次文本测量；先按「缩进 + 字符宽度权重」
                    // 挑出最宽的那一行，只对它做一次真实测量。估算不精确，但这里只用来给横向滚动留够宽度。
                    val maxContentPx = remember(state.nodes, textStyle) {
                        with(density) {
                            val widest = state.nodes.maxByOrNull { node ->
                                node.depth * 4 + node.displayName.sumOf { ch -> if (ch.code > 0x2E80) 2 else 1 }
                            } ?: return@with 0
                            val textW = textMeasurer.measure(widest.displayName, textStyle).size.width
                            (FILE_TREE_ROW_OVERHEAD.toPx() + (Spacing.lg * widest.depth).toPx() + textW).toInt()
                        }
                    }
                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val rowWidthPx = maxOf(constraints.maxWidth, maxContentPx)
                        val rowWidth = with(density) { rowWidthPx.toDp() }
                        val viewportWidth = with(density) { constraints.maxWidth.toDp() }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxHeight()
                                .horizontalScroll(hScroll)
                        ) {
                            items(displayNodes, key = { it.key }) { node ->
                                val animateModifier = Modifier.animateItem(
                                    fadeInSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                                    fadeOutSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                                    placementSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing)
                                )
                                if (node.root != null) {
                                    ReorderableItem(
                                        state = draggingState,
                                        key = node.key,
                                        animateItemModifier = animateModifier
                                    ) {
                                        FileTreeRow(
                                            node = node,
                                            rowWidth = viewportWidth,
                                            expanding = node.entry.isDirectory && node.path == expandingPath,
                                            busy = node.path in fileOpPaths,
                                            onClick = {
                                                if (node.entry.isDirectory) onToggleExpand(node.path)
                                                else onOpenFile(node.path)
                                            },
                                            onLongClick = null,
                                            onMore = { menuNode = node },
                                            dragModifier = Modifier.longPressDraggableHandle(
                                                onDragStarted = {
                                                    dragRootOrder = rootKeys
                                                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                                },
                                                onDragStopped = {
                                                    val dropped = dragRootOrder
                                                    if (dropped != null && dropped != rootKeys) {
                                                        pendingRootOrder = dropped
                                                        onRootOrderChange(dropped)
                                                    }
                                                    dragRootOrder = null
                                                    haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                                }
                                            ),
                                            modifier = Modifier
                                        )
                                    }
                                } else {
                                    FileTreeRow(
                                        node = node,
                                        rowWidth = rowWidth,
                                        expanding = node.entry.isDirectory && node.path == expandingPath,
                                        busy = node.path in fileOpPaths,
                                        onClick = {
                                            if (node.entry.isDirectory) onToggleExpand(node.path)
                                            else onOpenFile(node.path)
                                        },
                                        onLongClick = { menuNode = node },
                                        onMore = null,
                                        dragModifier = Modifier,
                                        modifier = animateModifier
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    creating?.let { target ->
        FileNameInputDialog(
            title = stringResource(
                if (target.kind == CreateKind.FILE) R.string.file_browser_new_file
                else R.string.file_browser_new_folder
            ),
            confirmLabel = stringResource(R.string.common_create),
            initialName = "",
            onConfirm = { name ->
                if (target.kind == CreateKind.FILE) onCreateFile(target.parent, name)
                else onCreateFolder(target.parent, name)
                creating = null
            },
            onDismiss = { creating = null }
        )
    }

    menuNode?.let { node ->
        val root = node.root
        // 上传是从设备选择文件/文件夹写入当前目录：只对容器内目录（工作区、容器、其子目录）提供，
        // 本机文件夹本来就在设备上，不需要上传。
        val isLocalFolderPath = WorkspacePathMapper.isLocalFolderContainerPath(node.path)
        val uploadFileAction: (() -> Unit)? = if (node.entry.isDirectory && !isLocalFolderPath) {
            {
                menuNode = null
                uploadTarget = node.path
                uploadFileLauncher.launch(arrayOf("*/*"))
            }
        } else null
        val uploadFolderAction: (() -> Unit)? = if (node.entry.isDirectory && !isLocalFolderPath) {
            {
                menuNode = null
                uploadTarget = node.path
                uploadFolderLauncher.launch(null)
            }
        } else null
        val removeFolderAction: (() -> Unit)? = when (root) {
            is FileTreeRoot.LocalFolder -> {
                {
                    menuNode = null
                    onRemoveLocalFolder(root.hostPath)
                }
            }
            is FileTreeRoot.ContainerFolder -> {
                {
                    menuNode = null
                    onRemoveContainerFolder(root.path)
                }
            }
            is FileTreeRoot.SafFolder -> {
                {
                    menuNode = null
                    onRemoveSafFolder(root.path)
                }
            }
            else -> null
        }
        FileTreeActionSheet(
            node = node,
            clipboard = clipboard,
            onUploadFile = uploadFileAction,
            onUploadFolder = uploadFolderAction,
            onRemoveLocalFolder = removeFolderAction,
            onNewFile = {
                menuNode = null
                if (node.root == null && node.path !in expandedPaths) onToggleExpand(node.path)
                creating = CreateTarget(node.path, CreateKind.FILE)
            },
            onNewFolder = {
                menuNode = null
                if (node.root == null && node.path !in expandedPaths) onToggleExpand(node.path)
                creating = CreateTarget(node.path, CreateKind.FOLDER)
            },
            onRename = {
                menuNode = null
                pendingRename = node
            },
            onDelete = {
                menuNode = null
                pendingDelete = node
            },
            onCopy = {
                menuNode = null
                onCopyEntry(node.path, node.entry.name)
            },
            onCut = {
                menuNode = null
                onCutEntry(node.path, node.entry.name)
            },
            onPasteHere = {
                val target = node.path
                menuNode = null
                onPasteEntry(target) { /* 结果由调用方决定是否提示，这里保持静默 */ }
            },
            pluginEntries = filePluginEntries,
            pluginLanguageTag = pluginLanguageTag,
            onPluginEntry = { entry -> onFilePluginEntry(node, entry) },
            onDismiss = { menuNode = null }
        )
    }

    pendingRename?.let { node ->
        FileNameInputDialog(
            title = stringResource(R.string.common_rename),
            confirmLabel = stringResource(R.string.common_rename),
            initialName = node.entry.name,
            onConfirm = { name ->
                onRenameEntry(node.path, name)
                pendingRename = null
            },
            onDismiss = { pendingRename = null }
        )
    }

    pendingDelete?.let { node ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.common_delete)) },
            text = {
                Text(
                    stringResource(
                        if (node.entry.isDirectory) {
                            R.string.file_browser_delete_folder_confirm
                        } else {
                            R.string.file_browser_delete_file_confirm
                        },
                        node.entry.name
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteEntry(node.path)
                    pendingDelete = null
                }) { Text(stringResource(R.string.common_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.common_cancel)) }
            }
        )
    }

    if (showMountChooser) {
        AdaptiveModalBottomSheet(
            onDismissRequest = { showMountChooser = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = Spacing.xl)
            ) {
                Text(
                    text = stringResource(R.string.file_browser_mount_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = Spacing.lg)
                        .padding(bottom = Spacing.md)
                )
                SheetActionRow(
                    icon = FeatherIcons.HardDrive,
                    label = stringResource(R.string.file_browser_mount_device),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = {
                        showMountChooser = false
                        localFolderLauncher.launch(null)
                    }
                )
                SheetActionRow(
                    icon = FeatherIcons.Server,
                    label = stringResource(R.string.file_browser_mount_container),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = {
                        showMountChooser = false
                        showContainerPicker = true
                    }
                )
            }
        }
    }

    if (showContainerPicker) {
        ContainerFolderPickerDialog(
            onListDirs = onListContainerDirs,
            onConfirm = { path ->
                showContainerPicker = false
                onAddContainerFolder(path) { /* 失败提示由调用方 toast */ }
            },
            onDismiss = { showContainerPicker = false }
        )
    }
}

/** 新建对象类型，决定确认后调创建文件还是创建文件夹。 */
private enum class CreateKind { FILE, FOLDER }

/** 新建目标：在哪个目录（[parent]）下新建，以及新建文件还是文件夹（[kind]）。 */
private data class CreateTarget(val parent: String, val kind: CreateKind)

/** 新建 / 重命名共用的名称输入弹窗：名称非法或与原名相同时禁用确认。 */
@Composable
private fun FileNameInputDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            AppTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = stringResource(R.string.file_browser_name_label),
                modifier = Modifier.fillMaxWidth(),
                colors = dialogTextFieldColors()
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name) },
                enabled = isValidFileEntryName(name) && name.trim() != initialName
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        }
    )
}

/** 剪切板指示器：右上角刷新按钮旁的主题色图标，显示复制/剪切状态，点击清空。 */
@Composable
private fun ClipboardIndicator(
    clipboard: BrowseClipboard,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClear,
        modifier = modifier.size(32.dp)
    ) {
        AppIcon(
            imageVector = if (clipboard.isCut) Icons.Filled.ContentCut else FeatherIcons.Copy,
            contentDescription = stringResource(
                if (clipboard.isCut) R.string.file_browser_clipboard_cut
                else R.string.file_browser_clipboard_copy
            ),
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.primary
        )
    }
}

/** 文件树节点长按弹出的功能菜单：容器内目录（含工作区根）可新建与上传文件/文件夹，
 * 非根节点可复制/剪切/重命名/删除，剪切板非空时目录可「粘贴到此处」；本机文件夹根可移除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileTreeActionSheet(
    node: FileTreeNode,
    clipboard: BrowseClipboard?,
    onUploadFile: (() -> Unit)?,
    onUploadFolder: (() -> Unit)?,
    onRemoveLocalFolder: (() -> Unit)?,
    onNewFile: () -> Unit,
    onNewFolder: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPasteHere: () -> Unit,
    pluginEntries: List<PluginUiEntry>,
    pluginLanguageTag: String,
    onPluginEntry: (PluginUiEntry) -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Spacing.xl)
        ) {
            Text(
                text = node.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = Spacing.lg)
                    .padding(bottom = Spacing.md)
            )
            // 剪切板非空且当前节点是目录 / 根：优先提供「粘贴到此处」。
            if (clipboard != null && node.entry.isDirectory) {
                SheetActionRow(
                    icon = FeatherIcons.Clipboard,
                    label = stringResource(R.string.file_browser_paste_here),
                    tint = MaterialTheme.colorScheme.primary,
                    onClick = onPasteHere
                )
            }
            if (node.entry.isDirectory) {
                SheetActionRow(
                    icon = FeatherIcons.FilePlus,
                    label = stringResource(R.string.file_browser_new_file),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onNewFile
                )
                SheetActionRow(
                    icon = FeatherIcons.FolderPlus,
                    label = stringResource(R.string.file_browser_new_folder),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onNewFolder
                )
            }
            onUploadFile?.let { action ->
                SheetActionRow(
                    icon = FeatherIcons.Upload,
                    label = stringResource(R.string.file_browser_upload_file),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = action
                )
            }
            onUploadFolder?.let { action ->
                SheetActionRow(
                    icon = FeatherIcons.UploadCloud,
                    label = stringResource(R.string.file_browser_upload_folder),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = action
                )
            }
            if (node.root == null) {
                SheetActionRow(
                    icon = FeatherIcons.Copy,
                    label = stringResource(R.string.common_copy),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onCopy
                )
                SheetActionRow(
                    icon = Icons.Filled.ContentCut,
                    label = stringResource(R.string.common_cut),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onCut
                )
                SheetActionRow(
                    icon = FeatherIcons.Edit2,
                    label = stringResource(R.string.common_rename),
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onRename
                )
            }
            if (pluginEntries.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.settings_plugins),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                )
                pluginEntries.forEach { entry ->
                    SheetActionRow(
                        icon = pluginPageIcon(entry.icon),
                        label = entry.title.resolve(pluginLanguageTag),
                        tint = MaterialTheme.colorScheme.onSurface,
                        onClick = {
                            onDismiss()
                            onPluginEntry(entry)
                        }
                    )
                }
            }
            if (node.root == null) {
                SheetActionRow(
                    icon = FeatherIcons.Trash2,
                    label = stringResource(R.string.common_delete),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onDelete
                )
            }
            onRemoveLocalFolder?.let { action ->
                SheetActionRow(
                    icon = FeatherIcons.X,
                    label = stringResource(R.string.file_browser_remove_folder),
                    tint = MaterialTheme.colorScheme.error,
                    onClick = action
                )
            }
        }
    }
}

/** 文件树的一行：按 [FileTreeNode.depth] 缩进，目录带展开箭头。
 * 所有行取统一的 [rowWidth]（与外层 horizontalScroll 配合），横向滑动时整树一起平移，
 * 名称不截断、不换行。着色优先级：读取失败 > .gitignore 命中（橙）> dotfile（弱化）> 常规。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileTreeRow(
    node: FileTreeNode,
    rowWidth: Dp,
    expanding: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onMore: (() -> Unit)?,
    dragModifier: Modifier,
    modifier: Modifier = Modifier
) {
    // 展开加载态加最小延迟：本地模式列目录极快，避免每次展开都闪一下转圈。
    var showExpanding by remember { mutableStateOf(false) }
    LaunchedEffect(expanding) {
        if (expanding) {
            delay(180)
            showExpanding = true
        } else {
            showExpanding = false
        }
    }
    val isDotfile = node.root == null && node.entry.name.startsWith(".")
    val decorationColor: Color? = when {
        node.hasError -> MaterialTheme.colorScheme.error
        node.ignored -> FileTreeIgnoredColor
        isDotfile -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
        else -> null
    }
    Row(
        modifier = modifier
            .width(rowWidth)
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (onLongClick != null) {
                    Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                } else {
                    Modifier.clickable(onClick = onClick)
                }
            )
            .then(dragModifier)
            .padding(vertical = Spacing.xs + 2.dp)
            .padding(start = Spacing.sm, end = Spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.width(Spacing.lg * node.depth))
        if (node.entry.isDirectory) {
            if (showExpanding) {
                DrawerProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                ExpandableChevronIcon(
                    expanded = node.isExpanded,
                    style = ChevronRotationStyle.RIGHT_DOWN,
                    contentDescription = stringResource(
                        if (node.isExpanded) R.string.file_browser_collapse else R.string.file_browser_expand
                    ),
                    size = 16.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Spacer(Modifier.width(Spacing.xs))
        if (busy) {
            DrawerProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            FileTreeIcon(node = node, decorationColor = decorationColor)
        }
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = node.displayName,
            style = MaterialTheme.typography.bodyMedium,
            color = decorationColor ?: MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            overflow = if (onMore != null) TextOverflow.Ellipsis else TextOverflow.Clip,
            modifier = if (onMore != null) Modifier.weight(1f) else Modifier
        )
        if (onMore != null) {
            IconButton(onClick = onMore, modifier = Modifier.size(28.dp)) {
                AppIcon(
                    imageVector = FeatherIcons.MoreHorizontal,
                    contentDescription = stringResource(R.string.common_more),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 文件树行的类型图标：目录用文件夹，文件按扩展名挑选单色线性图标。容器根用「容器与镜像」列表同款图标，
 * 本机文件夹根用「添加外部工作区」同款磁盘图标。
 * [decorationColor] 非空时统一染色（.gitignore/dotfile 弱化）。 */
@Composable
private fun FileTreeIcon(node: FileTreeNode, decorationColor: Color?) {
    val containerRoot = node.root as? FileTreeRoot.Container
    if (containerRoot != null) {
        val tint = decorationColor ?: MaterialTheme.colorScheme.primary
        val logo = containerOsLogo(containerRoot.osId)
        if (logo != null) {
            AppIcon(
                painter = logo,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint
            )
        } else {
            AppIcon(
                imageVector = if (containerRoot.remote) FeatherIcons.Server else FeatherIcons.HardDrive,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = tint
            )
        }
        return
    }
    if (node.root is FileTreeRoot.LocalFolder) {
        AppIcon(
            imageVector = FeatherIcons.HardDrive,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = decorationColor ?: MaterialTheme.colorScheme.primary
        )
        return
    }
    if (node.root is FileTreeRoot.SafFolder) {
        AppIcon(
            imageVector = FeatherIcons.Box,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = decorationColor ?: MaterialTheme.colorScheme.primary
        )
        return
    }
    val themeEntry = LocalThemeIcons.current.findFileIcon(node.entry.name, node.entry.isDirectory)
    val themeBitmap = rememberThemeIconBitmap(themeEntry)
    if (themeBitmap != null) {
        Image(
            bitmap = themeBitmap,
            contentDescription = null,
            modifier = Modifier
                .size(20.dp)
                .alpha(if (decorationColor != null) 0.55f else 1f)
        )
        return
    }
    val vector = if (node.entry.isDirectory) {
        FeatherIcons.Folder
    } else {
        fileTypeIconFor(node.entry.name)
    }
    AppIcon(
        imageVector = vector,
        contentDescription = null,
        modifier = Modifier.size(20.dp),
        tint = decorationColor
            ?: if (node.entry.isDirectory) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/** 外部存储目录按宿主路径挂载到容器所需读权限（targetSdk 28 legacy storage）。 */
private fun hasStoragePermission(context: android.content.Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
        PackageManager.PERMISSION_GRANTED

/** .gitignore 命中条目的弱化色（橙，类 VSCode）。 */
private val FileTreeIgnoredColor = Color(0xFFCC8844)

/** 文件树一行的显示名：根节点用根标签（工作区根 `workspace` / 当前容器名），其余用条目名。 */
private val FileTreeNode.displayName: String get() = root?.label ?: entry.name

/** 文件树一行除缩进与文本外的固定宽度开销（start 8 + 箭头 16 + 4 + 图标 20 + 8 + end 12），供预算整树统一行宽。 */
private val FILE_TREE_ROW_OVERHEAD = 68.dp
