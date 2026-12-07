package com.aicode.feature.agent.domain.container

import com.aicode.core.util.BoundedLineReader
import com.aicode.core.util.FileLogger
import com.aicode.core.util.LINE_TRUNCATED_NOTE
import com.aicode.R
import com.aicode.feature.settings.data.repository.ExecutionMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 本地 PRoot 容器命令执行后端，实现 [CommandEngine]。
 *
 * 原有逻辑零变化——仅加 `: CommandEngine` 并给公开方法补 `override`。
 * [CommandEvent] 与 [CommandResult] 已提升为顶层类型（见 [CommandEngine.kt]），
 * 本类不再自行定义。PRoot 专属方法（[startStdioProcess]/[buildProotInvocation]/
 * [incPromptInFlight] 等）不属于接口，仅供本地 MCP stdio / 凭据 helper / 终端 PTY 使用。
 */
/**
 * 一次 PRoot 调用的完整描述：可执行文件 + 参数列表 + 环境变量。
 *
 * [argv] 的第 0 个元素即 proot 二进制路径，其余为参数。
 *
 * 两种消费方都要拿到「完整 argv」：
 *  - [ProcessBuilder] 直接接收 argv 列表；
 *  - Termux TerminalSession 的 cmd 仅用于 execvp 查找可执行文件，真正的 argv 由它的
 *    args 参数原样构成（native execvp(cmd, argv)，不会自动补 argv[0]），故 args 必须
 *    也是「含 argv[0]=proot 二进制」的完整 argv，否则选项整体错位一位、proot 会把
 *    rootfs 路径误当客户机程序（"is not a regular file"）。[executable] 只用于前者的 cmd 槽位。
 */
data class ProotInvocation(
    val argv: List<String>,
    val env: Map<String, String>,
    /**
     * 宿主侧启动进程的工作目录；null 表示沿用调用方默认值。
     * tawcroot 启动时不会 chdir，客户机的内核 cwd 取自宿主进程，落在 rootfs/绑定目录之外时
     * getcwd 返回 ENOENT（dash/bash/git 报 "getcwd() failed"），故需指向 rootfs 根。
     */
    val cwd: String? = null
) {
    val executable: String get() = argv.first()

    /**
     * 供 Termux [com.termux.terminal.TerminalSession] 使用的完整环境数组（"KEY=VALUE"）。
     *
     * [ProcessBuilder] 的 environment() 初始即为父进程（App）环境的副本，再叠加 [env]，
     * 因此 proot 能拿到 ANDROID_ROOT/ANDROID_DATA/LD_LIBRARY_PATH 等系统变量；但
     * TerminalSession 接收的是「完整、不继承父进程」的环境数组，只喂 [env] 会让 proot
     * 这个动态链接的 Android 可执行文件因缺系统环境而 exec 失败、瞬间退出（终端表现为
     * 「会话已结束」而日志无其他报错）。故在此显式合并父进程环境，复刻 ProcessBuilder 语义。
     */
    val ptyEnvArray: Array<String>
        get() = (System.getenv() + env).map { "${it.key}=${it.value}" }.toTypedArray()
}

@OptIn(InternalCoroutinesApi::class)
internal fun Job.terminateCommandOnCancellation(process: Process) =
    invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
        if (cause is CancellationException) {
            // 进程销毁可能等待输出管道，不能占住发起取消的线程。
            CoroutineScope(Dispatchers.IO).launch {
                runCatching { process.destroyForcibly() }
            }
        }
    }

