package com.aicode

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.aicode.core.theme.AIEditorTheme
import com.aicode.core.theme.AppThemePreset
import com.aicode.core.theme.ThemeIconSet
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.ui.TouchLockOverlay
import com.aicode.core.ui.resolveTouchLockTargetBrightness
import com.aicode.feature.agreement.presentation.AgreementGate
import com.aicode.feature.editor.presentation.EditorEditSessionRegistry
import com.aicode.feature.plugin.presentation.PluginWebViewCache
import com.aicode.feature.plugin.presentation.PluginOverlayController
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.AppThemeMode
import com.aicode.feature.settings.data.repository.AppearanceConfiguration
import com.aicode.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aicode.feature.settings.data.repository.ThemePackRepository
import com.aicode.feature.settings.presentation.component.decodeBackgroundBitmap
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import com.aicode.feature.terminal.domain.TerminalKeepaliveService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import com.aicode.R

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** 用于冷启动时在前台恢复常驻保活通知（App.onCreate 的启动可能被后台 FGS 限制挡掉）。 */
    @Inject
    lateinit var keepaliveSettings: KeepaliveSettingsRepository

    @Inject
    lateinit var themePacks: ThemePackRepository

    /** 屏幕常亮开关：只在 App 前台约束屏幕，切后台由系统自动失效。 */
    @Inject
    lateinit var screenOnSettings: ScreenOnSettingsRepository

    /** AI run state: keep-screen-on only applies while a conversation is running. */
    @Inject
    lateinit var agentRunStateStore: com.aicode.feature.agent.domain.session.AgentRunStateStore

    /** 语言偏好：attachBaseContext 时同步读取以应用 locale，变化时 recreate。 */
    @Inject
    lateinit var languageSettings: com.aicode.feature.settings.data.repository.LanguageSettingsRepository

    /** App 回到前台时，远程模式下若 SSH 断了触发重连。 */
    @Inject
    lateinit var remoteSshConnection: com.aicode.feature.agent.domain.container.RemoteSshConnection

    @Inject
    lateinit var executionModeHolder: com.aicode.feature.settings.data.repository.ExecutionModeHolder

    /** 三端（UI/AI Bash/交互终端）git 缺凭据统一弹窗桥：在 AIEditorApp 启动后监听 helper 的文件 IPC 请求。 */
    @Inject
    lateinit var credentialRequestBridge: com.aicode.feature.credentials.data.CredentialRequestBridge

    /** 首次启动引导的进度持久化。 */
    @Inject
    lateinit var onboardingRepository: com.aicode.feature.onboarding.data.OnboardingRepository

    @Inject
    lateinit var agreementRepository: com.aicode.feature.agreement.data.AgreementRepository

    @Inject
    lateinit var starPromptCoordinator: StarPromptCoordinator

    @Inject
    lateinit var browserManager: com.aicode.feature.agent.domain.tool.browser.BrowserManager

    /** 编辑器插件动作的文本修改路由：按发起动作的编辑器会话回写。 */
    @Inject
    lateinit var editorEditSessions: EditorEditSessionRegistry

    private var lastStoppedElapsedMs: Long = 0L
    private val touchLockActiveFlow = MutableStateFlow(false)
    private var savedScreenBrightness: Float? = null
    private var currentDarkTheme: Boolean = false

    private companion object {
        const val KEY_TOUCH_LOCK_ACTIVE = "touch_lock_active"
        const val KEY_SAVED_BRIGHTNESS = "touch_lock_saved_brightness"
        const val KEY_PROCESS_INSTANCE_ID = "process_instance_id"
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        // 在 Activity 创建前同步应用用户选择的语言，确保冷启动也生效。
        // Hilt 尚未注入，直接从 SharedPreferences 同步读取。
        val tag = newBase.getSharedPreferences("language_prefs_sync", android.content.Context.MODE_PRIVATE)
            .getString("language_tag", null)
        val context = if (tag.isNullOrBlank()) {
            newBase
        } else {
            val config = android.content.res.Configuration(newBase.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(tag))
            newBase.createConfigurationContext(config)
        }
        super.attachBaseContext(context)
    }

    @Suppress("DEPRECATION") // 全局更新 application resources locale，createConfigurationContext 无法替代
    override fun onCreate(savedInstanceState: Bundle?) {
        com.aicode.core.util.FileLogger.i(
            "MainActivity",
            "onCreate: restored=${savedInstanceState != null}, mem=${AIEditorApp.collectMemorySummary(this)}"
        )
        // 从冷启动闪屏主题恢复为应用主主题
        setTheme(R.style.Theme_AICode)
        // 绘制到系统状态栏/导航栏之下，让应用背景与系统栏融为一体（消除割裂的色块）。
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        touchLockActiveFlow.value = savedInstanceState?.getBoolean(KEY_TOUCH_LOCK_ACTIVE) ?: false
        if (savedInstanceState?.containsKey(KEY_SAVED_BRIGHTNESS) == true) {
            savedScreenBrightness = savedInstanceState.getFloat(KEY_SAVED_BRIGHTNESS)
        }

        // 挂载离屏 WebView 隐藏宿主，确保后台/离屏状态下 WebView 也能触发 onAttachedToWindow 完成首帧真实光栅化渲染
        val hiddenHost = android.widget.FrameLayout(this).apply {
            layoutParams = android.view.ViewGroup.LayoutParams(1, 1)
            alpha = 0.001f
            translationX = -10000f
        }
        findViewById<android.view.ViewGroup>(android.R.id.content)?.addView(hiddenHost)
        browserManager.attachHiddenHost(hiddenHost)
        // 监听语言偏好变化，更新 Application/Activity locale 后重建。
        lifecycleScope.launch {
            languageSettings.languageFlow.drop(1).distinctUntilChanged().collect { tag ->
                // 同步更新 Application context 的 Configuration，确保非 Activity 来源的
                // Resources（如 ViewModel 中 context.getString）也能拿到正确 locale。
                val app = applicationContext
                if (tag.isNullOrBlank()) {
                    // 跟随系统：重置为系统默认 Configuration
                    val sysConfig = android.content.res.Configuration(resources.configuration)
                    sysConfig.setLocale(java.util.Locale.getDefault())
                    app.resources.updateConfiguration(sysConfig, app.resources.displayMetrics)
                } else {
                    val config = android.content.res.Configuration(app.resources.configuration)
                    config.setLocale(java.util.Locale.forLanguageTag(tag))
                    app.resources.updateConfiguration(config, app.resources.displayMetrics)
                }
                recreate()
            }
        }
        // 屏幕常亮：窗口标志只在 Activity 可见时约束屏幕，退到后台系统自动放开，无需手动释放；
        // The switch only keeps the screen on while an AI turn is running; when idle the system timeout applies;
        // 进入防误触模式期间即便设置开关未开启，也强制维持前台常亮。
        lifecycleScope.launch {
            combine(
                screenOnSettings.enabledFlow,
                touchLockActiveFlow,
                agentRunStateStore.hasRunning
            ) { screenOn, touchLock, hasRunning ->
                (screenOn && hasRunning) || touchLock
            }.distinctUntilChanged().collect { keepScreenOn ->
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }
        // API 30+：全局切到 ADJUST_NOTHING，由 rememberImeBottomInset() 接管键盘内边距。
        // 必须在 Activity 级别统一设置，不能在每个 composable 里各自 save/restore——
        // NavHost 过渡动画期间新旧页面共存，旧页面 dispose 恢复 softInputMode 会触发窗口重布局导致白屏。
        if (Build.VERSION.SDK_INT >= 30) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        }
        val decor = window.decorView
        var appearanceReady = false
        // 已选外观就绪前保留系统启动窗口，避免先绘制默认图标。
        decor.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (appearanceReady) decor.viewTreeObserver.removeOnPreDrawListener(this)
                return appearanceReady
            }
        })
        setContent {
            val systemDarkTheme = isSystemInDarkTheme()
            val configuration = LocalConfiguration.current
            val density = LocalDensity.current
            val widthDp = configuration.screenWidthDp
            val screenWidth = with(density) { widthDp.dp.roundToPx() }
            val screenHeight = with(density) { configuration.screenHeightDp.dp.roundToPx() }
            val prepared by produceState<PreparedAppearance?>(null, systemDarkTheme, widthDp) {
                themePacks.appearanceFlow.catch { error ->
                    if (error !is IOException) throw error
                    com.aicode.core.util.FileLogger.w("MainActivity", "Cannot read appearance settings", error)
                    emit(AppearanceConfiguration.Default)
                }.collectLatest { settings ->
                    val dark = when (settings.mode) {
                        AppThemeMode.AUTO -> systemDarkTheme
                        AppThemeMode.DARK -> true
                        AppThemeMode.LIGHT -> false
                    }
                    val previous = value
                    val sameIcons = previous != null && previous.dark == dark && previous.widthDp == widthDp &&
                        previous.settings.selection.packs[ThemePackSlot.ICONS] == settings.selection.packs[ThemePackSlot.ICONS]
                    val sameBackground = previous != null && previous.settings.backgroundPath == settings.backgroundPath &&
                        (previous.settings.backgroundAlpha > 0f) == (settings.backgroundAlpha > 0f)
                    val appearance = withContext(Dispatchers.IO) {
                        PreparedAppearance(
                            settings = settings,
                            dark = dark,
                            widthDp = widthDp,
                            icons = if (sameIcons && previous != null) previous.icons
                            else themePacks.startupIconSet(settings.selection, dark, widthDp),
                            background = if (sameBackground && previous != null) previous.background
                            else themePacks.startupBackground(settings)
                        )
                    }
                    value = appearance
                }
            }
            val appearance = prepared ?: return@setContent
            val darkTheme = appearance.dark
            val touchLockActive by touchLockActiveFlow.collectAsStateWithLifecycle()
            val view = LocalView.current
            SideEffect {
                appearanceReady = true
                currentDarkTheme = darkTheme
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = if (touchLockActive) false else !darkTheme
                controller.isAppearanceLightNavigationBars = if (touchLockActive) false else !darkTheme
            }

            var appliedTouchLock by remember { mutableStateOf(false) }
            LaunchedEffect(touchLockActive, view) {
                if (touchLockActive) {
                    appliedTouchLock = true
                    applyTouchLockWindowMode(locked = true, darkTheme = currentDarkTheme, anchorView = view)
                } else if (appliedTouchLock) {
                    appliedTouchLock = false
                    applyTouchLockWindowMode(locked = false, darkTheme = currentDarkTheme, anchorView = view)
                }
            }

            LaunchedEffect(darkTheme) {
                browserManager.setAppDarkTheme(darkTheme)
            }

            AIEditorTheme(
                darkTheme = darkTheme,
                preset = AppThemePreset.findById(appearance.settings.presetId),
                dynamicColor = appearance.settings.dynamicColor,
                packedColors = appearance.settings.selection.packs[ThemePackSlot.APP]?.spec?.app,
                icons = appearance.icons
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // 全局自定义背景图：叠加在所有页面内容之上（水印效果），透明度可调。
                    // 不拦截触摸事件；弹窗（Dialog 独立窗口）不受层级影响。
                    Box(modifier = Modifier.fillMaxSize()) {
                        AgreementGate(repository = agreementRepository) { agreementAccepted ->
                            AppNavigation(
                                onboardingRepository = onboardingRepository,
                                starPromptCoordinator = starPromptCoordinator,
                                agreementAccepted = agreementAccepted,
                                restoreSavedSession = savedInstanceState?.getLong(KEY_PROCESS_INSTANCE_ID) == AIEditorApp.processInstanceId,
                                touchLockActive = touchLockActive,
                                editorEditSessions = editorEditSessions,
                                onEnterTouchLock = { touchLockActiveFlow.value = true }
                            )
                            if (agreementAccepted && !touchLockActive) {
                                // 全局凭据弹窗：覆盖所有页面，命令行 git 缺凭据在任意页面都能弹。
                                com.aicode.feature.credentials.presentation.component.GlobalCredentialDialogHost(
                                    bridge = credentialRequestBridge
                                )
                                // 自动连接遇到未确认的主机指纹时，全局弹窗让用户确认后重连。
                                com.aicode.feature.workspace.presentation.remote.SshHostKeyDialogHost(
                                    connection = remoteSshConnection
                                )
                            }
                        }
                        BackgroundImageOverlay(
                            path = appearance.settings.backgroundPath,
                            imageAlpha = appearance.settings.backgroundAlpha,
                            startupBitmap = appearance.background,
                            width = screenWidth,
                            height = screenHeight
                        )
                        if (touchLockActive) {
                            TouchLockOverlay(
                                onUnlock = { touchLockActiveFlow.value = false }
                            )
                        }
                    }
                }
            }
        }

        // 此时处于前台，启动前台服务一定被允许：若用户曾开启常驻保活，补上通知。
        lifecycleScope.launch {
            if (keepaliveSettings.isEnabled()) {
                TerminalKeepaliveService.enablePersistent(this@MainActivity)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        browserManager.setAppForeground(true)
        (applicationContext as? AIEditorApp)?.syncSshKeepalive()
    }

    override fun onResume() {
        super.onResume()
        // 远程模式回到前台时，若 SSH 断了立即触发重连，不等 supervisor 轮询
        val backend = executionModeHolder.currentBackend()
        if (backend.id == com.aicode.feature.agent.domain.container.ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID &&
            backend.capabilities.isRemoteEnvironment
        ) {
            lifecycleScope.launch {
                runCatching { remoteSshConnection.tryReconnectIfDisconnected() }
            }
        }
    }

    override fun onStop() {
        lastStoppedElapsedMs = SystemClock.elapsedRealtime()
        browserManager.setAppForeground(false)
        super.onStop()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level in android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            com.aicode.core.util.FileLogger.i(
                "MainActivity",
                "onTrimMemory: level=$level, mem=${AIEditorApp.collectMemorySummary(this)}"
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_PROCESS_INSTANCE_ID, AIEditorApp.processInstanceId)
        outState.putBoolean(KEY_TOUCH_LOCK_ACTIVE, touchLockActiveFlow.value)
        savedScreenBrightness?.let { outState.putFloat(KEY_SAVED_BRIGHTNESS, it) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && touchLockActiveFlow.value) {
            applyTouchLockSystemBars(
                locked = true,
                darkTheme = currentDarkTheme,
                anchorView = window.decorView
            )
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (touchLockActiveFlow.value && event.keyCode == KeyEvent.KEYCODE_BACK) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyTouchLockWindowMode(
        locked: Boolean,
        darkTheme: Boolean,
        anchorView: View = window.decorView
    ) {
        if (locked) {
            if (savedScreenBrightness == null) {
                savedScreenBrightness = window.attributes.screenBrightness
            }
            val target = resolveTouchLockTargetBrightness(
                savedScreenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            )
            if (window.attributes.screenBrightness != target) {
                window.attributes = window.attributes.apply { screenBrightness = target }
            }
        } else {
            savedScreenBrightness?.let { previous ->
                if (window.attributes.screenBrightness != previous) {
                    window.attributes = window.attributes.apply { screenBrightness = previous }
                }
                savedScreenBrightness = null
            }
        }
        applyTouchLockSystemBars(locked = locked, darkTheme = darkTheme, anchorView = anchorView)
    }

    private fun applyTouchLockSystemBars(
        locked: Boolean,
        darkTheme: Boolean,
        anchorView: View = window.decorView
    ) {
        val controller = WindowCompat.getInsetsController(window, anchorView)
        if (locked) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        } else {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    override fun onDestroy() {
        val bgDurationMs = if (lastStoppedElapsedMs > 0L) {
            SystemClock.elapsedRealtime() - lastStoppedElapsedMs
        } else {
            -1L
        }
        com.aicode.core.util.FileLogger.i(
            "MainActivity",
            "onDestroy: finishing=$isFinishing, changingConfigs=$isChangingConfigurations, " +
                "mask=0x${Integer.toHexString(changingConfigurations)}, bgMs=$bgDurationMs, " +
                "mem=${AIEditorApp.collectMemorySummary(this)}"
        )
        browserManager.detachHiddenHost()
        PluginWebViewCache.clear()
        super.onDestroy()
    }

}

/**
 * 全局背景图。单独成 composable，拖拽插件弹层时只有这一层跟随矩形重绘，
 * 不带动整棵导航树重组。
 */
private data class PreparedAppearance(
    val settings: AppearanceConfiguration,
    val dark: Boolean,
    val widthDp: Int,
    val icons: ThemeIconSet,
    val background: ImageBitmap?
)

@Composable
private fun BackgroundImageOverlay(path: String?, imageAlpha: Float, startupBitmap: ImageBitmap?, width: Int, height: Int) {
    val imagePath = path ?: return
    if (imageAlpha <= 0f) return
    val overlayState by PluginOverlayController.state.collectAsStateWithLifecycle()
    if (overlayState.suppressBackground) return
    val bitmap by key(imagePath) {
        produceState(startupBitmap, width, height) {
            val fullSize = withContext(Dispatchers.IO) {
                decodeBackgroundBitmap(imagePath, width.coerceAtLeast(1), height.coerceAtLeast(1))
            }
            if (fullSize != null) value = fullSize
        }
    }
    bitmap?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .backgroundWithOverlayHoles(overlayState.bounds, imageAlpha)
        )
    }
}

/**
 * 画背景图时在插件弹层区域挖洞：弹层矩形内不绘制背景图，其余区域保持原样。
 * 洞的坐标来自 WebView 的窗口位置与页面上报的 CSS 像素矩形。
 */
private fun Modifier.backgroundWithOverlayHoles(
    bounds: List<PluginOverlayController.Bounds>,
    imageAlpha: Float
): Modifier = this
    .graphicsLayer {
        alpha = imageAlpha
        if (bounds.isNotEmpty()) compositingStrategy = CompositingStrategy.Offscreen
    }
    .drawWithContent {
        drawContent()
        bounds.forEach { bound ->
            val path = Path().apply {
                addRoundRect(
                    RoundRect(
                        rect = Rect(bound.left, bound.top, bound.right, bound.bottom),
                        topLeft = CornerRadius(bound.topRadius),
                        topRight = CornerRadius(bound.topRadius),
                        bottomRight = CornerRadius(bound.bottomRadius),
                        bottomLeft = CornerRadius(bound.bottomRadius)
                    )
                )
            }
            drawPath(path, Color.Transparent, blendMode = BlendMode.Clear)
        }
    }
