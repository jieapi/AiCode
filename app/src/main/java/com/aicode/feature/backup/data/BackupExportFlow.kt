package com.aicode.feature.backup.data

import com.aicode.core.util.GitIgnoreMatcher
import com.aicode.feature.backup.domain.AgentMessageDto
import com.aicode.feature.backup.domain.BackupCrypto
import com.aicode.feature.backup.domain.BackupMetadata
import com.aicode.feature.backup.domain.BackupOptions
import com.aicode.feature.backup.domain.ChatSessionDto
import com.aicode.feature.backup.domain.TodoItemDto
import com.aicode.feature.backup.domain.WorkspaceBackupMeta
import com.aicode.feature.plugin.runtime.PluginBackupArchiveService
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceType
import com.aicode.feature.workspace.domain.WORKTREES_DIR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_MESSAGES
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_METADATA
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_SESSIONS
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_TODOS
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.PAGE_SIZE

internal suspend fun BackupManagerImpl.exportToOutput(
    password: CharArray?,
    options: BackupOptions,
    output: OutputStream,
    pluginIds: Set<String>
) {
    withContext(Dispatchers.IO) {
        val pw = password?.takeIf { it.isNotEmpty() }
        val sections = pluginArchive.prepareExport(pluginIds)
        try {
            if (pw == null) {
                writeTarGz(output, options, sections)
                return@withContext
            }
            val temp = createTempFile()
            try {
                FileOutputStream(temp).buffered().use { writeTarGz(it, options, sections) }
                FileInputStream(temp).buffered().use { input ->
                    BackupCrypto.encryptStream(input, output, pw)
                }
            } finally {
                temp.delete()
            }
        } finally {
            pluginArchive.cleanupExport(sections)
        }
    }
}

internal suspend fun BackupManagerImpl.exportSessionToOutput(sessionId: String, output: OutputStream) {
    withContext(Dispatchers.IO) {
        val session = chatSessionDao.getById(sessionId) ?: error("Session not found: $sessionId")
        val temp = createTempFile()
        try {
            FileOutputStream(temp).use { fos ->
                GzipCompressorOutputStream(fos).use { gz ->
                    TarArchiveOutputStream(gz).use { tar ->
                        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
                        writeMetadataEntry(tar, BackupMetadata(
                            schemaVersion = currentSchemaVersion(),
                            appVersion = appVersionName(),
                            createdAt = System.currentTimeMillis()
                        ))
                        writeJsonlFileEntry(tar, FILE_SESSIONS) { writer ->
                            writer.writeLine(json.encodeToString(ChatSessionDto.serializer(), session.toDto()))
                        }
                        writeJsonlFileEntry(tar, FILE_MESSAGES) { writer ->
                            var lastTs = 0L
                            var lastId = ""
                            while (true) {
                                val batch = agentMessageDao.getPageBySessionAfter(sessionId, lastTs, lastId, PAGE_SIZE)
                                if (batch.isEmpty()) break
                                batch.forEach { writer.writeLine(json.encodeToString(AgentMessageDto.serializer(), it.toDto())) }
                                lastTs = batch.last().timestamp
                                lastId = batch.last().id
                            }
                        }
                        writeJsonlFileEntry(tar, FILE_TODOS) { writer ->
                            var lastTs = 0L
                            var lastId = ""
                            while (true) {
                                val batch = todoItemDao.getBySessionPageAfter(sessionId, lastTs, lastId, PAGE_SIZE)
                                if (batch.isEmpty()) break
                                batch.forEach { writer.writeLine(json.encodeToString(TodoItemDto.serializer(), it.toDto())) }
                                lastTs = batch.last().createdAt
                                lastId = batch.last().id
                            }
                        }
                    }
                }
            }
            FileInputStream(temp).use { it.copyTo(output) }
        } finally {
            temp.delete()
        }
    }
}

// ── 导出辅助 ──────────────────────────────────────────────

