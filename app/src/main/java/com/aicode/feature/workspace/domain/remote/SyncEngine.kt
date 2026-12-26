package com.aicode.feature.workspace.domain.remote

import com.aicode.core.util.FileLogger
import com.aicode.core.util.GitIgnoreMatcher
import com.aicode.feature.workspace.domain.model.SyncConnectionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import com.aicode.feature.execution.domain.RemoteAuth

class SyncEngine(
    private val mount: com.aicode.feature.workspace.domain.model.RemoteMount,
    private val connection: com.aicode.feature.workspace.domain.model.RemoteConnection,
    private val syncClient: RemoteSyncClient,
    private val auth: RemoteAuth,
    private val ignoredPatternsStr: String,
    private val useGitIgnore: Boolean,
    private val maxSyncBatchSize: Int,
    /** 同步指纹索引：未变文件据此跳过重传（见 [SyncDecision]）。 */
    private val indexStore: SyncIndexStore
) {
    companion object {
        private const val TAG = "SyncEngine"
        private const val PING_INTERVAL_MS = 15_000L
        private const val RECONNECT_BASE_MS = 5_000L
        private const val RECONNECT_MAX_MS = 60_000L
        private const val FILE_SYNC_DELAY_MS = 50L

        /** 待同步路径队列上限；溢出时触发整棵挂载对账。 */
        private const val MAX_PENDING_SYNC = 4096

        private val HEX = "0123456789abcdef".toCharArray()
    }

    private val customIgnores = ignoredPatternsStr.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    private var gitIgnorePatterns = emptyList<String>()

    private fun isIgnored(path: String): Boolean {
        // 统一转为「相对挂载根」的路径段再匹配：GitIgnoreMatcher 契约是相对路径段，
        // 直接传宿主/远程绝对路径会让前缀段参与匹配，可能误命中（如 gitignore 写了 `data` 而
        // 宿主路径恰好有 /data 前缀）。本地路径剥 localMountPath，远程路径剥 remotePath。
        val relative = path
            .removePrefix(mount.localMountPath)
            .removePrefix(mount.remotePath)
            .trimStart('/', File.separatorChar)
        val parts = relative.split(File.separatorChar, '/').filter { it.isNotEmpty() }

        // 1. 检查自定义忽略规则 (主要针对目录名和文件名)
        if (parts.any { it in customIgnores }) return true

        // 2. 检查 .gitignore 规则
        if (useGitIgnore && gitIgnorePatterns.isNotEmpty()) {
            if (GitIgnoreMatcher.isIgnored(gitIgnorePatterns, parts)) {
                return true
            }
        }
        return false
    }

    /** 相对挂载根的路径，作为索引 key（挂载本地路径改动后仍可复用）。 */
    private fun relativeKey(absolutePath: String): String =
        absolutePath.removePrefix(mount.localMountPath).removePrefix("/")

    /** 计算文件内容 SHA-256（十六进制小写）；读盘失败返回 null（调用方据此保守上传）。 */
    private fun sha256Of(file: File): String? = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) digest.update(buf, 0, n)
            }
        }
        val hex = StringBuilder(64)
        for (b in digest.digest()) hex.append(HEX[(b.toInt() ushr 4) and 0xF]).append(HEX[b.toInt() and 0xF])
        hex.toString()
    }.getOrNull()

    /** 判定某文件是否需要上传；命中跳过时顺带刷新 mtime，避免下次重复算哈希。 */
    private fun shouldUpload(rel: String, file: File): Boolean {
        val action = SyncDecision.decide(fingerprints[rel], file.length(), file.lastModified()) { sha256Of(file) }
        if (action == SyncDecision.Action.SKIP_UNCHANGED) {
            fingerprints[rel]?.let { stored ->
                if (stored.mtimeMs != file.lastModified()) {
                    fingerprints[rel] = stored.copy(mtimeMs = file.lastModified())
                }
            }
            return false
        }
        return true
    }

    /** 上传成功后记录指纹；仅当与旧记录同尺寸（原地改写）才补算哈希，避免典型上传都全量读盘。 */
    private fun recordUploaded(rel: String, file: File) {
        val size = file.length()
        val stored = fingerprints[rel]
        val sha = if (stored != null && stored.size == size) sha256Of(file) else null
        fingerprints[rel] = FileFingerprint(size, file.lastModified(), sha)
    }

    private fun saveIndex() {
        indexStore.save(mount.id, HashMap(fingerprints))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val retryCounts = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /** 相对挂载根路径 → 上次成功同步的指纹；用于跳过未变文件。 */
    private val fingerprints = java.util.concurrent.ConcurrentHashMap<String, FileFingerprint>()

    private val _connectionState = MutableStateFlow(SyncConnectionState.CONNECTED)
    /** 连接健康度：探活失败进 RECONNECTING，重连成功回 CONNECTED，供 UI 展示。 */
    val connectionState: StateFlow<SyncConnectionState> = _connectionState.asStateFlow()
    
    private sealed interface SyncRequest {
        data class LocalChange(val path: String) : SyncRequest
        data object Reconcile : SyncRequest
    }

    private val reconciliationRequested = AtomicBoolean(false)
    private val syncChannel = Channel<SyncRequest>(capacity = MAX_PENDING_SYNC)

    init {
        fingerprints.putAll(indexStore.load(mount.id))
        if (useGitIgnore) {
            val gitignore = File(mount.localMountPath, ".gitignore")
            if (gitignore.exists()) {
                gitIgnorePatterns = gitignore.readLines()
                    .filter { it.isNotBlank() && !it.startsWith("#") }
                    .map { it.trim().removeSuffix("/") }
            }
        }

        scope.launch {
            while (isActive) {
                if (reconciliationRequested.getAndSet(false)) {
                    reconcileWorkspaceSafely()
                    continue
                }

                val first = syncChannel.receive()
                if (first == SyncRequest.Reconcile) continue
                val batch = linkedSetOf((first as SyncRequest.LocalChange).path)

                while (batch.size < maxSyncBatchSize) {
                    when (val next = syncChannel.tryReceive().getOrNull() ?: break) {
                        is SyncRequest.LocalChange -> batch.add(next.path)
                        SyncRequest.Reconcile -> Unit
                    }
                }

                for (localPath in batch) handleLocalChange(localPath)
                saveIndex()
                if (reconciliationRequested.getAndSet(false)) reconcileWorkspaceSafely()

                if (batch.size >= maxSyncBatchSize) delay(300)
            }
        }

        // 断线自动重连 supervisor：定期探活，断开则按退避重连。
        scope.launch {
            var backoffMs = RECONNECT_BASE_MS
            while (isActive) {
                delay(PING_INTERVAL_MS)
                if (!syncClient.ping()) {
                    FileLogger.w(TAG, "Sync: 连接已断开（${connection.name}），开始自动重连")
                    _connectionState.value = SyncConnectionState.RECONNECTING
                    while (isActive && !syncClient.ping()) {
                        delay(backoffMs)
                        try {
                            syncClient.reconnect(connection.host, connection.port, connection.username, auth)
                            backoffMs = RECONNECT_BASE_MS
                            _connectionState.value = SyncConnectionState.CONNECTED
                            FileLogger.i(TAG, "Sync: 自动重连成功（${connection.name}）")
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            FileLogger.e(TAG, "Sync: 自动重连失败（${connection.name}），${backoffMs / 1000}s 后重试: ${e.message}")
                            backoffMs = (backoffMs * 2).coerceAtMost(RECONNECT_MAX_MS)
                        }
                    }
                }
            }
        }
    }

    /**
     * 全量拉取远程工作区到本地
     */
    suspend fun downloadWorkspace() = runFullSync {
        if (!syncClient.isConnected()) {
            throw IllegalStateException("Client not connected")
        }
        val localRoot = File(mount.localMountPath)
        if (!localRoot.exists()) {
            localRoot.mkdirs()
        }
        
        // 简单递归下载实现
        suspend fun pull(remoteDir: String, localDir: File) {
            val files = syncClient.listFiles(remoteDir)
            for (file in files) {
                currentCoroutineContext().ensureActive()
                if (isIgnored("$remoteDir/${file.name}")) continue
                val rPath = "$remoteDir/${file.name}"
                val lFile = File(localDir, file.name)
                if (file.isDirectory) {
                    lFile.mkdirs()
                    pull(rPath, lFile)
                } else {
                    try {
                        syncClient.downloadFile(rPath, lFile.absolutePath)
                        fingerprints[relativeKey(lFile.absolutePath)] =
                            FileFingerprint(lFile.length(), lFile.lastModified(), null)
                        delay(FILE_SYNC_DELAY_MS)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        FileLogger.e(TAG, "Download Error for $rPath: ${e.message}")
                        if (e !is RemoteFileRejectedException) forceReconnect()
                    }
                }
            }
        }
        pull(mount.remotePath, localRoot)
        saveIndex()
    }

    /**
     * 全量推送本地工作区到远程
     */
    suspend fun uploadWorkspace(force: Boolean = false) = runFullSync {
        if (!syncClient.isConnected()) {
            throw IllegalStateException("Client not connected")
        }
        val localRoot = File(mount.localMountPath)
        if (!localRoot.exists()) return@runFullSync

        suspend fun push(localDir: File, remoteDir: String, ancestors: Set<String>) {
            val realPath = localDir.canonicalPath
            if (realPath in ancestors) return
            val nextAncestors = ancestors + realPath
            val files = localDir.listFiles() ?: return
            for (file in files) {
                currentCoroutineContext().ensureActive()
                if (isIgnored(file.absolutePath)) continue
                val rPath = "$remoteDir/${file.name}"
                if (file.isDirectory) {
                    // 远程目录可能已由先前同步创建，已存在时报错可忽略。
                    try { syncClient.createDirectory(rPath) } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        FileLogger.w(TAG, "Sync: 远程目录创建失败 $rPath: ${e.message}")
                    }
                    push(file, rPath, nextAncestors)
                } else {
                    val rel = relativeKey(file.absolutePath)
                    if (!force && !shouldUpload(rel, file)) {
                        FileLogger.d(TAG, "Sync: 未变化，跳过上传 $rPath")
                        continue
                    }
                    try {
                        syncClient.uploadFile(file.absolutePath, rPath)
                        recordUploaded(rel, file)
                        delay(FILE_SYNC_DELAY_MS)
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        FileLogger.e(TAG, "Upload Error for $rPath: ${e.message}")
                        if (e is RemoteFileRejectedException) continue
                        forceReconnect()
                        // 全量同步失败的也放入增量队列兜底重传
                        scope.launch {
                            delay(1000)
                            enqueueLocalChange(file.absolutePath)
                        }
                    }
                }
            }
        }
        push(localRoot, mount.remotePath, emptySet())
        saveIndex()
    }

    /**
     * 外部（[com.aicode.feature.workspace.domain.repository.RemoteRepository] 的中心服务订阅）发现
     * 本地变更后投递进来；与失败重试共用同一队列，保持原有批处理与节流语义。
     */
    fun enqueueLocalChange(localPath: String) {
        FileLogger.d(TAG, "[diag] enqueueLocalChange localPath=$localPath ignored=${isIgnored(localPath)}")
        val result = syncChannel.trySend(SyncRequest.LocalChange(localPath))
        if (result.isFailure && !result.isClosed) requestFullReconciliation()
    }

    fun enqueueLocalChanges(localPaths: Iterable<String>, truncated: Boolean) {
        if (truncated) requestFullReconciliation()
        localPaths.forEach(::enqueueLocalChange)
    }

    /** 批次明细被截断或同步队列满时，要求以目录对账恢复全部文件与删除状态。 */
    fun requestFullReconciliation() {
        reconciliationRequested.set(true)
        syncChannel.trySend(SyncRequest.Reconcile)
    }

    private suspend fun reconcileWorkspaceSafely() {
        try {
            reconcileWorkspace()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FileLogger.e(TAG, "Sync: 工作区对账失败，将稍后重试: ${e.message}", e)
            forceReconnect()
            scope.launch {
                delay(1000)
                requestFullReconciliation()
            }
        }
    }

    /** 对比远端与本地目录树，补传缺失/变化文件，并删除丢失事件对应的远端残项。 */
    private suspend fun reconcileWorkspace() {
        if (!syncClient.isConnected()) throw IllegalStateException("Client not connected")
        val localRoot = File(mount.localMountPath)
        if (!localRoot.isDirectory) throw IOException("本地挂载路径不可读取: ${localRoot.absolutePath}")

        val localKinds = HashMap<String, Boolean>()
        val protectedPaths = HashSet<String>()

        fun collectLocal(dir: File, relativeDir: String, ancestors: Set<String>) {
            val realPath = dir.canonicalPath
            if (realPath in ancestors) {
                if (relativeDir.isNotEmpty()) protectedPaths += relativeDir
                return
            }
            val nextAncestors = ancestors + realPath
            val children = dir.listFiles() ?: throw IOException("无法读取本地目录: ${dir.absolutePath}")
            for (child in children) {
                val relative = if (relativeDir.isEmpty()) child.name else "$relativeDir/${child.name}"
                if (isIgnored(child.absolutePath)) {
                    protectedPaths += relative
                    continue
                }
                val isDirectory = child.isDirectory
                localKinds[relative] = isDirectory
                if (isDirectory) {
                    val childRealPath = child.canonicalPath
                    if (childRealPath in nextAncestors) {
                        protectedPaths += relative
                    } else {
                        collectLocal(child, relative, nextAncestors)
                    }
                }
            }
        }
        collectLocal(localRoot, "", emptySet())

        val remoteEntries = ArrayList<Pair<String, RemoteFileInfo>>()
        suspend fun collectRemote(remoteDir: String, relativeDir: String) {
            for (entry in syncClient.listFiles(remoteDir)) {
                if (entry.name == "." || entry.name == "..") continue
                val relative = if (relativeDir.isEmpty()) entry.name else "$relativeDir/${entry.name}"
                val remotePath = "$remoteDir/${entry.name}"
                if (isIgnored(remotePath)) {
                    protectedPaths += relative
                    continue
                }
                remoteEntries += relative to entry
                if (entry.isDirectory) collectRemote(remotePath, relative)
            }
        }
        collectRemote(mount.remotePath, "")

        fun isProtected(relative: String): Boolean = protectedPaths.any { protected ->
            relative == protected || relative.startsWith("$protected/")
        }

        fun hasProtectedDescendant(relative: String): Boolean =
            protectedPaths.any { it.startsWith("$relative/") }

        val trackedPaths = fingerprints.keys.toSet()
        val trackedDirectoryPaths = HashSet<String>()
        trackedPaths.forEach { path ->
            val parts = path.split('/').filter { it.isNotEmpty() }
            for (size in 1 until parts.size) trackedDirectoryPaths += parts.take(size).joinToString("/")
        }

        val deletable = HashSet<String>()
        remoteEntries.forEach { (relative, remote) ->
            val localKind = localKinds[relative]
            if (!remote.isDirectory && relative in trackedPaths &&
                (localKind == null || localKind) && !isProtected(relative)
            ) {
                deletable += relative
            }
        }
        remoteEntries
            .asSequence()
            .filter { it.second.isDirectory }
            .sortedByDescending { (relative, _) -> relative.count { it == '/' } }
            .forEach { (relative, _) ->
                val tracked = relative in trackedPaths || relative in trackedDirectoryPaths
                val localDirectory = localKinds[relative] == true
                if (tracked && !localDirectory && !isProtected(relative) && !hasProtectedDescendant(relative)) {
                    val children = remoteEntries.filter { it.first.startsWith("$relative/") }
                    if (children.all { it.first in deletable }) deletable += relative
                }
            }

        remoteEntries
            .asSequence()
            .filter { it.first in deletable }
            .sortedByDescending { (relative, _) -> relative.count { it == '/' } }
            .forEach { (relative, _) ->
                currentCoroutineContext().ensureActive()
                syncClient.delete("${mount.remotePath}/$relative")
                fingerprints.remove(relative)
            }

        uploadWorkspace(force = true)
    }

    private suspend fun handleLocalChange(localPath: String) {
        if (isIgnored(localPath)) return
        val file = File(localPath)
        // 计算对应的远程路径
        val relativePath = localPath.removePrefix(mount.localMountPath).removePrefix("/")
        val remotePath = "${mount.remotePath}/$relativePath"

        try {
            if (file.exists()) {
                if (file.isDirectory) {
                    syncClient.createDirectory(remotePath)
                    FileLogger.i(TAG, "Sync: Created remote directory $remotePath")
                } else if (!shouldUpload(relativePath, file)) {
                    FileLogger.d(TAG, "Sync: 未变化，跳过上传 $remotePath")
                } else {
                    syncClient.uploadFile(localPath, remotePath)
                    recordUploaded(relativePath, file)
                    FileLogger.i(TAG, "Sync: Uploaded to $remotePath")
                    delay(FILE_SYNC_DELAY_MS)
                }
            } else {
                syncClient.delete(remotePath)
                fingerprints.remove(relativePath)
                FileLogger.i(TAG, "Sync: Deleted $remotePath")
                delay(FILE_SYNC_DELAY_MS)
            }
            retryCounts.remove(localPath) // 成功后清除重试计数
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            FileLogger.e(TAG, "Sync Error for $localPath: ${e.message}", e)
            if (e is RemoteFileRejectedException) {
                retryCounts.remove(localPath)
                FileLogger.w(TAG, "Sync: 服务器拒绝该路径，跳过重连和重试: $remotePath")
                return
            }
            forceReconnect()
            val count = retryCounts.getOrDefault(localPath, 0)
            if (count < 3) {
                retryCounts[localPath] = count + 1
                FileLogger.i(TAG, "Sync: Retry ${count + 1}/3 for $localPath")
                // 将失败的文件重新放入队列
                scope.launch {
                    delay(1000)
                    enqueueLocalChange(localPath)
                }
            } else {
                FileLogger.e(TAG, "Sync: Max retries reached for $localPath. Giving up.")
                retryCounts.remove(localPath)
            }
        }
    }

    private suspend fun runFullSync(block: suspend () -> Unit) {
        val operation = scope.async { block() }
        try {
            operation.await()
        } finally {
            operation.cancel()
        }
    }

    suspend fun shutdown() {
        _connectionState.value = SyncConnectionState.DISCONNECTED
        scope.cancel()
        withContext(NonCancellable) {
            scope.coroutineContext[Job]?.join()
            runCatching { syncClient.disconnect() }
                .onFailure { FileLogger.w(TAG, "关闭同步连接失败", it) }
        }
    }

    private suspend fun forceReconnect() {
        currentCoroutineContext().ensureActive()
        try {
            // 断开与重连必须原子完成，否则其它协程可能插入到半连接状态上操作。
            syncClient.reconnect(connection.host, connection.port, connection.username, auth)
            _connectionState.value = SyncConnectionState.CONNECTED
            FileLogger.i(TAG, "Sync: Force reconnected to server successfully.")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            FileLogger.e(TAG, "Sync: Failed to force reconnect: ${e.message}")
        }
    }
}
