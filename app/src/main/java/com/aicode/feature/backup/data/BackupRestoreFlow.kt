package com.aicode.feature.backup.data

import com.aicode.R
import com.aicode.core.util.FileLogger
import com.aicode.feature.execution.domain.ExecutionBackendRegistry
import com.aicode.feature.backup.domain.AgentMessageDto
import com.aicode.feature.backup.domain.BackupDecryptionException
import com.aicode.feature.backup.domain.BackupMetadata
import com.aicode.feature.backup.domain.BackupSnapshot
import com.aicode.feature.backup.domain.ChatSessionDto
import com.aicode.feature.backup.domain.ImportPreview
import com.aicode.feature.backup.domain.RestoreStats
import com.aicode.feature.backup.domain.TodoItemDto
import com.aicode.feature.backup.domain.WorkspaceBackupMeta
import com.aicode.feature.backup.domain.toMetadata
import com.aicode.feature.workspace.domain.repository.WorkspaceRepository
import com.aicode.feature.workspace.domain.uniqueName
import com.aicode.core.workspace.model.Workspace
import com.aicode.core.workspace.model.WorkspaceRef
import com.aicode.core.workspace.model.WorkspaceType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_LEGACY_SNAPSHOT
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_MESSAGES
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_METADATA
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_SESSIONS
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.FILE_TODOS
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.PAGE_SIZE
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.PLUGIN_PREFIX
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.TAG
import com.aicode.feature.backup.data.BackupManagerImpl.Companion.WORKSPACE_PREFIX

internal suspend fun BackupManagerImpl.importFromStream(
    input: InputStream,
    password: CharArray?,
    selectedWorkspaces: Set<String>?
): Result<RestoreStats> {
    val pw = password?.takeIf { it.isNotEmpty() }
    return withContext(Dispatchers.IO) {
        FileLogger.i(TAG, "导入备份开始（${if (pw != null) "加密" else "明文"}${if (selectedWorkspaces != null) "，勾选工作区=${selectedWorkspaces.size}个" else "，全量"}）")
        runCatching {
            openTar(input, pw).use { source ->
                restoreFromTar(source.tar, selectedWorkspaces)
            }
        }
        .onSuccess { FileLogger.i(TAG, "导入备份完成：$it") }
        .onFailure { FileLogger.e(TAG, "导入备份失败", it) }
        .recoverCatching { e -> mapImportError(e, pw) }
    }
}

internal suspend fun BackupManagerImpl.previewImportFromStream(input: InputStream, password: CharArray?): Result<ImportPreview> {
    val pw = password?.takeIf { it.isNotEmpty() }
    return withContext(Dispatchers.IO) {
        FileLogger.i(TAG, "导入预览开始（${if (pw != null) "加密" else "明文"}）")
        runCatching {
            openTar(input, pw).use { source ->
                val tar = source.tar
                var workspaces: List<WorkspaceBackupMeta> = emptyList()
                var entry = tar.nextEntry
                while (entry != null) {
                    if (entry.name == FILE_METADATA) {
                        val plain = tar.readBytes()
                        val metadata = json.decodeFromString(BackupMetadata.serializer(), String(plain, Charsets.UTF_8))
                        checkVersion(metadata.schemaVersion)
                        workspaces = metadata.workspaces
                        // 导出时 metadata.json 为首个条目，读到即可停，避免遍历大段 jsonl
                        break
                    }
                    entry = tar.nextEntry
                }
                ImportPreview(workspaces)
            }
        }
        .onSuccess { FileLogger.i(TAG, "导入预览完成：${it.workspaces.size} 个工作区") }
        .onFailure { FileLogger.e(TAG, "导入预览失败", it) }
        .recoverCatching { e -> mapImportError(e, pw) }
    }
}