internal suspend fun BackupManagerImpl.writeTarGz(
    output: OutputStream,
    options: BackupOptions,
    pluginSections: List<PluginBackupArchiveService.Section>
) {
    val stream = object : FilterOutputStream(output) {
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            out.write(bytes, offset, length)
        }

        override fun close() {
            flush()
        }
    }
    stream.buffered().use { fos ->
        GzipCompressorOutputStream(fos).use { gz ->
            TarArchiveOutputStream(gz).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_GNU)
                writeMetadataEntry(tar, buildMetadata(options))
                if (options.workspaceFiles) {
                    writeWorkspaceEntries(tar)
                }
                if (options.chatHistory) {
                    writeJsonlFileEntry(tar, FILE_SESSIONS) { writer ->
                        var lastTs = 0L
                        var lastId = ""
                        while (true) {
                            val batch = chatSessionDao.getPageAfter(lastTs, lastId, PAGE_SIZE)
                            if (batch.isEmpty()) break
                            batch.forEach { writer.writeLine(json.encodeToString(ChatSessionDto.serializer(), it.toDto())) }
                            lastTs = batch.last().updatedAt
                            lastId = batch.last().id
                        }
                    }
                    writeJsonlFileEntry(tar, FILE_MESSAGES) { writer ->
                        var lastTs = 0L
                        var lastId = ""
                        while (true) {
                            val batch = agentMessageDao.getPageAfter(lastTs, lastId, PAGE_SIZE)
                            if (batch.isEmpty()) break
                            batch.forEach { writer.writeLine(json.encodeToString(AgentMessageDto.serializer(), it.toDto())) }
                            lastTs = batch.last().timestamp
                            lastId = batch.last().id
                        }
                    }
                    writeJsonlFileEntry(tar, FILE_TODOS) { writer ->
                        var lastTs = 0L
                        var lastId = ""
                        while (true) {
                            val batch = todoItemDao.getPageAfter(lastTs, lastId, PAGE_SIZE)
                            if (batch.isEmpty()) break
                            batch.forEach { writer.writeLine(json.encodeToString(TodoItemDto.serializer(), it.toDto())) }
                            lastTs = batch.last().createdAt
                            lastId = batch.last().id
                        }
                    }
                }
                writePluginArchiveSections(tar, pluginSections)
            }
        }
    }
}

