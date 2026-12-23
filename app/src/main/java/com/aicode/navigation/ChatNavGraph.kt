package com.aicode.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.aicode.EditorSurfaceState
import com.aicode.FileAwareUriHandler
import com.aicode.MAX_PANE_SPLIT
import com.aicode.MIN_PANE_SPLIT
import com.aicode.WorkbenchPaneContent
import com.aicode.WorkbenchPaneKind
import com.aicode.core.ui.enterFade
import com.aicode.core.ui.VerticalSplitHandle
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.component.AIChatPanel
import com.aicode.feature.editor.presentation.CodeEditorScreen
import com.aicode.feature.editor.presentation.CodeEditorViewModel
import com.aicode.feature.editor.presentation.EditorEditSessionRegistry
import com.aicode.feature.onboarding.domain.OnboardingCoordinator
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.domain.OnboardingUiState
import com.aicode.core.plugin.PluginEntryContext
import com.aicode.core.plugin.PluginPage
import com.aicode.core.plugin.PluginUiEntry
import com.aicode.feature.plugin.presentation.PluginTipBanner
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** [chatNavGraph] 需要的根级状态与回调，由 AppNavigation 统一构造。 */
internal class ChatNavGraphState(
    val agentViewModel: AIAgentViewModel,
    val settingsViewModel: SettingsViewModel,
    val workspaceViewModel: WorkspaceViewModel,
    val codeEditorViewModel: CodeEditorViewModel,
    val pluginsViewModel: PluginsViewModel,
    val editorEditSessions: EditorEditSessionRegistry,
    val editorSurface: EditorSurfaceState,
    val expanded: Boolean,
    val sidebarCollapsed: MutableState<Boolean>,
    val drawerState: DrawerState,
    val scope: CoroutineScope,
    val onEnterTouchLock: () -> Unit,
    val pluginLanguageTag: String,
    val headerPluginEntries: List<PluginUiEntry>,
    val toolbarPluginEntries: List<PluginUiEntry>,
    val welcomePluginEntries: List<PluginUiEntry>,
    val editorPluginEntries: List<PluginUiEntry>,
    val panePluginPage: PluginPage?,
    val drawerBlocksEditorBack: Boolean,
    val openFile: (String, Int) -> Unit,
    val openFileDrawer: () -> Unit,
    val openWorkbench: (WorkbenchPaneKind) -> Unit,
    val runPluginEntry: (PluginUiEntry, PluginEntryContext) -> Unit,
    val onboardingUiState: OnboardingUiState,
    val onboardingCoordinator: OnboardingCoordinator,
    val homeStateHolder: SaveableStateHolder
)

