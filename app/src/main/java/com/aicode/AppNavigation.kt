package com.aicode

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aicode.core.ui.EndModalDrawer
import com.aicode.core.ui.ImageSource
import com.aicode.core.ui.ImageViewerHost
import com.aicode.core.ui.ImageViewerRequest
import com.aicode.core.ui.LocalImageViewer
import com.aicode.core.ui.PAGE_MOTION_MS
import com.aicode.core.ui.enterFade
import com.aicode.core.ui.drawerWidth
import com.aicode.core.ui.isExpandedWidth
import com.aicode.core.ui.pageEnter
import com.aicode.core.ui.pageExit
import com.aicode.core.ui.rememberEndDrawerState
import com.aicode.core.ui.rememberImageViewerState
import com.aicode.core.ui.rememberViewerDecodeSpec
import com.aicode.core.util.ApkInstaller
import com.aicode.feature.agent.domain.model.AgentAttachment
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.component.chatImageLoader
import com.aicode.feature.agent.presentation.component.openSentAttachment
import com.aicode.feature.agent.presentation.dashboard.ChatPluginDashboardsViewModel
import com.aicode.feature.editor.presentation.CodeEditorViewModel
import com.aicode.feature.editor.presentation.EditorDocumentDialogs
import com.aicode.feature.editor.presentation.EditorEditSessionRegistry
import com.aicode.feature.onboarding.data.OnboardingStatus
import com.aicode.feature.onboarding.domain.OnboardingCoordinator
import com.aicode.feature.onboarding.domain.OnboardingStateHolder
import com.aicode.feature.onboarding.presentation.LocalOnboardingTargetRegistry
import com.aicode.feature.onboarding.presentation.OnboardingTargetRegistry
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginPage
import com.aicode.core.plugin.PluginUiActionResult
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.core.plugin.PluginUiEntryKind
import com.aicode.core.plugin.PluginUiSlots
import com.aicode.core.plugin.toFormValuesJson
import com.aicode.feature.plugin.presentation.PluginFilePickerHost
import com.aicode.feature.plugin.presentation.PluginFilePickerViewModel
import com.aicode.feature.plugin.presentation.PluginPageHost
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.plugin.presentation.currentLanguageTag
import com.aicode.feature.plugin.presentation.displayName
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsViewModel
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.UpdateCheckUiState
import com.aicode.core.ui.settingsPageBackground
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import com.aicode.feature.workspace.presentation.component.WorkspaceSidebarDialogHost
import com.aicode.navigation.ChatNavGraphState
import com.aicode.navigation.chatNavGraph
import com.aicode.navigation.pluginNavGraph
import com.aicode.navigation.settingsNavGraph
import com.aicode.navigation.toolsNavGraph
import com.aicode.R
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 点击即在内置查看器预览的图片格式（与 sendFile 的图片判定一致）。 */
private val PREVIEWABLE_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** 点击即调系统安装器的安装包格式。 */
private val INSTALLABLE_APK_EXTS = setOf("apk", "apks", "xapk")

/**
 * 根导航容器。
 *
 * [ModalNavigationDrawer] 放在 [NavHost] **外面**，使 Drawer 的生命周期独立于页面切换。
 *
 * 页面过渡统一走 [pageEnter] / [pageExit]。
 *
 * **注意**：终端页承载的是原生 TerminalView，历史上启用过渡曾导致「退出终端后立即点侧边栏白屏」——
 * 当时过渡期间新旧页面共存，旧页 dispose 把 softInputMode 切回 adjustResize 触发窗口重布局，
 * 与 Drawer 打开动画叠加后渲染管线中断。该路径已由 onCreate 统一设置 softInputMode 与
 * `rememberImeBottomInset` 的空 onDispose 兜住；若白屏复现，先把终端路由的过渡降级为 None 排除嫌疑。
 *
 * ViewModel 提升到这一层创建，以便 Drawer 内容和 AIChatPanel 共享同一实例。
 */
