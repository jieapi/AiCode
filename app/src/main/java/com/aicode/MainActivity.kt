package com.aicode

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.aicode.core.theme.AIEditorTheme
import com.aicode.core.theme.AppThemePreset
import com.aicode.core.theme.ThemeIconSet
import com.aicode.core.theme.ThemePackSlot
import com.aicode.core.ui.EndModalDrawer
import com.aicode.core.ui.ImageSource
import com.aicode.core.ui.ImageViewerHost
import com.aicode.core.ui.ImageViewerRequest
import com.aicode.core.ui.LocalImageViewer
import com.aicode.core.ui.PAGE_MOTION_MS
import com.aicode.core.ui.TouchLockOverlay
import com.aicode.core.ui.VerticalSplitHandle
import com.aicode.core.ui.drawerWidth
import com.aicode.core.ui.isExpandedWidth
import com.aicode.core.ui.pageEnter
import com.aicode.core.ui.pageExit
import com.aicode.core.ui.rememberEndDrawerState
import com.aicode.core.ui.rememberImageViewerState
import com.aicode.core.ui.rememberViewerDecodeSpec
import com.aicode.core.ui.resolveTouchLockTargetBrightness
import com.aicode.core.util.ApkInstaller
import com.aicode.feature.agent.presentation.AIAgentViewModel
import com.aicode.feature.agent.presentation.AgentAttachment
import com.aicode.feature.agent.presentation.component.AIChatPanel
import com.aicode.feature.agent.presentation.component.ChatDrawerContent
import com.aicode.feature.agent.presentation.component.LocalChatAnimationsEnabled
import com.aicode.feature.agent.presentation.component.chatImageLoader
import com.aicode.feature.agent.presentation.component.openSentAttachment
import com.aicode.feature.agreement.presentation.AgreementGate
import com.aicode.feature.editor.presentation.CodeEditorScreen
import com.aicode.feature.editor.presentation.CodeEditorViewModel
import com.aicode.feature.editor.presentation.EditorDocumentDialogs
import com.aicode.feature.editor.presentation.EditorEditSessionRegistry
import com.aicode.feature.browser.presentation.BrowserScreen
import com.aicode.feature.git.presentation.GitViewModel
import com.aicode.feature.credentials.presentation.component.CredentialScreen
import com.aicode.feature.plugin.presentation.PluginWebViewCache
import com.aicode.feature.plugin.presentation.PluginOverlayController
import com.aicode.feature.plugin.presentation.PluginsViewModel
import com.aicode.feature.plugin.domain.PluginPage
import com.aicode.feature.plugin.domain.PluginUiEntry
import com.aicode.feature.plugin.domain.PluginUiEntryKind
import com.aicode.feature.plugin.domain.PluginUiSlots
import com.aicode.feature.plugin.presentation.PluginEntryContext
import com.aicode.feature.plugin.presentation.PluginPageHost
import com.aicode.feature.plugin.presentation.PluginUiActionResult
import com.aicode.feature.plugin.presentation.currentLanguageTag
import com.aicode.feature.plugin.presentation.displayName
import com.aicode.feature.plugin.presentation.drawer.AllToolsScreen
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsDrawer
import com.aicode.feature.plugin.presentation.drawer.ProjectToolsViewModel
import com.aicode.feature.plugin.presentation.drawer.ToolDetailScreen
import com.aicode.feature.plugin.presentation.drawer.ToolUnavailableScreen
import com.aicode.feature.git.presentation.component.GitScreen
import com.aicode.feature.onboarding.data.OnboardingStatus
import com.aicode.feature.onboarding.domain.OnboardingCoordinator
import com.aicode.feature.onboarding.domain.OnboardingStateHolder
import com.aicode.feature.onboarding.domain.OnboardingStep
import com.aicode.feature.onboarding.presentation.LocalOnboardingTargetRegistry
import com.aicode.feature.onboarding.presentation.OnboardingOverlay
import com.aicode.feature.onboarding.presentation.OnboardingTargetRegistry
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.AppThemeMode
import com.aicode.feature.settings.data.repository.AppearanceConfiguration
import com.aicode.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aicode.feature.settings.data.repository.ThemePackRepository
import com.aicode.feature.settings.presentation.SettingsViewModel
import com.aicode.feature.settings.presentation.FetchState
import com.aicode.feature.settings.presentation.UpdateCheckUiState
import com.aicode.feature.settings.presentation.component.githubReleaseUrl
import com.aicode.feature.settings.presentation.component.SettingsScreen
import com.aicode.feature.settings.presentation.component.UpdateCheckDialog
import com.aicode.feature.settings.presentation.component.decodeBackgroundBitmap
import com.aicode.feature.settings.presentation.component.openUrl
import com.aicode.feature.settings.presentation.component.settingsPageBackground
import com.aicode.feature.starprompt.domain.StarPromptCoordinator
import com.aicode.feature.starprompt.domain.StarPromptUiGate
import com.aicode.feature.starprompt.presentation.StarPromptDialog
import com.aicode.feature.terminal.domain.TerminalKeepaliveService
import com.aicode.feature.terminal.presentation.TerminalViewModel
import com.aicode.feature.terminal.presentation.component.TerminalScreen
import com.aicode.feature.workspace.presentation.WorkspaceViewModel
import com.aicode.feature.workspace.presentation.component.WorkspaceSidebarDialog
import com.aicode.feature.workspace.presentation.component.WorkspaceSidebarDialogHost
import com.aicode.feature.workspace.domain.model.WorkspaceRef
import com.aicode.feature.agent.domain.model.ChatSession
import com.aicode.feature.agent.presentation.WorkspaceSessionGroup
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
        // 进入防误触模式期间即便设置开关未开启，也强制维持前台常亮。
        lifecycleScope.launch {
            combine(screenOnSettings.enabledFlow, touchLockActiveFlow) { screenOn, touchLock ->
                screenOn || touchLock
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

/** 左侧工作区/会话跳转的统一意图：组内新建与打开会话都先切到目标 ref，再落到目标会话。 */
private data class WorkspaceNavigation(
    val ref: WorkspaceRef?,
    val path: String,
    val sessionId: String? = null,
    val newSession: Boolean = false,
    val messageId: String? = null
)

/** 大屏右栏默认占宽比，以及拖拽分栏的上下限——两边都至少留 30% 宽度。 */
private const val DEFAULT_PANE_SPLIT = 0.5f
private const val MIN_PANE_SPLIT = 0.3f
private const val MAX_PANE_SPLIT = 0.7f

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

    // 自动检查更新：进入主页时异步检测（开关开启且每天最多一次，失败静默）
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

    // 侧边栏需要的数据。
    val currentWorkspace by workspaceViewModel.current.collectAsStateWithLifecycle()
    val workspaceGroups by agentViewModel.workspaceSessionGroups.collectAsStateWithLifecycle()
    val sidebarPreferences by workspaceViewModel.sidebarPreferences.collectAsStateWithLifecycle()
    val isLoadingSessions by agentViewModel.isLoadingSessions.collectAsStateWithLifecycle()
    val isInitializingWorkspace by workspaceViewModel.isInitializing.collectAsStateWithLifecycle()
    val externalSessionGroups by agentViewModel.externalSessionGroups.collectAsStateWithLifecycle()
    val activeExternalSession by agentViewModel.activeExternalSession.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        agentViewModel.refreshExternalSessions()
    }
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) agentViewModel.refreshExternalSessions()
    }
    val currentSessionId by agentViewModel.currentSessionId.collectAsStateWithLifecycle()
    val agentStates by agentViewModel.agentStates.collectAsStateWithLifecycle()
    val awaitingPermissionSessionIds by agentViewModel.awaitingPermissionSessionIds.collectAsStateWithLifecycle()
    val subSessionsByParent by agentViewModel.subSessionsByParent.collectAsStateWithLifecycle()
    val expandedPaths by agentViewModel.expandedPaths.collectAsStateWithLifecycle()
    val expandingPath by agentViewModel.expandingPath.collectAsStateWithLifecycle()
    val fileOpPaths by agentViewModel.fileOpPaths.collectAsStateWithLifecycle()
    val browseState by agentViewModel.browseState.collectAsStateWithLifecycle()
    val browseClipboard by agentViewModel.browseClipboard.collectAsStateWithLifecycle()
    val pasteConflict by agentViewModel.pasteConflict.collectAsStateWithLifecycle()
    val chatSearchQuery by agentViewModel.chatSearchQuery.collectAsStateWithLifecycle()
    val chatSearchState by agentViewModel.chatSearchState.collectAsStateWithLifecycle()

    // ── 导出会话：SAF 保存文件 ──
    var pendingExportSessionId by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val sessionExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val sessionId = pendingExportSessionId
        if (uri != null && sessionId != null) {
            scope.launch {
                val os = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri) }
                if (os != null) {
                    agentViewModel.exportSession(sessionId, os) { success ->
                        Toast.makeText(
                            context,
                            context.getString(if (success) R.string.chat_export_session_done else R.string.chat_export_session_failed),
                            if (success) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    Toast.makeText(context, context.getString(R.string.chat_export_session_failed), Toast.LENGTH_LONG).show()
                }
                pendingExportSessionId = null
            }
        } else {
            pendingExportSessionId = null
        }
    }

    val latestExpanded = rememberUpdatedState(expanded)
    var sidebarCollapsed by rememberSaveable { mutableStateOf(false) }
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
    var paneKind by rememberSaveable { mutableStateOf(WorkbenchPaneKind.NONE) }
    var panePluginKey by rememberSaveable { mutableStateOf("") }
    var panePluginContext by remember { mutableStateOf(PluginEntryContext()) }
    // 聊天区与编辑器之间的切换用 SaveableStateHolder 接住列表/滚动等局部状态，
    // 隐藏的一侧完全离开组合，不抢 IME、点击与返回键。
    val homeStateHolder = rememberSaveableStateHolder()
    // 编辑器左上角「文件」入口：只发一次性请求，ChatDrawer 消费后清空，不在重进时反复强制切 Tab。
    var drawerFilesRequest by remember { mutableStateOf<Int?>(null) }
    val drawerBlocksEditorBack = leftDrawerBlocking || rightDrawerState.isOpen
    // 右栏插件页只存 key，页面对象从插件快照重新解析；插件更新或卸载后不会继续用旧页面。
    val panePluginEntry = remember(pluginSlotEntries, panePluginKey) {
        pluginSlotEntries.firstOrNull { it.key == panePluginKey }
    }
    val panePluginPage = panePluginEntry?.page
    var activeSlotPage by remember { mutableStateOf<PluginPage?>(null) }
    var activeSlotContext by remember { mutableStateOf(PluginEntryContext()) }
    // 需要确认的动作入口：确认后再交给插件 runtime。
    var pendingPluginAction by remember { mutableStateOf<Pair<PluginUiEntry, PluginEntryContext>?>(null) }
    var paneSplit by rememberSaveable { mutableFloatStateOf(DEFAULT_PANE_SPLIT) }

    fun closeEditorSurface() {
        if (paneKind == WorkbenchPaneKind.EDITOR) paneKind = WorkbenchPaneKind.NONE
    }

    fun openEditorSurface() {
        if (editorTabs.isEmpty()) return
        paneKind = WorkbenchPaneKind.EDITOR
    }

    // 手机手动回到某个会话/搜索结果时只隐藏编辑器，标签与文档继续保留。
    fun revealChatOnPhone() {
        if (!latestExpanded.value && paneKind == WorkbenchPaneKind.EDITOR) {
            paneKind = WorkbenchPaneKind.NONE
        }
    }

    LaunchedEffect(editorTabs.isEmpty()) {
        if (editorTabs.isEmpty()) closeEditorSurface()
    }

    // 切工作区前统一确认打开的文件，再选中目标会话。
    var pendingWorkspaceNavigation by remember { mutableStateOf<WorkspaceNavigation?>(null) }
    var workspaceSidebarDialog by remember { mutableStateOf<WorkspaceSidebarDialog?>(null) }

    fun groupForSession(session: ChatSession): WorkspaceSessionGroup? {
        val ref = session.workspaceRef
        if (ref != null) return workspaceGroups.firstOrNull { it.ref == ref }
        return workspaceGroups.filter { it.path == session.workspacePath }.singleOrNull()
    }

    fun applyWorkspaceNavigation(nav: WorkspaceNavigation, stopBeforeSwitch: Boolean = false) {
        val targetRef = nav.ref ?: return
        if (workspaceViewModel.workspaces.value.none { it.ref == targetRef && it.available }) {
            Toast.makeText(context, R.string.chat_workspace_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val switching = currentWorkspace?.ref != targetRef
        val apply = {
            if (stopBeforeSwitch) agentViewModel.stopForWorkspaceSwitchIfNeeded()
            if (nav.sessionId != null) {
                revealChatOnPhone()
                agentViewModel.prepareFollowSession(targetRef, nav.path, nav.sessionId, nav.messageId)
            }
            if (nav.newSession) {
                revealChatOnPhone()
                agentViewModel.prepareNewSessionInWorkspace(targetRef, nav.path)
            }
            if (switching) workspaceViewModel.selectWorkspace(targetRef)
        }
        if (switching) codeEditorViewModel.requestWorkspaceChange(apply) else apply()
    }

    fun requestWorkspaceNavigation(nav: WorkspaceNavigation) {
        val targetRef = nav.ref ?: return
        val switching = currentWorkspace?.ref != targetRef
        if (switching && agentViewModel.requiresWorkspaceSwitchStop()) {
            pendingWorkspaceNavigation = nav
        } else {
            applyWorkspaceNavigation(nav)
        }
    }

    pendingWorkspaceNavigation?.let { nav ->
        AlertDialog(
            onDismissRequest = { pendingWorkspaceNavigation = null },
            title = { Text(stringResource(R.string.workspace_switch)) },
            text = { Text(stringResource(R.string.workspace_switch_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingWorkspaceNavigation = null
                    applyWorkspaceNavigation(nav, stopBeforeSwitch = true)
                }) { Text(stringResource(R.string.workspace_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingWorkspaceNavigation = null }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }

    WorkspaceSidebarDialogHost(
        dialog = workspaceSidebarDialog,
        viewModel = workspaceViewModel,
        isWorkspaceBusy = { ws -> agentViewModel.isWorkspaceBusy(ws.ref, ws.path) },
        onWorkspaceAdded = { ws -> requestWorkspaceNavigation(WorkspaceNavigation(ws.ref, ws.path)) },
        onDialogChange = { workspaceSidebarDialog = it },
        onDismiss = { workspaceSidebarDialog = null }
    )

    // 编辑器的保存/工作区切换确认挂在根节点：即使聊天视图当前没有渲染编辑器，也能完成 guard。
    EditorDocumentDialogs(viewModel = codeEditorViewModel)

    // 右栏打开时返回键先收起它。限定聊天页：其他页面右栏不渲染，不能在那里吞掉返回事件。
    // 抽屉打开/打开中的优先级由各页面 BackHandler 的 enabled 条件保证（见 drawerBlocksEditorBack）。
    BackHandler(
        enabled = expanded && currentRoute == "chat" &&
            paneKind != WorkbenchPaneKind.NONE && !drawerBlocksEditorBack
    ) {
        if (paneKind == WorkbenchPaneKind.EDITOR) closeEditorSurface() else paneKind = WorkbenchPaneKind.NONE
    }

    // 大屏常驻侧栏展开时，返回键先收起侧栏而不是直接退出应用（与窄窗抽屉的返回键行为对齐）。
    // 右抽屉/左抽屉打开时让位给抽屉关闭，不能抢返回事件。
    BackHandler(
        enabled = permanentDrawer && currentRoute == "chat" &&
            !rightDrawerState.isOpen && !drawerState.isOpen
    ) {
        sidebarCollapsed = true
    }

    // 打开文件：大屏进右栏，手机/竖屏在 chat 主页内容区切到编辑器。
    // 用 remember 固定回调：NavHost 里独立 Git 页可能在旋转后仍持有旧组合，不能捕获旧 expanded。
    val openFile: (String, Int) -> Unit = remember {
        { filePath: String, line: Int ->
            codeEditorViewModel.openFile(filePath, line)
            // 从独立 Git 等路由打开差异时不堆叠新的 chat：无论当前宽度，都退回现有 chat 再显示编辑器。
            if (navController.currentDestination?.route != "chat") {
                if (!navController.popBackStack("chat", inclusive = false)) {
                    navController.navigate("chat") { launchSingleTop = true }
                }
            }
            if (codeEditorViewModel.tabs.value.isNotEmpty()) paneKind = WorkbenchPaneKind.EDITOR
            if (!latestExpanded.value && (drawerState.isOpen || drawerState.targetValue == DrawerValue.Open)) {
                scope.launch { drawerState.close() }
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

    // 文件树里点文件：图片进内置全屏查看器、APK 走系统安装器，其余仍进编辑器。
    val drawerImageViewerState = rememberImageViewerState()
    val drawerDecodeSpec = rememberViewerDecodeSpec()
    val drawerImageLoad = remember(agentViewModel.fileAccess, drawerDecodeSpec) {
        chatImageLoader(agentViewModel.fileAccess, drawerDecodeSpec.maxEdge, drawerDecodeSpec.maxPixels)
    }
    val openTreeEntry: (String) -> Unit = { path ->
        val name = path.trimEnd('/').substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        when {
            ext in PREVIEWABLE_IMAGE_EXTS -> drawerImageViewerState.show(
                ImageViewerRequest(listOf(ImageSource.ContainerPath(path)), name)
            )
            ext in INSTALLABLE_APK_EXTS -> scope.launch {
                openSentAttachment(
                    context,
                    AgentAttachment(
                        fileName = name,
                        containerPath = path,
                        localPath = "",
                        mimeType = ApkInstaller.APK_MIME_TYPE,
                        sizeBytes = 0L,
                        isImage = false
                    ),
                    agentViewModel.fileAccess
                )
            }
            else -> openFile(path, 0)
        }
    }

    // 终端 / Git：大屏在右栏内开合切换，窄窗跳全屏页。
    val openWorkbench: (WorkbenchPaneKind) -> Unit = { target ->
        if (expanded) {
            val next = if (paneKind == target) WorkbenchPaneKind.NONE else target
            // 切换工作台只改可见区域，不再因单文件脏状态弹离开确认，也不关闭编辑器标签。
            paneKind = next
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
                panePluginKey = entry.key
                panePluginContext = context
                paneKind = WorkbenchPaneKind.PLUGIN
            } else {
                activeSlotPage = page
                activeSlotContext = context
            }
        }
    }
    val showPluginActionResult: (PluginEntryContext, PluginUiActionResult) -> Unit = { entryContext, result ->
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
            showPluginActionResult(entryContext, result)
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
    LaunchedEffect(pluginSlotEntries, panePluginKey) {
        val entry = pluginSlotEntries.firstOrNull { it.key == panePluginKey }
        if (paneKind == WorkbenchPaneKind.PLUGIN && entry?.page == null) {
            paneKind = WorkbenchPaneKind.NONE
            panePluginContext = PluginEntryContext()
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
        CompositionLocalProvider(LocalChatAnimationsEnabled provides animationsEnabled) {
        ChatDrawerContent(
            workspaceGroups = workspaceGroups,
            sidebarPreferences = sidebarPreferences,
            currentWorkspaceRef = currentWorkspace?.ref,
            sessionsLoading = isInitializingWorkspace || isLoadingSessions ||
                (currentWorkspace != null && currentSessionId == null),
            externalSessionGroups = externalSessionGroups,
            currentExternalSessionId = activeExternalSession?.id,
            onSelectExternalSession = { session ->
                revealChatOnPhone()
                agentViewModel.openExternalSession(session)
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onDeleteExternalSession = { session -> agentViewModel.deleteExternalSession(session) },
            onRenameExternalSession = { session, title -> agentViewModel.renameExternalSession(session, title) },
            onTogglePinExternalSession = { session -> agentViewModel.togglePinExternalSession(session) },
            currentSessionId = currentSessionId,
            agentStates = agentStates,
            awaitingPermissionSessionIds = awaitingPermissionSessionIds,
            subSessionsByParent = subSessionsByParent,
            browseState = browseState,
            expandedPaths = expandedPaths,
            expandingPath = expandingPath,
            fileOpPaths = fileOpPaths,
            clipboard = browseClipboard,
            pasteConflict = pasteConflict,
            workspaceName = currentWorkspace?.let { sidebarPreferences.alias(it.ref) ?: it.name }.orEmpty(),
            onToggleExpand = { agentViewModel.toggleExpand(it) },
            onOpenFile = openTreeEntry,
            onRefreshBrowse = { agentViewModel.refreshBrowse() },
            onCreateFile = { parent, name ->
                agentViewModel.createBrowseFile(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onCreateFolder = { parent, name ->
                agentViewModel.createBrowseFolder(parent, name) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_create_failed)
                }
            },
            onRenameEntry = { path, newName ->
                agentViewModel.renameBrowseEntry(path, newName) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_rename_failed)
                }
            },
            onDeleteEntry = { path ->
                agentViewModel.deleteBrowseEntry(path) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_delete_failed)
                }
            },
            onCopyEntry = { path, name ->
                agentViewModel.copyBrowseEntry(path, name)
            },
            onCutEntry = { path, name ->
                agentViewModel.cutBrowseEntry(path, name)
            },
            onPasteEntry = { targetDir, onResult ->
                agentViewModel.pasteBrowseEntry(targetDir, onResult)
            },
            onClearClipboard = { agentViewModel.clearBrowseClipboard() },
            onAddLocalFolder = { uri ->
                agentViewModel.addLocalFolder(uri) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_add_folder_failed)
                }
            },
            onRemoveLocalFolder = { hostPath -> agentViewModel.removeLocalFolder(hostPath) },
            onUploadFiles = { dir, uris ->
                agentViewModel.uploadBrowseFiles(dir, uris) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_upload_failed)
                }
            },
            onUploadFolder = { dir, uri ->
                agentViewModel.uploadBrowseFolder(dir, uri) { ok ->
                    if (!ok) toastFileOpFailed(context, R.string.file_browser_upload_failed)
                }
            },
            onPasteOverwrite = { agentViewModel.pasteBrowseEntryOverwrite() },
            onCancelPasteOverwrite = { agentViewModel.clearPasteConflict() },
            onSelect = { session ->
                val group = groupForSession(session)
                if (group != null) {
                    requestWorkspaceNavigation(
                        WorkspaceNavigation(group.ref, group.path, sessionId = session.id)
                    )
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onNewSessionInWorkspace = { group ->
                requestWorkspaceNavigation(
                    WorkspaceNavigation(group.ref, group.path, newSession = true)
                )
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onWorkspaceDialog = { workspaceSidebarDialog = it },
            onWorkspacesCollapsedChange = { refs, collapsed -> workspaceViewModel.setWorkspacesCollapsed(refs, collapsed) },
            onWorkspaceOrderChange = { refs -> workspaceViewModel.setWorkspaceOrder(refs) },
            onDelete = { agentViewModel.deleteSession(it.id) },
            onDeleteSessions = { agentViewModel.deleteSessions(it) },
            onRename = { session, title -> agentViewModel.renameSession(session.id, title) },
            onTogglePin = { agentViewModel.togglePinSession(it.id) },
            onExport = { session ->
                pendingExportSessionId = session.id
                val safeTitle = session.title.replace(Regex("[^\\w\\u4e00-\\u9fa5\\-]"), "_")
                sessionExportLauncher.launch("aicode-session-$safeTitle-${System.currentTimeMillis()}.tar.gz")
            },
            onNavigateToBrowser = {
                openWorkbench(WorkbenchPaneKind.BROWSER)
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            onNavigateToSettings = {
                navController.navigate("settings")
                if (modalDrawerOpen) scope.launch { drawerState.snapTo(DrawerValue.Closed) }
            },
            pluginEntries = drawerPluginEntries,
            pluginLanguageTag = pluginLanguageTag,
            onPluginEntry = { entry -> runPluginEntry(entry, PluginEntryContext()) },
            sessionPluginEntries = sessionPluginEntries,
            onSessionPluginEntry = { session, entry ->
                runPluginEntry(entry, PluginEntryContext(sessionId = session.id))
            },
            filePluginEntries = fileTreePluginEntries,
            onFilePluginEntry = { node, entry ->
                runPluginEntry(
                    entry,
                    PluginEntryContext(
                        path = node.path,
                        isDirectory = node.entry.isDirectory
                    )
                )
            },
            searchQuery = chatSearchQuery,
            searchState = chatSearchState,
            onSearchQueryChange = { agentViewModel.updateChatSearchQuery(it) },
            onClearSearch = { agentViewModel.clearChatSearch() },
            onOpenSearchHit = { hit ->
                val group = if (hit.workspaceRef != null) {
                    workspaceGroups.firstOrNull { it.ref == hit.workspaceRef }
                } else {
                    workspaceGroups.filter { it.path == hit.workspacePath }.singleOrNull()
                }
                if (group != null) {
                    requestWorkspaceNavigation(
                        WorkspaceNavigation(group.ref, group.path, sessionId = hit.sessionId, messageId = hit.messageId)
                    )
                }
                if (modalDrawerOpen) scope.launch { drawerState.close() }
            },
            openFilesRequest = drawerFilesRequest,
            onOpenFilesRequestHandled = { drawerFilesRequest = null }
        )
        }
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
            composable("chat") {
                // 聊天区内覆盖 LocalUriHandler：Markdown 链接点击默认经此 handler 派发。
                // 文件路径类链接（无 scheme 或 file://）拦下来跳编辑器，其余（http/https 等）仍走系统浏览器。
                val defaultUriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                val latestOpenFile = rememberUpdatedState(openFile)
                val fileUriHandler = remember(defaultUriHandler) {
                    FileAwareUriHandler(defaultUriHandler) { filePath, line ->
                        latestOpenFile.value(filePath, line)
                    }
                }
                val paneOpen = expanded && paneKind != WorkbenchPaneKind.NONE
                // 拖动把手时要把位移像素换算成分栏比例，所以记下容器实测宽度与左栏宽度。
                var rowWidthPx by remember { mutableIntStateOf(0) }
                var leftPaneWidthPx by remember { mutableIntStateOf(0) }

                val chatSurface: @Composable () -> Unit = {
                    CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalUriHandler provides fileUriHandler
                    ) {
                        AIChatPanel(
                            viewModel = agentViewModel,
                            settingsViewModel = settingsViewModel,
                            workspaceViewModel = workspaceViewModel,
                            // 窄窗拉开 modal 抽屉；大屏则始终是常驻侧栏的开关：展开时收起，收起时展开。
                            // 大屏收起侧栏时侧栏完全离开组合（见下方 sidebarWidth），不会与抽屉层抢同一个位置。
                            onOpenDrawer = {
                                if (expanded) sidebarCollapsed = !sidebarCollapsed
                                else scope.launch { drawerState.open() }
                            },
                            showMenuButton = true,
                            onNavigateToTerminal = { openWorkbench(WorkbenchPaneKind.TERMINAL) },
                            onNavigateToGit = { openWorkbench(WorkbenchPaneKind.GIT) },
                            onNavigateToEditor = { openEditorSurface() },
                            editorActive = expanded && paneOpen && paneKind == WorkbenchPaneKind.EDITOR,
                            editorAvailable = editorTabs.isNotEmpty(),
                            onEnterTouchLock = onEnterTouchLock,
                            pluginEntries = headerPluginEntries,
                            pluginLanguageTag = pluginLanguageTag,
                            onPluginEntry = { entry -> runPluginEntry(entry, PluginEntryContext()) },
                            welcomePluginEntries = welcomePluginEntries,
                            terminalActive = paneOpen && paneKind == WorkbenchPaneKind.TERMINAL,
                            gitActive = paneOpen && paneKind == WorkbenchPaneKind.GIT,
                            onboardingStep = if (onboardingUiState.active) onboardingUiState.step else null,
                            onSelectModelInOnboarding = {
                                if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                                    onboardingCoordinator.nextStep()
                                }
                            },
                            onDismissModelSheetInOnboarding = {
                                if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_CHOOSE_MODEL) {
                                    onboardingCoordinator.goToStep(OnboardingStep.OPEN_MODEL_PICKER)
                                }
                            }
                        )
                    }
                }
                val editorSurface: @Composable () -> Unit = {
                    CodeEditorScreen(
                        viewModel = codeEditorViewModel,
                        onBack = { closeEditorSurface() },
                        onOpenDrawer = openFileDrawer,
                        editSessions = editorEditSessions,
                        pluginEntries = editorPluginEntries,
                        pluginLanguageTag = pluginLanguageTag,
                        onPluginEntry = { entry, entryContext -> runPluginEntry(entry, entryContext) },
                        // 抽屉（含打开中）优先；其余返回交给编辑器内部 preview/settings/LSP，再回会话。
                        backHandlerEnabled = !drawerBlocksEditorBack
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .onSizeChanged { rowWidthPx = it.width }
                ) {
                    if (expanded) {
                        Row(modifier = Modifier.fillMaxSize()) {
                            Box(
                                modifier = Modifier
                                    .weight(if (paneOpen) paneSplit else 1f)
                                    .onSizeChanged { leftPaneWidthPx = it.width }
                            ) {
                                homeStateHolder.SaveableStateProvider("home-chat") {
                                    chatSurface()
                                }
                            }
                            if (paneOpen) {
                                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                val paneContent: @Composable (Modifier) -> Unit = { contentModifier ->
                                    WorkbenchPaneContent(
                                        kind = paneKind,
                                        editorViewModel = codeEditorViewModel,
                                        pluginPage = panePluginPage,
                                        pluginLanguageTag = pluginLanguageTag,
                                        pluginsViewModel = pluginsViewModel,
                                        pluginPageContext = {
                                            if (panePluginContext.sessionId == null) {
                                                panePluginContext.copy(sessionId = agentViewModel.currentSessionId.value)
                                            } else {
                                                panePluginContext
                                            }
                                        },
                                        editorPluginEntries = editorPluginEntries,
                                        editorEditSessions = editorEditSessions,
                                        onEditorOpenDrawer = openFileDrawer,
                                        editorBackHandlerEnabled = !drawerBlocksEditorBack,
                                        onEditorPluginEntry = { entry, entryContext ->
                                            runPluginEntry(entry, entryContext)
                                        },
                                        onClose = {
                                            if (paneKind == WorkbenchPaneKind.EDITOR) {
                                                closeEditorSurface()
                                            } else {
                                                paneKind = WorkbenchPaneKind.NONE
                                                panePluginContext = PluginEntryContext()
                                            }
                                        },
                                        onOpenFile = { path -> openFile(path, 0) },
                                        modifier = contentModifier
                                    )
                                }
                                val paneModifier = Modifier.weight(1f - paneSplit)
                                // 编辑器切到终端/Git/插件时也保存局部状态，切回同一编辑器标签不丢预览/滚动等。
                                if (paneKind == WorkbenchPaneKind.EDITOR) {
                                    homeStateHolder.SaveableStateProvider("home-editor") {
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
                                        paneSplit = (paneSplit + dx / rowWidthPx)
                                            .coerceIn(MIN_PANE_SPLIT, MAX_PANE_SPLIT)
                                    }
                                }
                            )
                        }
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            if (paneKind == WorkbenchPaneKind.EDITOR) {
                                homeStateHolder.SaveableStateProvider("home-editor") {
                                    editorSurface()
                                }
                            } else {
                                homeStateHolder.SaveableStateProvider("home-chat") {
                                    chatSurface()
                                }
                            }
                        }
                    }
                }
            }
            composable("settings") {
                // 复用 Activity 级 settingsViewModel（MainActivity 顶部已创建并 init），
                // 避免进入设置页时再建一个 NavBackStackEntry 级实例、重复跑 init 与 9 路 flow 订阅，
                // 这是侧边栏点设置「卡一下」的主因。
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateBack = {
                        navController.popBackStack()
                        // 大屏返回聊天页后侧栏本就常驻，不再弹 modal 抽屉。
                        if (!expanded) scope.launch { drawerState.open() }
                    },
                    onStopAllAndCloseTerminal = { agentViewModel.stopAllAndCloseTerminal() },
                    onOpenSessionInWorkspace = { targetWs, sessionId ->
                        requestWorkspaceNavigation(
                            WorkspaceNavigation(targetWs.ref, targetWs.path, sessionId = sessionId)
                        )
                        navController.popBackStack()
                    },
                    onFollowMovedSession = { targetWs, sessionId ->
                        requestWorkspaceNavigation(
                            WorkspaceNavigation(targetWs.ref, targetWs.path, sessionId = sessionId)
                        )
                    },
                    onSessionsMutated = {
                        agentViewModel.ensureCurrentSessionStillInWorkspace()
                    },
                    onRerunOnboarding = {
                        // 从设置页「重新运行引导」：清状态回 in_progress、激活引导并回聊天页。
                        scope.launch {
                            onboardingRepository.resetToInProgress()
                            onboardingCoordinator.resetAndStart()
                            revealChatOnPhone()
                            navController.navigate("chat") {
                                popUpTo("chat") { inclusive = false }
                            }
                        }
                    },
                    onShowStarPrompt = { starPromptCoordinator.showManual() },
                    onboardingStep = onboardingUiState.step.takeIf { onboardingUiState.active },
                    onOnboardingModelAdded = {
                        if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                            navController.popBackStack()
                            onboardingCoordinator.nextStep()
                        }
                    },
                    onOnboardingDismissFetchDialog = {
                        if (onboardingUiState.active && onboardingUiState.step == OnboardingStep.SIMULATE_FETCH_DIALOG) {
                            onboardingCoordinator.goToStep(OnboardingStep.PROVIDER_FETCH_MODELS)
                        }
                    }
                )
            }
            composable("terminal") { entry ->
                val terminalViewModel: TerminalViewModel = hiltViewModel()
                TerminalScreen(
                    viewModel = terminalViewModel,
                    onNavigateBack = {
                        // 退场期间仍可能收到点击，不能弹出已经成为当前页的聊天首页。
                        if (navController.currentBackStackEntry === entry) {
                            navController.popBackStack()
                        }
                    }
                )
            }
            composable("browser") {
                val browserViewModel: com.aicode.feature.browser.presentation.BrowserViewModel = hiltViewModel()
                BrowserScreen(
                    browserManager = browserViewModel.browserManager,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("git") {
                val gitViewModel: GitViewModel = hiltViewModel()
                GitScreen(
                    viewModel = gitViewModel,
                    onNavigateToCredentials = { navController.navigate("credentials") },
                    onNavigateBack = { navController.popBackStack() },
                    onOpenFile = { path -> openFile(path, 0) }
                )
            }
            composable("credentials") {
                val credentialViewModel: com.aicode.feature.credentials.presentation.CredentialViewModel = hiltViewModel()
                CredentialScreen(
                    viewModel = credentialViewModel,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("plugin_all_tools") {
                val allTools by projectToolsViewModel.activePluginTools.collectAsStateWithLifecycle()
                val tools by projectToolsViewModel.projectTools.collectAsStateWithLifecycle()
                val enabledKeys = remember(tools) { tools.map { it.toolKey }.toSet() }

                AllToolsScreen(
                    availableTools = allTools,
                    enabledToolKeys = enabledKeys,
                    onBack = { navController.popBackStack() },
                    onAddTool = { tool -> projectToolsViewModel.addToolToProject(tool) },
                    onRemoveTool = { tool -> projectToolsViewModel.removeToolFromProject(tool.key) },
                    onViewDetail = { tool ->
                        projectToolsViewModel.selectTool(tool)
                        navController.navigate("plugin_tool_detail/${tool.key}")
                    }
                )
            }
            composable("plugin_tool_detail/{toolKey}") { backStackEntry ->
                val toolKey = backStackEntry.arguments?.getString("toolKey").orEmpty()
                androidx.compose.runtime.LaunchedEffect(toolKey) {
                    projectToolsViewModel.selectToolByKey(toolKey)
                }
                val tool by projectToolsViewModel.selectedTool.collectAsStateWithLifecycle()

                BackHandler { returnFromToolDetail() }
                if (tool != null) {
                    val languageTag = currentLanguageTag()
                    val pageDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    ToolDetailScreen(
                        tool = tool!!,
                        languageTag = languageTag,
                        bridgeFactory = { page, post, onClose ->
                            pluginsViewModel.createWebBridge(
                                page = page,
                                pluginVersion = page.pluginVersion,
                                languageTag = languageTag,
                                theme = { if (pageDark) "dark" else "light" },
                                onClosePage = onClose,
                                post = post
                            )
                        },
                        onBack = returnFromToolDetail
                    )
                } else {
                    ToolUnavailableScreen(onBack = returnFromToolDetail)
                }
            }
        }
    }

    val projectToolsListState = rememberLazyListState()

    val rightDrawerSheet: @Composable () -> Unit = {
        ModalDrawerSheet(
            drawerShape = RectangleShape,
            drawerContainerColor = settingsPageBackground(),
            drawerTonalElevation = 0.dp,
            modifier = Modifier.width(drawerWidth())
        ) {
            val tools by projectToolsViewModel.projectTools.collectAsStateWithLifecycle()
            val activeTools by projectToolsViewModel.activePluginTools.collectAsStateWithLifecycle()
            val toolsMap = remember(activeTools) { activeTools.associateBy { it.key } }

            ProjectToolsDrawer(
                workspacePath = projectToolsViewModel.currentWorkspacePath,
                tools = tools,
                pluginToolsMap = toolsMap,
                listState = projectToolsListState,
                onOpenToolDetail = { tool, item ->
                    reopenRightDrawerOnDetailBack = true
                    scope.launch { rightDrawerState.close() }
                    projectToolsViewModel.selectTool(tool)
                    navController.navigate("plugin_tool_detail/${tool.key}")
                },
                onOpenAllTools = {
                    scope.launch { rightDrawerState.close() }
                    navController.navigate("plugin_all_tools")
                }
            )
        }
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
                    gesturesEnabled = currentRoute == "chat" && paneKind != WorkbenchPaneKind.EDITOR,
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
            gesturesEnabled = (currentRoute == "chat" && paneKind != WorkbenchPaneKind.EDITOR) ||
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
                gesturesEnabled = currentRoute == "chat" && paneKind != WorkbenchPaneKind.EDITOR,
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
            modifier = Modifier.fillMaxSize(),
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

    // 检查更新弹窗（全局宿主：自动检测与关于页手动检查共用，覆盖所有页面）
    val updateCheckState by settingsViewModel.updateCheckState.collectAsStateWithLifecycle()
    val updateCheckVisible by settingsViewModel.updateCheckVisible.collectAsStateWithLifecycle()
    val updateDialogShowing =
        agreementAccepted && !touchLockActive && updateCheckVisible && updateCheckState != UpdateCheckUiState.Idle
    if (updateDialogShowing) {
        val version = remember {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
            }.getOrDefault("unknown")
        }
        UpdateCheckDialog(
            state = updateCheckState,
            currentVersion = version,
            canInstallInApp = settingsViewModel.inAppInstallSupported,
            onDismiss = { settingsViewModel.dismissUpdateCheck() },
            onOpenRelease = { tag ->
                openUrl(context, githubReleaseUrl(tag))
                settingsViewModel.dismissUpdateCheck()
            },
            onDownload = { settingsViewModel.downloadAndInstall() }
        )
    }

    // 求 Star 弹窗（全局宿主：累计前台满 3 小时后触发，点击「下次一定」按 3/7/14 天推迟，仅在 AI 空闲且聊天主界面无抽屉/弹窗时展示）
    val uiGate = StarPromptUiGate(
        agreementAccepted = agreementAccepted,
        onboardingActive = !onboardingChecked || onboardingUiState.active,
        updateDialogVisible = updateDialogShowing,
        pluginActionPending = pendingPluginAction != null,
        activeSlotPageOpen = activeSlotPage != null,
        drawerOpen = (!permanentDrawer && drawerState.isOpen) || rightDrawerState.isOpen,
        touchLockActive = touchLockActive,
        currentRoute = currentRoute
    )
    LaunchedEffect(uiGate) {
        starPromptCoordinator.updateUiGate(uiGate)
    }
    val starPromptVisible by starPromptCoordinator.dialogVisible.collectAsStateWithLifecycle()
    val starPromptManual by starPromptCoordinator.isManualPrompt.collectAsStateWithLifecycle()
    if (starPromptVisible && uiGate.allowsPrompt(manual = starPromptManual)) {
        StarPromptDialog(
            onGoToStar = {
                starPromptCoordinator.onGoToStar()
                openUrl(context, StarPromptCoordinator.GITHUB_REPO_URL)
            },
            onSnooze = { starPromptCoordinator.onSnooze() },
            onDismissForever = { starPromptCoordinator.onDismissForever() }
        )
    }

    // 首次启动引导覆层（覆盖所有路由之上，全程常驻顶层，页面切换平滑过渡绝不闪烁）。
    if (agreementAccepted && onboardingUiState.active && !touchLockActive) {
        OnboardingOverlay(
            stateHolder = onboardingStateHolder,
            coordinator = onboardingCoordinator,
            registry = onboardingRegistry,
            onNextStep = {
                val step = onboardingStateHolder.state.value.step
                when (step) {
                    OnboardingStep.OPEN_SIDEBAR -> {
                        // 大屏侧栏本来就常驻，这里相当于「确保它展开」，不能再往 modal 抽屉里叠一层；
                        // 窄窗才真正拉开抽屉。
                        if (expanded) sidebarCollapsed = false else scope.launch { drawerState.open() }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.ENTER_SETTINGS -> {
                        navController.navigate("settings")
                        scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.CONFIG_PROVIDER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_ADD -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_CONFIG_INFO -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_FETCH_MODELS -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isEmpty()) {
                            settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                        }
                        navController.popBackStack()
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.OPEN_MODEL_PICKER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isNotEmpty()) {
                            agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                        }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SEND_MESSAGE -> {
                        onboardingCoordinator.complete()
                    }
                }
            },
            onTargetClick = {
                val step = onboardingStateHolder.state.value.step
                when (step) {
                    OnboardingStep.OPEN_SIDEBAR -> {
                        // 大屏侧栏本来就常驻，这里相当于「确保它展开」，不能再往 modal 抽屉里叠一层；
                        // 窄窗才真正拉开抽屉。
                        if (expanded) sidebarCollapsed = false else scope.launch { drawerState.open() }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.ENTER_SETTINGS -> {
                        navController.navigate("settings")
                        scope.launch { drawerState.snapTo(DrawerValue.Closed) }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.CONFIG_PROVIDER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_ADD -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_CONFIG_INFO -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.PROVIDER_FETCH_MODELS -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_FETCH_DIALOG -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isEmpty()) {
                            settingsViewModel.saveProvider(current.copy(models = listOf("deepseek-v4-flash")))
                        }
                        navController.popBackStack()
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.OPEN_MODEL_PICKER -> {
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SIMULATE_CHOOSE_MODEL -> {
                        val current = settingsViewModel.providers.value.firstOrNull()
                        if (current != null && current.models.isNotEmpty()) {
                            agentViewModel.setSessionProviderModel(current.id, current.effectiveModel.ifEmpty { current.models.first() })
                        }
                        onboardingCoordinator.nextStep()
                    }
                    OnboardingStep.SEND_MESSAGE -> {
                        onboardingCoordinator.complete()
                    }
                }
            }
        )
    }
    }
    }
}

/** 侧边栏文件页写操作失败提示（新建 / 重命名 / 删除共用）。 */
private fun toastFileOpFailed(context: android.content.Context, messageRes: Int) {
    Toast.makeText(context, context.getString(messageRes), Toast.LENGTH_SHORT).show()
}

/**
 * 聊天区 Markdown 链接处理：把「容器文件路径」链接拦下来交给 [onOpenFile] 打开编辑器，
 * 其余（http/https/mailto 等网址）委托给系统默认 [delegate]（浏览器）。
 *
 * 约定：AI 用 `[显示文本](路径)` 输出可点击路径，路径可带 `:行号` 后缀（如 `~/workspace/a.kt:42`）。
 */
private class FileAwareUriHandler(
    private val delegate: androidx.compose.ui.platform.UriHandler,
    private val onOpenFile: (path: String, line: Int) -> Unit
) : androidx.compose.ui.platform.UriHandler {
    override fun openUri(uri: String) {
        val filePath = asChatFilePath(uri)
        if (filePath == null) {
            delegate.openUri(uri)
            return
        }
        val (path, line) = splitPathAndLine(filePath)
        onOpenFile(path, line)
    }
}

/** 带 `//` 的层级式 scheme：`http://`、`https://`、`file://`、`content://` 等。 */
private val HIERARCHICAL_SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://")

/**
 * 不带 `//` 的网址型 scheme 只能白名单枚举：scheme 语法允许 `.`，因此工作区根目录下的
 * 文件链接 `notes.md:12` 与 `mailto:x` 在语法上无从区分，按「有冒号即网址」判定会让
 * 这类链接被丢给浏览器而点不开。
 */
private val OPAQUE_URL_SCHEME = Regex(
    "^(mailto|tel|sms|smsto|geo|data|market|intent|about|javascript):",
    RegexOption.IGNORE_CASE
)

private val TRAILING_LINE = Regex("^(.*):(\\d+)$")

/** 文件树里点击即在内置查看器预览的图片格式（与 sendFile 的图片判定一致）。 */
private val PREVIEWABLE_IMAGE_EXTS = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp")

/** 文件树里点击即调系统安装器的安装包格式。 */
private val INSTALLABLE_APK_EXTS = setOf("apk", "apks", "xapk")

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

/** 聊天区链接目标 → 归一化后的文件路径；判定为网址（非 `file` scheme）时返回 null。 */
internal fun asChatFilePath(uri: String): String? {
    val hierarchical = HIERARCHICAL_SCHEME.find(uri)?.groupValues?.get(1)?.lowercase()
    return when {
        hierarchical == "file" -> android.net.Uri.decode(uri.removePrefix("file://"))
        hierarchical != null -> null // http/https/content 等交给系统
        OPAQUE_URL_SCHEME.containsMatchIn(uri) -> null // mailto/tel 等
        else -> uri // 容器绝对路径或相对工作区路径，含 `notes.md:12` 这种纯文件名
    }
}

/** 拆出可选的 `:行号` 后缀；无则行号为 0。 */
internal fun splitPathAndLine(path: String): Pair<String, Int> {
    val cleaned = path.substringBefore('#').trim()
    val m = TRAILING_LINE.find(cleaned) ?: return cleaned to 0
    return m.groupValues[1] to (m.groupValues[2].toIntOrNull() ?: 0)
}
