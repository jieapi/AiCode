package com.aicode.feature.agent.domain.root

import android.content.Context
import android.content.Intent
import android.os.Build
import com.aicode.core.util.FileLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** 设备 root 可用状态，供工具执行前判定与状态展示。 */
enum class RootState {
    /** 系统里找不到 su（或找到但完全不可用）：设备未 root。 */
    NOT_ROOTED,

    /** su 存在但调用被拒绝（Magisk/KernelSU 授权弹窗里点了拒绝，或授权超时）。 */
    DENIED,

    /** su 可用且能拿到 uid=0。 */
    READY
}

/**
 * 一次 root 命令执行结果。
 *
 * [exitCode] 为真实进程退出码；负值是本类自定义的失败原因（见 [RootManager] 的 EXIT_* 常量）：
 * 超时、su 缺失、启动失败、授权被拒——这些情况下拿不到真实退出码。
 */
data class RootCommandResult(val output: String, val exitCode: Int) {
    val isSuccess: Boolean get() = exitCode == 0
}

/**
 * Root 执行后端：以 `su -c` 在宿主 Android 系统上执行命令（uid=0）。
 *
 * 与 [com.aicode.feature.agent.domain.shizuku.ShizukuManager]（adb shell，uid=2000）互补：
 * Shizuku 无需 root，但对 `/data/data`、`/system` 写操作等仍然受限；root 则没有这层限制。
 *
 * su 的授权弹窗（Magisk / KernelSU / SuperSU）是异步的：首次调用会阻塞等待用户点「允许」，
 * 因此探测与执行都必须带超时，不能无限等待。
 */
