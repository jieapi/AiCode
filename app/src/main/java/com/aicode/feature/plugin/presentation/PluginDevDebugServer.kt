package com.aicode.feature.plugin.presentation

import android.content.Context
import com.aicode.core.plugin.PluginPage
import com.aicode.core.util.FileLogger
import com.aicode.core.util.LogLevel
import com.aicode.feature.execution.domain.ContainerInstaller
import com.aicode.feature.plugin.data.PluginDevSettingsRepository
import com.aicode.feature.plugin.data.SOURCE_DEVELOPMENT
import com.aicode.feature.plugin.domain.InstalledPlugin
import com.aicode.feature.plugin.domain.PluginContent
import com.aicode.feature.plugin.domain.PluginError
import com.aicode.feature.plugin.domain.PluginHostException
import com.aicode.feature.plugin.domain.PluginManifestParser
import com.aicode.feature.plugin.domain.PluginManager
import com.aicode.feature.plugin.runtime.PluginDevHostMocks
import com.aicode.feature.plugin.runtime.PluginDevPageServerState
import com.aicode.feature.plugin.runtime.PluginLog
import com.aicode.feature.plugin.runtime.PluginProcessException
import com.aicode.feature.plugin.runtime.PluginRuntimeManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 调试桥业务错误；code 与宿主插件错误码风格一致，由 [PluginDevDebugServer] 转成 JSON 响应。 */
internal class DevBridgeException(val code: String, override val message: String) : Exception(message)

/**
 * 开发者侧载调试桥：仅开发者侧载开启时在 loopback 启动的 HTTP 服务，让容器里的 AI / 脚本
 * 调用 App 内正在运行的开发服务（真实插件进程、真实宿主 API、真实 WebView 页面桥）。
 *
 * 发现文件写到 `installer.aicodeDir/run/plugin-dev-bridge.json`（容器内为 `~/.aicode/run/`），
 * 内含端口与随机 token；所有请求须带 `X-Aicode-Dev-Token`。服务只绑定 127.0.0.1，
 * 侧载关闭时停止并删除发现文件。
 */
