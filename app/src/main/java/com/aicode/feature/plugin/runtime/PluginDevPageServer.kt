package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.execution.domain.TerminalSessionProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 正在运行的页面开发服务器；进程级登记，供页面加载与通信桥按插件 ID 读取。 */
object PluginDevPageServerState {
    class Server(val dir: File, val port: Int) {
        val origin: String get() = "http://127.0.0.1:$port"
    }

    private val servers = ConcurrentHashMap<String, Server>()

    fun get(pluginId: String): Server? = servers[pluginId]

    fun ids(): Set<String> = servers.keys.toSet()

    fun put(pluginId: String, dir: File, port: Int) {
        servers[pluginId] = Server(dir, port)
    }

    /** 登记一个已构造的服务器实例，供启动流程持有引用做精确清理。 */
    fun put(server: Server, pluginId: String) {
        servers[pluginId] = server
    }

    fun remove(pluginId: String) {
        servers.remove(pluginId)
    }

    fun clear() {
        servers.clear()
    }

    /**
     * 页面文件对应的开发地址；对应源码不存在时返回 null，页面继续使用构建产物。
     *
     * 清单里的 [pageFile] 指向构建产物（如 `dist/pages/config.html`），开发服务器托管的是 `src/pages/` 下的源码，
     * 两者按文件名对应；源码可以在 `src/pages/` 的子目录里，开发地址就是相对该目录的路径。
     */
    fun urlFor(pluginId: String, pageFile: String): String? {
        val server = get(pluginId) ?: return null
        val name = pageFile.replace('\\', '/').substringAfterLast('/')
        if (!name.endsWith(".html")) return null
        val pagesRoot = File(server.dir, PAGES_ROOT).canonicalFile
        val source = pagesRoot.walkTopDown()
            .onEnter { it.name != "node_modules" }
            .firstOrNull { it.isFile && it.name == name && it.canonicalFile.toPath().startsWith(pagesRoot.toPath()) }
            ?: return null
        val relative = pagesRoot.toPath().relativize(source.canonicalFile.toPath()).joinToString("/")
        return "${server.origin}/$relative"
    }

    /** 开发服务器托管的页面源码根目录，相对插件根目录。 */
    const val PAGES_ROOT = "src/pages/"
}

/**
 * 开发模式的页面开发服务器：在容器里用宿主自带的脚本为开发目录启动 Vite 开发服务器，
 * 页面从未编译的 Vue 源码加载并即时热更新。只在本地容器运行；远程模式下页面使用构建产物。
 *
 * 启停状态按插件 ID 记录在 [entries]：`tabId` 为空表示服务器正在启动、端口未知；
 * 启动期间收到停止请求时记下 [Entry.stopRequested]，启动完成后立即关闭，避免进程已起而登记被清掉的竞态。
 */