@Singleton
class RootManager @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "RootManager"

        /** 探测超时（毫秒）。必须留出用户点授权弹窗的时间，但太久会让工具调用卡死。 */
        private const val PROBE_TIMEOUT_MS = 15_000L

        const val DEFAULT_TIMEOUT_MS = 120_000L
        const val MAX_TIMEOUT_MS = 1_800_000L

        /** 自定义失败码：su 不存在。 */
        const val EXIT_NO_SU = -1

        /** 自定义失败码：su 进程启动失败。 */
        const val EXIT_SPAWN_FAILED = -2

        /** 自定义失败码：执行超时，进程已被强制终止。 */
        const val EXIT_TIMEOUT = -3

        /** 自定义失败码：su 拒绝授权。 */
        const val EXIT_DENIED = -4

        /** 读输出线程的 join 上限（毫秒），防止 su 派生的后台进程一直占着管道导致卡死。 */
        private const val READER_JOIN_MS = 2_000L

        /**
         * 常见 su 路径。Magisk 走 `/debug_ramdisk/su`（老版本也有 `/sbin/su`），
         * KernelSU 走 `/data/adb/ksu/bin/su`，其余是 AOSP / SuperSU 时代的传统位置。
         */
        private val SU_CANDIDATES = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/vendor/bin/su",
            "/system/sbin/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su",
            "/data/adb/magisk/su"
        )
    }

    private val _state = MutableStateFlow(RootState.NOT_ROOTED)
    val state: StateFlow<RootState> = _state.asStateFlow()

    private val probeMutex = Mutex()

    /** 已确认可用的 su 路径，避免每次执行都重新扫描。 */
    @Volatile
    private var cachedSuPath: String? = null

    /** su 二进制路径：先看缓存，再按候选表扫描可执行文件。找不到返回 null。 */
    fun findSuBinary(): String? {
        cachedSuPath?.let { cached ->
            if (File(cached).canExecute()) return cached
            cachedSuPath = null
        }
        val found = SU_CANDIDATES.firstOrNull { path ->
            val file = File(path)
            file.exists() && file.canExecute()
        }
        if (found != null) cachedSuPath = found
        return found
    }

    /**
     * 刷新并返回 root 状态。
     *
     * 探测代价是起一次 `su -c id`：首次会触发授权弹窗。UI 层不要在启动时无条件调用，
     * 只在用户主动检查或工具首次使用时调用。
     */
    suspend fun refreshState(): RootState = probeMutex.withLock {
        val su = findSuBinary()
        if (su == null) {
            _state.value = RootState.NOT_ROOTED
            return@withLock RootState.NOT_ROOTED
        }
        val result = exec(su, "id", PROBE_TIMEOUT_MS)
        val state = when {
            result.exitCode == 0 && result.output.contains("uid=0") -> RootState.READY
            result.exitCode == EXIT_DENIED -> RootState.DENIED
            result.exitCode == 0 -> RootState.DENIED
            // su 存在但执行失败（无响应 / 未授权 / 被策略禁用）统一按「被拒」处理，
            // 只有找不到 su 才算未 root。
            else -> RootState.DENIED
        }
        FileLogger.d(TAG, "root 状态探测：su=$su exitCode=${result.exitCode} → $state")
        _state.value = state
        state
    }

    /** 只读缓存状态，不发起探测。 */
    val lastKnownState: RootState get() = _state.value

    /**
     * 执行一条 root 命令。命令通过 `su -c <command>` 交给系统 root shell，
     * 因此支持管道、重定向、`&&` 等 shell 语法（由设备上的 sh 解析）。
     */
    suspend fun runCommand(
        command: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): RootCommandResult = withContext(Dispatchers.IO) {
        val su = findSuBinary()
            ?: return@withContext RootCommandResult(
                "未找到 su 可执行文件，设备未 root（或 root 方案未安装 su 到常见路径）",
                EXIT_NO_SU
            )
        val boundedTimeout = timeoutMs.coerceIn(1_000L, MAX_TIMEOUT_MS)
        FileLogger.d(TAG, "root exec (timeout=${boundedTimeout}ms): $command")
        val result = exec(su, command, boundedTimeout)
        // 只有真正拿到结果时才更新状态：超时说明不了授权与否（弹窗可能还开着）。
        when (result.exitCode) {
            EXIT_DENIED -> _state.value = RootState.DENIED
            0 -> _state.value = RootState.READY
            else -> Unit
        }
        FileLogger.v(TAG, "root exec 完成，输出 ${result.output.length} 字符，退出码 ${result.exitCode}")
        result
    }

    /** 设备与 root 方案的基本信息，供工具在无 command 时回报状态。 */
    fun describeEnvironment(): String {
        val su = findSuBinary()
        return buildString {
            appendLine("root 状态：${stateHint(_state.value)}")
            appendLine("su 路径：${su ?: "未找到"}")
            appendLine("Android：${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("ABI：${Build.SUPPORTED_ABIS.joinToString(",")}")
        }.trimEnd()
    }

    /** 打开 root 管理应用（Magisk / KernelSU 等）的授权页，部分机型只能靠用户手动放行。 */
    fun openRootManager(): Boolean {
        val candidates = listOf(
            "com.topjohnwu.magisk",
            "me.weishu.kernelsu",
            "com.kingroot.kinguser",
            "eu.chainfire.supersu"
        )
        for (pkg in candidates) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                context.startActivity(intent)
                true
            } catch (e: Exception) {
                FileLogger.w(TAG, "打开 root 管理应用失败: $pkg", e)
                false
            }
        }
        return false
    }

    private fun stateHint(state: RootState): String = when (state) {
        RootState.NOT_ROOTED -> "未 root（设备没有 su）"
        RootState.DENIED -> "su 存在但未授权（请在 root 管理应用里允许本应用）"
        RootState.READY -> "已就绪（uid=0）"
    }

    /**
     * 起 `su -c` 进程并收集输出。stdout/stderr 合并，按字符上限截断由调用方负责。
     *
     * 独立线程读流：su 派生的子进程可能一直占着管道，主线程 join 会挂死；
     * 超时后 destroyForcibly，再给读线程一个很短的 join 上限就放弃。
     */
    private fun exec(su: String, command: String, timeoutMs: Long): RootCommandResult {
        val builder = ProcessBuilder(su, "-c", command)
        builder.redirectErrorStream(true)
        // 兜底 cwd：App 的 filesDir 一定可访问，避免继承到已被删除的工作目录。
        builder.directory(context.filesDir)

        val process = try {
            builder.start()
        } catch (e: IOException) {
            FileLogger.e(TAG, "启动 su 失败: $su", e)
            return RootCommandResult("启动 su 失败：${e.message}", EXIT_SPAWN_FAILED)
        }

        val output = StringBuilder()
        val reader = Thread {
            val buffer = CharArray(4096)
            try {
                process.inputStream.bufferedReader().use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        synchronized(output) { output.append(buffer, 0, read) }
                    }
                }
            } catch (_: IOException) {
                // 进程被强杀时读到 "Stream closed" 属预期，忽略。
            }
        }
        reader.isDaemon = true
        reader.start()

        val finished = try {
            process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }

        if (!finished) {
            process.destroyForcibly()
            reader.join(READER_JOIN_MS)
            val partial = synchronized(output) { output.toString() }
            return RootCommandResult(
                partial + "\n[执行超时 ${timeoutMs}ms，进程已强制终止]",
                EXIT_TIMEOUT
            )
        }

        reader.join(READER_JOIN_MS)
        val text = synchronized(output) { output.toString() }
        val exitCode = try {
            process.exitValue()
        } catch (e: IllegalThreadStateException) {
            EXIT_TIMEOUT
        }

        if (exitCode != 0 && looksDenied(text)) {
            return RootCommandResult(text, EXIT_DENIED)
        }
        return RootCommandResult(text, exitCode)
    }

    /** su 拒绝授权的典型输出（各 root 方案文案不同，统一做小写包含匹配）。 */
    private fun looksDenied(text: String): Boolean {
        if (text.isBlank()) return false
        val lower = text.lowercase()
        return lower.contains("permission denied") ||
            lower.contains("access denied") ||
            lower.contains("not allowed") ||
            lower.contains("denied su") ||
            lower.contains("su: request rejected")
    }
}