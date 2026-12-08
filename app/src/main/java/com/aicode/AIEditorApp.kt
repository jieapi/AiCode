package com.aicode

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.app.NotificationChannel
import android.app.NotificationManager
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
import com.aicode.core.util.TombstoneParser
import com.aicode.feature.agent.presentation.component.trimLatexBitmapMemoryCache
import com.aicode.feature.editor.domain.lsp.LspCoordinator
import com.aicode.feature.plugin.presentation.PluginWebViewCache
import com.aicode.feature.plugin.presentation.PluginWebViewFactory
import com.aicode.feature.settings.presentation.component.trimSponsorImageMemoryCache
import net.schmizz.sshj.common.SecurityUtils
import com.aicode.feature.agent.domain.container.BuiltinDocsSync
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ExecutionBackendRegistry
import com.aicode.feature.agent.presentation.run.ExecutionBackendSwitchCoordinator
import com.aicode.feature.agent.domain.container.RemoteSshConnection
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
import com.aicode.feature.settings.data.remote.ModelMetadataService
import com.aicode.feature.terminal.domain.KeepaliveWorker
import com.aicode.feature.terminal.domain.TerminalKeepaliveService
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        /** ApplicationExitInfo 增量游标：已处理过的最大退出时间戳，避免重复上报历史退出。 */
        private const val KEY_LAST_EXIT_TIMESTAMP = "last_exit_timestamp"
        /** ApplicationExitInfo 读取的历史退出记录条数上限。 */
        private const val MAX_EXIT_RECORDS = 20
        /** 单条退出 trace 落盘时保留的字节上限（按字节截断，避免超大 trace 撑爆内存）。 */
        private const val TRACE_HEAD_BYTES = 16 * 1024

        /** 崩溃 tombstone 落盘目录保留的文件数上限（超出则删除最旧的）。 */
        private const val MAX_CRASH_TRACE_FILES = 20
        /**
         * 无 Java 异常、只能靠 ApplicationExitInfo 补记的退出原因（API 30+）。
         * 不包含 REASON_CRASH（Java 崩溃已由 installCrashHandler + CrashActivity 完整记录）。
         */
        private val ABNORMAL_EXIT_REASONS = setOf(
            ApplicationExitInfo.REASON_CRASH_NATIVE,
            ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            ApplicationExitInfo.REASON_SIGNALED
        )
        /** 10 秒内的连续崩溃视为密集崩溃。 */
        private const val CRASH_RESET_WINDOW_MS = 10_000L
        /** 密集崩溃达到 3 次触发硬熔断退出，杜绝死循环。 */
        private const val MAX_CONSECUTIVE_CRASHES = 3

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
        AppProxy.applyGlobal(base)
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

    /** 三端 git 缺凭据的统一弹窗桥：监听容器内 credential helper 经文件 IPC 发来的未登录请求，
     *  暴露 StateFlow 供全局弹窗回填后回喂 git。必须在主线程启动（FileObserver 绑定主 Looper）。 */
    @Inject
    lateinit var credentialRequestBridge: com.aicode.feature.credentials.data.CredentialRequestBridge

    /** 执行模式仓库（本地 PRoot / 远程 SSH）。 */
    @Inject
    lateinit var executionModeRepository: com.aicode.feature.settings.data.repository.ExecutionModeRepository

    @Inject
    lateinit var containerSettingsRepository: com.aicode.feature.settings.data.repository.ContainerSettingsRepository

    /** 应用语言偏好仓库：持久化用户选择的语言，供 attachBaseContext 同步读取。 */
    @Inject
    lateinit var languageSettings: LanguageSettingsRepository

    /** 执行模式同步缓存：启动时从 DataStore 读首帧注入 DI。 */
    @Inject
    lateinit var executionModeHolder: com.aicode.feature.settings.data.repository.ExecutionModeHolder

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
    lateinit var remoteSshConnection: com.aicode.feature.agent.domain.container.RemoteSshConnection

    /** 全局网络可用性监听：网络恢复/切换链路时驱动即时重连。 */
    @Inject
    lateinit var networkConnectivityObserver: com.aicode.core.net.NetworkConnectivityObserver

    @Inject
    lateinit var remoteTerminalSessionManager: com.aicode.feature.terminal.domain.RemoteTerminalSessionManager

    /** 当前激活 profile 的连接配置解析器：连接/profile/模式变化时驱动重连。 */
    @Inject
    lateinit var activeRemoteConnectionResolver: com.aicode.feature.agent.domain.container.ActiveRemoteConnectionResolver

    /** 工作区仓库：SSH 重连成功后重新加载工作区。 */
    @Inject
    lateinit var workspaceRepository: com.aicode.feature.workspace.data.repository.WorkspaceRepository

    /** 连接与同步仓库：注入以在启动早期创建 @Singleton 实例，其内部跟随当前工作区自动连接/断开挂载。 */
    @Inject
    lateinit var remoteRepository: com.aicode.feature.workspace.domain.repository.RemoteRepository

    /** 模型元数据服务：启动即异步从本仓库拉取模型目录（12h 缓存，失败静默，兜底内置数据）。 */
    @Inject
    lateinit var modelMetadataService: ModelMetadataService

    /** 可下载镜像目录：启动即异步从仓库 data 分支拉取最新版本清单（12h 缓存，失败静默，兜底内置 assets）。 */
    @Inject
    lateinit var containerImageCatalog: com.aicode.feature.agent.domain.container.ContainerImageCatalog

    /** 提供商级代理注册表：启动即构建 provider→代理 索引，供 AppProxy 按 target host 分派。 */
    @Inject
    lateinit var providerProxyRegistry: com.aicode.feature.settings.data.repository.ProviderProxyRegistry

    /** 进程级 AI 执行器：启动即接管运行态与订阅，Activity 被回收后任务继续。 */
    @Inject
    lateinit var agentRunManager: com.aicode.feature.agent.presentation.run.AgentRunManager

    /** 长驻作用域：持续把持久化的日志等级同步到 FileLogger。 */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val docsSnapshotMutex = Mutex()
    private var docsSnapshot: BuiltinDocsSync.Snapshot? = null
    private val docsSyncLock = Any()
    private var docsSyncJob: Job? = null
    private var docsSyncTarget: RemoteSshConnection.DocsSyncTarget? = null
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
        agentRunManager.start()
        logDeviceInfo()
        // 补记 Java 未捕获异常处理器覆盖不到的异常退出（native 崩溃 / ANR / 低内存被杀 / 被信号杀死）。
        appScope.launch { reportAbnormalExits() }
        // 把提供商级代理注册表挂到 AppProxy（applyGlobal 已在 attachBaseContext 完成），
        // 此后按目标 host 分派 provider 专属代理；无 provider 配置时回退全局代理。
        AppProxy.registerProviderProxyRegistry(providerProxyRegistry)
        // 注册完整版 BouncyCastle 放后台 IO 协程，避免在主线程加载大量密码学类阻塞首屏；
        // 远程 SSH 连接在 appScope 中执行，使用前完成注册即可。
        appScope.launch(Dispatchers.IO) {
            registerBouncyCastle()
        }
        createNotificationChannels()
        // 启动凭据请求监听：容器内 credential helper 写来的 cred-req-* → 全局弹窗回填 → 回喂 git 续跑。
        credentialRequestBridge.start()
        // 启动即把最新的内置指南手册提取到私有配置目录
        appScope.launch {
            ContainerInstaller.extractDocs(this@AIEditorApp)
        }
        // 启动即把内置提示词全量释放到 ~/.aicode/prompts/（覆盖式，随 App 升级更新）；
        // 用户自定义覆盖放在 ~/.aicode/prompts.custom/，同名即覆盖，不被升级覆盖。
        appScope.launch {
            ContainerInstaller.extractPrompts(this@AIEditorApp)
        }
        // 启动即释放套餐余量示例脚本等内置脚本到 ~/.aicode/scripts/
        appScope.launch {
            ContainerInstaller.extractScripts(this@AIEditorApp)
        }
        // 启动即释放内置子代理定义（Explore）到 ~/.aicode/agents/；已存在不覆盖，用户改过或删掉都不会被升级拉回。
        appScope.launch {
            ContainerInstaller.extractAgents(this@AIEditorApp)
        }
        // 启动即把旧 Room git 凭据一次性迁移到 git-credentials 文件（真源已迁到文件，删表由迁移器完成）。
        appScope.launch {
            legacyCredentialMigrator.migrateIfNeeded()
        }
        // 启动即把历史明文的敏感字段（API Key、密码、私钥文件）加密回写。
        appScope.launch {
            secretEncryptionMigrator.migrateIfNeeded()
        }
        // 启动即把旧版明文的 git 凭据文件迁移为编码格式。
        appScope.launch {
            fileCredentialRepository.migrateToEncoded()
        }
        // 启动即异步刷新本仓库模型元数据（12h 缓存；失败静默，resolve 兜底内置 assets 数据）。
        appScope.launch {
            modelMetadataService.refreshFromNetworkIfStale()
        }
        // 启动即异步刷新仓库 providers.json 预设（12h 缓存；失败静默，兜底本地磁盘与内置 assets）。
        appScope.launch {
            com.aicode.feature.settings.data.local.ProviderPresetLibrary.refreshFromNetworkIfStale(this@AIEditorApp)
        }
        // 启动即异步刷新可下载镜像目录（12h 缓存；失败静默，兜底本地磁盘与内置 assets）。
        // 目的是让「上游发了安全补丁」不必等 App 发版就能在下载列表里看到。
        appScope.launch {
            containerImageCatalog.refreshFromNetworkIfStale()
        }
        // 启动即加载持久化等级，并随设置页改动实时生效（唯一同步点）。
        appScope.launch {
            logSettings.levelFlow.collectLatest {
                FileLogger.setMinLevel(it)
                AILogger.setMinLevel(it)
            }
        }
        // 启动时先同步已安装插件声明的执行后端，再从 DataStore 恢复上次激活的后端 ID
        //（ExecutionModeHolder 会跟随 ExecutionBackendRegistry.activeBackendId 自动同步）。
        // 之后持续监听插件启停/安装/卸载变化，刷新后端列表并在当前后端失效回退时回写持久化。
        appScope.launch {
            pluginExecutionBackendRegistrar.syncAll()
            val savedBackendId = executionModeRepository.activeBackendIdFlow.first()
            val applied = executionBackendRegistry.setActiveBackend(savedBackendId)
            if (!applied) {
                executionModeRepository.setActiveBackendId(executionBackendRegistry.currentBackend().id)
            }
            pluginManager.plugins.drop(1).collect {
                val activeBefore = executionBackendRegistry.currentBackend()
                pluginExecutionBackendRegistrar.syncAll { backend ->
                    executionBackendSwitchCoordinator.cleanup(backend)
                }
                val activeAfter = executionBackendRegistry.currentBackend()
                if (activeBefore.id != activeAfter.id) {
                    executionModeRepository.setActiveBackendId(activeAfter.id)
                }
            }
        }
        // 启动时同步已安装插件声明的工作流与外部会话源，并持续监听插件启停/安装/卸载变化。
        appScope.launch {
            pluginWorkflowRegistrar.syncAll()
            externalSessionService.syncDeclaredSources()
            pluginManager.plugins.drop(1).collect {
                pluginWorkflowRegistrar.syncAll()
                externalSessionService.syncDeclaredSources()
            }
        }
        appScope.launch {
            containerSettingsRepository.activeProfileFlow.distinctUntilChanged().collect { profile ->
                if (profile.mode == com.aicode.feature.settings.data.repository.ExecutionMode.LOCAL_PROOT) {
                    executionBackendRegistry.updateBuiltinInstance(
                        ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID,
                        profile.id
                    )
                    executionBackendRegistry.refreshBuiltinInstance(
                        ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
                    )
                }
            }
        }
        // 仅内置远程 SSH 后端需要监督 SSH 连接并在连接后同步内置文档与 assets；
        // 其余后端（本地 PRoot 或插件执行后端）停掉 SSH 监督并断开残留连接。
        appScope.launch {
            combine(
                activeRemoteConnectionResolver.activeConfigFlow,
                executionBackendRegistry.activeBackend.map {
                    it.id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
                }.distinctUntilChanged(),
                containerSettingsRepository.activeProfileIdFlow
            ) { config, isRemoteSsh, profileId -> Triple(config, isRemoteSsh, profileId) }
                .collectLatest { (config, isRemoteSsh, profileId) ->
                if (!isRemoteSsh) {
                    cancelDocsSync()
                    remoteSshConnection.stopSupervisor()
                    remoteTerminalSessionManager.tabs.value.map { it.id }.forEach {
                        remoteTerminalSessionManager.closeTab(it)
                    }
                    withContext(Dispatchers.IO) { remoteSshConnection.disconnect() }
                    return@collectLatest
                }
                val remoteIdentity = config?.let {
                    listOf(profileId, it.host, it.port.toString(), it.username, it.remoteWorkspacePath).joinToString("\u0000")
                } ?: "unconfigured:$profileId"
                val targetInstanceId = "${ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID}:$remoteIdentity"
                if (config != remoteSshConnection.config ||
                    executionBackendRegistry.currentBackend().instanceId != targetInstanceId
                ) {
                    if (remoteSshConnection.config != null) {
                        executionBackendSwitchCoordinator.cleanup(executionBackendRegistry.currentBackend())
                        executionBackendRegistry.refreshBuiltinInstance(
                            ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID
                        )
                    }
                    cancelDocsSync()
                    remoteSshConnection.stopSupervisor()
                    withContext(Dispatchers.IO) { remoteSshConnection.disconnect() }
                }
                executionBackendRegistry.updateBuiltinInstance(
                    ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID,
                    remoteIdentity
                )
                if (config == null) {
                    cancelDocsSync()
                    return@collectLatest
                }
                if (!remoteSshConnection.isConnected()) cancelDocsSync()
                remoteSshConnection.startSupervisor(appScope) {
                    if (executionBackendRegistry.currentBackend().id != ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID) {
                        return@startSupervisor
                    }
                    runCatching { workspaceRepository.refreshAvailability() }
                        .onFailure { FileLogger.w(TAG, "SSH 重连后刷新工作区失败", it) }
                    syncDocsToRemote()
                    releaseBuiltinAssetsToRemote()
                }
                if (config == remoteSshConnection.config && remoteSshConnection.isConnected()) {
                    syncDocsToRemote()
                    return@collectLatest
                }
                runCatching {
                    remoteSshConnection.connect(config)
                    // 连接成功后同步内置文档到远程 ~/.aicode/docs/，供 AI 查阅。
                    syncDocsToRemote()
                    releaseBuiltinAssetsToRemote()
                }.onFailure { FileLogger.e(TAG, "SSH 连接失败，将在首次命令时重试", it) }
            }
        }
        // 连接与同步的「跟随当前工作区」由 RemoteRepository 内部监听工作区变化自动执行（启动注入即就绪）：
        // 工作区就绪/切换时，自动断开非当前工作区的挂载，连接当前工作区里勾了「应用启动时自动连接」的挂载。
        // 后台保活常驻通知的唯一反应器：监听开关，启停 TerminalKeepaliveService 的常驻模式。
        // 既覆盖设置页实时切换，也覆盖冷启动恢复。仅在「由开变关」时发 disable，
        // 避免为关闭而凭空拉起从未开过的 Service。
        appScope.launch {
            var last: Boolean? = null
            keepaliveSettings.enabledFlow.distinctUntilChanged().collect { enabled ->
                if (enabled) {
                    TerminalKeepaliveService.enablePersistent(this@AIEditorApp)
                    // WorkManager 兜底：周期检查服务存活，被杀后自动拉起。
                    KeepaliveWorker.schedule(this@AIEditorApp)
                } else if (last == true) {
                    TerminalKeepaliveService.disablePersistent(this@AIEditorApp)
                    KeepaliveWorker.cancel(this@AIEditorApp)
                }
                last = enabled
            }
        }
        // 网络恢复或切换链路时立即重连 SSH，不等 supervisor 轮询（并带动远端工作区刷新）。
        // 网络切换的瞬间先中断旧网络上的在途建连；SharedFlow 事件只负责随后重连。
        networkConnectivityObserver.onNetworkChanged = {
            remoteSshConnection.cancelInFlightConnect()
        }
        appScope.launch {
            // 用 collectLatest：网络再次变化时立即取消上一次重连块，先中断卡在旧网络上的建连。
            networkConnectivityObserver.recovered.collectLatest {
                remoteSshConnection.cancelInFlightConnect()
                runCatching { remoteSshConnection.tryReconnectIfDisconnected() }
                    .onFailure { error ->
                        if (error !is CancellationException) {
                            FileLogger.w(TAG, "网络恢复后重连 SSH 失败", error)
                        }
                    }
            }
        }
        // 远程 SSH 连接期间维持前台服务：否则远程模式下的空闲会话切后台会被冻结、连接被切断。
        // 用会话计数（而非用户常驻开关）表达，连接断开即释放，不影响用户对保活开关的选择。
        appScope.launch {
            remoteSshConnection.connectionState.collect {
                syncSshKeepalive()
            }
        }
        // 连接已配置的 MCP server，把其工具注册进 ToolRegistry（内部自有 scope，失败不影响启动）。
        mcpManager.start()
        // 插件 AI 工具：设备支持 JS 运行时后，把生效插件声明的工具注册进同一个 ToolRegistry。
        pluginToolManager.start(appScope)
        pluginHookDispatcher.startObserving(appScope, pluginObservations, workspaceRepository, sessionUseCase)
        // 插件启动事件：声明 app.started 的插件在此拉起进程；runtime.resident 的进程不参与空闲回收。
        appScope.launch {
            val appVersion = runCatching {
                packageManager.getPackageInfo(packageName, 0).versionName
            }.getOrNull().orEmpty()
            pluginHookDispatcher.dispatchAppStarted(appVersion)
        }
        // 权限规则由 App 启动即常驻订阅（AI 评估随时要读到最新规则）；MCP 配置与技能列表
        // 改由各自消费方（McpManager / 设置页）按需订阅，无需在这里拉起。
        appScope.launch { permissionRulesRepository.startWatching() }
        // 持续同步工作区后端缓存，崩溃时随报告带出
        appScope.launch {
            executionBackendRegistry.activeBackend.collect { backend ->
                currentWorkspaceMode = backend.id
            }
        }
        // 主进程健康启动 10 秒后，自动清零连续崩溃计数与错误页显示标志，恢复健康状态
        appScope.launch {
            kotlinx.coroutines.delay(10_000)
            resetCrashState(this@AIEditorApp)
        }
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

    /** 根据当前 SSH 连接态同步保活会话计数；后台重连被系统限制时保留未持有态，待回到前台补登记。 */
    internal fun syncSshKeepalive() {
        val connected = remoteSshConnection.connectionState.value ==
            com.aicode.feature.agent.domain.container.ConnectionState.CONNECTED
        synchronized(sshKeepaliveLock) {
            if (connected && !sshKeepaliveHeld) {
                if (TerminalKeepaliveService.startSession(this)) {
                    sshKeepaliveHeld = true
                }
            } else if (!connected && sshKeepaliveHeld) {
                TerminalKeepaliveService.stopSession(this)
                sshKeepaliveHeld = false
            }
        }
    }

    /** 记录设备/版本信息：用户报「某系统版本上容器起不来」时，日志里得先有系统与 ABI 上下文。 */
    private fun logDeviceInfo() {
        runCatching {
            val versionName = packageManager.getPackageInfo(packageName, 0).versionName
            FileLogger.i(
                TAG,
                "设备信息：${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE}" +
                    "(API ${Build.VERSION.SDK_INT})，ABI=${Build.SUPPORTED_ABIS.joinToString(",")}，" +
                    "targetSdk=${applicationInfo.targetSdkVersion}，nativeLibraryDir=${applicationInfo.nativeLibraryDir}，" +
                    "版本=$versionName"
            )
        }.onFailure { FileLogger.w(TAG, "记录设备信息失败", it) }
    }

    /** HiltWorkerFactory：@HiltWorker 的 Worker 经此工厂创建，才能注入 Repository。 */
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    private fun syncDocsToRemote() {
        val target = remoteSshConnection.captureDocsSyncTarget() ?: return
        synchronized(docsSyncLock) {
            if (docsSyncJob?.isActive == true && docsSyncTarget?.sameConnection(target) == true) return
            docsSyncJob?.cancel()
            docsSyncTarget = target
            docsSyncJob = appScope.launch {
                try {
                    val snapshot = cachedDocsSnapshot()
                    if (executionBackendRegistry.currentBackend().id == ExecutionBackendRegistry.BUILTIN_REMOTE_SSH_ID) {
                        remoteSshConnection.uploadDocs(snapshot, target)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    FileLogger.w(TAG, "同步内置文档到远程失败", error)
                }
            }
        }
    }

    private fun cancelDocsSync() {
        synchronized(docsSyncLock) {
            docsSyncJob?.cancel()
            docsSyncTarget = null
        }
    }

    private suspend fun cachedDocsSnapshot(): BuiltinDocsSync.Snapshot = withContext(Dispatchers.IO) {
        docsSnapshotMutex.withLock {
            docsSnapshot ?: run {
                val docs = linkedMapOf<String, String>()
                collectAssetDocs("docs", "", docs)
                BuiltinDocsSync.snapshot(docs).also { docsSnapshot = it }
            }
        }
    }

    /**
     * 释放内置子代理定义（Explore）与面板示例脚本到远程 `~/.aicode/agents`、`~/.aicode/scripts`。
     * 远程模式下全局 agents/scripts 以远端为准，内置默认需在远端存在才能开箱即用；仅补齐缺失、不覆盖用户修改。
     */
    private suspend fun releaseBuiltinAssetsToRemote() {
        remoteSshConnection.uploadBuiltinFiles("agents", collectAssetBytes("agents"))
        remoteSshConnection.uploadBuiltinFiles("scripts", collectAssetBytes("aicode/scripts"), executable = true)
    }

    /** 收集 assets 目录下的扁平文件（name → 字节）。目录项会被跳过。 */
    private fun collectAssetBytes(assetDir: String): Map<String, ByteArray> {
        val out = linkedMapOf<String, ByteArray>()
        assets.list(assetDir)?.forEach { entry ->
            runCatching { assets.open("$assetDir/$entry").use { out[entry] = it.readBytes() } }
                .onFailure { FileLogger.w(TAG, "读取内置资源失败: $assetDir/$entry", it) }
        }
        return out
    }

    /** 递归收集 assets 文档，key 为相对 docs/ 的路径（如 guide/terminal.md）。 */
    private fun collectAssetDocs(assetDir: String, relativePrefix: String, out: MutableMap<String, String>) {
        val entries = assets.list(assetDir) ?: return
        for (entry in entries) {
            val assetPath = "$assetDir/$entry"
            val relativePath = if (relativePrefix.isEmpty()) entry else "$relativePrefix/$entry"
            if (entry.endsWith(".md")) {
                out[relativePath] = assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                collectAssetDocs(assetPath, relativePath, out)
            }
        }
    }

    /** 注册完整版 BouncyCastle 取代 Android 自带的裁剪版。
     *  sshj 0.38.0 用 X25519 做密钥交换，Android 自带的 BC provider 不含 X25519 算法，
     *  需先移除裁剪版再注册 bcprov-jdk18on（sshj 传递依赖）的完整版，并告诉 sshj 使用它。
     *  必须在任何 sshj 调用之前完成。 */
    private fun registerBouncyCastle() {
        // 先移除 Android 自带的裁剪版 BC，再注册完整版 bcprov-jdk18on。
        // 用 addProvider 而非 insertProviderAt(…, 1)：BC 只需存在于 Provider 列表中供 sshj
        // 通过 SecurityUtils.setSecurityProvider("BC") 按名查到即可，无需排到最高优先级。
        // 若抬到第 1 位，会抢占 OkHttp/Conscrypt 初始化默认 SSLContext 时的 KeyStore 查找，
        // BC 注册了 BKS 类型却没有配套默认 truststore，导致抛 KeyStoreException: BKS not found
        // （表现为检测更新等 HTTPS 请求崩溃）。放末尾让系统自带 provider 继续负责 TLS。
        java.security.Security.removeProvider("BC")
        java.security.Security.addProvider(org.bouncycastle.jce.provider.BouncyCastleProvider())
        SecurityUtils.setSecurityProvider("BC")
    }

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
     * 读取历史进程退出原因（ApplicationExitInfo，API 30+），把 Java 未捕获异常处理器覆盖不到的
     * 异常退出（native 崩溃、ANR、低内存被杀、初始化失败、被信号杀死）补记到日志。
     *
     * 用 SharedPreferences 记录已处理的最大时间戳做增量：首次运行只建立基线，不回捞旧记录；
     * 与最近一次 Java 崩溃时间窗重叠的记录跳过，避免与 CrashActivity 链路重复上报。
     * 低版本（< API 30）无此 API，静默跳过。
     */
    private fun reportAbnormalExits() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = getSystemService(ActivityManager::class.java)
            val records = am.getHistoricalProcessExitReasons(packageName, 0, MAX_EXIT_RECORDS)
            if (records.isEmpty()) return@runCatching
            val prefs = getSharedPreferences(CRASH_PREFS, MODE_PRIVATE)
            val lastSeen = prefs.getLong(KEY_LAST_EXIT_TIMESTAMP, 0L)
            // 首次运行（尚无游标）只建立基线，不回捞安装前的历史退出，避免一次刷出大量旧记录。
            if (lastSeen == 0L) {
                prefs.edit().putLong(KEY_LAST_EXIT_TIMESTAMP, records.maxOf { it.timestamp }).apply()
                return@runCatching
            }
            val lastJavaCrash = prefs.getLong(KEY_LAST_CRASH_TIME, 0L)
            var maxTimestamp = lastSeen
            records.sortedBy { it.timestamp }.forEach { info ->
                if (info.timestamp <= lastSeen) return@forEach
                maxTimestamp = maxOf(maxTimestamp, info.timestamp)
                if (info.reason !in ABNORMAL_EXIT_REASONS) return@forEach
                // 与最近一次 Java 崩溃属同一次退出（时间窗内）时跳过，避免两条链路重复上报。
                if (lastJavaCrash > 0 &&
                    kotlin.math.abs(info.timestamp - lastJavaCrash) < CRASH_RESET_WINDOW_MS * 3
                ) {
                    return@forEach
                }
                FileLogger.e(TAG, "检测到上次异常退出：\n${describeExit(info)}", null)
            }
            if (maxTimestamp != lastSeen) {
                prefs.edit().putLong(KEY_LAST_EXIT_TIMESTAMP, maxTimestamp).apply()
            }
        }.onFailure { FileLogger.w(TAG, "读取历史进程退出原因失败", it) }
    }

    /** 组装单条异常退出的可读描述：原因、时间、状态、重要级、内存、描述与 trace 首部。 */
    private fun describeExit(info: ApplicationExitInfo): String = buildString {
        append("原因=").append(exitReasonName(info.reason))
        append("，时间=").append(
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date(info.timestamp))
        )
        append("，status=").append(info.status)
        append("，importance=").append(info.importance)
        append("，pss=").append(info.pss / 1024 / 1024).append("MB")
        append("，rss=").append(info.rss / 1024 / 1024).append("MB")
        info.description?.let { append("，描述=").append(it) }
        if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
            append("\n").append(describeNativeTrace(info.traceInputStream, info.timestamp))
        } else {
            readTraceHead(info.traceInputStream)?.let { append("\n").append(it) }
        }
    }

    /**
     * native 崩溃的 trace 是 tombstone 的 protobuf（见 [TombstoneParser]）。原样落盘一份（无损，
     * 便于线下用 protobuf 工具重解析），并解析成可读文本内联——不再走 [readTraceHead] 的可打印过滤，
     * 那条路径会丢掉线程边界、无法定位到崩溃线程。
     */
    private fun describeNativeTrace(stream: java.io.InputStream?, timestamp: Long): String {
        val bytes = runCatching { stream?.use { it.readBytes() } }.getOrNull()
        if (bytes == null || bytes.isEmpty()) return "trace: (无)"
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date(timestamp))
        val dir = FileLogger.logDirectory()?.let { File(it, "crash-traces").apply { mkdirs() } }
        val rawPath = dir?.let { d ->
            File(d, "tombstone-$stamp.pb").also { f ->
                runCatching { f.writeBytes(bytes) }
                    .onFailure { FileLogger.w(TAG, "落盘原始 tombstone 失败", it) }
            }.absolutePath
        }
        pruneCrashTraces(dir)
        val body = TombstoneParser.parse(bytes)
            ?: readTraceHead(bytes.inputStream())
            ?: "(无可读内容)"
        val where = rawPath?.let { "\n原始 tombstone: $it" } ?: ""
        return "trace:\n$body$where"
    }

    /** 崩溃 tombstone 目录只保留最新的 [MAX_CRASH_TRACE_FILES] 个文件，避免无上限增长。 */
    private fun pruneCrashTraces(dir: File?) {
        if (dir == null) return
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith("tombstone-") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            if (files.size <= MAX_CRASH_TRACE_FILES) return
            files.drop(MAX_CRASH_TRACE_FILES).forEach { it.delete() }
        }
    }

    /**
     * 读取 trace 前 [TRACE_HEAD_BYTES] 字节（按字节限长，避免超大 trace 撑爆内存），
     * 并只保留其中的可打印文本片段。用于 ANR 等非 native 退出（trace 可能是压缩流），
     * 或 tombstone 解析失败时的兜底；直接按 UTF-8 转字符串会变成大量乱码并撑大日志。
     * 无 trace 或无可见内容时返回 null。
     */
    private fun readTraceHead(stream: java.io.InputStream?): String? {
        if (stream == null) return null
        return runCatching {
            stream.use { input ->
                val buffer = ByteArray(TRACE_HEAD_BYTES)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read <= 0) return@use null
                val sb = StringBuilder()
                val current = StringBuilder()
                fun flush() {
                    if (current.length >= 4) {
                        if (sb.isNotEmpty()) sb.append('\n')
                        sb.append(current)
                    }
                    current.setLength(0)
                }
                for (i in 0 until read) {
                    val b = buffer[i].toInt() and 0xFF
                    if (b in 0x20..0x7E || b == 0x09) {
                        current.append(b.toChar())
                    } else {
                        flush()
                    }
                }
                flush()
                sb.toString().trim().takeIf { it.isNotEmpty() }?.let { "trace:\n$it" }
            }
        }.getOrNull()
    }

    /** ApplicationExitInfo 原因码 → 可读名称。 */
    private fun exitReasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "Java 崩溃"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native 崩溃"
        ApplicationExitInfo.REASON_ANR -> "无响应（ANR）"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "低内存被系统杀死"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "初始化失败"
        ApplicationExitInfo.REASON_SIGNALED -> "被信号杀死"
        ApplicationExitInfo.REASON_EXIT_SELF -> "主动退出"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "用户主动结束"
        ApplicationExitInfo.REASON_OTHER -> "其它原因"
        else -> "未知（$reason）"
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

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                "terminal_service",
                getString(R.string.notification_channel_terminal_service),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_terminal_service_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)

            // Agent 完成通知：需要弹窗+声音，区别于 terminal_service 的静默常驻通知。
            val agentChannel = NotificationChannel(
                "agent_complete",
                getString(R.string.notification_channel_agent_complete),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_agent_complete_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(agentChannel)

            // AI 工作期间的实时通知（Android 16 Live Updates）：静默，由系统决定是否提升到状态栏/锁屏。
            val liveChannel = NotificationChannel(
                "agent_live",
                getString(R.string.notification_channel_agent_live),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_agent_live_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(liveChannel)

            // 授权审批通知：AI 在后台阻塞等待授权/提问/计划审批时弹出，需要弹窗+声音。
            val approvalChannel = NotificationChannel(
                "agent_approval",
                getString(R.string.notification_channel_agent_approval),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_agent_approval_desc)
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(approvalChannel)

            // 插件通知：由插件进程通过 host.notify 发起，默认优先级，可单独关闭。
            val pluginChannel = NotificationChannel(
                "plugin_events",
                getString(R.string.notification_channel_plugin_events),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = getString(R.string.notification_channel_plugin_events_desc)
                setShowBadge(true)
            }
            notificationManager.createNotificationChannel(pluginChannel)
        }
    }
}
