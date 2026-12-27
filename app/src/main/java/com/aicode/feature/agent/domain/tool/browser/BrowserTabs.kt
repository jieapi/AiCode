package com.aicode.feature.agent.domain.tool.browser

import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.net.http.SslError
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.core.workspace.model.BrowserWorkspaceToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "BrowserManager"
private const val OFFSCREEN_PAUSE_DELAY_MS = 5_000L
private const val MAX_CONSOLE_LOGS = 200
private const val DIALOG_TIMEOUT_MS = 30_000L
private const val MAX_TABS = 10

/** 离屏 WebView 的默认布局尺寸（dp）。 */
internal const val HEADLESS_WIDTH_DP = 412
internal const val HEADLESS_HEIGHT_DP = 915

/** 单个标签页持有的 WebView 与其运行时状态。 */
internal class TabHolder(
    val id: String,
    var webView: WebView,
    val themedContext: ContextThemeWrapper,
    /** WebView context 的基座：有 Activity 时切为 Activity context，
     *  `<select>` 下拉、JS 对话框等依赖 Activity 窗口的能力才不会失效。 */
    val contextWrapper: MutableContextWrapper,
    val workspaceToken: BrowserWorkspaceToken,
    var url: String = "",
    var title: String = "",
    var loading: Boolean = false,
    var error: String? = null,
    var errorIsSsl: Boolean = false,
    var devToolsOpen: Boolean = false,
    val consoleLogs: ArrayDeque<BrowserConsoleEntry> = ArrayDeque(),
    var pendingDialog: BrowserDialog? = null,
    var pendingDialogResult: JsResult? = null,
    var dialogTimeout: Runnable? = null,
    val pendingJsCalls: ConcurrentHashMap<String, CompletableDeferred<String>> = ConcurrentHashMap(),
    var loadDeferred: CompletableDeferred<Result<String>>? = null,
    /** 面板可见时挂起的 SSL 错误处理器，等待用户选择继续访问或取消。 */
    var pendingSslHandler: SslErrorHandler? = null,
    /** 与 pendingSslHandler 对应的警告信息，供对话框展示。 */
    var pendingSslWarning: BrowserSslWarning? = null,
    /** 当前页面曾由用户放行过证书错误，需在离开时清除 WebView 的按 host 放行记录。 */
    var sslProceeded: Boolean = false
) {
    fun toState(): BrowserTabState = BrowserTabState(
        id = id,
        url = url,
        title = title,
        loading = loading,
        error = error,
        errorIsSsl = errorIsSsl,
        devToolsOpen = devToolsOpen
    )
}

internal fun BrowserManager.findTab(tabId: String): TabHolder? = tabs.firstOrNull { it.id == tabId }

internal fun BrowserManager.ensureActiveTab(token: BrowserWorkspaceToken? = null): TabHolder {
    if (tabs.isEmpty()) {
        return createTabInternal("tab-${tabSeq++}", null, token ?: currentWorkspaceToken())
    }
    return findTab(activeTabId) ?: tabs.first().also { activeTabId = it.id }
}

internal fun BrowserManager.resolveTab(tabId: String?): TabHolder {
    val tab = if (tabId.isNullOrBlank()) {
        ensureActiveTab()
    } else {
        findTab(tabId) ?: throw IllegalArgumentException("标签页不存在: $tabId")
    }
    ensureTabReadyForAutomation(tab)
    return tab
}

/** 由 Activity 前后台生命周期回调同步状态：退后台且无自动化任务时暂停所有 WebView 管线。 */
internal fun BrowserManager.updateAppForeground(foreground: Boolean) {
    if (appForeground == foreground) return
    appForeground = foreground
    if (foreground) {
        cancelScheduledOffscreenPause()
        updateContainerView()
    } else if (activeAutomationCount == 0) {
        scheduleOffscreenPause()
    }
}

internal fun BrowserManager.cancelScheduledOffscreenPause() {
    pendingOffscreenPause?.let(mainHandler::removeCallbacks)
    pendingOffscreenPause = null
}

internal fun BrowserManager.scheduleOffscreenPause() {
    cancelScheduledOffscreenPause()
    val pause = Runnable {
        pendingOffscreenPause = null
        if (!appForeground && activeAutomationCount == 0) {
            pauseOffscreenTabs()
        }
    }
    pendingOffscreenPause = pause
    mainHandler.postDelayed(pause, OFFSCREEN_PAUSE_DELAY_MS)
}

