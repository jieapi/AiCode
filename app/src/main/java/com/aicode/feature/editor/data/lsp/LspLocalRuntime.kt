package com.aicode.feature.editor.data.lsp

import android.content.Context
import android.os.Build
import com.aicode.core.util.FileLogger
import com.aicode.feature.agent.domain.container.ContainerInstaller
import com.aicode.feature.agent.domain.container.ContainerProfile
import com.aicode.feature.agent.domain.container.ContainerRuntime
import com.aicode.feature.agent.domain.container.LinuxContainerEngine
import com.aicode.feature.agent.domain.container.RootfsSource
import com.aicode.feature.editor.domain.lsp.LspServerSpec
import com.aicode.feature.settings.data.repository.ExecutionMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** LSP 本地运行时失败类别。异常 message 只使用枚举名，不携带 stderr/argv/路径。 */
enum class LspRuntimeFailure {
    /** 设备/容器运行时/guest ABI 不在支持范围。 */
    UNSUPPORTED,

    /** 容器尚未安装或尚未完成显式准备。 */
    NEEDS_CONTAINER,

    /** 服务端命令不存在、不可执行或 spec 命令非法。 */
    MISSING_COMMAND,

    /** 维护门控、IO、资产安装或进程启动失败。 */
    FAILED
}

/** 安全失败类型：调用方可按 [reason] 展示本地化提示，不会拿到可回显的命令行/正文。 */
class LspRuntimeException(
    val reason: LspRuntimeFailure
) : Exception(reason.name)

/**
 * 内置本地 LSP 运行时：管理 ty 1.2.0 ARM64 资产的安装、容器准备、进程启动与维护门控。
 *
 * 支持边界：仅 `LOCAL_PROOT` + PRoot 运行时 + 宿主机/guest 均为 ARM64 的本地容器；远程 SSH、
 * tawcroot、x86 guest 均返回 [LspRuntimeFailure.UNSUPPORTED]。全新内置 rootfs 只在用户显式
 * 调用 [prepareBuiltinContainer] 时解压；已存在但未安装的 rootfs 一律 fail-closed，绝不自动
 * purge/reset。无真机时启动路径只能由单测和静态检查覆盖。
 *
 * [maintenanceGeneration] 在重置/删除/reimport/后端切换等维护操作开始时递增，维护期间新的
 * [start] 会被拒绝，已运行进程会被终止；维护结束后 generation 不回退，编辑器 coordinator
 * 可据此丢弃旧会话。
 */
