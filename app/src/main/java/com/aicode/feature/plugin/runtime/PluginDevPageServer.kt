package com.aicode.feature.plugin.runtime

import android.content.Context
import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.execution.domain.ExecutionModeHolder
import com.aicode.feature.execution.domain.TerminalSessionProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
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

    @Volatile
    private var servers: Map<String, Server> = emptyMap()

    fun get(pluginId: String): Server? = servers[pluginId]

    fun ids(): Set<String> = servers.keys

    fun put(pluginId: String, dir: File, port: Int) {
        servers = servers + (pluginId to Server(dir, port))
    }

    fun remove(pluginId: String) {
        servers = servers - pluginId
    }

    fun clear() {
        servers = emptyMap()
    }

    /** 页面文件对应的开发地址；对应源码不存在时返回 null，页面继续使用构建产物。 */
    fun urlFor(pluginId: String, pageFile: String): String? {
        val server = get(pluginId) ?: return null
        val name = pageFile.substringAfterLast('/')
        if (!name.endsWith(".html") || !File(server.dir, "src/pages/$name").isFile) return null
        return "${server.origin}/$name"
    }
}

/**
 * 开发模式的页面开发服务器：在容器里用宿主自带的脚本为开发目录启动 Vite 开发服务器，
 * 页面从未编译的 Vue 源码加载并即时热更新。只在本地容器运行；远程模式下页面使用构建产物。
 */
@Singleton
class PluginDevPageServer @Inject constructor(
    private val installer: ContainerInstaller,
    private val terminalProvider: TerminalSessionProvider,
    private val executionModeHolder: ExecutionModeHolder,
    @param:ApplicationContext private val appContext: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tabs = mutableMapOf<String, String>()

    /** 页面开发服务器可用：本地容器，且开发目录存在 src/pages 下的页面入口。 */
    fun supports(dir: File): Boolean =
        !executionModeHolder.currentBackend().capabilities.isRemoteEnvironment &&
            File(dir, "src/pages").listFiles()?.any { it.isFile && it.name.endsWith(".html") } == true

    fun isRunning(pluginId: String): Boolean = PluginDevPageServerState.get(pluginId) != null

    fun start(pluginId: String, dir: File) {
        if (isRunning(pluginId) || tabs.containsKey(pluginId)) return
        tabs[pluginId] = STARTING
        scope.launch {
            try {
                var restarts = 0
                var tabId = launchServer(pluginId, dir) ?: return@launch
                tabs[pluginId] = tabId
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
                        closeTab(tabId)
                        tabId = launchServer(pluginId, dir) ?: break
                        tabs[pluginId] = tabId
                    }
                    delay(SERVER_POLL_MS)
                }
            } finally {
                PluginDevPageServerState.remove(pluginId)
                tabs.remove(pluginId)
            }
        }
    }

    fun stop(pluginId: String) {
        val tabId = tabs.remove(pluginId) ?: return
        PluginDevPageServerState.remove(pluginId)
        if (tabId != STARTING) closeTab(tabId)
    }

    private fun closeTab(tabId: String) {
        runCatching {
            terminalProvider.writeBytesToTab(tabId, 3)
            terminalProvider.closeTab(tabId)
        }.onFailure { FileLogger.w(TAG, "关闭页面开发服务器失败: $tabId", it) }
    }

    fun stopAll() {
        tabs.keys.toList().forEach(::stop)
    }

    /** 启动服务器并等待它报告端口；失败或超时返回 null。 */
    private suspend fun launchServer(pluginId: String, dir: File): String? {
        val script = ensureScript() ?: return null
        val preferredPort = BASE_PORT + (pluginId.hashCode().rem(PORT_RANGE) + PORT_RANGE).rem(PORT_RANGE)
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
        PluginDevPageServerState.put(pluginId, dir, port)
        FileLogger.i(TAG, "页面开发服务器已启动: $pluginId -> 127.0.0.1:$port")
        return tabId
    }

    /** 把 APK 内的开发服务器脚本释放到容器可见目录；内容一致时不重写。 */
    private fun ensureScript(): File? {
        val target = File(installer.aicodeDir, "plugins/dev-tools/$SCRIPT_NAME")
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
        const val STARTING = ""
        const val MAX_RESTARTS = 5
        const val ESBUILD_DEAD = "The service is no longer running"
        val PORT_LINE = Regex("AICODE_PAGE_DEV_PORT=(\\d+)")
    }
}