/** 把导入异常映射为用户可读的 IllegalArgumentException（解密异常原样抛出）。 */
internal fun BackupManagerImpl.mapImportError(e: Throwable, pw: CharArray?): Nothing {
    when (e) {
        is BackupDecryptionException -> throw e
        is IllegalStateException -> throw e
        else -> throw IllegalArgumentException(
            if (pw != null) {
                context.getString(R.string.backup_import_corrupted_or_wrong_password)
            } else {
                context.getString(R.string.backup_import_not_aicode_backup)
            },
            e
        )
    }
}

// ── 导入辅助 ──────────────────────────────────────────────

internal suspend fun BackupManagerImpl.restoreFromTar(tar: TarArchiveInputStream, selectedWorkspaces: Set<String>?): RestoreStats {
    val restoreMapping = mutableMapOf<String, Workspace>()
    val importedPlugins = mutableSetOf<String>()
    val pluginDirs = mutableMapOf<String, String?>()
    val pluginBytes = mutableMapOf<String, Long>()
    var metadata: BackupMetadata? = null
    var stats = RestoreStats()
    try {
        var entry = tar.nextEntry
        while (entry != null) {
            when (entry.name) {
                FILE_LEGACY_SNAPSHOT -> {
                    val plain = tar.readBytes()
                    val snapshot = json.decodeFromString(BackupSnapshot.serializer(), String(plain, Charsets.UTF_8))
                    checkVersion(snapshot.schemaVersion)
                    return restoreLegacy(snapshot)
                }
                FILE_METADATA -> {
                    val plain = tar.readBytes()
                    metadata = json.decodeFromString(BackupMetadata.serializer(), String(plain, Charsets.UTF_8))
                    checkVersion(metadata.schemaVersion)
                }
                FILE_SESSIONS -> {
                    val count = restoreJsonl(tar, ChatSessionDto.serializer()) { dtos ->
                        chatSessionDao.upsertAll(
                            dtos.map { dto -> restoreSessionWorkspace(dto, restoreMapping).toEntity() }
                        )
                    }
                    FileLogger.i(TAG, "恢复会话 $count 条")
                    stats += RestoreStats(chatSessions = count)
                }
                FILE_MESSAGES -> {
                    val count = restoreJsonl(tar, AgentMessageDto.serializer()) { dtos ->
                        agentMessageDao.insertAll(dtos.map { it.toEntity() })
                    }
                    FileLogger.i(TAG, "恢复消息 $count 条")
                    stats += RestoreStats(agentMessages = count)
                }
                FILE_TODOS -> {
                    val count = restoreJsonl(tar, TodoItemDto.serializer()) { dtos ->
                        todoItemDao.upsertAll(dtos.map { it.toEntity() })
                    }
                    FileLogger.i(TAG, "恢复待办 $count 条")
                    stats += RestoreStats(todoItems = count)
                }
                else -> {
                    when {
                        entry.name.startsWith(WORKSPACE_PREFIX) ->
                            stats += restoreWorkspaceEntry(tar, entry.name, selectedWorkspaces, restoreMapping)
                        entry.name.startsWith(PLUGIN_PREFIX) ->
                            restorePluginEntry(tar, entry, importedPlugins, pluginDirs, pluginBytes)
                    }
                }
            }
            entry = tar.nextEntry
        }
        val meta = metadata ?: run {
            FileLogger.e(TAG, "导入失败：tar 中缺少 metadata.json")
            error("不是有效的 AiCode 备份文件：缺少 metadata.json")
        }
        FileLogger.i(TAG, "tar 解析完成，开始还原元数据段")
        val finalStats = stats + restoreMeta(meta)
        pluginArchive.finishImport(importedPlugins, finalStats.toJson())
        return finalStats
    } finally {
        pluginArchive.cleanupImport(importedPlugins)
    }
}