@Singleton
class LspLocalRuntime @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val containerInstaller: ContainerInstaller,
    private val engine: LinuxContainerEngine
) {
    private companion object {
        const val TAG = "LspLocalRuntime"
        const val BUILTIN_SERVER_ID = "builtin:ty"
        const val TY_VERSION = "1.2.0"
        const val GUEST_TY_FILE = "/root/.aicode-lsp/ty"
        const val EM_AARCH64 = 183
        const val KILL_GRACE_MS = 1_500L
        val BUILTIN_COMMAND = listOf(GUEST_TY_FILE, "server")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val activeProcesses: MutableSet<Process> = ConcurrentHashMap.newKeySet<Process>()

    /** 需要维护时递增；编辑器 coordinator 用它丢弃旧 workspace 的 LSP 会话。 */
    private val _maintenanceGeneration = MutableStateFlow(0L)
    val maintenanceGeneration: StateFlow<Long> = _maintenanceGeneration.asStateFlow()

    private var maintenanceDepth = 0

    private val tyDir = File(context.filesDir, "lsp/ty/$TY_VERSION")
    private val tyFile = File(tyDir, TyAssetStore.FILE_NAME)

    /** 已在内存中校验过的 ty 文件签名（长度+修改时间），避免同一进程内每次 start 重算 31 MB 哈希。 */
    @Volatile
    private var verifiedTySignature: String? = null

    /** 上次维护强杀后仍有进程存活时为 true；后续 start/prepare 先重试清理，避免叠加进程。 */
    @Volatile
    private var cleanupBlocked = false

    private val hostHasArm64: Boolean by lazy { hasArm64Abi(Build.SUPPORTED_ABIS) }
    private val armAssetPresent: Boolean by lazy {
        runCatching {
            context.assets.list(TyAssetStore.ASSET_PATH.substringBeforeLast('/'))
                ?.any { it == TyAssetStore.ASSET_PATH.substringAfterLast('/') } == true
        }.getOrDefault(false)
    }

    /** ARM64 设备且 APK 内带 ty 资产时返回内置 server；x86solo/损坏资产返回 null。 */
    fun builtinServer(): LspServerSpec? {
        if (!hostHasArm64 || !armAssetPresent) return null
        return buildBuiltinTySpec()
    }

    /**
     * 该 profile 是否具备使用本地 LSP 运行时的前提条件。
     *
     * 未安装的容器仍可能被支持（内置全新基线可由显式准备创建；自定义未就绪由 UI 引导先用
     * 终端），因此不要因为 needs container 就误判为 unsupported。已安装的自定义容器会读取
     * rootfs 内 ELF 的 e_machine，x86 guest 明确拒绝。
     */
    fun supports(profile: ContainerProfile): Boolean {
        if (!hostHasArm64) return false
        if (profile.mode != ExecutionMode.LOCAL_PROOT) return false
        if (profile.rootfsSource is RootfsSource.RemoteSsh) return false
        if (profile.runtime != ContainerRuntime.PROOT) return false
        if (!containerInstaller.isInstalledFor(profile)) return true
        val rootfs = containerInstaller.rootfsDirFor(profile)
        if (!Files.isDirectory(rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) return false
        return rootfsGuestIsAarch64(profile)
    }

    /**
     * 是否可由当前用户点击执行显式准备。
     *
     * 内置全新 rootfs（不存在或空目录）可准备；已有内容但未安装的 rootfs 不可准备，避免
     * [ContainerInstaller] 的版本不匹配 purge 掉用户环境；自定义容器必须先由终端完成安装。
     */
    fun canPrepare(profile: ContainerProfile): Boolean {
        if (!supports(profile) || !armAssetPresent) return false
        if (containerInstaller.isInstalledFor(profile)) return true
        if (!profile.isBuiltin) return false
        return isFreshRootfs(containerInstaller.rootfsDirFor(profile))
    }

    /**
     * 容器是否已就绪到可以启动本地 LSP。这里刻意不要求 ty 已解包：内置 ty 由 [start] 首次按需
     * 原子安装；插件服务也不依赖内置资产。未安装/不支持的 profile 才返回 false。
     */
    fun isReady(profile: ContainerProfile): Boolean =
        supports(profile) && containerInstaller.isInstalledFor(profile)

    /**
     * 用户显式准备：先原子安装 ty 资产，再按需初始化全新内置 rootfs，最后创建受控挂载点。
     * 已就绪容器的 ty 资产也会由 [start] 首次按需安装；本方法额外负责新建全新内置 rootfs。
     *
     * 复用 [LinuxContainerEngine.ensureInstalledFor] 的 initMutex/initJob，与终端首次初始化不
     * 并发；不自动安装任何系统包，不对已有但未安装的 rootfs 做 reset。ty 安装失败发生在初始化
     * 之前，因此不会触碰 rootfs。
     */
    suspend fun prepareBuiltinContainer(profile: ContainerProfile) {
        lifecycleMutex.withLock {
            if (maintenanceDepth > 0) throw LspRuntimeException(LspRuntimeFailure.FAILED)
            if (cleanupBlocked) stopActiveProcesses()
            if (!supports(profile)) throw LspRuntimeException(LspRuntimeFailure.UNSUPPORTED)
            if (!armAssetPresent) throw LspRuntimeException(LspRuntimeFailure.MISSING_COMMAND)
            if (!canPrepare(profile)) throw LspRuntimeException(LspRuntimeFailure.NEEDS_CONTAINER)

            withContext(Dispatchers.IO) {
                ensureTyInstalled()

                if (!containerInstaller.isInstalledFor(profile)) {
                    val rootfs = containerInstaller.rootfsDirFor(profile)
                    if (!profile.isBuiltin || !isFreshRootfs(rootfs)) {
                        throw LspRuntimeException(LspRuntimeFailure.NEEDS_CONTAINER)
                    }
                    try {
                        // 一旦开始初始化，就等共享 engine init job 结束再释放 lifecycle 门控：
                        // 否则调用方取消后 reset 可能立刻删除正在解压的 rootfs。等待发生在 IO，
                        // 不阻塞主线程。NonCancellable 也避免 join 被调用方取消。
                        currentCoroutineContext().ensureActive()
                        withContext(NonCancellable) { engine.ensureInstalledFor(profile) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logFailure("prepare container", e)
                        throw LspRuntimeException(LspRuntimeFailure.FAILED)
                    }
                    if (!containerInstaller.isInstalledFor(profile)) {
                        throw LspRuntimeException(LspRuntimeFailure.FAILED)
                    }
                }

                ensureGuestDirectory(profile, "root/.aicode-lsp", requireEmpty = true)
                ensureGuestDirectory(profile, "root/workspace", requireEmpty = false)
            }
        }
    }

    /**
     * 启动本地 LSP 进程。调用方传入的 [projectPath] 必须是同一实例的本地工作区目录；运行时
     * 不 fallback 到宿主机执行。内置 `builtin:ty` 只接受固定 argv；其他 spec 作为插件命令，
     * 只允许固定 PATH 或 trusted 绝对路径（由 engine 校验）。
     *
     * 维护期间或服务端命令缺失时分别抛 [LspRuntimeFailure.FAILED] / [LspRuntimeFailure.MISSING_COMMAND]，
     * 不会把 stderr/启动参数放进异常。
     */
    suspend fun start(
        profile: ContainerProfile,
        projectPath: String,
        spec: LspServerSpec
    ): Process = lifecycleMutex.withLock {
        if (maintenanceDepth > 0) throw LspRuntimeException(LspRuntimeFailure.FAILED)
        if (cleanupBlocked) stopActiveProcesses()
        if (!supports(profile)) throw LspRuntimeException(LspRuntimeFailure.UNSUPPORTED)
        if (!containerInstaller.isInstalledFor(profile)) {
            throw LspRuntimeException(LspRuntimeFailure.NEEDS_CONTAINER)
        }
        if (spec.command.isEmpty()) throw LspRuntimeException(LspRuntimeFailure.MISSING_COMMAND)

        val isBuiltin = spec.id == BUILTIN_SERVER_ID
        if (isBuiltin) {
            if (!armAssetPresent || spec.command != BUILTIN_COMMAND) {
                throw LspRuntimeException(LspRuntimeFailure.MISSING_COMMAND)
            }
            // 容器已就绪时，内置服务可首次按需安装命令资产并创建专用空挂载点；
            // 但绝不自动解压/重置 rootfs（那一步仍只由 prepareBuiltinContainer 负责）。
            withContext(Dispatchers.IO) {
                ensureTyInstalled()
                ensureGuestDirectory(profile, "root/.aicode-lsp", requireEmpty = true)
            }
        }

        val caller = currentCoroutineContext()[Job]
        currentCoroutineContext().ensureActive()
        // 进程启动 + activeProcesses 登记放在 NonCancellable 的 IOCoroutine 中，保证 withContext
        // 返回时不会因调用方恰好取消而把已 spawn 的 Process 丢在登记之外。若取消已发生，下面
        // 会主动终止刚登记的进程再抛 CancellationException。
        val process = withContext(NonCancellable + Dispatchers.IO) {
            if (caller?.isActive == false) throw CancellationException("LSP start cancelled")
            val started = try {
                engine.startLspStdioProcess(
                    program = spec.command.first(),
                    programArgs = spec.command.drop(1),
                    projectPath = projectPath,
                    profile = profile,
                    hostLspDir = if (isBuiltin) tyDir else null
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("start process", e)
                throw LspRuntimeException(mapStartFailure(e))
            }
            activeProcesses.add(started)
            scope.launch {
                runCatching { started.waitFor() }
                activeProcesses.remove(started)
            }
            started
        }
        if (caller?.isActive == false) {
            stopOneProcess(process)
            throw CancellationException("LSP start cancelled")
        }
        process
    }

    /**
     * 维护门控：递增 generation、拒绝新 start、终止已运行进程，然后执行 [block]；退出时解除门控。
     * 重置/删除/reimport 必须用本方法包住 rootfs 文件操作，确保旧进程不再持有 rootfs。
     */
    suspend fun <T> withMaintenance(block: suspend () -> T): T {
        beginMaintenance()
        try {
            stopActiveProcesses()
            return block()
        } finally {
            withContext(NonCancellable) { endMaintenance() }
        }
    }

    /** 终止所有活跃 LSP 进程（维护窗口内拒绝新进程）；后端切换等场景可直接调用。 */
    suspend fun stopAll() {
        withMaintenance { }
    }

    /** 仅用于测试/诊断：当前活跃进程数。 */
    internal fun activeProcessCount(): Int = activeProcesses.size

    private suspend fun beginMaintenance() {
        lifecycleMutex.withLock {
            maintenanceDepth++
            _maintenanceGeneration.value += 1
        }
    }

    private suspend fun endMaintenance() {
        lifecycleMutex.withLock {
            if (maintenanceDepth > 0) maintenanceDepth--
        }
    }

    private suspend fun stopActiveProcesses() = withContext(Dispatchers.IO) {
        val snapshot = activeProcesses.toList()
        for (process in snapshot) {
            runCatching { process.destroy() }
        }
        for (process in snapshot) {
            runCatching { process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS) }
        }
        for (process in snapshot) {
            if (process.isAlive) runCatching { process.destroyForcibly() }
        }
        for (process in snapshot) {
            if (process.isAlive) {
                runCatching { process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS) }
            }
        }
        val survivors = snapshot.filter { it.isAlive }
        snapshot.forEach { if (!it.isAlive) activeProcesses.remove(it) }
        if (survivors.isNotEmpty()) {
            // 强杀后仍存活：fail closed，调用方必须放弃后续 rootfs 删除/重置。
            cleanupBlocked = true
            throw LspRuntimeException(LspRuntimeFailure.FAILED)
        }
        cleanupBlocked = false
    }

    /** 终止单个已登记进程；用于 start 交接期间检测到调用方取消。 */
    private suspend fun stopOneProcess(process: Process) = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { process.destroy() }
        val exited = runCatching { process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS) }
            .getOrDefault(false)
        if (!exited) {
            runCatching { process.destroyForcibly() }
            runCatching { process.waitFor(KILL_GRACE_MS, TimeUnit.MILLISECONDS) }
        }
        if (!process.isAlive) activeProcesses.remove(process)
    }

    /** 已在本进程验证过且文件签名未变时跳过；否则原子安装/校验一次。 */
    private fun ensureTyInstalled(): File {
        val signature = tySignature()
        if (signature != null && signature == verifiedTySignature && TyAssetStore.isUsable(tyFile)) {
            return tyFile
        }
        return installTyAsset()
    }

    private fun tySignature(): String? = runCatching {
        if (!TyAssetStore.isUsable(tyFile)) return null
        "${tyFile.length()}:${tyFile.lastModified()}"
    }.getOrNull()

    private fun installTyAsset(): File {
        try {
            val installed = context.assets.open(TyAssetStore.ASSET_PATH).use { input ->
                TyAssetStore.install(input, tyDir)
            }
            verifiedTySignature = "${installed.length()}:${installed.lastModified()}"
            return installed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("install ty", e)
            throw LspRuntimeException(
                if (e.message?.startsWith("LSP_ASSET") == true ||
                    e.message?.startsWith("LSP_COMMAND_HASH") == true
                ) {
                    LspRuntimeFailure.MISSING_COMMAND
                } else {
                    LspRuntimeFailure.FAILED
                }
            )
        }
    }

    private fun mapStartFailure(error: Exception): LspRuntimeFailure = when (error.message) {
        "LSP_RUNTIME_UNSUPPORTED", "LSP_REMOTE_UNSUPPORTED" -> LspRuntimeFailure.UNSUPPORTED
        "LSP_CONTAINER_NOT_READY", "LSP_MOUNT_POINT_INVALID" -> LspRuntimeFailure.NEEDS_CONTAINER
        "LSP_COMMAND_MISSING", "LSP_COMMAND_INVALID" -> LspRuntimeFailure.MISSING_COMMAND
        else -> LspRuntimeFailure.FAILED
    }

    private fun logFailure(operation: String, error: Exception) {
        FileLogger.w(TAG, "LSP $operation failed: ${error.javaClass.simpleName}")
    }

    private fun isFreshRootfs(dir: File): Boolean {
        val path = dir.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return false
        return dir.list()?.isEmpty() == true
    }

    /**
     * 在 rootfs 内逐级创建真实目录；任一层是符号链接/文件都拒绝，避免 PRoot 把绑定目标
     * canonicalize 到用户已有目录（例如 /etc）。挂载点要求为空，不隐藏已有内容。
     */
    private fun ensureGuestDirectory(profile: ContainerProfile, relative: String, requireEmpty: Boolean): File {
        val rootfs = containerInstaller.rootfsDirFor(profile)
        if (!Files.isDirectory(rootfs.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw LspRuntimeException(LspRuntimeFailure.FAILED)
        }
        val rootPath = rootfs.canonicalPath + File.separator
        var current = rootfs
        for (part in relative.split('/')) {
            if (part.isEmpty() || part == "." || part == "..") {
                throw LspRuntimeException(LspRuntimeFailure.FAILED)
            }
            current = File(current, part)
            val path = current.toPath()
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ||
                    !current.canonicalPath.startsWith(rootPath)
                ) {
                    throw LspRuntimeException(LspRuntimeFailure.FAILED)
                }
                if (requireEmpty && current == File(rootfs, relative) &&
                    current.list()?.isEmpty() != true
                ) {
                    throw LspRuntimeException(LspRuntimeFailure.FAILED)
                }
            } else if (!current.mkdir()) {
                throw LspRuntimeException(LspRuntimeFailure.FAILED)
            }
        }
        return current
    }

    private fun rootfsGuestIsAarch64(profile: ContainerProfile): Boolean {
        val rootfs = containerInstaller.rootfsDirFor(profile)
        val machine = detectGuestMachine(rootfs)
        if (machine != null) return machine == EM_AARCH64
        // 内置 rootfs 资产是 ARM 构建专用；只有设备本身是 ARM64 才会走到这里。
        return profile.isBuiltin && containerInstaller.ASSET_DIR == "container/arm"
    }

    private fun detectGuestMachine(rootfs: File): Int? {
        val candidates = listOf("bin/sh", "bin/busybox", "usr/bin/env", "bin/ls")
        for (candidate in candidates) {
            val file = resolveRootfsFile(rootfs, candidate) ?: continue
            val machine = readElfMachine(file) ?: continue
            return machine
        }
        return null
    }

    /** 以容器语义解析 rootfs 内符号链接（绝对链接从 rootfs 根开始），拒绝越界/循环。 */
    private fun resolveRootfsFile(rootfs: File, relative: String): File? {
        var current = File(rootfs, relative).absoluteFile.normalize()
        val rootPath = rootfs.toPath().normalize()
        repeat(8) {
            val path = current.toPath().normalize()
            if (!path.startsWith(rootPath)) return null
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
            if (Files.isSymbolicLink(path)) {
                val link = Files.readSymbolicLink(path)
                current = if (link.isAbsolute) {
                    File(rootfs, link.toString().trimStart('/'))
                } else {
                    File(path.parent.toFile(), link.toString())
                }.normalize()
            } else {
                return if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) current else null
            }
        }
        return null
    }
}

