package com.aicode.feature.agent.domain.tool.browser

import android.content.Context
import android.graphics.Color
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.aicode.R
import com.aicode.core.util.FileLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "BrowserManager"

internal const val NIGHT_BG_COLOR = 0xFF121212.toInt()

/** 当前生效的夜间模式：手动覆盖优先，否则跟随 App 外观。 */
internal val BrowserManager.nightMode: Boolean get() = nightModeOverride ?: appDarkTheme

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

// ================= User-Agent =================

internal fun BrowserManager.resolveUserAgent(): String {
    return when (currentUaPreset) {
        BrowserUserAgentPreset.DEFAULT -> defaultSystemUserAgent
        BrowserUserAgentPreset.CUSTOM -> currentCustomUa.ifBlank { defaultSystemUserAgent }
        else -> currentUaPreset.userAgentString ?: defaultSystemUserAgent
    }
}

internal fun BrowserManager.applyUserAgentTo(wv: WebView) {
    val ua = resolveUserAgent()
    if (ua.isNotBlank()) {
        wv.settings.userAgentString = ua
    }
}

internal suspend fun BrowserManager.applyUserAgent(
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
internal fun BrowserManager.updateAppDarkTheme(dark: Boolean) {
    if (appDarkTheme == dark) return
    appDarkTheme = dark
    applyNightMode()
}

/** 底栏手动切换；切回与 App 外观一致时自动恢复跟随。 */
internal fun BrowserManager.toggleNightModeOverride() {
    val next = !nightMode
    nightModeOverride = if (next == appDarkTheme) null else next
    applyNightMode()
}

private fun BrowserManager.applyNightMode() {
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
internal fun BrowserManager.webViewThemeRes(night: Boolean): Int =
    if (night) R.style.Theme_AICode_WebView_Dark else R.style.Theme_AICode_WebView

/**
 * 内核级暗色设置。prefers-color-scheme 实际由 WebView 主题的 isLightTheme 决定（见 [webViewThemeRes]），
 * 这里设置算法调暗并借此触发 WebView 重读偏好——夜间模式切换后需要一次 settings 变更才会下发新偏好。
 */
// FORCE_DARK 已被 AndroidX 弃用（推荐 setAlgorithmicDarkeningAllowed），但后者要 API 33+，
// 本项目锁 targetSdk 28，旧 WebView 上这条兜底是唯一可用的开关，故保留并抑制告警。
@Suppress("DEPRECATION")
internal fun BrowserManager.applyDarkThemeToSettings(wv: WebView) {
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
internal fun BrowserManager.applyNightModeTo(wv: WebView) {
    val js = if (nightMode) nightModeOnScript() else nightModeOffScript()
    wv.evaluateJavascript(js, null)
}

// ================= 开发者工具 =================

private fun BrowserManager.loadErudaScript(): String {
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

internal fun BrowserManager.injectEruda(wv: WebView, autoShow: Boolean) {
    val script = loadErudaScript()
    if (script.isBlank()) return
    val showCall = if (autoShow) "try { window.eruda.show(); } catch(e){}" else ""
    wv.evaluateJavascript(erudaInjectScript(script, showCall), null)
}

internal suspend fun BrowserManager.toggleDevToolsForTab(tabId: String? = null): Boolean = withContext(Dispatchers.Main) {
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
        val hideJs = ERUDA_HIDE_SCRIPT
        tab.webView.evaluateJavascript(hideJs, null)
    }
    publishState()
    next
}
