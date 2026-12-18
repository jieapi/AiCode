package com.aicode.feature.editor.domain.lsp

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 进程复用键：同工作区 + 同 profile/后端环境 + 同 server（含插件修订与命令）才复用。 */
internal data class LspProcessKey(
    val backendInstanceId: String,
    val backendEnvironmentKey: String,
    val workspaceRef: String,
    val workspacePath: String,
    val profileIdentity: String,
    val maintenanceGeneration: Long,
    val serverId: String,
    val pluginRevision: String?,
    val command: String
)

/**
 * 全局唯一的 LSP 进程持有者。任意时刻最多一个 server 进程；
 * 文档关闭后保留 15 秒供同工作区切文件复用，之后停止。
 */
internal class LspProcessHost(
    private val scope: CoroutineScope
) {
    companion object {
        private const val IDLE_STOP_MS = 15_000L
        private const val NO_OWNER = 0L
    }

    data class OpenResult(val version: Int, val opened: Boolean)

    private class Running(
        val key: LspProcessKey,
        val client: LspClient,
        var ownerId: Long,
        var openUri: String? = null
    )

    private val mutex = Mutex()
    private var current: Running? = null
    private var idleJob: Job? = null
    private val expectedStops = Collections.newSetFromMap(ConcurrentHashMap<LspClient, Boolean>())

    suspend fun acquire(
        ownerId: Long,
        key: LspProcessKey,
        start: suspend () -> LspClient
    ): LspClient = mutex.withLock {
        idleJob?.cancel()
        idleJob = null
        val existing = current
        if (existing != null && existing.key == key && !existing.client.terminated.isCompleted) {
            if (existing.ownerId != ownerId && existing.openUri != null) {
                runCatching { existing.client.closeDocument(requireNotNull(existing.openUri)) }
                existing.openUri = null
            }
            existing.ownerId = ownerId
            return@withLock existing.client
        }

        stopLocked()
        val client = start()
        current = Running(key, client, ownerId)
        client
    }

    suspend fun openOrChange(ownerId: Long, uri: String, languageId: String, text: String): OpenResult =
        mutex.withLock {
            val running = requireRunning(ownerId)
            if (running.openUri == uri) {
                return@withLock OpenResult(running.client.change(uri, text), opened = false)
            }
            running.openUri?.let { previous ->
                runCatching { running.client.closeDocument(previous) }
            }
            running.openUri = null
            val version = running.client.open(uri, languageId, text)
            running.openUri = uri
            OpenResult(version, opened = true)
        }

    suspend fun change(ownerId: Long, uri: String, text: String): Int = mutex.withLock {
        val running = requireRunning(ownerId)
        check(running.openUri == uri) { "LSP document is not open: $uri" }
        running.client.change(uri, text)
    }

    suspend fun save(ownerId: Long, uri: String, savedText: String) = mutex.withLock {
        val running = requireRunning(ownerId)
        check(running.openUri == uri) { "LSP document is not open: $uri" }
        running.client.save(uri, savedText)
    }

    suspend fun closeDocument(ownerId: Long, uri: String) = mutex.withLock {
        val running = current ?: return@withLock
        if (running.ownerId != ownerId || running.openUri != uri) return@withLock
        running.openUri = null
        runCatching { running.client.closeDocument(uri) }
    }

    suspend fun currentClient(ownerId: Long): LspClient? = mutex.withLock {
        val running = current ?: return@withLock null
        if (running.ownerId != ownerId || running.client.terminated.isCompleted) null else running.client
    }

    suspend fun stopOwner(ownerId: Long) = mutex.withLock {
        if (current?.ownerId == ownerId) stopLocked()
    }

    /** UI 句柄关闭：先 didClose，再保留进程至空闲超时。 */
    fun release(ownerId: Long) {
        scope.launch {
            mutex.withLock {
                val running = current ?: return@withLock
                if (running.ownerId != ownerId) return@withLock
                running.openUri?.let { uri ->
                    runCatching { running.client.closeDocument(uri) }
                }
                running.openUri = null
                running.ownerId = NO_OWNER
                scheduleIdleStopLocked(running)
            }
        }
    }

    fun requestStop() {
        scope.launch {
            mutex.withLock { stopLocked() }
        }
    }

    fun requestStopIf(predicate: (LspProcessKey) -> Boolean) {
        scope.launch {
            mutex.withLock {
                val running = current ?: return@withLock
                if (predicate(running.key)) stopLocked()
            }
        }
    }

    fun isExpectedStop(client: LspClient): Boolean = expectedStops.contains(client)

    fun forgetExpected(client: LspClient) {
        expectedStops.remove(client)
    }

    fun onClientTerminated(client: LspClient) {
        scope.launch {
            mutex.withLock {
                if (current?.client === client) {
                    current = null
                    idleJob?.cancel()
                    idleJob = null
                }
            }
        }
    }

    private fun scheduleIdleStopLocked(running: Running) {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_STOP_MS)
            mutex.withLock {
                if (current === running && running.ownerId == NO_OWNER) {
                    stopLocked()
                }
            }
        }
    }

    private fun requireRunning(ownerId: Long): Running {
        val running = current ?: throw LspException("LSP server 未启动")
        check(running.ownerId == ownerId) { "LSP server 已切换" }
        check(!running.client.terminated.isCompleted) { "LSP server 已停止" }
        return running
    }

    private suspend fun stopLocked() {
        idleJob?.cancel()
        idleJob = null
        val running = current ?: return
        current = null
        expectedStops += running.client
        withContext(NonCancellable) {
            running.openUri?.let { uri ->
                runCatching { running.client.closeDocument(uri) }
            }
            running.openUri = null
            runCatching { running.client.stop() }
        }
        // 会话的 terminated 监听通常立刻取走 expected；兜底防泄漏，不影响错误判定。
        scope.launch {
            delay(60_000)
            expectedStops.remove(running.client)
        }
    }
}