/** ARM64 设备判断（不依赖 Android Build，便于纯 JVM 单测）。 */
internal fun hasArm64Abi(abis: Array<String>): Boolean =
    abis.any { it.equals("arm64-v8a", ignoreCase = true) || it.equals("aarch64", ignoreCase = true) }

/** 读取 ELF64 小端 e_machine；非 ELF/32 位/大端返回 null。 */
internal fun readElfMachine(file: File): Int? {
    return try {
        val header = ByteArray(20)
        FileInputStream(file).use { input ->
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read < 0) return null
                offset += read
            }
        }
        if (header[0] != 0x7f.toByte() || header[1] != 'E'.code.toByte() ||
            header[2] != 'L'.code.toByte() || header[3] != 'F'.code.toByte()
        ) {
            return null
        }
        if (header[4] != 2.toByte() || header[5] != 1.toByte()) return null
        (header[18].toInt() and 0xff) or ((header[19].toInt() and 0xff) shl 8)
    } catch (e: Exception) {
        null
    }
}

/** 内置 ty spec：init options 与 settings.ty 同时提供同值，兼容不同客户端的读取路径。 */
internal fun buildBuiltinTySpec(): LspServerSpec {
    val initializationOptions: JsonObject = buildJsonObject {
        put("untrustedWorkspace", true)
        put("diagnosticMode", "openFilesOnly")
        putJsonObject("completions") {
            put("autoImport", false)
        }
    }
    val settings: JsonObject = buildJsonObject {
        putJsonObject("ty") {
            put("diagnosticMode", "openFilesOnly")
            putJsonObject("completions") {
                put("autoImport", false)
            }
        }
    }
    return LspServerSpec(
        id = "builtin:ty",
        name = "ty",
        languageId = "python",
        extensions = setOf("py", "pyw", "pyi"),
        command = listOf("/root/.aicode-lsp/${TyAssetStore.FILE_NAME}", "server"),
        initializationOptions = initializationOptions,
        settings = settings
    )
}