internal suspend fun BackupManagerImpl.buildMetadata(options: BackupOptions): BackupMetadata = BackupMetadata(
    schemaVersion = currentSchemaVersion(),
    appVersion = appVersionName(),
    createdAt = System.currentTimeMillis(),
    providers = if (options.providers) aiProviderDao.getAllProvidersOnce().map { it.toDto() } else emptyList(),
    remoteConnections = if (options.remoteConnections) remoteConnectionDao.getAllConnectionsOnce().map { it.toDto() } else emptyList(),
    remoteMounts = if (options.remoteConnections) remoteConnectionDao.getAllMountsOnce().map { it.toDto() } else emptyList(),
    mcpServers = if (options.mcpServers) mcpConfigRepository.getGlobalServers() else emptyList(),
    globalPermissionRules = if (options.permissionRules) permissionRulesRepository.getGlobalRulesOnce() else emptyList(),
    themeMode = if (options.appSettings) themeSettingsRepository.snapshot() else null,
    themePresetId = if (options.appSettings) themeSettingsRepository.presetSnapshot() else null,
    dynamicColorEnabled = if (options.appSettings) themeSettingsRepository.dynamicColorSnapshot() else false,
    keepaliveEnabled = if (options.appSettings) keepaliveSettingsRepository.snapshot() else false,
    liveNotificationEnabled = if (options.appSettings) liveNotificationSettingsRepository.snapshot() else false,
    approvalNotificationEnabled = if (options.appSettings) approvalNotificationSettingsRepository.snapshot() else false,
    screenOnEnabled = if (options.appSettings) screenOnSettingsRepository.snapshot() else false,
    agentSoundEnabled = if (options.appSettings) agentSoundSettingsRepository.snapshot() else false,
    autoRemoveStaleModels = if (options.appSettings) generalSettingsRepository.autoRemoveStaleModelsSnapshot() else true,
    startupSessionMode = if (options.appSettings) generalSettingsRepository.startupSessionModeSnapshot() else null,
    defaultSessionMode = if (options.appSettings) generalSettingsRepository.defaultSessionModeSnapshot() else null,
    firstByteTimeoutSec = if (options.appSettings) generalSettingsRepository.firstByteTimeoutSecSnapshot() else 300,
    streamIdleTimeoutSec = if (options.appSettings) generalSettingsRepository.streamIdleTimeoutSecSnapshot() else 0,
    maxNetworkRetries = if (options.appSettings) generalSettingsRepository.maxNetworkRetriesSnapshot() else 6,
    retryBaseDelaySec = if (options.appSettings) generalSettingsRepository.retryBaseDelaySecSnapshot() else 1,
    retryMaxDelaySec = if (options.appSettings) generalSettingsRepository.retryMaxDelaySecSnapshot() else 10,
    enterToSend = if (options.appSettings) generalSettingsRepository.enterToSendSnapshot() else false,
    compactionThresholdPercent = if (options.appSettings) generalSettingsRepository.compactionThresholdPercentSnapshot() else 90,
    sendFileMaxSizeMb = if (options.appSettings) generalSettingsRepository.sendFileMaxSizeMbSnapshot() else 100,
    deleteExternalWorkspaceSessions = if (options.appSettings) generalSettingsRepository.deleteExternalWorkspaceSessionsSnapshot() else false,
    logLevel = if (options.appSettings) logSettingsRepository.snapshot() else null,
    visionProviderId = if (options.appSettings) visionModelSettingsRepository.getVisionProviderId() else "",
    visionModel = if (options.appSettings) visionModelSettingsRepository.getVisionModel() else "",
    compactionProviderId = if (options.appSettings) compactionModelSettingsRepository.getCompactionProviderId() else "",
    compactionModel = if (options.appSettings) compactionModelSettingsRepository.getCompactionModel() else "",
    syncSettings = if (options.appSettings) syncSettingsRepository.snapshot() else null,
    workspaces = if (options.workspaceFiles) collectWorkspaceMetas() else emptyList(),
    includesAppSettings = options.appSettings
)

internal fun BackupManagerImpl.writeMetadataEntry(tar: TarArchiveOutputStream, metadata: BackupMetadata) {
    val content = json.encodeToString(BackupMetadata.serializer(), metadata).toByteArray(Charsets.UTF_8)
    writeTarEntry(tar, FILE_METADATA, content)
}

/**
 * 先将 jsonl 写入一个临时文件，获取确切的 [File.length] 设置 TarArchiveEntry.size，
 * 然后流式拷入 TarArchiveOutputStream，避免在 Header 中 size 设为 0 导致写入越界异常。
 */
internal suspend fun BackupManagerImpl.writeJsonlFileEntry(
    tar: TarArchiveOutputStream,
    entryName: String,
    block: suspend (JsonlWriter) -> Unit
) {
    val tmp = createTempFile()
    try {
        FileOutputStream(tmp).use { fos ->
            val writer = JsonlWriter(fos)
            block(writer)
            writer.flush()
        }
        val entry = TarArchiveEntry(entryName).apply { size = tmp.length() }
        tar.putArchiveEntry(entry)
        FileInputStream(tmp).use { fis -> fis.copyTo(tar) }
        tar.closeArchiveEntry()
    } finally {
        tmp.delete()
    }
}

// ── 工作区文件备份 ──────────────────────────────────────────

