package com.aicode

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import androidx.work.Configuration
import androidx.hilt.work.HiltWorkerFactory
import com.aicode.core.net.AppProxy
import com.aicode.core.ui.ThumbnailCache
import com.aicode.core.util.AILogger
import com.aicode.core.util.FileLogger
import com.aicode.core.ui.trimLatexBitmapMemoryCache
import com.aicode.feature.editor.domain.lsp.LspCoordinator
import com.aicode.feature.plugin.presentation.PluginDevDebugServer
import com.aicode.feature.plugin.presentation.PluginWebViewCache
import com.aicode.feature.plugin.presentation.PluginWebViewFactory
import com.aicode.feature.settings.presentation.component.trimSponsorImageMemoryCache
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.agent.presentation.run.ExecutionBackendSwitchCoordinator
import com.aicode.feature.agent.domain.mcp.McpManager
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginExecutionBackendRegistrar
import com.aicode.feature.plugin.runtime.PluginHookDispatcher
import com.aicode.feature.plugin.runtime.PluginObservationEvents
import com.aicode.feature.plugin.runtime.PluginToolManager
import com.aicode.feature.plugin.runtime.PluginWorkflowRegistrar
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LanguageSettingsRepository
import com.aicode.feature.settings.data.repository.LogSettingsRepository
import com.aicode.feature.settings.data.repository.ProxySettingsRepository
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.terminal.service.TerminalKeepaliveService
import com.aicode.init.AgentRuntimeInitStep
import com.aicode.init.BouncyCastleInitStep
import com.aicode.init.BuiltinAssetsInitStep
import com.aicode.init.CrashReportInitStep
import com.aicode.init.CrashStateResetStep
import com.aicode.init.CredentialBridgeInitStep
import com.aicode.init.DataMigrationInitStep
import com.aicode.init.ExecutionBackendInitStep
import com.aicode.init.KeepaliveInitStep
import com.aicode.init.LogSettingsInitStep
import com.aicode.init.NotificationInitStep
import com.aicode.init.PermissionRulesInitStep
import com.aicode.init.PluginWarmupInitStep
import com.aicode.init.ProxyInitStep
import com.aicode.init.RemoteCatalogInitStep
import com.aicode.init.RemoteSshInitStep
import com.aicode.init.WorkspaceModeInitStep
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import javax.inject.Inject

@HiltAndroidApp
class AIEditorApp : Application(), Configuration.Provider {

    companion object {
        const val TAG = "AIEditorApp"
        val processInstanceId: Long = System.nanoTime()
        const val LANG_PREFS = "language_prefs_sync"
        const val LANG_KEY = "language_tag"
        /** 崩溃堆栈经 Intent extra 传递，超出 Binder 上限会抛异常，需截断。 */
        const val MAX_CRASH_STACK_CHARS = 50_000
        private const val CRASH_PREFS = "crash_state"
        private const val KEY_CRASH_UI_SHOWING = "crash_ui_showing"
        private const val KEY_LAST_CRASH_TIME = "last_crash_time"
        private const val KEY_CRASH_COUNT = "crash_count"
        /** 10 秒内的连续崩溃视为密集崩溃。 */
        private const val CRASH_RESET_WINDOW_MS = 10_000L
        /** 密集崩溃达到 3 次触发硬熔断退出，杜绝死循环。 */
        private const val MAX_CONSECUTIVE_CRASHES = 3
        /** SSH 连接期间在保活服务里的会话 key。 */
        private const val SSH_KEEPALIVE_SESSION_KEY = "ssh"

        /** 当前导航路由（MainActivity 写入），崩溃时随报告带出，用于定位崩溃页面。 */
        @Volatile
        var currentRoute: String? = null

        /** 当前工作区模式（本地 PRoot / 远程 SSH），崩溃时随报告带出。 */
        @Volatile
        var currentWorkspaceMode: String? = null

        /** 重置崩溃状态（主进程健康运行或用户主动从错误页重启时调用）。 */
        fun resetCrashState(context: android.content.Context) {
            context.getSharedPreferences(CRASH_PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CRASH_UI_SHOWING)
                .remove(KEY_CRASH_COUNT)
                .remove(KEY_LAST_CRASH_TIME)
                .apply()
        }

        /** 向后兼容的旧别名，保留供外部调用。 */
        fun resetCrashUiFlag(context: android.content.Context) {
            resetCrashState(context)
        }

        /** 兼容获取当前进程名。 */
        fun getProcessNameCompat(context: android.content.Context): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Shizuku 的 shell 进程里 ActivityThread 不是常规初始化，这里可能为 null 或抛异常。
                runCatching { Application.getProcessName() }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { return it }
            }
            return runCatching {
                val cmdline = java.io.File("/proc/self/cmdline")
                if (cmdline.exists()) {
                    cmdline.readText().trim().trim { it <= ' ' || it == '\u0000' }
                } else null
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: runCatching {
                    val activityThread = Class.forName("android.app.ActivityThread")
                    val method = activityThread.getMethod("currentProcessName")
                    method.invoke(null) as? String
                }.getOrNull()
                ?: context.packageName
        }

