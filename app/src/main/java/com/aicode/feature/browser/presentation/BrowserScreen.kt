package com.aicode.feature.browser.presentation

import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.model.BrowserWorkspaceToken
import com.aicode.feature.agent.domain.tool.browser.BrowserManager
import com.aicode.feature.agent.domain.tool.browser.BrowserUserAgentPreset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val TAG = "BrowserScreen"

/**
 * 界面触发的浏览器操作统一走此兜底：navigate/reload/newTab 等在加载失败时会抛出异常，
 * 未捕获会直接让 UI 协程崩溃。失败信息已由 BrowserManager 写入 tab.error 展示给用户，这里仅记录日志。
 */
private fun CoroutineScope.launchBrowserOp(
    browser: BrowserManager,
    token: BrowserWorkspaceToken?,
    block: suspend () -> Unit
) {
    launch {
        try {
            browser.withUiOperation(token, block)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "浏览器界面操作失败", e)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    browserManager: BrowserManager,
    onNavigateBack: () -> Unit,
    embedded: Boolean = false
) {
    val state by browserManager.state.collectAsStateWithLifecycle()
    val activeTab = state.activeTab
    val activeTabId = state.activeTabId
    val workspaceToken = state.workspaceToken
    val scope = rememberCoroutineScope()

    // 每个页面实例各持一个容器：NavHost 过渡期间新旧页面会短暂共存，若共用同一个 FrameLayout，
    // 后创建的 AndroidView 会拿到仍挂在旧节点上的容器，AndroidViewHolder 构造时 addView 直接抛
    // 「The specified child already has a parent」。各持一份即可彻底避免。
    val context = LocalContext.current
    val container = remember { FrameLayout(context) }

    var showTabsSheet by rememberSaveable(workspaceToken) { mutableStateOf(false) }
    val tabsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showMenuSheet by rememberSaveable(workspaceToken) { mutableStateOf(false) }
    val menuSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showCustomUaDialog by rememberSaveable(workspaceToken) { mutableStateOf(false) }

    var isEditingAddress by rememberSaveable(workspaceToken, activeTabId) { mutableStateOf(false) }

    // 拦截物理/手势返回键：若处于地址栏编辑态，优先退出编辑态
    BackHandler(enabled = isEditingAddress) {
        isEditingAddress = false
    }

    // 网页对话框：面板可见时交给用户处理（UI 优先，AI 的 dialog action 会被拒）
    state.pendingDialog?.let { dialog ->
        BrowserJsDialog(
            dialog = dialog,
            onResolve = { accept, text ->
                scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.resolveDialogFromUi(accept, text, activeTabId, dialog) }
            }
        )
    }

    // SSL 证书警告：参考浏览器警告弹窗，确认后仅本次加载或本次浏览会话放行
    state.sslWarning?.let { warning ->
        BrowserSslWarningDialog(
            warning = warning,
            onCancel = {
                scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.cancelSslError(activeTabId) }
            },
            onConfirm = { rememberHost ->
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.proceedSslError(activeTabId, rememberHost)
                }
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            BrowserTopBar(
                state = BrowserTopBarState(
                    tabId = state.activeTabId,
                    title = activeTab?.title.orEmpty(),
                    url = activeTab?.url.orEmpty(),
                    loading = activeTab?.loading == true,
                    isEditing = isEditingAddress,
                    embedded = embedded
                ),
                onEditingChange = { isEditingAddress = it },
                onNavigateBack = onNavigateBack,
                onReload = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.reload(activeTabId) } },
                onNavigate = { url ->
                    isEditingAddress = false
                    scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.navigate(url, activeTabId) }
                }
            )
        },
        bottomBar = {
            BrowserBottomBar(
                state = BrowserBottomBarState(
                    canGoBack = activeTab?.loading == false,
                    canGoForward = activeTab?.loading == false,
                    tabsCount = state.tabs.size,
                    hasActiveSettings = state.nightMode || state.devToolsOpen || state.userAgentPreset != BrowserUserAgentPreset.DEFAULT,
                    embedded = embedded
                ),
                onGoBack = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.goBack(activeTabId) } },
                onGoForward = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.goForward(activeTabId) } },
                onNewTab = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.newTab() } },
                onOpenTabs = { showTabsSheet = true },
                onOpenMenu = { showMenuSheet = true }
            )
        }
    ) { padding ->
        BrowserContent(
            tab = activeTab,
            containerFactory = {
                browserManager.attachContainerView(container)
                container
            },
            isEditingAddress = isEditingAddress,
            onEditingAddressChange = { isEditingAddress = it },
            onReload = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.reload(activeTabId) } },
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        )
    }

    // 多标签页管理抽屉
    if (showTabsSheet) {
        BrowserTabsSheet(
            tabs = state.tabs,
            activeTabId = state.activeTabId,
            sheetState = tabsSheetState,
            onDismiss = { showTabsSheet = false },
            onNewTab = {
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.newTab()
                    showTabsSheet = false
                }
            },
            onSelectTab = { tabId ->
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.selectTab(tabId)
                    showTabsSheet = false
                }
            },
            onCloseTab = { tabId ->
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.closeTab(tabId)
                }
            }
        )
    }

    // 更多设置与工具抽屉（夜间模式、调试工具、浏览器 UA）
    if (showMenuSheet) {
        BrowserMenuSheet(
            menuState = BrowserMenuSheetState(
                nightMode = state.nightMode,
                devToolsOpen = state.devToolsOpen,
                userAgentPreset = state.userAgentPreset,
                customUserAgent = state.customUserAgent
            ),
            sheetState = menuSheetState,
            onDismiss = { showMenuSheet = false },
            onToggleNightMode = { scope.launchBrowserOp(browserManager, workspaceToken) { browserManager.toggleNightMode() } },
            onToggleDevTools = {
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.toggleDevTools(activeTabId)
                }
            },
            onSelectUaPreset = { preset ->
                if (preset == BrowserUserAgentPreset.CUSTOM) {
                    showMenuSheet = false
                    showCustomUaDialog = true
                } else {
                    scope.launchBrowserOp(browserManager, workspaceToken) {
                        browserManager.setUserAgent(preset, reloadCurrent = true)
                    }
                    showMenuSheet = false
                }
            }
        )
    }

    // 自定义 User-Agent 编辑对话框
    if (showCustomUaDialog) {
        BrowserCustomUaDialog(
            initialValue = state.customUserAgent.ifBlank { state.currentUserAgent },
            onDismiss = { showCustomUaDialog = false },
            onConfirm = { customUa ->
                showCustomUaDialog = false
                scope.launchBrowserOp(browserManager, workspaceToken) {
                    browserManager.setUserAgent(
                        preset = BrowserUserAgentPreset.CUSTOM,
                        customUa = customUa,
                        reloadCurrent = true
                    )
                }
            }
        )
    }

    DisposableEffect(container) {
        onDispose {
            browserManager.detachContainerView(container)
        }
    }
}
