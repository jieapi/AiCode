package com.aicode.feature.plugin.presentation

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.aicode.core.plugin.PluginPage
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.plugin.domain.InstalledPlugin
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** JavaScript 侧的取值回调；页面脚本完成后经它把结果带回宿主线程。 */
internal class PluginDevEvalBridge {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<String>>()
    private val seq = AtomicLong(0)

    fun newId(): String = "eval-" + seq.incrementAndGet()

    fun await(id: String): CompletableDeferred<String> =
        CompletableDeferred<String>().also { pending[id] = it }

    fun release(id: String) {
        pending.remove(id)
    }

    @JavascriptInterface
    fun resolve(id: String, payload: String) {
        pending.remove(id)?.complete(payload)
    }
}

/**
 * 开发调试桥的无头 WebView 宿主。
 *
 * 每个开发插件按插件 ID 保留一个调试用 WebView（不进 [PluginWebViewCache]，避免污染真实页面缓存），
 * 复用 [PluginWebViewFactory] 的加载配置与 [PluginWebBridge] 页面桥，页面脚本里调用 `aicode.*`
 * 走的是真实宿主接口；页面开发服务器运行中时直接加载 Vite 源码地址。
 *
 * `eval` 在页面里执行一段 async 函数体并按 JSON 返回结果；`snapshot` 支持 html / text / screenshot。
 * WebView 创建、销毁与 `evaluateJavascript` 都在主线程执行，其余等待在调用协程里完成。
 */