/** 逐行解析 jsonl 条目，每 [PAGE_SIZE] 条回调一次批量插入；返回该文件的总条数。 */
internal suspend fun <T> BackupManagerImpl.restoreJsonl(tar: TarArchiveInputStream, serializer: KSerializer<T>, insert: suspend (List<T>) -> Unit): Int {
    val buffer = ByteArray(64 * 1024)
    val line = ByteArrayOutputStream(16 * 1024)
    val batch = ArrayList<T>(PAGE_SIZE)
    var count = 0
    while (true) {
        val n = tar.read(buffer)
        if (n < 0) break
        var start = 0
        for (i in 0 until n) {
            if (buffer[i] == '\n'.code.toByte()) {
                line.write(buffer, start, i - start)
                start = i + 1
                if (line.size() > 0) {
                    // 注意：ByteArrayOutputStream.toString(Charset) 是 API 33 才有的方法，
                    // 在 Android 13 以下会抛 NoSuchMethodError，必须用 String(byte[], Charset) 构造器。
                    batch.add(json.decodeFromString(serializer, String(line.toByteArray(), Charsets.UTF_8)))
                    line.reset()
                    if (batch.size >= PAGE_SIZE) {
                        count += batch.size
                        insert(batch.toList())
                        batch.clear()
                    }
                } else {
                    line.reset()
                }
            }
        }
        line.write(buffer, start, n - start)
    }
    if (line.size() > 0) {
        batch.add(json.decodeFromString(serializer, String(line.toByteArray(), Charsets.UTF_8)))
    }
    if (batch.isNotEmpty()) {
        count += batch.size
        insert(batch.toList())
    }
    return count
}

internal fun BackupManagerImpl.checkVersion(schemaVersion: Int) {
    if (schemaVersion > currentSchemaVersion()) {
        error("备份的数据库版本 v$schemaVersion 高于本应用 v${currentSchemaVersion()}，请升级应用")
    }
}

/** 旧格式（单文件 snapshot.json 完整快照）还原。 */
internal suspend fun BackupManagerImpl.restoreLegacy(snapshot: BackupSnapshot): RestoreStats {
    var stats = restoreMeta(snapshot.toMetadata())
    if (snapshot.chatSessions.isNotEmpty()) {
        // 按备份中的工作区路径逐个解析到目标工作区（不存在则自动创建空工作区），不再全部塞进当前工作区。
        val restoreMapping = mutableMapOf<String, Workspace>()
        chatSessionDao.upsertAll(
            snapshot.chatSessions.map { restoreSessionWorkspace(it, restoreMapping).toEntity() }
        )
    }
    if (snapshot.agentMessages.isNotEmpty()) {
        agentMessageDao.insertAll(snapshot.agentMessages.map { it.toEntity() })
    }
    if (snapshot.todoItems.isNotEmpty()) {
        todoItemDao.upsertAll(snapshot.todoItems.map { it.toEntity() })
    }
    return stats + RestoreStats(
        chatSessions = snapshot.chatSessions.size,
        agentMessages = snapshot.agentMessages.size,
        todoItems = snapshot.todoItems.size
    )
}