/** 仅备份内部本地工作区；外部本地工作区是用户设备上的目录，不属于 App 私有数据，不纳入备份。工作树随主工作区统一备份，不单独导出。 */
internal fun BackupManagerImpl.backupLocalWorkspaces(): List<Workspace> =
    workspaceRepository.workspaces.value.filter {
        it.type != WorkspaceType.EXTERNAL_LOCAL && it.worktreeParentPath == null
    }

/** 第一遍：统计每个本地工作区将备份的文件数（写 metadata 用）。 */
internal fun BackupManagerImpl.collectWorkspaceMetas(): List<WorkspaceBackupMeta> =
    backupLocalWorkspaces().mapNotNull { ws ->
        var count = 0
        walkWorkspaceFiles(ws) { _, _ -> count++ }
        if (count > 0) WorkspaceBackupMeta(ws.name, count) else null
    }

/** 第二遍：把各本地工作区文件写入 tar（`workspaces/<name>/<相对路径>`）。 */
internal fun BackupManagerImpl.writeWorkspaceEntries(tar: TarArchiveOutputStream) {
    backupLocalWorkspaces().forEach { ws ->
        walkWorkspaceFiles(ws) { file, parts ->
            writeTarFileEntry(tar, "workspaces/${ws.name}/${parts.joinToString("/")}", file)
        }
    }
}

/**
 * 递归遍历本地工作区，按「.gitignore（锚定）+ 同步忽略清单」排除文件；
 * `.git` 目录强制包含（其内部不参与忽略判断）；符号链接跳过（防循环）。
 */
internal fun BackupManagerImpl.walkWorkspaceFiles(
    workspace: Workspace,
    onFile: (File, List<String>) -> Unit
) {
    val root = File(workspace.path)
    if (!root.isDirectory) return  // 远程工作区或不存在：本地无文件可备份
    val customIgnores = syncSettingsRepository.ignoredPatterns.value
        .split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val gitignorePatterns = parseGitIgnore(File(root, ".gitignore"))

    fun walk(dir: File, relParts: List<String>) {
        dir.listFiles()?.forEach { f ->
            val parts = relParts + f.name
            if (java.nio.file.Files.isSymbolicLink(f.toPath())) return@forEach
            // 工作树目录随主工作区整棵备份会重复计数且 git 元数据与 .git 记录不匹配，跳过。
            if (relParts.isEmpty() && f.isDirectory && f.name == WORKTREES_DIR) return@forEach
            if (parts.first() != ".git" &&
                (customIgnores.any { it in parts } ||
                    GitIgnoreMatcher.isIgnored(gitignorePatterns, parts, anchored = true))
            ) {
                return@forEach
            }
            if (f.isDirectory) walk(f, parts) else onFile(f, parts)
        }
    }
    walk(root, emptyList())
}

/** 解析工作区根 .gitignore：去空行/注释/结尾斜杠。 */
internal fun BackupManagerImpl.parseGitIgnore(file: File): List<String> =
    if (!file.isFile) emptyList()
    else file.readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .map { it.trim().removeSuffix("/") }

internal fun BackupManagerImpl.writeTarFileEntry(tar: TarArchiveOutputStream, name: String, file: File) {
    val entry = TarArchiveEntry(name).apply { size = file.length() }
    tar.putArchiveEntry(entry)
    FileInputStream(file).use { it.copyTo(tar) }
    tar.closeArchiveEntry()
}

/** 带内部缓冲的 jsonl 写入器：行缓冲满 64KB 时刷入 tar 流，避免逐行写系统调用。 */
internal class JsonlWriter(private val out: OutputStream) {
    private val buffer = ByteArrayOutputStream(64 * 1024)

    fun writeLine(line: String) {
        buffer.write(line.toByteArray(Charsets.UTF_8))
        buffer.write('\n'.code)
        if (buffer.size() >= 64 * 1024) flush()
    }

    fun flush() {
        buffer.writeTo(out)
        buffer.reset()
    }
}