@Singleton
class PluginDevUiHarness @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val bridgeFactory: PluginWebBridgeFactory,
    private val installer: ContainerInstaller
) {
    private class Session(
        val page: PluginPage,
        val webView: WebView,
        val bridge: PluginWebBridge,
        val evalBridge: PluginDevEvalBridge
    )

    private val sessions = ConcurrentHashMap<String, Session>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 打开（或重新加载）插件的某个页面，等待主框架加载完成。 */
    suspend fun open(plugin: InstalledPlugin, page: PluginPage): JsonObject {
        val pluginId = plugin.id
        val loaded = CompletableDeferred<Boolean>()
        val opened = withContext(Dispatchers.Main) {
            closeOnMain(pluginId)
            val dark = isNightMode()
            val evalBridge = PluginDevEvalBridge()
            var viewRef: WebView? = null
            val bridge = bridgeFactory.create(
                page = page,
                pluginVersion = plugin.record.version,
                languageTag = Locale.getDefault().toLanguageTag(),
                theme = { if (dark) "dark" else "light" },
                onClosePage = {},
                post = { script ->
                    viewRef?.let { view -> runCatching { view.evaluateJavascript(script, null) } }
                }
            )
            val webView = PluginWebViewFactory.create(
                context = context,
                page = page,
                dark = dark,
                backgroundColor = if (dark) Color.rgb(18, 18, 18) else Color.WHITE,
                themeVariables = { emptyMap() },
                onPageFinished = { loaded.complete(true) },
                onMainFrameError = { loaded.complete(false) },
                onRenderProcessGone = { loaded.complete(false) }
            )
            viewRef = webView
            // 无头实例用软件层绘制，截图时 view.draw 才能拿到页面内容。
            webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            webView.addJavascriptInterface(evalBridge, JS_EVAL_OBJECT)
            PluginWebBridgeInstaller.install(webView, bridge) { message -> bridge.postMessage(message) }
            measureAndLayout(webView)
            sessions[pluginId] = Session(page, webView, bridge, evalBridge)
            val url = PluginWebViewFactory.pageUrl(page)
            webView.loadUrl(url)
            page.pageFile to url
        }
        val ok = try {
            withTimeout(OPEN_TIMEOUT_MS) { loaded.await() }
        } catch (e: TimeoutCancellationException) {
            false
        }
        if (!ok) {
            withContext(Dispatchers.Main) { closeOnMain(pluginId) }
            throw DevBridgeException("PAGE_LOAD_FAILED", "page failed to load: ${opened.first}")
        }
        // 给 Vue 挂载留出时间，后续 eval 仍可用自己的等待逻辑轮询。
        delay(SETTLE_DELAY_MS)
        return buildJsonObject {
            put("ok", true)
            put("page", opened.first)
            put("url", opened.second)
        }
    }

    /** 在已打开的调试页面里执行 JS 函数体，结果按 JSON 反序列化返回。 */
    suspend fun eval(pluginId: String, js: String, timeoutMs: Long): JsonElement {
        val session = sessions[pluginId]
            ?: throw DevBridgeException("PAGE_NOT_OPEN", "no debug page is open for $pluginId; call page.open first")
        if (!session.bridge.isActive) {
            throw DevBridgeException("PAGE_STALE", "plugin was reloaded; call page.open again")
        }
        val id = session.evalBridge.newId()
        val deferred = session.evalBridge.await(id)
        val idLiteral = JsonPrimitive(id).toString()
        val script = buildString {
            append("(async()=>{try{const v=await (async()=>{")
            append(js)
            append("\n})();window.")
            append(JS_EVAL_OBJECT)
            append(".resolve(")
            append(idLiteral)
            append(",JSON.stringify({ok:true,value:v===undefined?null:v}));}catch(e){window.")
            append(JS_EVAL_OBJECT)
            append(".resolve(")
            append(idLiteral)
            append(",JSON.stringify({ok:false,error:String(e&&e.stack||e)}));}})();")
        }
        withContext(Dispatchers.Main) { session.webView.evaluateJavascript(script, null) }
        val payload = try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            session.evalBridge.release(id)
            throw DevBridgeException("EVAL_TIMEOUT", "evaluate timed out after ${timeoutMs}ms")
        }
        val parsed = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: throw DevBridgeException("EVAL_FAILED", "invalid evaluate result")
        val ok = (parsed["ok"] as? JsonPrimitive)?.booleanOrNull == true
        if (!ok) {
            val message = (parsed["error"] as? JsonPrimitive)?.contentOrNull ?: "script failed"
            throw DevBridgeException("EVAL_FAILED", message)
        }
        return parsed["value"] ?: JsonNull
    }

    /** 页面快照：html / text 返回字符串，screenshot 写 PNG 到 `~/.aicode/dev-debug/screenshots/`。 */
    suspend fun snapshot(pluginId: String, mode: String): JsonObject = when (mode) {
        "html" -> snapshotText(pluginId, mode, "return document.documentElement ? document.documentElement.outerHTML : ''")
        "text" -> snapshotText(pluginId, mode, "return document.body ? document.body.innerText : ''")
        "screenshot" -> screenshot(pluginId)
        else -> throw DevBridgeException("PARAM_INVALID", "unknown snapshot mode: $mode")
    }

    suspend fun close(pluginId: String) {
        withContext(Dispatchers.Main) { closeOnMain(pluginId) }
    }

    /** 调试桥停止时回收全部无头 WebView；可在任意线程调用。 */
    fun closeAllAsync() {
        mainHandler.post { sessions.keys.toList().forEach(::closeOnMain) }
    }

    private suspend fun snapshotText(pluginId: String, mode: String, js: String): JsonObject {
        val value = eval(pluginId, js, SNAPSHOT_TIMEOUT_MS)
        return buildJsonObject {
            put("ok", true)
            put("mode", mode)
            put("content", value)
        }
    }

    private suspend fun screenshot(pluginId: String): JsonObject {
        val session = sessions[pluginId]
            ?: throw DevBridgeException("PAGE_NOT_OPEN", "no debug page is open for $pluginId; call page.open first")
        if (!session.bridge.isActive) {
            throw DevBridgeException("PAGE_STALE", "plugin was reloaded; call page.open again")
        }
        return withContext(Dispatchers.Main) {
            val view = session.webView
            measureAndLayout(view)
            val width = view.width.coerceAtLeast(1)
            val height = view.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val dir = File(installer.aicodeDir, "dev-debug/screenshots").apply { mkdirs() }
                val safeId = pluginId.replace(Regex("[^A-Za-z0-9._-]"), "_")
                val file = File(dir, "$safeId-${System.currentTimeMillis()}.png")
                FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
                buildJsonObject {
                    put("ok", true)
                    put("mode", "screenshot")
                    put("path", "~/.aicode/dev-debug/screenshots/${file.name}")
                    put("width", width)
                    put("height", height)
                    put("bytes", file.length())
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    private fun closeOnMain(pluginId: String) {
        val existing = sessions.remove(pluginId) ?: return
        runCatching { existing.bridge.close() }
        runCatching {
            existing.webView.stopLoading()
            existing.webView.destroy()
        }
    }

    private fun measureAndLayout(view: WebView) {
        val metrics = context.resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        if (view.width == width && view.height == height) return
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
    }

    private fun isNightMode(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private companion object {
        const val JS_EVAL_OBJECT = "__aicodeDevEval"
        const val OPEN_TIMEOUT_MS = 20_000L
        const val SETTLE_DELAY_MS = 500L
        const val SNAPSHOT_TIMEOUT_MS = 30_000L
    }
}