/** 聊天主页：手机为聊天 / 编辑器二选一，大屏为聊天 + 右栏工作台（编辑器/终端/Git/浏览器/插件页）。 */
internal fun NavGraphBuilder.chatNavGraph(state: ChatNavGraphState) {
    composable("chat") {
        // 聊天区内覆盖 LocalUriHandler：Markdown 链接点击默认经此 handler 派发。
        // 文件路径类链接（无 scheme 或 file://）拦下来跳编辑器，其余（http/https 等）仍走系统浏览器。
        val defaultUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
        val latestOpenFile = rememberUpdatedState(state.openFile)
        val fileUriHandler = remember(defaultUriHandler) {
            FileAwareUriHandler(defaultUriHandler) { filePath, line ->
                latestOpenFile.value(filePath, line)
            }
        }
        val paneOpen = state.expanded && state.editorSurface.paneKind != WorkbenchPaneKind.NONE
        // 拖动把手时要把位移像素换算成分栏比例，所以记下容器实测宽度与左栏宽度。
        var rowWidthPx by remember { mutableIntStateOf(0) }
        var leftPaneWidthPx by remember { mutableIntStateOf(0) }

        val chatSurface: @Composable () -> Unit = {
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalUriHandler provides fileUriHandler
            ) {
                AIChatPanel(
                    viewModel = state.agentViewModel,
                    settingsViewModel = state.settingsViewModel,
                    workspaceViewModel = state.workspaceViewModel,
                    // 窄窗拉开 modal 抽屉；大屏则始终是常驻侧栏的开关：展开时收起，收起时展开。
                    // 大屏收起侧栏时侧栏完全离开组合（见下方 sidebarWidth），不会与抽屉层抢同一个位置。
                    onOpenDrawer = {
                        if (state.expanded) state.sidebarCollapsed.value = !state.sidebarCollapsed.value
                        else state.scope.launch { state.drawerState.open() }
                    },
                    showMenuButton = true,
                    onNavigateToTerminal = { state.openWorkbench(WorkbenchPaneKind.TERMINAL) },
                    onNavigateToGit = { state.openWorkbench(WorkbenchPaneKind.GIT) },
                    onEnterTouchLock = state.onEnterTouchLock,
                    pluginEntries = state.headerPluginEntries,
                    pluginLanguageTag = state.pluginLanguageTag,
                    onPluginEntry = { entry, entryContext -> state.runPluginEntry(entry, entryContext) },
                    toolbarPluginEntries = state.toolbarPluginEntries,
                    welcomePluginEntries = state.welcomePluginEntries,
                    pluginTipBanner = { modifier -> PluginTipBanner(modifier = modifier) },
                    terminalActive = paneOpen && state.editorSurface.paneKind == WorkbenchPaneKind.TERMINAL,
                    gitActive = paneOpen && state.editorSurface.paneKind == WorkbenchPaneKind.GIT,
                    onboardingStep = if (state.onboardingUiState.active) state.onboardingUiState.step else null,
                    onSelectModelInOnboarding = {
                        if (state.onboardingUiState.active && state.onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                            state.onboardingCoordinator.nextStep()
                        }
                    },
                    onDismissModelSheetInOnboarding = {
                        if (state.onboardingUiState.active && state.onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                            state.onboardingCoordinator.goToStep(OnboardingStep.OPEN_MODEL_PICKER)
                        }
                    }
                )
            }
        }
        val editorSurface: @Composable () -> Unit = {
            CodeEditorScreen(
                viewModel = state.codeEditorViewModel,
                onBack = { state.editorSurface.closeEditorSurface() },
                onOpenDrawer = state.openFileDrawer,
                editSessions = state.editorEditSessions,
                pluginEntries = state.editorPluginEntries,
                pluginLanguageTag = state.pluginLanguageTag,
                onPluginEntry = { entry, entryContext -> state.runPluginEntry(entry, entryContext) },
                // 抽屉（含打开中）优先；其余返回交给编辑器内部 preview/settings/LSP，再回会话。
                backHandlerEnabled = !state.drawerBlocksEditorBack
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .onSizeChanged { rowWidthPx = it.width }
        ) {
            if (state.expanded) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(if (paneOpen) state.editorSurface.paneSplit else 1f)
                            .onSizeChanged { leftPaneWidthPx = it.width }
                    ) {
                        state.homeStateHolder.SaveableStateProvider("home-chat") {
                            chatSurface()
                        }
                    }
                    if (paneOpen) {
                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val paneContent: @Composable (Modifier) -> Unit = { contentModifier ->
                            WorkbenchPaneContent(
                                kind = state.editorSurface.paneKind,
                                editorViewModel = state.codeEditorViewModel,
                                pluginPage = state.panePluginPage,
                                pluginLanguageTag = state.pluginLanguageTag,
                                pluginsViewModel = state.pluginsViewModel,
                                pluginPageContext = {
                                    if (state.editorSurface.panePluginContext.sessionId == null) {
                                        state.editorSurface.panePluginContext.copy(sessionId = state.agentViewModel.currentSessionId.value)
                                    } else {
                                        state.editorSurface.panePluginContext
                                    }
                                },
                                editorPluginEntries = state.editorPluginEntries,
                                editorEditSessions = state.editorEditSessions,
                                onEditorOpenDrawer = state.openFileDrawer,
                                editorBackHandlerEnabled = !state.drawerBlocksEditorBack,
                                onEditorPluginEntry = { entry, entryContext ->
                                    state.runPluginEntry(entry, entryContext)
                                },
                                onClose = {
                                    if (state.editorSurface.paneKind == WorkbenchPaneKind.EDITOR) {
                                        state.editorSurface.closeEditorSurface()
                                    } else {
                                        state.editorSurface.paneKind = WorkbenchPaneKind.NONE
                                        state.editorSurface.panePluginContext = PluginEntryContext()
                                    }
                                },
                                onOpenFile = { path -> state.openFile(path, 0) },
                                modifier = contentModifier
                            )
                        }
                        val paneModifier = Modifier.weight(1f - state.editorSurface.paneSplit)
                        // 编辑器切到终端/Git/插件时也保存局部状态，切回同一编辑器标签不丢预览/滚动等。
                        if (state.editorSurface.paneKind == WorkbenchPaneKind.EDITOR) {
                            state.homeStateHolder.SaveableStateProvider("home-editor") {
                                paneContent(paneModifier)
                            }
                        } else {
                            paneContent(paneModifier)
                        }
                    }
                }
                if (paneOpen && leftPaneWidthPx > 0) {
                    VerticalSplitHandle(
                        anchorX = leftPaneWidthPx,
                        onDragDelta = { dx ->
                            if (rowWidthPx > 0) {
                                state.editorSurface.paneSplit = (state.editorSurface.paneSplit + dx / rowWidthPx)
                                    .coerceIn(MIN_PANE_SPLIT, MAX_PANE_SPLIT)
                            }
                        }
                    )
                }
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    // 聊天与编辑器之间切换：新出现的一侧短淡入，另一侧立即离开组合。
                    if (state.editorSurface.paneKind == WorkbenchPaneKind.EDITOR) {
                        Box(modifier = Modifier.fillMaxSize().enterFade("home-editor")) {
                            state.homeStateHolder.SaveableStateProvider("home-editor") {
                                editorSurface()
                            }
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize().enterFade("home-chat")) {
                            state.homeStateHolder.SaveableStateProvider("home-chat") {
                                chatSurface()
                            }
                        }
                    }
                }
            }
        }
    }
}