@Singleton
class PluginDevPageServer @Inject constructor(
    private val installer: ContainerInstaller,
    private val terminalProvider: TerminalSessionProvider,
    private val executionModeHolder: ExecutionModeHolder,
    @param:ApplicationContext private val appContext: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private class Entry(val dir: File) {
        @Volatile
        var tabId: String? = null

        /** 本轮登记到 [PluginDevPageServerState] 的服务器实例；清理时只移除自己这一个。 */
        @Volatile
        var server: PluginDevPageServerState.Server? = null

        /** 已请求停止但进程尚未关闭；启动流程完成后据此立即关闭。 */
        @Volatile
        var stopRequested = false
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val lock = Any()

    /** 页面开发服务器可用：本地容器，且开发目录存在 src/pages 下的页面入口。 */
    fun supports(dir: File): Boolean =
        !executionModeHolder.currentBackend().capabilities.isRemoteEnvironment &&
            File(dir, "${PluginDevPageServerState.PAGES_ROOT}").listFiles()?.any { it.isFile && it.name.endsWith(".html") } == true

    /** 服务器已启动并登记端口；仍在启动中的不算。 */
    fun isReady(pluginId: String): Boolean = PluginDevPageServerState.get(pluginId) != null

    /** 已启动或正在启动。 */
    fun isRunning(pluginId: String): Boolean = entries.containsKey(pluginId)

    fun start(pluginId: String, dir: File) {
        synchronized(lock) {
            if (entries.containsKey(pluginId)) return
            entries[pluginId] = Entry(dir)
        }
        scope.launch {
            val entry = entries[pluginId] ?: return@launch
            try {
                var restarts = 0
                var tabId = launchServer(pluginId, dir, entry) ?: return@launch
                if (entry.stopRequested) {
                    closeTab(tabId)
                    return@launch
                }
                entry.tabId = tabId
                while (true) {
                    val output = terminalProvider.getTabOutput(tabId).orEmpty()
                    val status = terminalProvider.tabStatus(tabId)
                    if (status == null || !status.running) break
                    // esbuild 子进程被系统杀掉后 Vite 不会自行恢复，只能重启开发服务器。
                    if (output.contains(ESBUILD_DEAD)) {
                        if (restarts >= MAX_RESTARTS) {
                            FileLogger.w(TAG, "页面开发服务器反复失去 esbuild，停止重启: $pluginId")
                            break
                        }
                        restarts++
                        FileLogger.w(TAG, "页面开发服务器失去 esbuild，重启 ($restarts): $pluginId")
                        PluginDevPageServerState.remove(pluginId)
                        closeTab(tabId)
                        tabId = launchServer(pluginId, dir, entry) ?: break
                        if (entry.stopRequested) {
                            closeTab(tabId)
                            return@launch
                        }
                        entry.tabId = tabId
                    }
                    delay(SERVER_POLL_MS)
                }
            } finally {
                entries.remove(pluginId, entry)
                // 只清理本轮登记的服务器，避免误删重启后新一轮的端口。
                val mine = entry.server
                if (mine != null && PluginDevPageServerState.get(pluginId) === mine) {
                    PluginDevPageServerState.remove(pluginId)
                }
            }
        }
    }

    fun stop(pluginId: String) {
        val tabId = stopAndGetTab(pluginId) ?: return
        scope.launch { closeTab(tabId) }
    }

    /** 移除登记并返回需要关闭的终端标签；启动中的进程由启动流程自行关闭。 */
    private fun stopAndGetTab(pluginId: String): String? {
        val entry: Entry?
        val tabId: String?
        synchronized(lock) {
            entry = entries.remove(pluginId)
            tabId = entry?.tabId
            entry?.stopRequested = true
        }
        PluginDevPageServerState.remove(pluginId)
        return tabId
    }

    /** 先发 Ctrl+C 让 Vite 释放端口，等进程退出后再关闭标签；超时则直接关闭。 */
    private suspend fun closeTab(tabId: String) {
        runCatching {
            terminalProvider.writeBytesToTab(tabId, 3)
            val exited = withTimeoutOrNull(CLOSE_TIMEOUT_MS) {
                while (terminalProvider.tabStatus(tabId)?.running == true) delay(CLOSE_POLL_MS)
                true
            } ?: false
            if (!exited) FileLogger.w(TAG, "页面开发服务器未响应 Ctrl+C，直接关闭标签: $tabId")
            terminalProvider.closeTab(tabId)
        }.onFailure { FileLogger.w(TAG, "关闭页面开发服务器失败: $tabId", it) }
    }

    fun stopAll() {
        entries.keys.toList().forEach(::stop)
    }

    /** 启动服务器并等待它报告端口；失败或超时返回 null。 */
    private suspend fun launchServer(pluginId: String, dir: File, entry: Entry): String? {
        if (entry.stopRequested) return null
        val script = ensureScript() ?: return null
        val preferredPort = preferredPortFor(pluginId)
        val title = appContext.getString(R.string.plugin_dev_page_server_tab_title, pluginId)
        val tabId = try {
            terminalProvider.startPluginCommand(
                "cd ${quote(installer.containerPathFor(dir))} && node ${quote(installer.containerPathFor(script))} " +
                    "${quote(installer.containerPathFor(dir))} $preferredPort",
                title,
                pluginId
            )
        } catch (e: Exception) {
            FileLogger.w(TAG, "启动页面开发服务器失败: $pluginId", e)
            return null
        }
        val port = withTimeoutOrNull(START_TIMEOUT_MS) {
            var found: Int? = null
            while (found == null) {
                found = PORT_LINE.find(terminalProvider.getTabOutput(tabId).orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                if (found != null) break
                val status = terminalProvider.tabStatus(tabId)
                if (status == null || !status.running) break
                delay(SERVER_POLL_MS)
            }
            found
        }
        if (port == null) {
            FileLogger.w(TAG, "页面开发服务器未报告端口: $pluginId")
            runCatching { terminalProvider.closeTab(tabId) }
            return null
        }
        if (entry.stopRequested) {
            runCatching { terminalProvider.closeTab(tabId) }
            return null
        }
        entry.server = PluginDevPageServerState.Server(dir, port).also { PluginDevPageServerState.put(it, pluginId) }
        FileLogger.i(TAG, "页面开发服务器已启动: $pluginId -> 127.0.0.1:$port")
        return tabId
    }

    /** 端口由插件 ID 决定，同一插件每次启动优先拿同一个端口；被占用时脚本自行顺延。 */
    private fun preferredPortFor(pluginId: String): Int =
        BASE_PORT + (pluginId.hashCode().rem(PORT_RANGE) + PORT_RANGE).rem(PORT_RANGE)

    /** 把 APK 内的开发服务器脚本释放到容器可见目录；内容一致时不重写。 */
    private fun ensureScript(): File? {
        val target = File(installer.aicodeDir, "lib/plugin-dev/$SCRIPT_NAME")
        // 旧版本把脚本放在 plugins/dev-tools/ 下，容易和已安装插件混淆；首次启动时清理。
        val legacy = File(installer.aicodeDir, "plugins/dev-tools/$SCRIPT_NAME")
        if (legacy.isFile && legacy.delete()) {
            legacy.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
        }
        return try {
            val bytes = appContext.assets.open("plugin-dev/$SCRIPT_NAME").use { it.readBytes() }
            if (!target.isFile || !target.readBytes().contentEquals(bytes)) {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
            target
        } catch (e: Exception) {
            FileLogger.w(TAG, "释放页面开发服务器脚本失败", e)
            null
        }
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private companion object {
        const val TAG = "PluginDevPages"
        const val SCRIPT_NAME = "page-dev-server.mjs"
        const val BASE_PORT = 5173
        const val PORT_RANGE = 2000
        const val START_TIMEOUT_MS = 30_000L
        const val SERVER_POLL_MS = 500L
        const val CLOSE_TIMEOUT_MS = 5_000L
        const val CLOSE_POLL_MS = 100L
        const val MAX_RESTARTS = 5
        const val ESBUILD_DEAD = "The service is no longer running"
        val PORT_LINE = Regex("AICODE_PAGE_DEV_PORT=(\\d+)")
    }
}