/** 元数据段还原（小表 + 应用设置），新旧格式共用。 */
internal suspend fun BackupManagerImpl.restoreMeta(meta: BackupMetadata): RestoreStats {
    FileLogger.i(
        TAG,
        "还原元数据：providers=${meta.providers.size} remoteConnections=${meta.remoteConnections.size} remoteMounts=${meta.remoteMounts.size} " +
            "mcpServers=${meta.mcpServers.size} permissionRules=${meta.globalPermissionRules.size} syncSettings=${meta.syncSettings != null}"
    )
    if (meta.providers.isNotEmpty()) {
        aiProviderDao.insertAllProviders(meta.providers.map { it.toEntity() })
    }
    if (meta.remoteConnections.isNotEmpty()) {
        remoteConnectionDao.insertAllConnections(meta.remoteConnections.mapNotNull { it.toEntity() })
    }
    if (meta.remoteMounts.isNotEmpty()) {
        // 指向已移除协议（旧版本的本地通道）的挂载一并跳过，避免外键约束失败。
        val connectionIds = remoteConnectionDao.getAllConnectionsOnce().map { it.id }.toSet()
        remoteConnectionDao.insertAllMounts(
            meta.remoteMounts.map { it.toEntity() }.filter { it.connectionId in connectionIds }
        )
    }
    if (meta.mcpServers.isNotEmpty()) {
        mcpConfigRepository.setGlobalServers(meta.mcpServers)
        mcpManager.reload()
    }
    if (meta.globalPermissionRules.isNotEmpty()) {
        permissionRulesRepository.setGlobalRules(meta.globalPermissionRules)
    }
    if (meta.includesAppSettings) {
        meta.themeMode?.let { themeSettingsRepository.restore(it) }
        themeSettingsRepository.restoreColors(meta.themePresetId, meta.dynamicColorEnabled)
        keepaliveSettingsRepository.restore(meta.keepaliveEnabled)
        liveNotificationSettingsRepository.restore(meta.liveNotificationEnabled)
        approvalNotificationSettingsRepository.restore(meta.approvalNotificationEnabled)
        screenOnSettingsRepository.restore(meta.screenOnEnabled)
        agentSoundSettingsRepository.restore(meta.agentSoundEnabled)
        generalSettingsRepository.restoreAutoRemoveStaleModels(meta.autoRemoveStaleModels)
        generalSettingsRepository.restoreStartupSessionMode(meta.startupSessionMode)
        generalSettingsRepository.restoreDefaultSessionMode(meta.defaultSessionMode)
        generalSettingsRepository.restoreFirstByteTimeoutSec(meta.firstByteTimeoutSec)
        generalSettingsRepository.restoreStreamIdleTimeoutSec(meta.streamIdleTimeoutSec)
        generalSettingsRepository.restoreMaxNetworkRetries(meta.maxNetworkRetries)
        generalSettingsRepository.restoreRetryBaseDelaySec(meta.retryBaseDelaySec)
        generalSettingsRepository.restoreRetryMaxDelaySec(meta.retryMaxDelaySec)
        generalSettingsRepository.restoreEnterToSend(meta.enterToSend)
        generalSettingsRepository.restoreCompactionThresholdPercent(meta.compactionThresholdPercent)
        generalSettingsRepository.restoreSendFileMaxSizeMb(meta.sendFileMaxSizeMb)
        generalSettingsRepository.restoreDeleteExternalWorkspaceSessions(meta.deleteExternalWorkspaceSessions)
        logSettingsRepository.restore(meta.logLevel)
        if (meta.visionProviderId.isNotBlank() || meta.visionModel.isNotBlank()) {
            visionModelSettingsRepository.setVisionModel(meta.visionProviderId, meta.visionModel)
        }
        if (meta.compactionProviderId.isNotBlank() || meta.compactionModel.isNotBlank()) {
            compactionModelSettingsRepository.setCompactionModel(meta.compactionProviderId, meta.compactionModel)
        }
        meta.syncSettings?.let { syncSettingsRepository.restore(it) }
    }

    return RestoreStats(
        providers = meta.providers.size,
        remoteConnections = meta.remoteConnections.size,
        remoteMounts = meta.remoteMounts.size,
        mcpServers = meta.mcpServers.size,
        globalPermissionRules = meta.globalPermissionRules.size
    )
}

/**
 * 还原单个工作区文件条目：`workspaces/<name>/<相对路径>`。
 * 仅处理勾选的工作区（[selectedWorkspaces] 非 null 时），且只允许写入内部工作区；本地无同名工作区时自动创建，
 * 避免新设备/重装后导入的工作区文件因找不到目标而丢失。
 */