private fun BrowserManager.ensureTabReadyForAutomation(tab: TabHolder) {
    if (containerView == null && hiddenHost == null) {
        throw IllegalStateException("浏览器宿主尚未就绪")
    }
    if (tab.webView.layerType != View.LAYER_TYPE_HARDWARE) {
        tab.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    }
    tab.webView.onResume()
    if (tab.webView.parent == null) {
        val host = hiddenHost
        if (host != null) {
            attachToHiddenHost(host, tab.webView)
        }
    }
}

private fun BrowserManager.attachToHiddenHost(host: ViewGroup, wv: WebView) {
    if (wv.parent === host) return
    (wv.parent as? ViewGroup)?.removeView(wv)
    val density = appContext.resources.displayMetrics.density
    val width = (HEADLESS_WIDTH_DP * density).toInt().coerceAtLeast(1)
    val height = (HEADLESS_HEIGHT_DP * density).toInt().coerceAtLeast(1)
    host.addView(wv, ViewGroup.LayoutParams(width, height))
}

private fun BrowserManager.pauseOffscreenTabs() {
    val host = hiddenHost
    tabs.forEach { tab ->
        if (tab.webView.parent !== containerView) {
            if (host != null && tab.webView.parent === host) {
                host.removeView(tab.webView)
            }
            tab.webView.onPause()
            tab.webView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }
}

private fun BrowserManager.configureWebView(tab: TabHolder) {
    val wv = tab.webView
    val tabId = tab.id
    val tabHolderRef = { findTab(tabId)?.takeIf { it.webView === wv && workspace.isCurrent(it.workspaceToken) } }

    wv.webViewClient = object : WebViewClient() {
        // 页面内点击链接 / JS 跳转时，onPageStarted 在 SSL 握手失败时可能不回调，
        // 这里先记录主框架导航目标，保证证书错误能识别为主框架。
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val tab = tabHolderRef()
            if (tab != null && request?.isForMainFrame == true) {
                val url = request.url?.toString().orEmpty()
                if (url.isNotEmpty()) beginNavigation(tab, url)
            }
            return false
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            val tab = tabHolderRef() ?: return
            cancelPendingSslHandler(tab)
            clearProceededSsl(tab)
            tab.loading = true
            if (!url.isNullOrEmpty()) tab.url = url
            tab.title = ""
            tab.error = null
            tab.errorIsSsl = false
            view?.setBackgroundColor(if (nightMode) NIGHT_BG_COLOR else Color.WHITE)
            if (view != null && nightMode) applyNightModeTo(view)
            publishState()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val tab = tabHolderRef() ?: return
            tab.loading = false
            if (!url.isNullOrEmpty()) tab.url = url
            if (view != null && nightMode) applyNightModeTo(view)
            if (view != null && tab.devToolsOpen) injectEruda(view, autoShow = false)
            val finish = {
                tab.loadDeferred?.complete(Result.success(url.orEmpty()))
                tab.loadDeferred = null
                publishState()
            }
            if (view == null) {
                finish()
            } else {
                view.evaluateJavascript(DOCUMENT_TITLE_SCRIPT) { result ->
                    if (tabHolderRef() == null) return@evaluateJavascript
                    val title = result?.trim()?.trim('"') ?: ""
                    tab.title = title
                    finish()
                }
            }
        }

        override fun onReceivedError(
            view: WebView?, request: WebResourceRequest?, error: WebResourceError?
        ) {
            val tab = tabHolderRef() ?: return
            if (request?.isForMainFrame == true) {
                val msg = error?.description?.toString() ?: appContext.getString(R.string.browser_error_unknown)
                tab.loading = false
                tab.error = msg
                tab.errorIsSsl = false
                tab.loadDeferred?.complete(Result.failure(RuntimeException(msg)))
                tab.loadDeferred = null
                publishState()
            }
        }

        // WebView 默认静默取消 SSL 校验失败的请求，既不触发 onReceivedError 也不显示任何内容，
        // 页面直接白屏；这里改为显示具体证书错误，面板可见时弹出警告对话框让用户决定是否继续。
        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
            if (handler == null) return
            val tab = tabHolderRef()
            if (tab == null) {
                handler.cancel()
                return
            }
            val host = sslHost(error)
            val msg = sslErrorMessage(error)
            if (!isMainFrameSslError(tab, view, error)) {
                FileLogger.w(TAG, "子资源 SSL 错误，已阻止: url=${error?.url} primary=${error?.primaryError}")
                handler.cancel()
                return
            }
            FileLogger.w(TAG, "SSL error: url=${error?.url} primary=${error?.primaryError} host=$host msg=$msg")
            if (host.isNotEmpty() && host in sessionAllowedSslHosts) {
                // 用户已在本会话对该主机选择不再询问，直接放行
                cancelPendingSslHandler(tab)
                tab.sslProceeded = true
                handler.proceed()
                return
            }
            cancelPendingSslHandler(tab)
            tab.loading = false
            tab.error = msg
            tab.errorIsSsl = true
            tab.loadDeferred?.complete(Result.failure(BrowserSslException(msg)))
            tab.loadDeferred = null
            if (containerView != null) {
                tab.pendingSslHandler = handler
                tab.pendingSslWarning = buildSslWarning(error, host, msg)
            } else {
                handler.cancel()
            }
            publishState()
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: android.webkit.RenderProcessGoneDetail?
        ): Boolean {
            val didCrash = detail?.didCrash() ?: false
            FileLogger.e(TAG, "WebView 渲染进程退出: tab=$tabId didCrash=$didCrash")
            if (tabHolderRef() != null) handleRenderProcessGone(tab, wv)
            return true
        }
    }

    wv.webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (view != null && tabHolderRef() != null && nightMode && newProgress in 15..30) {
                applyNightModeTo(view)
            }
        }

        override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
            val tab = tabHolderRef() ?: return true
            val level = when (msg.messageLevel()) {
                ConsoleMessage.MessageLevel.ERROR -> "error"
                ConsoleMessage.MessageLevel.WARNING -> "warning"
                ConsoleMessage.MessageLevel.DEBUG -> "debug"
                else -> "log"
            }
            if (tab.consoleLogs.size >= MAX_CONSOLE_LOGS) tab.consoleLogs.removeFirst()
            tab.consoleLogs.addLast(BrowserConsoleEntry(level, msg.message(), msg.lineNumber(), msg.sourceId()))
            return true
        }

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            if (result == null) return false
            val tab = tabHolderRef() ?: run {
                result.cancel()
                return true
            }
            // 面板可见时弹给用户处理；离屏（AI 后台操作）时直接确认，避免页面阻塞
            if (containerView != null) {
                holdDialog(tab, "alert", message.orEmpty(), null, result)
            } else {
                tab.pendingDialog = BrowserDialog("alert", message.orEmpty(), null)
                tab.pendingDialogResult = null
                result.confirm()
            }
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            if (result == null) return false
            val tab = tabHolderRef() ?: run {
                result.cancel()
                return true
            }
            holdDialog(tab, "confirm", message.orEmpty(), null, result)
            return true
        }

        override fun onJsPrompt(
            view: WebView?, url: String?, message: String?, defaultValue: String?, result: JsPromptResult?
        ): Boolean {
            if (result == null) return false
            val tab = tabHolderRef() ?: run {
                result.cancel()
                return true
            }
            holdDialog(tab, "prompt", message.orEmpty(), defaultValue, result)
            return true
        }
    }

    wv.settings.javaScriptEnabled = true
    wv.settings.domStorageEnabled = true
    // 支持导航/渲染 file:// 本地页面；该默认值随 targetSdk 变化，显式开启避免被静默关闭
    wv.settings.allowFileAccess = true
    wv.settings.cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
    wv.settings.builtInZoomControls = true
    wv.settings.displayZoomControls = false
    wv.settings.loadWithOverviewMode = true
    wv.settings.useWideViewPort = true
    // 混合内容不放行 https 页面加载 http 子资源，避免被 MITM 篡改；allowFileAccess 因浏览器
    // 工具需直接渲染 file:// 本地文件（本地 HTML/Markdown）而保留。
    wv.settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
    if (defaultSystemUserAgent.isBlank()) {
        defaultSystemUserAgent = wv.settings.userAgentString.orEmpty()
    }
    applyUserAgentTo(wv)
    wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
    wv.setBackgroundColor(if (nightMode) NIGHT_BG_COLOR else Color.WHITE)
    applyDarkThemeToSettings(wv)
    wv.addJavascriptInterface(BrowserJsBridge(tab.pendingJsCalls), "__browserBridge__")

    // 设置 Headless 默认尺寸，保证后台与离屏测试可用
    val density = appContext.resources.displayMetrics.density
    val width = (HEADLESS_WIDTH_DP * density).toInt()
    val height = (HEADLESS_HEIGHT_DP * density).toInt()
    wv.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
    )
    wv.layout(0, 0, width, height)
}