@Singleton
class LinuxContainerEngine @Inject constructor(
    @param:ApplicationContext private val context: android.content.Context,
    private val containerInstaller: ContainerInstaller,
    private val containerOsDetector: ContainerOsDetector,
    private val containerSettingsRepository: com.aicode.feature.settings.data.repository.ContainerSettingsRepository,
    private val pathHomeResolver: com.aicode.feature.workspace.domain.PathHomeResolver
) : CommandEngine {
    /** 容器初始化的实时进度，供所有入口（终端页/AI/后台终端/MCP）共享同一份状态。 */
    private val _initProgress = MutableStateFlow<ContainerInitState>(ContainerInitState.Idle)
    override val initProgress: StateFlow<ContainerInitState> = _initProgress.asStateFlow()

    /** 串行化容器初始化（含后台 initScope 内的任务创建与执行），避免多入口并发重复解压/配置。 */
    private val initMutex = Mutex()

    /**
     * 容器初始化的独立协程作用域：不随任何页面/调用方取消而中断，
     * 保证退出终端页后初始化仍在后台继续，下次进入可复用或等待其完成。
     */
    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 当前在途的初始化 job 及其所属 profile id（受 [initMutex] 保护）；仅同一 profile 才复用。 */
    private var initJob: Job? = null
    private var initJobProfileId: String? = null

    /**
     * 当前选中的 profile（缓存自 [containerSettingsRepository.activeProfileFlow]，避免同步读 DataStore）。
     * 启动首帧为内置 Alpine（等同改动前）；切换 profile 或编辑当前 profile 后由 flow collector 更新。
     * fallback 到内置保证安全。
     */
    @Volatile
    private var currentProfile: ContainerProfile = ContainerProfile.BUILTIN_ALPINE

    init {
        CoroutineScope(Dispatchers.IO).launch {
            containerSettingsRepository.activeProfileFlow.collect { profile ->
                currentProfile = profile
            }
        }
    }

    /**
     * 当前正在途的凭据请求计数（自定义 credential helper 阻塞等 app 弹窗回填的对数）。
     *
     * 由 [com.aicode.feature.credentials.data.CredentialRequestBridge] 在收到 helper 的 cred-req 时 inc、
     * 写回 cred-resp 时 dec。[launchKillWatchdog] 据此放宽超时——helper 在途时用户的 git 命令是「正等
     * 用户填凭据」而非「卡死」，watchdog 不应按常规超时强杀，详见其改造注释。
     */
    private val credentialPromptInFlight = java.util.concurrent.atomic.AtomicInteger(0)

    /** 凭据请求进入途（bridge 收到 helper 的 cred-req 时调）。 */
    fun incPromptInFlight() { credentialPromptInFlight.incrementAndGet() }

    /** 凭据请求结束途（bridge 写回 cred-resp 时调）。 */
    fun decPromptInFlight() { credentialPromptInFlight.decrementAndGet() }

    companion object {
        private const val TAG = "LinuxContainerEngine"

        /**
         * 子进程 stdin 的重定向目标。命令执行链路从不向子进程写输入，若留 Java 默认的空管道，
         * 按「stdin 是否可读」决定行为的程序（无路径参数的 rg、等确认的包管理器等）会把它当
         * 待读输入，一直阻塞到命令超时；接空设备让它们立刻拿到 EOF 并走正常分支。
         */
        private val STDIN_FROM_DEV_NULL: ProcessBuilder.Redirect =
            ProcessBuilder.Redirect.from(java.io.File("/dev/null"))

        /**
         * LSP 专用命令目录在容器内的固定挂载点，仅内置 ty 模式使用。宿主侧只绑定经过校验的
         * ty 目录，不与 `/root/.aicode`（skills/MCP/git 配置）混用，避免 LSP 进程看到用户凭据。
         * 插件模式不挂该目录，只从固定 PATH / trusted 绝对路径执行容器内已有程序。
         */
        const val LSP_GUEST_DIR = "/root/.aicode-lsp"

        /** 插件 LSP 允许的固定 PATH 目录（顺序与 buildLspEnv 的 PATH 一致）。 */
        private val LSP_TRUSTED_PATH_DIRS = listOf(
            "/root/go/bin",
            "/root/.local/bin",
            "/usr/local/bin",
            "/usr/bin",
            "/bin",
            "/usr/sbin",
            "/sbin"
        )

        /**
         * LSP 子进程只继承这些 Android/动态链接器所需变量；App 进程中的代理、git 凭据等一概不传。
         */
        /**
         * 禁止把通用解释器/启动器直接作为插件 LSP 命令：否则插件可用 `env/sh/python -c` 绕过
         * “只运行已安装 server 二进制”的约束。语言服务应安装为带 shebang 的可执行文件。
         * 版本化 python3.x / nodejs 等由前缀判断覆盖。
         */
        private val LSP_FORBIDDEN_LAUNCHERS = setOf(
            "sh", "bash", "dash", "ash", "zsh", "ksh", "csh", "tcsh", "fish",
            "busybox", "env", "python", "python2", "python3", "perl", "ruby",
            "node", "nodejs", "deno", "bun", "php", "lua", "luajit", "java",
            "mono", "dotnet", "uv", "uvx", "npm", "npx", "pnpm", "yarn", "go"
        )

        private val LSP_INHERITED_SYSTEM_ENV = listOf(
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "ANDROID_TZDATA_ROOT",
            "ANDROID_RUNTIME_ROOT",
            "ANDROID_STORAGE",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH"
        )

        /** 命令默认超时（毫秒）：未显式指定时套用，避免命令卡死时永久占用会话。 */
        const val DEFAULT_TIMEOUT_MS = 120_000L

        /** 命令超时上限（毫秒）：再大的请求也会被钳到此值，防止事实上的“无限等待”。 */
        const val MAX_TIMEOUT_MS = 1_800_000L

        /** 超时后给进程的优雅退出宽限（毫秒），过后强杀。 */
        private const val TIMEOUT_KILL_GRACE_MS = 200L

        /**
         * 基础包配置版本。对应 assets/aicode/provision.sh 的版本：改脚本（包清单/安装逻辑/镜像源）时同步 +1，
         * 触发在设备上重新执行该脚本（apk add 幂等，已装包跳过）。
         * 独立于 [ContainerInstaller] 的 rootfs INSTALL_VERSION：rootfs 版本升级会删 rootfs
         * （连带清掉本标记），故新 rootfs 必然重跑配置；同 rootfs 下改脚本则靠本版本号触发。
         * 标记文件由脚本自身写入（内容为下方版本号，或自定义镜像用户选择手动安装时的跳过标记
         * provision-script-skipped），App 端仅读它判断是否完成。
         */
        private const val PROVISION_VERSION = "provision-script-v9"
    }

    /** 标记基础包已按 [PROVISION_VERSION] 配置完成（内容为版本号，或用户手动安装的跳过标记），按当前 profile 的 rootfs 目录存放（内置/自定义各自独立）。 */
    private fun provisionMarker(profile: ContainerProfile): java.io.File =
        java.io.File(containerInstaller.rootfsDirFor(profile), ".provisioned")

    /**
     * 在容器内流式执行命令：每读到一行就 emit 一个 [CommandEvent.Line]，命令结束 emit
     * [CommandEvent.Exit]。首次调用会触发 rootfs 安装（幂等）。
     *
     * 与 [runCommandSync] 共用同一进程构建逻辑，区别仅在于输出按行实时下发，
     * 让终端能看到执行「过程」而非只有最终结果。
     *
     * [timeoutMs] 为命令最长执行时间（毫秒），默认 [DEFAULT_TIMEOUT_MS]，上限 [MAX_TIMEOUT_MS]。
     * 超时后强制终止子进程并在末尾追加一行超时提示，[CommandEvent.Exit] 退出码记为 null。
     * 由于 readLine 是阻塞读，单靠协程超时无法打断，这里用独立看门狗 destroy 进程来解除阻塞。
     */
    override fun runCommandStream(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        // 未就绪（rootfs 未解压或基础包未配置）时不自动初始化，直接提示用户去终端页完成初始化。
        notReadyHint()?.let {
            emit(CommandEvent.Line(it))
            emit(CommandEvent.Exit(null))
            return@flow
        }
        emitAll(streamExecNoInstall(command, projectPath, timeoutMs))
    }.flowOn(Dispatchers.IO)
    /**
     * 在容器内流式执行命令的「裸」实现：每读到一行就 emit [CommandEvent.Line]，命令结束 emit
     * [CommandEvent.Exit]。**不触发懒安装**（不调 [ensureInstalled]），假定 rootfs 已就绪。
     *
     * 抽出此方法供 [runCommandStream]（先 [ensureInstalled]）与初始化脚本执行（先
     * [ContainerInstaller.installRootfsIfNeed]，不能再触发 ensureInstalled 否则递归）共用，
     * 让初始化也能逐行拿到输出以更新进度。
     *
     * [timeoutMs] 为命令最长执行时间（毫秒），默认 [DEFAULT_TIMEOUT_MS]，上限 [MAX_TIMEOUT_MS]。
     * 超时后强制终止子进程并在末尾追加一行超时提示，[CommandEvent.Exit] 退出码记为 null。
     * 由于 readLine 是阻塞读，单靠协程超时无法打断，这里用独立看门狗 destroy 进程来解除阻塞。
     */
    private fun streamExecNoInstall(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): Flow<CommandEvent> = flow {
        val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "执行命令(流式) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
        val process = startContainerProcess(command, projectPath)
        val timedOut = AtomicBoolean(false)
        // 看门狗跑在独立 scope（独立 Job）上：若放进包裹 emit 的 coroutineScope 里，emit 的
        // Job 与 flow 收集者不一致会触发「Flow invariant is violated」。这里仅用它在超时时杀进程。
        val watchScope = CoroutineScope(Dispatchers.IO + Job())
        val watchdog = launchKillWatchdog(watchScope, process, effectiveTimeout, timedOut, command)
        val cancellationHook = currentCoroutineContext()[Job]?.terminateCommandOnCancellation(process)
        val reader = BoundedLineReader(InputStreamReader(process.inputStream))
        try {
            while (true) {
                val line = reader.readLine() ?: break
                emit(CommandEvent.Line(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text))
            }
            val exitCode = runInterruptible { process.waitFor() }
            watchdog.cancel()
            if (timedOut.get()) {
                FileLogger.w(TAG, "命令超时(${effectiveTimeout}ms)已终止: ${sanitizeCommandForLog(command)}")
                emit(CommandEvent.Line(timeoutNotice(effectiveTimeout)))
                emit(CommandEvent.Exit(null))
            } else {
                if (exitCode != 0) FileLogger.w(TAG, "命令退出码=$exitCode: ${sanitizeCommandForLog(command)}")
                else FileLogger.v(TAG, "命令完成(退出码 0): ${sanitizeCommandForLog(command)}")
                emit(CommandEvent.Exit(exitCode))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // 看门狗超时 destroy 进程会关闭 stdout 管道，使阻塞中的 readLine 抛 IOException
            //（而非返回 null）。若不在此吸收，异常会让 flow 异常终止、CommandEvent.Exit 不再 emit，
            // 上层 executeStream 的 collect 随即中断，已逐行展示给用户的输出在最终 ToolResult 里丢失。
            // 故此处按是否超时分流：超时则 emit 超时提示 + Exit(null)，保留已 emit 的各行；
            // 非 IO 异常也转成一行提示 + Exit，避免 flow 异常终止丢掉已输出内容。
            watchdog.cancel()
            if (timedOut.get()) {
                FileLogger.w(TAG, "命令超时(${effectiveTimeout}ms)已终止(readLine 异常): ${sanitizeCommandForLog(command)}", e)
                emit(CommandEvent.Line(timeoutNotice(effectiveTimeout)))
                emit(CommandEvent.Exit(null))
            } else {
                FileLogger.e(TAG, "命令读输出异常(已保留此前输出): ${sanitizeCommandForLog(command)}", e)
                emit(CommandEvent.Line("[命令执行异常：${e.message}]"))
                emit(CommandEvent.Exit(null))
            }
        } finally {
            // 协程取消（用户离开页面等）时确保子进程被回收，避免泄漏
            cancellationHook?.dispose()
            watchdog.cancel()
            watchScope.cancel()
            runCatching { reader.close() }
            runCatching { process.destroy() }
        }
    }.flowOn(Dispatchers.IO)

    /**
     * 在容器内同步执行命令并返回输出。首次调用会触发 rootfs 安装（幂等）。
     *
     * [timeoutMs] 为命令最长执行时间（毫秒），默认 [DEFAULT_TIMEOUT_MS]，上限 [MAX_TIMEOUT_MS]。
     * 超时后强制终止子进程，返回已收集到的部分输出并在末尾追加超时提示。
     */
    override suspend fun runCommandSync(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): String = withContext(Dispatchers.IO) {
        // 未就绪时不自动初始化，直接返回引导文案，由用户去终端页完成初始化。
        notReadyHint()?.let { return@withContext it }
        execCaptured(command, projectPath, timeoutMs).output
    }

    /**
     * 同 [runCommandSync]，但一并返回退出码（超时/异常时为 null）。供需要据退出码判成败的调用方
     * 使用——如 git 写操作：git 非零退出码并非进程崩溃，[runCommandSync] 仅返回文本会让上层误报成功。
     */
    override suspend fun runCommandSyncWithExit(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        // 未就绪时不自动初始化，直接返回引导文案，由用户去终端页完成初始化。
        notReadyHint()?.let { return@withContext CommandResult(it, null) }
        val r = execCaptured(command, projectPath, timeoutMs)
        CommandResult(r.output, r.exitCode, r.truncated)
    }

    /** 一次容器内执行的内部结果：限幅后的完整输出 + 退出码（超时/异常时为 null）。 */
    private data class ExecResult(val output: String, val exitCode: Int?, val truncated: Boolean = false)

    /**
     * 仅在容器已就绪（rootfs 已安装）时执行命令；不会触发 rootfs 解压。
     *
     * 供只读工具做性能增强使用：例如 search 可优先用 rg，但不能因为一次自动批准的搜索
     * 隐式解压容器或联网安装环境。未安装时返回 null。
     */
    override suspend fun runCommandSyncIfReady(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult? {
        if (!containerInstaller.isInstalledFor(currentProfile)) return null
        val result = execCaptured(command, projectPath, timeoutMs)
        return CommandResult(result.output, result.exitCode, result.truncated)
    }

    override suspend fun runCommandSyncUnbounded(
        command: String,
        projectPath: String?,
        timeoutMs: Long
    ): CommandResult = withContext(Dispatchers.IO) {
        notReadyHint()?.let { return@withContext CommandResult(it, null) }
        val r = execCaptured(command, projectPath, timeoutMs, unbounded = true)
        CommandResult(r.output, r.exitCode, r.truncated)
    }

    /**
     * 在容器内同步执行命令并捕获输出。**假定 rootfs 已安装**（不做懒安装/配置），
     * 供 [runCommandSync]（先 [ensureInstalled]）与初始化脚本执行（先 [installRootfsIfNeed]）复用，
     * 避免配置流程反向触发 [ensureInstalled] 形成递归。
     *
     * [timeoutMs] 为命令最长执行时间（毫秒），钳到 [MAX_TIMEOUT_MS]。超时则强杀进程，
     * 返回已收集的部分输出并在末尾追加超时提示，[ExecResult.exitCode] 记为 null。
     */
    private suspend fun execCaptured(
        command: String,
        projectPath: String?,
        timeoutMs: Long,
        unbounded: Boolean = false
    ): ExecResult = withContext(Dispatchers.IO) {
        try {
            val effectiveTimeout = timeoutMs.coerceIn(1L, MAX_TIMEOUT_MS)
            FileLogger.d(TAG, "执行命令(同步) cwd=$projectPath timeout=${effectiveTimeout}ms: ${sanitizeCommandForLog(command)}")
            val process = startContainerProcess(command, projectPath)
            val timedOut = AtomicBoolean(false)
            val cancellationHook = currentCoroutineContext()[Job]?.terminateCommandOnCancellation(process)

            // 限幅累积：超大输出只保留开头+结尾，避免撑爆内存与模型上下文。
            // 不限幅模式（unbounded）保留连续开头、到 MAX_UNBOUNDED_CHARS 为止，
            // 超限即停止并置 truncated（调用方如 git 据此提示「输出过大」）。
            val output = if (unbounded) BoundedOutput.hardCapped(MAX_UNBOUNDED_CHARS) else BoundedOutput()
            // 看门狗与读循环并发：超时则 destroy 进程，使阻塞的 readLine 立即返回 null 退出循环。
            var exitCode: Int? = null
            try {
                coroutineScope {
                    val watchdog = launchKillWatchdog(this, process, effectiveTimeout, timedOut, command)
                    val reader = BoundedLineReader(InputStreamReader(process.inputStream))
                    try {
                        while (true) {
                            val line = reader.readLine() ?: break
                            output.append(if (line.truncated) "${line.text}\n$LINE_TRUNCATED_NOTE" else line.text)
                            output.append("\n")
                        }
                        exitCode = runInterruptible { process.waitFor() }
                    } finally {
                        watchdog.cancel()
                        runCatching { reader.close() }
                    }
                }
            } finally {
                cancellationHook?.dispose()
                runCatching { process.destroy() }
            }

            if (timedOut.get()) {
                FileLogger.w(TAG, "命令超时(${effectiveTimeout}ms)已终止: ${sanitizeCommandForLog(command)}")
                output.append(timeoutNotice(effectiveTimeout))
                output.append("\n")
                ExecResult(output.build(), null, output.truncated)
            } else {
                FileLogger.v(TAG, "命令完成(退出码 $exitCode，输出 ${output.totalChars} 字符): ${sanitizeCommandForLog(command)}")
                ExecResult(output.build(), exitCode, output.truncated)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            FileLogger.e(TAG, "执行命令异常: ${sanitizeCommandForLog(command)}", e)
            ExecResult("Error: ${e.message}", null)
        }
    }

    /**
     * 启动看门狗：等待 [timeoutMs] 后若进程仍存活，则标记超时并优雅→强制终止，借此解除
     * 调用方阻塞中的 readLine。返回的 [Job] 由调用方在正常结束时 cancel 掉。
     *
     * **凭据弹窗在途时暂停**：到点若 [credentialPromptInFlight] > 0（自定义 git credential helper
     * 正阻塞等 app 弹窗回填用户的凭据请求），watchdog 不杀——这条 git 命令是「正等用户填凭据」
     * 而非「卡死」，按常规超时强杀会让用户离开几分钟回来发现推送已失败、得重来。改为每轮重查：
     * 在途则宽限一段（1min）再查，直至不在途才杀；绝对上限 [MAX_TIMEOUT_MS]（30min）即便在途
     * 也兜底杀，避免事实无限等待。终端 PTY 路径不经 watchdog（[TerminalSessionManager] 裸 tty），天然最耐等。
     */
    private fun launchKillWatchdog(
        scope: CoroutineScope,
        process: Process,
        timeoutMs: Long,
        timedOut: AtomicBoolean,
        command: String
    ): Job = scope.launch {
        var remaining = timeoutMs
        var totalWaited = 0L
        while (true) {
            delay(remaining)
            if (!process.isAlive) return@launch
            totalWaited += remaining
            val inflight = credentialPromptInFlight.get()
            if (inflight > 0 && totalWaited < MAX_TIMEOUT_MS) {
                // 凭据弹窗在途：宽限 1min（不超过绝对上限），再回查。
                FileLogger.i(TAG, "凭据弹窗在途(${inflight})，watchdog 暂缓，再等 60000ms: ${sanitizeCommandForLog(command)}")
                remaining = minOf(60_000L, MAX_TIMEOUT_MS - totalWaited)
                continue
            }
            // 不在途，或已达 30min 绝对上限：正常超时终止。
            timedOut.set(true)
            FileLogger.w(TAG, "命令执行超过 ${timeoutMs}ms（累计等待 ${totalWaited}ms，inflight=${inflight}），终止进程: ${sanitizeCommandForLog(command)}")
            runCatching { process.destroy() }
            delay(TIMEOUT_KILL_GRACE_MS)
            if (process.isAlive) runCatching { process.destroyForcibly() }
            return@launch
        }
    }

    /** 超时提示行（拼进输出，喂回模型/展示给用户）。 */
    private fun timeoutNotice(timeoutMs: Long): String =
        "[命令执行超时：超过 ${timeoutMs}ms 已被强制终止]"

    /**
     * 启动进程。rootfs/proot 安装就绪则用 PRoot 进入容器；
     * 否则回退到 Android 原生 shell（rootfs 缺失时的兜底）。
     */
    private fun startContainerProcess(command: String, projectPath: String?): Process {
        val profile = currentProfile
        val useProot = containerInstaller.isInstalledFor(profile)

        val processBuilder = if (useProot) {
            buildProcessBuilder(buildProotInvocation(command, projectPath))
        } else {
            FileLogger.w(TAG, "PRoot 未安装，回退到原生 shell")
            buildNativeProcess(command, projectPath)
        }

        // Redirect stderr to stdout so we capture everything in one stream
        processBuilder.redirectErrorStream(true)
        processBuilder.redirectInput(STDIN_FROM_DEV_NULL)
        return processBuilder.start()
    }

    /** 容器是否已安装就绪（按当前 profile）。 */
    override fun isContainerInstalled(): Boolean = containerInstaller.isInstalledFor(currentProfile)

    /**
     * 基础包是否已配置完成（按当前 profile 的标记）。首次进入终端时由初始化菜单
     * （assets/aicode/provision.sh）引导安装，完成后脚本写标记；未完成时不影响进入 shell。
     */
    override fun isProvisioned(): Boolean = isProvisionedFor(currentProfile)

    /** 按指定 profile 判断基础包配置是否完成（[defaultShell] 据此选 bash/sh）。 */
    fun isProvisionedFor(profile: ContainerProfile): Boolean {
        val marker = provisionMarker(profile)
        return marker.exists() && marker.readText().trim() == PROVISION_VERSION
    }

    /**
     * 容器未就绪（rootfs 未解压）时返回引导文案，就绪返回 null。
     * 命令执行入口据此不自动初始化、直接失败并引导用户去终端页完成初始化。
     */
    override fun notReadyHint(): String? = notReadyHintFor(currentProfile)

    /** 按指定 profile 判断容器是否就绪（MCP 按运行时容器启动前检查用）。 */
    fun notReadyHintFor(profile: ContainerProfile): String? {
        if (containerInstaller.isInstalledFor(profile)) return null
        return context.getString(R.string.container_not_ready_hint)
    }

    /**
     * 容器默认命令 shell：优先用 profile 指定的 [ContainerProfile.shellPath]；未指定时
     * 按 provision 状态选 `/bin/bash`（脚本已安装 bash）或 `/bin/sh`。
     */
    override fun defaultShell(): String {
        val profile = currentProfile
        profile.shellPath?.takeIf { it.isNotBlank() }?.let { return it }
        return if (isProvisioned()) "/bin/bash" else "/bin/sh"
    }

    /**
     * 幂等地确保容器可用：解压 rootfs/proot（首次耗时）。所有容器（内置/自定义）一致——
     * 基础工具安装不在此阶段自动执行，由进入终端时的初始化菜单（assets/aicode/provision.sh）
     * 引导用户选择，装包失败也不阻塞进入 shell。
     * 终端页（[TerminalSessionManager]）与 LSP 的显式全新内置 rootfs 准备是仅有的初始化入口；
     * 命令执行入口与 LSP 已就绪容器的按需 ty 安装都不会触发 rootfs 解压/reset。
     *
     * 耗时初始化（解压）在引擎级 [initScope] 中执行，不随调用方（终端页 viewModelScope）
     * 取消而中断——退出终端页后初始化仍在后台继续，下次进入可复用同一 job 或等待其完成。
     * 全程通过 [initProgress] 上报阶段进度。rootfs 解压失败时置 [ContainerInitState.Failed]
     * 并抛异常（不静默置 Ready），让终端页进入失败态、可重试。
     */
    override suspend fun ensureInstalled() = ensureInstalledFor(currentProfile)

    /**
     * 按显式 [profile] 幂等初始化，复用同一 [initMutex]/[initJob]，因此 LSP 的显式准备与
     * 终端首次进入不会并发解压同一 rootfs。仅当该 profile 恰好是当前激活 profile 时才刷新
     * 容器 HOME/OS 缓存（那两个辅助命令按 [currentProfile] 构造 invocation）。
     */
    suspend fun ensureInstalledFor(profile: ContainerProfile) {
        val startedAt = System.currentTimeMillis()
        FileLogger.i(
            TAG,
            "ensureInstalled 开始：profile=${profile.id}(${profile.name}) mode=${profile.mode} " +
                "已安装=${containerInstaller.isInstalledFor(profile)}"
        )
        // 每次进入终端页前确保提取最新的内置文档
        containerInstaller.extractDocs()
        if (containerInstaller.isInstalledFor(profile)) {
            // 旧 rootfs（如已导入的 Ubuntu 26.04）不会重新解压，这里兜底巡检修复已知兼容性问题
            containerInstaller.repairRootfsCompatibility(containerInstaller.rootfsDirFor(profile))
            _initProgress.value = ContainerInitState.Ready
            refreshCachesIfActive(profile)
            FileLogger.i(TAG, "ensureInstalled 完成（快路径，耗时 ${System.currentTimeMillis() - startedAt}ms）")
            logContainerDiagnostics("ensureInstalled 快路径", profile)
            return
        }
        // 启动或复用后台初始化 job；initMutex 只保护 job 的创建/复用，真正的耗时工作在 initScope 里跑。
        val job = initMutex.withLock {
            val existing = initJob
            if (existing == null || !existing.isActive || initJobProfileId != profile.id) {
                FileLogger.i(TAG, "创建后台初始化任务：profile=${profile.id}")
                initJob = initScope.launch { doInit(profile) }
                initJobProfileId = profile.id
            } else {
                FileLogger.i(TAG, "复用进行中的后台初始化任务：profile=${profile.id}")
            }
            initJob!!
        }
        // 后台 job 内部抛出的异常不会由 join 重新抛出，这里挂完成回调记录下来，
        // 避免“日志断在开始安装”后就没了下文。
        job.invokeOnCompletion { cause ->
            if (cause != null) FileLogger.e(TAG, "后台初始化任务异常结束：profile=${profile.id}", cause)
        }
        // 等待完成；若调用方（终端页）被取消，join 抛 CancellationException，但后台 job 继续执行。
        job.join()
        if (containerInstaller.isInstalledFor(profile)) {
            _initProgress.value = ContainerInitState.Ready
            refreshCachesIfActive(profile)
            FileLogger.i(TAG, "ensureInstalled 完成（耗时 ${System.currentTimeMillis() - startedAt}ms）")
            logContainerDiagnostics("ensureInstalled 完成后", profile)
        } else {
            val reason = "容器未安装（缺少 rootfs/proot）"
            FileLogger.e(TAG, "ensureInstalled 失败：$reason（profile=${profile.id}）")
            logContainerDiagnostics("ensureInstalled 失败", profile)
            _initProgress.value = ContainerInitState.Failed(reason)
            throw ContainerNotInitializedException(reason)
        }
    }

    /** HOME/OS 缓存查询的 invocation 基于 currentProfile，仅在显式 profile 即当前项时刷新。 */
    private suspend fun refreshCachesIfActive(profile: ContainerProfile) {
        if (profile.id != currentProfile.id) return
        refreshContainerHome()
        detectAndCacheOsIfNeeded(profile)
    }

    /**
     * dump 一次容器运行环境（rootfs / proot 二进制 / 初始化脚本 / 磁盘空间）到日志。
     *
     * 这些状态平时不打印，一旦用户报“容器起不来/终端一片空白”就只能靠猜。在初始化前后与终端
     * 会话静默时主动各 dump 一次，日志里就有了可定位的证据。同时带上 provision.sh 自己的执行日志
     * 尾部（由脚本写入 /root/.aicode/provision.log），用于判断初始化菜单到底有没有跑起来。
     */
    fun logContainerDiagnostics(reason: String) = logContainerDiagnostics(reason, currentProfile)

    private fun logContainerDiagnostics(reason: String, profile: ContainerProfile) {
        runCatching {
            val rootfs = containerInstaller.rootfsDirFor(profile)
            val marker = provisionMarker(profile)
            val provision = java.io.File(containerInstaller.aicodeDir, "provision.sh")
            fun desc(f: java.io.File?): String = when {
                f == null -> "null"
                !f.exists() -> "缺失(${f.absolutePath})"
                f.isDirectory -> "目录(${f.absolutePath})"
                else -> "${f.absolutePath}[${f.length()}B,可执行=${f.canExecute()}]"
            }
            val space = runCatching { rootfs.usableSpace / (1024 * 1024) }.getOrDefault(-1L)
            val ptmx = java.io.File("/dev/ptmx")
            FileLogger.i(
                TAG,
                "容器诊断($reason)：profile=${profile.id} mode=${profile.mode} " +
                    "runtime=${profile.runtime}(effective=${resolveEffectiveRuntime(profile)}) rootfs=${desc(rootfs)} " +
                    "标记=${if (marker.isFile) marker.readText().trim() else "无"} " +
                    "proot=${desc(containerInstaller.prootBin)} loader=${desc(containerInstaller.prootLoader)} " +
                    "loader32=${desc(containerInstaller.prootLoader32)} tawcroot=${desc(containerInstaller.tawcrootBin)} " +
                    "provision.sh=${desc(provision)} " +
                    "nativeLibDir=${containerInstaller.prootBin.parentFile?.absolutePath} 可用空间=${space}MB " +
                    "/dev/ptmx(可读=${ptmx.canRead()},可写=${ptmx.canWrite()})"
            )
            val provisionLog = java.io.File(containerInstaller.aicodeDir, "provision.log")
            if (provisionLog.isFile) {
                val tail = runCatching { provisionLog.readLines().takeLast(20).joinToString(" | ") }.getOrDefault("")
                FileLogger.i(TAG, "provision 日志尾部（$reason）：$tail")
            } else {
                FileLogger.i(TAG, "provision.log 不存在（初始化脚本从未执行）：${provisionLog.absolutePath}")
            }
        }.onFailure { FileLogger.w(TAG, "输出容器诊断失败", it) }
    }

    /** 在 [initScope] 中真正执行一次性初始化：解压 rootfs（基础工具由进入终端时的初始化菜单引导安装）。 */
    private suspend fun doInit(profile: ContainerProfile) {
        // installRootfsIfNeed 在真正解压/部署时回调更新进度（已安装则快路径不回调）
        containerInstaller.installRootfsIfNeed(profile) { _initProgress.value = it }
    }

    /** 查容器内 $HOME 并缓存到 [com.aicode.feature.workspace.domain.PathHomeResolver]，供各工具展开 ~。 */
    private suspend fun refreshContainerHome() {
        runCatching {
            val result = execCaptured("echo \$HOME", projectPath = null, timeoutMs = 3000)
            val home = result.output.trim().ifEmpty { null }
            if (home != null) pathHomeResolver.containerHome = home
        }.onFailure { FileLogger.w(TAG, "查容器 \$HOME 失败", it) }
    }

    /**
     * 容器首次运行后识别系统类型（读 /etc/os-release 的 ID 字段）并写入缓存；
     * 已有缓存或识别失败跳过，下次运行再试。远程 SSH 无本地 rootfs，不检测。
     */
    private suspend fun detectAndCacheOsIfNeeded(profile: ContainerProfile) {
        if (profile.mode == ExecutionMode.REMOTE_SSH) return
        if (containerOsDetector.cachedOs(profile.id) != null) return
        runCatching {
            val result = execCaptured(
                "if [ -f /etc/os-release ]; then . /etc/os-release 2>/dev/null; echo \"\$ID\"; fi",
                projectPath = null,
                timeoutMs = 3000
            )
            val osId = result.output.trim().lowercase().ifBlank { null }
            if (osId != null && result.exitCode == 0) {
                containerOsDetector.cacheOs(profile.id, osId)
                FileLogger.i(TAG, "容器系统识别: ${profile.id} -> $osId")
            }
        }.onFailure { FileLogger.w(TAG, "容器系统识别失败: ${profile.id}", it) }
    }

    /**
     * 以长驻进程方式在容器内执行命令（如 `sshd -D`）。调用前需保证容器已安装。
     * 与 [runCommandStream] 不同，这里不读取/消费输出流，由调用方决定如何处理（通常丢弃）。
     */
    fun startProotProcess(command: String, projectPath: String?): Process {
        val pb = buildProcessBuilder(buildProotInvocation(command, projectPath))
        pb.redirectErrorStream(true)
        pb.redirectInput(STDIN_FROM_DEV_NULL)
        return pb.start()
    }

    /**
     * 以长驻进程方式在容器内启动一个程序并保留**分离的** stdin/stdout/stderr，供调用方
     * 双向流式通信（如 MCP stdio server：往 stdin 写 JSON-RPC、从 stdout 读 JSON-RPC）。
     *
     * 与 [startProotProcess] 的关键区别：**不** redirectErrorStream，stderr 独立保留，
     * 保证 stdout 是干净的协议流（server 的日志走 stderr，不会污染 JSON-RPC）。
     *
     * [program] 为容器内可执行文件名/路径（如 `npx`），[programArgs] 为其参数，二者经
     * `/bin/sh -c 'exec "$0" "$@"'` 逐项透传，避免 shell 引号/转义问题。[extraEnv] 叠加到
     * 容器默认环境（覆盖同名项）。调用前需保证容器已安装（[ensureInstalled]）。
     */
    fun startStdioProcess(
        program: String,
        programArgs: List<String>,
        projectPath: String?,
        extraEnv: Map<String, String> = emptyMap(),
        profile: ContainerProfile = currentProfile,
        workingDir: String? = null
    ): Process {
        val invocation = buildStdioInvocation(program, programArgs, projectPath, extraEnv, profile, workingDir)
        val pb = buildProcessBuilder(invocation)
        // 刻意不 redirectErrorStream：stdout 留给 JSON-RPC，stderr 由调用方单独消费。
        // 同样刻意不重定向 stdin：这里的 stdin 就是 JSON-RPC 的请求通道，接 /dev/null 会让 server 立刻收到 EOF 退出。
        return pb.start()
    }

    /**
     * LSP 专用 stdio 启动：只构造最小的 PRoot 调用，刻意不复用 [startStdioProcess] 的
     * profile.extraBindings / extraArgs / profile.env / 代理鉴权环境。
     *
     * - [hostLspDir] 非 null：内置 ty 模式，绑定该目录到 [LSP_GUEST_DIR]，program 必须是其下可执行文件。
     *   PRoot `-b` 不提供只读语义，写入面由宿主文件 0555 权限收敛。
     * - [hostLspDir] 为 null：插件模式，用固定 PATH 执行容器内已安装程序（如 gopls）；不挂载 App 资产。
     *
     * 两种模式都固定工作区绑定 `/root/workspace`，不追加用户 profile 绑定，也不注入会话凭据。
     * 调用方必须保证容器已就绪、工作区路径已做过上层语义校验。
     */
    fun startLspStdioProcess(
        program: String,
        programArgs: List<String>,
        projectPath: String,
        profile: ContainerProfile,
        hostLspDir: java.io.File? = null
    ): Process {
        val invocation = buildLspInvocation(program, programArgs, projectPath, profile, hostLspDir)
        val processBuilder = buildLspProcessBuilder(invocation)
        // stdout 是 LSP Content-Length 帧，stderr 由协议层单独消费，不能合并。
        processBuilder.redirectErrorStream(false)
        FileLogger.i(TAG, "启动 LSP PRoot 进程：profile=${profile.id}")
        return processBuilder.start()
    }

    /**
     * 构造 LSP 专用 PRoot 调用。与通用容器调用隔离，安全边界由本方法自行保证：
     * - 只使用固定 ROOTFS + 固定绑定，不读取 profile.extraBindings/extraArgs；
     * - 内置 ty 目录必须位于 App 私有目录且不得是符号链接；插件命令必须是 bare PATH 名或
     *   trusted 绝对路径，禁止 cwd 相对执行；
     * - 固定 PATH/HOME/TMPDIR/LANG；内置模式额外带 ty 约束；不注入代理、git、MCP 或会话凭据。
     */
    private fun buildLspInvocation(
        program: String,
        programArgs: List<String>,
        projectPath: String,
        profile: ContainerProfile,
        hostLspDir: java.io.File?
    ): ProotInvocation {
        if (profile.mode == ExecutionMode.REMOTE_SSH || profile.rootfsSource is RootfsSource.RemoteSsh) {
            throw IllegalArgumentException("LSP_REMOTE_UNSUPPORTED")
        }
        if (profile.runtime != ContainerRuntime.PROOT || resolveEffectiveRuntime(profile) != ContainerRuntime.PROOT) {
            throw IllegalArgumentException("LSP_RUNTIME_UNSUPPORTED")
        }
        if (!containerInstaller.isInstalledFor(profile)) {
            throw IllegalArgumentException("LSP_CONTAINER_NOT_READY")
        }
        if (program.isBlank() || '\n' in program || '\u0000' in program) {
            throw IllegalArgumentException("LSP_COMMAND_INVALID")
        }

        val rootfs = containerInstaller.rootfsDirFor(profile).canonicalFile
        val appFiles = context.filesDir.canonicalFile
        val workspace = validateLspWorkspace(projectPath, appFiles, rootfs)

        var lspDir: java.io.File? = null
        val resolvedProgram: String
        if (hostLspDir != null) {
            val resolved = safeRealDirectory(hostLspDir) ?: throw IllegalArgumentException("LSP_COMMAND_MISSING")
            if (!resolved.path.startsWith(appFiles.path + java.io.File.separator)) {
                throw IllegalArgumentException("LSP_COMMAND_MISSING")
            }
            val prefix = LSP_GUEST_DIR + "/"
            if (!program.startsWith(prefix)) throw IllegalArgumentException("LSP_COMMAND_INVALID")
            val commandName = program.removePrefix(prefix)
            if (!isSafeSinglePathComponent(commandName)) throw IllegalArgumentException("LSP_COMMAND_INVALID")
            val hostCommand = java.io.File(resolved, commandName).canonicalFile
            if (!hostCommand.isFile || !hostCommand.canExecute() ||
                !hostCommand.path.startsWith(resolved.path + java.io.File.separator)
            ) {
                throw IllegalArgumentException("LSP_COMMAND_MISSING")
            }
            val mountPoint = java.io.File(rootfs, LSP_GUEST_DIR.removePrefix("/"))
            if (!isRealDirectory(mountPoint) ||
                !mountPoint.canonicalPath.startsWith(rootfs.path + java.io.File.separator)
            ) {
                throw IllegalArgumentException("LSP_MOUNT_POINT_INVALID")
            }
            lspDir = resolved
            resolvedProgram = program
        } else {
            // 先把 bare PATH 名解析成 rootfs 内已校验的绝对 guest 路径，避免 exec 时再次搜索 PATH。
            resolvedProgram = validateGuestProgram(rootfs, program)
            if (programArgs.any(::isUnsafeLspArg)) {
                throw IllegalArgumentException("LSP_COMMAND_INVALID")
            }
        }
        // 校验 /bin/sh 自身不会经符号链接落到工作区/已 bind 目录；执行仍保留 /bin/sh 以维持
        // BusyBox 等按 argv[0] 选择 applet 的语义。
        if (resolveGuestExecutable(rootfs, "/bin/sh") == null) {
            throw IllegalArgumentException("LSP_SHELL_INVALID")
        }
        // 所有失败可能发生在创建 guest 占位目录之前；成功路径才写空 /root/workspace。
        ensureGuestWorkspaceTarget(rootfs)

        val argv = mutableListOf(
            containerInstaller.prootBin.absolutePath,
            "-r", rootfs.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/system",
            "-0",
            "-b", "${workspace.absolutePath}:/root/workspace",
            "-w", "/root/workspace"
        )
        if (lspDir != null) {
            argv.add("-b")
            argv.add("${lspDir.absolutePath}:$LSP_GUEST_DIR")
        }
        argv.add("--kill-on-exit")
        argv.add("/bin/sh")
        argv.add("-c")
        argv.add("exec \"\$0\" \"\$@\"")
        argv.add(resolvedProgram)
        argv.addAll(programArgs)
        return ProotInvocation(argv, buildLspEnv(profile, includeTyEnv = lspDir != null))
    }

    /** LSP 专用固定环境：只带 PRoot 运行必需项与 ty 约束，不继承 profile.env / 代理 / git 凭据。 */
    private fun buildLspEnv(profile: ContainerProfile, includeTyEnv: Boolean): Map<String, String> {
        val tmp = containerInstaller.prootTmpDirFor(profile).apply { mkdirs() }
        val base = mutableMapOf(
            "PROOT_TMP_DIR" to tmp.absolutePath,
            "PROOT_LOADER" to containerInstaller.prootLoader.absolutePath,
            "PROOT_LOADER_32" to containerInstaller.prootLoader32.absolutePath,
            "LD_LIBRARY_PATH" to "/system/lib64:/system/lib",
            // 固定可信 PATH：显式排除 "."、工作区及 App 私有配置目录；包含常见用户安装目录。
            "PATH" to "/root/go/bin:/root/.local/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME" to "/root",
            "TMPDIR" to "/tmp",
            "LANG" to "C.UTF-8"
        )
        if (includeTyEnv) {
            // ty 不启用 uv，也不并发扫描整个工作区。
            base["TY_UV"] = "off"
            base["TY_MAX_PARALLELISM"] = "2"
        }
        return base
    }

    /** LSP 进程只继承 Android/动态链接器需要的少量系统变量，不继承 App 进程里的代理/凭据环境。 */
    private fun buildLspProcessBuilder(invocation: ProotInvocation): ProcessBuilder {
        val processBuilder = ProcessBuilder(invocation.argv)
        val environment = processBuilder.environment()
        environment.clear()
        for (key in LSP_INHERITED_SYSTEM_ENV) {
            System.getenv(key)?.let { environment[key] = it }
        }
        environment.putAll(invocation.env)
        return processBuilder
    }

    /** 校验 LSP 工作区：真实目录、绝对路径、不含 bind 分隔符，且不能是容器/私有资产目录本身或其祖先。 */
    private fun validateLspWorkspace(
        projectPath: String,
        appFiles: java.io.File,
        rootfs: java.io.File
    ): java.io.File {
        if (projectPath.isBlank() || !projectPath.startsWith("/") ||
            ':' in projectPath || '\n' in projectPath || '\u0000' in projectPath
        ) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        val workspace = java.io.File(projectPath).canonicalFile
        if (!workspace.isDirectory || workspace.path == "/" || workspace == appFiles) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        val aicodeDir = containerInstaller.aicodeDir.canonicalFile
        val lspRoot = java.io.File(appFiles, "lsp").canonicalFile
        for (dir in listOf(rootfs, lspRoot, aicodeDir)) {
            if (workspace == dir || workspace.path.startsWith(dir.path + java.io.File.separator)) {
                throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
            }
        }
        // 工作区不能是 App filesDir 的祖先（例如直接选 filesDir），否则会把容器/配置整体暴露给 LSP。
        if (appFiles.path.startsWith(workspace.path + java.io.File.separator)) {
            throw IllegalArgumentException("LSP_WORKSPACE_INVALID")
        }
        return workspace
    }

    /**
     * 确保 guest `/root/workspace` 是 rootfs 内的真实目录，不能是符号链接。PRoot 对 guest 绑定目标
     * 做 canonicalize，若目标是符号链接会把工作区 bind 到链接指向的位置（例如 /etc），造成宿主
     * workspace URI 与 guest 实际路径错位。目录不存在时创建空占位，不改动其中任何已有内容。
     */
    private fun ensureGuestWorkspaceTarget(rootfs: java.io.File) {
        val rootHome = java.io.File(rootfs, "root")
        if (java.nio.file.Files.exists(rootHome.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!isRealDirectory(rootHome)) throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        } else if (!rootHome.mkdir()) {
            throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        }
        val workspace = java.io.File(rootHome, "workspace")
        if (java.nio.file.Files.exists(workspace.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!isRealDirectory(workspace) ||
                !workspace.canonicalPath.startsWith(rootfs.path + java.io.File.separator)
            ) {
                throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
            }
        } else if (!workspace.mkdir()) {
            throw IllegalArgumentException("LSP_WORKSPACE_TARGET_INVALID")
        }
    }

    /**
     * 插件 LSP 命令校验：只允许 bare name（按固定 PATH 查找）或 trusted 目录下的绝对 guest 路径。
     * 返回已解析、确认可执行的精确 guest 绝对路径；调用方必须 exec 该路径，不能再次用 bare name
     * 搜索 PATH。父级/最终符号链接全部按容器语义逐段解析，最终目标不得落在用户工作区、已另行
     * bind 的系统目录或 App 私有配置目录。
     */
    private fun validateGuestProgram(rootfs: java.io.File, program: String): String {
        if (program.startsWith("-")) throw IllegalArgumentException("LSP_COMMAND_INVALID")
        val trustedPrefixes = listOf(
            "/usr/local/bin/", "/usr/bin/", "/bin/", "/usr/sbin/", "/sbin/",
            "/root/go/bin/", "/root/.local/bin/"
        )
        val isBare = '/' !in program
        if (isBare) {
            if (!isSafeSinglePathComponent(program) || program.startsWith(".")) {
                throw IllegalArgumentException("LSP_COMMAND_INVALID")
            }
            for (dir in LSP_TRUSTED_PATH_DIRS) {
                val guestPath = "$dir/$program"
                if (!guestEntryExists(rootfs, guestPath)) continue
                // 第一个命中项若解析失败/越界，直接拒绝，不继续搜索后续 PATH，保持 execvp 的“首个命中”语义。
                return requireSafeExecutable(rootfs, guestPath)
            }
            throw IllegalArgumentException("LSP_COMMAND_MISSING")
        }

        if (!program.startsWith("/") || ".." in program.split('/') ||
            trustedPrefixes.none { program.startsWith(it) }
        ) {
            throw IllegalArgumentException("LSP_COMMAND_INVALID")
        }
        if (!guestEntryExists(rootfs, program)) {
            throw IllegalArgumentException("LSP_COMMAND_MISSING")
        }
        return requireSafeExecutable(rootfs, program)
    }

    /** 解析后拒绝 shell/解释器/包管理器类启动器，避免插件借 trusted 程序执行任意命令。 */
    private fun requireSafeExecutable(rootfs: java.io.File, guestPath: String): String {
        val resolved = resolveGuestExecutable(rootfs, guestPath)
            ?: throw IllegalArgumentException("LSP_COMMAND_INVALID")
        val name = resolved.substringAfterLast('/')
        val forbidden = name in LSP_FORBIDDEN_LAUNCHERS ||
            name.startsWith("python") ||
            name.startsWith("node") ||
            name.startsWith("perl") ||
            name.startsWith("ruby") ||
            name.startsWith("php") ||
            name.startsWith("busybox") ||
            name.startsWith("env")
        if (forbidden) throw IllegalArgumentException("LSP_COMMAND_INVALID")
        return resolved
    }

    /** 插件参数不得引用 cwd 相对路径、用户工作区、临时目录或已另 bind 的系统/配置目录。 */
    private fun isUnsafeLspArg(argument: String): Boolean {
        if (argument.isEmpty()) return false
        if (argument.contains('\n') || argument.contains('\u0000')) return true
        val normalized = argument.replace('\\', '/')
        if (normalized == "." || normalized == ".." ||
            normalized.startsWith("./") || normalized.startsWith("../") ||
            "../" in normalized || "/root/workspace/" in normalized ||
            normalized == "/root/workspace"
        ) {
            return true
        }
        val protectedPrefixes = listOf(
            "/dev/", "/proc/", "/sys/", "/system/", "/root/.aicode/",
            "/tmp/", "/sdcard/", "/storage/"
        )
        return protectedPrefixes.any { normalized.startsWith(it) }
    }

    private fun guestEntryExists(rootfs: java.io.File, guestPath: String): Boolean {
        val path = java.io.File(rootfs, guestPath.trimStart('/')).toPath()
        return java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
            java.nio.file.Files.isSymbolicLink(path)
    }

    /**
     * 逐段解析 guest 路径：绝对 symlink 从 rootfs 根重新开始，相对 symlink 相对当前父目录；
     * 最终必须是 rootfs 内可执行普通文件，且不落在受保护 guest 前缀。失败/循环返回 null。
     */
    private fun resolveGuestExecutable(rootfs: java.io.File, guestPath: String): String? {
        if (!guestPath.startsWith("/")) return null
        val pending = ArrayDeque<String>()
        for (part in guestPath.trimStart('/').split('/')) {
            if (part.isNotEmpty()) pending.addLast(part)
        }
        val resolved = ArrayList<String>()
        var steps = 0
        while (pending.isNotEmpty()) {
            if (++steps > 64) return null
            val part = pending.removeFirst()
            when (part) {
                "." -> continue
                ".." -> {
                    if (resolved.isEmpty()) return null
                    resolved.removeAt(resolved.lastIndex)
                }
                else -> {
                    val candidateParts = resolved + part
                    val candidateGuest = "/" + candidateParts.joinToString("/")
                    val hostPath = java.io.File(rootfs, candidateGuest.trimStart('/'))
                    val path = hostPath.toPath()
                    if (!java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        return null
                    }
                    if (java.nio.file.Files.isSymbolicLink(path)) {
                        val target = java.nio.file.Files.readSymbolicLink(path).toString()
                        if (target.startsWith("/")) resolved.clear()
                        val targetParts = target.trimStart('/').split('/').filter { it.isNotEmpty() }
                        for (index in targetParts.indices.reversed()) pending.addFirst(targetParts[index])
                        continue
                    }
                    if (pending.isEmpty()) {
                        if (isProtectedGuestPath(candidateGuest)) return null
                        return if (java.nio.file.Files.isRegularFile(path) &&
                            java.nio.file.Files.isExecutable(path)
                        ) {
                            candidateGuest
                        } else {
                            null
                        }
                    }
                    if (!java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        return null
                    }
                    resolved.add(part)
                }
            }
        }
        return null
    }

    /** 工作区与已 bind 的 /dev /proc /sys /system、App 配置目录、临时目录不得作为最终可执行目标。 */
    private fun isProtectedGuestPath(guestPath: String): Boolean {
        val path = "/" + guestPath.trimStart('/')
        val prefixes = listOf(
            "/root/workspace/",
            "/dev/",
            "/proc/",
            "/sys/",
            "/system/",
            "/root/.aicode/",
            "/tmp/",
            "/sdcard/",
            "/storage/"
        )
        return prefixes.any { path == it.trimEnd('/') || path.startsWith(it) }
    }

    private fun isSafeSinglePathComponent(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." &&
            '/' !in name && '\\' !in name && ':' !in name &&
            '\n' !in name && '\u0000' !in name

    /** 不跟随符号链接的真实目录判断。 */
    private fun isRealDirectory(file: java.io.File): Boolean = runCatching {
        java.nio.file.Files.readAttributes(
            file.toPath(),
            java.nio.file.attribute.BasicFileAttributes::class.java,
            java.nio.file.LinkOption.NOFOLLOW_LINKS
        ).isDirectory
    }.getOrDefault(false)

    /** 真实目录（不跟随符号链接）；不存在/链接/文件均返回 null。 */
    private fun safeRealDirectory(dir: java.io.File): java.io.File? = runCatching {
        val absolute = dir.absoluteFile
        if (!java.nio.file.Files.isDirectory(absolute.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            null
        } else {
            absolute.canonicalFile
        }
    }.getOrNull()

    /**
     * 解析实际生效的本地容器运行时：
     * 仅当 profile 启用了实验性 [ContainerRuntime.TAWCROOT]、设备为 Android 10+ 64 位且 APK 内置了
     * `libtawcroot.so` 时才使用 tawcroot；否则安全回退到主力 [ContainerRuntime.PROOT]。
     */
    internal fun resolveEffectiveRuntime(profile: ContainerProfile): ContainerRuntime {
        if (profile.runtime != ContainerRuntime.TAWCROOT) return ContainerRuntime.PROOT
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            FileLogger.w(TAG, "tawcroot 需要 Android 10+，当前 API=${android.os.Build.VERSION.SDK_INT}，回退 PRoot")
            return ContainerRuntime.PROOT
        }
        if (android.os.Build.SUPPORTED_64_BIT_ABIS.isEmpty()) {
            FileLogger.w(TAG, "tawcroot 仅支持 64 位 ABI，当前设备不支持，回退 PRoot")
            return ContainerRuntime.PROOT
        }
        val bin = containerInstaller.tawcrootBin
        if (!bin.exists()) {
            FileLogger.w(TAG, "未找到 libtawcroot.so（${bin.absolutePath}），回退 PRoot")
            return ContainerRuntime.PROOT
        }
        return ContainerRuntime.TAWCROOT
    }

    /**
     * 构造「在容器内直接 exec 某程序（保留分离流）」的调用（PRoot 或实验性 tawcroot）。
     * 用 `sh -c 'exec "$0" "$@"' program arg1 arg2 …` 把参数原样交给 execvp，规避引号问题。
     */
    private fun buildStdioInvocation(
        program: String,
        programArgs: List<String>,
        projectPath: String?,
        extraEnv: Map<String, String>,
        profile: ContainerProfile,
        workingDir: String? = null
    ): ProotInvocation {
        if (resolveEffectiveRuntime(profile) == ContainerRuntime.TAWCROOT) {
            val argv = buildBaseTawcrootArgv(projectPath, profile)
            val cwd = effectiveWorkingDir(projectPath, workingDir)
            val execScript = if (cwd != null) {
                "cd ${shellSingleQuote(cwd)} && exec \"\$0\" \"\$@\""
            } else {
                "exec \"\$0\" \"\$@\""
            }
            argv.add("/bin/sh")
            argv.add("-c")
            argv.add(execScript)
            argv.add(program)
            argv.addAll(programArgs)
            return ProotInvocation(
                argv,
                buildSharedContainerEnv(profile) + profile.env + extraEnv,
                cwd = containerInstaller.rootfsDirFor(profile).absolutePath
            )
        }
        val argv = buildBaseProotArgv(projectPath, profile, workingDir)
        argv.add("/bin/sh")
        argv.add("-c")
        argv.add("exec \"\$0\" \"\$@\"")
        argv.add(program)
        argv.addAll(programArgs)
        return ProotInvocation(argv, buildContainerEnv(profile) + profile.env + extraEnv)
    }

    /**
     * 构造进入容器执行 [command] 的完整调用（argv + env）。
     * 暴露给终端会话：Termux TerminalSession 需要把可执行文件与参数分开传入。
     */
    fun buildProotInvocation(command: String, projectPath: String?): ProotInvocation {
        val profile = currentProfile
        if (resolveEffectiveRuntime(profile) == ContainerRuntime.TAWCROOT) {
            val argv = buildBaseTawcrootArgv(projectPath, profile)
            val cwd = effectiveWorkingDir(projectPath, null)
            val fullCmd = if (cwd != null) "cd ${shellSingleQuote(cwd)} && $command" else command
            argv.add(defaultShell())
            argv.add("-c")
            argv.add(fullCmd)
            return ProotInvocation(
                argv,
                buildSharedContainerEnv(profile) + profile.env,
                cwd = containerInstaller.rootfsDirFor(profile).absolutePath
            )
        }
        val argv = buildBaseProotArgv(projectPath, profile)
        // 用 [defaultShell]：bash 装好后 AI 命令与终端会话都走 bash；装机期间/失败回退 /bin/sh。
        argv.add(defaultShell())
        argv.add("-c")
        argv.add(command)
        return ProotInvocation(argv, buildContainerEnv(profile) + profile.env)
    }

    private fun effectiveWorkingDir(projectPath: String?, workingDir: String?): String? = when {
        projectPath != null -> workingDir ?: "/root/workspace"
        workingDir != null -> workingDir
        else -> null
    }

    private fun shellSingleQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"

    /**
     * 构造实验性 tawcroot 调用的公共前缀 argv（含 `--` 分隔符，不含最终的客户机命令）。
     * tawcroot CLI：`tawcroot [-s] -r ROOTFS [-b SRC:DST]... -- CMD [ARGS...]`
     * 不支持 proot 专属参数（如 `--link2symlink`、`--kill-on-exit`、`-0`、`-w`），故不注入 [ContainerProfile.extraArgs]。
     */
    private fun buildBaseTawcrootArgv(
        projectPath: String?,
        profile: ContainerProfile
    ): MutableList<String> {
        val rootfs = containerInstaller.rootfsDirFor(profile).absolutePath
        val tawcrootBin = containerInstaller.tawcrootBin.absolutePath
        val argv = mutableListOf(
            tawcrootBin,
            "-s",
            "-r", rootfs,
            "-b", "/dev:/dev",
            "-b", "/proc:/proc",
            "-b", "/sys:/sys",
            "-b", "/system:/system"
        )
        if (projectPath != null) {
            argv.add("-b")
            argv.add("$projectPath:/root/workspace")
        }
        val aicodeDir = containerInstaller.aicodeDir.apply { mkdirs() }
        argv.add("-b")
        argv.add("${aicodeDir.absolutePath}:/root/.aicode")
        for (b in profile.extraBindings) {
            argv.add("-b")
            argv.add(if (':' in b) b else "$b:$b")
        }
        argv.add("--")
        return argv
    }

    /**
     * 构造 PRoot 调用的公共前缀 argv：proot 二进制 + rootfs + 标准绑定 + 伪 root + 工作区绑定，
     * 但**不含**最终的客户机命令（由各调用方自行追加 `/bin/sh -c …` 或 `exec` 形式）。
     */
    private fun buildBaseProotArgv(
        projectPath: String?,
        profile: ContainerProfile,
        workingDir: String? = null
    ): MutableList<String> {
        val rootfs = containerInstaller.rootfsDirFor(profile).absolutePath
        val prootBin = containerInstaller.prootBin.absolutePath
        if (!containerInstaller.prootBin.exists()) {
            // 不可能缺失除非打包配置回退：jniLibs sourceSet 或 packaging.jniLibs.useLegacyPackaging
            // 丢了，此时 nativeLibraryDir 为空，proot 报 ENOENT 而看不出真因。
            FileLogger.e(TAG, "proot 不在 nativeLibraryDir：$prootBin（检查 jniLibs 与 useLegacyPackaging）")
        }
        val argv = mutableListOf(
            prootBin,
            "-r", rootfs,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-b", "/system",  // 绑定 /system 让宿主动态库可用
            "-0"              // 伪 root，apk 等需要
        )

        // 把当前工作区目录绑定到容器内 ~/workspace（即 /root/workspace），使命令与文件工具作用于同一目录
        if (projectPath != null) {
            argv.add("-b")
            argv.add("$projectPath:/root/workspace")
            argv.add("-w")
            argv.add(workingDir ?: "/root/workspace")
        } else if (workingDir != null) {
            // 插件进程不需要工作区绑定，只把 cwd 指向自己的安装目录。
            argv.add("-w")
            argv.add(workingDir)
        }

        // 把 AI 配置目录绑定到容器内 /root/.aicode（读写）：内含 skills/（load_skill 读到的指令常引用
        // skill 目录里的脚本，AI 用 execute_command 执行 `python /root/.aicode/skills/<name>/x.py` 等）与
        // mcp.json（MCP 配置）。宿主物理目录独立于 rootfs，容器升级重装不丢用户数据。
        // 基础解释器 python3(3.12) 与 git 由进入终端时的初始化菜单（provision.sh）安装；
        // node 等其他运行时仍由 skill / 用户自行保证。proot 的 -b 要求源路径存在，故先确保目录已建。
        val aicodeDir = containerInstaller.aicodeDir.apply { mkdirs() }
        argv.add("-b")
        argv.add("${aicodeDir.absolutePath}:/root/.aicode")

        // profile 的额外绑定与参数：内置与导入容器默认也在此注入（见 ContainerProfile.DEFAULT_PROOT_ARGS），
        // 与用户手动添加同一条路径，保证参数落在 argv 末尾。
        for (b in profile.extraBindings) {
            argv.add("-b")
            argv.add(b)
        }
        argv.addAll(profile.extraArgs)

        return argv
    }

    /** 容器内进程的标准环境变量（proot loader / 动态库 / 共享容器环境）。 */
    private fun buildContainerEnv(profile: ContainerProfile): Map<String, String> {
        return mapOf(
            // Android proot 必需的环境变量
            "PROOT_TMP_DIR" to containerInstaller.prootTmpDirFor(profile).apply { mkdirs() }.absolutePath, // Android 没有 /tmp
            // Termux proot 的 loader 分离，必须用 PROOT_LOADER/_32 指向，否则无法注入子进程而起不来。
            "PROOT_LOADER" to containerInstaller.prootLoader.absolutePath,
            "PROOT_LOADER_32" to containerInstaller.prootLoader32.absolutePath,
            "LD_LIBRARY_PATH" to "/system/lib64:/system/lib"
        ) + buildSharedContainerEnv(profile)
    }

    /** PRoot 与 tawcroot 共享的容器内环境变量（PATH / HOME / TMPDIR / GIT / TZ / 代理等）。 */
    private fun buildSharedContainerEnv(profile: ContainerProfile): Map<String, String> {
        // 确保容器内 /tmp 存在（TMPDIR=/tmp）
        containerInstaller.prootTmpDirFor(profile).apply { mkdirs() }
        return mapOf(
            // 说明（statx / seccomp）：旧 proot 5.1.0 的 seccomp 过滤表没有 statx，Node 用 statx 解析
            // 模块路径会拿到未翻译的 ~/workspace/xxx → ENOENT「Cannot find module」。Termux proot
            // (5.1.107.x) 的 seccomp 过滤表已包含 statx，默认 seccomp 模式即可正确翻译，故此处
            // **刻意不设 PROOT_NO_SECCOMP**——这正是 Termux 自己用 proot 的方式；强制全量 ptrace
            // (PROOT_NO_SECCOMP=1) 反而在本设备触发过 ptrace(PEEKDATA) I/O error。
            // 前缀 /root/.aicode/bin：容器内 aicode 环境工具（见 ContainerInstaller.extractEnvTool）。
            // /usr/local/bin 供 skills.sh CLI 等自装工具使用：容器内 shell 以非登录方式启动（bash -c），
            // 不加载 /etc/profile，不在此处列出则这些命令名不可达。
            "PATH" to "/root/.aicode/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "HOME" to "/root",
            // 宿主进程环境的 TMPDIR 指向 App 缓存目录（/data/user/0/<pkg>/cache），容器内 /data 未挂载、
            // 该路径不存在——mktemp/dpkg 等会因找不到临时目录失败，故显式覆盖为容器内 /tmp。
            "TMPDIR" to "/tmp",
            // git 全局配置指向持久挂载里的 .gitconfig（/root/.aicode 绑定到宿主 filesDir/aicode，
            // 跨 rootfs 升级不丢）。git-credentials 同放该目录，credential.helper=store 经此读；
            // credential.helper 由 provision.sh 经 includeIf 限定 /root/workspace/ 加载（最小化注入）。
            "GIT_CONFIG_GLOBAL" to "/root/.aicode/.gitconfig",
            // safe.directory=* 关掉 git 的 dubious ownership 检查。用户自选的外部工作区落在
            // sdcardfs/FUSE 存储，其合成的文件属主 uid 与 proot 内 euid(0) 不一致，git 判为可疑属主
            // 后 fatal 拒绝操作——表现为 `git init` 成功（init 不查属主）但随后 `git rev-parse` 全部失败，
            // Git 页因此一直显示「未初始化」。容器是单用户沙盒，不存在跨用户仓库，全量放行是安全的。
            // 用 GIT_CONFIG_COUNT 注入而非写进 .gitconfig：对已初始化的旧容器也立即生效，且不改用户配置文件。
            // Git 页 / 终端 / agent 都经此环境启动，一处覆盖全部本地 git 入口。
            "GIT_CONFIG_COUNT" to "1",
            "GIT_CONFIG_KEY_0" to "safe.directory",
            "GIT_CONFIG_VALUE_0" to "*",
            "TERM" to "xterm-256color",
            "LANG" to "C.UTF-8",
            // 时区跟随手机：容器镜像默认写死 UTC（/etc/localtime → Etc/UTC），注入 TZ 后
            // date/Python/Node/Go/JVM 等按手机当前时区显示；改手机时区后新起的命令即生效。
            "TZ" to containerTimeZone(profile)
            // 全局 HTTP 代理：开启时注入 HTTP_PROXY/HTTPS_PROXY/ALL_PROXY/NO_PROXY，
            // 容器内 curl/git/npm/pip 等一律走代理；关闭或配置不完整时为空 map 不影响直连。
        ) + com.aicode.core.net.AppProxy.proxyEnv(context)
    }

    /**
     * 容器内时区（TZ 环境变量值），跟随手机当前系统时区。
     *
     * glibc 认 TZ 且优先于 /etc/localtime，注入后容器内所有本地命令都按手机时区显示。
     * 优先用 IANA 名（含 DST 规则），但需 rootfs 的 /usr/share/zoneinfo 里真有该文件——Alpine
     * 等精简镜像默认不带 tzdata，或系统返回 "GMT+08:00" 这类非 IANA 名时会缺失；此时退化成
     * 按当前 UTC 偏移生成的 POSIX 写法（如 `<UTC+8>-8`），不处理 DST 但总能生效。
     */
    private fun containerTimeZone(profile: ContainerProfile): String {
        val timeZone = java.util.TimeZone.getDefault()
        val zoneInfoFile = java.io.File(
            containerInstaller.rootfsDirFor(profile),
            "usr/share/zoneinfo/${timeZone.id}"
        )
        if (zoneInfoFile.isFile) return timeZone.id

        // localMinutes 是本地相对 UTC 的偏移（东八区 = +480）。名字按直观方向写成 UTC+8，
        // POSIX 的 offset 符号与之相反（东八区写作 -8），若两者同号会显示成 "UTC-8" 让人误判西八区。
        // 名字只取整小时（musl 的 std 名不接受 ':'），offset 用完整 hh:mm 保证分钟级时区也精确。
        val localMinutes = timeZone.getOffset(System.currentTimeMillis()) / 60_000
        if (localMinutes == 0) return "UTC0"
        val absMinutes = Math.abs(localMinutes)
        val hours = absMinutes / 60
        val minutes = absMinutes % 60
        val localSign = if (localMinutes > 0) "+" else "-"
        val posixSign = if (localMinutes > 0) "-" else "+"
        val posixOffset = if (minutes == 0) "$hours" else "%d:%02d".format(hours, minutes)
        return "<UTC$localSign$hours>$posixSign$posixOffset"
    }

    private fun buildProcessBuilder(invocation: ProotInvocation): ProcessBuilder {
        val processBuilder = ProcessBuilder(invocation.argv)
        processBuilder.environment().putAll(invocation.env)
        invocation.cwd?.let { processBuilder.directory(java.io.File(it)) }
        return processBuilder
    }

    private fun buildNativeProcess(command: String, projectPath: String?): ProcessBuilder {
        // Fallback to Android's native shell
        val processBuilder = ProcessBuilder("/system/bin/sh", "-c", command)
        if (projectPath != null) {
            processBuilder.directory(java.io.File(projectPath))
        }
        return processBuilder
    }
}
