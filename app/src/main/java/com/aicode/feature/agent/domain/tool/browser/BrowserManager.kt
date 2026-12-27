package com.aicode.feature.agent.domain.tool.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JsPromptResult
import android.webkit.WebView
import android.widget.FrameLayout
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.model.AgentImage
import com.aicode.core.workspace.FileAccessProvider
import com.aicode.core.workspace.model.BrowserWorkspaceState
import com.aicode.core.workspace.model.BrowserWorkspaceToken
import com.aicode.core.workspace.model.StaleBrowserWorkspaceException
import com.aicode.feature.execution.domain.PathHomeResolver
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
import javax.inject.Inject
import javax.inject.Singleton
import dagger.hilt.android.qualifiers.ApplicationContext

data class BrowserTabState(
    val id: String,
    val url: String = "",
    val title: String = "",
    val loading: Boolean = false,
    val error: String? = null,
    val errorIsSsl: Boolean = false,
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
    /** 面板可见时等待用户确认的 SSL 证书警告。 */
    val sslWarning: BrowserSslWarning? = null,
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

/** 等待用户确认的 SSL 证书警告。 */
data class BrowserSslWarning(
    val host: String,
    val reason: String,
    val issuedTo: String = "",
    val issuedBy: String = "",
    val validFrom: String = "",
    val validTo: String = ""
)

data class BrowserConsoleEntry(
    val level: String,
    val message: String,
    val line: Int,
    val source: String
)

@Singleton
class BrowserManager @Inject constructor(
    @param:ApplicationContext internal val appContext: Context,
    private val fileAccess: FileAccessProvider,
    private val pathHomeResolver: PathHomeResolver,
    internal val workspace: BrowserWorkspaceState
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
        private const val JS_CALLBACK_TIMEOUT_MS = 10_000L
        private const val MAX_CONTENT_CHARS = 100_000
        private const val MAX_BACKBONE_NODES = 600
        private const val DOM_STABLE_QUIET_MS = 500L
        private const val DOM_STABLE_POLL_MS = 200L
        private const val GO_URL_TIMEOUT_MS = 3_000L
        private const val GO_POLL_MS = 100L
        private const val GO_LOAD_TIMEOUT_MS = 10_000L

        /** 地址栏输入不像网址时，作为关键词交给该搜索引擎（Bing）。 */
        private const val SEARCH_ENGINE_URL = "https://www.bing.com/search?q="
    }

    internal val mainHandler = Handler(Looper.getMainLooper())
    internal val tabs = mutableListOf<TabHolder>()
    /** 本次浏览会话中用户勾选「不再询问」而直接放行的 SSL 主机。 */
    internal val sessionAllowedSslHosts = mutableSetOf<String>()
    internal var needsBlankTab = false
    internal var renderedToken = workspace.token.value
    internal var activeTabId: String = ""
    internal var tabSeq = 1
    internal var containerView: FrameLayout? = null
    internal var hiddenHost: ViewGroup? = null
    internal var appForeground: Boolean = true
    internal var activeAutomationCount: Int = 0
    internal var pendingOffscreenPause: Runnable? = null
    private var visualStateRequestId = 0L

    /** App 外观是否为深色，由 UI 层通过 [setAppDarkTheme] 推送。 */
    internal var appDarkTheme: Boolean = false

    /** 手动覆盖：null 表示跟随 App 外观，true/false 为用户在浏览器内的显式选择。 */
    internal var nightModeOverride: Boolean? = null

    internal val prefs by lazy {
        appContext.getSharedPreferences("browser_settings", Context.MODE_PRIVATE)
    }
    internal var currentUaPreset: BrowserUserAgentPreset = BrowserUserAgentPreset.DEFAULT
    internal var currentCustomUa: String = ""
    internal var defaultSystemUserAgent: String = ""

    internal var erudaScriptCache: String? = null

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

    internal fun currentWorkspaceToken(): BrowserWorkspaceToken =
        workspace.token.value ?: throw StaleBrowserWorkspaceException()

    internal fun publishState() {
        val active = findTab(activeTabId)
        // 只有面板可见且确实存在未处理的对话框时才交给界面展示；离屏时由 AI 的 dialog action 兜底
        val uiDialog = if (containerView != null && active?.pendingDialogResult != null) active.pendingDialog else null
        val uiSslWarning = if (containerView != null) active?.pendingSslWarning else null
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
                sslWarning = uiSslWarning,
                workspaceToken = renderedToken
            )
        }
    }

    // ================= 门面委托 =================

    fun resolveCurrentUserAgent(): String = resolveUserAgent()

    suspend fun setUserAgent(
        preset: BrowserUserAgentPreset,
        customUa: String? = null,
        reloadCurrent: Boolean = true
    ) = applyUserAgent(preset, customUa, reloadCurrent)

    fun setAppDarkTheme(dark: Boolean) = updateAppDarkTheme(dark)

    fun toggleNightMode() = toggleNightModeOverride()

    suspend fun toggleDevTools(tabId: String? = null): Boolean = toggleDevToolsForTab(tabId)

    fun setAppForeground(foreground: Boolean) = updateAppForeground(foreground)

    fun attachHiddenHost(host: ViewGroup) = bindHiddenHost(host)

    fun detachHiddenHost() = unbindHiddenHost()

    fun attachContainerView(container: FrameLayout) = bindContainerView(container)

    fun detachContainerView(container: FrameLayout) = unbindContainerView(container)

    fun isVisible(tabId: String? = null): Boolean = isVisibleTab(tabId)

    suspend fun newTab(url: String? = null): String = openTab(url)

    suspend fun closeTab(tabId: String): Boolean = removeTab(tabId)

    suspend fun selectTab(tabId: String): Boolean = activateTab(tabId)

    fun listTabs(): List<BrowserTabState> = _state.value.tabs

    suspend fun getActiveTabId(): String = currentActiveTabId()

    /** 用户确认忽略当前标签页的 SSL 证书错误并继续加载；rememberHost 为 true 时本次会话内不再询问该主机。 */
    suspend fun proceedSslError(tabId: String? = null, rememberHost: Boolean = false): Boolean =
        proceedSslErrorInternal(tabId, rememberHost)

    /** 用户取消 SSL 证书警告，阻止本次加载。 */
    suspend fun cancelSslError(tabId: String? = null): Boolean = cancelSslErrorInternal(tabId)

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
                // 无协议头：优先 https，连接失败再回退 http（部分站点未配置 SSL）；
                // 证书错误不降级到明文 http，由证书警告弹窗处理。
                try {
                    loadInto(tab, "https://$target")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BrowserSslException) {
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
        beginNavigation(tab, finalUrl)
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

        val wrapped = evaluateCallScript(callId, body)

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
        val prepareScript = clickPrepareScript(selector)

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
            val fallbackScript = clickFallbackScript(selector)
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
        val js = fillScript(selector, value)
        tab.webView.evaluateJavascriptSync(js) ?: "{}"
    }

    suspend fun selectOption(selector: String, value: String, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = selectOptionScript(selector, value)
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
        val js = hoverScript(selector)
        val result = tab.webView.evaluateJavascriptSync(js)
        result ?: "{}"
    }

    suspend fun pressKey(key: String, tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = pressKeyScript(key)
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

        val js = if (selector != null) getTextBySelectorScript(selector) else BODY_TEXT_SCRIPT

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

        val js = if (selector != null) getHtmlBySelectorScript(selector) else DOCUMENT_HTML_SCRIPT
        val result = wv.evaluateJavascriptSync(js)
        val raw = unescapeJsString(result)
        if (raw.length > MAX_CONTENT_CHARS) raw.take(MAX_CONTENT_CHARS) + "\n\n[网页内容超长，已截断]" else raw
    }

    suspend fun getBackbone(maxDepth: Int = 15, tabId: String? = null): String = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val js = backboneScript(maxDepth, MAX_BACKBONE_NODES)
        val result = tab.webView.evaluateJavascriptSync(js)
        unescapeJsString(result)
    }

    suspend fun wait(condition: String, timeoutMs: Long = 10_000, tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        when {
            condition == "domStable" -> waitForDomStable(tab, timeoutMs)
            condition.startsWith("text=") -> {
                val text = condition.substring(5)
                waitForCondition(tab, waitTextScript(text), timeoutMs)
            }
            condition.startsWith("text*=") -> {
                val text = condition.substring(6)
                waitForCondition(tab, waitTextContainsScript(text), timeoutMs)
            }
            condition.startsWith("selector=") -> {
                val sel = condition.substring(9)
                waitForCondition(tab, waitSelectorScript(sel), timeoutMs)
            }
            else -> {
                waitForCondition(tab, waitSelectorScript(condition), timeoutMs)
            }
        }
    }

    private suspend fun waitForCondition(tab: TabHolder, checkJs: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        val wrapped = conditionWrapperScript(checkJs)
        while (System.currentTimeMillis() < deadline) {
            val result = tab.webView.evaluateJavascriptSync(wrapped)
            if (result == "true") return true
            delay(WAIT_POLL_INTERVAL_MS)
        }
        return false
    }

    private suspend fun waitForDomStable(tab: TabHolder, timeoutMs: Long = 5_000): Boolean {
        val sigJs = DOM_STABLE_SIGNATURE_SCRIPT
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
            val beforeJs = SCROLL_POSITION_BEFORE_SCRIPT
            val beforeResult = tab.webView.evaluateJavascriptSync(beforeJs)
            val before = unescapeJsString(beforeResult)

            val actionJs = when {
                selector != null -> scrollToElementScript(selector)
                x != null || y != null -> scrollByScript(x, y)
                else -> SCROLL_TO_BOTTOM_SCRIPT
            }
            tab.webView.evaluateJavascriptSync(actionJs)

            delay(300)
            val afterJs = SCROLL_POSITION_AFTER_SCRIPT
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
        val js = VIEWPORT_INFO_SCRIPT
        unescapeJsString(tab.webView.evaluateJavascriptSync(js))
    }

    suspend fun goBack(tabId: String? = null): Boolean =
        navigateHistory(tabId, { it.canGoBack() }, { it.goBack() }, step = -1)

    suspend fun goForward(tabId: String? = null): Boolean =
        navigateHistory(tabId, { it.canGoForward() }, { it.goForward() }, step = 1)

    private suspend fun navigateHistory(
        tabId: String?,
        canGo: (WebView) -> Boolean,
        action: (WebView) -> Unit,
        step: Int
    ): Boolean = withContext(Dispatchers.Main) {
        val tab = resolveTab(tabId)
        val wv = tab.webView
        if (!canGo(wv)) return@withContext false
        val before = wv.url.orEmpty()
        val targetUrl = historyTargetUrl(wv, step).orEmpty().ifEmpty { tab.url.ifEmpty { before } }
        beginNavigation(tab, targetUrl)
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

    private fun historyTargetUrl(wv: WebView, step: Int): String? {
        val list = wv.copyBackForwardList() ?: return null
        val index = list.currentIndex + step
        if (index < 0 || index >= list.size) return null
        return list.getItemAtIndex(index)?.url?.takeIf { it.isNotBlank() }
    }

    private suspend fun currentHref(tab: TabHolder): String {
        return unescapeJsString(tab.webView.evaluateJavascriptSync(CURRENT_HREF_SCRIPT))
    }

    private suspend fun syncTitle(tab: TabHolder) {
        val raw = tab.webView.evaluateJavascriptSync(DOCUMENT_TITLE_SCRIPT)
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
        beginNavigation(tab, tab.url)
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
}