@Singleton
class PluginDevDebugServer @Inject constructor(
    @param:ApplicationContext private val appContext: Context,
    private val installer: ContainerInstaller,
    private val pluginManager: PluginManager,
    private val runtimeManager: PluginRuntimeManager,
    private val coordinator: PluginDevProjectsCoordinator,
    private val devSettings: PluginDevSettingsRepository,
    private val uiHarness: PluginDevUiHarness
) {
    private data class LogEntry(val seq: Long, val time: Long, val level: String, val message: String)

    private data class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String
    )

    private val lock = Any()
    private val invokeMockMutex = Mutex()
    private var serverSocket: ServerSocket? = null
    private var ioScope: CoroutineScope? = null
    private var token: String? = null

    private val logSeq = AtomicLong(0)
    private val logsLock = Any()
    private val logs = ConcurrentHashMap<String, ArrayDeque<LogEntry>>()

    private val logObserver: (String, LogLevel, String) -> Unit = { pluginId, level, line ->
        recordLog(pluginId, level, line)
    }

    /** 跟随侧载开关启停调试桥；在应用初始化作用域里调用一次。 */
    fun startObserving(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            try {
                devSettings.enabled.collect { enabled ->
                    FileLogger.i(TAG, "调试桥开关: enabled=$enabled")
                    if (enabled) start() else stop()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileLogger.w(TAG, "调试桥监听失败", e)
            }
        }
    }

    private fun start() {
        synchronized(lock) {
            if (serverSocket != null) return
            val socket = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16)
                }
            } catch (e: Exception) {
                FileLogger.w(TAG, "启动插件调试桥失败", e)
                return
            }
            val newToken = ByteArray(16).also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
            val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            serverSocket = socket
            ioScope = newScope
            token = newToken
            writeDiscovery(socket.localPort, newToken)
            ensureDevCli()
            PluginLog.observer = logObserver
            newScope.launch {
                while (true) {
                    val connection = try {
                        socket.accept()
                    } catch (e: Exception) {
                        break
                    }
                    launch { handleConnection(connection) }
                }
            }
            FileLogger.i(TAG, "插件调试桥已启动: 127.0.0.1:${socket.localPort}，发现文件 ${discoveryFile().absolutePath}")
        }
    }

    private fun stop() {
        synchronized(lock) {
            val socket = serverSocket ?: return
            serverSocket = null
            ioScope?.cancel()
            ioScope = null
            token = null
            runCatching { socket.close() }
            if (PluginLog.observer === logObserver) PluginLog.observer = null
            runCatching { discoveryFile().delete() }
            uiHarness.closeAllAsync()
            FileLogger.i(TAG, "插件调试桥已停止")
        }
    }

    private fun discoveryFile(): File = File(File(installer.aicodeDir, "run"), DISCOVERY_FILE)

    /** 把调试 CLI 释放到容器可见的 `~/.aicode/lib/plugin-dev/dev-cli.mjs`，内容一致时不重写。 */
    private fun ensureDevCli() {
        val target = File(File(installer.aicodeDir, DEV_CLI_DIR), DEV_CLI_NAME)
        runCatching {
            val bytes = appContext.assets.open("plugin-dev/$DEV_CLI_NAME").use { it.readBytes() }
            if (!target.isFile || !target.readBytes().contentEquals(bytes)) {
                target.parentFile?.mkdirs()
                target.writeBytes(bytes)
            }
        }.onFailure { FileLogger.w(TAG, "释放调试 CLI 失败", it) }
    }

    private fun writeDiscovery(port: Int, value: String) {
        val file = discoveryFile()
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(
                buildJsonObject {
                    put("version", BRIDGE_VERSION)
                    put("host", "127.0.0.1")
                    put("port", port)
                    put("token", value)
                    put("pid", android.os.Process.myPid())
                }.toString()
            )
        }.onFailure { FileLogger.w(TAG, "写入调试桥发现文件失败", it) }
    }

    private fun recordLog(pluginId: String, level: LogLevel, line: String) {
        val entry = LogEntry(logSeq.incrementAndGet(), System.currentTimeMillis(), levelName(level), line)
        synchronized(logsLock) {
            val queue = logs.getOrPut(pluginId) { ArrayDeque() }
            while (queue.size >= MAX_LOG_ENTRIES) queue.removeFirst()
            queue.addLast(entry)
        }
    }

    private suspend fun handleConnection(socket: Socket) {
        try {
            socket.use { connection ->
                val request = readHttpRequest(connection) ?: return
                val response = if (request.headers[TOKEN_HEADER] != token) {
                    HttpResponse(UNAUTHORIZED_STATUS, errorJson("UNAUTHORIZED", "invalid dev bridge token").toString())
                } else {
                    val payload = routeOrError(request)
                    HttpResponse(SUCCESS_STATUS, payload.toString())
                }
                writeHttpResponse(connection, response)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.w(TAG, "调试桥连接处理失败", e)
        }
    }

    private suspend fun routeOrError(request: HttpRequest): JsonElement = try {
        handleRequest(request)
    } catch (e: DevBridgeException) {
        errorJson(e.code, e.message)
    } catch (e: PluginProcessException) {
        errorJson(e.code, e.message)
    } catch (e: PluginHostException) {
        errorJson(e.code, e.message)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        FileLogger.w(TAG, "调试桥请求处理失败: ${request.method} ${request.path}", e)
        errorJson("DEV_BRIDGE_ERROR", e.message ?: e.javaClass.simpleName)
    }

    private suspend fun handleRequest(request: HttpRequest): JsonElement = when {
        request.method == "GET" && request.path == "/status" -> statusJson()
        request.method == "GET" && request.path == "/logs" -> logsJson(request.query)
        request.method == "POST" && request.path == "/reload" -> reloadJson(parseBody(request.body))
        request.method == "POST" && request.path == "/invoke" -> invokeJson(parseBody(request.body))
        request.method == "POST" && request.path == "/page/open" -> pageOpenJson(parseBody(request.body))
        request.method == "POST" && request.path == "/page/eval" -> pageEvalJson(parseBody(request.body))
        request.method == "POST" && request.path == "/page/snapshot" -> pageSnapshotJson(parseBody(request.body))
        request.method == "POST" && request.path == "/page/close" -> pageCloseJson(parseBody(request.body))
        else -> throw DevBridgeException("NOT_FOUND", "unknown endpoint: ${request.method} ${request.path}")
    }

    private suspend fun statusJson(): JsonElement {
        pluginManager.ensureLoaded()
        if (coordinator.devProjects.value.isEmpty()) coordinator.refreshNow()
        val installations = pluginManager.plugins.value
        val projects = coordinator.devProjects.value.map { project ->
            val id = PluginManifestParser.developmentPluginId(project.pluginId)
            val installed = installations.firstOrNull { it.id == id }
            val plugin = installed ?: project.preview
            val content = plugin?.content
            buildJsonObject {
                put("dirName", project.dirName)
                put("manifestId", project.pluginId)
                put("pluginId", id)
                put("version", project.version)
                put("installed", project.installedDevelopment)
                put("enabled", installed?.record?.enabled ?: false)
                put("active", installed?.isActive ?: false)
                project.error?.let { put("error", it.name) }
                val server = PluginDevPageServerState.get(id)
                put("pageServerPort", if (server != null) JsonPrimitive(server.port) else JsonNull)
                put("pages", JsonArray(pagesOf(content).map { page ->
                    buildJsonObject {
                        put("id", page.localId)
                        put("file", page.pageFile)
                    }
                }))
                put("tools", JsonArray(content?.tools?.map { tool ->
                    buildJsonObject {
                        put("id", tool.localId)
                        put("handler", tool.handler)
                    }
                }.orEmpty()))
                put("hooks", JsonArray(content?.hooks?.map { hook ->
                    buildJsonObject {
                        put("id", hook.localId)
                        put("event", hook.event)
                        put("handler", hook.handler)
                    }
                }.orEmpty()))
            }
        }
        return buildJsonObject {
            put("ok", true)
            put("projects", JsonArray(projects))
        }
    }

    private suspend fun invokeJson(body: JsonObject): JsonElement {
        val ref = requiredString(body, "plugin")
        val plugin = findDevPlugin(ref)
            ?: throw DevBridgeException("PLUGIN_NOT_FOUND", "dev plugin not found or not registered: $ref")
        if (!plugin.isActive) {
            throw DevBridgeException("PLUGIN_INACTIVE", "plugin is not active: ${plugin.id}")
        }
        val runtime = plugin.content.runtime
            ?: throw DevBridgeException("RUNTIME_UNAVAILABLE", "plugin has no runtime: ${plugin.id}")
        val method = optionalString(body, "method") ?: "tool.invoke"
        val handler = requiredString(body, "handler")
        val args = when (val raw = body["args"]) {
            null, JsonNull -> JsonObject(emptyMap())
            is JsonObject -> raw
            else -> throw DevBridgeException("PARAM_INVALID", "args must be an object")
        }
        val timeoutMs = (optionalLong(body, "timeoutMs") ?: DEFAULT_INVOKE_TIMEOUT_MS)
            .coerceIn(MIN_INVOKE_TIMEOUT_MS, MAX_INVOKE_TIMEOUT_MS)
        val mocks = parseHostMocks(body["hostMocks"])
        val result = if (mocks.isNullOrEmpty()) {
            runtimeManager.invoke(plugin.id, plugin.record.version, runtime, handler, args, method, timeoutMs)
        } else {
            invokeMockMutex.withLock {
                PluginDevHostMocks.set(plugin.id, mocks)
                try {
                    runtimeManager.invoke(plugin.id, plugin.record.version, runtime, handler, args, method, timeoutMs)
                } finally {
                    PluginDevHostMocks.clear(plugin.id)
                }
            }
        }
        return buildJsonObject {
            put("ok", true)
            put("result", result)
        }
    }

    private fun logsJson(query: Map<String, String>): JsonElement {
        val ref = query["plugin"] ?: throw DevBridgeException("PARAM_INVALID", "missing query parameter: plugin")
        val pluginId = resolvePluginId(ref)
            ?: throw DevBridgeException("PLUGIN_NOT_FOUND", "dev plugin not found: $ref")
        val since = query["since"]?.toLongOrNull() ?: 0L
        val limit = (query["limit"]?.toIntOrNull() ?: DEFAULT_LOG_LIMIT).coerceIn(1, MAX_LOG_ENTRIES)
        val entries = synchronized(logsLock) {
            logs[pluginId]?.filter { it.seq > since }?.take(limit).orEmpty()
        }
        return buildJsonObject {
            put("ok", true)
            put("pluginId", pluginId)
            put("entries", JsonArray(entries.map { entry ->
                buildJsonObject {
                    put("seq", entry.seq)
                    put("time", entry.time)
                    put("level", entry.level)
                    put("message", entry.message)
                }
            }))
            put("nextSeq", entries.lastOrNull()?.seq ?: since)
        }
    }

    private suspend fun reloadJson(body: JsonObject): JsonElement {
        val ref = requiredString(body, "plugin")
        val project = findDevProject(ref)
            ?: throw DevBridgeException("PROJECT_NOT_FOUND", "dev project not found: $ref")
        val error: PluginError? = coordinator.reloadDevProject(project.dirName)
        return if (error == null) {
            buildJsonObject { put("ok", true) }
        } else {
            buildJsonObject {
                put("ok", false)
                put("error", buildJsonObject {
                    put("code", error.code.name)
                    put("message", error.detail)
                })
            }
        }
    }

    private suspend fun pageOpenJson(body: JsonObject): JsonElement {
        val plugin = requireActiveDevPlugin(body)
        val pages = pagesOf(plugin.content)
        val pageRef = optionalString(body, "page")
        val page = if (pageRef.isNullOrBlank()) {
            pages.firstOrNull()
        } else {
            pages.firstOrNull { matchesPage(it, pageRef) }
        } ?: throw DevBridgeException("PAGE_NOT_FOUND", "page not found: ${pageRef ?: "(default)"}")
        return uiHarness.open(plugin, page)
    }

    private suspend fun pageEvalJson(body: JsonObject): JsonElement {
        val plugin = requireActiveDevPlugin(body)
        val js = requiredRawString(body, "js")
        val timeoutMs = (optionalLong(body, "timeoutMs") ?: DEFAULT_EVAL_TIMEOUT_MS)
            .coerceIn(MIN_INVOKE_TIMEOUT_MS, MAX_EVAL_TIMEOUT_MS)
        val value = uiHarness.eval(plugin.id, js, timeoutMs)
        return buildJsonObject {
            put("ok", true)
            put("value", value)
        }
    }

    private suspend fun pageSnapshotJson(body: JsonObject): JsonElement {
        val plugin = requireActiveDevPlugin(body)
        val mode = optionalString(body, "mode") ?: "text"
        return uiHarness.snapshot(plugin.id, mode)
    }

    private suspend fun pageCloseJson(body: JsonObject): JsonElement {
        val plugin = requireActiveDevPlugin(body)
        uiHarness.close(plugin.id)
        return buildJsonObject { put("ok", true) }
    }

    private suspend fun requireActiveDevPlugin(body: JsonObject): InstalledPlugin {
        val ref = requiredString(body, "plugin")
        val plugin = findDevPlugin(ref)
            ?: throw DevBridgeException("PLUGIN_NOT_FOUND", "dev plugin not found or not registered: $ref")
        if (!plugin.isActive) {
            throw DevBridgeException("PLUGIN_INACTIVE", "plugin is not active: ${plugin.id}")
        }
        return plugin
    }

    private fun findDevPlugin(ref: String): InstalledPlugin? {
        pluginManager.ensureLoaded()
        return pluginManager.plugins.value.firstOrNull { plugin ->
            plugin.record.sourceKind == SOURCE_DEVELOPMENT && matchesRef(plugin, ref)
        }
    }

    private fun matchesRef(plugin: InstalledPlugin, ref: String): Boolean =
        plugin.id == ref ||
            plugin.id == PluginManifestParser.developmentPluginId(ref) ||
            plugin.record.devDirName == ref

    private fun findDevProject(ref: String): PluginDevProject? =
        coordinator.devProjects.value.firstOrNull { project ->
            project.dirName == ref ||
                project.pluginId == ref ||
                PluginManifestParser.developmentPluginId(project.pluginId) == ref
        }

    private fun resolvePluginId(ref: String): String? =
        findDevPlugin(ref)?.id
            ?: findDevProject(ref)?.let { PluginManifestParser.developmentPluginId(it.pluginId) }

    private fun pagesOf(content: PluginContent?): List<PluginPage> {
        if (content == null) return emptyList()
        val pages = ArrayList<PluginPage>()
        content.configPage?.let { pages += it }
        content.uiEntries.forEach { entry -> entry.page?.let { pages += it } }
        content.workspaceTools.forEach { tool ->
            pages += PluginPage(
                pluginId = tool.pluginId,
                localId = tool.localId,
                title = tool.title,
                slot = "workspace",
                pageFile = tool.pageFile,
                icon = tool.icon,
                installDir = tool.installDir,
                pluginVersion = tool.pluginVersion
            )
        }
        return pages
    }

    private fun matchesPage(page: PluginPage, ref: String): Boolean {
        if (page.localId == ref || page.pageFile == ref) return true
        val name = page.pageFile.substringAfterLast('/')
        return name == ref || name.removeSuffix(".html") == ref
    }

    private fun parseHostMocks(element: JsonElement?): Map<String, JsonElement>? {
        if (element == null || element is JsonNull) return null
        val obj = element as? JsonObject
            ?: throw DevBridgeException("PARAM_INVALID", "hostMocks must be an object")
        return obj.mapValues { (method, value) ->
            if (!method.startsWith("host.")) {
                throw DevBridgeException("PARAM_INVALID", "hostMocks key must be a host.* method: $method")
            }
            value
        }
    }

    private fun parseBody(body: String): JsonObject {
        if (body.isBlank()) return JsonObject(emptyMap())
        val element = runCatching { Json.parseToJsonElement(body) }.getOrNull()
        return element as? JsonObject
            ?: throw DevBridgeException("PARAM_INVALID", "request body must be a JSON object")
    }

    private fun requiredString(body: JsonObject, key: String): String =
        optionalString(body, key)?.takeIf { it.isNotBlank() }
            ?: throw DevBridgeException("PARAM_INVALID", "missing parameter: $key")

    private fun optionalString(body: JsonObject, key: String): String? {
        val raw = body[key] ?: return null
        if (raw is JsonNull) return null
        val primitive = raw as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw DevBridgeException("PARAM_INVALID", "$key must be a string")
        }
        return primitive.content
    }

    /** 允许空串的字符串参数（如 `js`）。 */
    private fun requiredRawString(body: JsonObject, key: String): String {
        val raw = body[key] ?: throw DevBridgeException("PARAM_INVALID", "missing parameter: $key")
        val primitive = raw as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw DevBridgeException("PARAM_INVALID", "$key must be a string")
        }
        return primitive.content
    }

    private fun optionalLong(body: JsonObject, key: String): Long? {
        val raw = body[key] ?: return null
        if (raw is JsonNull) return null
        return (raw as? JsonPrimitive)?.longOrNull
            ?: throw DevBridgeException("PARAM_INVALID", "$key must be an integer")
    }

    private fun errorJson(code: String, message: String): JsonObject = buildJsonObject {
        put("ok", false)
        put("error", buildJsonObject {
            put("code", code)
            put("message", message)
        })
    }

    private fun levelName(level: LogLevel): String = when (level) {
        LogLevel.VERBOSE -> "verbose"
        LogLevel.DEBUG -> "debug"
        LogLevel.INFO -> "info"
        LogLevel.WARN -> "warn"
        LogLevel.ERROR -> "error"
        LogLevel.NONE -> "none"
    }

    private data class HttpResponse(val status: Int, val body: String)

    private fun readHttpRequest(socket: Socket): HttpRequest? {
        socket.soTimeout = REQUEST_READ_TIMEOUT_MS
        val input = BufferedInputStream(socket.getInputStream())
        val header = ByteArrayOutputStream()
        var tail = ""
        while (header.size() < MAX_HEADER_BYTES) {
            val byte = input.read()
            if (byte < 0) return null
            header.write(byte)
            tail = (tail + byte.toChar()).takeLast(4)
            if (tail == "\r\n\r\n") break
        }
        val lines = header.toString(Charsets.ISO_8859_1.name()).split("\r\n")
        val requestLine = lines.firstOrNull()?.split(" ")?.filter { it.isNotEmpty() }.orEmpty()
        if (requestLine.size < 2) return null
        val method = requestLine[0].uppercase(Locale.ROOT)
        val target = requestLine[1]
        val headers = LinkedHashMap<String, String>()
        for (index in 1 until lines.size) {
            val line = lines[index]
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length < 0 || length > MAX_BODY_BYTES) throw DevBridgeException("PARAM_INVALID", "request body too large")
        val bodyBytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = input.read(bodyBytes, read, length - read)
            if (count < 0) break
            read += count
        }
        val body = String(bodyBytes, 0, read, Charsets.UTF_8)
        val queryText = target.substringAfter('?', "")
        return HttpRequest(
            method = method,
            path = target.substringBefore('?'),
            query = parseQuery(queryText),
            headers = headers,
            body = body
        )
    }

    private fun parseQuery(text: String): Map<String, String> {
        if (text.isEmpty()) return emptyMap()
        val query = LinkedHashMap<String, String>()
        for (part in text.split('&')) {
            if (part.isEmpty()) continue
            val name = decode(part.substringBefore('='))
            val value = decode(part.substringAfter('=', ""))
            query[name] = value
        }
        return query
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrDefault(value)

    private fun writeHttpResponse(socket: Socket, response: HttpResponse) {
        val bytes = response.body.toByteArray(Charsets.UTF_8)
        val reason = if (response.status == UNAUTHORIZED_STATUS) "Unauthorized" else "OK"
        val header = buildString {
            append("HTTP/1.1 ").append(response.status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.ISO_8859_1)
        socket.getOutputStream().apply {
            write(header)
            write(bytes)
            flush()
        }
    }

    private companion object {
        const val TAG = "PluginDevDebugServer"
        const val BRIDGE_VERSION = 1
        const val DISCOVERY_FILE = "plugin-dev-bridge.json"
        const val DEV_CLI_DIR = "lib/plugin-dev"
        const val DEV_CLI_NAME = "dev-cli.mjs"
        const val TOKEN_HEADER = "x-aicode-dev-token"
        const val SUCCESS_STATUS = 200
        const val UNAUTHORIZED_STATUS = 401
        const val MAX_HEADER_BYTES = 64 * 1024
        const val MAX_BODY_BYTES = 8 * 1024 * 1024
        const val REQUEST_READ_TIMEOUT_MS = 10_000
        const val MAX_LOG_ENTRIES = 500
        const val DEFAULT_LOG_LIMIT = 200
        const val DEFAULT_INVOKE_TIMEOUT_MS = 120_000L
        const val MIN_INVOKE_TIMEOUT_MS = 1_000L
        const val MAX_INVOKE_TIMEOUT_MS = 600_000L
        const val DEFAULT_EVAL_TIMEOUT_MS = 60_000L
        const val MAX_EVAL_TIMEOUT_MS = 300_000L
    }
}
