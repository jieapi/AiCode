package com.aicode.feature.agent.domain.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.aicode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants
import javax.inject.Inject
import javax.inject.Singleton

/** Shizuku 可用状态，供设置页展示与工具执行前判定。 */
enum class ShizukuState {
    /** 未安装 Shizuku（或 Sui）。 */
    NOT_INSTALLED,

    /** 已安装但服务未运行，需用户先在 Shizuku 内启动服务。 */
    NOT_RUNNING,

    /** 服务运行中，但本应用尚未获得授权。 */
    PERMISSION_DENIED,

    /** 就绪，可执行命令。 */
    READY
}

/** 一次 Shizuku 命令执行结果。[exitCode] 为负值表示超时或启动异常。 */
data class ShizukuCommandResult(val output: String, val exitCode: Int)

/** 工作区与宿主互传文件时的中转通道。 */
enum class StagingChannel {
    /** UserService 可用：经 AIDL 写入 /data/local/tmp 临时目录。 */
    USER_SERVICE,

    /** UserService 不可用：兜底 newProcess 经 stdin/stdout 管道写入 /data/local/tmp 临时目录。 */
    REMOTE_PROCESS
}

/**
 * Shizuku 后端：以 adb shell（uid 2000）身份执行命令。
 *
 * 通过 UserService（[ShizukuShellService]）而非已弃用的 `Shizuku#newProcess` 执行命令：
 * App 绑定一个运行在 shell 进程的服务，调用其 AIDL 接口代执行，进程间只传命令与结果。
 *
 * 状态由 Shizuku 的 binder 存活/死亡与授权结果驱动，[state] 变化时设置页与工具据此响应。
 */
@Singleton
class ShizukuManager @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private companion object {
        const val TAG = "ShizukuManager"

        /** Shizuku 官方应用包名（Sui 也用它作为入口）。 */
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

        /**
         * Shizuku 客户端库依赖的权限名（见 provider aar 的 `<uses-permission>`）。
         * 实现方（官方或第三方分叉）必须定义该权限，客户端才能取得授权，故可据此反查实现包，
         * 不受实现包名变化影响。
         */
        const val SHIZUKU_PERMISSION = "moe.shizuku.manager.permission.API_V23"

        const val PERMISSION_REQUEST_CODE = 1001

        /** 服务身份 tag：不设时用类名，类名经 R8 混淆后不稳定，故显式固定。 */
        const val SERVICE_TAG = "shizuku_shell"

        /** 绑定 UserService 的等待上限（毫秒）。Shizuku 启动服务自身超时为 30 秒。 */
        const val BIND_TIMEOUT_MS = 30_000L

        /** 兜底通道读取输出的线程等待上限（毫秒）。 */
        const val READER_JOIN_TIMEOUT_MS = 2_000L

        /** 「UserService 不可用」标记的保留时长：过期后重新探测，避免系统或服务端升级后一直停在兜底通道。 */
        const val USER_SERVICE_RETRY_INTERVAL_MS = 24 * 60 * 60 * 1000L

        const val PREFS_NAME = "shizuku_manager"

        const val KEY_USER_SERVICE_UNAVAILABLE_AT = "user_service_unavailable_at"

        const val KEY_USER_SERVICE_UNAVAILABLE_VERSION = "user_service_unavailable_version"

        /** 命令超时上限（毫秒），与 [com.aicode.feature.execution.domain.CommandEngine.MAX_TIMEOUT_MS] 对齐。 */
        const val MAX_TIMEOUT_MS = 1_800_000L

        const val DOWNLOAD_URL = "https://shizuku.rikka.app/download/"