/**
 * Chromium 渲染进程被系统回收或崩溃时销毁失效 WebView 并就地替换新实例，
 * 避免默认行为把整个宿主 App 进程一并杀掉。
 */
private fun BrowserManager.handleRenderProcessGone(tab: TabHolder, deadView: WebView) {
    if (!workspace.isCurrent(tab.workspaceToken)) return
    val msg = appContext.getString(R.string.browser_render_process_gone)
    val restoreUrl = tab.url
    destroyWebView(deadView)

    cancelPendingSslHandler(tab)
    tab.sslProceeded = false
    tab.loading = false
    tab.error = msg
    tab.errorIsSsl = false
    tab.loadDeferred?.complete(Result.failure(RuntimeException(msg)))
    tab.loadDeferred = null
    tab.pendingJsCalls.values.forEach { it.completeExceptionally(RuntimeException(msg)) }
    tab.pendingJsCalls.clear()
    tab.dialogTimeout?.let { mainHandler.removeCallbacks(it) }
    tab.dialogTimeout = null
    runCatching { tab.pendingDialogResult?.cancel() }
    tab.pendingDialogResult = null
    tab.pendingDialog = null

    val replacement = WebView(tab.themedContext)
    tab.webView = replacement
    configureWebView(tab)
    updateContainerView()
    if (restoreUrl.isNotBlank() && restoreUrl != "about:blank") {
        replacement.loadUrl(restoreUrl)
    }
    publishState()
}