@Composable
fun AppNavigation(
    onboardingRepository: com.aicode.feature.onboarding.data.OnboardingRepository,
    starPromptCoordinator: StarPromptCoordinator,
    agreementAccepted: Boolean,
    restoreSavedSession: Boolean,
    editorEditSessions: EditorEditSessionRegistry,
    touchLockActive: Boolean = false,
    onEnterTouchLock: () -> Unit = {}
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val expanded = isExpandedWidth()
    val leftDrawerBlocking = !expanded && drawerState.targetValue == DrawerValue.Open
    val scope = rememberCoroutineScope()

    // 用于判断当前路由：仅在聊天页允许 Drawer 手势。
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route

    // 记录当前路由到全局，崩溃报告用它定位崩溃页面。
    LaunchedEffect(currentRoute) {
        AIEditorApp.currentRoute = currentRoute
    }

    // Activity 级别的 ViewModel——Drawer 和 AIChatPanel 共享同一个实例。
    val agentViewModel: AIAgentViewModel = hiltViewModel()
    // 编辑器标签/文档状态也挂在 Activity 层：手机聊天区与宽屏工作台共用，切视图/旋屏都不丢。
    val codeEditorViewModel: CodeEditorViewModel = hiltViewModel()
    val editorTabs by codeEditorViewModel.tabs.collectAsStateWithLifecycle()
    SideEffect { agentViewModel.configureSavedSessionRestore(restoreSavedSession) }
    val settingsViewModel: SettingsViewModel = hiltViewModel()
    val workspaceViewModel: WorkspaceViewModel = hiltViewModel()
    val projectToolsViewModel: ProjectToolsViewModel = hiltViewModel()
    val pluginsViewModel: PluginsViewModel = hiltViewModel()
    val installedPlugins by pluginsViewModel.plugins.collectAsStateWithLifecycle()
    val pluginLanguageTag = currentLanguageTag()
    // 入口直接从已加载的插件快照算，不在组合期读盘；顺序按插件显示名，重装后仍稳定。
    val pluginSlotEntries = remember(installedPlugins, pluginLanguageTag) {
        installedPlugins.filter { it.isActive }
            .sortedBy { it.displayName(pluginLanguageTag) }
            .flatMap { plugin ->
                plugin.content.uiEntries.map { entry ->
                    entry.copy(page = entry.page?.copy(pluginVersion = plugin.record.version))
                }
            }
    }
    val drawerPluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.DRAWER_FOOTER }
    }
    val headerPluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.CHAT_HEADER_MENU }
    }
    val toolbarPluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.CHAT_INPUT_TOOLBAR }
    }
    val welcomePluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.CHAT_WELCOME }
    }
    val sessionPluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.CHAT_SESSION_MENU }
    }
    val fileTreePluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.FILES_TREE_MENU }
    }
    val editorPluginEntries = remember(pluginSlotEntries) {
        pluginSlotEntries.filter { it.slot == PluginUiSlots.EDITOR_SELECTION_MENU }
    }
    val rightDrawerState = rememberEndDrawerState()

    // ── 首次启动引导 ──
    val onboardingStateHolder = remember { OnboardingStateHolder() }
    val onboardingUiState by onboardingStateHolder.state.collectAsStateWithLifecycle()
    val onboardingRegistry = remember { OnboardingTargetRegistry() }
    val onboardingScope = rememberCoroutineScope()
    val onboardingCoordinator = remember {
        OnboardingCoordinator(
            stateHolder = onboardingStateHolder,
            onPersist = { status ->
                onboardingRepository.markStatus(status)
            },
            scope = onboardingScope
        )
    }
    var onboardingChecked by remember { mutableStateOf(false) }
    // 启动判断：IN_PROGRESS 则激活引导。
    LaunchedEffect(agreementAccepted) {
        if (!agreementAccepted) {
            onboardingChecked = false
            return@LaunchedEffect
        }
        val status = onboardingRepository.status()
        onboardingCoordinator.initialize(status ?: OnboardingStatus.IN_PROGRESS)
        onboardingChecked = true
    }

    // 自动检查更新：进入主页时异步检测（开关开启且 12 小时内最多一次，失败静默）
    LaunchedEffect(agreementAccepted) {
        if (agreementAccepted) settingsViewModel.checkUpdate(manual = false)
    }

    // 侧边栏已打开或正在打开时，系统返回键先收起侧边栏；正在关闭的抽屉不再吞返回。
    BackHandler(enabled = leftDrawerBlocking) {
        scope.launch { drawerState.close() }
    }
    LaunchedEffect(expanded) {
        if (expanded && (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open)) {
            drawerState.snapTo(DrawerValue.Closed)
        }
    }
    BackHandler(enabled = rightDrawerState.isOpen) {
        scope.launch { rightDrawerState.close() }
    }

    // 工作区切换与会话跳转需要的数据；侧栏其余数据由 ChatDrawerBody 自行订阅。
    val currentWorkspace by workspaceViewModel.current.collectAsStateWithLifecycle()
    val workspaceGroups by agentViewModel.workspaceSessionGroups.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        agentViewModel.refreshExternalSessions()
    }
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) agentViewModel.refreshExternalSessions()
    }

    val latestExpanded = rememberUpdatedState(expanded)
    val sidebarCollapsedState = rememberSaveable { mutableStateOf(false) }
    var sidebarCollapsed by sidebarCollapsedState
    val permanentDrawer = expanded && !sidebarCollapsed
    val modalDrawerOpen = !expanded && drawerState.isOpen

    // 侧栏出现时刷一次文件列表：本地模式兼顾 inotify 漏事件，远程模式无 inotify 则完全靠它。
    // 不能直接盯 drawerState.isOpen：大屏常驻侧栏不走 ModalNavigationDrawer，drawerState 永远是 Closed；
    // 也不能只看「停在聊天页」：大屏侧栏收起后同样要能刷新。
    // 窄窗等抽屉开合动画停下来再刷，免得每次拉开 / 收起各触发一轮目录扫描。
    val drawerSettled = drawerState.currentValue == drawerState.targetValue
    val sidebarVisible = if (expanded) {
        currentRoute == "chat" && permanentDrawer
    } else {
        drawerSettled && drawerState.currentValue == DrawerValue.Open
    }
    LaunchedEffect(sidebarVisible) {
        if (sidebarVisible) agentViewModel.refreshBrowse()
    }

    // 右栏 / 手机内容区共用一个 paneKind：宽屏渲染完整工作台，窄屏只渲染 EDITOR，
    // 其余 kind 仍走各自全屏路由。宽度只改布局，不另存一份编辑器可见性，旋屏不会互相抢状态。
    val editorSurface = rememberEditorSurfaceState(
        latestExpanded = latestExpanded,
        hasEditorTabs = { editorTabs.isNotEmpty() }
    )
    // 聊天区与编辑器之间的切换用 SaveableStateHolder 接住列表/滚动等局部状态，
    // 隐藏的一侧完全离开组合，不抢 IME、点击与返回键。
    val homeStateHolder = rememberSaveableStateHolder()
    // 编辑器左上角「文件」入口：只发一次性请求，ChatDrawer 消费后清空，不在重进时反复强制切 Tab。
    var drawerFilesRequest by remember { mutableStateOf<Int?>(null) }
    val drawerBlocksEditorBack = leftDrawerBlocking || rightDrawerState.isOpen
    // 右栏插件页只存 key，页面对象从插件快照重新解析；插件更新或卸载后不会继续用旧页面。
    val panePluginEntry = remember(pluginSlotEntries, editorSurface.panePluginKey) {
        pluginSlotEntries.firstOrNull { it.key == editorSurface.panePluginKey }
    }
    val panePluginPage = panePluginEntry?.page
    var activeSlotPage by remember { mutableStateOf<PluginPage?>(null) }
    var activeSlotContext by remember { mutableStateOf(PluginEntryContext()) }
    // 需要确认的动作入口：确认后再交给插件 runtime。
    var pendingPluginAction by remember { mutableStateOf<Pair<PluginUiEntry, PluginEntryContext>?>(null) }
    var actionCard by remember { mutableStateOf<PluginActionCardState?>(null) }
    // 根布局拿到的面板 ViewModel 与聊天页不是同一实例，只借它读进程级的刷新总线。
    val pluginDashboards: ChatPluginDashboardsViewModel = hiltViewModel()
    // 工具栏卡片弹层打开期间跟随面板的自动刷新时机静默重拉，并换上最新会话上下文；手动 / 按钮触发的单面板刷新不重拉。
    LaunchedEffect(actionCard?.entry?.key) {
        val current = actionCard ?: return@LaunchedEffect
        var inFlight = false
        pluginDashboards.refreshEvents.collect { event ->
            if (inFlight) return@collect
            inFlight = true
            pluginsViewModel.runUiAction(
                current.entry,
                current.entryContext.copy(dashboardContext = event.context.toPluginArgs())
            ) { result ->
                inFlight = false
                result.card?.let { card ->
                    if (actionCard?.entry?.key == current.entry.key) actionCard = actionCard?.copy(card = card)
                }
            }
        }
    }

    LaunchedEffect(editorTabs.isEmpty()) {
        if (editorTabs.isEmpty()) editorSurface.closeEditorSurface()
    }

    // 切工作区前统一确认打开的文件，再选中目标会话。
    val context = LocalContext.current
    val workspaceNavigation = remember {
        WorkspaceNavigationStateHolder(
            agentViewModel = agentViewModel,
            workspaceViewModel = workspaceViewModel,
            codeEditorViewModel = codeEditorViewModel,
            context = context,
            currentWorkspace = { currentWorkspace },
            workspaceGroups = { workspaceGroups },
            revealChatOnPhone = { editorSurface.revealChatOnPhone() }
        )
    }

    WorkspaceSwitchConfirmDialog(workspaceNavigation)

    WorkspaceSidebarDialogHost(
        dialog = workspaceNavigation.workspaceSidebarDialog,
        viewModel = workspaceViewModel,
        isWorkspaceBusy = { ws -> agentViewModel.isWorkspaceBusy(ws.ref, ws.path) },
        onWorkspaceAdded = { ws -> workspaceNavigation.requestWorkspaceNavigation(WorkspaceNavigation(ws.ref, ws.path)) },
        onDialogChange = { workspaceNavigation.workspaceSidebarDialog = it },
        onDismiss = { workspaceNavigation.workspaceSidebarDialog = null }
    )

    // 编辑器的保存/工作区切换确认挂在根节点：即使聊天视图当前没有渲染编辑器，也能完成 guard。
    EditorDocumentDialogs(viewModel = codeEditorViewModel)

    // 右栏打开时返回键先收起它。限定聊天页：其他页面右栏不渲染，不能在那里吞掉返回事件。
    // 抽屉打开/打开中的优先级由各页面 BackHandler 的 enabled 条件保证（见 drawerBlocksEditorBack）。
    BackHandler(
        enabled = expanded && currentRoute == "chat" &&
            editorSurface.paneKind != WorkbenchPaneKind.NONE && !drawerBlocksEditorBack
    ) {
        if (editorSurface.paneKind == WorkbenchPaneKind.EDITOR) editorSurface.closeEditorSurface() else editorSurface.paneKind = WorkbenchPaneKind.NONE
    }

    // 大屏常驻侧栏展开时，返回键先收起侧栏而不是直接退出应用（与窄窗抽屉的返回键行为对齐）。
    // 右抽屉/左抽屉打开时让位给抽屉关闭，不能抢返回事件。
    BackHandler(
        enabled = permanentDrawer && currentRoute == "chat" &&
            !rightDrawerState.isOpen && !drawerState.isOpen
    ) {
        sidebarCollapsed = true
    }

    // 文件树 / 聊天链接里点开的图片走根节点的查看器；聊天面板自带一个，两层互不影响。
    val drawerImageViewerState = rememberImageViewerState()

    // 打开文件：图片进查看器、APK 走系统安装器，其余大屏进右栏，手机/竖屏在 chat 主页内容区切到编辑器。
    // 用 remember 固定回调：NavHost 里独立 Git 页可能在旋转后仍持有旧组合，不能捕获旧 expanded。
    val openFile: (String, Int) -> Unit = remember {
        { filePath: String, line: Int ->
            val name = filePath.trimEnd('/').substringAfterLast('/')
            val ext = name.substringAfterLast('.', "").lowercase()
            when {
                ext in PREVIEWABLE_IMAGE_EXTS -> drawerImageViewerState.show(
                    ImageViewerRequest(listOf(ImageSource.ContainerPath(filePath)), name)
                )
                ext in INSTALLABLE_APK_EXTS -> scope.launch {
                    openSentAttachment(
                        context,
                        AgentAttachment(
                            fileName = name,
                            containerPath = filePath,
                            localPath = "",
                            mimeType = ApkInstaller.APK_MIME_TYPE,
                            sizeBytes = 0L,
                            isImage = false
                        ),
                        agentViewModel.fileAccess
                    )
                }
                else -> {
                    codeEditorViewModel.openFile(filePath, line)
                    // 从独立 Git 等路由打开差异时不堆叠新的 chat：无论当前宽度，都退回现有 chat 再显示编辑器。
                    if (navController.currentDestination?.route != "chat") {
                        if (!navController.popBackStack("chat", inclusive = false)) {
                            navController.navigate("chat") { launchSingleTop = true }
                        }
                    }
                    if (codeEditorViewModel.tabs.value.isNotEmpty()) editorSurface.paneKind = WorkbenchPaneKind.EDITOR
                    if (!latestExpanded.value && (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open)) {
                        scope.launch { drawerState.close() }
                    }
                }
            }
        }
    }

    // 编辑器左上角文件入口：打开现有「文件」Tab；常驻侧栏仅展开，不重建内部状态。
    val openFileDrawer: () -> Unit = remember {
        {
            drawerFilesRequest = (drawerFilesRequest ?: 0) + 1
            if (latestExpanded.value) sidebarCollapsed = false else scope.launch { drawerState.open() }
        }
    }

    val drawerDecodeSpec = rememberViewerDecodeSpec()
    val drawerImageLoad = remember(agentViewModel.fileAccess, drawerDecodeSpec) {
        chatImageLoader(agentViewModel.fileAccess, drawerDecodeSpec.maxEdge, drawerDecodeSpec.maxPixels)
    }

    // 终端 / Git：大屏在右栏内开合切换，窄窗跳全屏页。
    val openWorkbench: (WorkbenchPaneKind) -> Unit = { target ->
        if (expanded) {
            val next = if (editorSurface.paneKind == target) WorkbenchPaneKind.NONE else target
            // 切换工作台只改可见区域，不再因单文件脏状态弹离开确认，也不关闭编辑器标签。
            editorSurface.paneKind = next
        } else {
            val route = when (target) {
                WorkbenchPaneKind.TERMINAL -> "terminal"
                WorkbenchPaneKind.GIT -> "git"
                WorkbenchPaneKind.BROWSER -> "browser"
                else -> "chat"
            }
            navController.navigate(route)
        }
    }

    // 插件槽位入口：页面进右栏或全屏；提示词填草稿；动作交给插件 runtime。
    val openPluginEntryPage: (PluginUiEntry, PluginEntryContext) -> Unit = { entry, context ->
        val page = entry.page
        if (page != null) {
            if (rightDrawerState.isOpen) scope.launch { rightDrawerState.close() }
            if (drawerState.isOpen) scope.launch { drawerState.close() }
            if (expanded && currentRoute == "chat") {
                activeSlotPage = null
                activeSlotContext = PluginEntryContext()
                editorSurface.panePluginKey = entry.key
                editorSurface.panePluginContext = context
                editorSurface.paneKind = WorkbenchPaneKind.PLUGIN
            } else {
                activeSlotPage = page
                activeSlotContext = context
            }
        }
    }
    val showPluginActionResult: (PluginUiEntry, PluginEntryContext, PluginUiActionResult) -> Unit = { entry, entryContext, result ->
        result.card?.let { actionCard = PluginActionCardState(entry, entryContext, it) }
        if (!result.message.isNullOrBlank()) {
            Toast.makeText(context, result.message, Toast.LENGTH_SHORT).show()
        }
        if (result.edits.isNotEmpty()) {
            val message = when (editorEditSessions.apply(
                entryContext.editorSessionId, entryContext.documentVersion, result.edits
            )) {
                EditorEditSessionRegistry.ApplyResult.APPLIED -> null
                EditorEditSessionRegistry.ApplyResult.STALE -> R.string.plugin_action_stale_edits
                EditorEditSessionRegistry.ApplyResult.INVALID -> R.string.plugin_action_invalid_edits
                EditorEditSessionRegistry.ApplyResult.NO_SESSION -> R.string.plugin_action_no_editor
            }
            message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
    }
    val runPluginAction: (PluginUiEntry, PluginEntryContext) -> Unit = { entry, entryContext ->
        pluginsViewModel.runUiAction(entry, entryContext) { result ->
            showPluginActionResult(entry, entryContext, result)
        }
    }
    // 文件树/编辑器给的是当前执行环境的真实路径，插件直接交给 fs.* 即可。
    val runPluginEntry: (PluginUiEntry, PluginEntryContext) -> Unit = { entry, context ->
        if (drawerState.isOpen) scope.launch { drawerState.close() }
        val entryContext = context
        when (entry.kind) {
            PluginUiEntryKind.PAGE -> openPluginEntryPage(entry, entryContext)
            PluginUiEntryKind.DATA -> Unit
            PluginUiEntryKind.ACTION -> {
                val actionContext = if (entryContext.sessionId == null) {
                    entryContext.copy(sessionId = agentViewModel.currentSessionId.value)
                } else {
                    entryContext
                }
                if (entry.confirm) {
                    pendingPluginAction = entry to actionContext
                } else {
                    runPluginAction(entry, actionContext)
                }
            }
        }
    }

    // 插件停用 / 卸载或更新后，右栏与全屏页都不能继续抱着旧页面。
    LaunchedEffect(pluginSlotEntries, editorSurface.panePluginKey) {
        val entry = pluginSlotEntries.firstOrNull { it.key == editorSurface.panePluginKey }
        if (editorSurface.paneKind == WorkbenchPaneKind.PLUGIN && entry?.page == null) {
            editorSurface.paneKind = WorkbenchPaneKind.NONE
            editorSurface.panePluginContext = PluginEntryContext()
        }
    }
    LaunchedEffect(pluginSlotEntries, activeSlotPage) {
        val active = activeSlotPage ?: return@LaunchedEffect
        if (pluginSlotEntries.none { it.page?.key == active.key && it.cacheKey == active.cacheKey }) {
            activeSlotPage = null
            activeSlotContext = PluginEntryContext()
        }
    }

    // 侧栏内容：modal 抽屉与大屏常驻栏共用同一份，不在两处重复几十行参数。
    val drawerBody: @Composable (Boolean) -> Unit = { animationsEnabled ->
        ChatDrawerBody(
            animationsEnabled = animationsEnabled,
            agentViewModel = agentViewModel,
            workspaceViewModel = workspaceViewModel,
            navController = navController,
            drawerState = drawerState,
            scope = scope,
            modalDrawerOpen = modalDrawerOpen,
            currentWorkspace = currentWorkspace,
            workspaceGroups = workspaceGroups,
            workspaceNavigation = workspaceNavigation,
            revealChatOnPhone = { editorSurface.revealChatOnPhone() },
            openWorkbench = openWorkbench,
            openFile = openFile,
            drawerFilesRequest = drawerFilesRequest,
            onOpenFilesRequestHandled = { drawerFilesRequest = null },
            drawerPluginEntries = drawerPluginEntries,
            sessionPluginEntries = sessionPluginEntries,
            fileTreePluginEntries = fileTreePluginEntries,
            pluginLanguageTag = pluginLanguageTag,
            runPluginEntry = runPluginEntry
        )
    }

    var reopenRightDrawerOnDetailBack by remember { mutableStateOf(false) }

    // 从右侧工具抽屉进入详情时，返回后恢复抽屉与列表位置；从全部工具页进入则不恢复。
    val returnFromToolDetail: () -> Unit = {
        if (reopenRightDrawerOnDetailBack) {
            reopenRightDrawerOnDetailBack = false
            scope.launch { rightDrawerState.open() }
        }
        navController.popBackStack()
    }

    // 页面主体（NavHost）：大屏放进 Row 的右侧，窄窗放进 modal 抽屉容器里。
    val navBody: @Composable () -> Unit = {
        NavHost(
            navController = navController,
            startDestination = "chat",
            // 过渡期间退场页会向左移出自身区域，大屏下不夹住会画到左侧常驻会话侧栏上。
            modifier = Modifier.fillMaxSize().clipToBounds(),
            enterTransition = { pageEnter(forward = true) },
            exitTransition = { pageExit(forward = true) },
            popEnterTransition = { pageEnter(forward = false) },
            popExitTransition = { pageExit(forward = false) }
        ) {
            chatNavGraph(
                ChatNavGraphState(
                    agentViewModel = agentViewModel,
                    settingsViewModel = settingsViewModel,
                    workspaceViewModel = workspaceViewModel,
                    codeEditorViewModel = codeEditorViewModel,
                    pluginsViewModel = pluginsViewModel,
                    editorEditSessions = editorEditSessions,
                    editorSurface = editorSurface,
                    expanded = expanded,
                    sidebarCollapsed = sidebarCollapsedState,
                    drawerState = drawerState,
                    scope = scope,
                    onEnterTouchLock = onEnterTouchLock,
                    pluginLanguageTag = pluginLanguageTag,
                    headerPluginEntries = headerPluginEntries,
                    toolbarPluginEntries = toolbarPluginEntries,
                    welcomePluginEntries = welcomePluginEntries,
                    editorPluginEntries = editorPluginEntries,
                    panePluginPage = panePluginPage,
                    drawerBlocksEditorBack = drawerBlocksEditorBack,
                    openFile = openFile,
                    openFileDrawer = openFileDrawer,
                    openWorkbench = openWorkbench,
                    runPluginEntry = runPluginEntry,
                    onboardingStateHolder = onboardingStateHolder,
                    onboardingCoordinator = onboardingCoordinator,
                    homeStateHolder = homeStateHolder
                )
            )
            settingsNavGraph(
                navController = navController,
                settingsViewModel = settingsViewModel,
                agentViewModel = agentViewModel,
                workspaceNavigation = workspaceNavigation,
                onboardingRepository = onboardingRepository,
                onboardingCoordinator = onboardingCoordinator,
                onboardingStateHolder = onboardingStateHolder,
                starPromptCoordinator = starPromptCoordinator,
                expanded = expanded,
                scope = scope,
                drawerState = drawerState,
                revealChatOnPhone = { editorSurface.revealChatOnPhone() }
            )
            toolsNavGraph(
                navController = navController,
                openFile = openFile
            )
            pluginNavGraph(
                navController = navController,
                projectToolsViewModel = projectToolsViewModel,
                pluginsViewModel = pluginsViewModel,
                returnFromToolDetail = returnFromToolDetail
            )
        }
    }

    val projectToolsListState = rememberLazyListState()

    val rightDrawerSheet: @Composable () -> Unit = {
        ProjectToolsDrawerSheet(
            projectToolsViewModel = projectToolsViewModel,
            listState = projectToolsListState,
            navController = navController,
            rightDrawerState = rightDrawerState,
            scope = scope,
            onToolDetailOpened = { reopenRightDrawerOnDetailBack = true }
        )
    }

    CompositionLocalProvider(
        LocalOnboardingTargetRegistry provides onboardingRegistry,
        LocalImageViewer provides drawerImageViewerState
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
    // 文件树里点开的图片走这个查看器；聊天面板自带一个，两层互不影响。
    ImageViewerHost(state = drawerImageViewerState, load = drawerImageLoad)
    if (expanded) {
        // 大屏左侧会话侧栏常驻，不走 ModalNavigationDrawer；右侧工具抽屉仍用 Modal 覆盖内容区。
        // 侧栏只在聊天页展开，且可以被左上角按钮收起：设置页自己就是「菜单 + 详情」两栏，
        // 外面再套一层会话侧栏就成了三栏。
        // 宽度走补间而不是直接增删，否则右侧区域宽度突变，切页时会明显闪一下，收起侧栏也会很生硬；
        // 时长与页面过渡取同一个值，两段动画同时收尾。
        val sidebarWidth by animateDpAsState(
            targetValue = if (currentRoute == "chat" && !sidebarCollapsed) drawerWidth() else 0.dp,
            animationSpec = tween(durationMillis = PAGE_MOTION_MS),
            label = "sidebar-width"
        )
        // 侧栏完全收起后整棵子树离开组合，要拿 SaveableStateHolder 接住内部状态，
        // 否则每次从设置页回来 tab 都跳回「会话」、文件树滚动位置也丢。
        val sidebarStateHolder = rememberSaveableStateHolder()
        Row(modifier = Modifier.fillMaxSize()) {
            if (sidebarWidth > 0.dp) {
                Box(
                    modifier = Modifier
                        .width(sidebarWidth)
                        .fillMaxHeight()
                        .clipToBounds()
                ) {
                    // 内容按完整宽度渲染再裁剪：收起过程中不去重排侧栏内部布局。
                    Box(
                        modifier = Modifier
                            .width(drawerWidth())
                            .fillMaxHeight()
                    ) {
                        sidebarStateHolder.SaveableStateProvider("chat-sidebar") {
                            drawerBody(currentRoute == "chat" && sidebarWidth > 0.dp)
                        }
                    }
                }
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Box(modifier = Modifier.weight(1f)) {
                EndModalDrawer(
                    state = rightDrawerState,
                    // 编辑态禁用手势：右半屏起手会抢编辑器的选区拖动。
                    gesturesEnabled = currentRoute == "chat" && editorSurface.paneKind != WorkbenchPaneKind.EDITOR,
                    drawerWidth = drawerWidth(),
                    drawerContent = { rightDrawerSheet() }
                ) {
                    navBody()
                }
            }
        }
    } else {
        ModalNavigationDrawer(
            drawerState = drawerState,
            // 仅在聊天页启用手势滑出；其他页面禁止（但已打开时始终可关闭）。
            // 聊天页允许左缘滑出侧栏；编辑态只通过左上菜单打开，避免抢编辑器横向滑动。
            // 抽屉已经打开时仍保留手势关闭。
            gesturesEnabled = (currentRoute == "chat" && editorSurface.paneKind != WorkbenchPaneKind.EDITOR) ||
                drawerState.isOpen,
            drawerContent = {
                ModalDrawerSheet(
                    drawerShape = RectangleShape,
                    drawerContainerColor = settingsPageBackground(),
                    drawerTonalElevation = 0.dp,
                    modifier = Modifier.width(drawerWidth())
                ) {
                    drawerBody(
                        drawerState.currentValue == DrawerValue.Open ||
                            drawerState.targetValue == DrawerValue.Open
                    )
                }
            }
        ) {
            EndModalDrawer(
                state = rightDrawerState,
                // 编辑态禁用手势：右半屏起手会抢编辑器的选区拖动。
                gesturesEnabled = currentRoute == "chat" && editorSurface.paneKind != WorkbenchPaneKind.EDITOR,
                drawerWidth = drawerWidth(),
                drawerContent = { rightDrawerSheet() }
            ) {
                navBody()
            }
        }
    }

    // 插件槽位页的全局宿主：侧栏与顶栏入口共用；大屏聊天页走右栏，设置页在自身分栏内渲染。
    activeSlotPage?.let { page ->
        PluginPageHost(
            page = page,
            languageTag = pluginLanguageTag,
            pluginsViewModel = pluginsViewModel,
            onClose = {
                activeSlotPage = null
                activeSlotContext = PluginEntryContext()
            },
            modifier = Modifier.fillMaxSize().enterFade(page.key),
            context = {
                if (activeSlotContext.sessionId == null) {
                    activeSlotContext.copy(sessionId = agentViewModel.currentSessionId.value)
                } else {
                    activeSlotContext
                }
            }
        )
    }

    pendingPluginAction?.let { (entry, actionContext) ->
        AlertDialog(
            onDismissRequest = { pendingPluginAction = null },
            title = { Text(stringResource(R.string.plugins_action_confirm_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.plugins_action_confirm_message,
                        entry.title.resolve(pluginLanguageTag)
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingPluginAction = null
                    runPluginAction(entry, actionContext)
                }) { Text(stringResource(R.string.common_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingPluginAction = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    val pluginFilePickerViewModel: PluginFilePickerViewModel = hiltViewModel()
    PluginFilePickerHost(viewModel = pluginFilePickerViewModel)

    PluginActionCardSheetHost(
        state = actionCard,
        onDismiss = { actionCard = null },
        onSubmit = { actionId, formValues ->
            val current = actionCard ?: return@PluginActionCardSheetHost
            actionCard = current.copy(busy = true)
            pluginsViewModel.runUiAction(
                entry = current.entry,
                entryContext = current.entryContext,
                extraArgs = buildJsonObject {
                    put("kind", "action")
                    put("action", buildJsonObject { put("id", actionId) })
                    put("formValues", formValues.toFormValuesJson())
                }
            ) { result ->
                showPluginActionResult(current.entry, current.entryContext, result)
                actionCard = actionCard?.copy(busy = false)
            }
        }
    )

    // 检查更新弹窗（全局宿主：自动检测与关于页手动检查共用，覆盖所有页面）
    val updateCheckState by settingsViewModel.updateCheckState.collectAsStateWithLifecycle()
    val updateCheckVisible by settingsViewModel.updateCheckVisible.collectAsStateWithLifecycle()
    val updateDialogShowing =
        agreementAccepted && !touchLockActive && updateCheckVisible && updateCheckState != UpdateCheckUiState.Idle
    UpdateCheckDialogHost(
        settingsViewModel = settingsViewModel,
        state = updateCheckState,
        showing = updateDialogShowing
    )

    StarPromptDialogHost(
        starPromptCoordinator = starPromptCoordinator,
        agreementAccepted = agreementAccepted,
        onboardingActive = !onboardingChecked || onboardingUiState.active,
        updateDialogVisible = updateDialogShowing,
        pluginActionPending = pendingPluginAction != null,
        activeSlotPageOpen = activeSlotPage != null,
        drawerOpen = (!permanentDrawer && drawerState.isOpen) || rightDrawerState.isOpen,
        touchLockActive = touchLockActive,
        currentRoute = currentRoute
    )

    // 首次启动引导覆层（覆盖所有路由之上，全程常驻顶层，页面切换平滑过渡绝不闪烁）。
    if (agreementAccepted && onboardingUiState.active && !touchLockActive) {
        OnboardingOverlayHost(
            stateHolder = onboardingStateHolder,
            coordinator = onboardingCoordinator,
            registry = onboardingRegistry,
            navController = navController,
            settingsViewModel = settingsViewModel,
            agentViewModel = agentViewModel,
            expanded = expanded,
            sidebarCollapsed = sidebarCollapsedState,
            drawerState = drawerState,
            scope = scope
        )
    }
    }
    }
}
