package com.aicode.feature.agent.domain.tool.browser

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.feature.workspace.domain.FileAccessProvider
import com.aicode.feature.workspace.domain.PathHomeResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext

enum class BrowserUserAgentPreset(
    val id: String,
    val titleRes: Int,
    val descRes: Int,
    val userAgentString: String?
) {
    DEFAULT(
        id = "default",
        titleRes = R.string.browser_ua_default,
        descRes = R.string.browser_ua_default_desc,
        userAgentString = null
    ),
    ANDROID_PHONE(
        id = "android_phone",
        titleRes = R.string.browser_ua_android_phone,
        descRes = R.string.browser_ua_android_phone_desc,
        userAgentString = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
    ),
    ANDROID_TABLET(
        id = "android_tablet",
        titleRes = R.string.browser_ua_android_tablet,
        descRes = R.string.browser_ua_android_tablet_desc,
        userAgentString = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    ),
    DESKTOP_PC(
        id = "desktop_pc",
        titleRes = R.string.browser_ua_desktop_pc,
        descRes = R.string.browser_ua_desktop_pc_desc,
        userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    ),
    IPHONE(
        id = "iphone",
        titleRes = R.string.browser_ua_iphone,
        descRes = R.string.browser_ua_iphone_desc,
        userAgentString = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"
    ),
    IPAD(
        id = "ipad",
        titleRes = R.string.browser_ua_ipad,
        descRes = R.string.browser_ua_ipad_desc,
        userAgentString = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"
    ),
    CUSTOM(
        id = "custom",
        titleRes = R.string.browser_ua_custom,
        descRes = R.string.browser_ua_custom_desc,
        userAgentString = null
    );

    companion object {
        fun fromId(id: String?): BrowserUserAgentPreset =
            entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

data class BrowserTabState(
    val id: String,
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val devToolsOpen: Boolean = false
)

data class BrowserState(
    val tabs: List<BrowserTabState> = emptyList(),
    val activeTabId: String = "",
    val attached: Boolean = false,
    val nightMode: Boolean = false,
    val userAgentPreset: BrowserUserAgentPreset = BrowserUserAgentPreset.DEFAULT,
    val customUserAgent: String = "",
    val currentUserAgent: String = "",
    /** 面板可见时等待用户处理的网页对话框（alert/confirm/prompt）。 */
    val pendingDialog: BrowserDialog? = null,
    val workspaceToken: BrowserWorkspaceToken? = null
) {
    val activeTab: BrowserTabState? get() = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
    val url: String get() = activeTab?.url.orEmpty()
    val title: String get() = activeTab?.title.orEmpty()
    val loading: Boolean get() = activeTab?.loading == true
    val error: String? get() = activeTab?.error
    val devToolsOpen: Boolean get() = activeTab?.devToolsOpen == true
}

class BrowserDialog(
    val type: String,
    val message: String,
    val defaultValue: String?
)

data class BrowserConsoleEntry(
    val level: String,
    val message: String,
    val line: Int,
    val source: String
)

@Singleton
class BrowserManager @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val fileAccess: FileAccessProvider,
    private val pathHomeResolver: PathHomeResolver,
    private val workspace: BrowserWorkspaceState
) {

    companion object {
        private const val TAG = "BrowserManager"
        private const val NAVIGATE_TIMEOUT_MS = 30_000L
        private const val EVAL_TIMEOUT_MS = 30_000L
        private const val WAIT_POLL_INTERVAL_MS = 500L
        private const val SCREENSHOT_QUALITY = 80
        private const val SCREENSHOT_LOAD_TIMEOUT_MS = 10_000L
        private const val SCREENSHOT_SETTLE_MS = 250L
        private const val SCREENSHOT_VISUAL_TIMEOUT_MS = 1_000L
        private const val OFFSCREEN_PAUSE_DELAY_MS = 5_000L
        private const val JS_CALLBACK_TIMEOUT_MS = 10_000L
        private const val MAX_CONTENT_CHARS = 100_000
        private const val MAX_BACKBONE_NODES = 600
        private const val DOM_STABLE_QUIET_MS = 500L
        private const val DOM_STABLE_POLL_MS = 200L
        private const val GO_URL_TIMEOUT_MS = 3_000L
        private const val GO_POLL_MS = 100L
        private const val GO_LOAD_TIMEOUT_MS = 10_000L
        private const val HEADLESS_WIDTH_DP = 412
        private const val HEADLESS_HEIGHT_DP = 915
        private const val MAX_CONSOLE_LOGS = 200
        private const val DIALOG_TIMEOUT_MS = 30_000L
        const val MAX_TABS = 10

        /** 地址栏输入不像网址时，作为关键词交给该搜索引擎（Bing）。 */
        private const val SEARCH_ENGINE_URL = "https://www.bing.com/search?q="

        private const val NIGHT_STYLE_ID = "__bicode_night_css__"
        private val NIGHT_BG_COLOR = 0xFF121212.toInt()

        /** 夜间压暗样式：页面顶层盖一层半透明黑色蒙版，保留原色、只降低亮度（不改色相、不影响 fixed 布局）。 */
        private const val NIGHT_CSS =
            "html::after{content:'';position:fixed;top:0;left:0;right:0;bottom:0;" +
                "pointer-events:none;z-index:2147483647;background:rgba(0,0,0,0.2)}"
    }

    private class TabHolder(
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
        var devToolsOpen: Boolean = false,
        val consoleLogs: ArrayDeque<BrowserConsoleEntry> = ArrayDeque(),
        var pendingDialog: BrowserDialog? = null,
        var pendingDialogResult: JsResult? = null,
        var dialogTimeout: Runnable? = null,
        val pendingJsCalls: ConcurrentHashMap<String, CompletableDeferred<String>> = ConcurrentHashMap(),
        var loadDeferred: CompletableDeferred<Result<String>>? = null
    ) {
        fun toState(): BrowserTabState = BrowserTabState(
            id = id,
            url = url,
            title = title,
            loading = loading,
            error = error,
            devToolsOpen = devToolsOpen
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tabs = mutableListOf<TabHolder>()
    private var needsBlankTab = false
    private var renderedToken = workspace.token.value
    private var activeTabId: String = ""
    private var tabSeq = 1
    private var containerView: FrameLayout? = null
    private var hiddenHost: ViewGroup? = null
    private var appForeground: Boolean = true
    private var activeAutomationCount: Int = 0
    private var pendingOffscreenPause: Runnable? = null
    private var visualStateRequestId = 0L

    /** App 外观是否为深色，由 UI 层通过 [setAppDarkTheme] 推送。 */
    private var appDarkTheme: Boolean = false

    /** 手动覆盖：null 表示跟随 App 外观，true/false 为用户在浏览器内的显式选择。 */
    private var nightModeOverride: Boolean? = null

    private val nightMode: Boolean get() = nightModeOverride ?: appDarkTheme

    private val prefs by lazy {
        appContext.getSharedPreferences("browser_settings", Context.MODE_PRIVATE)
    }
    private var currentUaPreset: BrowserUserAgentPreset = BrowserUserAgentPreset.DEFAULT
    private var currentCustomUa: String = ""
    private var defaultSystemUserAgent: String = ""

    private val _state = MutableStateFlow(BrowserState(workspaceToken = renderedToken))
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    init {
        val savedPresetId = prefs.getString("ua_preset", BrowserUserAgentPreset.DEFAULT.id)
        currentUaPreset = BrowserUserAgentPreset.fromId(savedPresetId)
        currentCustomUa = prefs.getString("custom_ua", "").orEmpty()
        _state.update {
            it.copy(
                userAgentPreset = currentUaPreset,
                customUserAgent = currentCustomUa,
                currentUserAgent = resolveCurrentUserAgent()
            )
        }
        workspace.registerTabCleanup { withContext(Dispatchers.Main.immediate) { clearWorkspaceTabs() } }
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
            workspace.token.collect {
                renderedToken = workspace.token.value
                if (tabs.isEmpty() && (containerView != null || (needsBlankTab && hiddenHost != null))) {
                    renderedToken?.takeIf(workspace::isCurrent)?.let { ensureActiveTab(it) }
                }
                publishState()
            }
        }
    }

    /** 选择器辅助函数，prepend 到所有需要选择器的 JS 中。支持 ref= / text= / text*= / role= / xpath= / CSS。 */
    private val selectorHelper = """
        function __resolveSelector(selector){
            if(selector.startsWith('ref=')){
                var id=selector.substring(4);
                var reg=window.__bicodeRefs||{};
                var el=reg[id];
                return (el && el.isConnected) ? el : null;
            }
            if(selector.startsWith('text=')){
                var t=selector.substring(5);
                var els=document.querySelectorAll('*');
                for(var i=els.length-1;i>=0;i--){
                    var own=els[i].childNodes;
                    for(var j=0;j<own.length;j++){
                        if(own[j].nodeType===3&&own[j].textContent.trim()===t)return els[i];
                    }
                }
                for(var i=0;i<els.length;i++){
                    if(els[i].textContent.trim()===t)return els[i];
                }
                return null;
            }
            if(selector.startsWith('text*=')){
                var t=selector.substring(6);
                var els=document.querySelectorAll('*');
                var best=null,bestLen=Infinity;
                for(var i=0;i<els.length;i++){
                    var tag=els[i].tagName;
                    if(tag==='HTML'||tag==='BODY'||tag==='HEAD'||tag==='SCRIPT'||tag==='STYLE')continue;
                    var text=els[i].textContent||'';
                    if(text.includes(t)&&text.length<bestLen){
                        best=els[i];bestLen=text.length;
                    }
                }
                return best;
            }
            if(selector.startsWith('role=')){
                var m=selector.match(/^role=(\w+)(?:\[name="(.+)"\])?$/);
                if(!m)return null;
                var role=m[1],name=m[2];
                var els=document.querySelectorAll('[role="'+role+'"]');
                if(name){
                    for(var i=0;i<els.length;i++){
                        if(els[i].textContent.includes(name))return els[i];
                    }
                    return null;
                }
                return els[0]||null;
            }
            if(selector.startsWith('xpath=')){
                var x=selector.substring(6);
                return document.evaluate(x,document,null,XPathResult.FIRST_ORDERED_NODE_TYPE,null).singleNodeValue;
            }
            return document.querySelector(selector);
        }
    """.trimIndent()

    class BrowserJsBridge(private val pendingJsCalls: ConcurrentHashMap<String, CompletableDeferred<String>>) {
        @JavascriptInterface
        fun resolve(callId: String, result: String) {
            pendingJsCalls.remove(callId)?.complete(result)
        }

        @JavascriptInterface
        fun reject(callId: String, error: String) {
            pendingJsCalls.remove(callId)?.completeExceptionally(RuntimeException(error))
        }
    }

    private fun findTab(tabId: String): TabHolder? = tabs.firstOrNull { it.id == tabId }

    private fun ensureActiveTab(token: BrowserWorkspaceToken? = null): TabHolder {
        if (tabs.isEmpty()) {
            return createTabInternal("tab-${tabSeq++}", null, token ?: currentWorkspaceToken())
        }
        return findTab(activeTabId) ?: tabs.first().also { activeTabId = it.id }
    }

    private fun resolveTab(tabId: String?): TabHolder {
        val tab = if (tabId.isNullOrBlank()) {
            ensureActiveTab()
        } else {
            findTab(tabId) ?: throw IllegalArgumentException("标签页不存在: $tabId")
        }
        ensureTabReadyForAutomation(tab)
        return tab
    }

    /** 标记当前正在执行浏览器自动化调用，保证后台状态下也能临时保持目标 WebView 渲染激活。 */
    internal suspend fun <T> withAutomation(token: BrowserWorkspaceToken, block: suspend () -> T): T =
        workspace.withOperation(token) {
            withContext(Dispatchers.Main.immediate) {
                workspace.requireCurrent(token)
                cancelScheduledOffscreenPause()
                val wakeNeeded = !appForeground && activeAutomationCount == 0
                activeAutomationCount++
                try {
                    if (wakeNeeded) updateContainerView()
                    block()
                } finally {
                    activeAutomationCount--
                    if (!appForeground && activeAutomationCount == 0) scheduleOffscreenPause()
                }
            }
        }

    internal suspend fun <T> withUiOperation(token: BrowserWorkspaceToken?, block: suspend () -> T): T =
        workspace.withOperation(token) {
            withContext(Dispatchers.Main.immediate) {
                workspace.requireCurrent(token)
                block()
            }
        }

    internal fun requireWorkspace(token: BrowserWorkspaceToken) = workspace.requireCurrent(token)

    private fun currentWorkspaceToken(): BrowserWorkspaceToken =
        workspace.token.value ?: throw StaleBrowserWorkspaceException()

    /** 由 Activity 前后台生命周期回调同步状态：退后台且无自动化任务时暂停所有 WebView 管线。 */
    fun setAppForeground(foreground: Boolean) {
        if (appForeground == foreground) return
        appForeground = foreground
        if (foreground) {
            cancelScheduledOffscreenPause()
            updateContainerView()
        } else if (activeAutomationCount == 0) {
            scheduleOffscreenPause()
        }
    }

    private fun cancelScheduledOffscreenPause() {
        pendingOffscreenPause?.let(mainHandler::removeCallbacks)
        pendingOffscreenPause = null
    }

    private fun scheduleOffscreenPause() {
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

    private fun ensureTabReadyForAutomation(tab: TabHolder) {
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

    private fun attachToHiddenHost(host: ViewGroup, wv: WebView) {
        if (wv.parent === host) return
        (wv.parent as? ViewGroup)?.removeView(wv)
        val density = appContext.resources.displayMetrics.density
        val width = (HEADLESS_WIDTH_DP * density).toInt().coerceAtLeast(1)
        val height = (HEADLESS_HEIGHT_DP * density).toInt().coerceAtLeast(1)
        host.addView(wv, ViewGroup.LayoutParams(width, height))
    }

    private fun pauseOffscreenTabs() {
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

    private fun configureWebView(tab: TabHolder) {
        val wv = tab.webView
        val tabId = tab.id
        val tabHolderRef = { findTab(tabId)?.takeIf { it.webView === wv && workspace.isCurrent(it.workspaceToken) } }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                val tab = tabHolderRef() ?: return
                tab.loading = true
                tab.url = url.orEmpty()
                tab.title = ""
                tab.error = null
                view?.setBackgroundColor(if (nightMode) NIGHT_BG_COLOR else Color.WHITE)
                if (view != null && nightMode) applyNightModeTo(view)
                publishState()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val tab = tabHolderRef() ?: return
                tab.loading = false
                tab.url = url.orEmpty()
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
                    view.evaluateJavascript("(function(){return document.title})()") { result ->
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
                    val msg = error?.description?.toString() ?: "未知错误"
                    tab.loading = false
                    tab.error = msg
                    tab.loadDeferred?.complete(Result.failure(RuntimeException(msg)))
                    tab.loadDeferred = null
                    publishState()
                }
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
    private fun handleRenderProcessGone(tab: TabHolder, deadView: WebView) {
        if (!workspace.isCurrent(tab.workspaceToken)) return
        val msg = appContext.getString(R.string.browser_render_process_gone)
        val restoreUrl = tab.url
        destroyWebView(deadView)

        tab.loading = false
        tab.error = msg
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

    private fun holdDialog(tab: TabHolder, type: String, message: String, defaultValue: String?, result: JsResult) {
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

    private fun createTabInternal(id: String, initialUrl: String?, token: BrowserWorkspaceToken = currentWorkspaceToken()): TabHolder {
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

    private fun publishState() {
        val active = findTab(activeTabId)
        // 只有面板可见且确实存在未处理的对话框时才交给界面展示；离屏时由 AI 的 dialog action 兜底
        val uiDialog = if (containerView != null && active?.pendingDialogResult != null) active.pendingDialog else null
        _state.update {
            it.copy(
                tabs = tabs.map { t -> t.toState() },
                activeTabId = activeTabId,
                attached = containerView != null,
                nightMode = nightMode,
                userAgentPreset = currentUaPreset,
                customUserAgent = currentCustomUa,
                currentUserAgent = resolveCurrentUserAgent(),
                pendingDialog = uiDialog,
                workspaceToken = renderedToken
            )
        }
    }

    // ================= User-Agent =================

    fun resolveCurrentUserAgent(): String {
        return when (currentUaPreset) {
            BrowserUserAgentPreset.DEFAULT -> defaultSystemUserAgent
            BrowserUserAgentPreset.CUSTOM -> currentCustomUa.ifBlank { defaultSystemUserAgent }
            else -> currentUaPreset.userAgentString ?: defaultSystemUserAgent
        }
    }

    private fun applyUserAgentTo(wv: WebView) {
        val ua = resolveCurrentUserAgent()
        if (ua.isNotBlank()) {
            wv.settings.userAgentString = ua
        }
    }

    suspend fun setUserAgent(
        preset: BrowserUserAgentPreset,
        customUa: String? = null,
        reloadCurrent: Boolean = true
    ) = withContext(Dispatchers.Main) {
        currentUaPreset = preset
        if (customUa != null) {
            currentCustomUa = customUa.trim()
        }
        prefs.edit()
            .putString("ua_preset", preset.id)
            .putString("custom_ua", currentCustomUa)
            .apply()

        tabs.forEach { tab ->
            applyUserAgentTo(tab.webView)
        }
        publishState()

        if (reloadCurrent) {
            val active = findTab(activeTabId)
            if (active != null && active.url.isNotBlank()) {
                try {
                    active.webView.reload()
                } catch (e: Throwable) {
                    FileLogger.w(TAG, "Failed to reload after User-Agent change", e)
                }
            }
        }
    }

    // ================= 夜间模式 =================

    /** App 外观变化时调用，重算并应用到所有标签页。 */
    fun setAppDarkTheme(dark: Boolean) {
        if (appDarkTheme == dark) return
        appDarkTheme = dark
        applyNightMode()
    }

    /** 底栏手动切换；切回与 App 外观一致时自动恢复跟随。 */
    fun toggleNightMode() {
        val next = !nightMode
        nightModeOverride = if (next == appDarkTheme) null else next
        applyNightMode()
    }

    private fun applyNightMode() {
        val night = nightMode
        tabs.forEach { tab ->
            // 先更新主题，让随后的 settings 变更触发 WebView 重读 prefers-color-scheme
            tab.themedContext.setTheme(webViewThemeRes(night))
            tab.webView.setBackgroundColor(if (night) NIGHT_BG_COLOR else Color.WHITE)
            applyDarkThemeToSettings(tab.webView)
            applyNightModeTo(tab.webView)
        }
        publishState()
    }

    /** WebView 主题：isLightTheme 决定网页看到的 prefers-color-scheme（见 values/styles.xml）。 */
    private fun webViewThemeRes(night: Boolean): Int =
        if (night) R.style.Theme_AICode_WebView_Dark else R.style.Theme_AICode_WebView

    /**
     * 内核级暗色设置。prefers-color-scheme 实际由 WebView 主题的 isLightTheme 决定（见 [webViewThemeRes]），
     * 这里设置算法调暗并借此触发 WebView 重读偏好——夜间模式切换后需要一次 settings 变更才会下发新偏好。
     */
    // FORCE_DARK 已被 AndroidX 弃用（推荐 setAlgorithmicDarkeningAllowed），但后者要 API 33+，
    // 本项目锁 targetSdk 28，旧 WebView 上这条兜底是唯一可用的开关，故保留并抑制告警。
    @Suppress("DEPRECATION")
    private fun applyDarkThemeToSettings(wv: WebView) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                // 保持原色，不做内核算法调暗；此处借该开关的值变化触发 WebView 重读偏好——
                // 夜间模式切换后必须有一次 settings 变更，新的 prefers-color-scheme 才会下发到渲染进程。
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, true)
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(wv.settings, false)
            } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
                WebSettingsCompat.setForceDark(wv.settings, WebSettingsCompat.FORCE_DARK_OFF)
            }
        } catch (e: Throwable) {
            FileLogger.w(TAG, "Failed to apply dark theme to WebSettings", e)
        }
    }

    /** 注入或移除夜间压暗蒙版。对已支持原生深色的页面（背景为深色）不压暗。 */
    private fun applyNightModeTo(wv: WebView) {
        val js = if (nightMode) {
            """
            (function(){
                try {
                    var meta = document.querySelector('meta[name="color-scheme"]');
                    if (!meta) {
                        meta = document.createElement('meta');
                        meta.name = 'color-scheme';
                        meta.content = 'dark';
                        (document.head || document.documentElement).appendChild(meta);
                    } else {
                        meta.content = 'dark';
                    }
                    if (document.documentElement) {
                        document.documentElement.style.colorScheme = 'dark';
                    }
                } catch(e){}

                var bg = '';
                try {
                    var el = document.body || document.documentElement;
                    if (el) bg = window.getComputedStyle(el).backgroundColor;
                } catch(e){}

                function isDark(c) {
                    if (!c || c === 'transparent' || c === 'rgba(0, 0, 0, 0)') return false;
                    var m = c.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
                    if (!m) return false;
                    var r = parseInt(m[1]), g = parseInt(m[2]), b = parseInt(m[3]);
                    return (0.299 * r + 0.587 * g + 0.114 * b) < 128;
                }

                var id = '$NIGHT_STYLE_ID';
                var styleEl = document.getElementById(id);

                if (isDark(bg)) {
                    if (styleEl && styleEl.parentNode) styleEl.parentNode.removeChild(styleEl);
                    return;
                }

                if (!styleEl) {
                    styleEl = document.createElement('style');
                    styleEl.id = id;
                    styleEl.textContent = ${jsStringLiteral(NIGHT_CSS)};
                    (document.head || document.documentElement).appendChild(styleEl);
                }
            })()
            """.trimIndent()
        } else {
            """
            (function(){
                var id = '$NIGHT_STYLE_ID';
                var el = document.getElementById(id);
                if (el && el.parentNode) el.parentNode.removeChild(el);
                try {
                    var meta = document.querySelector('meta[name="color-scheme"]');
                    if (meta && meta.content === 'dark') meta.content = 'light';
                    if (document.documentElement) document.documentElement.style.colorScheme = '';
                } catch(e){}
            })()
            """.trimIndent()
        }
        wv.evaluateJavascript(js, null)
    }

    // ================= 开发者工具 =================

    private var erudaScriptCache: String? = null

    private fun loadErudaScript(): String {
        erudaScriptCache?.let { return it }
        val script = try {
            appContext.assets.open("plugin-ui/eruda.min.js").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            FileLogger.e(TAG, "Failed to read eruda.min.js from assets", e)
            ""
        }
        erudaScriptCache = script
        return script
    }

    private fun injectEruda(wv: WebView, autoShow: Boolean) {
        val script = loadErudaScript()
        if (script.isBlank()) return
        val showCall = if (autoShow) "try { window.eruda.show(); } catch(e){}" else ""
        val js = """
            (function() {
                if (window.eruda) {
                    $showCall
                    return;
                }
                try {
                    $script
                    window.eruda.init();
                    $showCall
                } catch(e) {
                    console.error('Failed to init Eruda', e);
                }
            })()
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    suspend fun toggleDevTools(tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
        val targetId = tabId ?: activeTabId
        val tab = findTab(targetId) ?: return@withContext false
        val next = !tab.devToolsOpen
        tab.devToolsOpen = next

        try {
            WebView.setWebContentsDebuggingEnabled(true)
        } catch (e: Throwable) {
            FileLogger.w(TAG, "Failed to setWebContentsDebuggingEnabled", e)
        }

        if (next) {
            injectEruda(tab.webView, autoShow = true)
        } else {
            val hideJs = """
                (function() {
                    if (window.eruda) {
                        try {
                            window.eruda.destroy();
                        } catch(e) {
                            try { window.eruda.hide(); } catch(_){}
                        }
                    }
                })()
            """.trimIndent()
            tab.webView.evaluateJavascript(hideJs, null)
        }
        publishState()
        next
    }

    private fun updateContainerView() {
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
    fun attachHiddenHost(host: ViewGroup) {
        cancelScheduledOffscreenPause()
        hiddenHost = host
        // 面板未打开（离屏）一律用 Application context：WebView 弹不出原生 UI（如下拉列表、对话框），
        // 后台页面就无法把弹窗伪装成 App 自己的界面
        tabs.forEach { it.contextWrapper.baseContext = appContext }
        updateContainerView()
    }

    fun detachHiddenHost() {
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
    fun attachContainerView(container: FrameLayout) {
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
    fun detachContainerView(container: FrameLayout) {
        container.removeAllViews()
        if (containerView !== container) return

        containerView = null
        // 面板已关闭，WebView 退回 Application context，避免离屏页面弹出原生 UI
        tabs.forEach { it.contextWrapper.baseContext = appContext }
        publishState()

        // 前端面板关闭后，按前后台与自动化状态整理 hiddenHost，避免离屏页持续占硬件层
        updateContainerView()
    }

    private fun clearWorkspaceTabs() {
        cancelScheduledOffscreenPause()
        val oldTabs = tabs.toList()
        needsBlankTab = needsBlankTab || oldTabs.isNotEmpty()
        tabs.clear()
        activeTabId = ""
        renderedToken = null
        oldTabs.forEach(::destroyTab)
        publishState()
    }

    private fun destroyTab(tab: TabHolder) {
        tab.loadDeferred?.cancel()
        tab.pendingJsCalls.values.forEach { it.cancel() }
        tab.pendingJsCalls.clear()
        tab.dialogTimeout?.let(mainHandler::removeCallbacks)
        runCatching { tab.pendingDialogResult?.cancel() }
        tab.consoleLogs.clear()
        destroyWebView(tab.webView)
    }

    private fun destroyWebView(webView: WebView) {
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

    fun isVisible(tabId: String? = null): Boolean {
        val tab = findTab(tabId ?: activeTabId) ?: return false
        val wv = tab.webView
        return wv.parent != null && wv.width > 0 && wv.height > 0
    }

    // ================= 多标签页管理 API =================

    suspend fun newTab(url: String? = null): String = withContext(Dispatchers.Main) {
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

    suspend fun closeTab(tabId: String): Boolean = withContext(Dispatchers.Main) {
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

    suspend fun selectTab(tabId: String): Boolean = withContext(Dispatchers.Main) {
        if (findTab(tabId) == null) return@withContext false
        activeTabId = tabId
        updateContainerView()
        publishState()
        true
    }

    fun listTabs(): List<BrowserTabState> = _state.value.tabs

    suspend fun getActiveTabId(): String = withContext(Dispatchers.Main) {
        ensureActiveTab()
        activeTabId
    }

    // ================= 浏览器操作 API =================

    suspend fun navigate(url: String, tabId: String? = null): String {
        val target = url.trim()
        val resolved: String? = when {
            target.startsWith("http://") || target.startsWith("https://") -> target
            // 本地文件：file:// 或裸容器路径，映射为宿主真实文件后再交给 WebView
            isLocalPathInput(target) -> {
                val token = currentWorkspaceToken()
                withContext(Dispatchers.IO) { resolveLocalFileUrl(target, token) }
            }
            // 无协议头的裸域名：先试 https，SSL/连接失败再回退 http
            looksLikeHost(target) -> null
            // 其余视为搜索关键词，交给内置搜索引擎
            else -> SEARCH_ENGINE_URL + Uri.encode(target)
        }
        return withContext(Dispatchers.Main) {
            val tab = resolveTab(tabId)
            if (resolved != null) {
                loadInto(tab, resolved)
            } else {
                // 无协议头：优先 https，SSL/连接失败再回退 http（部分站点未配置 SSL）
                try {
                    loadInto(tab, "https://$target")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    loadInto(tab, "http://$target")
                }
            }
        }
    }

    /**
     * 判断无协议头输入是否为裸主机（→ 当网址处理），否则视为搜索关键词。
     * 含空白一律当搜索词；IPv6 字面量（方括号包裹或含多个冒号）、主机部分含 `.` 或为 `localhost` 时当主机。
     */
    private fun looksLikeHost(target: String): Boolean {
        if (target.any { it.isWhitespace() }) return false
        // IPv6 字面量：带方括号，或主机部分含多个冒号（如 ::1、fe80::1）
        if (target.startsWith("[")) return true
        val hostPort = target.substringBefore('/')
        if (hostPort.count { it == ':' } >= 2) return true
        val host = hostPort.substringBefore('?').substringBefore('#').substringBefore(':')
        return host == "localhost" || host.contains('.')
    }

    /** 输入是否为本地文件路径：`file://`，或以 `/`、`~`、`./`、`../` 开头的裸路径。 */
    private fun isLocalPathInput(input: String): Boolean =
        input.startsWith("file://") ||
            input.startsWith("/") ||
            input.startsWith("~") ||
            input.startsWith("./") ||
            input.startsWith("../")

    /**
     * 把本地文件输入解析为 WebView 可加载的 `file://` URL。
     *
     * WebView 跑在 App 宿主进程，只能读设备真实文件系统，看不到容器的 PRoot 视图。因此这里先按宿主真实路径
     * 查找（如 `/storage/emulated/0/...`），命中即用；否则经 [FileAccessProvider] 把容器路径（`~/workspace/...`、
     * `/etc/...`）映射为宿主真实文件——本地模式直接落到真实文件（相对子资源可正常加载），远程模式下载到临时文件
     * （仅页面本身可加载，相对子资源会失效）。解析失败时回退为原路径的 `file://`，交由 WebView 报错。
     */
    private fun resolveLocalFileUrl(input: String, token: BrowserWorkspaceToken): String {
        requireWorkspace(token)
        val rawPath = if (input.startsWith("file://")) Uri.decode(input.removePrefix("file://")) else input
        if (rawPath.isBlank()) return input
        val expanded = pathHomeResolver.expandHome(rawPath)
        if (expanded.startsWith("/")) {
            val direct = File(expanded)
            if (direct.exists()) return Uri.fromFile(direct).toString()
        }
        val host = try {
            val source = fileAccess.backendFor(rawPath)
            requireWorkspace(token)
            source.copyToLocal(rawPath)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "本地文件路径解析失败，按原路径加载: $rawPath", e)
            return Uri.fromFile(File(expanded)).toString()
        }
        return Uri.fromFile(host).toString()
    }

    private suspend fun loadInto(tab: TabHolder, finalUrl: String): String {
        val deferred = CompletableDeferred<Result<String>>()
        tab.loadDeferred = deferred
        tab.webView.loadUrl(finalUrl)
        return withTimeout(NAVIGATE_TIMEOUT_MS) { deferred.await() }.getOrThrow()
    }

    suspend fun evaluateJavaScript(script: String, tabId: String? = null): String? = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val callId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<String>()
        tab.pendingJsCalls[callId] = deferred

        // 彻底废除 eval，改用 async IIFE 包装并直接 await。
        // 单表达式自动补 return（支持 Promise 自动展开等待，且不受 CSP unsafe-eval 限制）；
        // 语句体（顶层含 ; / 换行或以语句关键字开头）原样放入函数体，值由脚本自行 return。
        val trimmed = script.trim()
        val body = if (isExpressionScript(trimmed)) {
            val expr = trimmed.trimEnd().removeSuffix(";").trimEnd()
            "return ($expr);"
        } else {
            trimmed
        }

        val wrapped = """
            (function(){
                var callId = ${jsStringLiteral(callId)};
                (async function(){
                    $body
                })().then(function(r){
                    var json;
                    try { json = JSON.stringify(r !== undefined ? r : null); } catch(e) { json = JSON.stringify(String(r)); }
                    __browserBridge__.resolve(callId, json);
                }).catch(function(e){
                    __browserBridge__.reject(callId, (e && e.message) ? e.message : String(e));
                });
            })();
        """.trimIndent()

        tab.webView.evaluateJavascript(wrapped) { }
        try {
            withTimeout(EVAL_TIMEOUT_MS) { deferred.await() }
        } catch (e: Exception) {
            tab.pendingJsCalls.remove(callId)
            throw e
        }
    }

    suspend fun clickElement(selector: String, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView

        // 步骤 1：先在 JS 层面解析元素、平滑滚动到视口中心并获取视口几何坐标
        val prepareScript = """
            $selectorHelper
            (function(sel){
                var el = __resolveSelector(sel);
                if(!el) return JSON.stringify({matched:false});
                try {
                    el.scrollIntoView({behavior:'instant',block:'center',inline:'center'});
                } catch(e){}
                var rect = el.getBoundingClientRect();
                var before = location.href;
                return JSON.stringify({
                    matched: true,
                    tag: el.tagName ? el.tagName.toLowerCase() : null,
                    text: (el.textContent || '').trim().substring(0, 100),
                    href: el.href || null,
                    x: rect.left + rect.width / 2,
                    y: rect.top + rect.height / 2,
                    w: rect.width,
                    h: rect.height,
                    beforeUrl: before
                });
            })(${jsStringLiteral(selector)})
        """.trimIndent()

        val prepJson = wv.evaluateJavascriptSync(prepareScript) ?: "{}"
        val prep = parseEvalResult(prepJson) as? JsonObject
        val matched = (prep?.get("matched") as? JsonPrimitive)?.content != "false"
        if (!matched) return@withContext """{"matched":false}"""

        val x = (prep?.get("x") as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
        val y = (prep?.get("y") as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
        val w = (prep?.get("w") as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
        val h = (prep?.get("h") as? JsonPrimitive)?.content?.toFloatOrNull() ?: 0f
        val beforeUrl = (prep?.get("beforeUrl") as? JsonPrimitive)?.content.orEmpty()
        val density = appContext.resources.displayMetrics.density

        // 步骤 2：若元素具有可见尺寸，使用 Android 原生 MotionEvent 模拟真实物理触摸（isTrusted: true）
        val nativeClicked = if (w > 0f && h > 0f) {
            val clickX = x * density
            val clickY = y * density
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, clickX, clickY, 0)
            val up = MotionEvent.obtain(downTime, downTime + 50, MotionEvent.ACTION_UP, clickX, clickY, 0)
            val downHandled = wv.dispatchTouchEvent(down)
            delay(50)
            val upHandled = wv.dispatchTouchEvent(up)
            down.recycle()
            up.recycle()
            downHandled || upHandled
        } else false

        // 步骤 3：若物理点击未生效或元素尺寸为 0，回退到 JS dispatchEvent
        if (!nativeClicked) {
            val fallbackScript = """
                $selectorHelper
                (function(sel){
                    var el = __resolveSelector(sel);
                    if(!el) return;
                    var events = ['mouseover','mousedown','mouseup','click'];
                    for(var i=0;i<events.length;i++){
                        el.dispatchEvent(new MouseEvent(events[i],{
                            view: window, bubbles: true, cancelable: true, buttons: 1
                        }));
                    }
                })(${jsStringLiteral(selector)})
            """.trimIndent()
            wv.evaluateJavascriptSync(fallbackScript)
        }

        delay(SCREENSHOT_SETTLE_MS)
        var afterUrl = wv.url.orEmpty()
        if (afterUrl == beforeUrl) {
            val hrefAfterClick = currentHref(tab)
            if (hrefAfterClick.isNotEmpty() && hrefAfterClick != beforeUrl) {
                afterUrl = hrefAfterClick
            }
        }
        if (afterUrl.isNotEmpty() && afterUrl != beforeUrl && !awaitPageLoaded(tab)) {
            throw IllegalStateException("页面导航超时，目标页面尚未完成加载")
        }
        if (!waitForVisualState(wv, SCREENSHOT_VISUAL_TIMEOUT_MS)) {
            FileLogger.w(TAG, "Visual callback timed out after click (tab=${tab.id})")
        }
        val navigatedTo = if (afterUrl.isNotEmpty() && afterUrl != beforeUrl) afterUrl else null

        val tag = (prep?.get("tag") as? JsonPrimitive)?.content
        val text = (prep?.get("text") as? JsonPrimitive)?.content
        val href = (prep?.get("href") as? JsonPrimitive)?.content

        JsonObject(mapOf(
            "matched" to JsonPrimitive(true),
            "tag" to (tag?.let { JsonPrimitive(it) } ?: JsonNull),
            "text" to (text?.let { JsonPrimitive(it) } ?: JsonNull),
            "href" to (href?.let { JsonPrimitive(it) } ?: JsonNull),
            "navigatedTo" to (navigatedTo?.let { JsonPrimitive(it) } ?: JsonNull)
        )).toString()
    }

    suspend fun fillElement(selector: String, value: String, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = """
            $selectorHelper
            (function(sel, val){
                var el = __resolveSelector(sel);
                if(!el) return JSON.stringify({matched:false});
                if(el.tagName === 'SELECT'){
                    var opt = null;
                    for(var i=0;i<el.options.length;i++){
                        var o = el.options[i];
                        if(o.value === val || (o.textContent||'').trim() === val){ opt = o; break; }
                    }
                    if(!opt) return JSON.stringify({matched:false, reason:'option-not-found'});
                    el.value = opt.value;
                    el.dispatchEvent(new Event('input', {bubbles:true}));
                    el.dispatchEvent(new Event('change', {bubbles:true}));
                    return JSON.stringify({matched:true, tag:'select', value:el.value});
                }
                var setter = Object.getOwnPropertyDescriptor(
                    window.HTMLInputElement.prototype, 'value'
                ) && Object.getOwnPropertyDescriptor(
                    window.HTMLInputElement.prototype, 'value'
                ).set || (Object.getOwnPropertyDescriptor(
                    window.HTMLTextAreaElement.prototype, 'value'
                ) && Object.getOwnPropertyDescriptor(
                    window.HTMLTextAreaElement.prototype, 'value'
                ).set);
                if(setter){ setter.call(el, val); }
                else { el.value = val; }
                if(el._valueTracker){ el._valueTracker.setValue(''); }
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
                return JSON.stringify({
                    matched: true,
                    tag: el.tagName ? el.tagName.toLowerCase() : null,
                    type: el.type || null,
                    value: el.value
                });
            })(${jsStringLiteral(selector)}, ${jsStringLiteral(value)})
        """.trimIndent()
        tab.webView.evaluateJavascriptSync(js) ?: "{}"
    }

    suspend fun selectOption(selector: String, value: String, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = """
            $selectorHelper
            (function(sel, val){
                var el = __resolveSelector(sel);
                if(!el) return JSON.stringify({matched:false, reason:'not-found'});
                if(el.tagName !== 'SELECT') return JSON.stringify({matched:false, reason:'not-select'});
                var opt = null;
                for(var i=0;i<el.options.length;i++){
                    var o = el.options[i];
                    if(o.value === val || (o.textContent||'').trim() === val){ opt = o; break; }
                }
                if(!opt) return JSON.stringify({matched:false, reason:'option-not-found'});
                el.value = opt.value;
                el.dispatchEvent(new Event('input', {bubbles:true}));
                el.dispatchEvent(new Event('change', {bubbles:true}));
                return JSON.stringify({
                    matched: true,
                    tag: 'select',
                    value: el.value,
                    text: (opt.textContent||'').trim()
                });
            })(${jsStringLiteral(selector)}, ${jsStringLiteral(value)})
        """.trimIndent()
        tab.webView.evaluateJavascriptSync(js) ?: "{}"
    }

    fun pendingDialogInfo(tabId: String? = null): BrowserDialog? = findTab(tabId ?: activeTabId)?.pendingDialog

    /**
     * AI 侧处理挂起的对话框。面板可见时一律交给用户在界面上处理，
     * 避免 AI 把用户正要点的对话框抢先关掉。
     */
    suspend fun resolveDialog(accept: Boolean, text: String?, tabId: String? = null): String {
        if (containerView != null) return """{"handled":false,"reason":"awaiting-ui"}"""
        return doResolveDialog(accept, text, tabId)
    }

    /** 界面侧处理对话框（用户点击按钮时调用）。 */
    suspend fun resolveDialogFromUi(accept: Boolean, text: String?, tabId: String, dialog: BrowserDialog): String =
        doResolveDialog(accept, text, tabId, expectedDialog = dialog)

    private suspend fun doResolveDialog(
        accept: Boolean,
        text: String?,
        tabId: String?,
        expectedDialog: BrowserDialog? = null
    ): String = withContext(Dispatchers.Main) {
        val tab = findTab(tabId ?: activeTabId)
        val result = tab?.pendingDialogResult
        val dialog = tab?.pendingDialog
        if (result == null || dialog == null || (expectedDialog != null && dialog !== expectedDialog)) {
            return@withContext """{"handled":false,"reason":"no-dialog"}"""
        }
        tab.dialogTimeout?.let { mainHandler.removeCallbacks(it) }
        tab.dialogTimeout = null
        tab.pendingDialogResult = null
        tab.pendingDialog = null
        try {
            if (accept) {
                if (dialog.type == "prompt" && result is JsPromptResult) {
                    result.confirm(text ?: dialog.defaultValue ?: "")
                } else {
                    result.confirm()
                }
            } else {
                result.cancel()
            }
        } catch (e: Exception) {
            FileLogger.e(TAG, "resolveDialog failed", e)
        }
        publishState()
        """{"handled":true,"type":"${dialog.type}","accepted":$accept}"""
    }

    suspend fun getConsoleLogs(level: String?, clear: Boolean, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val filtered = if (level.isNullOrBlank()) tab.consoleLogs.toList()
        else tab.consoleLogs.filter { it.level.equals(level, ignoreCase = true) }
        val logs = filtered.joinToString(",") { e ->
            JsonObject(mapOf(
                "level" to JsonPrimitive(e.level),
                "message" to JsonPrimitive(e.message),
                "line" to JsonPrimitive(e.line),
                "source" to JsonPrimitive(e.source)
            )).toString()
        }
        if (clear) tab.consoleLogs.clear()
        """{"count":${filtered.size},"logs":[$logs]}"""
    }

    suspend fun hoverElement(selector: String, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = """
            $selectorHelper
            (function(sel){
                var el = __resolveSelector(sel);
                if(!el) return JSON.stringify({matched:false});
                var events = ['mouseenter','mouseover','mousemove'];
                for(var i=0;i<events.length;i++){
                    el.dispatchEvent(new MouseEvent(events[i],{
                        view: window, bubbles: true, cancelable: true
                    }));
                }
                return JSON.stringify({
                    matched: true,
                    tag: el.tagName ? el.tagName.toLowerCase() : null,
                    text: (el.textContent || '').trim().substring(0, 100)
                });
            })(${jsStringLiteral(selector)})
        """.trimIndent()
        val result = tab.webView.evaluateJavascriptSync(js)
        result ?: "{}"
    }

    suspend fun pressKey(key: String, tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = """
            (function(key){
                var keyMap = {
                    'Enter': {key:'Enter',code:'Enter',keyCode:13},
                    'Escape': {key:'Escape',code:'Escape',keyCode:27},
                    'Tab': {key:'Tab',code:'Tab',keyCode:9},
                    'ArrowUp': {key:'ArrowUp',code:'ArrowUp',keyCode:38},
                    'ArrowDown': {key:'ArrowDown',code:'ArrowDown',keyCode:40},
                    'ArrowLeft': {key:'ArrowLeft',code:'ArrowLeft',keyCode:37},
                    'ArrowRight': {key:'ArrowRight',code:'ArrowRight',keyCode:39},
                    'Backspace': {key:'Backspace',code:'Backspace',keyCode:8},
                    'Delete': {key:'Delete',code:'Delete',keyCode:46},
                    ' ': {key:' ',code:'Space',keyCode:32}
                };
                var k = keyMap[key] || {key:key,code:key,keyCode:key.charCodeAt(0)};
                var target = document.activeElement || document.body;
                ['keydown','keypress','keyup'].forEach(function(type){
                    target.dispatchEvent(new KeyboardEvent(type, {
                        key: k.key, code: k.code, keyCode: k.keyCode,
                        bubbles: true, cancelable: true
                    }));
                });
                return true;
            })(${jsStringLiteral(key)})
        """.trimIndent()
        val result = tab.webView.evaluateJavascriptSync(js)
        result == "true"
    }

    suspend fun getText(selector: String? = null, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView

        // 异步渲染沉淀等待：若页面仍处于加载态，等待最多 2000ms
        if (tab.loading) {
            val deadline = System.currentTimeMillis() + 2_000L
            while (tab.loading && System.currentTimeMillis() < deadline) {
                delay(100)
            }
        }

        val js = if (selector != null) {
            """
            $selectorHelper
            (function(){
                var el=__resolveSelector(${jsStringLiteral(selector)});
                if(!el) return '';
                var t=el.innerText;
                if(t&&t.trim())return t;
                var clone=el.cloneNode(true);
                var junk=clone.querySelectorAll('script,style,noscript,template');
                for(var i=0;i<junk.length;i++){junk[i].parentNode.removeChild(junk[i]);}
                return clone.textContent||'';
            })()
            """.trimIndent()
        } else {
            "(function(){return document.body?document.body.innerText:''})()"
        }

        var result = wv.evaluateJavascriptSync(js)
        var text = unescapeJsString(result).trim()

        // 若正文为空且页面可能在异步挂载中，等待最多 1000ms 沉淀
        if (text.isEmpty() && selector == null) {
            val deadline = System.currentTimeMillis() + 1_000L
            while (text.isEmpty() && System.currentTimeMillis() < deadline) {
                delay(150)
                result = wv.evaluateJavascriptSync(js)
                text = unescapeJsString(result).trim()
            }
        }

        text
    }

    suspend fun getHtml(selector: String? = null, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView

        // 异步渲染沉淀等待：若页面仍处于加载态，等待最多 2000ms
        if (tab.loading) {
            val deadline = System.currentTimeMillis() + 2_000L
            while (tab.loading && System.currentTimeMillis() < deadline) {
                delay(100)
            }
        }

        val js = if (selector != null) {
            "$selectorHelper\n(function(){var el=__resolveSelector(${jsStringLiteral(selector)});return el?el.outerHTML:''})()"
        } else {
            "(function(){return document.documentElement?document.documentElement.outerHTML:''})()"
        }
        val result = wv.evaluateJavascriptSync(js)
        val raw = unescapeJsString(result)
        if (raw.length > MAX_CONTENT_CHARS) raw.take(MAX_CONTENT_CHARS) + "\n\n[网页内容超长，已截断]" else raw
    }

    suspend fun getBackbone(maxDepth: Int = 15, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = """
            (function(maxDepth, maxNodes){
                var SKIP = {SCRIPT:1, STYLE:1, NOSCRIPT:1, TEMPLATE:1, LINK:1, META:1, HEAD:1};
                var ROLE_BY_TAG = {
                    A:'link', BUTTON:'button', TEXTAREA:'textbox', SELECT:'combobox', OPTION:'option',
                    IMG:'img', H1:'heading', H2:'heading', H3:'heading', H4:'heading', H5:'heading', H6:'heading',
                    UL:'list', OL:'list', LI:'listitem', DL:'list', DT:'term', DD:'definition',
                    TABLE:'table', TR:'row', TD:'cell', TH:'columnheader',
                    THEAD:'rowgroup', TBODY:'rowgroup', TFOOT:'rowgroup',
                    NAV:'navigation', HEADER:'banner', FOOTER:'contentinfo', ASIDE:'complementary',
                    MAIN:'main', FORM:'form', ARTICLE:'article', SECTION:'generic', DIALOG:'dialog',
                    SUMMARY:'button', DETAILS:'group', FIGURE:'figure', FIGCAPTION:'caption',
                    PROGRESS:'progressbar', P:'paragraph', BLOCKQUOTE:'blockquote',
                    PRE:'code', CODE:'code', HR:'separator', IFRAME:'iframe',
                    VIDEO:'video', AUDIO:'audio', OUTPUT:'status', TIME:'time'
                };
                var INPUT_ROLE = {
                    text:'textbox', search:'searchbox', email:'textbox', tel:'textbox', url:'textbox',
                    password:'textbox', number:'spinbutton', checkbox:'checkbox', radio:'radio',
                    range:'slider', button:'button', submit:'button', reset:'button', file:'button', color:'button'
                };
                var CONTENT_NAME = {
                    link:1, button:1, heading:1, cell:1, columnheader:1, rowheader:1, listitem:1,
                    paragraph:1, menuitem:1, tab:1, option:1, term:1, definition:1, caption:1
                };
                var INTERACTIVE = {
                    link:1, button:1, textbox:1, searchbox:1, checkbox:1, radio:1, combobox:1,
                    slider:1, spinbutton:1, menuitem:1, tab:1, option:1, switch:1
                };
                var refs = {};
                var refCount = 0;
                var count = 0;
                var budgetHit = false;

                function norm(s){ return (s || '').replace(/\s+/g, ' ').trim(); }
                function roleOf(el){
                    var explicit = el.getAttribute('role');
                    if (explicit) { var r = explicit.trim().split(/\s+/)[0]; if (r) return r; }
                    var tag = el.tagName;
                    if (tag === 'INPUT') return INPUT_ROLE[(el.type || 'text').toLowerCase()] || 'textbox';
                    return ROLE_BY_TAG[tag] || 'generic';
                }
                function isVisible(el){
                    if (el.hidden) return false;
                    if (el.getAttribute('aria-hidden') === 'true') return false;
                    if (el.style && (el.style.display === 'none' || el.style.visibility === 'hidden')) return false;
                    if (typeof el.checkVisibility === 'function') {
                        try { return el.checkVisibility({ checkVisibilityCSS: true, checkOpacity: false }); } catch (e) {}
                    }
                    var cs = getComputedStyle(el);
                    return cs.display !== 'none' && cs.visibility !== 'hidden';
                }
                function accessibleName(el, role){
                    var lb = el.getAttribute('aria-labelledby');
                    if (lb) {
                        var parts = [];
                        lb.trim().split(/\s+/).forEach(function(id){
                            var r = document.getElementById(id);
                            if (r) parts.push(r.textContent || '');
                        });
                        var byLabel = norm(parts.join(' '));
                        if (byLabel) return byLabel;
                    }
                    var al = el.getAttribute('aria-label');
                    if (al && norm(al)) return norm(al);
                    var tag = el.tagName;
                    if (tag === 'IMG') { var alt = el.getAttribute('alt'); if (alt && norm(alt)) return norm(alt); }
                    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') {
                        var ph = el.getAttribute('placeholder');
                        if (ph && norm(ph)) return norm(ph);
                        if (el.id) {
                            var lab = document.querySelector('label[for="' + el.id + '"]');
                            if (lab && norm(lab.textContent)) return norm(lab.textContent);
                        }
                        if (el.value != null && norm(String(el.value))) return norm(String(el.value));
                    }
                    if (CONTENT_NAME[role]) { var t = norm(el.textContent); if (t) return t; }
                    var ti = el.getAttribute('title');
                    if (ti && norm(ti)) return norm(ti);
                    if (el.childElementCount === 0) { var own = norm(el.textContent); if (own) return own; }
                    return '';
                }
                function walk(el, depth){
                    if (!el || !el.tagName) return [];
                    var tag = el.tagName;
                    if (SKIP[tag]) return [];
                    if (!isVisible(el)) return [];
                    var role = roleOf(el);
                    if (depth > maxDepth) {
                        return [{ role: role, truncated: true, childCount: el.children.length }];
                    }
                    if (count >= maxNodes) { budgetHit = true; return []; }
                    var name = accessibleName(el, role);
                    var kids = [];
                    for (var i = 0; i < el.children.length; i++) {
                        var sub = walk(el.children[i], depth + 1);
                        for (var k = 0; k < sub.length; k++) kids.push(sub[k]);
                    }
                    if (role === 'generic' && !name) return kids;
                    count++;
                    var node = { role: role };
                    if (name) node.name = name.substring(0, 200);
                    if (role === 'generic' && el.childElementCount === 0) node.role = 'text';
                    if (role === 'heading') { var lv = parseInt(tag.charAt(1), 10); if (lv) node.level = lv; }
                    if (INTERACTIVE[role]) {
                        refCount++;
                        var ref = 'e' + refCount;
                        refs[ref] = el;
                        node.ref = ref;
                    }
                    if (el.getAttribute) {
                        var href = el.getAttribute('href');
                        if (href && (role === 'link' || role === 'menuitem' || role === 'tab')) node.url = href;
                    }
                    if ((tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT')
                        && el.value != null && String(el.value)) node.value = String(el.value).substring(0, 200);
                    if (tag === 'INPUT' && (el.type === 'checkbox' || el.type === 'radio')) node.checked = !!el.checked;
                    else if (el.getAttribute('aria-checked')) node.checked = el.getAttribute('aria-checked') === 'true';
                    if (el.getAttribute('aria-expanded')) node.expanded = el.getAttribute('aria-expanded') === 'true';
                    if (el.disabled || el.getAttribute('aria-disabled') === 'true') node.disabled = true;
                    if (kids.length) node.children = kids;
                    return [node];
                }
                window.__bicodeRefs = refs;
                var out = { role: 'document' };
                var top = walk(document.body, 0);
                if (top.length) out.children = top;
                if (budgetHit) out.budgetExceeded = true;
                return JSON.stringify(out);
            })($maxDepth, $MAX_BACKBONE_NODES)
        """.trimIndent()
        val result = tab.webView.evaluateJavascriptSync(js)
        unescapeJsString(result)
    }

    suspend fun wait(condition: String, timeoutMs: Long = 10_000, tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        when {
            condition == "domStable" -> waitForDomStable(tab, timeoutMs)
            condition.startsWith("text=") -> {
                val text = condition.substring(5)
                waitForCondition(tab, "var els=document.querySelectorAll('*');for(var i=0;i<els.length;i++){if(els[i].textContent.trim()===${jsStringLiteral(text)})return true;}return false;", timeoutMs)
            }
            condition.startsWith("text*=") -> {
                val text = condition.substring(6)
                waitForCondition(tab, "return document.body&&document.body.innerText.includes(${jsStringLiteral(text)});", timeoutMs)
            }
            condition.startsWith("selector=") -> {
                val sel = condition.substring(9)
                waitForCondition(tab, "$selectorHelper\nreturn !!__resolveSelector(${jsStringLiteral(sel)});", timeoutMs)
            }
            else -> {
                waitForCondition(tab, "$selectorHelper\nreturn !!__resolveSelector(${jsStringLiteral(condition)});", timeoutMs)
            }
        }
    }

    private suspend fun waitForCondition(tab: TabHolder, checkJs: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        val wrapped = "(function(){try{$checkJs}catch(e){return false}})()"
        while (System.currentTimeMillis() < deadline) {
            val result = tab.webView.evaluateJavascriptSync(wrapped)
            if (result == "true") return true
            delay(WAIT_POLL_INTERVAL_MS)
        }
        return false
    }

    private suspend fun waitForDomStable(tab: TabHolder, timeoutMs: Long = 5_000): Boolean {
        val sigJs = "(function(){var b=document.body||document.documentElement;" +
            "return b?b.getElementsByTagName('*').length+':'+b.innerHTML.length:'0:0'})()"
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = ""
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val sig = tab.webView.evaluateJavascriptSync(sigJs)?.trim('"') ?: ""
            val now = System.currentTimeMillis()
            if (sig.isNotEmpty() && sig == last) {
                if (stableSince == 0L) stableSince = now
                if (now - stableSince >= DOM_STABLE_QUIET_MS) return true
            } else {
                last = sig
                stableSince = 0L
            }
            delay(DOM_STABLE_POLL_MS)
        }
        return false
    }

    suspend fun scroll(selector: String? = null, x: Int? = null, y: Int? = null, tabId: String? = null): String =
        withContext(Dispatchers.Main) {
            val tab = resolveTab(tabId)
            val beforeJs = "(function(){return JSON.stringify({y:window.scrollY||0,x:window.scrollX||0})})()"
            val beforeResult = tab.webView.evaluateJavascriptSync(beforeJs)
            val before = unescapeJsString(beforeResult)

            val actionJs = when {
                selector != null -> """
                    $selectorHelper
                    (function(){var el=__resolveSelector(${jsStringLiteral(selector)});
                    if(!el) return false;
                    el.scrollIntoView({behavior:'smooth',block:'center'});
                    return true;})()
                """.trimIndent()
                x != null || y != null -> "(function(){window.scrollBy(${x ?: 0}, ${y ?: 0});return true;})()"
                else -> "(function(){window.scrollTo(0,document.body?document.body.scrollHeight:0);return true;})()"
            }
            tab.webView.evaluateJavascriptSync(actionJs)

            delay(300)
            val afterJs = "(function(){return JSON.stringify({y:window.scrollY||0,x:window.scrollX||0,atTop:(window.scrollY||0)===0,atBottom:(window.innerHeight+(window.scrollY||0))>=(document.body?document.body.scrollHeight:0)})})()"
            val afterResult = tab.webView.evaluateJavascriptSync(afterJs)
            val after = unescapeJsString(afterResult)

            """{"from":$before,"to":$after}"""
        }

    suspend fun screenshot(tabId: String? = null): AgentImage? = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView

        // 导航进行中 WebView 显示的仍是上一个页面，此时绘制会截到旧画面，先等加载结束
        if (!awaitPageLoaded(tab)) {
            FileLogger.w(TAG, "Screenshot skipped: page load did not finish (tab=${tab.id})")
            return@withContext null
        }

        // 离屏兜底尺寸：若未被系统布局过（w/h <= 0），手动测量布局
        if (wv.width <= 0 || wv.height <= 0) {
            val density = appContext.resources.displayMetrics.density
            val width = (HEADLESS_WIDTH_DP * density).toInt().coerceAtLeast(1)
            val height = (HEADLESS_HEIGHT_DP * density).toInt().coerceAtLeast(1)
            wv.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            wv.layout(0, 0, width, height)
        }
        if (wv.width <= 0 || wv.height <= 0) return@withContext null
        if (!wv.isAttachedToWindow) {
            FileLogger.w(TAG, "Capturing detached WebView (tab=${tab.id})")
        }

        val bitmap = Bitmap.createBitmap(wv.width, wv.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        // 关键：WebView 处于硬件层时，software Canvas 回读不到 GPU 帧缓冲——离屏未挂载、或挂载到窗口（打开过浏览器面板）都会白屏；
        // 因此截图期间一律临时切为 LAYER_TYPE_SOFTWARE 遍历 display list 真实绘制到 Bitmap，画完还原。
        val oldLayerType = wv.layerType
        try {
            wv.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            wv.invalidate()
            if (!waitForVisualState(wv, SCREENSHOT_VISUAL_TIMEOUT_MS)) {
                FileLogger.w(TAG, "Screenshot visual callback timed out; drawing current WebView state (tab=${tab.id})")
            }
            wv.draw(canvas)
        } finally {
            wv.setLayerType(oldLayerType, null)
        }

        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_QUALITY, baos)
        bitmap.recycle()
        AgentImage(mimeType = "image/jpeg", base64Data = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP))
    }

    /** 页面仍在加载时等待其结束：导航过程中 WebView 呈现的还是上一个页面，直接绘制会截到旧内容。 */
    private suspend fun awaitPageLoaded(tab: TabHolder, timeoutMs: Long = SCREENSHOT_LOAD_TIMEOUT_MS): Boolean {
        delay(SCREENSHOT_SETTLE_MS)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (tab.loading && System.currentTimeMillis() < deadline) {
            delay(GO_POLL_MS)
        }
        return !tab.loading
    }

    private suspend fun waitForVisualState(wv: WebView, timeoutMs: Long): Boolean {
        val deferred = CompletableDeferred<Unit>()
        wv.postVisualStateCallback(++visualStateRequestId, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                deferred.complete(Unit)
            }
        })
        return withTimeoutOrNull(timeoutMs) {
            deferred.await()
            true
        } ?: false
    }

    suspend fun screenshotIfVisible(tabId: String? = null): AgentImage? =
        if (isVisible(tabId)) screenshot(tabId) else null

    suspend fun getViewportInfo(tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = "(function(){return JSON.stringify({w:window.innerWidth,h:window.innerHeight,dpr:window.devicePixelRatio||1,scrollY:window.scrollY||0,scrollHeight:document.body?document.body.scrollHeight:0})})()"
        unescapeJsString(tab.webView.evaluateJavascriptSync(js))
    }

    suspend fun goBack(tabId: String? = null): Boolean =
        navigateHistory(tabId, { it.canGoBack() }) { it.goBack() }

    suspend fun goForward(tabId: String? = null): Boolean =
        navigateHistory(tabId, { it.canGoForward() }) { it.goForward() }

    private suspend fun navigateHistory(
        tabId: String?,
        canGo: (WebView) -> Boolean,
        action: (WebView) -> Unit
    ): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView
        if (!canGo(wv)) return@withContext false
        val before = wv.url.orEmpty()
        val deferred = CompletableDeferred<Result<String>>()
        tab.loadDeferred = deferred
        action(wv)

        val urlDeadline = System.currentTimeMillis() + GO_URL_TIMEOUT_MS
        var after = before
        while (after == before && System.currentTimeMillis() < urlDeadline) {
            delay(GO_POLL_MS)
            after = wv.url.orEmpty()
        }
        if (after == before) {
            val href = currentHref(tab)
            if (href.isNotEmpty() && href != before) after = href
        }
        if (after == before) {
            if (tab.loadDeferred === deferred) tab.loadDeferred = null
            return@withContext false
        }
        if (tab.loading) {
            try {
                withTimeout(GO_LOAD_TIMEOUT_MS) { deferred.await() }
            } catch (_: TimeoutCancellationException) {
                // 同文档导航不会触发 onPageFinished，超时后直接继续
            }
        }
        if (tab.loadDeferred === deferred) tab.loadDeferred = null
        syncTitle(tab)
        true
    }

    private suspend fun currentHref(tab: TabHolder): String {
        return unescapeJsString(tab.webView.evaluateJavascriptSync("(function(){return location.href})()"))
    }

    private suspend fun syncTitle(tab: TabHolder) {
        val raw = tab.webView.evaluateJavascriptSync("(function(){return document.title})()")
        val title = raw?.trim()?.trim('"') ?: ""
        tab.title = title
        publishState()
    }

    suspend fun reload(tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        // 渲染进程退出后重建的新 WebView 没有历史记录，reload() 为空操作，需按原 URL 重新加载。
        if (tab.webView.url.isNullOrBlank() && tab.url.isNotBlank()) {
            return@withContext loadInto(tab, tab.url)
        }
        val deferred = CompletableDeferred<Result<String>>()
        tab.loadDeferred = deferred
        tab.webView.reload()
        withTimeout(NAVIGATE_TIMEOUT_MS) { deferred.await() }.getOrThrow()
    }

    fun getUrl(tabId: String? = null): String = findTab(tabId ?: activeTabId)?.url ?: _state.value.url
    fun getTitle(tabId: String? = null): String = findTab(tabId ?: activeTabId)?.title ?: _state.value.title

    fun parseEvalResult(raw: String?): JsonElement {
        if (raw.isNullOrBlank()) return JsonNull
        return try {
            val element = Json.parseToJsonElement(raw)
            if (element is JsonPrimitive && element.isString) {
                try { Json.parseToJsonElement(element.content) } catch (e: Exception) { element }
            } else {
                element
            }
        } catch (e: Exception) {
            JsonPrimitive(raw)
        }
    }

    private suspend fun WebView.evaluateJavascriptSync(script: String): String? {
        val deferred = CompletableDeferred<String?>()
        evaluateJavascript(script) { result -> deferred.complete(result) }
        return withTimeout(JS_CALLBACK_TIMEOUT_MS) { deferred.await() }
    }

    /**
     * 判断脚本是否为单个表达式（可直接 `return (script)` 取值）。
     * 仅看顶层（括号/花括号深度 0）是否出现 `;` 或换行——IIFE 内部语句的 `;` 不受影响。
     */
    private fun isExpressionScript(script: String): Boolean {
        val s = script.trimEnd().removeSuffix(";").trimEnd()
        if (s.isEmpty()) return false
        val statementStarts = listOf(
            "return", "var", "let", "const", "if", "for", "while", "function",
            "switch", "throw", "try", "do", "class", "import", "export"
        )
        if (statementStarts.any { s == it || s.startsWith("$it ") || s.startsWith("$it(") || s.startsWith("$it{") }) return false
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                quote != null -> {
                    if (c == '\\') i++ else if (c == quote) quote = null
                }
                c == '\'' || c == '"' || c == '`' -> quote = c
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                c == ';' && depth == 0 -> return false
                c == '\n' && depth == 0 -> return false
            }
            i++
        }
        return true
    }

    private fun jsStringLiteral(s: String): String {
        val sb = StringBuilder("'")
        for (c in s) {
            when (c) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        sb.append("'")
        return sb.toString()
    }

    private fun unescapeJsString(s: String?): String {
        if (s.isNullOrBlank()) return ""
        var result = s.trim()
        if (result.startsWith("\"") && result.endsWith("\"")) {
            result = result.substring(1, result.length - 1)
        }
        return result
            .replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t")
            .replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
    }
}