private fun cancelPendingSslHandler(tab: TabHolder) {
    tab.pendingSslHandler?.let { runCatching { it.cancel() } }
    tab.pendingSslHandler = null
    tab.pendingSslWarning = null
}

/** 证书校验失败：与普通网络错误区分，便于上层不做 http 降级重试。 */
internal class BrowserSslException(message: String) : RuntimeException(message)

/** 导航发起前主动重置主框架导航状态（SSL 握手失败时 onPageStarted 可能不会回调）。 */
internal fun BrowserManager.beginNavigation(tab: TabHolder, url: String) {
    cancelPendingSslHandler(tab)
    clearProceededSsl(tab)
    tab.loading = true
    if (url.isNotEmpty()) tab.url = url
    tab.title = ""
    tab.error = null
    tab.errorIsSsl = false
    publishState()
}

private fun sslHost(error: SslError?): String {
    val raw = error?.url.orEmpty()
    if (raw.isEmpty()) return ""
    return Uri.parse(raw).host?.takeIf { it.isNotEmpty() } ?: raw
}

/**
 * onReceivedSslError 对子资源（如 favicon）也会回调，但 SslError 不带 isForMainFrame。
 * 主框架导航证书失败时 WebView.url 就是失败的 URL（即使首次导航尚未提交），
 * 子资源失败时 WebView.url 仍是当前页面地址；据此区分，避免把子资源错误当主框架处理。
 * 其余视为子资源证书错误，静默阻止，避免在页面已加载完成后再次弹窗或卡住 loading 状态。
 */
private fun isMainFrameSslError(tab: TabHolder, view: WebView?, error: SslError?): Boolean {
    if (!tab.loading) return false
    if (tab.pendingSslHandler != null) return false
    val failingUrl = error?.url ?: return false
    val topUrl = view?.url?.takeIf { it.isNotBlank() } ?: return false
    return samePageUrl(failingUrl, topUrl)
}

private fun samePageUrl(a: String, b: String): Boolean {
    if (a.equals(b, ignoreCase = true)) return true
    // 兼容尾斜杠差异（如 https://host:port 与 https://host:port/）
    return a.trimEnd('/').equals(b.trimEnd('/'), ignoreCase = true)
}

