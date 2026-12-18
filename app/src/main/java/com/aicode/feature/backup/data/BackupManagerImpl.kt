package com.aicode.feature.backup.data

import android.content.Context
import com.aicode.feature.agent.data.local.dao.AgentMessageDao
import com.aicode.feature.agent.data.local.dao.ChatSessionDao
import com.aicode.feature.agent.data.local.dao.TodoItemDao
import com.aicode.feature.agent.data.local.database.AgentDatabase
import com.aicode.feature.agent.domain.mcp.McpConfigRepository
import com.aicode.feature.agent.domain.mcp.McpManager
import com.aicode.feature.agent.domain.permission.PermissionRulesRepository
import com.aicode.feature.backup.domain.BackupManager
import com.aicode.feature.backup.domain.BackupOptions
import com.aicode.feature.backup.domain.ImportPreview
import com.aicode.feature.backup.domain.RestoreStats
import com.aicode.feature.plugin.runtime.PluginBackupArchiveService
import com.aicode.feature.settings.data.local.dao.AIProviderDao
import com.aicode.feature.settings.data.repository.CompactionModelSettingsRepository
import com.aicode.feature.settings.data.repository.AgentSoundSettingsRepository
import com.aicode.feature.settings.data.repository.GeneralSettingsRepository
import com.aicode.feature.settings.data.repository.KeepaliveSettingsRepository
import com.aicode.feature.settings.data.repository.LiveNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.ApprovalNotificationSettingsRepository
import com.aicode.feature.settings.data.repository.ScreenOnSettingsRepository
import com.aicode.feature.settings.data.repository.LogSettingsRepository
import com.aicode.feature.settings.data.repository.SyncSettingsRepository
import com.aicode.feature.settings.data.repository.ThemeSettingsRepository
import com.aicode.feature.settings.data.repository.VisionModelSettingsRepository
import com.aicode.feature.workspace.data.local.dao.RemoteConnectionDao
import com.aicode.feature.workspace.data.repository.WorkspaceRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream

@Singleton
class BackupManagerImpl @Inject constructor(
    @param:ApplicationContext private val context: Context,
    internal val aiProviderDao: AIProviderDao,
    internal val remoteConnectionDao: RemoteConnectionDao,
    internal val chatSessionDao: ChatSessionDao,
    internal val agentMessageDao: AgentMessageDao,
    internal val todoItemDao: TodoItemDao,
    internal val mcpConfigRepository: McpConfigRepository,
    internal val mcpManager: McpManager,
    internal val permissionRulesRepository: PermissionRulesRepository,
    internal val themeSettingsRepository: ThemeSettingsRepository,
    internal val keepaliveSettingsRepository: KeepaliveSettingsRepository,
    internal val liveNotificationSettingsRepository: LiveNotificationSettingsRepository,
    internal val approvalNotificationSettingsRepository: ApprovalNotificationSettingsRepository,
    internal val screenOnSettingsRepository: ScreenOnSettingsRepository,
    internal val agentSoundSettingsRepository: AgentSoundSettingsRepository,
    internal val generalSettingsRepository: GeneralSettingsRepository,
    internal val logSettingsRepository: LogSettingsRepository,
    internal val visionModelSettingsRepository: VisionModelSettingsRepository,
    internal val compactionModelSettingsRepository: CompactionModelSettingsRepository,
    internal val syncSettingsRepository: SyncSettingsRepository,
    internal val workspaceRepository: WorkspaceRepository,
    internal val pluginArchive: PluginBackupArchiveService
) : BackupManager {

    internal val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    internal fun currentSchemaVersion(): Int = AgentDatabase.SCHEMA_VERSION

    internal fun appVersionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    override suspend fun export(
        password: CharArray?,
        options: BackupOptions,
        output: OutputStream,
        pluginIds: Set<String>
    ) {
        exportToOutput(password, options, output, pluginIds)
    }

    override suspend fun prepareImport(input: InputStream, password: CharArray?): File =
        prepareImportFile(input, password)

    override suspend fun exportSession(sessionId: String, output: OutputStream) {
        exportSessionToOutput(sessionId, output)
    }

    override suspend fun import(
        input: InputStream,
        password: CharArray?,
        selectedWorkspaces: Set<String>?
    ): Result<RestoreStats> = importFromStream(input, password, selectedWorkspaces)

    override suspend fun previewImport(input: InputStream, password: CharArray?): Result<ImportPreview> =
        previewImportFromStream(input, password)

    private fun writePluginSections(
        tar: TarArchiveOutputStream,
        sections: List<PluginBackupArchiveService.Section>
    ) {
        writePluginArchiveSections(tar, sections)
    }

    internal fun createTempFile(): File = File.createTempFile("backup", ".tmp", context.cacheDir)

    internal companion object {
        const val TAG = "BackupManager"
        const val PAGE_SIZE = 500
        const val FILE_METADATA = "metadata.json"
        const val FILE_SESSIONS = "chatSessions.jsonl"
        const val FILE_MESSAGES = "messages.jsonl"
        const val FILE_TODOS = "todoItems.jsonl"
        const val FILE_LEGACY_SNAPSHOT = "snapshot.json"
        const val WORKSPACE_PREFIX = "workspaces/"
        const val PLUGIN_PREFIX = "plugins/"
        const val MAX_PLUGIN_FILE_BYTES = 8L * 1024 * 1024
        const val MAX_PLUGIN_TOTAL_BYTES = 64L * 1024 * 1024
    }
}