internal suspend fun BackupManagerImpl.restoreWorkspaceEntry(
    tar: TarArchiveInputStream,
    entryName: String,
    selectedWorkspaces: Set<String>?,
    restoreMapping: MutableMap<String, Workspace>
): RestoreStats {
    val segments = entryName.split("/", limit = 3)
    if (segments.size != 3) return RestoreStats()
    val wsName = segments[1]
    if (selectedWorkspaces != null && wsName !in selectedWorkspaces) return RestoreStats()

    val ws = resolveWorkspaceForRestore(wsName, restoreMapping) ?: return RestoreStats()

    val wsDir = File(ws.path)
    if (!isPathInsideWorkspace(wsDir, segments[2])) return RestoreStats()
    val target = File(wsDir, segments[2])
    target.parentFile?.mkdirs()
    FileOutputStream(target).use { out -> tar.copyTo(out) }
    FileLogger.i(TAG, "恢复工作区文件：${ws.name}/${segments[2]}")
    return RestoreStats(workspaceFiles = 1)
}

/**
 * 按备份中的工作区名解析到目标工作区：优先复用本轮导入已解析的映射，其次复用本地同名内部工作区，
 * 都不存在则自动创建一个空内部工作区。工作区文件条目与会话共用同一映射，保证两者落到同一个工作区。
 */
internal suspend fun BackupManagerImpl.resolveWorkspaceForRestore(
    wsName: String,
    restoreMapping: MutableMap<String, Workspace>
): Workspace? {
    restoreMapping[wsName]?.let { return it }
    val reservedNames = restoreMapping.values.map { it.name }.toSet()
    val existing = workspaceRepository.workspaces.value.firstOrNull {
        it.name == wsName && it.type == WorkspaceType.INTERNAL && it.name !in reservedNames
    }
    val resolved = existing ?: run {
        val occupied = workspaceRepository.workspaces.value.map { it.name }.toSet() + reservedNames
        val targetName = uniqueName(wsName, occupied)
        workspaceRepository.createWorkspace(targetName) ?: return null
    }
    restoreMapping[wsName] = resolved
    FileLogger.i(TAG, "导入会话目标工作区：${resolved.name} -> ${resolved.path}")
    return resolved
}

internal suspend fun BackupManagerImpl.restoreSessionWorkspace(
    dto: ChatSessionDto,
    restoreMapping: MutableMap<String, Workspace>
): ChatSessionDto {
    val sourceRef = dto.backendInstanceId?.let { instance -> dto.workspaceId?.let { WorkspaceRef(instance, it) } }
    val path = dto.workspacePath
    val name = path.trimEnd('/').substringAfterLast('/')
    val workspaces = workspaceRepository.workspaces.value
    val exact = sourceRef?.let { ref -> workspaces.firstOrNull { it.ref == ref } }
    val localBackend = ExecutionBackendRegistry.BUILTIN_LOCAL_PROOT_ID
    val target = exact ?: if (sourceRef == null) {
        when {
            path.isBlank() -> workspaceRepository.activeWorkspace()
            workspaces.count { it.path == path } > 1 -> null
            else -> workspaces.singleOrNull { it.path == path }
                ?: name.takeIf { it.isNotBlank() }?.let { resolveWorkspaceForRestore(it, restoreMapping) }
        }
    } else if ((sourceRef.backendInstanceId == localBackend || sourceRef.backendInstanceId.startsWith("$localBackend:")) &&
        workspaces.any { it.backendId == localBackend } && name.isNotBlank()
    ) {
        workspaces.singleOrNull { it.path == path } ?: resolveWorkspaceForRestore(name, restoreMapping)
    } else {
        // 同路径可能来自另一台 SSH 服务器；没有原身份时保留为离线会话。
        null
    }
    return target?.let {
        dto.copy(workspacePath = it.path, backendInstanceId = it.ref.backendInstanceId, workspaceId = it.ref.workspaceId)
    } ?: dto
}

/** 防路径穿越：工作区必须是本地目录，且相对路径规范化后仍位于其内。 */
internal fun BackupManagerImpl.isPathInsideWorkspace(wsDir: File, relPath: String): Boolean {
    if (!wsDir.isDirectory) return false
    val root = wsDir.canonicalPath
    val target = File(wsDir, relPath).canonicalPath
    return target == root || target.startsWith(root + File.separator)
}