private fun BrowserManager.buildSslWarning(
    error: SslError?,
    host: String,
    reason: String
): BrowserSslWarning {
    val cert = error?.certificate
    val dateFormat = DateFormat.getDateInstance(DateFormat.MEDIUM)
    return BrowserSslWarning(
        host = host,
        reason = reason,
        issuedTo = cert?.issuedTo?.cName.orEmpty(),
        issuedBy = cert?.issuedBy?.cName.orEmpty(),
        validFrom = cert?.validNotBeforeDate?.let { dateFormat.format(it) }.orEmpty(),
        validTo = cert?.validNotAfterDate?.let { dateFormat.format(it) }.orEmpty()
    )
}

/**
 * Chromium 会按 host 记住 `proceed()` 的放行决定，后续同 host 导航不再回调 onReceivedSslError；
 * 离开当前页面时清除这份记录，让下一次导航重新校验证书。
 */
internal fun clearProceededSsl(tab: TabHolder) {
    if (!tab.sslProceeded) return
    tab.sslProceeded = false
    runCatching { tab.webView.clearSslPreferences() }
}

private fun BrowserManager.sslErrorMessage(error: SslError?): String {
    val reasonRes = when (error?.primaryError) {
        SslError.SSL_EXPIRED -> R.string.browser_ssl_error_expired
        SslError.SSL_NOTYETVALID -> R.string.browser_ssl_error_not_yet_valid
        SslError.SSL_IDMISMATCH -> R.string.browser_ssl_error_id_mismatch
        SslError.SSL_UNTRUSTED -> R.string.browser_ssl_error_untrusted
        SslError.SSL_DATE_INVALID -> R.string.browser_ssl_error_date_invalid
        else -> R.string.browser_ssl_error_invalid
    }
    return appContext.getString(reasonRes)
}

internal suspend fun BrowserManager.proceedSslErrorInternal(tabId: String?, rememberHost: Boolean): Boolean =
    withContext(Dispatchers.Main) {
        val tab = findTab(tabId ?: activeTabId) ?: return@withContext false
        val handler = tab.pendingSslHandler ?: return@withContext false
        // 面板不可见时不允许继续，避免离屏页面在无人确认的情况下绕过证书校验
        if (containerView == null) return@withContext false
        if (rememberHost) {
            tab.pendingSslWarning?.host?.takeIf { it.isNotEmpty() }?.let { sessionAllowedSslHosts.add(it) }
        }
        tab.pendingSslHandler = null
        tab.pendingSslWarning = null
        tab.sslProceeded = true
        tab.error = null
        tab.errorIsSsl = false
        tab.loading = true
        try {
            handler.proceed()
        } catch (e: Exception) {
            FileLogger.w(TAG, "SSL proceed failed", e)
            tab.loading = false
            publishState()
            return@withContext false
        }
        publishState()
        true
    }

internal suspend fun BrowserManager.cancelSslErrorInternal(tabId: String?): Boolean =
    withContext(Dispatchers.Main) {
        val tab = findTab(tabId ?: activeTabId) ?: return@withContext false
        if (tab.pendingSslHandler == null) return@withContext false
        cancelPendingSslHandler(tab)
        publishState()
        true
    }

private fun BrowserManager.holdDialog(tab: TabHolder, type: String, message: String, defaultValue: String?, result: JsResult) {
    tab.dialogTimeout?.let { mainHandler.removeCallbacks(it) }
    tab.pendingDialog = BrowserDialog(type, message, defaultValue)
    tab.pendingDialogResult = result
    val timeout = Runnable {
        if (workspace.isCurrent(tab.workspaceToken) && tab.pendingDialogResult === result) {
            tab.pendingDialogResult = null
            tab.pendingDialog = null
            result.cancel()
            publishState()
        }
    }
    tab.dialogTimeout = timeout
    mainHandler.postDelayed(timeout, DIALOG_TIMEOUT_MS)
    publishState()
}

