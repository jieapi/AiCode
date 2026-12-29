package com.aicode.feature.plugin.runtime

import com.aicode.core.util.FileLogger
import com.aicode.core.util.LogLevel

/**
 * 宿主侧插件日志的统一门面：tag 固定为 `plugin:<pluginId>`，正文自动前置 `[pluginId]`，
 * 与插件经 `host.log` 主动上报的日志同 tag，日志查看器按插件筛选时据此匹配。
 *
 * 只描述单个插件的事件；跨插件的全局日志（安装、注册表、商店）仍直接走 [FileLogger]。
 * 高频路径（host.* 分发、进程通道）优先用 lambda 重载，等级不够时不拼接正文。
 */
internal object PluginLog {
    private const val TAG_PREFIX = "plugin:"

    /** 调试桥监听；只在开发调试桥运行时非空，回调在记录日志的线程执行。 */
    @Volatile
    var observer: ((pluginId: String, level: LogLevel, line: String) -> Unit)? = null

    fun tag(pluginId: String): String = TAG_PREFIX + pluginId

    /** 与 [System.nanoTime] 起点配对，得到毫秒耗时；供调用日志标注延迟。 */
    fun elapsedMs(startedAtNanos: Long): Long = (System.nanoTime() - startedAtNanos) / 1_000_000

    fun d(pluginId: String, message: String) = log(LogLevel.DEBUG, pluginId) { message }

    fun d(pluginId: String, message: () -> String) = log(LogLevel.DEBUG, pluginId, message = message)

    fun i(pluginId: String, message: String) = log(LogLevel.INFO, pluginId) { message }

    fun w(pluginId: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.WARN, pluginId, throwable) { message }

    fun e(pluginId: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.ERROR, pluginId, throwable) { message }

    /** 把外部写入宿主日志的插件日志（如 host.log）同步给调试桥监听。 */
    fun observeExternal(pluginId: String, level: LogLevel, message: String) {
        val listener = observer ?: return
        runCatching { listener(pluginId, level, "[${pluginId}] $message") }
    }

    private fun log(
        level: LogLevel,
        pluginId: String,
        throwable: Throwable? = null,
        message: () -> String
    ) {
        val listener = observer
        val enabled = FileLogger.isEnabled(level)
        if (!enabled && listener == null) return
        val line = "[${pluginId}] ${message()}"
        listener?.let { runCatching { it(pluginId, level, line) } }
        if (!enabled) return
        val tag = tag(pluginId)
        when (level) {
            LogLevel.DEBUG -> FileLogger.d(tag, line)
            LogLevel.INFO -> FileLogger.i(tag, line)
            LogLevel.WARN -> FileLogger.w(tag, line, throwable)
            LogLevel.ERROR -> FileLogger.e(tag, line, throwable)
            else -> Unit
        }
    }
}