        /** 判断当前进程是否为专门渲染崩溃错误页的子进程。 */
        fun isCrashProcess(context: android.content.Context): Boolean =
            getProcessNameCompat(context).endsWith(":crash")

        /** Shizuku UserService 进程名后缀，与 ShizukuManager 的 processNameSuffix 一致。 */
        private const val SHIZUKU_USER_SERVICE_SUFFIX = ":shizuku_shell"

        /** 判断当前进程是否为 Shizuku 拉起 UserService 的 shell 进程。 */
        fun isShizukuUserServiceProcess(context: Context): Boolean {
            if (getProcessNameCompat(context).endsWith(SHIZUKU_USER_SERVICE_SUFFIX)) return true
            // 该进程由 app_process 启动，进程名可能只体现在 cmdline 里。
            return runCatching { File("/proc/self/cmdline").readText() }
                .getOrDefault("")
                .contains(SHIZUKU_USER_SERVICE_SUFFIX)
        }

        /** 采集当前进程堆与 PSS 内存摘要，供崩溃上报及生命周期销毁排查复用。 */
        fun collectMemorySummary(context: Context): String = runCatching {
            val runtime = Runtime.getRuntime()
            val maxMb = runtime.maxMemory() / 1024 / 1024
            val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024
            val am = context.getSystemService(ACTIVITY_SERVICE) as ActivityManager
            val pssMb = runCatching {
                am.getProcessMemoryInfo(intArrayOf(Process.myPid())).firstOrNull()?.totalPss?.toLong()?.div(1024)
            }.getOrNull()
            buildString {
                append("heap ").append(usedMb).append('/').append(maxMb).append("MB")
                if (pssMb != null) append(", PSS ").append(pssMb).append("MB")
                append(", memoryClass ").append(am.memoryClass).append("MB")
                append(", lowRam ").append(am.isLowRamDevice)
            }
        }.getOrDefault("unavailable")
    }

    override fun attachBaseContext(base: android.content.Context) {
        if (isShizukuUserServiceProcess(base)) {
            // Shizuku 的 UserService 进程（shell 侧 app_process）没有主 Looper，也写不了应用私有目录，
            // 这里任何一步初始化抛异常都会让进程直接退出，客户端只表现为「绑定 Shizuku 服务超时」。
            super.attachBaseContext(base)
            return
        }
        // 最早入口：在任何 Hilt 注入/业务初始化之前就绪日志与崩溃落盘。
        // 启动早期（如 Hilt 注入链实例化 @Singleton 工具）的崩溃若发生在 FileLogger 初始化之前
        // 会不留任何痕迹，故把日志与全局崩溃处理器提到 attachBaseContext 最前。
        FileLogger.init(base)
        AILogger.init(base)
        installCrashHandler()
        // 全局代理入口：必须在任何 Hilt 注入 / OkHttpClient 构建之前设置，
        // 使 App 侧全部 HTTP 链路（对话、MCP、更新检查等）按需走全局/提供商代理。
        // 用 base 而非下文才定义的局部 context：attachBaseContext 阶段 base 即合法 Context。
        AppProxy.applyGlobal(base) { ProxySettingsRepository.readConfig(it) }
        val tag = base.getSharedPreferences(LANG_PREFS, android.content.Context.MODE_PRIVATE)
            .getString(LANG_KEY, null)
        val context = if (tag.isNullOrBlank()) {
            base
        } else {
            val config = android.content.res.Configuration(base.resources.configuration)
            config.setLocale(java.util.Locale.forLanguageTag(tag))
            base.createConfigurationContext(config)
        }
        super.attachBaseContext(context)
    }

    /** Hilt 字段注入：在 [onCreate] 的 super 调用后即可用。 */
    @Inject
    lateinit var logSettings: LogSettingsRepository

    /** 后台保活开关持久化。 */
    @Inject
    lateinit var keepaliveSettings: KeepaliveSettingsRepository

    /** WorkManager Worker 工厂：使 @HiltWorker（KeepaliveWorker）能注入依赖。 */
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /** MCP 生命周期总管：启动即连接已配置的远程 server。 */
    @Inject
    lateinit var mcpManager: McpManager

    /** 插件 AI 工具注册器：启动即把生效插件声明的工具同步进 ToolRegistry。 */
    @Inject
    lateinit var pluginToolManager: PluginToolManager

    @Inject
    lateinit var pluginDevDebugServer: PluginDevDebugServer

    /** 插件启动 hook：派发 app.started，拉起声明该事件的插件进程。 */
    @Inject
    lateinit var pluginHookDispatcher: PluginHookDispatcher

    @Inject
    lateinit var pluginObservations: PluginObservationEvents

    @Inject
    lateinit var sessionUseCase: com.aicode.feature.agent.domain.session.SessionUseCase

    /** MCP 配置仓库：启动即监听 mcp.json 外部直接编辑，改动数秒内刷新列表并触发重连。 */
    @Inject
    lateinit var mcpConfigRepository: com.aicode.feature.agent.domain.mcp.McpConfigRepository

    /** 工具授权规则仓库：启动即监听 permissions.json 外部直接编辑，改动数秒内刷新规则。 */
    @Inject
    lateinit var permissionRulesRepository: com.aicode.feature.agent.domain.permission.PermissionRulesRepository

    /** 技能配置仓库：启动即监听技能目录与 skills.json 外部变更，改动数秒内刷新技能列表。 */
    @Inject
    lateinit var skillConfigRepository: com.aicode.feature.agent.domain.skill.SkillConfigRepository

    /** 旧 Room git 凭据一次性迁移器：启动即把旧表数据写入 git-credentials 文件后删表（真源已迁到文件）。 */
    @Inject
    lateinit var legacyCredentialMigrator: com.aicode.feature.credentials.data.LegacyCredentialMigrator

    /** 敏感字段加密迁移器：启动即把历史明文的 API Key/密码/私钥文件加密回写（幂等）。 */
    @Inject
    lateinit var secretEncryptionMigrator: com.aicode.feature.settings.data.SecretEncryptionMigrator

    /** git 凭据仓库：启动即把旧版明文凭据文件迁移为编码格式。 */
    @Inject
    lateinit var fileCredentialRepository: com.aicode.feature.credentials.data.repository.FileCredentialRepository

    /** GitHub 加速镜像配置：启动即把旧的两处镜像设置合并为唯一配置。 */
    @Inject
    lateinit var githubMirrorSettingsRepository: com.aicode.feature.settings.data.repository.GitHubMirrorSettingsRepository

    /** 三端 git 缺凭据的统一弹窗桥：监听容器内 credential helper 经文件 IPC 发来的未登录请求，
     *  暴露 StateFlow 供全局弹窗回填后回喂 git。必须在主线程启动（FileObserver 绑定主 Looper）。 */
    @Inject
    lateinit var credentialRequestBridge: com.aicode.feature.credentials.data.CredentialRequestBridge

    /** 执行模式仓库（本地 PRoot / 远程 SSH）。 */
    @Inject
    lateinit var executionModeRepository: com.aicode.feature.execution.domain.ExecutionModeStore

    @Inject
    lateinit var containerSettingsRepository: com.aicode.feature.execution.domain.ContainerSettings

    /** 应用语言偏好仓库：持久化用户选择的语言，供 attachBaseContext 同步读取。 */
    @Inject
    lateinit var languageSettings: LanguageSettingsRepository

    /** 执行模式同步缓存：启动时从 DataStore 读首帧注入 DI。 */
    @Inject
    lateinit var executionModeHolder: com.aicode.feature.execution.domain.ExecutionModeHolder

    /** 全局执行后端注册表：维护内置与插件动态注册的执行后端及当前激活项。 */
    @Inject
    lateinit var executionBackendRegistry: ExecutionBackendRegistry

    /** 插件执行后端注册器：负责将已激活插件声明的执行后端同步到注册表。 */
    @Inject
    lateinit var pluginExecutionBackendRegistrar: PluginExecutionBackendRegistrar

    @Inject
    lateinit var executionBackendSwitchCoordinator: ExecutionBackendSwitchCoordinator

    /** 插件工作流注册器：负责将已激活插件声明的工作流同步到注册表。 */
    @Inject
    lateinit var pluginWorkflowRegistrar: PluginWorkflowRegistrar

    /** 插件外部会话服务：负责同步已激活插件声明的外部会话源到内存存储。 */
    @Inject
    lateinit var externalSessionService: com.aicode.feature.plugin.runtime.ExternalSessionService

    /** 插件管理器：用于监听插件启停、安装与卸载变化并同步执行后端。 */
    @Inject
    lateinit var pluginManager: PluginManager

    /** 本地 LSP 会话编排：低内存时才解析；正常会话生命周期由编辑器持有。 */
    @Inject
    lateinit var lspCoordinator: dagger.Lazy<LspCoordinator>

    /** 远程 SSH 连接管理器：远程模式下启动即用配置建立连接。 */
    @Inject
    lateinit var remoteSshConnection: com.aicode.feature.execution.domain.RemoteSshConnection

    /** 全局网络可用性监听：网络恢复/切换链路时驱动即时重连。 */
    @Inject
    lateinit var networkConnectivityObserver: com.aicode.core.net.NetworkConnectivityObserver

    @Inject
    lateinit var remoteTerminalSessionManager: com.aicode.feature.terminal.domain.RemoteTerminalSessionManager

    /** 当前激活 profile 的连接配置解析器：连接/profile/模式变化时驱动重连。 */
    @Inject
    lateinit var activeRemoteConnectionResolver: com.aicode.feature.execution.domain.ActiveRemoteConnectionResolver

    /** 工作区仓库：SSH 重连成功后重新加载工作区。 */
    @Inject
    lateinit var workspaceRepository: com.aicode.feature.workspace.domain.repository.WorkspaceRepository

    /** 连接与同步仓库：注入以在启动早期创建 @Singleton 实例，其内部跟随当前工作区自动连接/断开挂载。 */
    @Inject
    lateinit var remoteRepository: com.aicode.feature.workspace.domain.repository.RemoteRepository

    /** 模型元数据服务：启动即异步从本仓库拉取模型目录（12h 缓存，失败静默，兜底内置数据）。 */
    @Inject
    lateinit var modelMetadataService: ModelMetadataService

    /** 可下载镜像目录：启动即异步从仓库 data 分支拉取最新版本清单（12h 缓存，失败静默，兜底内置 assets）。 */
    @Inject
    lateinit var containerImageCatalog: com.aicode.feature.execution.domain.ContainerImageCatalog

    /** 提供商级代理注册表：启动即构建 provider→代理 索引，供 AppProxy 按 target host 分派。 */
    @Inject
    lateinit var providerProxyRegistry: com.aicode.feature.settings.data.repository.ProviderProxyRegistry

    /** 进程级 AI 执行器：启动即接管运行态与订阅，Activity 被回收后任务继续。 */
    @Inject
    lateinit var agentRunManager: com.aicode.feature.agent.presentation.run.AgentRunManager

    /** 长驻作用域：持续把持久化的日志等级同步到 FileLogger。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sshKeepaliveLock = Any()
    @Volatile
    private var sshKeepaliveHeld = false

    override fun onCreate() {
        if (isCrashProcess(this)) {
            // 崩溃错误页运行在独立 :crash 进程中。
            // 坚决不执行 super.onCreate()（避免触发 Hilt 的 @Inject 字段注入与隐式业务类加载），
            // 也坚决不启动主进程业务协程、数据库访问或常驻服务，使错误页拥有纯净轻量的渲染环境。
            return
        }
        if (isShizukuUserServiceProcess(this)) {
            // Shizuku 在 shell（uid 2000）进程里实例化本 Application 后才拉起 UserService。
            // 该进程没有主 Looper、也访问不到应用私有目录，跑完整初始化会直接把 UserService 弄挂，
            // 客户端只表现为「绑定 Shizuku 服务超时」。UserService 自身只用 ProcessBuilder，不需要这些初始化。
            return
        }
        super.onCreate()
        listOf(
            AgentRuntimeInitStep(),
            CrashReportInitStep(appScope, CRASH_PREFS, KEY_LAST_CRASH_TIME, CRASH_RESET_WINDOW_MS),
            ProxyInitStep(),
            BouncyCastleInitStep(appScope),
            NotificationInitStep(),
            CredentialBridgeInitStep(),
            BuiltinAssetsInitStep(appScope),
            DataMigrationInitStep(appScope),
            RemoteCatalogInitStep(appScope),
            LogSettingsInitStep(appScope),
            ExecutionBackendInitStep(appScope),
            RemoteSshInitStep(appScope),
            KeepaliveInitStep(appScope),
            PluginWarmupInitStep(appScope),
            PermissionRulesInitStep(appScope),
            WorkspaceModeInitStep(appScope),
            CrashStateResetStep(appScope),
        ).forEach { it.execute(this) }
        // 语言切换由 MainActivity 的 attachBaseContext + recreate() 统一管理。
        // MainActivity 继承 ComponentActivity（非 AppCompatActivity），
        // AppCompatDelegate.setApplicationLocales 的自动 recreate 不生效，
        // 且两者同时设置 locale 会竞争导致偶发语言错乱。
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isCrashProcess(this)) return
        val lowMemoryPressure = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        val uiHidden = level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        if (!lowMemoryPressure && !uiHidden) return

        PluginWebViewCache.trimIdle()
        PluginWebViewFactory.clearResourceCache()
        ThumbnailCache.trim(clearAll = lowMemoryPressure)
        trimLatexBitmapMemoryCache(clearAll = lowMemoryPressure)
        trimSponsorImageMemoryCache(clearAll = lowMemoryPressure)
        if (lowMemoryPressure) {
            lspCoordinator.get().onLowMemory()
            FileLogger.i(TAG, "onTrimMemory level=$level, mem=${collectMemorySummary(this)}")
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (isCrashProcess(this)) return
        PluginWebViewCache.trimIdle()
        PluginWebViewFactory.clearResourceCache()
        ThumbnailCache.trim(clearAll = true)
        trimLatexBitmapMemoryCache(clearAll = true)
        trimSponsorImageMemoryCache(clearAll = true)
        lspCoordinator.get().onLowMemory()
        FileLogger.i(TAG, "onLowMemory, mem=${collectMemorySummary(this)}")
    }

    /**
     * 根据当前 SSH 连接态同步保活会话登记。登记按 key 幂等：服务未运行说明上次请求被后台启动限制拒绝，
     * 每次（包括从后台回到前台时）重发即可补上，不会重复计数。
     */
    internal fun syncSshKeepalive() {
        val connected = remoteSshConnection.connectionState.value ==
            com.aicode.feature.execution.domain.ConnectionState.CONNECTED
        synchronized(sshKeepaliveLock) {
            if (connected && (!sshKeepaliveHeld || !TerminalKeepaliveService.isRunning(this))) {
                TerminalKeepaliveService.startSession(this, SSH_KEEPALIVE_SESSION_KEY)
                sshKeepaliveHeld = true
            } else if (!connected && sshKeepaliveHeld) {
                TerminalKeepaliveService.stopSession(this, SSH_KEEPALIVE_SESSION_KEY)
                sshKeepaliveHeld = false
            }
        }
    }

    /** HiltWorkerFactory：@HiltWorker 的 Worker 经此工厂创建，才能注入 Repository。 */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    /**
     * 捕获未处理异常：落盘后拉起全屏错误页（展示崩溃详情、支持复制），
     * 随即杀掉进程让系统重启并恢复错误页。
     *
     * 必须杀进程：主线程崩溃后其 Looper 已死，不杀进程则错误页窗口虽出现
     * 但 onCreate 永不执行（白屏），最终被系统当 ANR 杀掉。杀掉后 AMS 检测到
     * 进程死在 Activity 创建途中，会自动重启进程并恢复 CrashActivity，
     * 新进程主线程健康，错误页才能正常渲染。
     *
     * 防递归：错误页自身崩溃时落盘标志仍在，直接交回系统默认处理器，避免无限重启。
     */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val isCrash = isCrashProcess(this)
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            val processName = getProcessNameCompat(this)
            FileLogger.e("CRASH", "线程 ${thread.name} 未捕获异常 (进程=$processName)", throwable)
            // 崩溃前同步 flush 缓冲日志，避免最后一段（含本行错误）留在内存中丢失。
            FileLogger.flushSync()

            // 1. 若 :crash 进程自身发生异常：交回系统默认处理器并彻底退出，绝不二次拉起错误页
            if (isCrash) {
                FileLogger.e(TAG, "崩溃错误页进程发生异常，强制终止进程，避免递归")
                previous?.uncaughtException(thread, throwable)
                Process.killProcess(Process.myPid())
                return@setDefaultUncaughtExceptionHandler
            }

            // 2. 主进程崩溃：检查崩溃频次与状态，防止死循环无限拉起
            val prefs = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
            val isUiShowing = prefs.getBoolean(KEY_CRASH_UI_SHOWING, false)
            val lastCrashTime = prefs.getLong(KEY_LAST_CRASH_TIME, 0L)
            val now = System.currentTimeMillis()
            val recentCrashCount = if (now - lastCrashTime < CRASH_RESET_WINDOW_MS) {
                prefs.getInt(KEY_CRASH_COUNT, 0) + 1
            } else {
                1
            }
            prefs.edit()
                .putLong(KEY_LAST_CRASH_TIME, now)
                .putInt(KEY_CRASH_COUNT, recentCrashCount)
                .apply()

            // 熔断保护：错误页正在展示又发生崩溃，或短时间内连续崩溃达到阈值
            if (isUiShowing || recentCrashCount >= MAX_CONSECUTIVE_CRASHES) {
                FileLogger.e(TAG, "触发崩溃熔断保护 (isUiShowing=$isUiShowing, count=$recentCrashCount)，终止自启交由系统处理")
                previous?.uncaughtException(thread, throwable)
                Process.killProcess(Process.myPid())
                return@setDefaultUncaughtExceptionHandler
            }

            prefs.edit().putBoolean(KEY_CRASH_UI_SHOWING, true).apply()
            try {
                startActivity(
                    Intent(this, CrashActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                        putExtra(CrashActivity.EXTRA_THREAD_NAME, thread.name)
                        putExtra(CrashActivity.EXTRA_STACK, stackTraceOf(throwable))
                        putExtra(CrashActivity.EXTRA_SCREEN, currentRoute)
                        putExtra(CrashActivity.EXTRA_WORKSPACE_MODE, currentWorkspaceMode)
                        putExtra(CrashActivity.EXTRA_MEMORY, memorySummary())
                    }
                )
            } catch (t: Throwable) {
                // 错误页启动失败（如系统限制）：交回默认处理器，不让崩溃被吞掉
                FileLogger.e(TAG, "启动崩溃错误页失败", t)
                prefs.edit().remove(KEY_CRASH_UI_SHOWING).apply()
                previous?.uncaughtException(thread, throwable)
                return@setDefaultUncaughtExceptionHandler
            }
            Process.killProcess(Process.myPid())
        }
    }

    /**
     * 崩溃进程的内存快照，随报告带出。必须在主进程采集——错误页跑在 :crash 独立进程，
     * 在那里读到的只是汇报进程的堆，对定位 OOM 无意义。
     */
    private fun memorySummary(): String = collectMemorySummary(this)

    private fun stackTraceOf(throwable: Throwable): String {
        val sw = java.io.StringWriter()
        throwable.printStackTrace(java.io.PrintWriter(sw))
        val text = sw.toString()
        return if (text.length > MAX_CRASH_STACK_CHARS) {
            text.take(MAX_CRASH_STACK_CHARS) + "\n...[truncated]"
        } else {
            text
        }
    }
}