internal fun BrowserManager.createTabInternal(id: String, initialUrl: String?, token: BrowserWorkspaceToken = currentWorkspaceToken()): TabHolder {
    // WebView 依据其上下文主题的 isLightTheme 向网页报告 prefers-color-scheme，必须用专用主题构建；
    // context 基座用 MutableContextWrapper：只有面板可见（用户正在看浏览器）时才挂 Activity context，
    // 让 `<select>` 下拉等依赖 Activity 窗口的能力可用；离屏时退回 Application context，
    // 这样后台页面弹不出原生 UI，无法伪装成 App 自己的弹窗。
    val contextWrapper = MutableContextWrapper(containerView?.context ?: appContext)
    val themedContext = ContextThemeWrapper(contextWrapper, webViewThemeRes(nightMode))
    val tab = TabHolder(id, WebView(themedContext), themedContext, contextWrapper, token)
    configureWebView(tab)
    tabs.add(tab)
    needsBlankTab = false
    activeTabId = id

    // 若当前前端面板未打开且处于前景或自动化中，只挂当前激活 Tab 激活渲染管线
    updateContainerView()
    publishState()
    FileLogger.i(TAG, "Tab created: $id (initialUrl=$initialUrl)")
    return tab
}

internal fun BrowserManager.updateContainerView() {
    val container = containerView
    val active = findTab(activeTabId)

    if (container != null && active != null && active.webView.parent !== container) {
        container.removeAllViews()
        (active.webView.parent as? ViewGroup)?.removeView(active.webView)
        if (active.webView.layerType != View.LAYER_TYPE_HARDWARE) {
            active.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        active.webView.onResume()
        container.addView(
            active.webView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    } else if (container != null && active != null) {
        if (active.webView.layerType != View.LAYER_TYPE_HARDWARE) {
            active.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        active.webView.onResume()
    }

    // 仅在「前景或自动化运行中」才把当前激活的离屏 Tab 挂到 hiddenHost；
    // 非激活且未在加载中的后台 Tab 摘除并暂停，避免最多 10 个硬件加速 WebView 长期空占内存与 GPU 图层。
    val host = hiddenHost
    val keepActiveOffscreen = appForeground || activeAutomationCount > 0
    tabs.forEach { t ->
        if (container != null && t.id == activeTabId) return@forEach
        val shouldKeepAttached = container == null && t.id == activeTabId && keepActiveOffscreen
        if (shouldKeepAttached && host != null) {
            if (t.webView.layerType != View.LAYER_TYPE_HARDWARE) {
                t.webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            }
            t.webView.onResume()
            attachToHiddenHost(host, t.webView)
        } else if (t.id != activeTabId || !keepActiveOffscreen) {
            if (host != null && t.webView.parent === host) {
                host.removeView(t.webView)
            }
            if (!t.loading && activeAutomationCount == 0) {
                t.webView.onPause()
                t.webView.setLayerType(View.LAYER_TYPE_NONE, null)
            }
        }
    }
}

/** 注册 Activity 级的隐藏宿主容器，让离屏 WebView 在前台或自动化时触发 onAttachedToWindow 激活光栅化渲染。 */
internal fun BrowserManager.bindHiddenHost(host: ViewGroup) {
    cancelScheduledOffscreenPause()
    hiddenHost = host
    // 面板未打开（离屏）一律用 Application context：WebView 弹不出原生 UI（如下拉列表、对话框），
    // 后台页面就无法把弹窗伪装成 App 自己的界面
    tabs.forEach { it.contextWrapper.baseContext = appContext }
    updateContainerView()
}

internal fun BrowserManager.unbindHiddenHost() {
    cancelScheduledOffscreenPause()
    hiddenHost?.removeAllViews()
    hiddenHost = null
    tabs.forEach { it.contextWrapper.baseContext = appContext }
}

/**
 * 登记 Compose 侧的挂载容器，并把激活 Tab 的 WebView 移入其中。
 *
 * 容器由 [com.aicode.feature.browser.presentation.BrowserScreen] 每个页面实例各自 remember：
 * NavHost 过渡期间新旧页面会短暂共存，若共用同一个 FrameLayout，后创建的 AndroidView
 * 会拿到仍挂在旧节点上的容器，`AndroidViewHolder` 构造时 `addView` 抛
 * 「The specified child already has a parent」。各持一份即可彻底避免。
 */
internal fun BrowserManager.bindContainerView(container: FrameLayout) {
    containerView = container
    // 面板可见时才挂 Activity context，`<select>` 下拉等依赖 Activity 窗口的能力才能生效
    tabs.forEach { it.contextWrapper.baseContext = container.context }
    renderedToken?.takeIf(workspace::isCurrent)?.let { ensureActiveTab(it) }
    updateContainerView()
    publishState()
}

/**
 * 页面退出时解除容器挂载。
 *
 * 仅当该容器仍是当前挂载点时才真正卸载并回退到 hiddenHost，避免过渡期间退场页
 * 把新页面正在使用的容器误清空。
 */
internal fun BrowserManager.unbindContainerView(container: FrameLayout) {
    container.removeAllViews()
    if (containerView !== container) return

    containerView = null
    // 面板已关闭，WebView 退回 Application context，避免离屏页面弹出原生 UI
    tabs.forEach {
        it.contextWrapper.baseContext = appContext
        cancelPendingSslHandler(it)
        clearProceededSsl(it)
    }
    publishState()

    // 前端面板关闭后，按前后台与自动化状态整理 hiddenHost，避免离屏页持续占硬件层
    updateContainerView()
}

internal fun BrowserManager.clearWorkspaceTabs() {
    cancelScheduledOffscreenPause()
    sessionAllowedSslHosts.clear()
    val oldTabs = tabs.toList()
    needsBlankTab = needsBlankTab || oldTabs.isNotEmpty()
    tabs.clear()
    activeTabId = ""
    renderedToken = null
    oldTabs.forEach(::destroyTab)
    publishState()
}

private fun BrowserManager.destroyTab(tab: TabHolder) {
    cancelPendingSslHandler(tab)
    clearProceededSsl(tab)
    tab.loadDeferred?.cancel()
    tab.pendingJsCalls.values.forEach { it.cancel() }
    tab.pendingJsCalls.clear()
    tab.dialogTimeout?.let(mainHandler::removeCallbacks)
    runCatching { tab.pendingDialogResult?.cancel() }
    tab.consoleLogs.clear()
    destroyWebView(tab.webView)
}

private fun BrowserManager.destroyWebView(webView: WebView) {
    (webView.parent as? ViewGroup)?.removeView(webView)
    try {
        try {
            webView.stopLoading()
            webView.removeJavascriptInterface("__browserBridge__")
        } finally {
            webView.destroy()
        }
    } catch (e: Exception) {
        FileLogger.w(TAG, "关闭 WebView 失败", e)
    }
}

internal fun BrowserManager.isVisibleTab(tabId: String? = null): Boolean {
    val tab = findTab(tabId ?: activeTabId) ?: return false
    val wv = tab.webView
    return wv.parent != null && wv.width > 0 && wv.height > 0
}

// ================= 多标签页管理 API =================

internal suspend fun BrowserManager.openTab(url: String? = null): String = withContext(Dispatchers.Main) {
    if (tabs.size >= MAX_TABS) {
        throw IllegalStateException("已达到最大标签页数量限制 ($MAX_TABS)")
    }
    val id = "tab-${tabSeq++}"
    val tab = createTabInternal(id, url)
    if (!url.isNullOrBlank()) {
        navigate(url, id)
    }
    id
}

internal suspend fun BrowserManager.removeTab(tabId: String): Boolean = withContext(Dispatchers.Main) {
    val tab = findTab(tabId) ?: return@withContext false
    val index = tabs.indexOf(tab)
    tabs.removeAt(index)
    destroyTab(tab)

    if (tabs.isEmpty()) {
        // 所有标签都被关闭，自动重置为一个新的空白标签页
        createTabInternal("tab-${tabSeq++}", null)
    } else if (activeTabId == tabId) {
        val newIndex = (index - 1).coerceAtLeast(0)
        activeTabId = tabs[newIndex].id
    }

    updateContainerView()
    publishState()
    true
}

internal suspend fun BrowserManager.activateTab(tabId: String): Boolean = withContext(Dispatchers.Main) {
    if (findTab(tabId) == null) return@withContext false
    activeTabId = tabId
    updateContainerView()
    publishState()
    true
}

internal suspend fun BrowserManager.currentActiveTabId(): String = withContext(Dispatchers.Main) {
    ensureActiveTab()
    activeTabId
}