        /** 兜底通道经管道写入/读取宿主文件的超时（毫秒）。 */
        const val FILE_TRANSFER_TIMEOUT_MS = 60_000L
    }

    private val _state = MutableStateFlow(ShizukuState.NOT_INSTALLED)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    private val bindMutex = Mutex()

    private val prefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Volatile
    private var shellService: IShizukuShellService? = null

    @Volatile
    private var pendingBind: CompletableDeferred<IShizukuShellService>? = null

    /** UserService 在本机不可用（服务端拉起进程失败）时记住，后续直接走兜底通道。 */
    @Volatile
    private var userServiceUnavailable = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        shellService = null
        // 服务端进程已死，重连后是新实例，UserService 可以重新尝试。
        clearUserServiceUnavailable()
        pendingBind?.completeExceptionally(IllegalStateException("Shizuku 服务已断开"))
        pendingBind = null
        refreshState()
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { _, _ ->
        refreshState()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val bound = IShizukuShellService.Stub.asInterface(service)
            shellService = bound
            // 迟到的连接说明 UserService 实际可用，恢复该通道。
            if (userServiceUnavailable) clearUserServiceUnavailable()
            pendingBind?.complete(bound)
            pendingBind = null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            pendingBind?.completeExceptionally(IllegalStateException("Shizuku UserService 已断开"))
            pendingBind = null
            refreshState()
        }
    }

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .tag(SERVICE_TAG)
            .processNameSuffix("shizuku_shell")
            .debuggable(isDebuggable)
            .version(appVersionCode)
    }

    /** 项目未开启 BuildConfig，版本号从 PackageManager 读取（升级后自动重建 UserService）。 */
    @Suppress("DEPRECATION")
    private val appVersionCode: Int by lazy {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode.toInt()
            } else {
                info.versionCode
            }
        }.getOrDefault(1)
    }

    private val isDebuggable: Boolean by lazy {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    init {
        restoreUserServiceUnavailable()
        runCatching {
            // Sticky：binder 已就绪时立即回调，无需额外探测首帧状态。
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }.onFailure { FileLogger.w(TAG, "注册 Shizuku 监听失败: ${it.message}") }
        refreshState()
    }

    /** 重新计算并发布当前状态。 */
    fun refreshState() {
        _state.value = computeState()
    }

    private fun computeState(): ShizukuState {
        // pingBinder 与实现包名无关：任何兼容 Shizuku 协议的服务端（含改了包名的第三方分叉）
        // 只要服务在运行都能 ping 通，故先看 binder，避免被包名检查抢先判成未安装。
        if (runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            // pre-v11 无 UserService，等同不可用。
            if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) return ShizukuState.NOT_RUNNING
            val granted = runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            return if (granted) ShizukuState.READY else ShizukuState.PERMISSION_DENIED
        }
        return if (isShizukuInstalled()) ShizukuState.NOT_RUNNING else ShizukuState.NOT_INSTALLED
    }

    /**
     * 是否已安装任一 Shizuku 实现。先查官方包名（快路径），未命中再按权限定义反查，
     * 以覆盖改了包名的第三方分叉。
     */
    private fun isShizukuInstalled(): Boolean = findShizukuPackage() != null

    @Suppress("DEPRECATION")
    private fun findShizukuPackage(): String? {
        runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }
            .onSuccess { return SHIZUKU_PACKAGE }
        return runCatching {
            context.packageManager.getInstalledPackages(PackageManager.GET_PERMISSIONS)
                .firstOrNull { pkg ->
                    pkg.permissions?.any { it.name == SHIZUKU_PERMISSION } == true
                }
                ?.packageName
        }.getOrNull()
    }

    /** 申请 Shizuku 授权。需在主线程调用（Shizuku 内部要求）。 */
    fun requestPermission() {
        if (computeState() != ShizukuState.PERMISSION_DENIED) return
        runCatching { Shizuku.requestPermission(PERMISSION_REQUEST_CODE) }
            .onFailure { FileLogger.w(TAG, "申请 Shizuku 授权失败: ${it.message}") }
    }

    /** 打开 Shizuku 应用（含第三方分叉）；未安装则跳转官方下载页。 */
    fun openShizukuApp() {
        val launch = findShizukuPackage()?.let {
            context.packageManager.getLaunchIntentForPackage(it)
        }
        runCatching {
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
            } else {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }.onFailure { FileLogger.w(TAG, "打开 Shizuku 失败: ${it.message}") }
    }

    /** 执行 shell 命令。未就绪时抛异常，由调用方转成工具错误。 */
    suspend fun runCommand(command: String, timeoutMs: Long): ShizukuCommandResult {
        val timeout = timeoutMs.coerceIn(1_000L, MAX_TIMEOUT_MS).toInt()
        val service = bindForCommand()
        if (service == null) {
            return withContext(Dispatchers.IO) { runViaRemoteProcess(command, timeout) }
        }
        return withContext(Dispatchers.IO) {
            val bundle = service.exec(command, timeout)
            ShizukuCommandResult(
                output = readOutput(bundle),
                exitCode = bundle.getInt(ShizukuShellService.KEY_EXIT_CODE, ShizukuShellService.EXIT_FAILURE)
            )
        }
    }

    /** 选择本次文件搬运通道：优先 UserService（AIDL），不可用时走 newProcess 管道。 */
    suspend fun stagingChannel(): StagingChannel =
        if (bindForCommand() != null) StagingChannel.USER_SERVICE else StagingChannel.REMOTE_PROCESS

    /** 把字节写入宿主 /data/local/tmp 临时目录下的 [name]。 */
    suspend fun putStagingFile(name: String, bytes: ByteArray, channel: StagingChannel) {
        when (channel) {
            StagingChannel.USER_SERVICE -> putStagingFileViaAidl(name, bytes)
            StagingChannel.REMOTE_PROCESS -> putStagingFileViaRemoteProcess(name, bytes)
        }
    }

    /** 读取宿主 /data/local/tmp 临时目录下的 [name] 全部字节。 */
    suspend fun fetchStagingFile(name: String, channel: StagingChannel): ByteArray = when (channel) {
        StagingChannel.USER_SERVICE -> fetchStagingFileViaAidl(name)
        StagingChannel.REMOTE_PROCESS -> fetchStagingFileViaRemoteProcess(name)
    }

    /** 清理宿主临时目录下的 [name]；清理失败只记日志，不影响主流程。 */
    suspend fun removeStagingFile(name: String, channel: StagingChannel) {
        runCatching {
            when (channel) {
                StagingChannel.USER_SERVICE -> removeStagingFileViaAidl(name)
                StagingChannel.REMOTE_PROCESS -> runCommand(
                    "rm -f ${shellQuote(File(ShizukuShellService.STAGING_DIR, name).absolutePath)}",
                    5_000L
                )
            }
        }.onFailure { FileLogger.w(TAG, "清理 Shizuku 临时文件失败: $name（${it.message}）") }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /**
     * 兜底通道写入文件：起一个 `cat > 目标路径` 进程，把字节直接写进它的 stdin。
     * 不落外部存储，也不要求 shell 具备 ext_data_rw 组，所有 Android 版本一致。
     */
    private suspend fun putStagingFileViaRemoteProcess(name: String, bytes: ByteArray) {
        val path = shellQuote(File(ShizukuShellService.STAGING_DIR, name).absolutePath)
        val script = "mkdir -p ${shellQuote(ShizukuShellService.STAGING_DIR)} && cat > $path"
        withContext(Dispatchers.IO) {
            val process = newRemoteProcess(script)
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(process.outputStream).use { it.write(bytes) }
                val finished = runCatching {
                    process.waitForTimeout(FILE_TRANSFER_TIMEOUT_MS, TimeUnit.MILLISECONDS.name)
                }.getOrDefault(false)
                if (!finished) {
                    runCatching { process.destroy() }
                    throw IOException("写入宿主文件超时：$name")
                }
                val exitCode = runCatching { process.exitValue() }
                    .getOrDefault(ShizukuShellService.EXIT_FAILURE)
                if (exitCode != 0) {
                    val error = readProcessError(process)
                    throw IOException("写入宿主文件失败：${error.ifEmpty { "退出码 $exitCode" }}")
                }
            } finally {
                runCatching { process.destroy() }
            }
        }
    }

    /** 兜底通道读取文件：运行 `cat 目标路径` 并读 stdout 字节。 */
    private suspend fun fetchStagingFileViaRemoteProcess(name: String): ByteArray {
        val path = shellQuote(File(ShizukuShellService.STAGING_DIR, name).absolutePath)
        return withContext(Dispatchers.IO) {
            val process = newRemoteProcess("cat $path")
            try {
                val output = ParcelFileDescriptor.AutoCloseInputStream(process.inputStream)
                    .use { it.readBytes() }
                val finished = runCatching {
                    process.waitForTimeout(FILE_TRANSFER_TIMEOUT_MS, TimeUnit.MILLISECONDS.name)
                }.getOrDefault(false)
                if (!finished) {
                    runCatching { process.destroy() }
                    throw IOException("读取宿主文件超时：$name")
                }
                val exitCode = runCatching { process.exitValue() }
                    .getOrDefault(ShizukuShellService.EXIT_FAILURE)
                if (exitCode != 0) {
                    val error = readProcessError(process)
                    throw IOException("宿主文件不存在或读取失败：${error.ifEmpty { "退出码 $exitCode" }}")
                }
                output
            } finally {
                runCatching { process.destroy() }
            }
        }
    }

    private fun readProcessError(process: IRemoteProcess): String = runCatching {
        ParcelFileDescriptor.AutoCloseInputStream(process.errorStream)
            .bufferedReader()
            .use { it.readText() }
            .trim()
    }.getOrDefault("")

    private suspend fun putStagingFileViaAidl(name: String, bytes: ByteArray) {
        val service = requireUserServiceForFile()
        withContext(Dispatchers.IO) {
            val temp = File.createTempFile("aicode-shizuku-push-", ".tmp", context.cacheDir)
            try {
                temp.writeBytes(bytes)
                val source = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                try {
                    throwIfTransferFailed(service.putFile(name, source), "写入宿主文件失败")
                } finally {
                    source.close()
                }
            } finally {
                temp.delete()
            }
        }
    }

    private suspend fun fetchStagingFileViaAidl(name: String): ByteArray {
        val service = requireUserServiceForFile()
        return withContext(Dispatchers.IO) {
            val bundle = service.fetchFile(name)
            throwIfTransferFailed(bundle, "读取宿主文件失败")
            @Suppress("DEPRECATION")
            val descriptor = bundle.getParcelable<ParcelFileDescriptor>(ShizukuShellService.KEY_OUTPUT_FD)
                ?: throw IOException("读取宿主文件失败：没有返回文件")
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
    }

    private suspend fun removeStagingFileViaAidl(name: String) {
        val service = requireUserServiceForFile()
        withContext(Dispatchers.IO) { service.remove(name) }
    }

    private suspend fun requireUserServiceForFile(): IShizukuShellService {
        return bindForCommand()
            ?: throw IOException("Shizuku UserService 不可用，无法在宿主与工作区之间传输文件")
    }

    private fun throwIfTransferFailed(bundle: Bundle, prefix: String) {
        val error = bundle.getString(ShizukuShellService.KEY_OUTPUT)
        if (error != null) throw IOException("$prefix：$error")
    }

    /** 命令输出经 FD 回传，不截断；异常路径只有短字符串。 */
    private fun readOutput(bundle: Bundle): String {
        @Suppress("DEPRECATION")
        val descriptor = bundle.getParcelable<ParcelFileDescriptor>(ShizukuShellService.KEY_OUTPUT_FD)
        if (descriptor != null) {
            return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader()
                .use { it.readText() }
        }
        return bundle.getString(ShizukuShellService.KEY_OUTPUT).orEmpty()
    }

    /**
     * 准备 UserService。绑定失败但服务端仍可达时返回 null，改由 [runViaRemoteProcess] 兜底；
     * 服务端本身不可用（未就绪）时仍然抛错。
     */
    private suspend fun bindForCommand(): IShizukuShellService? {
        if (userServiceUnavailable) return null
        return try {
            ensureBound()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (computeState() != ShizukuState.READY) throw e
            // 部分 ROM 上 Shizuku 服务端实例化 UserService 进程会失败（framework 在 makeApplication 阶段抛异常），
            // 这条通道在本机不可用；退回服务端保留的 newProcess，避免整个工具失效。
            if (!userServiceUnavailable) {
                markUserServiceUnavailable()
                FileLogger.w(TAG, "UserService 不可用，改用服务端 newProcess：${e.message}")
            }
            null
        }
    }

    /** 幂等绑定 UserService，返回可用的 AIDL 代理。 */
    private suspend fun ensureBound(): IShizukuShellService {
        shellService?.let { return it }
        return bindMutex.withLock {
            shellService?.let { return@withLock it }
            // 等锁期间其他协程已确认不可用，直接失败，避免重复等 30 秒绑定超时。
            if (userServiceUnavailable) {
                throw IllegalStateException("Shizuku UserService 不可用")
            }
            if (computeState() != ShizukuState.READY) {
                throw IllegalStateException("Shizuku 未就绪（${_state.value}）")
            }
            bindOnce()?.let { return@withLock it }
            // 服务端为启动失败的 UserService 保留记录到自身超时，重绑只会挂回死记录；
            // 先移除记录，下次（如 Shizuku 重启后）才可能重新拉起。
            removeUserServiceRecord()
            throw IllegalStateException(
                "绑定 Shizuku 服务超时（UserService 进程未能启动，Shizuku ${shizukuVersion()}）"
            )
        }
    }

    /**
     * 移除服务端保留的 UserService 记录。
     *
     * 官方 API 的 unbindUserService(remove=true) 固定传 conn=null，部分兼容服务端（如 Stellar）
     * 会以「conn or args is null」拒绝；remove=true 时服务端并不读取 conn，
     * 直接用非空占位连接调用 AIDL，官方与兼容服务端都接受。
     */
    private fun removeUserServiceRecord() {
        runCatching {
            val service = IShizukuService.Stub.asInterface(Shizuku.getBinder())
                ?: throw IllegalStateException("Shizuku binder 不可用")
            val args = Bundle().apply {
                putParcelable(
                    ShizukuApiConstants.USER_SERVICE_ARG_COMPONENT,
                    ComponentName(context.packageName, ShizukuShellService::class.java.name)
                )
                putString(ShizukuApiConstants.USER_SERVICE_ARG_TAG, SERVICE_TAG)
                putBoolean(ShizukuApiConstants.USER_SERVICE_ARG_REMOVE, true)
            }
            service.removeUserService(
                object : IShizukuServiceConnection.Stub() {
                    override fun connected(p0: IBinder?) = Unit
                    override fun died() = Unit
                },
                args
            )
        }.onFailure { FileLogger.w(TAG, "移除 Shizuku UserService 记录失败: ${it.message}") }
    }

    /** 恢复持久化的「UserService 不可用」标记；应用升级或超过重试间隔后重新探测。 */
    private fun restoreUserServiceUnavailable() {
        val savedAt = prefs.getLong(KEY_USER_SERVICE_UNAVAILABLE_AT, 0L)
        if (savedAt <= 0L) return
        val fresh = System.currentTimeMillis() - savedAt < USER_SERVICE_RETRY_INTERVAL_MS
        val sameVersion = prefs.getInt(KEY_USER_SERVICE_UNAVAILABLE_VERSION, -1) == appVersionCode
        if (fresh && sameVersion) {
            userServiceUnavailable = true
        } else {
            clearSavedUserServiceUnavailable()
        }
    }

    private fun markUserServiceUnavailable() {
        userServiceUnavailable = true
        prefs.edit()
            .putLong(KEY_USER_SERVICE_UNAVAILABLE_AT, System.currentTimeMillis())
            .putInt(KEY_USER_SERVICE_UNAVAILABLE_VERSION, appVersionCode)
            .apply()
    }

    private fun clearUserServiceUnavailable() {
        userServiceUnavailable = false
        clearSavedUserServiceUnavailable()
    }

    private fun clearSavedUserServiceUnavailable() {
        prefs.edit()
            .remove(KEY_USER_SERVICE_UNAVAILABLE_AT)
            .remove(KEY_USER_SERVICE_UNAVAILABLE_VERSION)
            .apply()
    }

    /** 发起一次绑定并等待回调，超时或断开返回 null。 */
    private suspend fun bindOnce(): IShizukuShellService? {
        val deferred = CompletableDeferred<IShizukuShellService>()
        pendingBind = deferred
        return try {
            withContext(Dispatchers.Main) {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }
            withTimeoutOrNull(BIND_TIMEOUT_MS) { deferred.await() }
        } finally {
            if (pendingBind === deferred) pendingBind = null
        }
    }

    /** 诊断用：等不到回调时把 Shizuku 服务端版本一并报出。 */
    private fun shizukuVersion(): String =
        runCatching { Shizuku.getVersion().toString() }.getOrDefault("版本未知")

    /**
     * 兜底通道：直接调用服务端保留的 newProcess（Shizuku 13 起客户端 API 已弃用，服务端仍实现）。
     * 不经过 UserService 进程，因此在服务端拉起用户服务失败的 ROM 上仍可用。
     */
    private fun runViaRemoteProcess(command: String, timeoutMs: Int): ShizukuCommandResult {
        val process = newRemoteProcess(command)
        val stdout = StringBuilder()
        val stderr = StringBuilder()

        fun drain(descriptor: ParcelFileDescriptor?, sink: StringBuilder) = Thread {
            runCatching {
                descriptor ?: return@runCatching
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { reader ->
                    val buffer = CharArray(8 * 1024)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        synchronized(sink) { sink.append(buffer, 0, read) }
                    }
                }
            }
        }.apply { isDaemon = true }

        val outReader = drain(process.inputStream, stdout).apply { start() }
        val errReader = drain(process.errorStream, stderr).apply { start() }
        val finished = runCatching {
            process.waitForTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS.name)
        }.getOrDefault(false)
        if (!finished) runCatching { process.destroy() }
        outReader.join(READER_JOIN_TIMEOUT_MS)
        errReader.join(READER_JOIN_TIMEOUT_MS)
        val exitCode = if (finished) {
            runCatching { process.exitValue() }.getOrDefault(ShizukuShellService.EXIT_FAILURE)
        } else {
            ShizukuShellService.EXIT_TIMEOUT
        }
        val output = buildString {
            append(synchronized(stdout) { stdout.toString() })
            append(synchronized(stderr) { stderr.toString() })
        }
        return ShizukuCommandResult(output, exitCode)
    }

    /** 兜底通道起一个 shell 进程；
     * 返回的 [IRemoteProcess] 暴露 stdin/stdout/stderr，可直接传文件字节。
     */
    private fun newRemoteProcess(command: String): IRemoteProcess {
        val binder = Shizuku.getBinder()
            ?: throw IllegalStateException("Shizuku binder 不可用")
        return IShizukuService.Stub.asInterface(binder)
            .newProcess(arrayOf("sh", "-c", command), null, null)
            ?: throw IllegalStateException("Shizuku newProcess 未返回进程")
    }
}
